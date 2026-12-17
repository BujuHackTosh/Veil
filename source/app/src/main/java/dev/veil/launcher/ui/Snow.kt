package dev.veil.launcher.ui

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * December snow for Veil Ambient, in three depths:
 *  - far: many tiny, dim, slow flakes (the "distance"),
 *  - mid: soft flakes and real six-armed crystals that tumble and catch the light,
 *  - near: a few large crisp crystals.
 * Wind changes slowly and now and then gusts; near flakes feel it more (parallax).
 * All flakes are small pre-rendered sprites (one drawImage each), because the Streamer's GPU is slow
 * at anything drawn per pixel.
 */
internal class SnowField(private val rnd: Random) {
    private class Flake(
        var x: Float, var y: Float,
        val depth: Float,          // 0 far .. 1 near
        val sprite: ImageBitmap,
        val size: Float,           // px on the 1920x1080 canvas
        val fall: Float,           // screen heights per second
        val alpha: Float,
        val sway: Float, val swayRate: Float, var phase: Float,
        var rot: Float, val spin: Float,
        val crystal: Boolean,
    )

    private val dot = SnowSprites.softDot(64).asImageBitmap()
    private val crystals = List(4) { SnowSprites.crystal(80, it).asImageBitmap() }
    private val flakes = ArrayList<Flake>()

    private var t = 0f
    private var gustLeft = 0f; private var gustLen = 1f; private var gustAmp = 0f
    private var nextGust = 8f + rnd.nextFloat() * 10f

    init {
        // Seeded far → near, so nearer flakes are drawn on top.
        repeat(70) { flakes += make(depth = rnd.nextFloat() * 0.25f, kind = 0) }
        repeat(46) { flakes += make(depth = 0.35f + rnd.nextFloat() * 0.35f, kind = if (rnd.nextFloat() < 0.45f) 1 else 0) }
        repeat(5) { flakes += make(depth = 0.85f + rnd.nextFloat() * 0.15f, kind = 1) }
        flakes.sortBy { it.depth }
    }

    private fun make(depth: Float, kind: Int): Flake {
        val r = rnd
        return when (kind) {
            0 -> Flake( // soft round flake; size, speed and brightness grow with depth
                r.nextFloat(), r.nextFloat(), depth, dot,
                size = 3f + depth * 14f + r.nextFloat() * 3f,
                fall = 0.016f + depth * 0.06f + r.nextFloat() * 0.012f,
                alpha = 0.22f + depth * 0.7f * (0.7f + r.nextFloat() * 0.3f),
                sway = 0.004f + r.nextFloat() * 0.01f, swayRate = 0.6f + r.nextFloat() * 1.2f, phase = r.nextFloat() * 7f,
                rot = 0f, spin = 0f, crystal = false,
            )
            else -> Flake( // a real crystal, tumbling
                r.nextFloat(), r.nextFloat(), depth, crystals[r.nextInt(crystals.size)],
                size = 16f + depth * 26f + r.nextFloat() * 8f,
                fall = 0.03f + depth * 0.045f + r.nextFloat() * 0.01f,
                alpha = 0.7f + r.nextFloat() * 0.3f,
                sway = 0.008f + r.nextFloat() * 0.012f, swayRate = 0.5f + r.nextFloat() * 0.9f, phase = r.nextFloat() * 7f,
                rot = r.nextFloat() * 360f, spin = (r.nextFloat() - 0.5f) * 70f, crystal = true,
            )
        }
    }

    /** Horizontal wind in screen widths per second: two slow waves plus an occasional gust. */
    private fun wind(dt: Float): Float {
        t += dt
        nextGust -= dt
        if (nextGust <= 0f && gustLeft <= 0f) {
            gustLen = 3f + rnd.nextFloat() * 3f; gustLeft = gustLen
            gustAmp = (0.035f + rnd.nextFloat() * 0.04f) * if (rnd.nextBoolean()) 1f else -1f
            nextGust = 14f + rnd.nextFloat() * 20f
        }
        var gust = 0f
        if (gustLeft > 0f) {
            gustLeft -= dt
            gust = gustAmp * sin(PI.toFloat() * (1f - gustLeft / gustLen)).coerceAtLeast(0f)
        }
        return 0.008f * sin(t * 0.11f) + 0.005f * sin(t * 0.31f + 1.7f) + gust
    }

