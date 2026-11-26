package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import java.util.Calendar
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** Filtro aesthetic: cor + grão + brilho difuso + vazamento de luz + vinheta + extras de época. */
class Look(
    val name: String,
    val matrix: ColorMatrix?,
    val grain: Float = 0f,
    val glow: Float = 0f,
    val glowTint: Int = Color.WHITE,
    val vignette: Float = 0f,
    val leak: Int = 0,
    val date: Boolean = false,
    val vhs: Boolean = false,
    val rgbSplit: Float = 0f,
    val border: Int = 0,
)

object Looks {
    private fun cm(vararg ops: (ColorMatrix) -> Unit) = ColorMatrix().also { m -> ops.forEach { it(m) } }
    private fun sat(s: Float): (ColorMatrix) -> Unit = { m -> m.postConcat(ColorMatrix().apply { setSaturation(s) }) }
    private fun gain(r: Float, g: Float, b: Float): (ColorMatrix) -> Unit = { m -> m.postConcat(ColorMatrix().apply { setScale(r, g, b, 1f) }) }
    /** Contraste em torno do meio-tom + brilho (em 0..255). */
    private fun contrast(c: Float, bright: Float = 0f): (ColorMatrix) -> Unit = { m ->
        val t = 128f * (1 - c) + bright
        m.postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f)))
    }
    /** Pretos "lavados" (filme): out = in*(1-f) + f*cor. */
    private fun fade(f: Float, r: Int = 40, g: Int = 35, b: Int = 45): (ColorMatrix) -> Unit = { m ->
        m.postConcat(ColorMatrix(floatArrayOf(1 - f, 0f, 0f, 0f, f * r, 0f, 1 - f, 0f, 0f, f * g, 0f, 0f, 1 - f, 0f, f * b, 0f, 0f, 0f, 1f, 0f)))
    }
    private fun sepia(): (ColorMatrix) -> Unit = { m ->
        m.postConcat(ColorMatrix(floatArrayOf(0.393f, 0.769f, 0.189f, 0f, 0f, 0.349f, 0.686f, 0.168f, 0f, 0f, 0.272f, 0.534f, 0.131f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
    }

    val ALL = listOf(
        Look("Original", null),
        Look("Y2K digicam", cm(contrast(1.18f, 6f), gain(0.96f, 1.0f, 1.1f), sat(1.15f)), grain = 0.25f, glow = 0.15f, vignette = 0.25f, date = true),
        Look("Filme 35mm", cm(fade(0.12f, 50, 40, 30), gain(1.06f, 1.0f, 0.9f), contrast(1.05f), sat(0.92f)), grain = 0.45f, vignette = 0.3f, leak = Color.rgb(255, 120, 40)),
        Look("Dreamy", cm(contrast(0.92f, 10f), gain(1.05f, 0.97f, 1.05f), sat(1.05f)), grain = 0.1f, glow = 0.55f, glowTint = Color.rgb(255, 190, 230), vignette = 0.15f),
        Look("Clean girl", cm(contrast(0.95f, 14f), gain(1.04f, 1.0f, 0.95f), sat(0.95f)), glow = 0.25f, glowTint = Color.rgb(255, 235, 215)),
        Look("Cyber", cm(contrast(1.15f), gain(0.9f, 1.0f, 1.15f), sat(1.3f)), glow = 0.3f, glowTint = Color.rgb(255, 60, 220), vignette = 0.35f, rgbSplit = 0.004f, leak = Color.rgb(0, 220, 255)),
        Look("VHS 2000", cm(fade(0.1f), contrast(1.1f), sat(1.25f), gain(1.05f, 0.98f, 1.0f)), grain = 0.35f, vignette = 0.3f, vhs = true, rgbSplit = 0.003f),
        Look("Indie", cm(fade(0.18f, 35, 45, 40), gain(0.97f, 1.04f, 0.95f), sat(0.8f)), grain = 0.3f, vignette = 0.2f),
        Look("Golden hour", cm(gain(1.12f, 1.0f, 0.82f), contrast(1.05f, 4f), sat(1.1f)), glow = 0.35f, glowTint = Color.rgb(255, 200, 120), leak = Color.rgb(255, 160, 60), vignette = 0.2f),
        Look("Noir", cm(sat(0f), contrast(1.3f, -6f)), grain = 0.4f, vignette = 0.45f),
        Look("Sépia", cm(sepia(), contrast(1.05f), fade(0.08f)), grain = 0.35f, vignette = 0.35f),
        Look("Lomo", cm(sat(1.4f), contrast(1.2f), gain(1.0f, 1.05f, 0.95f)), vignette = 0.6f),
        Look("Polaroid", cm(fade(0.14f, 60, 50, 45), gain(1.04f, 1.02f, 0.95f), sat(0.9f)), grain = 0.2f, glow = 0.2f, border = Color.rgb(250, 248, 240)),
        Look("Rosé", cm(gain(1.08f, 0.95f, 1.04f), contrast(0.97f, 8f), sat(1.05f)), glow = 0.35f, glowTint = Color.rgb(255, 170, 200), grain = 0.15f),
        Look("Glitter", cm(contrast(1.08f, 4f), sat(1.15f)), glow = 0.6f, glowTint = Color.rgb(255, 230, 255), grain = 0.2f, vignette = 0.2f),
    )

    // ---- grão (textura de ruído repetida)
    private val grainBmp: Bitmap by lazy {
        val n = 256; val r = Random(5)
        val px = IntArray(n * n) { val v = (128 + r.nextGaussian() * 45).toInt().coerceIn(0, 255); Color.rgb(v, v, v) }
        Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }
    private fun Random.nextGaussian(): Double { var s: Double; var u: Double; var v: Double
        do { u = nextDouble() * 2 - 1; v = nextDouble() * 2 - 1; s = u * u + v * v } while (s >= 1 || s == 0.0)
        return u * kotlin.math.sqrt(-2 * kotlin.math.ln(s) / s) }

    private val dateText: String by lazy {
        val c = Calendar.getInstance()
        "'%02d %d %d".format(c.get(Calendar.YEAR) % 100, c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    }

    /**
     * Desenha [scene] (que desenha a cena em 0..w, 0..h) com o filtro. Em Android 12+ usa
     * RenderNode + desfoque da GPU para o brilho difuso; antes, sem o brilho.
     */
    /** Filtro dosado: [s] 0..1 mistura a cor com a original e escala grão/brilho/vinheta/luz. */
    fun scaled(l: Look, s: Float): Look {
        if (s >= 0.999f) return l
        val m = l.matrix?.let { src ->
            val a = src.array; val id = ColorMatrix().array
            ColorMatrix(FloatArray(20) { id[it] * (1 - s) + a[it] * s })
        }
        return Look(l.name, m, l.grain * s, l.glow * s, l.glowTint, l.vignette * s,
            if (s < 0.25f) 0 else l.leak, l.date, l.vhs && s > 0.3f, l.rgbSplit * s, l.border)
    }

    fun draw(cv: Canvas, look: Look, w: Float, h: Float, t: Float, scene: (Canvas) -> Unit) {
        if (!cv.isHardwareAccelerated) {
            // caminho em software (testes / aparelhos sem GPU no Canvas): cor + sobreposições, sem brilho difuso
            cv.saveLayer(0f, 0f, w, h, Paint().apply { look.matrix?.let { colorFilter = ColorMatrixColorFilter(it) } })
            scene(cv)
            cv.restore()
            overlays(cv, look, w, h, t)
            return
        }
        val node = RenderNode("scene").apply { setPosition(0, 0, w.toInt(), h.toInt()) }
        val rc = node.beginRecording(w.toInt(), h.toInt())
        if (look.rgbSplit > 0f) {
            // separação RGB: canal vermelho deslocado, verde+azul no lugar
            val d = look.rgbSplit * w * (1f + 0.6f * sin(t * 7f))
            val inner = RenderNode("inner").apply { setPosition(0, 0, w.toInt(), h.toInt()) }
            scene(inner.beginRecording(w.toInt(), h.toInt())); inner.endRecording()
            val red = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))) }
            val gb = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))); blendMode = BlendMode.PLUS }
            rc.saveLayer(0f, 0f, w, h, red); rc.translate(-d, 0f); rc.drawRenderNode(inner); rc.restore()
            rc.saveLayer(0f, 0f, w, h, gb); rc.translate(d * 0.3f, 0f); rc.drawRenderNode(inner); rc.restore()
        } else scene(rc)
        node.endRecording()

        // cor
        val colorPaint = Paint().apply { look.matrix?.let { colorFilter = ColorMatrixColorFilter(it) } }
        cv.saveLayer(0f, 0f, w, h, colorPaint)
        cv.drawRenderNode(node)
        // brilho difuso (halation): cena desfocada somada em "screen"
        if (look.glow > 0f && Build.VERSION.SDK_INT >= 31) {
            val g = RenderNode("glow").apply {
                setPosition(0, 0, w.toInt(), h.toInt())
                val r = max(w, h) * 0.025f
                setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
                setUseCompositingLayer(true, Paint().apply {
                    blendMode = BlendMode.SCREEN; alpha = (255 * look.glow * 0.75f).toInt()
                    colorFilter = android.graphics.PorterDuffColorFilter(look.glowTint, android.graphics.PorterDuff.Mode.MULTIPLY)
                })
            }
            g.beginRecording(w.toInt(), h.toInt()).drawRenderNode(node); g.endRecording()
            cv.drawRenderNode(g)
        }
        cv.restore()
        overlays(cv, look, w, h, t)
    }

    /** Brilho difuso em software (para a foto salva): cópia bem reduzida, ampliada suave, somada em "screen". */
    fun softwareGlow(bmp: android.graphics.Bitmap, look: Look) {
        if (look.glow <= 0f) return
        val sw = max(8, bmp.width / 24); val sh = max(8, bmp.height / 24)
        val small = android.graphics.Bitmap.createScaledBitmap(bmp, sw, sh, true)
        val mid = android.graphics.Bitmap.createScaledBitmap(small, sw * 3, sh * 3, true)
        val cv = Canvas(bmp)
        val p = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            blendMode = BlendMode.SCREEN; alpha = (255 * look.glow * 0.6f).toInt().coerceIn(0, 255)
            colorFilter = android.graphics.PorterDuffColorFilter(look.glowTint, android.graphics.PorterDuff.Mode.MULTIPLY)
        }
        cv.drawBitmap(mid, null, android.graphics.RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat()), p)
        small.recycle(); mid.recycle()
    }

    private fun overlays(cv: Canvas, look: Look, w: Float, h: Float, t: Float) {
        // vazamento de luz (canto, respira devagar)
        if (look.leak != 0) {
            val a = (70 + 50 * sin(t * 1.3f)).toInt().coerceIn(0, 255)
            val p = Paint().apply {
                shader = RadialGradient(w * (0.9f + 0.05f * sin(t * 0.7f)), h * 0.1f, max(w, h) * 0.6f,
                    Color.argb(a, Color.red(look.leak), Color.green(look.leak), Color.blue(look.leak)), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                blendMode = BlendMode.SCREEN
            }
            cv.drawRect(0f, 0f, w, h, p)
        }
        // vinheta
        if (look.vignette > 0f) {
            val p = Paint().apply {
                shader = RadialGradient(w / 2, h / 2, max(w, h) * 0.75f, intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb((255 * look.vignette).toInt(), 0, 0, 0)),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            }
            cv.drawRect(0f, 0f, w, h, p)
        }
        // VHS: linhas, faixa de ruído rolando e texto "PLAY"
        if (look.vhs) {
            val line = Paint().apply { color = Color.argb(40, 0, 0, 0) }
            var y = 0f; val step = max(3f, h / 360f)
            while (y < h) { cv.drawRect(0f, y, w, y + step * 0.45f, line); y += step }
            val by = ((t * 0.25f) % 1f) * h * 1.2f - h * 0.1f
            cv.drawRect(0f, by, w, by + h * 0.03f, Paint().apply { color = Color.argb(45, 255, 255, 255); blendMode = BlendMode.SCREEN })
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = w * 0.045f; typeface = Typeface.MONOSPACE; setShadowLayer(w * 0.004f, 0f, 0f, Color.BLACK) }
            cv.drawText("PLAY ▶", w * 0.06f, h * 0.08f, tp)
            val s = (t % 60).toInt()
            cv.drawText("SP 0:00:%02d".format(s), w * 0.06f, h * 0.94f, tp)
        }
        // grão
        if (look.grain > 0f) {
            val r = Random((t * 24).toInt())
            val p = Paint().apply {
                shader = BitmapShader(grainBmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                    setLocalMatrix(android.graphics.Matrix().apply { setScale(max(1f, w / 900f), max(1f, w / 900f)); postTranslate(r.nextFloat() * 256, r.nextFloat() * 256) })
                }
                blendMode = BlendMode.OVERLAY; alpha = (255 * look.grain * 0.5f).toInt()
            }
            cv.drawRect(0f, 0f, w, h, p)
        }
        // data laranja de câmera digital
        if (look.date) {
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(255, 150, 40); textSize = w * 0.05f; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT; setShadowLayer(w * 0.008f, 0f, 0f, Color.argb(200, 255, 90, 0))
            }
            cv.drawText(dateText, w * 0.94f, h * 0.95f, tp)
        }
        if (look.border != 0) {
            val p = Paint().apply { color = look.border }
            val b = w * 0.04f
            cv.drawRect(0f, 0f, w, b, p); cv.drawRect(0f, h - b * 3.5f, w, h, p); cv.drawRect(0f, 0f, b, h, p); cv.drawRect(w - b, 0f, w, h, p)
        }
    }

    @Suppress("unused") private val unused = LinearGradient(0f, 0f, 1f, 1f, 0, 0, Shader.TileMode.CLAMP)
}
