package com.aurora.cam.studio

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Adesivo colocado: posição/tamanho normalizados e como ele se mexe em relação a você. */
class Placed(val sticker: Sticker, var x: Float, var y: Float, var size: Float = 0.24f, var rot: Float = 0f, var mode: Mode = Mode.PASS) {
    val phase = (Math.random() * 1.0).toFloat()
    enum class Mode(val label: String) { PASS("Sai de trás"), ORBIT("Órbita"), BACK("Atrás de mim"), FRONT("Na frente"), RAIN("Chuva") }
    /** Onde foi desenhado no último quadro (para tocar e arrastar). */
    val lastRect = RectF()
}

class StudioRenderer {
    var scene: Scene3D? = null
    var video: VideoSource? = null
    var motion = Scene3D.Motion.ORBIT
    var amount = 1f
    var period = 4f
    var look: Look = Looks.ALL[0]
    /** Intensidade do filtro (0..1). */
    var lookStrength = 0.7f
    val stickers = ArrayList<Placed>()
    var selected: Placed? = null
    var party = PartyFx.Style.MIX
    var bpm = 128f
    var partyIntensity = 1f
    var partyOn = true

    val isVideo get() = video != null
    /** Proporção (largura/altura) do conteúdo. */
    val aspect: Float get() = video?.let { it.width.toFloat() / it.height } ?: scene?.let { it.w.toFloat() / it.h } ?: (9f / 16f)

