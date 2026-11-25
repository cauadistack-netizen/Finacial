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
        override fun fling(dir: Int) { log.add("fling$dir") }
    }

    /**
     * Mão em "L": indicador para cima, polegar aberto. closed = polegar fechado no indicador.
     * (tx, ty) = ponta do indicador na câmera. A "tela no ar" vai de 0.2 a 0.8 em x e de 0.03 a 0.63 em y.
     */
    private fun hand(tx: Float, ty: Float, closed: Boolean = false, indexUp: Boolean = true): FloatArray {
        val u = 0.1f
        val wx = tx + 0.3f * u; val wy = ty - 0.12f + 1.81f * u
        val p = FloatArray(42)
        fun set(i: Int, x: Float, y: Float) { p[i * 2] = wx + x * u; p[i * 2 + 1] = wy + (y - 0.8f) * u }
        set(0, 0f, 0.8f)
        val mcp = arrayOf(floatArrayOf(-0.3f, -0.2f), floatArrayOf(-0.1f, -0.25f), floatArrayOf(0.1f, -0.2f), floatArrayOf(0.3f, -0.1f))
        for (f in 0..3) {
            val b = 5 + f * 4
            val mx = mcp[f][0]; val my = mcp[f][1]
            set(b, mx, my)
            if (f == 0 && indexUp) {
                set(b + 1, mx, my - 0.4f); set(b + 2, mx, my - 0.65f); set(b + 3, mx, my - 0.85f)
            } else {
                set(b + 1, mx, my - 0.3f); set(b + 2, mx, my - 0.15f); set(b + 3, mx, my + 0.1f)
            }
        }
        set(1, -0.35f, 0.5f); set(2, -0.6f, 0.35f)
        if (closed) { set(3, -0.5f, 0.0f); set(4, -0.42f, -0.35f) }  // polegar fechado no lado do indicador
        else { set(3, -0.8f, 0.15f); set(4, -1.0f, 0.0f) }           // polegar aberto (L)
        return p
    }

    private var t = 1000L

    private fun feed(e: GestureEngine, ms: Long, tx: Float = 0.5f, ty: Float = 0.45f, toX: Float = tx, toY: Float = ty,
                     closed: Boolean = false, indexUp: Boolean = true) {
        val start = t
        while (t - start < ms) {
            val k = (t - start).toFloat() / ms
            e.onHand(hand(tx + (toX - tx) * k, ty + (toY - ty) * k, closed, indexUp), 1f, t)
            t += 33
        }
    }

    private fun engine(o: Output, dock: List<DockItem> = emptyList()) =
        GestureEngine(o, EngineConfig(screenHW = 2f, dock = dock)) {}

    /** Fecha o polegar, mantém holdMs e abre. */
    private fun close(e: GestureEngine, tx: Float = 0.5f, ty: Float = 0.45f, holdMs: Long = 150) {
        feed(e, holdMs, tx, ty, closed = true)
        feed(e, 400, tx, ty)
    }

    @Test
    fun cursorIsWhereTheFingerIs() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        assertTrue("${o.last.toList()}", abs(o.last[0] - 0.5f) < 0.03f && abs(o.last[1] - 0.5f) < 0.03f)
        feed(e, 800, toX = 0.68f); feed(e, 400, tx = 0.68f)
        assertTrue("x=${o.last[0]}", abs(o.last[0] - 0.8f) < 0.04f)
    }

    @Test
    fun closingTheThumbTapsWhereItWasPointing() {
        val o = Fake(); val e = engine(o)
        feed(e, 800, 0.6f, 0.35f)
        val x = o.last[0]; val y = o.last[1]
        close(e, 0.6f, 0.35f)
        assertEquals(listOf("tap"), o.log)
        assertTrue(abs(o.tapAt!![0] - x) < 0.02f && abs(o.tapAt!![1] - y) < 0.02f)
    }

    @Test
    fun keepingTheThumbClosedIsLongPress() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); close(e, holdMs = 900)
        assertEquals(listOf("long"), o.log)
    }

    @Test
    fun closedThumbAndMoveDrags() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); feed(e, 150, closed = true)
        feed(e, 600, toY = 0.3f, closed = true); feed(e, 300, ty = 0.3f)
        assertEquals(listOf("dragStart", "dragMove", "dragEnd"), o.log)
    }

    @Test
    fun handThatShowsUpAlreadyClosedDoesNotTapUntilItOpens() {
        val o = Fake(); val e = engine(o)
        feed(e, 1500, closed = true)
        assertTrue(o.log.toString(), o.log.isEmpty())
        feed(e, 400); close(e)
        assertEquals(listOf("tap"), o.log)
    }

    @Test
    fun fistIsNotATouch() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); feed(e, 1500, closed = true, indexUp = false); feed(e, 300)
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    // ---------------------------------------------------------------- deslizar rápido (feed, reels)

    @Test
    fun fastUpIsNextFastDownIsPrevious() {
        var o = Fake(); var e = engine(o)
        feed(e, 600, ty = 0.5f); feed(e, 200, ty = 0.5f, toY = 0.2f); feed(e, 600, ty = 0.2f)
        assertEquals(listOf("fling1"), o.log)
        o = Fake(); e = engine(o)
        feed(e, 600, ty = 0.2f); feed(e, 200, ty = 0.2f, toY = 0.5f); feed(e, 600, ty = 0.5f)
        assertEquals(listOf("fling-1"), o.log)
    }

    @Test
    fun handComingBackAfterAFlickIsNotTheOppositeFlick() {
        val o = Fake(); val e = engine(o)
        feed(e, 600, ty = 0.5f); feed(e, 200, ty = 0.5f, toY = 0.2f)
        feed(e, 250, ty = 0.2f, toY = 0.5f)          // volta a mão rápido
        feed(e, 600, ty = 0.5f)
        assertEquals(listOf("fling1"), o.log)
    }

    @Test
    fun normalCursorMovesAreNotFlicks() {
        val o = Fake(); val e = engine(o)
        feed(e, 600, ty = 0.55f); feed(e, 900, ty = 0.55f, toY = 0.15f)   // subir em ritmo normal
        feed(e, 200, tx = 0.3f, ty = 0.15f, toX = 0.7f)                     // de lado rápido
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun fastDragWithThumbClosedIsADragNotAFlick() {
        val o = Fake(); val e = engine(o)
        feed(e, 600, ty = 0.5f); feed(e, 150, ty = 0.5f, closed = true)
        feed(e, 200, ty = 0.5f, toY = 0.2f, closed = true); feed(e, 300, ty = 0.2f)
        assertEquals(listOf("dragStart", "dragMove", "dragEnd"), o.log)
    }

    // ---------------------------------------------------------------- gestos de borda (HyperOS)

    private fun edgeSwipe(e: GestureEngine, fx: Float, fy: Float, tx: Float, ty: Float, holdMs: Long = 0) {
        feed(e, 600, fx, fy)
        feed(e, 200, fx, fy, closed = true)
        feed(e, 300, fx, fy, toX = tx, toY = ty, closed = true)
        if (holdMs > 0) feed(e, holdMs, tx, ty, closed = true)
        feed(e, 300, tx, ty)
    }

    @Test
    fun edgeGesturesLikeHyperOS() {
        val cases = listOf(
            floatArrayOf(0.5f, 0.74f, 0.5f, 0.55f, 0f) to "nav:HOME",
            floatArrayOf(0.5f, 0.74f, 0.5f, 0.55f, 700f) to "nav:RECENTS",
            floatArrayOf(0.35f, 0.74f, 0.6f, 0.73f, 0f) to "switch1",
            floatArrayOf(0.21f, 0.45f, 0.4f, 0.45f, 0f) to "nav:BACK",
            floatArrayOf(0.79f, 0.45f, 0.6f, 0.45f, 0f) to "nav:BACK",
            floatArrayOf(0.3f, 0.16f, 0.3f, 0.35f, 0f) to "nav:NOTIFICATIONS",
            floatArrayOf(0.7f, 0.16f, 0.7f, 0.35f, 0f) to "nav:QUICK_SETTINGS"
        )
        for ((c, want) in cases) {
            val o = Fake(); val e = engine(o)
            edgeSwipe(e, c[0], c[1], c[2], c[3], c[4].toLong())
            assertEquals("caso ${c.toList()}", listOf(want), o.log)
        }
    }

    @Test
    fun closingThumbOnEdgeWithoutSlidingIsANormalTap() {
        val o = Fake(); val e = engine(o)
        feed(e, 800, 0.21f, 0.16f); close(e, 0.21f, 0.16f)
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
}
