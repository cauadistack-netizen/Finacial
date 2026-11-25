package com.airtouch.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * É este serviço que "mexe" no celular: toca, arrasta, volta, vai pro início.
 * Ele também desenha o cursor neon por cima de tudo.
 */
class AirAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AirAccessibilityService? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var overlay: HudView? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager

        val view = HudView(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        runCatching { wm.addView(view, lp) }.onSuccess { overlay = view }
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        instance = null
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
    }

    // ---------------------------------------------------------------
    // Visual
    // ---------------------------------------------------------------

    fun showHud(state: HudState) {
        main.post { overlay?.update(state) }
    }

    fun screenPx(): IntArray {
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            intArrayOf(b.width(), b.height())
        } else {
            val p = Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(p)
            intArrayOf(p.x, p.y)
        }
    }

    // ---------------------------------------------------------------
    // Ações (tudo em coordenadas 0..1)
    // ---------------------------------------------------------------

    private fun px(n: Float, size: Int) = (n * size).coerceIn(2f, (size - 2).toFloat())

    fun tap(nx: Float, ny: Float) = main.post {
        val s = screenPx()
        stroke(Path().apply { moveTo(px(nx, s[0]), px(ny, s[1])) }, 60)
        overlay?.ripple(nx, ny)
    }

    fun longPress(nx: Float, ny: Float) = main.post {
        val s = screenPx()
        stroke(Path().apply { moveTo(px(nx, s[0]), px(ny, s[1])) }, 800)
        overlay?.ripple(nx, ny)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durMs: Long) = main.post {
        val s = screenPx()
        stroke(Path().apply {
            moveTo(px(x1, s[0]), px(y1, s[1]))
            lineTo(px(x2, s[0]), px(y2, s[1]))
        }, durMs)
    }

    fun nav(n: Nav) = main.post {
        performGlobalAction(
            when (n) {
                Nav.BACK -> GLOBAL_ACTION_BACK
                Nav.HOME -> GLOBAL_ACTION_HOME
                Nav.RECENTS -> GLOBAL_ACTION_RECENTS
                Nav.NOTIFICATIONS -> GLOBAL_ACTION_NOTIFICATIONS
                Nav.QUICK_SETTINGS -> GLOBAL_ACTION_QUICK_SETTINGS
            }
        )
    }

    private fun stroke(path: Path, durMs: Long) {
        cancelDrag()
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durMs.coerceAtLeast(1)))
            .build()
        dispatchGesture(g, null, null)
    }

    // ---------------------------------------------------------------
    // Arrastar de verdade: o "dedo" fica encostado e segue a sua mão.
    // Mandamos pedacinhos do traço, um depois do outro, enquanto a pinça dura.
    // ---------------------------------------------------------------

    private var dragActive = false
    private var dragEnding = false
    private var dragInFlight = false
    private var dragStroke: GestureDescription.StrokeDescription? = null
    private var dragX = 0f
    private var dragY = 0f
    private var targetX = 0f
    private var targetY = 0f
    private var dragGen = 0

    fun dragStart(nx: Float, ny: Float) = main.post {
        cancelDrag()
        val s = screenPx()
        dragX = px(nx, s[0]); dragY = px(ny, s[1])
        targetX = dragX; targetY = dragY
        dragActive = true
        dragEnding = false
        val st = GestureDescription.StrokeDescription(Path().apply { moveTo(dragX, dragY) }, 0, 40, true)
        sendSegment(st)
    }

    fun dragMove(nx: Float, ny: Float) = main.post {
        if (!dragActive) return@post
        val s = screenPx()
        targetX = px(nx, s[0]); targetY = px(ny, s[1])
        if (!dragInFlight) nextSegment()
    }

    fun dragEnd(nx: Float, ny: Float) = main.post {
        if (!dragActive) return@post
        val s = screenPx()
        targetX = px(nx, s[0]); targetY = px(ny, s[1])
        dragEnding = true
        if (!dragInFlight) nextSegment()
    }

    private fun cancelDrag() {
        dragActive = false
        dragInFlight = false
        dragStroke = null
        dragGen++
    }

    private fun nextSegment() {
        if (!dragActive) return
        val prev = dragStroke ?: return
        val path = Path().apply {
            moveTo(dragX, dragY)
            if (targetX != dragX || targetY != dragY) lineTo(targetX, targetY)
        }
        val keep = !dragEnding
        val st = try {
            prev.continueStroke(path, 0, 40, keep)
        } catch (e: Exception) {
            cancelDrag(); return
        }
        dragX = targetX; dragY = targetY
        if (!keep) dragActive = false
        sendSegment(st)
    }

    private fun sendSegment(st: GestureDescription.StrokeDescription) {
        dragStroke = st
        dragInFlight = true
        val gen = dragGen
        val ok = dispatchGesture(
            GestureDescription.Builder().addStroke(st).build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    if (gen != dragGen) return
                    dragInFlight = false
                    nextSegment() // segura o dedo no lugar ou segue para o novo ponto
                }

                override fun onCancelled(g: GestureDescription?) {
                    if (gen != dragGen) return
                    cancelDrag()
                }
            },
            main
        )
        if (!ok) cancelDrag()
    }
}
