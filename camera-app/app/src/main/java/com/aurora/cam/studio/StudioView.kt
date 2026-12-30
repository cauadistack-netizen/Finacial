package com.aurora.cam.studio

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/** Prévia animada do Studio + toque: arrastar, pinçar (tamanho) e girar adesivos. */
class StudioView(ctx: Context, val r: StudioRenderer) : View(ctx) {
    private var t0 = SystemClock.uptimeMillis()
    /** Se > 0, a prévia recomeça do zero a cada [loopSeconds] (junto com a música). */
    var loopSeconds = 0f
    var onLoop: (() -> Unit)? = null
    fun restart() { t0 = SystemClock.uptimeMillis(); pausedT = null }
    /** Pausado num ponto da linha do tempo (null = tocando). */
    private var pausedT: Float? = null
    val paused get() = pausedT != null
    fun currentTime(): Float = pausedT ?: (SystemClock.uptimeMillis() - t0) / 1000f
    fun pauseAt(t: Float) { pausedT = t.coerceAtLeast(0f); invalidate() }
    fun resume() { pausedT?.let { t0 = SystemClock.uptimeMillis() - (it * 1000).toLong() }; pausedT = null; invalidate() }
    var playing = true
    var onSelect: ((Placed?) -> Unit)? = null
    /** Modo "marcar objeto": arrastar o dedo desenha um retângulo (normalizado) e chama [onRect]. */
    var markMode = false
    var onRect: ((android.graphics.RectF) -> Unit)? = null
    /** Local light tool edits only the photo; stickers, 3D and masks remain unchanged. */
    var lightTap: ((Float, Float) -> Unit)? = null
    var lightMarkers: (() -> Pair<List<LightMarker>, Int>)? = null
    private var markA: FloatArray? = null
    private var markB: FloatArray? = null
    private var cx0 = 0f; private var cy0 = 0f; private var cw = 1f; private var ch = 1f

    init { setBackgroundColor(Color.TRANSPARENT) }

    override fun onDraw(canvas: Canvas) {
        val flatLight = if (lightTap != null) r.flat else null
        val a = flatLight?.let { it.width.toFloat() / it.height } ?: r.aspect
        cw = min(width.toFloat(), height * a); ch = cw / a
        cx0 = (width - cw) / 2; cy0 = (height - ch) / 2
        var t = pausedT ?: (SystemClock.uptimeMillis() - t0) / 1000f
        if (pausedT == null && loopSeconds > 0f && t >= loopSeconds) { restart(); t = 0f; onLoop?.invoke() }
        canvas.save(); canvas.translate(cx0, cy0); canvas.clipRect(0f, 0f, cw, ch)
        if (flatLight != null) {
            canvas.drawBitmap(flatLight, null, android.graphics.RectF(0f, 0f, cw, ch),
                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            val (points, selected) = lightMarkers?.invoke() ?: (emptyList<LightMarker>() to -1)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            for ((i, p) in points.withIndex()) {
                paint.style = android.graphics.Paint.Style.STROKE
                paint.color = if (i == selected) com.aurora.cam.ui.Y2K.PINK else Color.WHITE
                paint.strokeWidth = 2f * resources.displayMetrics.density
                canvas.drawCircle(p.x * cw, p.y * ch, p.radiusInShortEdge * min(cw, ch), paint)
                paint.style = android.graphics.Paint.Style.FILL
                canvas.drawCircle(p.x * cw, p.y * ch, 5f * resources.displayMetrics.density, paint)
            }
        } else r.draw(canvas, cw, ch, t, showSelection = true)
        val ma = markA; val mb = markB
        if (markMode && ma != null && mb != null) canvas.drawRect(kotlin.math.min(ma[0], mb[0]), kotlin.math.min(ma[1], mb[1]), kotlin.math.max(ma[0], mb[0]), kotlin.math.max(ma[1], mb[1]),
            android.graphics.Paint().apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 4f; color = com.aurora.cam.ui.Y2K.PINK })
        canvas.restore()
        if (playing && pausedT == null) postInvalidateOnAnimation()
    }

