package dev.veil.launcher.companion

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import dev.veil.launcher.MediaListener
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Now playing for the phone companion. Unlike [dev.veil.launcher.data.NowPlaying] (which only runs while Veil
 * is on screen), this reads the TV's media sessions fresh on every request, so it works whatever app is in
 * front. Needs the same notification-listener access as the "now playing" pill.
 *
 * Volume on a Google TV is usually the TV's or receiver's own (HDMI-CEC; Android's level sits at max), so the
 * phone gets relative steps and mute, which Android forwards over CEC, instead of a level.
 */
class RemoteMedia(context: Context) {
    private val app = context.applicationContext
    private val msm = app.getSystemService(MediaSessionManager::class.java)
    private val audio = app.getSystemService(AudioManager::class.java)
    private val component = ComponentName(app, MediaListener::class.java)

    /** The artwork last encoded for the phone, keyed by song + picture, so polling doesn't re-encode it. */
    private var artKey: String? = null
    private var artJpeg: ByteArray? = null

    /** Playing first, otherwise the most recent paused session that has something to show. */
    private fun current(): MediaController? {
        val list = runCatching { msm.getActiveSessions(component) }.getOrNull().orEmpty()
            .filter { it.packageName != app.packageName && it.metadata != null }
        return list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list.firstOrNull { it.playbackState?.state in setOf(PlaybackState.STATE_PAUSED, PlaybackState.STATE_BUFFERING) }
    }

    private fun bitmap(md: MediaMetadata): Bitmap? =
        md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

    private fun keyOf(c: MediaController, md: MediaMetadata, b: Bitmap?): String? = b?.let {
        "${c.packageName}|${md.getString(MediaMetadata.METADATA_KEY_TITLE)}|${it.width}x${it.height}|${it.generationId}|${System.identityHashCode(it)}"
    }

    @Synchronized fun state(): JSONObject {
        val j = JSONObject()
        val c = current()
        val md = c?.metadata
        val title = md?.let { it.getString(MediaMetadata.METADATA_KEY_TITLE) ?: it.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) }
        if (c != null && md != null && !title.isNullOrBlank()) {
            val ps = c.playbackState
            val playing = ps?.state == PlaybackState.STATE_PLAYING
            val dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0)
            // Where the player is now (it reports a position and when; it moves on at its speed while playing).
            var pos = ps?.position ?: 0
            if (playing && ps != null && ps.lastPositionUpdateTime > 0)
                pos += ((SystemClock.elapsedRealtime() - ps.lastPositionUpdateTime) * ps.playbackSpeed.coerceAtLeast(0f)).toLong()
            if (dur > 0) pos = pos.coerceIn(0, dur) else pos = pos.coerceAtLeast(0)
            val actions = ps?.actions ?: 0
            val art = bitmap(md)
            j.put("track", JSONObject()
                .put("app", runCatching { app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(c.packageName, 0)).toString() }.getOrDefault(""))
                .put("title", title)
                .put("artist", md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                    ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "")
                .put("album", md.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: "")
                .put("playing", playing)
                .put("duration", dur)
                .put("position", pos)
                .put("next", actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L)
                .put("prev", actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L)
                .put("seek", dur > 0 && actions and PlaybackState.ACTION_SEEK_TO != 0L)
                // A short tag that changes with the picture: the phone fetches /api/np/art only then.
                .put("art", keyOf(c, md, art)?.hashCode()?.toUInt()?.toString(36) ?: ""))
        }
        j.put("muted", runCatching { audio.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false))
        return j
    }

    /** Synced lyrics for the current song (LRCLIB, cached; the same lookup as Veil's music mode). Blocking. */
    fun lyrics(): JSONObject {
        val c = current() ?: return JSONObject().put("kind", "none")
        val md = c.metadata ?: return JSONObject().put("kind", "none")
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: return JSONObject().put("kind", "none")
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        val song = dev.veil.launcher.data.Lyrics.load(app, title, artist, md.getString(MediaMetadata.METADATA_KEY_ALBUM),
            md.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0))
            ?: return JSONObject().put("kind", "none").put("song", "$title|$artist")
        val lines = org.json.JSONArray()
        song.lines.forEach { lines.put(JSONObject().put("t", it.text).put("s", it.startMs).put("e", it.endMs)) }
        return JSONObject().put("kind", song.kind.name.lowercase()).put("song", "$title|$artist").put("lines", lines)
    }

    /** The current artwork as a JPEG (up to 640 px), or null. Encoded once per picture. */
    @Synchronized fun art(): ByteArray? {
        val c = current() ?: return null
        val md = c.metadata ?: return null
        val b = bitmap(md) ?: return null
        val key = keyOf(c, md, b)
        if (key == artKey && artJpeg != null) return artJpeg
        val s = minOf(640, maxOf(b.width, b.height))
        val scaled = runCatching { if (b.width == s && b.height == s) b else Bitmap.createScaledBitmap(b, s, s * b.height / b.width.coerceAtLeast(1), true) }.getOrNull() ?: return null
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
        artKey = key; artJpeg = out.toByteArray()
        return artJpeg
    }

    /** {"do": "toggle" | "play" | "pause" | "next" | "prev" | "seek" (ms) | "jump" (ms, ±) | "vol" (up/down/mute)} */
    fun act(b: JSONObject): JSONObject {
        val ok = JSONObject().put("ok", true)
        if (b.optString("do") == "vol") {
            val dir = when (b.optString("dir")) {
                "up" -> AudioManager.ADJUST_RAISE
                "down" -> AudioManager.ADJUST_LOWER
                "mute" -> AudioManager.ADJUST_TOGGLE_MUTE
                else -> return JSONObject().put("error", "unknown")
            }
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
            return ok
        }
        val c = current() ?: return JSONObject().put("error", "nothing playing")
        val t = c.transportControls
        when (b.optString("do")) {
            "toggle" -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) t.pause() else t.play()
            "play" -> t.play()
            "pause" -> t.pause()
            "next" -> t.skipToNext()
            "prev" -> t.skipToPrevious()
            "seek" -> t.seekTo(b.optLong("ms").coerceAtLeast(0))
            "jump" -> {
                val pos = state().optJSONObject("track")?.optLong("position") ?: return ok
                t.seekTo((pos + b.optLong("ms")).coerceAtLeast(0))
            }
            else -> return JSONObject().put("error", "unknown")
        }
        return ok
    }
}
