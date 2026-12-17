package dev.veil.launcher.viz

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.opengl.GLES30
import android.opengl.GLUtils
import dev.veil.launcher.ui.SnowSprites
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Christmas mode's snow, stars and tree lights, drawn on top of the visualizer as small sprites (GL points
 * from one texture atlas). Only the pixels under a flake are touched: the same layers done per pixel over
 * the whole screen cost the Streamer's GPU so much that the visualizer fell to 13 fps and the lyrics
 * stuttered. The flakes are Ambient's own crystal and soft-flake sprites ([SnowSprites]).
 *
 *  - Snow, three depths (far dots, middle dots + crystals, a few near crystals), tumbling, swaying, pushed
 *    by slow wind and gusts; falls a little faster when the song is loud, crystals glint on the beat.
 *  - Stars in the upper sky, twinkling on their own and sparkling with the highs (sleigh bells, hats).
 *  - Tree lights drifting slowly, out of focus, each pulsing with its own part of the spectrum.
 */
internal class WinterLayer {
    private val rnd = Random(System.nanoTime())
    private var prog = 0
    private var atlas = 0
    private var vbo = 0
    private var maxPoint = 64f
    private var locAtlas = -1

    // ---- Snow ----
    private val n = FAR + MID + NEAR
    private val fx = FloatArray(n); private val fy = FloatArray(n); private val fsize = FloatArray(n)
    private val ffall = FloatArray(n); private val falpha = FloatArray(n); private val fdepth = FloatArray(n)
    private val fsway = FloatArray(n); private val frate = FloatArray(n); private val fphase = FloatArray(n)
    private val frot = FloatArray(n); private val fspin = FloatArray(n); private val fcell = FloatArray(n)

    // ---- Stars ----
    private val sx = FloatArray(STARS) { rnd.nextFloat() }
    private val sy = FloatArray(STARS) { 0.03f + 0.55f * rnd.nextFloat() * rnd.nextFloat() } // denser near the top
    private val ssize = FloatArray(STARS) { 0.012f + 0.012f * rnd.nextFloat() }
    private val srate = FloatArray(STARS) { 0.8f + 2.5f * rnd.nextFloat() }
    private val sphase = FloatArray(STARS) { rnd.nextFloat() * 60f }

    // Wind: two slow waves plus an occasional gust (as in Ambient).
    private var t = 0f
    private var gustLeft = 0f; private var gustLen = 1f; private var gustAmp = 0f
    private var nextGust = 8f + rnd.nextFloat() * 10f