    private var drag: Placed? = null
    private var vt: android.view.VelocityTracker? = null
    /** Figurinha solta depois de arrastar (para re-prender ao rosto/mão no lugar novo). */
    var onMoved: ((Placed) -> Unit)? = null
    private var lastX = 0f; private var lastY = 0f
    private var startDist = 0f; private var startAng = 0f; private var startSize = 0f; private var startRot = 0f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.getX(0) - cx0; val y = e.getY(0) - cy0
        lightTap?.let { tap ->
            if (e.actionMasked == MotionEvent.ACTION_UP && r.flat != null && x in 0f..cw && y in 0f..ch) {
                tap(x / cw, y / ch)
                performClick()
            }
            invalidate()
            return true
        }
        if (markMode) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { markA = floatArrayOf(x, y); markB = floatArrayOf(x, y) }
                MotionEvent.ACTION_MOVE -> markB = floatArrayOf(x, y)
                MotionEvent.ACTION_UP -> {
                    val a = markA; val b = markB
                    if (a != null && b != null && kotlin.math.abs(a[0] - b[0]) > 20 && kotlin.math.abs(a[1] - b[1]) > 20)
                        onRect?.invoke(android.graphics.RectF(kotlin.math.min(a[0], b[0]) / cw, kotlin.math.min(a[1], b[1]) / ch, kotlin.math.max(a[0], b[0]) / cw, kotlin.math.max(a[1], b[1]) / ch))
                    markA = null; markB = null; markMode = false
                }
            }
            invalidate(); return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                drag = r.hit(x, y); r.selected = drag; onSelect?.invoke(drag)
                drag?.let { s ->
                    // começa de onde ela está agora (jogada/presa: a posição animada)
                    if (s.thrown || s.attach != Interact.Attach.NONE) { s.x = s.lastRect.centerX() / cw; s.y = s.lastRect.centerY() / ch }
                    s.dragging = true
                }
                vt?.recycle(); vt = android.view.VelocityTracker.obtain(); vt?.addMovement(e)
                lastX = x; lastY = y
            }
            MotionEvent.ACTION_POINTER_DOWN -> drag?.let { s ->
                if (e.pointerCount >= 2) {
                    startDist = hypot(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0)); startAng = atan2(e.getY(1) - e.getY(0), e.getX(1) - e.getX(0))
                    startSize = s.size; startRot = s.rot
                }
            }
            MotionEvent.ACTION_MOVE -> drag?.let { s ->
                vt?.addMovement(e)
                if (e.pointerCount >= 2 && startDist > 0f) {
                    val d = hypot(e.getX(1) - e.getX(0), e.getY(1) - e.getY(0)); val ang = atan2(e.getY(1) - e.getY(0), e.getX(1) - e.getX(0))
                    s.size = (startSize * d / startDist).coerceIn(0.05f, 0.9f)
                    s.rot = startRot + Math.toDegrees((ang - startAng).toDouble()).toFloat()
                } else {
                    s.x = (s.x + (x - lastX) / cw).coerceIn(-0.1f, 1.1f); s.y = (s.y + (y - lastY) / ch).coerceIn(-0.1f, 1.1f)
                }
                lastX = x; lastY = y
            }
            MotionEvent.ACTION_POINTER_UP -> { startDist = 0f; lastX = x; lastY = y }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                drag?.let { s ->
                    s.dragging = false
                    vt?.let { v -> v.addMovement(e); v.computeCurrentVelocity(1000)
                        // velocidade do dedo ao soltar = arremesso (em telas por segundo)
                        if (s.thrown) { s.throwVx = (v.xVelocity / cw).coerceIn(-6f, 6f); s.throwVy = (v.yVelocity / ch).coerceIn(-6f, 6f); restart() } }
                    onMoved?.invoke(s)
                }
                vt?.recycle(); vt = null
                drag = null; startDist = 0f
            }
        }
        if (!playing) invalidate()
        return true
    }
}
