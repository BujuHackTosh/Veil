package dev.veil.launcher.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.security.SecureRandom

/**
 * Your own photos for Ambient, uploaded from the phone companion and kept on the TV only (in Veil's private
 * storage; removing Veil removes them). Each upload is re-encoded once, off the UI thread: just big enough to
 * fill the screen (Ambient shows photos at 1920x1080) and without the original's metadata (no GPS, no camera
 * details). A small copy is kept for the phone's grid.
 *
 * Ambient shows them taking turns with the Wallhaven photos, or on their own ("only mine").
 */
object MyPhotos {
    const val MAX = 300
    private const val W = 1920
    private const val H = 1080
    private val random = SecureRandom()

    /** Bumped on every change, so Compose (Ambient, the Veil menu) picks up the new list. */
    var version by mutableStateOf(0)
        private set

    private fun dir(context: Context) = File(context.filesDir, "my_photos").apply { mkdirs() }
    private fun prefs(context: Context) = context.getSharedPreferences("veil", Context.MODE_PRIVATE)

    /** Newest first. */
    fun ids(context: Context): List<String> =
        dir(context).listFiles { f -> f.name.endsWith(".jpg") && !f.name.endsWith("_t.jpg") }.orEmpty()
            .sortedByDescending { it.lastModified() }.map { it.name.removeSuffix(".jpg") }

    /** file:// addresses for Ambient's slideshow. */
    fun urls(context: Context): List<String> = ids(context).map { File(dir(context), "$it.jpg").toURI().toString() }

    fun onlyMine(context: Context): Boolean = prefs(context).getBoolean("ambient_only_mine", false)
    fun setOnlyMine(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("ambient_only_mine", on).apply()
        version++
    }

    private fun valid(id: String) = id.length in 6..20 && id.all { it.isLetterOrDigit() }

    fun file(context: Context, id: String, thumb: Boolean): File? =
        if (!valid(id)) null else File(dir(context), if (thumb) "${id}_t.jpg" else "$id.jpg").takeIf { it.exists() }

    fun delete(context: Context, id: String) {
        if (!valid(id)) return
        File(dir(context), "$id.jpg").delete(); File(dir(context), "${id}_t.jpg").delete()
        version++
    }

    /**
     * Stores an uploaded picture; returns its id, or null if it isn't a picture Android can read.
     * One at a time: a phone photo can be large to decode, and the TV has little memory to spare.
     */
    @Synchronized fun add(context: Context, bytes: ByteArray): String? {
        if (ids(context).size >= MAX) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        // Turned the way the camera held it (pictures the phone page didn't redraw still carry this).
        val rotation = runCatching {
            when (ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        }.getOrDefault(0)
        val (w0, h0) = if (rotation % 180 == 0) bounds.outWidth to bounds.outHeight else bounds.outHeight to bounds.outWidth
        // Decode at the smallest power-of-two step that still covers the screen.
        var sample = 1
        while (w0 / (sample * 2) >= W && h0 / (sample * 2) >= H) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        val full = scaleToCover(decoded, rotation, W, H)
        val id = (1..12).map { "abcdefghijkmnpqrstuvwxyz23456789"[random.nextInt(32)] }.joinToString("")
        val d = dir(context)
        return runCatching {
            File(d, "$id.jpg").outputStream().use { full.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            val t = scaleToCover(full, 0, 360, 360)
            File(d, "${id}_t.jpg").outputStream().use { t.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            if (t !== full) t.recycle()
            if (full !== decoded) full.recycle()
            decoded.recycle()
            version++
            id
        }.getOrElse { File(d, "$id.jpg").delete(); File(d, "${id}_t.jpg").delete(); null }
    }

    /** Rotated, then scaled down (never up) so it just covers [w] x [h]. */
    private fun scaleToCover(b: Bitmap, rotation: Int, w: Int, h: Int): Bitmap {
        val bw = if (rotation % 180 == 0) b.width else b.height
        val bh = if (rotation % 180 == 0) b.height else b.width
        val s = maxOf(w.toFloat() / bw, h.toFloat() / bh).coerceAtMost(1f)
        if (s >= 0.999f && rotation == 0) return b
        val m = Matrix().apply { postRotate(rotation.toFloat()); postScale(s, s) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }
}
