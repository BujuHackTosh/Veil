package dev.veil.launcher.data

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.veil.launcher.MediaListener

/** Tracks the active media session (Spotify, Nuvio, …) for the "now playing" pill. */
class NowPlaying(private val context: Context) {
    /** Immutable: every change creates a new Track, so Compose can skip parts that didn't change. */
    @androidx.compose.runtime.Immutable
    data class Track(
        val pkg: String,
        val title: String,
        val artist: String?,
        val album: String? = null,
        val art: ImageBitmap?,
        /** Larger copy of the album art for Veil Ambient. */
        val artLarge: ImageBitmap?,
        val playing: Boolean,
        /** Song length in ms, 0 if unknown. */
        val durationMs: Long = 0,
        /** Position reported by the player, and when (elapsedRealtime) it was reported. */
        val positionMs: Long = 0,
        val positionAt: Long = 0,
        val speed: Float = 1f,
    ) {
        /** Current position, extrapolated while playing. */
        fun positionNow(): Long {
            val p = if (playing) positionMs + ((SystemClock.elapsedRealtime() - positionAt) * speed).toLong() else positionMs
            return if (durationMs > 0) p.coerceIn(0, durationMs) else p.coerceAtLeast(0)
        }
    }

    var track by mutableStateOf<Track?>(null)
        private set