    /** Duração sugerida do MP4 exportado. */
    fun exportSeconds(): Float = if (isVideo) {
        if (partyOn) (60f / bpm) * 32f else video!!.duration
    } else period * 2f

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** Desenha o quadro do tempo [t] num retângulo 0..w, 0..h. */
    fun draw(cv: Canvas, w: Float, h: Float, t: Float, showSelection: Boolean = false) {
        val pf = if (isVideo && partyOn) PartyFx.frame(party, t, bpm, partyIntensity) else null
        val base = Looks.scaled(look, lookStrength)
        val lk = if (pf != null && pf.split > 0f) Look(base.name, base.matrix, base.grain, base.glow, base.glowTint, base.vignette, base.leak, base.date, base.vhs,
            base.rgbSplit + pf.split, base.border) else base
        Looks.draw(cv, lk, w, h, t) { c ->
            if (pf != null && pf.punch > 0f) { val s = 1f + pf.punch; c.scale(s, s, w / 2, h / 2) }
            if (isVideo) drawVideo(c, w, h, t, pf) else drawPhoto(c, w, h, t)
        }
        if (pf != null) {
            if (pf.flash > 0f) cv.drawRect(0f, 0f, w, h, Paint().apply { color = Color.argb((255 * pf.flash).toInt().coerceIn(0, 255), 255, 255, 255) })
            if (pf.dark > 0f) cv.drawRect(0f, 0f, w, h, Paint().apply { color = Color.argb((255 * pf.dark).toInt().coerceIn(0, 255), 0, 0, 0) })
        }
        if (showSelection) selected?.let { s ->
            cv.drawRect(s.lastRect, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = max(2f, w / 300f); color = Color.argb(200, 255, 213, 79)
                pathEffect = android.graphics.DashPathEffect(floatArrayOf(w / 60f, w / 90f), 0f)
            })
        }
    }

    private fun drawVideo(c: Canvas, w: Float, h: Float, t: Float, pf: PartyFx.Frame?) {
        val v = video ?: return
        val layers = pf?.layers ?: listOf(PartyFx.Layer(t, 1f))
        for (l in layers) {
            val b = v.frameAt(max(0f, l.src))
            val p = if (l.tint != 0) Paint(bmpPaint).apply {
                colorFilter = PorterDuffColorFilter(l.tint, PorterDuff.Mode.MULTIPLY); alpha = (255 * l.alpha).toInt().coerceIn(0, 255)
                blendMode = android.graphics.BlendMode.SCREEN
            } else bmpPaint.also { it.alpha = (255 * l.alpha).toInt().coerceIn(0, 255) }
            // preenche cortando o excesso (center-crop)
            val s = max(w / b.width, h / b.height)
            val dw = b.width * s; val dh = b.height * s
            c.drawBitmap(b, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), p)
        }
        bmpPaint.alpha = 255
        for (s in stickers) drawSticker(c, s, s.x * w, s.y * h, 1f, 1f, w, t)
    }

    private fun drawPhoto(c: Canvas, w: Float, h: Float, t: Float) {
        val sc = scene ?: return
        val u = (t / period) % 1f
        val cam = sc.cam(motion, u, amount)
        sc.drawBg(c, w, h, cam, amount)
        val front = ArrayList<() -> Unit>()
        for (s in stickers) {
            val st = stickerState(sc, s, t)
            val p = sc.toScreen(st[0], st[1], st[3], cam, amount, w, h)
            val draw = { drawSticker(c, s, p[0], p[1], st[2], st[4], w, t) }
            if (st[5] > 0.5f) draw() else front += draw
        }
        sc.drawPerson(c, w, h, cam, amount)
        front.forEach { it() }
    }

    /** [x, y, escala, profundidade, opacidade, atrás(1/0)] do adesivo no tempo t. */
    private fun stickerState(sc: Scene3D, s: Placed, t: Float): FloatArray {
        val cyc = t / period + s.phase
        val p = cyc - floor(cyc)
        return when (s.mode) {
            Placed.Mode.FRONT -> floatArrayOf(s.x, s.y, 1f, 0.08f, 1f, 0f)
            Placed.Mode.BACK -> floatArrayOf(s.x, s.y, 1f, 0.55f, 1f, 1f)
            Placed.Mode.ORBIT -> {
                val a = 2 * PI.toFloat() * p
                val rx = max(abs(s.x - sc.pcx), sc.pw * 0.62f)
                val z = sin(a)                             // >0 = na frente
                floatArrayOf(sc.pcx + rx * cos(a), s.y + 0.025f * z, 1f + 0.28f * z, (0.3f - 0.22f * z).coerceIn(0.05f, 0.6f), 1f, if (z < 0f) 1f else 0f)
            }
            Placed.Mode.PASS -> {
                // nasce atrás de você (perto do centro) e sai para a posição escolhida, crescendo
                val e = p * p * (3 - 2 * p)
                val sx = sc.pcx + (s.x - sc.pcx) * 0.12f; val sy = sc.pcy + (s.y - sc.pcy) * 0.3f
                val x = sx + (s.x - sx) * e; val y = sy + (s.y - sy) * e
                val behind = sc.maskAt(x, y) > 0.35f && e < 0.85f
                val a = min(1f, p / 0.08f) * min(1f, (1f - p) / 0.1f)
                floatArrayOf(x, y, 0.45f + 0.7f * e, if (behind) 0.4f else 0.1f, a, if (behind) 1f else 0f)
            }
            Placed.Mode.RAIN -> {
                val y = -0.1f + 1.2f * p
                val behind = (floor(cyc).toInt() + (s.phase * 10).toInt()) % 2 == 0
                floatArrayOf(s.x + 0.03f * sin(t * 2f + s.phase * 6f), y, if (behind) 0.8f else 1.1f, if (behind) 0.6f else 0.08f, 1f, if (behind) 1f else 0f)
            }
        }
    }

    private fun drawSticker(c: Canvas, s: Placed, px: Float, py: Float, scale: Float, alpha: Float, w: Float, t: Float) {
        val size = s.size * w * scale
        s.lastRect.set(px - size / 2, py - size / 2, px + size / 2, py + size / 2)
        if (alpha <= 0.01f) return
        val save = if (alpha < 0.99f) c.saveLayerAlpha(s.lastRect.left - size, s.lastRect.top - size, s.lastRect.right + size, s.lastRect.bottom + size, (255 * alpha).toInt())
        else c.save()
        c.translate(px, py); c.rotate(s.rot); c.scale(size, size)
        try { s.sticker.draw(c, t + s.phase * 3f) } catch (_: Exception) {}
        c.restoreToCount(save)
    }

    /** Adesivo sob o dedo (de cima para baixo). */
    fun hit(x: Float, y: Float): Placed? = stickers.lastOrNull { val r = RectF(it.lastRect); r.inset(-r.width() * 0.15f, -r.height() * 0.15f); r.contains(x, y) }
}
