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
    var party = PartyFx.Style.DIVA
    var bpm = 128f
    var partyIntensity = 1f
    var partyOn = true
    /** Festa também na foto 3D (parallax no ritmo). */
    var partyPhoto = false
    private val partyActive get() = if (isVideo) partyOn else partyPhoto

    val isVideo get() = video != null
    /** Proporção (largura/altura) do conteúdo. */
    val aspect: Float get() = video?.let { it.width.toFloat() / it.height } ?: scene?.let { it.w.toFloat() / it.h } ?: (9f / 16f)

    /** Duração sugerida do MP4 exportado. */
    fun exportSeconds(): Float = if (isVideo) {
        if (partyOn) (60f / bpm) * 32f else video!!.duration
    } else if (partyPhoto) (60f / bpm) * 32f else period * 2f

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** Desenha o quadro do tempo [t] num retângulo 0..w, 0..h. */
    fun draw(cv: Canvas, w: Float, h: Float, t: Float, showSelection: Boolean = false) {
        val pf = if (partyActive) PartyFx.frame(party, t, bpm, partyIntensity) else null
        aura = pf?.sparkle ?: 0f
        val base = Looks.scaled(look, lookStrength)
        val lk = if (pf != null && pf.split > 0f) Look(base.name, base.matrix, base.grain, base.glow, base.glowTint, base.vignette, base.leak, base.date, base.vhs,
            base.rgbSplit + pf.split, base.border) else base
        Looks.draw(cv, lk, w, h, t) { c ->
            // zoom de impacto/diva mirando o ROSTO (na foto 3D) ou o centro (vídeo)
            val fcx = scene?.let { it.pcx * w } ?: (w / 2); val fcy = scene?.let { (it.pcy - it.ph * 0.25f) * h } ?: (h / 2)
            if (pf != null) {
                c.translate(pf.shakeX * w, pf.shakeY * h)
                val s = 1f + pf.punch + pf.faceZoom
                if (s != 1f) c.scale(s, s, fcx, fcy)
            }
            if (isVideo) drawVideo(c, w, h, t, pf)
            else if (pf == null) drawPhoto(c, w, h, t)
            else for (l in pf.layers) {
                // cada camada = a cena 3D num "tempo" remapeado (vai, volta, congela) — rastros coloridos por cima
                if (l.tint != 0 || l.alpha < 0.99f) {
                    val p = Paint().apply {
                        alpha = (255 * l.alpha).toInt().coerceIn(0, 255)
                        if (l.tint != 0) { colorFilter = PorterDuffColorFilter(l.tint, PorterDuff.Mode.MULTIPLY); blendMode = android.graphics.BlendMode.SCREEN }
                    }
                    c.saveLayer(0f, 0f, w, h, p); drawPhoto(c, w, h, max(0f, l.src)); c.restore()
                } else drawPhoto(c, w, h, max(0f, l.src))
            }
            if (pf != null && pf.sparkle > 0.02f) drawSparkles(c, fcx, fcy, w, t, pf.sparkle)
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

    /** Aura da pose (0..1), definida a cada quadro da festa. */
    private var aura = 0f

    private fun drawPhoto(c: Canvas, w: Float, h: Float, t: Float) {
        val sc = scene ?: return
        // na festa a câmera dá uma volta por compasso (4 batidas) e mais ampla: o vai-e-volta aparece
        val party = partyActive
        val u = if (party) ((t / (4f * 60f / bpm)) % 1f) else (t / period) % 1f
        val amt = if (party) amount * 1.5f else amount
        val cam = sc.cam(motion, u, amt)
        sc.drawBg(c, w, h, cam, amt)
        val front = ArrayList<() -> Unit>()
        for (s in stickers) {
            val st = stickerState(sc, s, t)
            val p = sc.toScreen(st[0], st[1], st[3], cam, amt, w, h)
            val draw = { drawSticker(c, s, p[0], p[1], st[2], st[4], w, t) }
            if (st[5] > 0.5f) draw() else front += draw
        }
        if (aura > 0.02f) {
            // aura de diva: silhueta rosa/dourada brilhando atrás de você
            val fx = sc.pcx * w; val fy = (sc.pcy - sc.ph * 0.2f) * h
            for ((k, col) in listOf(1.06f to Color.rgb(255, 120, 210), 1.03f to Color.rgb(255, 225, 150))) {
                c.save(); c.scale(k, k, fx, fy)
                sc.drawPerson(c, w, h, cam, amt, Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = PorterDuffColorFilter(col, PorterDuff.Mode.SRC_IN); alpha = (200 * aura).toInt().coerceIn(0, 255)
                })
                c.restore()
            }
        }
        sc.drawPerson(c, w, h, cam, amt)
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

    /** Explosão de brilhos em volta do rosto (momento "pose" da Diva). */
    private fun drawSparkles(c: Canvas, cx: Float, cy: Float, w: Float, t: Float, a: Float) {
        val sc = scene
        // em volta do ROSTO (≈ 45% da largura da pessoa)
        val rx = ((sc?.pw ?: 0.4f) * w * 0.42f).coerceAtLeast(w * 0.12f); val ry = rx * 1.25f
        for (i in 0 until 18) {
            val ang = i * 2.399f + 0.3f
            val rr = 0.9f + 0.7f * ((i * 0.618f) % 1f)
            val x = cx + kotlin.math.cos(ang) * rx * rr; val y = cy + kotlin.math.sin(ang) * ry * rr
            val tw = 0.5f + 0.5f * sin(t * 9f + i * 1.7f)
            val size = w * (0.03f + 0.045f * ((i * 0.37f) % 1f)) * (0.6f + 0.6f * tw) * a
            val col = if (i % 3 == 0) Color.rgb(255, 215, 120) else if (i % 3 == 1) Color.rgb(255, 170, 230) else Color.WHITE
            c.save(); c.translate(x, y); c.rotate(t * 90f + i * 20f)
            c.drawPath(Stickers.sparkle(size * 1.8f), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; alpha = (90 * a).toInt().coerceIn(0, 255) })
            c.drawPath(Stickers.sparkle(size), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; alpha = (255 * a).toInt().coerceIn(0, 255) })
            c.restore()
        }
    }

    /** Adesivo sob o dedo (de cima para baixo). */
    fun hit(x: Float, y: Float): Placed? = stickers.lastOrNull { val r = RectF(it.lastRect); r.inset(-r.width() * 0.15f, -r.height() * 0.15f); r.contains(x, y) }
}