    private val msm = context.getSystemService(MediaSessionManager::class.java)
    private val component = ComponentName(context, MediaListener::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var controllers: List<MediaController> = emptyList()
    /** Resized art for one song, and the fingerprint of the picture it was made from. */
    private class Art(val key: String, val sig: Long, val small: ImageBitmap, val large: ImageBitmap)
    private var artCache: Art? = null
    /**
     * Fingerprint of the picture each of the last few songs ended up with. Players (Spotify especially)
     * sometimes re-send the previous song's cover after the new one arrived: that never replaces a cover.
     */
    private val recentSigs = LinkedHashMap<String, Long>()
    /** Last bitmap fingerprinted: players re-report the same metadata many times a second. */
    private var lastBmp: Bitmap? = null
    private var lastSig = 0L
    /** Song whose artwork hasn't arrived yet, and since when. */
    private var missingArtKey: String? = null
    private var missingArtSince = 0L
    private val recheck = Runnable { recompute() }
    /** Album art is resized here, off the UI thread (song changes stay smooth). */
    private val artWorker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "veil-art").apply { isDaemon = true } }
    /** The song and picture being resized right now (a changed picture for the same song re-queues). */
    private var artPending: String? = null
    private var artPendingSig = 0L
    /** Re-evaluates when a paused session reaches the hide time. */
    private val hideCheck = Runnable { recompute() }
    /** When we first saw each app paused (fallback if the player doesn't timestamp its state). */
    private val pausedSeen = HashMap<String, Long>()

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = recompute()
        override fun onMetadataChanged(metadata: MediaMetadata?) = recompute()
        override fun onSessionDestroyed() = recompute()
    }
    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list -> attach(list.orEmpty()) }

    /** Starts listening; does nothing if the media permission hasn't been granted. */
    fun start() {
        try {
            msm.addOnActiveSessionsChangedListener(sessionsListener, component, handler)
            attach(msm.getActiveSessions(component))
        } catch (_: SecurityException) {
            track = null
        }
    }

    fun stop() {
        handler.removeCallbacks(recheck)
        handler.removeCallbacks(hideCheck)
        runCatching { msm.removeOnActiveSessionsChangedListener(sessionsListener) }
        controllers.forEach { runCatching { it.unregisterCallback(callback) } }
        controllers = emptyList()
    }

    fun togglePlayPause() {
        val c = current() ?: return
        if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play()
    }

    private fun attach(list: List<MediaController>) {
        controllers.forEach { runCatching { it.unregisterCallback(callback) } }
        controllers = list.filter { it.packageName != context.packageName }
        controllers.forEach { it.registerCallback(callback, handler) }
        recompute()
    }

    /** Prefer whatever is playing; otherwise the most recent paused session. */
    private fun current(): MediaController? =
        controllers.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: controllers.firstOrNull {
                it.playbackState?.state in setOf(PlaybackState.STATE_PAUSED, PlaybackState.STATE_BUFFERING) && it.metadata != null
            }

    private fun recompute() {
        val c = current()
        val md = c?.metadata
        if (c == null || md == null) { track = null; return }
        // Paused for a while (e.g. Spotify left open): treat it as nothing playing, so the pill goes away
        // and Ambient shows your shows again. Pressing play brings it straight back.
        handler.removeCallbacks(hideCheck)
        val state = c.playbackState
        if (state?.state == PlaybackState.STATE_PLAYING) {
            pausedSeen.remove(c.packageName)
        } else {
            val now = SystemClock.elapsedRealtime()
            val seen = pausedSeen.getOrPut(c.packageName) { now }
            // The earlier of: when the player says its state last changed, and when we first saw it paused
            // (some players refresh their timestamp while paused).
            val since = minOf(seen, state?.lastPositionUpdateTime?.takeIf { it in 1..now } ?: seen)
            val pausedFor = now - since
            if (pausedFor >= HIDE_AFTER_PAUSE_MS) { track = null; return }
            handler.postDelayed(hideCheck, HIDE_AFTER_PAUSE_MS - pausedFor + 500)
        }
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        if (title.isNullOrBlank()) { track = null; return }
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
        val artKey = "${c.packageName}|$title|$artist"
        var small: ImageBitmap? = null
        var large: ImageBitmap? = null
        val bmp: Bitmap? = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (bmp !== lastBmp) { lastBmp = bmp; lastSig = fingerprintOf(bmp) }
        val sig = lastSig
        // The cover this song already has stays unless the player now offers a different picture, and
        // never for a picture that belonged to a previous song (re-sent between tracks).
        val cached = artCache?.takeIf {
            it.key == artKey && (bmp == null || it.sig == sig || recentSigs.any { (k, s) -> k != artKey && s == sig })
        }
        if (cached != null) {
            small = cached.small; large = cached.large
        } else {
            fun scaled(b: Bitmap, size: Int): ImageBitmap? {
                val s = minOf(size, maxOf(b.width, b.height))
                return runCatching { Bitmap.createScaledBitmap(b, s, s, true).asImageBitmap() }.getOrNull()
            }
            fun save(s96: ImageBitmap, s640: ImageBitmap) {
                artCache = Art(artKey, sig, s96, s640)
                recentSigs.remove(artKey)
                recentSigs[artKey] = sig
                while (recentSigs.size > 4) recentSigs.remove(recentSigs.keys.first())
                missingArtKey = null
                handler.removeCallbacks(recheck)
            }
            when {
                bmp != null && track != null -> {
                    // Resize on the worker; until it's done (a few ms) keep the current cover, as in the
                    // "artwork arrives a moment later" case below. (The very first song is resized right away.)
                    // A song that starts with the previous cover (an album's shared one, or the player
                    // still holding the old one) shows it; its own cover replaces it as soon as it arrives.
                    if (artPending != artKey || artPendingSig != sig) {
                        artPending = artKey; artPendingSig = sig
                        artWorker.execute {
                            val s96 = scaled(bmp, 96); val s640 = scaled(bmp, 640)
                            handler.post {
                                // Only the newest request counts: a newer song or picture queued meanwhile.
                                // (A failed resize stays "pending" so it isn't retried in a loop.)
                                if (artPending == artKey && artPendingSig == sig && s96 != null && s640 != null) {
                                    artPending = null
                                    save(s96, s640)
                                }
                                if (controllers.isNotEmpty()) recompute() // not after stop()
                            }
                        }
                    }
                    small = track?.art; large = track?.artLarge
                }
                bmp != null -> {
                    small = scaled(bmp, 96); large = scaled(bmp, 640)
                    if (small != null && large != null) save(small, large)
                }
            }
            if (bmp != null) {
                // Shown below (resized now, or the current cover until the worker's copy lands).
            } else {
                // Players often send the new title first and the artwork a moment later. Keep the
                // previous cover for up to 4 s instead of flashing a placeholder, then give up.
                val now = System.currentTimeMillis()
                if (missingArtKey != artKey) { missingArtKey = artKey; missingArtSince = now }
                if (now - missingArtSince < 4_000) {
                    small = track?.art; large = track?.artLarge
                    handler.removeCallbacks(recheck)
                    handler.postDelayed(recheck, 4_100)
                }
            }
        }
        val ps = c.playbackState
        track = Track(
            pkg = c.packageName,
            title = title,
            artist = artist,
            album = md.getString(MediaMetadata.METADATA_KEY_ALBUM),
            art = small,
            artLarge = large,
            playing = ps?.state == PlaybackState.STATE_PLAYING,
            durationMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0),
            positionMs = ps?.position ?: 0,
            positionAt = ps?.lastPositionUpdateTime?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
            speed = ps?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
        )
    }

    /** Cheap content fingerprint (an 8x8 thumbnail): tells whether two reports hold the same picture. */
    private fun fingerprintOf(b: Bitmap?): Long {
        if (b == null) return 0
        val s = runCatching { Bitmap.createScaledBitmap(b, 8, 8, true) }.getOrNull() ?: return 0
        val px = IntArray(64)
        s.getPixels(px, 0, 8, 0, 0, 8, 8)
        return px.fold(7L) { h, c -> h * 31 + c }
    }

    companion object {
        /** A paused player disappears from Veil after this long. */
        const val HIDE_AFTER_PAUSE_MS = 5 * 60_000L
    }
}