    fun drawFrame(scope: DrawScope, dt: Float) = with(scope) {
        val w = size.width; val h = size.height
        val wind = wind(dt)

        for (f in flakes) {
            f.phase += dt
            f.rot += f.spin * dt
            val push = 0.35f + f.depth * 1.1f // nearer flakes move more with the wind
            f.y += f.fall * dt * (1f + abs(wind) * 2f * f.depth)
            f.x += (wind * push + sin(f.phase * f.swayRate) * f.sway) * dt
            if (f.y > 1.06f + f.size / h) { f.y = -f.size / h - rnd.nextFloat() * 0.05f; f.x = rnd.nextFloat() * 1.1f - 0.05f }
            if (f.x < -0.08f) f.x += 1.16f else if (f.x > 1.08f) f.x -= 1.16f

            // Crystals glint as they turn their faces to the light.
            val a = if (f.crystal) f.alpha * (0.6f + 0.4f * abs(cos(f.rot * (PI.toFloat() / 60f)))) else f.alpha
            val img = f.sprite
            val s = f.size / img.width
            translate(f.x * w, f.y * h) {
                scale(s, s, pivot = Offset.Zero) {
                    if (f.crystal) rotate(f.rot, pivot = Offset.Zero) {
                        drawImage(img, Offset(-img.width / 2f, -img.height / 2f), alpha = a)
                    } else drawImage(img, Offset(-img.width / 2f, -img.height / 2f), alpha = a)
                }
            }
        }
    }

}

/** Flake sprites, shared by Ambient's snow and the visualizer's Christmas mode. */
internal object SnowSprites {
    fun softDot(n: Int): Bitmap {
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b); val r = n / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(r, r, r,
                intArrayOf(0xFFFFFFFF.toInt(), 0xE6FFFFFF.toInt(), 0x55F0F6FF, 0x00F0F6FF),
                floatArrayOf(0f, 0.3f, 0.62f, 1f), Shader.TileMode.CLAMP)
        }
        c.drawCircle(r, r, r, p)
        return b
    }

    /** A six-armed dendrite with side branches; [variant] changes where the branches sit. */
    fun crystal(n: Int, variant: Int): Bitmap {
        val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b); val cx = n / 2f
        val arm = n * 0.42f
        val branches = when (variant) {
            0 -> listOf(0.45f to 0.32f, 0.72f to 0.2f)
            1 -> listOf(0.35f to 0.22f, 0.6f to 0.3f, 0.82f to 0.14f)
            2 -> listOf(0.55f to 0.38f)
            else -> listOf(0.3f to 0.16f, 0.5f to 0.26f, 0.7f to 0.2f, 0.88f to 0.1f)
        }
        fun drawArms(p: Paint) {
            for (i in 0 until 6) {
                val a = i * PI.toFloat() / 3f
                val dx = cos(a); val dy = sin(a)
                c.drawLine(cx, cx, cx + dx * arm, cx + dy * arm, p)
                for ((at, len) in branches) {
                    val bx = cx + dx * arm * at; val by = cx + dy * arm * at
                    for (side in listOf(-1f, 1f)) {
                        val ba = a + side * PI.toFloat() / 3f
                        c.drawLine(bx, by, bx + cos(ba) * arm * len, by + sin(ba) * arm * len, p)
                    }
                }
            }
            if (variant == 2) c.drawCircle(cx, cx, arm * 0.16f, p) // a little hexagonal plate at the heart
        }
        // A soft glow under crisp lines.
        drawArms(Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66DDEEFF; style = Paint.Style.STROKE; strokeWidth = n * 0.09f
            strokeCap = Paint.Cap.ROUND; maskFilter = BlurMaskFilter(n * 0.06f, BlurMaskFilter.Blur.NORMAL)
        })
        drawArms(Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = n * 0.045f
            strokeCap = Paint.Cap.ROUND
        })
        return b
    }
}
