package com.aurora.cam.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.aurora.cam.ui.Y2K
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Linha do tempo do post:
 *  - vídeo: tira de quadros do vídeo inteiro com as alças de corte (início/fim do trecho);
 *  - régua do post com a agulha (toque/arraste para ir a um ponto; a prévia pausa ali);
 *  - uma faixa por figurinha/texto: arraste as pontas para quando entra e sai, o meio para mover;
 *  - faixa da música (se tiver).
 */
class TimelineView(ctx: Context, private val r: StudioRenderer, private val studio: StudioView) : View(ctx) {
    var onSelect: ((Placed) -> Unit)? = null
    var onChange: (() -> Unit)? = null
    var musicLabel: String? = null

    private val d = resources.displayMetrics.density
    private val pad = 14 * d
    private val stripH = 46 * d
    private val rulerH = 24 * d
    private val rowH = 30 * d
    private val thumbs = ArrayList<Bitmap>()

    init {
        r.video?.let { v ->
            // miniaturas da tira (em segundo plano não precisa: são poucas e pequenas)
            val n = 10
            for (i in 0 until n) try {
                val b = v.frameAt(v.duration * (i + 0.5f) / n)
                val h = (stripH).toInt(); val w = max(1, (h * b.width / b.height.toFloat()).toInt())
                thumbs += Bitmap.createScaledBitmap(b, w, h, true)
            } catch (_: Exception) {}
        }
    }

    private val L get() = r.exportSeconds().coerceAtLeast(0.5f)
    private val top0 get() = if (r.isVideo) stripH + 10 * d else 0f
    private val rows get() = r.stickers.size + (if (musicLabel != null) 1 else 0)

    override fun onMeasure(wm: Int, hm: Int) {
        setMeasuredDimension(MeasureSpec.getSize(wm), (top0 + rulerH + rows * rowH + 8 * d).toInt())
    }

