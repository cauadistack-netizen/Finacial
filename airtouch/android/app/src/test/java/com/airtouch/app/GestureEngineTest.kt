package com.airtouch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GestureEngineTest {

    class Fake(override val isPc: Boolean = false) : Output {
        val log = ArrayList<String>()
        var lastMove = floatArrayOf(0f, 0f)
        override fun move(x: Float, y: Float) { lastMove = floatArrayOf(x, y) }
        override fun tap(x: Float, y: Float) { log.add("tap") }
        override fun longPress(x: Float, y: Float) { log.add("long") }
        override fun dragStart(x: Float, y: Float) { log.add("dragStart") }
        override fun dragMove(x: Float, y: Float) { if (log.lastOrNull() != "dragMove") log.add("dragMove") }
        override fun dragEnd(x: Float, y: Float) { log.add("dragEnd") }
        override fun autoScroll(v: Float) {
            val e = if (v < 0) "auto-" else if (v > 0) "auto+" else "auto0"
            if (log.lastOrNull() != e) log.add(e)
        }
        override fun autoScrollEnd() { log.add("autoEnd") }
        override fun scrollStep(dir: Int) { log.add("step$dir") }
        override fun nav(n: Nav) { log.add("nav:$n") }
    }

    enum class H { OPEN, PINCH, MID_PINCH, FIST, PEACE }

    /** Mão sintética com o centro da palma perto de (cx, cy). */
    private fun hand(cx: Float, cy: Float, h: H): FloatArray {
        val u = 0.1f
        val p = FloatArray(42)
        fun set(i: Int, x: Float, y: Float) { p[i * 2] = cx + x * u; p[i * 2 + 1] = cy + y * u }
        set(0, 0f, 0.8f)
        val mcp = arrayOf(floatArrayOf(-0.3f, -0.2f), floatArrayOf(-0.1f, -0.25f), floatArrayOf(0.1f, -0.2f), floatArrayOf(0.3f, -0.1f))
        val ext = when (h) {
            H.OPEN -> booleanArrayOf(true, true, true, true)
            H.PINCH -> booleanArrayOf(false, true, true, true)
            H.MID_PINCH -> booleanArrayOf(true, false, true, true)
            H.FIST -> booleanArrayOf(false, false, false, false)
            H.PEACE -> booleanArrayOf(true, true, false, false)
        }
        for (f in 0..3) {
            val base = 5 + f * 4
            val (mx, my) = mcp[f][0] to mcp[f][1]
            set(base, mx, my)
            if (ext[f]) {
                set(base + 1, mx, my - 0.4f); set(base + 2, mx, my - 0.65f); set(base + 3, mx, my - 0.85f)
            } else {
                set(base + 1, mx, my - 0.3f); set(base + 2, mx, my - 0.15f); set(base + 3, mx, my + 0.1f)
            }
        }
        // polegar
        set(1, -0.35f, 0.5f); set(2, -0.5f, 0.3f); set(3, -0.6f, 0.1f); set(4, -0.7f, -0.05f)
        when (h) {
            H.PINCH -> { set(7, -0.42f, -0.5f); set(8, -0.45f, -0.55f); set(4, -0.47f, -0.53f) }
            H.MID_PINCH -> { set(11, -0.18f, -0.55f); set(12, -0.2f, -0.6f); set(4, -0.22f, -0.58f) }
            H.FIST -> set(4, -0.25f, 0.0f)
            else -> {}
        }
        return p
    }

    private var t = 1000L

    private fun feed(e: GestureEngine, ms: Long, cx: Float = 0.5f, cy: Float = 0.5f, h: H = H.OPEN, toX: Float = cx, toY: Float = cy) {
        val start = t
        while (t - start < ms) {
            val k = (t - start).toFloat() / ms
            e.onHand(hand(cx + (toX - cx) * k, cy + (toY - cy) * k, h), 1f, t)
            t += 33
        }
    }

    private fun engine(out: Output) = GestureEngine(out, EngineConfig(mode = Mode.HAND, screenHW = 2f)) {}

    @Test
    fun pinchAndReleaseIsOneTap() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        feed(e, 200, h = H.PINCH)
        feed(e, 300)
        assertEquals(listOf("tap"), o.log)
    }

    @Test
    fun pinchAndMoveDrags() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        feed(e, 500, h = H.PINCH, toX = 0.6f, toY = 0.6f)
        feed(e, 300, cx = 0.6f, cy = 0.6f)
        assertEquals(listOf("dragStart", "dragMove", "dragEnd"), o.log)
    }

    @Test
    fun pinchHoldIsLongPressOnly() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        feed(e, 1000, h = H.PINCH)
        feed(e, 300)
        assertEquals(listOf("long"), o.log)
    }

    @Test
    fun middlePinchScrolls() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        feed(e, 400, h = H.MID_PINCH, toY = 0.3f)   // pinça do meio e sobe a mão
        feed(e, 300, cy = 0.3f)
        assertEquals(listOf("auto0", "auto-", "autoEnd"), o.log)
    }

    @Test
    fun fistHeldStillGoesBackOnce() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        feed(e, 2500, h = H.FIST)
        feed(e, 300)
        assertEquals(listOf("nav:BACK"), o.log)
    }

    @Test
    fun movingFistDoesNothing() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        feed(e, 1200, h = H.FIST, cx = 0.3f, toX = 0.7f)
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun peaceGoesHome() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        feed(e, 1300, h = H.PEACE)
        assertEquals(listOf("nav:HOME"), o.log)
    }

    @Test
    fun openHandOnlyMovesCursor() {
        val o = Fake(true); val e = engine(o)
        feed(e, 1500, cx = 0.4f, toX = 0.6f)
        assertTrue(o.log.toString(), o.log.isEmpty())
        assertTrue(o.lastMove[0] > 0.6f)
    }

    // ------------------------------------------------------------ olhos

    private fun face(tx: Float, ty: Float): FloatArray {
        val p = FloatArray(478 * 2) { 0.5f }
        fun set(i: Int, x: Float, y: Float) { p[i * 2] = x; p[i * 2 + 1] = y }
        val h = 0.3f + 0.4f * tx
        val v = 0.35f + 0.3f * ty
        set(33, 0.40f, 0.46f); set(133, 0.46f, 0.46f); set(468, 0.40f + 0.06f * h, 0.45f + 0.02f * v)
        set(159, 0.43f, 0.45f); set(145, 0.43f, 0.47f)
        set(362, 0.54f, 0.46f); set(263, 0.60f, 0.46f); set(473, 0.54f + 0.06f * h, 0.45f + 0.02f * v)
        set(386, 0.57f, 0.45f); set(374, 0.57f, 0.47f)
        set(234, 0.35f, 0.5f); set(454, 0.65f, 0.5f); set(10, 0.5f, 0.35f); set(152, 0.5f, 0.75f)
        set(1, 0.5f, 0.55f)
        return p
    }

    private val calOrder = arrayOf(0.5f to 0.5f, 0.12f to 0.12f, 0.88f to 0.12f, 0.88f to 0.88f, 0.12f to 0.88f)

    private fun calibrate(e: GestureEngine) {
        val start = t
        while (t - start < 1600L * 5 + 100) {
            val step = ((t - start) / 1600L).toInt().coerceAtMost(4)
            val (x, y) = calOrder[step]
            e.onFace(face(x, y), 0f, 0f, t)
            t += 33
        }
    }

    @Test
    fun eyeCalibrationThenGazeFollows() {
        val o = Fake(true)
        val e = GestureEngine(o, EngineConfig(mode = Mode.EYES)) {}
        calibrate(e)
        repeat(60) { e.onFace(face(0.8f, 0.3f), 0f, 0f, t); t += 33 }
        assertTrue("x=${o.lastMove[0]}", abs(o.lastMove[0] - 0.8f) < 0.05f)
        assertTrue("y=${o.lastMove[1]}", abs(o.lastMove[1] - 0.3f) < 0.05f)
    }

    @Test
    fun longBlinkTapsShortBlinkDoesNot() {
        val o = Fake()
        val e = GestureEngine(o, EngineConfig(mode = Mode.EYES)) {}
        calibrate(e)
        repeat(20) { e.onFace(face(0.5f, 0.5f), 0f, 0f, t); t += 33 }
        repeat(5) { e.onFace(face(0.5f, 0.5f), 0.9f, 0.9f, t); t += 33 }   // piscada normal (~160ms)
        repeat(20) { e.onFace(face(0.5f, 0.5f), 0f, 0f, t); t += 33 }
        assertTrue(o.log.toString(), o.log.isEmpty())
        repeat(20) { e.onFace(face(0.5f, 0.5f), 0.9f, 0.9f, t); t += 33 }  // fechou de propósito (~660ms)
        repeat(5) { e.onFace(face(0.5f, 0.5f), 0f, 0f, t); t += 33 }
        assertEquals(listOf("tap"), o.log)
    }

    @Test
    fun recalibrateRunsCalibrationAgainAndShowsTargetsOnPc() {
        val cals = ArrayList<String>()
        val o = object : Output by Fake(true) {
            override fun showCalibration(x: Float, y: Float, active: Boolean) {
                val s = if (active) "on" else "off"
                if (cals.lastOrNull() != s) cals.add(s)
            }
        }
        val e = GestureEngine(o, EngineConfig(mode = Mode.EYES)) {}
        calibrate(e)
        repeat(5) { e.onFace(face(0.5f, 0.5f), 0f, 0f, t); t += 33 }
        e.recalibrate()
        calibrate(e)
        repeat(5) { e.onFace(face(0.5f, 0.5f), 0f, 0f, t); t += 33 }
        assertEquals(listOf("on", "off", "on", "off"), cals)
    }

    @Test
    fun cursorStuckAtBottomRecentersByItself() {
        val o = Fake(true)
        val e = GestureEngine(o, EngineConfig(mode = Mode.EYES)) {}
        calibrate(e)
        // a pessoa mudou de posição: agora o olhar "normal" cairia bem abaixo da tela
        repeat(30) { e.onFace(face(0.5f, 1.6f), 0f, 0f, t); t += 33 }
        assertTrue("y=${o.lastMove[1]}", o.lastMove[1] > 0.99f)
        repeat(300) { e.onFace(face(0.5f, 1.6f), 0f, 0f, t); t += 33 }
        // olhando só um pouco para cima, o cursor já sai do fundo (antes ficava preso)
        repeat(60) { e.onFace(face(0.5f, 1.3f), 0f, 0f, t); t += 33 }
        assertTrue("y=${o.lastMove[1]}", o.lastMove[1] < 0.85f)
    }

    @Test
    fun edgeScrollOffByDefault() {
        val o = Fake(true)
        val e = GestureEngine(o, EngineConfig(mode = Mode.EYES)) {}
        calibrate(e)
        repeat(90) { e.onFace(face(0.5f, 0.99f), 0f, 0f, t); t += 33 }
        assertTrue(o.log.toString(), o.log.none { it.startsWith("step") })
    }

    @Test
    fun handInCornerOfCameraDoesNotPinCursorToCorner() {
        val o = Fake(true); val e = engine(o)
        feed(e, 1500, cx = 0.85f, cy = 0.85f)          // mão parada no canto da imagem
        assertTrue("${o.lastMove.toList()}", abs(o.lastMove[0] - 0.5f) < 0.05f && abs(o.lastMove[1] - 0.5f) < 0.05f)
        feed(e, 600, cx = 0.85f, cy = 0.85f, toX = 0.75f, toY = 0.75f) // mexe para cima/esquerda
        assertTrue("${o.lastMove.toList()}", o.lastMove[0] < 0.4f && o.lastMove[1] < 0.4f)
    }

    @Test
    fun cursorStaysWhenHandLeavesAndComesBack() {
        val o = Fake(true); val e = engine(o)
        feed(e, 800, cx = 0.4f, toX = 0.55f)
        val x = o.lastMove[0]
        repeat(10) { e.onHand(null, 1f, t); t += 33 }
        feed(e, 800, cx = 0.2f, cy = 0.8f)             // volta em outro lugar da câmera
        assertTrue("${o.lastMove[0]} vs $x", abs(o.lastMove[0] - x) < 0.03f)
    }

    // ------------------------------------------------------------ mãos + olhos se completam

    private fun bothFeed(e: GestureEngine, ms: Long, gaze: Pair<Float, Float>, h: H? = null, cx: Float = 0.5f,
                         toX: Float = cx, blink: Float = 0f) {
        val start = t
        while (t - start < ms) {
            val k = (t - start).toFloat() / ms
            e.onHand(if (h == null) null else hand(cx + (toX - cx) * k, 0.5f, h), 1f, t)
            e.onFace(face(gaze.first, gaze.second), blink, blink, t)
            t += 33
        }
    }

    @Test
    fun bothModeEyesPointHandClicks() {
        val o = Fake(true)
        val e = GestureEngine(o, EngineConfig(mode = Mode.BOTH, screenHW = 0.56f)) {}
        calibrate(e)
        bothFeed(e, 1500, 0.8f to 0.3f)                    // sem mão: o olhar leva o cursor
        assertTrue("${o.lastMove.toList()}", abs(o.lastMove[0] - 0.8f) < 0.06f)
        bothFeed(e, 700, 0.8f to 0.3f, blink = 0.9f)       // piscar NÃO clica neste modo
        bothFeed(e, 300, 0.8f to 0.3f)
        assertTrue(o.log.toString(), o.log.isEmpty())
        bothFeed(e, 600, 0.8f to 0.3f, H.OPEN)             // mão aparece parada
        bothFeed(e, 200, 0.8f to 0.3f, H.PINCH)            // pinça = clique onde o olhar levou
        bothFeed(e, 300, 0.8f to 0.3f, H.OPEN)
        assertEquals(listOf("tap"), o.log)
        assertTrue("${o.lastMove.toList()}", abs(o.lastMove[0] - 0.8f) < 0.08f)
    }

    @Test
    fun bothModeHandFineTunesAndFarLookJumps() {
        val o = Fake(true)
        val e = GestureEngine(o, EngineConfig(mode = Mode.BOTH, screenHW = 0.56f)) {}
        calibrate(e)
        bothFeed(e, 1000, 0.5f to 0.5f)
        bothFeed(e, 600, 0.5f to 0.5f, H.OPEN)
        bothFeed(e, 500, 0.5f to 0.5f, H.OPEN, cx = 0.5f, toX = 0.53f) // mão ajusta um pouco
        val x = o.lastMove[0]
        assertTrue("x=$x", x > 0.52f)
        bothFeed(e, 600, 0.5f to 0.5f, H.OPEN, cx = 0.53f)              // olhar perto: o ajuste fica
        assertTrue("${o.lastMove[0]} vs $x", abs(o.lastMove[0] - x) < 0.02f)
        bothFeed(e, 1200, 0.15f to 0.8f, H.OPEN, cx = 0.53f)            // olhou longe: o cursor vai
        assertTrue("${o.lastMove.toList()}", o.lastMove[0] < 0.25f && o.lastMove[1] > 0.7f)
    }

    @Test
    fun eyesOnlyLongCloseGoesBack() {
        val o = Fake()
        val e = GestureEngine(o, EngineConfig(mode = Mode.EYES)) {}
        calibrate(e)
        repeat(20) { e.onFace(face(0.5f, 0.5f), 0f, 0f, t); t += 33 }
        repeat(55) { e.onFace(face(0.5f, 0.5f), 0.9f, 0.9f, t); t += 33 } // ~1,8s
        repeat(5) { e.onFace(face(0.5f, 0.5f), 0f, 0f, t); t += 33 }
        assertEquals(listOf("nav:BACK"), o.log)
    }
}
