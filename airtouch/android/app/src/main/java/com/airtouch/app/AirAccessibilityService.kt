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
        buzz(18)
    }

    fun longPress(nx: Float, ny: Float) = main.post {
        val s = screenPx()
        stroke(Path().apply { moveTo(px(nx, s[0]), px(ny, s[1])) }, 800)
        overlay?.ripple(nx, ny)
        buzz(45)
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durMs: Long) = main.post {
        val s = screenPx()
        stroke(Path().apply {
            moveTo(px(x1, s[0]), px(y1, s[1]))
            lineTo(px(x2, s[0]), px(y2, s[1]))
        }, durMs)
        buzz(12)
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
        buzz(25)
    }

    private fun stroke(path: Path, durMs: Long) {
        cancelLive()
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durMs.coerceAtLeast(1)))
            .build()
        dispatchGesture(g, null, null)
    }

    /** Vibraçãozinha a cada ação (sensação de "encostei"). */
    private fun buzz(ms: Long) {
        runCatching {
            val v = if (Build.VERSION.SDK_INT >= 31) {
                (getSystemService(VIBRATOR_MANAGER_SERVICE) as android.os.VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as android.os.Vibrator
            }
            v.vibrate(android.os.VibrationEffect.createOneShot(ms, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    // ---------------------------------------------------------------
    // Comandos prontos do menu
    // ---------------------------------------------------------------

    fun runCommand(id: String) = main.post {
        buzz(30)
        when (id) {
            "camera" -> launch(Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), null)
            "youtube" -> launchApp("com.google.android.youtube", "https://m.youtube.com")
            "instagram" -> launchApp("com.instagram.android", "https://www.instagram.com")
            "whatsapp" -> launchApp("com.whatsapp", "https://web.whatsapp.com")
            "like" -> doubleTap(0.5f, 0.45f)  // toque duplo no meio: curtir reels/fotos
            "play_pause" -> mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "vol_up" -> volume(android.media.AudioManager.ADJUST_RAISE)
            "vol_down" -> volume(android.media.AudioManager.ADJUST_LOWER)
            "screenshot" -> screenshot()
        }
    }

    private fun launchApp(pkg: String, web: String) {
        val i = packageManager.getLaunchIntentForPackage(pkg)
        launch(i ?: Intent(Intent.ACTION_VIEW, android.net.Uri.parse(web)), web)
    }

    private fun launch(i: Intent, web: String?) {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(i) }.onFailure {
            if (web != null) runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(web)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    private fun doubleTap(nx: Float, ny: Float) {
        cancelLive()
        val s = screenPx()
        val x = px(nx, s[0]); val y = px(ny, s[1])
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 50))
            .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 140, 50))
            .build()
        dispatchGesture(g, null, null)
        overlay?.ripple(nx, ny)
    }

    private fun mediaKey(code: Int) {
        val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
    }

    private fun volume(dir: Int) {
        val am = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, dir, android.media.AudioManager.FLAG_SHOW_UI)
    }

    private fun screenshot() {
        if (Build.VERSION.SDK_INT < 28) return
        // esconde o cursor e o menu para não saírem no print
        overlay?.visibility = android.view.View.INVISIBLE
        main.postDelayed({
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            main.postDelayed({ overlay?.visibility = android.view.View.VISIBLE }, 1200)
        }, 350)
    }

    // ---------------------------------------------------------------
    // Gesto contínuo com 1 ou 2 "dedos": arrastar (1) e zoom (2).
    // Mandamos pedacinhos do traço, um depois do outro, enquanto o gesto dura.
    // ---------------------------------------------------------------

    private var liveActive = false
    private var liveEnding = false
    private var liveInFlight = false
    private var liveStrokes: List<GestureDescription.StrokeDescription>? = null
    private var livePts = arrayOf<FloatArray>()
    private var liveTargets = arrayOf<FloatArray>()
    private var liveGen = 0

    private fun startLive(points: List<FloatArray>) {
        cancelLive()
        livePts = points.map { it.copyOf() }.toTypedArray()
        liveTargets = points.map { it.copyOf() }.toTypedArray()
        liveActive = true
        liveEnding = false
        sendSegment(points.map {
            GestureDescription.StrokeDescription(Path().apply { moveTo(it[0], it[1]) }, 0, 40, true)
        })
    }

    private fun moveLive(targets: List<FloatArray>, end: Boolean) {
        if (!liveActive) return
        for (i in liveTargets.indices) if (i < targets.size) liveTargets[i] = targets[i]
        if (end) liveEnding = true
        if (!liveInFlight) nextSegment()
    }

    fun dragStart(nx: Float, ny: Float) = main.post {
        val s = screenPx()
        startLive(listOf(floatArrayOf(px(nx, s[0]), px(ny, s[1]))))
    }

    fun dragMove(nx: Float, ny: Float) = main.post {
        val s = screenPx()
        moveLive(listOf(floatArrayOf(px(nx, s[0]), px(ny, s[1]))), false)
    }

    fun dragEnd(nx: Float, ny: Float) = main.post {
        val s = screenPx()
        moveLive(listOf(floatArrayOf(px(nx, s[0]), px(ny, s[1]))), true)
    }

    // zoom: dois dedos que se afastam (ampliar) ou se aproximam (diminuir)
    private var zoomCx = 0f
    private var zoomCy = 0f
    private var zoomR0 = 0f

    private fun zoomPoints(r: Float): List<FloatArray> {
        val s = screenPx()
        val rr = r.coerceIn(24f, s[0] * 0.47f)
        return listOf(
            floatArrayOf((zoomCx - rr).coerceIn(2f, s[0] - 2f), zoomCy),
            floatArrayOf((zoomCx + rr).coerceIn(2f, s[0] - 2f), zoomCy)
        )
    }

    fun zoomStart(nx: Float, ny: Float) = main.post {
        val s = screenPx()
        zoomCx = px(nx, s[0]).coerceIn(s[0] * 0.2f, s[0] * 0.8f)
        zoomCy = px(ny, s[1])
        zoomR0 = s[0] * 0.12f
        startLive(zoomPoints(zoomR0))
        buzz(20)
    }

    fun zoomUpdate(scale: Float) = main.post { moveLive(zoomPoints(zoomR0 * scale), false) }

    fun zoomEnd() = main.post { moveLive(emptyList(), true) }

    private fun cancelLive() {
        liveActive = false
        liveInFlight = false
        liveStrokes = null
        liveGen++
    }

    private fun nextSegment() {
        if (!liveActive) return
        val prev = liveStrokes ?: return
        val keep = !liveEnding
        val next = try {
            prev.mapIndexed { i, st ->
                val from = livePts[i]; val to = liveTargets[i]
                val path = Path().apply {
                    moveTo(from[0], from[1])
                    if (to[0] != from[0] || to[1] != from[1]) lineTo(to[0], to[1])
                }
                st.continueStroke(path, 0, 40, keep)
            }
        } catch (e: Exception) {
            cancelLive(); return
        }
        livePts = liveTargets.map { it.copyOf() }.toTypedArray()
        if (!keep) liveActive = false
        sendSegment(next)
    }

    private fun sendSegment(strokes: List<GestureDescription.StrokeDescription>) {
        liveStrokes = strokes
        liveInFlight = true
        val gen = liveGen
        val b = GestureDescription.Builder()
        strokes.forEach { b.addStroke(it) }
        val ok = dispatchGesture(
            b.build(),
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    if (gen != liveGen) return
                    liveInFlight = false
                    nextSegment() // segura os dedos no lugar ou segue para o novo ponto
                }

                override fun onCancelled(g: GestureDescription?) {
                    if (gen != liveGen) return
                    cancelLive()
                }
            },
            main
        )
        if (!ok) cancelLive()
    }
}