    private val data = ByteBuffer.allocateDirect((n + STARS + LIGHTS) * STRIDE * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    init {
        for (i in 0 until n) seed(i, rnd.nextFloat())
    }

    private fun seed(i: Int, y: Float) {
        val r = rnd
        val depth: Float; val crystal: Boolean
        when {
            i < FAR -> { depth = r.nextFloat() * 0.25f; crystal = false }
            i < FAR + MID -> { depth = 0.35f + r.nextFloat() * 0.35f; crystal = r.nextFloat() < 0.45f }
            else -> { depth = 0.85f + r.nextFloat() * 0.15f; crystal = true }
        }
        fx[i] = r.nextFloat(); fy[i] = y; fdepth[i] = depth
        fphase[i] = r.nextFloat() * 7f
        if (crystal) {
            fcell[i] = 1f + r.nextInt(4)
            fsize[i] = (16f + depth * 26f + r.nextFloat() * 8f) / 1080f
            ffall[i] = 0.03f + depth * 0.045f + r.nextFloat() * 0.01f
            falpha[i] = 0.7f + r.nextFloat() * 0.3f
            fsway[i] = 0.008f + r.nextFloat() * 0.012f; frate[i] = 0.5f + r.nextFloat() * 0.9f
            frot[i] = r.nextFloat() * 6.28f; fspin[i] = (r.nextFloat() - 0.5f) * 1.2f
        } else {
            fcell[i] = 0f
            fsize[i] = (3f + depth * 14f + r.nextFloat() * 3f) / 1080f
            ffall[i] = 0.016f + depth * 0.06f + r.nextFloat() * 0.012f
            falpha[i] = 0.22f + depth * 0.7f * (0.7f + r.nextFloat() * 0.3f)
            fsway[i] = 0.004f + r.nextFloat() * 0.01f; frate[i] = 0.6f + r.nextFloat() * 1.2f
            frot[i] = 0f; fspin[i] = 0f
        }
    }

    /** Creates the GL objects; call from onSurfaceCreated (they are lost with the context). */
    fun init() {
        prog = program(VS, FS)
        locAtlas = GLES30.glGetUniformLocation(prog, "atlas")
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0); vbo = ids[0]
        GLES30.glGenTextures(1, ids, 0); atlas = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlas)
        val bmp = buildAtlas()
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val range = FloatArray(2)
        GLES30.glGetFloatv(GLES30.GL_ALIASED_POINT_SIZE_RANGE, range, 0)
        maxPoint = range[1].coerceAtLeast(16f)
    }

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

    private fun put(x: Float, y: Float, size: Float, rot: Float, alpha: Float, cell: Float, add: Float, r: Float, g: Float, b: Float) {
        data.put(x).put(y).put(size.coerceAtMost(maxPoint)).put(rot).put(alpha).put(cell).put(add).put(0f).put(r).put(g).put(b)
    }

    /**
     * Steps and draws the layers into the current framebuffer (viewport [w]x[h]). [snow], [stars], [lights]
     * are the preset's amounts (0 = off); they blend smoothly when presets change.
     */
    fun draw(
        dt: Float, time: Float, w: Int, h: Int, motion: Float,
        snow: Float, stars: Float, lights: Float,
        beat: Float, loud: Float, shimmer: Float, lightLv: FloatArray,
    ) {
        if (prog == 0) return
        val sdt = dt * motion
        val wv = wind(sdt)
        val aspect = w.toFloat() / h
        data.clear()
        var count = 0

        // Snow (always stepped, so it doesn't jump when a preset fades it back in).
        val snowA = snow.coerceIn(0f, 1f)
        val fallBoost = 0.8f + 0.35f * loud
        for (i in 0 until n) {
            fphase[i] += sdt
            frot[i] += fspin[i] * sdt
            val d = fdepth[i]
            fy[i] += ffall[i] * sdt * fallBoost * (1f + abs(wv) * 2f * d)
            fx[i] += (wv * (0.35f + d * 1.1f) + sin(fphase[i] * frate[i]) * fsway[i]) * sdt
            if (fy[i] > 1.04f + fsize[i]) { seed(i, -fsize[i] - rnd.nextFloat() * 0.05f); fx[i] = rnd.nextFloat() * 1.1f - 0.05f }
            if (fx[i] < -0.06f) fx[i] += 1.12f else if (fx[i] > 1.06f) fx[i] -= 1.12f
            if (snowA < 0.01f) continue
            val crystal = fcell[i] > 0.5f
            var a = falpha[i] * snowA
            if (crystal) a *= (0.6f + 0.4f * abs(cos(frot[i] * 3f))) * (1f + 0.3f * beat) // glints as it turns
            // Sprites fill 7/8 of their atlas cell.
            put(fx[i], fy[i], fsize[i] * h / 0.875f, frot[i], a.coerceAtMost(1f), fcell[i], 0f, 1f, 1f, 1f)
            count++
        }

        if (stars > 0.01f) for (i in 0 until STARS) {
            val tw = 0.5f + 0.5f * sin(time * srate[i] + sphase[i])
            val a = (tw * tw * (0.45f + 1.3f * shimmer)).coerceAtMost(1.2f) * stars
            if (a < 0.02f) continue
            put(sx[i], sy[i], ssize[i] * h * (0.75f + 0.35f * tw) / 0.875f, tw * 0.6f, a, 6f, 1f, 0.92f, 0.95f, 1f)
            count++
        }

        if (lights > 0.01f) for (i in 0 until LIGHTS) {
            val fi = i.toFloat()
            val qx = sin(time * 0.045f * (1f + 0.13f * fi) + fi * 2.4f) * 0.78f
            val qy = sin(time * 0.037f * (1f + 0.11f * fi) + fi * 1.7f) * 0.40f
            val r = 0.028f + 0.02f * ((fi * 0.618f) % 1f)
            val c = LIGHT_COLOURS[i % LIGHT_COLOURS.size]
            // The disc is 0.2 of the sprite; the rest is its halo.
            put(0.5f + qx / aspect, 0.5f - qy, r * h / 0.2f, 0f, (0.15f + 0.9f * lightLv[i]) * lights, 5f, 1f, c[0], c[1], c[2])
            count++
        }
        if (count == 0) return

        data.flip()
        GLES30.glUseProgram(prog)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, count * STRIDE * 4, data, GLES30.GL_STREAM_DRAW)
        GLES30.glEnableVertexAttribArray(0); GLES30.glEnableVertexAttribArray(1); GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, STRIDE * 4, 0)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, STRIDE * 4, 16)
        GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, STRIDE * 4, 32)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, atlas)
        GLES30.glUniform1i(locAtlas, 0)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA) // premultiplied; "add" sprites write alpha 0
        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, count)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisableVertexAttribArray(0); GLES30.glDisableVertexAttribArray(1); GLES30.glDisableVertexAttribArray(2)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /** 4x2 cells of 128 px: soft flake, four crystals, tree light, star glint. */
    private fun buildAtlas(): Bitmap {
        val b = Bitmap.createBitmap(512, 256, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        fun cell(i: Int, bmp: Bitmap) {
            c.drawBitmap(bmp, (i % 4) * 128f + 8f, (i / 4) * 128f + 8f, null); bmp.recycle()
        }
        cell(0, SnowSprites.softDot(112))
        for (v in 0 until 4) cell(1 + v, SnowSprites.crystal(112, v))
        // Tree light: a wide soft halo, then a flat disc with a slightly brighter rim (out of focus).
        val lx = 128f + 64f; val ly = 128f + 64f
        c.drawCircle(lx, ly, 60f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(lx, ly, 60f, intArrayOf(0x66FFFFFF, 0x24FFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
        })
        c.drawCircle(lx, ly, 25.6f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(lx, ly, 25.6f, intArrayOf(0x70FFFFFF, 0x80FFFFFF.toInt(), 0xA8FFFFFF.toInt(), 0x00FFFFFF),
                floatArrayOf(0f, 0.75f, 0.9f, 1f), Shader.TileMode.CLAMP)
        })
        // Star glint: four thin rays and a soft core.
        val sx = 256f + 64f; val sy = 128f + 64f; val r = 56f
        val ray = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        for (vertical in listOf(true, false)) {
            val p = Path()
            if (vertical) { p.moveTo(sx, sy - r); p.lineTo(sx + 4f, sy); p.lineTo(sx, sy + r); p.lineTo(sx - 4f, sy) }
            else { p.moveTo(sx - r, sy); p.lineTo(sx, sy - 4f); p.lineTo(sx + r, sy); p.lineTo(sx, sy + 4f) }
            p.close(); c.drawPath(p, ray)
        }
        c.drawCircle(sx, sy, 18f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(sx, sy, 18f, 0xFFFFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP)
        })
        return b
    }

    private fun program(vs: String, fs: String): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
            val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw IllegalStateException("winter shader: " + GLES30.glGetShaderInfoLog(s))
            return s
        }
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glLinkProgram(p)
        val ok = IntArray(1); GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("winter link: " + GLES30.glGetProgramInfoLog(p))
        return p
    }

    private companion object {
        const val FAR = 50; const val MID = 46; const val NEAR = 6
        const val STARS = 36; const val LIGHTS = 10
        const val STRIDE = 11 // floats per sprite: x, y, size, rot, alpha, cell, add, pad, r, g, b
        val LIGHT_COLOURS = arrayOf(
            floatArrayOf(1f, 0.82f, 0.55f), floatArrayOf(1f, 0.22f, 0.18f), floatArrayOf(1f, 0.66f, 0.22f),
            floatArrayOf(0.30f, 0.90f, 0.42f), floatArrayOf(0.45f, 0.68f, 1f),
        )

        const val VS = """#version 300 es
layout(location = 0) in vec4 a0; // x, y (0..1, y down), size (px), rotation
layout(location = 1) in vec4 a1; // alpha, atlas cell, additive, -
layout(location = 2) in vec3 a2; // colour
out float vRot; out float vA; out float vAdd; out vec2 vCell; out vec3 vCol;
void main() {
    gl_Position = vec4(a0.x * 2.0 - 1.0, 1.0 - a0.y * 2.0, 0.0, 1.0);
    gl_PointSize = a0.z;
    vRot = a0.w; vA = a1.x; vAdd = a1.z; vCol = a2;
    vCell = vec2(mod(a1.y, 4.0) * 0.25, floor(a1.y / 4.0) * 0.5);
}"""

        const val FS = """#version 300 es
precision mediump float;
uniform sampler2D atlas;
in float vRot; in float vA; in float vAdd; in vec2 vCell; in vec3 vCol;
out vec4 o;
void main() {
    vec2 p = gl_PointCoord - 0.5;
    float c = cos(vRot), s = sin(vRot);
    p = vec2(c * p.x - s * p.y, s * p.x + c * p.y);
    float inside = step(max(abs(p.x), abs(p.y)), 0.5);
    vec4 t = texture(atlas, vCell + (p + 0.5) * vec2(0.25, 0.5)) * (inside * vA);
    o = vec4(t.rgb * vCol, t.a * (1.0 - vAdd));
}"""
    }
}
