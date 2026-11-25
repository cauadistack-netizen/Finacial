package com.airtouch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GestureEngineTest {

    class Fake(override val isPc: Boolean = false) : Output {
        val log = ArrayList<String>()
        var last = floatArrayOf(0.5f, 0.5f)
        var tapAt: FloatArray? = null
        override fun move(x: Float, y: Float) { last = floatArrayOf(x, y) }
        override fun tap(x: Float, y: Float) { log.add("tap"); tapAt = floatArrayOf(x, y) }
        override fun longPress(x: Float, y: Float) { log.add("long") }
        override fun dragStart(x: Float, y: Float) { log.add("dragStart") }
        override fun dragMove(x: Float, y: Float) { if (log.lastOrNull() != "dragMove") log.add("dragMove") }
        override fun dragEnd(x: Float, y: Float) { log.add("dragEnd") }
        override fun scrollBegin(x: Float, y: Float) {}
        override fun scrollMove(x: Float, y: Float) {}
        override fun scrollEnd(x: Float, y: Float) {}
        override fun scrollStep(dir: Int) { log.add("step$dir") }
        override fun nav(n: Nav) { log.add("nav:$n") }
        override fun switchApp(dir: Int) { log.add("switch$dir") }
    }

    /**
     * Mão apontando com o indicador. (tx, ty) = onde fica a ponta do dedo na câmera;
     * scale > 1 = mão mais perto da câmera (empurrando); pinch = polegar na ponta do indicador.
     */
    private fun hand(tx: Float, ty: Float, scale: Float = 1f, pinch: Boolean = false): FloatArray {
        val u = 0.1f
        // ponta do indicador em (tx, ty); a mão perto da câmera "abre" a partir do centro da imagem
        // (posições dos testes escritas para o centro da "tela no ar" em y = 0.45; ela agora fica em 0.33)
        val wx = tx + 0.3f * u; val wy = ty - 0.12f + 1.81f * u
        val p = FloatArray(42)
        fun set(i: Int, x: Float, y: Float) {
            p[i * 2] = 0.5f + (wx + x * u - 0.5f) * scale
            p[i * 2 + 1] = 0.5f + (wy + (y - 0.8f) * u - 0.5f) * scale
        }
        set(0, 0f, 0.8f)
        val mcp = arrayOf(floatArrayOf(-0.3f, -0.2f), floatArrayOf(-0.1f, -0.25f), floatArrayOf(0.1f, -0.2f), floatArrayOf(0.3f, -0.1f))
        for (f in 0..3) {
            val b = 5 + f * 4
            val mx = mcp[f][0]; val my = mcp[f][1]
            set(b, mx, my)
            if (f == 0) {
                set(b + 1, mx, my - 0.4f); set(b + 2, mx, my - 0.65f); set(b + 3, mx, my - 0.85f)
            } else {
                set(b + 1, mx, my - 0.3f); set(b + 2, mx, my - 0.15f); set(b + 3, mx, my + 0.1f)
            }
        }
        set(1, -0.35f, 0.5f); set(2, -0.55f, 0.3f); set(3, -0.5f, 0.05f)
        if (pinch) { set(7, -0.4f, -0.8f); set(8, -0.42f, -0.95f); set(4, -0.44f, -0.93f) }
        else set(4, -0.42f, -0.1f) // polegar encostado (jeito normal de apontar)
        return p
    }

    private var t = 1000L

    private fun feed(e: GestureEngine, ms: Long, tx: Float = 0.5f, ty: Float = 0.45f, toX: Float = tx, toY: Float = ty,
                     scale: Float = 1f, toScale: Float = scale, pinch: Boolean = false) {
        val start = t
        while (t - start < ms) {
            val k = (t - start).toFloat() / ms
            e.onHand(hand(tx + (toX - tx) * k, ty + (toY - ty) * k, scale + (toScale - scale) * k, pinch), 1f, t)
            t += 33
        }
    }

    private fun engine(o: Output, dock: List<DockItem> = emptyList(), pinch: Boolean = false) =
        GestureEngine(o, EngineConfig(screenHW = 2f, dock = dock, pinchMode = pinch)) {}

    /** Empurrar o dedo rápido e voltar. */
    private fun push(e: GestureEngine, tx: Float = 0.5f, ty: Float = 0.45f, holdMs: Long = 150) {
        feed(e, 150, tx, ty, scale = 1f, toScale = 1.2f)
        feed(e, holdMs, tx, ty, scale = 1.2f)
        feed(e, 150, tx, ty, scale = 1.2f, toScale = 1f)
        feed(e, 400, tx, ty)
    }

    @Test
    fun cursorIsWhereTheFingerIs() {
        val o = Fake(); val e = engine(o)
        feed(e, 600, tx = 0.5f, ty = 0.45f)                  // centro da "tela no ar"
        assertTrue("${o.last.toList()}", abs(o.last[0] - 0.5f) < 0.03f && abs(o.last[1] - 0.5f) < 0.03f)
        feed(e, 800, tx = 0.5f, toX = 0.68f)                  // dedo para a direita
        feed(e, 400, tx = 0.68f)
        assertTrue("x=${o.last[0]}", abs(o.last[0] - 0.8f) < 0.04f)
        feed(e, 800, tx = 0.68f, ty = 0.45f, toX = 0.3f, toY = 0.25f) // canto de cima à esquerda
        feed(e, 400, tx = 0.3f, ty = 0.25f)
        assertTrue("${o.last.toList()}", o.last[0] < 0.2f && o.last[1] < 0.2f)
    }

    @Test
    fun pushingTheFingerTapsWhereItWasPointing() {
        val o = Fake(); val e = engine(o)
        feed(e, 800, tx = 0.6f, ty = 0.35f)
        val x = o.last[0]; val y = o.last[1]
        push(e, 0.6f, 0.35f)
        assertEquals(listOf("tap"), o.log)
        val at = o.tapAt!!
        assertTrue("${at.toList()} vs $x,$y", abs(at[0] - x) < 0.02f && abs(at[1] - y) < 0.02f)
    }

    @Test
    fun comingCloserSlowlyIsNotATap() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        feed(e, 5000, scale = 1f, toScale = 1.3f)
        feed(e, 5000, scale = 1.3f, toScale = 1f)
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun pushAndHoldIsLongPress() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); push(e, holdMs = 900)
        assertEquals(listOf("long"), o.log)
    }

    @Test
    fun pushAndMoveDrags() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        feed(e, 150, scale = 1f, toScale = 1.2f)
        feed(e, 600, toY = 0.3f, scale = 1.2f)
        feed(e, 200, ty = 0.3f, scale = 1.2f, toScale = 1f)
        assertEquals(listOf("dragStart", "dragMove", "dragEnd"), o.log)
    }

    @Test
    fun pushOnSideButtonDoesTheButton() {
        val o = Fake()
        val e = engine(o, listOf(DockItem(0.45f, 0.45f, 0.55f, 0.55f, DockAction.HOME, "●", "INÍCIO")))
        feed(e, 600); push(e)
        assertEquals(listOf("nav:HOME"), o.log)
    }

    @Test
    fun pinchModeTapsWithPinchAndIgnoresPush() {
        val o = Fake(); val e = engine(o, pinch = true)
        feed(e, 600); push(e)
        assertTrue(o.log.toString(), o.log.isEmpty())
        feed(e, 200, pinch = true); feed(e, 400)
        assertEquals(listOf("tap"), o.log)
    }

    @Test
    fun noisyCameraDoesNothingByItself() {
        val rnd = java.util.Random(7)
        val o = Fake(); val e = engine(o)
        repeat(400) {
            val p = hand(0.5f, 0.45f)
            for (i in p.indices) p[i] += (rnd.nextGaussian() * 0.002).toFloat()
            e.onHand(p, 1f, t); t += 33
        }
        assertTrue(o.log.toString(), o.log.isEmpty())
        assertTrue("${o.last.toList()}", abs(o.last[0] - 0.5f) < 0.03f && abs(o.last[1] - 0.5f) < 0.03f)
    }

    @Test
    fun pushNearTheEdgeIsStillATapNotADrag() {
        val o = Fake(); val e = engine(o)
        feed(e, 800, tx = 0.75f, ty = 0.2f)
        push(e, 0.75f, 0.2f)
        assertEquals(listOf("tap"), o.log)
    }

    // ---------------------------------------------------------------- gestos de borda (HyperOS)
    // "tela no ar": x da tela = (dedo - 0.2) / 0.6 ; y da tela = (dedo - 0.15) / 0.6

    /** Empurra o dedo em (fx, fy), desliza até (tx, ty), segura holdMs e solta. */
    private fun edgeSwipe(e: GestureEngine, fx: Float, fy: Float, tx: Float, ty: Float, holdMs: Long = 0) {
        feed(e, 600, fx, fy)
        feed(e, 150, fx, fy, scale = 1f, toScale = 1.2f)
        feed(e, 100, fx, fy, scale = 1.2f)
        feed(e, 250, fx, fy, toX = tx, toY = ty, scale = 1.2f)
        if (holdMs > 0) feed(e, holdMs, tx, ty, scale = 1.2f)
        feed(e, 150, tx, ty, scale = 1.2f, toScale = 1f)
        feed(e, 300, tx, ty)
    }

    @Test
    fun swipeUpFromBottomGoesHome() {
        val o = Fake(); val e = engine(o)
        edgeSwipe(e, 0.5f, 0.74f, 0.5f, 0.55f)
        assertEquals(listOf("nav:HOME"), o.log)
    }

    @Test
    fun swipeUpFromBottomAndHoldOpensRecents() {
        val o = Fake(); val e = engine(o)
        edgeSwipe(e, 0.5f, 0.74f, 0.5f, 0.55f, holdMs = 700)
        assertEquals(listOf("nav:RECENTS"), o.log)
    }

    @Test
    fun swipeSidewaysOnBottomSwitchesApp() {
        val o = Fake(); val e = engine(o)
        edgeSwipe(e, 0.35f, 0.74f, 0.6f, 0.73f)
        assertEquals(listOf("switch1"), o.log)
    }

    @Test
    fun swipeInFromLeftOrRightGoesBack() {
        for ((from, to) in listOf(0.21f to 0.4f, 0.79f to 0.6f)) {
            val o = Fake(); val e = engine(o)
            edgeSwipe(e, from, 0.45f, to, 0.45f)
            assertEquals("de $from", listOf("nav:BACK"), o.log)
        }
    }

    @Test
    fun swipeDownFromTopOpensNotificationsOrControlCenter() {
        var o = Fake(); var e = engine(o)
        edgeSwipe(e, 0.3f, 0.16f, 0.3f, 0.35f)
        assertEquals(listOf("nav:NOTIFICATIONS"), o.log)
        o = Fake(); e = engine(o)
        edgeSwipe(e, 0.7f, 0.16f, 0.7f, 0.35f)
        assertEquals(listOf("nav:QUICK_SETTINGS"), o.log)
    }

    @Test
    fun tapOnEdgeWithoutSlidingIsANormalTap() {
        val o = Fake(); val e = engine(o)
        feed(e, 800, 0.21f, 0.16f)          // cantinho de cima à esquerda (ex.: seta de voltar de um app)
        push(e, 0.21f, 0.16f)
        assertEquals(listOf("tap"), o.log)
    }

    @Test
    fun dragInTheMiddleIsStillADrag() {
        val o = Fake(); val e = engine(o)
        edgeSwipe(e, 0.5f, 0.45f, 0.5f, 0.3f)
        assertEquals(listOf("dragStart", "dragMove", "dragEnd"), o.log)
    }
}