    private fun xOfPost(t: Float) = pad + (width - 2 * pad) * (t / L).coerceIn(0f, 1f)
    private fun postOfX(x: Float) = ((x - pad) / (width - 2 * pad)).coerceIn(0f, 1f) * L
    private fun xOfSrc(t: Float) = pad + (width - 2 * pad) * (t / (r.video?.duration ?: 1f)).coerceIn(0f, 1f)
    private fun srcOfX(x: Float) = ((x - pad) / (width - 2 * pad)).coerceIn(0f, 1f) * (r.video?.duration ?: 1f)

    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 11 * d }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        // ---- tira do vídeo com o trecho escolhido
        r.video?.let { v ->
            val inner = RectF(pad, 0f, w - pad, stripH)
            c.save(); c.clipRect(inner)
            var x = pad; var k = 0
            while (x < w - pad && thumbs.isNotEmpty()) { val b = thumbs[min(thumbs.size - 1, (k * thumbs.size * thumbs[0].width / (w - 2 * pad)).toInt())]; c.drawBitmap(b, x, 0f, null); x += b.width; k++ }
            c.restore()
            val a = xOfSrc(r.trimA); val b = xOfSrc(min(r.trimB, v.duration))
            val shade = Paint().apply { color = Color.argb(170, 0, 0, 0) }
            c.drawRect(pad, 0f, a, stripH, shade); c.drawRect(b, 0f, w - pad, stripH, shade)
            val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; color = Y2K.PINK }
            c.drawRoundRect(RectF(a, 1.5f * d, b, stripH - 1.5f * d), 6 * d, 6 * d, frame)
            val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Y2K.PINK }
            c.drawRoundRect(RectF(a - 7 * d, 0f, a + 3 * d, stripH), 4 * d, 4 * d, handle)
            c.drawRoundRect(RectF(b - 3 * d, 0f, b + 7 * d, stripH), 4 * d, 4 * d, handle)
            // onde a prévia está no vídeo de origem
            val sx = xOfSrc(r.currentSrcT)
            c.drawRect(sx - d, 0f, sx + d, stripH, Paint().apply { color = Color.WHITE })
        }
        // ---- régua do post
        val ry = top0
        c.drawRect(pad, ry + rulerH / 2 - d, w - pad, ry + rulerH / 2 + d, Paint().apply { color = Color.argb(90, 255, 255, 255) })
        val step = if (L > 40) 10 else if (L > 12) 5 else 1
        var s = 0
        while (s <= L) {
            val x = xOfPost(s.toFloat())
            c.drawRect(x - 0.5f * d, ry + rulerH / 2 - 4 * d, x + 0.5f * d, ry + rulerH / 2 + 4 * d, text)
            if (s % (step * 2) == 0 || step >= 5) c.drawText("${s}s", x + 2 * d, ry + rulerH / 2 - 5 * d, text)
            s += step
        }
        // ---- faixas
        var y = ry + rulerH
        for (st in r.stickers) {
            val a = xOfPost(st.tIn); val b = xOfPost(min(st.tOut, L))
            val sel = st === r.selected
            val bar = RectF(a, y + 4 * d, b, y + rowH - 4 * d)
            c.drawRoundRect(bar, 8 * d, 8 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (sel) Y2K.PINK else Color.argb(150, 185, 139, 255) })
            c.drawRoundRect(RectF(a, bar.top, a + 6 * d, bar.bottom), 3 * d, 3 * d, Paint().apply { color = Color.WHITE })
            c.drawRoundRect(RectF(b - 6 * d, bar.top, b, bar.bottom), 3 * d, 3 * d, Paint().apply { color = Color.WHITE })
            val name = (if (st.sticker.id.startsWith("txt:")) "Aa " else "✦ ") + st.sticker.name.take(18) +
                (if (st.attach != Interact.Attach.NONE) "  " + st.attach.label.take(2) else "") + (if (st.thrown) " 🫳" else "")
            c.save(); c.clipRect(bar); c.drawText(name, a + 10 * d, bar.centerY() + 4 * d, text); c.restore()
            y += rowH
        }
        musicLabel?.let {
            val bar = RectF(pad, y + 4 * d, w - pad, y + rowH - 4 * d)
            c.drawRoundRect(bar, 8 * d, 8 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(160, 143, 216, 255) })
            c.drawText("♫ $it", bar.left + 10 * d, bar.centerY() + 4 * d, Paint(text).apply { color = Color.rgb(18, 7, 31) })
        }
        // ---- agulha
        val px = xOfPost(studio.currentTime() % L)
        c.drawRect(px - 1.2f * d, top0, px + 1.2f * d, height.toFloat(), Paint().apply { color = Color.WHITE })
        c.drawCircle(px, top0 + 4 * d, 5 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        if (studio.playing) postInvalidateOnAnimation()
    }

    // ------------------------------------------------------------------ toque
    private var mode = 0           // 1 alça início, 2 alça fim, 3 agulha, 4 ponta entra, 5 ponta sai, 6 mover faixa
    private var target: Placed? = null
    private var downX = 0f; private var a0 = 0f; private var b0 = 0f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x; val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = x; mode = 3; target = null
                if (r.isVideo && y < stripH + 5 * d) {
                    val a = xOfSrc(r.trimA); val b = xOfSrc(min(r.trimB, r.video!!.duration))
                    mode = if (abs(x - a) < abs(x - b)) 1 else 2
                } else if (y > top0 + rulerH) {
                    val i = ((y - top0 - rulerH) / rowH).toInt()
                    val st = r.stickers.getOrNull(i)
                    if (st != null) {
                        target = st; r.selected = st; onSelect?.invoke(st)
                        a0 = st.tIn; b0 = min(st.tOut, L)
                        val xa = xOfPost(a0); val xb = xOfPost(b0)
                        mode = if (abs(x - xa) < 22 * d) 4 else if (abs(x - xb) < 22 * d) 5 else 6
                    }
                }
                if (mode == 3) { studio.pauseAt(postOfX(x)) }
            }
            MotionEvent.ACTION_MOVE -> {
                val dt = postOfX(x) - postOfX(downX)
                when (mode) {
                    1 -> { r.trimA = srcOfX(x).coerceIn(0f, min(r.trimB, r.video!!.duration) - 0.3f); onChange?.invoke() }
                    2 -> { r.trimB = srcOfX(x).coerceIn(r.trimA + 0.3f, r.video!!.duration); onChange?.invoke() }
                    3 -> studio.pauseAt(postOfX(x))
                    4 -> target?.let { it.tIn = (a0 + dt).coerceIn(0f, b0 - 0.2f) }
                    5 -> target?.let { it.tOut = (b0 + dt).coerceIn(a0 + 0.2f, L).let { v -> if (v >= L - 0.05f) Float.MAX_VALUE else v } }
                    6 -> target?.let { val len = b0 - a0; val na = (a0 + dt).coerceIn(0f, L - len); it.tIn = na; it.tOut = if (b0 >= L - 0.05f && dt >= 0f) Float.MAX_VALUE else na + len }
                }
                if (mode == 4 || mode == 6) studio.pauseAt(target!!.tIn + 0.05f)
                if (mode == 5) studio.pauseAt(min(target!!.tOut, L) - 0.05f)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (mode in 1..2) studio.restart(); mode = 0 }
        }
        invalidate(); studio.invalidate()
        return true
    }
}
