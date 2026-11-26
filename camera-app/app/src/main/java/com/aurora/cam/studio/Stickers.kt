package com.aurora.cam.studio

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Adesivos vetoriais animados (desenhados por código: nítidos em qualquer tamanho).
 * Cada um desenha numa caixa unitária centrada em (0,0), de -0.5 a 0.5, no tempo t (segundos).
 */
class Sticker(val id: String, val pack: String, val name: String, val draw: (Canvas, Float) -> Unit)

object Stickers {
    val PACKS = listOf("Y2K", "Glitch", "Pop", "Girly", "Aesthetic", "Festa")

    private fun fill(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c; style = Paint.Style.FILL }
    private fun stroke(c: Int, w: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c; style = Paint.Style.STROKE; strokeWidth = w; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private fun chrome(y0: Float = -0.5f, y1: Float = 0.5f, shift: Float = 0f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, y0 + shift, 0f, y1 + shift,
            intArrayOf(Color.WHITE, Color.rgb(170, 180, 205), Color.rgb(250, 250, 255), Color.rgb(95, 105, 135), Color.rgb(225, 230, 245)),
            floatArrayOf(0f, 0.35f, 0.5f, 0.68f, 1f), Shader.TileMode.MIRROR)
    }
    private fun grad(a: Int, b: Int, y0: Float = -0.5f, y1: Float = 0.5f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, y0, 0f, y1, a, b, Shader.TileMode.CLAMP)
    }
    private fun text(c: Int, size: Float, bold: Boolean = true, italic: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c; textSize = size * 100f; textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, if (bold && italic) Typeface.BOLD_ITALIC else if (bold) Typeface.BOLD else if (italic) Typeface.ITALIC else Typeface.NORMAL)
    }
    /**
     * Texto na caixa unitária: desenhado em escala 1/100 com fonte 100x maior. Fonte minúscula
     * ampliada depois sai borrada (o sistema rasteriza as letras no tamanho minúsculo).
     */
    private fun Canvas.drawTextU(s: String, x: Float, y: Float, p: Paint) {
        save(); scale(0.01f, 0.01f)
        val q = if (p.style != Paint.Style.FILL && p.strokeWidth < 1f) Paint(p).apply { strokeWidth = p.strokeWidth * 100f } else p
        drawText(s, x * 100f, y * 100f, q)
        restore()
    }
    /** Brilho "neon" feito com traços cada vez mais largos e transparentes (igual em qualquer aparelho). */
    private fun Canvas.glowPath(path: Path, c: Int, r: Float) {
        for ((k, a) in listOf(3f to 0.18f, 2f to 0.28f, 1f to 0.45f)) {
            drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = c; alpha = (Color.alpha(c) * a).toInt(); style = Paint.Style.STROKE; strokeWidth = r * k
                strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
            })
        }
    }

    fun star(n: Int, rOut: Float, rIn: Float, rot: Float = 0f) = Path().apply {
        for (i in 0 until n * 2) {
            val r = if (i % 2 == 0) rOut else rIn
            val a = rot + PI.toFloat() * i / n - PI.toFloat() / 2
            if (i == 0) moveTo(r * cos(a), r * sin(a)) else lineTo(r * cos(a), r * sin(a))
        }
        close()
    }
    /** Brilho de 4 pontas (sparkle) com lados côncavos. */
    fun sparkle(r: Float) = Path().apply {
        moveTo(0f, -r); quadTo(0f, 0f, r, 0f); quadTo(0f, 0f, 0f, r); quadTo(0f, 0f, -r, 0f); quadTo(0f, 0f, 0f, -r); close()
    }
    fun heart(s: Float) = Path().apply {
        moveTo(0f, 0.35f * s)
        cubicTo(-0.55f * s, -0.05f * s, -0.35f * s, -0.5f * s, 0f, -0.22f * s)
        cubicTo(0.35f * s, -0.5f * s, 0.55f * s, -0.05f * s, 0f, 0.35f * s); close()
    }
    private fun pulse(t: Float, f: Float = 1.5f, a: Float = 0.08f) = 1f + a * sin(t * f * 2 * PI.toFloat())
    private fun Canvas.scaled(s: Float, block: Canvas.() -> Unit) { save(); scale(s, s); block(); restore() }
    private fun rnd(i: Int) = ((sin(i * 12.9898 + 78.233) * 43758.5453) % 1.0).let { (it - floor(it)).toFloat() }

    val ALL: List<Sticker> by lazy {
        val l = ArrayList<Sticker>()
        fun add(pack: String, name: String, d: (Canvas, Float) -> Unit) { l += Sticker("$pack:${l.size}", pack, name, d) }

        // ------------------------------------------------------------------ Y2K
        add("Y2K", "Estrela cromada") { c, t ->
            c.scaled(pulse(t, 1.2f, 0.1f)) {
                rotate(t * 25f)
                drawPath(sparkle(0.48f), chrome(shift = (t * 0.3f) % 1f))
                drawPath(sparkle(0.48f), stroke(Color.argb(160, 255, 255, 255), 0.015f))
                drawPath(sparkle(0.2f), fill(Color.argb(220, 255, 255, 255)))
            }
        }
        add("Y2K", "Borboleta") { c, t ->
            val flap = 0.55f + 0.45f * abs(cos(t * 5f))
            val p = grad(Color.rgb(255, 120, 220), Color.rgb(120, 200, 255))
            for (side in listOf(-1f, 1f)) {
                c.save(); c.scale(side * flap, 1f)
                c.drawPath(Path().apply { moveTo(0f, -0.02f); cubicTo(0.2f, -0.45f, 0.55f, -0.4f, 0.45f, -0.05f); cubicTo(0.4f, 0.05f, 0.15f, 0.05f, 0f, 0.02f); close() }, p)
                c.drawPath(Path().apply { moveTo(0f, 0.02f); cubicTo(0.3f, 0.05f, 0.4f, 0.35f, 0.2f, 0.4f); cubicTo(0.1f, 0.42f, 0.02f, 0.2f, 0f, 0.05f); close() }, p)
                c.drawCircle(0.28f, -0.2f, 0.06f, fill(Color.argb(200, 255, 255, 255)))
                c.restore()
            }
            c.drawRoundRect(RectF(-0.03f, -0.25f, 0.03f, 0.3f), 0.03f, 0.03f, fill(Color.rgb(60, 30, 80)))
        }
        add("Y2K", "Coração cromado") { c, t ->
            c.scaled(pulse(t, 1.6f, 0.1f)) {
                drawPath(heart(1.15f), chrome(shift = (t * 0.25f) % 1f))
                drawPath(heart(1.15f), stroke(Color.argb(200, 255, 255, 255), 0.02f))
                drawCircle(-0.18f, -0.18f, 0.06f, fill(Color.argb(230, 255, 255, 255)))
            }
        }
        add("Y2K", "Chama") { c, t ->
            val fl = 1f + 0.06f * sin(t * 13f) + 0.04f * sin(t * 7f)
            c.scaled(1f) {
                scale(1f, fl, 0f, 0.4f)
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, 0.45f, 0f, -0.5f, intArrayOf(Color.rgb(90, 0, 255), Color.rgb(255, 0, 200), Color.rgb(255, 160, 255)), null, Shader.TileMode.CLAMP) }
                drawPath(Path().apply { moveTo(0f, 0.45f); cubicTo(-0.4f, 0.4f, -0.35f, 0f, -0.15f, -0.15f); cubicTo(-0.1f, 0f, 0f, 0f, 0f, -0.1f); cubicTo(0.05f, -0.3f, 0f, -0.4f, 0.05f, -0.5f); cubicTo(0.3f, -0.3f, 0.45f, 0.1f, 0.3f, 0.35f); cubicTo(0.2f, 0.45f, 0.1f, 0.45f, 0f, 0.45f); close() }, p)
            }
        }
        add("Y2K", "Smiley") { c, t ->
            c.rotate(sin(t * 2f) * 15f)
            c.drawCircle(0f, 0f, 0.46f, fill(Color.rgb(255, 225, 40)))
            c.drawCircle(0f, 0f, 0.46f, stroke(Color.rgb(30, 30, 30), 0.03f))
            c.drawOval(RectF(-0.18f, -0.2f, -0.08f, 0.02f), fill(Color.rgb(30, 30, 30)))
            c.drawOval(RectF(0.08f, -0.2f, 0.18f, 0.02f), fill(Color.rgb(30, 30, 30)))
            c.drawArc(RectF(-0.28f, -0.15f, 0.28f, 0.3f), 20f, 140f, false, stroke(Color.rgb(30, 30, 30), 0.04f))
        }
        add("Y2K", "Asas de anjo") { c, t ->
            val a = 6f * sin(t * 3f)
            for (side in listOf(-1f, 1f)) {
                c.save(); c.scale(side, 1f); c.rotate(a, 0.05f, 0f)
                for (k in 0 until 4) {
                    val y = -0.15f + k * 0.11f; val len = 0.42f - k * 0.07f
                    c.drawRoundRect(RectF(0.05f, y, 0.05f + len, y + 0.12f), 0.06f, 0.06f, fill(Color.argb(240, 255, 255, 255)))
                    c.drawRoundRect(RectF(0.05f, y, 0.05f + len, y + 0.12f), 0.06f, 0.06f, stroke(Color.rgb(200, 210, 240), 0.012f))
                }
                c.restore()
            }
        }
        add("Y2K", "Bolha iridescente") { c, t ->
            c.translate(0f, 0.04f * sin(t * 2f))
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = SweepGradient(0f, 0f, intArrayOf(0x66FF88FF.toInt(), 0x6688FFFF, 0x66FFFF88, 0x66FF88FF.toInt()), null) }
            c.save(); c.rotate(t * 40f); c.drawCircle(0f, 0f, 0.45f, p); c.restore()
            c.drawCircle(0f, 0f, 0.45f, stroke(Color.argb(170, 255, 255, 255), 0.015f))
            c.drawArc(RectF(-0.35f, -0.35f, 0.35f, 0.35f), 200f, 60f, false, stroke(Color.argb(230, 255, 255, 255), 0.04f))
        }

        // ------------------------------------------------------------------ Glitch
        add("Glitch", "Janela de erro") { c, t ->
            val jx = if ((t * 8).toInt() % 7 == 0) 0.03f else 0f
            c.translate(jx, 0f)
            c.drawRect(-0.48f, -0.32f, 0.48f, 0.32f, fill(Color.rgb(200, 200, 200)))
            c.drawRect(-0.48f, -0.32f, 0.48f, -0.2f, grad(Color.rgb(0, 0, 140), Color.rgb(20, 90, 210), -0.32f, -0.2f))
            c.drawTextU("error.exe", -0.2f, -0.23f, text(Color.WHITE, 0.08f))
            c.drawRect(0.36f, -0.3f, 0.46f, -0.22f, fill(Color.rgb(200, 200, 200)))
            c.drawTextU("x", 0.41f, -0.235f, text(Color.BLACK, 0.08f))
            c.drawTextU("⚠", -0.32f, 0.05f, text(Color.rgb(230, 170, 0), 0.18f))
            c.drawTextU("too cute", 0.08f, 0.02f, text(Color.BLACK, 0.1f))
            c.drawRect(-0.15f, 0.12f, 0.15f, 0.25f, stroke(Color.BLACK, 0.012f))
            c.drawTextU("OK", 0f, 0.22f, text(Color.BLACK, 0.09f))
        }
        add("Glitch", "Texto glitch") { c, t ->
            val k = (t * 10).toInt()
            val off = if (k % 5 == 0) 0.04f else 0.015f
            val p = text(Color.WHITE, 0.24f, italic = true)
            p.color = Color.argb(200, 255, 0, 80); c.drawTextU("GLITCH", -off, 0.08f, p)
            p.color = Color.argb(200, 0, 230, 255); c.drawTextU("GLITCH", off, 0.08f, p)
            p.color = Color.WHITE; c.drawTextU("GLITCH", 0f, 0.08f, p)
            if (k % 3 == 0) c.drawRect(-0.5f, -0.02f + rnd(k) * 0.1f, 0.5f, 0.01f + rnd(k) * 0.1f, fill(Color.argb(180, 0, 0, 0)))
        }
        add("Glitch", "Blocos de pixel") { c, t ->
            val k = (t * 6).toInt()
            for (i in 0 until 14) {
                val r = rnd(i * 31 + k)
                if (r < 0.3f) continue
                val x = rnd(i * 7) - 0.5f; val y = rnd(i * 13) - 0.5f; val s = 0.06f + rnd(i * 3) * 0.12f
                val col = when (i % 3) { 0 -> Color.rgb(255, 0, 140); 1 -> Color.rgb(0, 230, 255); else -> Color.rgb(140, 255, 0) }
                c.drawRect(x, y, x + s, y + s * 0.6f, fill(col))
            }
        }
        add("Glitch", "Código de barras") { c, t ->
            c.drawRect(-0.48f, -0.25f, 0.48f, 0.3f, fill(Color.WHITE))
            var x = -0.42f; var i = 0
            while (x < 0.42f) { val w = 0.008f + rnd(i) * 0.025f; if (i % 2 == 0) c.drawRect(x, -0.2f, x + w, 0.15f, fill(Color.BLACK)); x += w; i++ }
            c.drawTextU("ANGEL · 2000", 0f, 0.26f, text(Color.BLACK, 0.07f))
            val sy = -0.2f + ((t * 0.6f) % 1f) * 0.35f
            c.drawRect(-0.48f, sy, 0.48f, sy + 0.01f, fill(Color.argb(200, 255, 0, 0)))
        }
        add("Glitch", "Cursor") { c, t ->
            c.translate(0.05f * sin(t * 2f), 0.05f * cos(t * 1.5f))
            val p = Path().apply { moveTo(-0.25f, -0.4f); lineTo(-0.25f, 0.3f); lineTo(-0.08f, 0.15f); lineTo(0.05f, 0.42f); lineTo(0.15f, 0.37f); lineTo(0.02f, 0.1f); lineTo(0.25f, 0.1f); close() }
            c.drawPath(p, fill(Color.WHITE)); c.drawPath(p, stroke(Color.BLACK, 0.025f))
        }
        add("Glitch", "Carregando") { c, t ->
            c.drawRoundRect(RectF(-0.48f, -0.12f, 0.48f, 0.12f), 0.04f, 0.04f, fill(Color.rgb(20, 20, 30)))
            val prog = (t * 0.35f) % 1f
            val n = (prog * 12).toInt()
            for (i in 0 until n) c.drawRect(-0.44f + i * 0.073f, -0.08f, -0.44f + i * 0.073f + 0.06f, 0.08f, fill(Color.rgb(120, 255, 120)))
            c.drawTextU("loading cuteness… ${(prog * 100).toInt()}%", 0f, -0.18f, text(Color.WHITE, 0.07f))
        }
        add("Glitch", "404") { c, t ->
            val off = 0.02f + 0.02f * abs(sin(t * 9f))
            val p = text(Color.WHITE, 0.4f)
            p.color = Color.argb(220, 255, 0, 120); c.drawTextU("404", -off, 0.14f, p)
            p.color = Color.argb(220, 0, 220, 255); c.drawTextU("404", off, 0.14f, p)
            p.color = Color.WHITE; c.drawTextU("404", 0f, 0.14f, p)
            c.drawTextU("crush not found", 0f, 0.3f, text(Color.WHITE, 0.07f))
        }

        // ------------------------------------------------------------------ Pop
        add("Pop", "POW!") { c, t ->
            c.scaled(pulse(t, 2f, 0.07f)) {
                drawPath(star(12, 0.5f, 0.33f, t * 0.3f), fill(Color.rgb(255, 220, 0)))
                drawPath(star(12, 0.5f, 0.33f, t * 0.3f), stroke(Color.BLACK, 0.025f))
                drawPath(star(10, 0.36f, 0.25f), fill(Color.rgb(255, 60, 60)))
                val p = text(Color.WHITE, 0.2f, italic = true); drawTextU("POW!", 0f, 0.07f, p)
                drawTextU("POW!", 0f, 0.07f, p.apply { style = Paint.Style.STROKE; strokeWidth = 0.012f; color = Color.BLACK })
            }
        }
        add("Pop", "WOW") { c, t ->
            c.rotate(sin(t * 3f) * 6f)
            val b = Path().apply { addOval(RectF(-0.46f, -0.32f, 0.46f, 0.22f), Path.Direction.CW); moveTo(-0.1f, 0.18f); lineTo(-0.25f, 0.45f); lineTo(0.08f, 0.2f) }
            c.drawPath(b, fill(Color.WHITE)); c.drawPath(b, stroke(Color.BLACK, 0.025f))
            c.drawTextU("WOW", 0f, 0.0f, text(Color.rgb(255, 40, 140), 0.22f, italic = true))
        }
        add("Pop", "Raio") { c, t ->
            val p = Path().apply { moveTo(0.1f, -0.5f); lineTo(-0.25f, 0.05f); lineTo(-0.02f, 0.05f); lineTo(-0.12f, 0.5f); lineTo(0.28f, -0.08f); lineTo(0.05f, -0.08f); close() }
            if ((t * 4).toInt() % 2 == 0) c.glowPath(p, Color.argb(220, 255, 240, 0), 0.04f)
            c.drawPath(p, fill(Color.rgb(255, 230, 0))); c.drawPath(p, stroke(Color.BLACK, 0.02f))
        }
        add("Pop", "Boca") { c, t ->
            c.scaled(pulse(t, 1f, 0.05f)) {
                val up = Path().apply { moveTo(-0.45f, 0f); cubicTo(-0.25f, -0.25f, -0.08f, -0.25f, 0f, -0.12f); cubicTo(0.08f, -0.25f, 0.25f, -0.25f, 0.45f, 0f); cubicTo(0.2f, 0.02f, -0.2f, 0.02f, -0.45f, 0f); close() }
                val lo = Path().apply { moveTo(-0.45f, 0f); cubicTo(-0.2f, 0.05f, 0.2f, 0.05f, 0.45f, 0f); cubicTo(0.3f, 0.3f, -0.3f, 0.3f, -0.45f, 0f); close() }
                val p = grad(Color.rgb(255, 30, 90), Color.rgb(190, 0, 60))
                drawPath(up, p); drawPath(lo, p)
                drawOval(RectF(-0.12f, 0.08f, 0.05f, 0.14f), fill(Color.argb(200, 255, 255, 255)))
            }
        }
        add("Pop", "Óculos de coração") { c, t ->
            c.translate(0f, 0.02f * sin(t * 4f))
            for (s in listOf(-0.22f, 0.22f)) {
                c.save(); c.translate(s, 0f)
                c.drawPath(heart(0.6f), fill(Color.rgb(255, 40, 120))); c.drawPath(heart(0.6f), stroke(Color.BLACK, 0.02f))
                c.drawCircle(-0.06f, -0.06f, 0.03f, fill(Color.argb(200, 255, 255, 255)))
                c.restore()
            }
            c.drawLine(-0.05f, -0.06f, 0.05f, -0.06f, stroke(Color.BLACK, 0.025f))
        }
        add("Pop", "Halftone") { c, t ->
            val n = 9
            for (i in 0 until n) for (j in 0 until n) {
                val x = -0.45f + i * 0.1125f; val y = -0.45f + j * 0.1125f
                val d = kotlin.math.hypot(x, y); if (d > 0.48f) continue
                val r = 0.05f * (1f - d / 0.5f) * (0.7f + 0.3f * sin(t * 3f - d * 10f))
                c.drawCircle(x, y, r.coerceAtLeast(0.005f), fill(Color.rgb(255, 40, 160)))
            }
        }
        add("Pop", "Estrela pop") { c, t ->
            c.rotate(t * 60f)
            c.drawPath(star(5, 0.5f, 0.22f), fill(Color.rgb(0, 200, 255))); c.drawPath(star(5, 0.5f, 0.22f), stroke(Color.BLACK, 0.025f))
            c.drawCircle(-0.08f, -0.05f, 0.03f, fill(Color.BLACK)); c.drawCircle(0.08f, -0.05f, 0.03f, fill(Color.BLACK))
            c.drawArc(RectF(-0.08f, -0.02f, 0.08f, 0.1f), 20f, 140f, false, stroke(Color.BLACK, 0.02f))
        }

        // ------------------------------------------------------------------ Girly
        add("Girly", "Laço") { c, t ->
            c.rotate(sin(t * 2f) * 5f)
            val p = grad(Color.rgb(255, 170, 205), Color.rgb(240, 90, 150))
            for (s in listOf(-1f, 1f)) {
                c.save(); c.scale(s, 1f)
                c.drawPath(Path().apply { moveTo(0f, 0f); cubicTo(0.15f, -0.35f, 0.5f, -0.3f, 0.45f, 0f); cubicTo(0.5f, 0.3f, 0.15f, 0.3f, 0f, 0f); close() }, p)
                c.drawPath(Path().apply { moveTo(0.03f, 0.05f); lineTo(0.25f, 0.48f); lineTo(0.12f, 0.42f); lineTo(0f, 0.06f); close() }, p)
                c.restore()
            }
            c.drawOval(RectF(-0.08f, -0.09f, 0.08f, 0.09f), fill(Color.rgb(230, 70, 130)))
        }
        add("Girly", "Cereja") { c, t ->
            c.rotate(sin(t * 2.5f) * 8f, 0f, -0.45f)
            c.drawPath(Path().apply { moveTo(-0.18f, 0.12f); quadTo(-0.05f, -0.25f, 0.05f, -0.42f); moveTo(0.2f, 0.1f); quadTo(0.15f, -0.2f, 0.05f, -0.42f) }, stroke(Color.rgb(70, 130, 40), 0.03f))
            c.drawOval(RectF(0.05f, -0.48f, 0.3f, -0.36f), fill(Color.rgb(90, 170, 60)))
            for (x in listOf(-0.18f, 0.2f)) {
                c.drawCircle(x, 0.25f, 0.18f, Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = RadialGradient(x - 0.06f, 0.18f, 0.22f, Color.rgb(255, 60, 80), Color.rgb(160, 0, 30), Shader.TileMode.CLAMP) })
                c.drawCircle(x - 0.07f, 0.18f, 0.035f, fill(Color.argb(210, 255, 255, 255)))
            }
        }
        add("Girly", "Morango") { c, t ->
            c.scaled(pulse(t, 1f, 0.05f)) {
                val body = Path().apply { moveTo(0f, 0.45f); cubicTo(-0.45f, 0.1f, -0.4f, -0.3f, 0f, -0.25f); cubicTo(0.4f, -0.3f, 0.45f, 0.1f, 0f, 0.45f); close() }
                drawPath(body, grad(Color.rgb(255, 90, 110), Color.rgb(210, 20, 60)))
                for (i in 0 until 12) drawOval(RectF(-0.22f + (i % 4) * 0.14f, -0.12f + (i / 4) * 0.15f, -0.2f + (i % 4) * 0.14f, -0.08f + (i / 4) * 0.15f), fill(Color.rgb(255, 235, 140)))
                drawPath(star(5, 0.2f, 0.08f).apply { offset(0f, -0.28f) }, fill(Color.rgb(60, 170, 70)))
            }
        }
        add("Girly", "Coraçõezinhos") { c, t ->
            for (i in 0 until 6) {
                val ph = (t * 0.4f + rnd(i)) % 1f
                val x = (rnd(i * 5) - 0.5f) * 0.8f + 0.05f * sin(t * 2f + i)
                val y = 0.45f - ph * 0.9f
                c.save(); c.translate(x, y); c.scale(0.25f + 0.15f * rnd(i * 9), 0.25f + 0.15f * rnd(i * 9))
                c.drawPath(heart(1f), fill(Color.argb((255 * (1f - ph)).toInt(), 255, 80 + (i * 20) % 100, 160)))
                c.restore()
            }
        }
        add("Girly", "Brilhos") { c, t ->
            for (i in 0 until 5) {
                val x = (rnd(i * 3) - 0.5f) * 0.8f; val y = (rnd(i * 11) - 0.5f) * 0.8f
                val s = (0.06f + 0.12f * rnd(i)) * (0.5f + 0.5f * abs(sin(t * 3f + i * 1.7f)))
                c.save(); c.translate(x, y)
                c.glowPath(sparkle(s), Color.argb(200, 255, 200, 245), 0.025f)
                c.drawPath(sparkle(s), fill(Color.WHITE)); c.restore()
            }
        }
        add("Girly", "Batom") { c, t ->
            c.rotate(-20f + 4f * sin(t * 2f))
            c.drawRoundRect(RectF(-0.14f, 0f, 0.14f, 0.45f), 0.03f, 0.03f, chrome(0f, 0.45f))
            c.drawRect(-0.1f, -0.12f, 0.1f, 0.02f, fill(Color.rgb(40, 40, 50)))
            c.drawPath(Path().apply { moveTo(-0.08f, -0.12f); lineTo(-0.08f, -0.35f); lineTo(0.08f, -0.45f); lineTo(0.08f, -0.12f); close() }, fill(Color.rgb(220, 20, 80)))
        }
        add("Girly", "babe") { c, t ->
            c.translate(0f, 0.03f * sin(t * 2f))
            val p = text(Color.rgb(255, 120, 190), 0.28f, italic = true)
            c.drawTextU("babe", 0f, 0.1f, Paint(p).apply { style = Paint.Style.STROKE; strokeWidth = 0.05f; color = Color.WHITE })
            c.drawTextU("babe", 0f, 0.1f, p)
            c.save(); c.translate(0.36f, -0.12f); c.scale(0.3f, 0.3f); c.drawPath(heart(1f), fill(Color.rgb(255, 60, 140))); c.restore()
        }

        // ------------------------------------------------------------------ Aesthetic
        add("Aesthetic", "Lua e estrelas") { c, t ->
            val m = Path().apply { addCircle(0f, 0f, 0.3f, Path.Direction.CW) }
            val cut = Path().apply { addCircle(0.13f, -0.08f, 0.26f, Path.Direction.CW) }
            m.op(cut, Path.Op.DIFFERENCE)
            c.glowPath(m, Color.argb(200, 255, 240, 190), 0.04f)
            c.drawPath(m, fill(Color.rgb(255, 238, 180)))
            for (i in 0 until 3) {
                val s = 0.05f + 0.03f * abs(sin(t * 2f + i * 2f))
                c.save(); c.translate(0.25f + i * 0.08f, -0.3f + i * 0.2f); c.drawPath(sparkle(s), fill(Color.rgb(255, 245, 210))); c.restore()
            }
        }
        add("Aesthetic", "Nuvem") { c, t ->
            c.translate(0.04f * sin(t * 0.8f), 0f)
            val p = Path().apply {
                addCircle(-0.2f, 0.05f, 0.18f, Path.Direction.CW); addCircle(0.02f, -0.08f, 0.24f, Path.Direction.CW)
                addCircle(0.24f, 0.06f, 0.17f, Path.Direction.CW); addRoundRect(RectF(-0.38f, 0.02f, 0.4f, 0.22f), 0.1f, 0.1f, Path.Direction.CW)
            }
            c.drawPath(p, grad(Color.WHITE, Color.rgb(225, 230, 255), -0.3f, 0.25f))
        }
        add("Aesthetic", "Margarida") { c, t ->
            c.rotate(t * 15f)
            for (i in 0 until 12) { c.save(); c.rotate(i * 30f); c.drawOval(RectF(-0.07f, -0.47f, 0.07f, -0.08f), fill(Color.WHITE)); c.drawOval(RectF(-0.07f, -0.47f, 0.07f, -0.08f), stroke(Color.rgb(230, 230, 230), 0.008f)); c.restore() }
            c.drawCircle(0f, 0f, 0.12f, fill(Color.rgb(255, 200, 40)))
        }
        add("Aesthetic", "Sol retrô") { c, t ->
            c.save()
            c.clipPath(Path().apply { addCircle(0f, 0f, 0.45f, Path.Direction.CW) })
            c.drawRect(-0.5f, -0.5f, 0.5f, 0.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, -0.45f, 0f, 0.45f, intArrayOf(Color.rgb(255, 230, 90), Color.rgb(255, 110, 90), Color.rgb(220, 40, 150)), null, Shader.TileMode.CLAMP) })
            val sh = (t * 0.05f) % 0.1f
            for (k in 0 until 6) { val y = 0.05f + k * 0.07f + sh; c.drawRect(-0.5f, y, 0.5f, y + 0.012f + k * 0.006f, fill(Color.argb(0, 0, 0, 0)).apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR) }) }
            c.restore()
        }
        add("Aesthetic", "Polaroid") { c, t ->
            c.rotate(-6f + 2f * sin(t))
            c.drawRect(-0.38f, -0.46f, 0.38f, 0.46f, fill(Color.rgb(250, 248, 240)))
            c.drawRect(-0.32f, -0.4f, 0.32f, 0.22f, grad(Color.rgb(255, 190, 170), Color.rgb(140, 170, 230), -0.4f, 0.22f))
            c.drawTextU("mood ♡", 0f, 0.36f, text(Color.rgb(60, 60, 70), 0.09f, bold = false, italic = true))
        }
        add("Aesthetic", "Coração xadrez") { c, t ->
            c.scaled(pulse(t, 0.8f, 0.05f)) {
                save(); clipPath(heart(1.2f))
                for (i in -6..6) for (j in -6..6) if ((i + j) % 2 == 0) drawRect(i * 0.08f, j * 0.08f, i * 0.08f + 0.08f, j * 0.08f + 0.08f, fill(Color.rgb(250, 190, 215)))
                    else drawRect(i * 0.08f, j * 0.08f, i * 0.08f + 0.08f, j * 0.08f + 0.08f, fill(Color.WHITE))
                restore()
                drawPath(heart(1.2f), stroke(Color.rgb(235, 120, 170), 0.02f))
            }
        }
        add("Aesthetic", "Borboleta traço") { c, t ->
            val flap = 0.6f + 0.4f * abs(cos(t * 3f))
            val p = stroke(Color.WHITE, 0.018f)
            for (s in listOf(-1f, 1f)) {
                c.save(); c.scale(s * flap, 1f)
                c.drawPath(Path().apply { moveTo(0f, -0.02f); cubicTo(0.2f, -0.45f, 0.55f, -0.4f, 0.45f, -0.05f); cubicTo(0.4f, 0.05f, 0.15f, 0.05f, 0f, 0.02f) }, p)
                c.drawPath(Path().apply { moveTo(0f, 0.02f); cubicTo(0.3f, 0.05f, 0.4f, 0.35f, 0.2f, 0.4f); cubicTo(0.1f, 0.42f, 0.02f, 0.2f, 0f, 0.05f) }, p)
                c.restore()
            }
            c.drawLine(0f, -0.25f, 0f, 0.3f, p)
        }

        // ------------------------------------------------------------------ Festa (DJ)
        add("Festa", "Globo de espelhos") { c, t ->
            c.drawLine(0f, -0.5f, 0f, -0.38f, stroke(Color.rgb(180, 180, 190), 0.015f))
            c.save(); c.clipPath(Path().apply { addCircle(0f, 0.04f, 0.38f, Path.Direction.CW) })
            val rows = 9; val ph = t * 0.6f
            for (r in 0 until rows) {
                val y0 = -0.34f + r * 0.085f
                for (k in 0 until 12) {
                    val a = (k / 12f + ph) % 1f
                    val x = (a - 0.5f) * 0.9f
                    val bright = 120 + (135 * abs(sin((k + r * 3) * 1.3f + t * 4f))).toInt()
                    c.drawRect(x, y0, x + 0.07f, y0 + 0.075f, fill(Color.rgb(bright, bright, (bright + 30).coerceAtMost(255))))
                }
            }
            c.restore()
            c.drawCircle(0f, 0.04f, 0.38f, stroke(Color.argb(120, 0, 0, 0), 0.01f))
            for (i in 0 until 3) { val s = 0.06f * abs(sin(t * 5f + i * 2f)); c.save(); c.translate(-0.25f + i * 0.22f, -0.15f + i * 0.17f); c.drawPath(sparkle(s), fill(Color.WHITE)); c.restore() }
        }
        add("Festa", "Vinil") { c, t ->
            c.rotate(t * 200f)
            c.drawCircle(0f, 0f, 0.47f, fill(Color.rgb(20, 20, 24)))
            for (k in 1..6) c.drawCircle(0f, 0f, 0.18f + k * 0.045f, stroke(Color.rgb(45, 45, 52), 0.006f))
            c.drawArc(RectF(-0.4f, -0.4f, 0.4f, 0.4f), 300f, 40f, false, stroke(Color.argb(90, 255, 255, 255), 0.05f))
            c.drawCircle(0f, 0f, 0.15f, fill(Color.rgb(255, 50, 150)))
            c.drawCircle(0f, 0f, 0.02f, fill(Color.BLACK))
        }
        add("Festa", "Equalizador") { c, t ->
            for (i in 0 until 9) {
                val h = 0.15f + 0.75f * abs(sin(t * (3f + i * 0.7f) + i))
                val x = -0.45f + i * 0.1f
                c.drawRoundRect(RectF(x, 0.45f - h, x + 0.07f, 0.45f), 0.02f, 0.02f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, 0.45f, 0f, -0.45f, intArrayOf(Color.rgb(0, 255, 200), Color.rgb(255, 0, 200)), null, Shader.TileMode.CLAMP) })
            }
        }
        add("Festa", "Lasers") { c, t ->
            for (i in 0 until 5) {
                val a = -60f + i * 30f + 25f * sin(t * 2f + i)
                val col = if (i % 2 == 0) Color.rgb(0, 255, 120) else Color.rgb(255, 0, 200)
                c.save(); c.translate(0f, 0.45f); c.rotate(a)
                c.glowPath(Path().apply { moveTo(0f, 0f); lineTo(0f, -1f) }, col, 0.02f)
                c.drawLine(0f, 0f, 0f, -1f, stroke(col, 0.018f))
                c.drawLine(0f, 0f, 0f, -1f, stroke(Color.WHITE, 0.008f))
                c.restore()
            }
        }
        add("Festa", "PARTY neon") { c, t ->
            val on = (t * 3).toInt() % 6 != 0
            val col = if (on) Color.rgb(255, 60, 200) else Color.rgb(90, 30, 80)
            val p = text(col, 0.28f, italic = true)
            if (on) for ((wd, al) in listOf(0.07f to 50, 0.045f to 90, 0.025f to 140))
                c.drawTextU("PARTY", 0f, 0.08f, Paint(p).apply { style = Paint.Style.STROKE; strokeWidth = wd; alpha = al; strokeJoin = Paint.Join.ROUND })
            c.drawTextU("PARTY", 0f, 0.08f, p)
            c.drawTextU("PARTY", 0f, 0.08f, Paint(p).apply { style = Paint.Style.STROKE; strokeWidth = 0.012f; color = if (on) Color.WHITE else Color.rgb(140, 60, 120) })
        }
        add("Festa", "Caixa de som") { c, t ->
            val b = 1f + 0.08f * abs(sin(t * 8f))
            c.drawRoundRect(RectF(-0.32f, -0.46f, 0.32f, 0.46f), 0.05f, 0.05f, fill(Color.rgb(30, 30, 38)))
            c.save(); c.translate(0f, 0.13f); c.scale(b, b)
            c.drawCircle(0f, 0f, 0.2f, fill(Color.rgb(60, 60, 70))); c.drawCircle(0f, 0f, 0.2f, stroke(Color.rgb(0, 255, 200), 0.015f)); c.drawCircle(0f, 0f, 0.07f, fill(Color.rgb(20, 20, 25)))
            c.restore()
            c.drawCircle(0f, -0.27f, 0.09f, fill(Color.rgb(60, 60, 70))); c.drawCircle(0f, -0.27f, 0.09f, stroke(Color.rgb(255, 0, 200), 0.012f))
        }
        add("Festa", "Fones") { c, t ->
            c.rotate(sin(t * 4f) * 6f)
            c.drawArc(RectF(-0.38f, -0.42f, 0.38f, 0.3f), 180f, 180f, false, stroke(Color.rgb(240, 240, 250), 0.06f))
            for (s in listOf(-1f, 1f)) {
                c.drawRoundRect(RectF(s * 0.38f - 0.1f, -0.05f, s * 0.38f + 0.1f, 0.3f), 0.06f, 0.06f, fill(Color.rgb(255, 80, 170)))
                c.drawRoundRect(RectF(s * 0.38f - 0.1f, -0.05f, s * 0.38f + 0.1f, 0.3f), 0.06f, 0.06f, stroke(Color.WHITE, 0.015f))
            }
        }
        l
    }

    fun byId(id: String) = ALL.firstOrNull { it.id == id }
}
