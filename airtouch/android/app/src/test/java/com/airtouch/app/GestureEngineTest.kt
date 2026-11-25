package com.airtouch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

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
    }

    enum class H { OPEN, PINCH, FIST }

    /** Mão sintética com a palma perto de (cx, cy). */
    private fun hand(cx: Float, cy: Float, h: H): FloatArray {
        val u = 0.1f
        val p = FloatArray(42)
        fun set(i: Int, x: Float, y: Float) { p[i * 2] = cx + x * u; p[i * 2 + 1] = cy + y * u }
        set(0, 0f, 0.8f)
        val mcp = arrayOf(floatArrayOf(-0.3f, -0.2f), floatArrayOf(-0.1f, -0.25f), floatArrayOf(0.1f, -0.2f), floatArrayOf(0.3f, -0.1f))
        for (f in 0..3) {
            val b = 5 + f * 4
            val mx = mcp[f][0]; val my = mcp[f][1]
            set(b, mx, my)
            if (h == H.FIST) {
                set(b + 1, mx, my - 0.3f); set(b + 2, mx, my - 0.15f); set(b + 3, mx, my + 0.1f)
            } else {
                set(b + 1, mx, my - 0.4f); set(b + 2, mx, my - 0.65f); set(b + 3, mx, my - 0.85f)
            }
        }
        set(1, -0.35f, 0.5f); set(2, -0.6f, 0.4f); set(3, -0.8f, 0.3f)
        when (h) {
            H.OPEN -> set(4, -1.0f, 0.2f)
            H.PINCH -> { set(7, -0.42f, -0.8f); set(8, -0.45f, -0.95f); set(4, -0.47f, -0.93f) }
            H.FIST -> set(4, -0.3f, 0.05f) // polegar por cima do indicador dobrado
        }
        return p
    }

    private var t = 1000L

    private fun feed(e: GestureEngine, ms: Long, h: H = H.OPEN, cx: Float = 0.5f, cy: Float = 0.5f,
                     toX: Float = cx, toY: Float = cy, jitter: Float = 0f) {
        val start = t
        while (t - start < ms) {
            val k = (t - start).toFloat() / ms
            val j = jitter * sin(t / 7.0).toFloat()
            e.onHand(hand(cx + (toX - cx) * k + j, cy + (toY - cy) * k - j, h), 1f, t)
            t += 33
        }
    }

    private fun engine(o: Output, dock: List<DockItem> = emptyList()) =
        GestureEngine(o, EngineConfig(screenHW = 2f, dock = dock)) {}

    @Test
    fun movingHandMovesCursorEvenSlowly() {
        val o = Fake(); val e = engine(o)
        feed(e, 500)
        feed(e, 600, toX = 0.6f)
        assertTrue("rápido x=${o.last[0]}", o.last[0] > 0.65f)
        val x = o.last[0]
        feed(e, 3000, cx = 0.6f, toX = 0.57f)       // bem devagar
        assertTrue("devagar ${o.last[0]} vs $x", o.last[0] < x - 0.01f)
    }

    @Test
    fun jitterDoesNotDrift() {
        val o = Fake(); val e = engine(o)
        feed(e, 500)
        feed(e, 3000, jitter = 0.0012f)
        assertTrue("${o.last.toList()}", abs(o.last[0] - 0.5f) < 0.01f && abs(o.last[1] - 0.5f) < 0.01f)
    }

    @Test
    fun handPositionInCameraDoesNotMatter() {
        val o = Fake(); val e = engine(o)
        feed(e, 1000, cx = 0.85f, cy = 0.85f)
        assertTrue("${o.last.toList()}", abs(o.last[0] - 0.5f) < 0.01f && abs(o.last[1] - 0.5f) < 0.01f)
    }

    @Test
    fun pinchIsTapRightWhereTheCursorWas() {
        val o = Fake(); val e = engine(o)
        feed(e, 500); feed(e, 400, toX = 0.55f); feed(e, 300, cx = 0.55f)
        val x = o.last[0]; val y = o.last[1]
        feed(e, 200, H.PINCH, cx = 0.55f); feed(e, 300, cx = 0.55f)
        assertEquals(listOf("tap"), o.log)
        val at = o.tapAt!!
        assertTrue("${at.toList()} vs $x,$y", abs(at[0] - x) < 0.01f && abs(at[1] - y) < 0.01f)
    }

    @Test
    fun pinchHoldIsLongPress() {
        val o = Fake(); val e = engine(o)
        feed(e, 500); feed(e, 1000, H.PINCH); feed(e, 300)
        assertEquals(listOf("long"), o.log)
    }

    @Test
    fun pinchAndMoveDrags() {
        val o = Fake(); val e = engine(o)
        feed(e, 500); feed(e, 600, H.PINCH, toY = 0.4f); feed(e, 300, cy = 0.4f)
        assertEquals(listOf("dragStart", "dragMove", "dragEnd"), o.log)
    }

    @Test
    fun fistIsNotAPinch() {
        val o = Fake(); val e = engine(o)
        feed(e, 500); feed(e, 1500, H.FIST); feed(e, 300)
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun pinchOnSideButtonDoesTheButtonNotATap() {
        val o = Fake()
        val dock = listOf(DockItem(0.45f, 0.45f, 0.55f, 0.55f, DockAction.BACK, "◀", "VOLTAR"))
        val e = engine(o, dock)
        feed(e, 500); feed(e, 200, H.PINCH); feed(e, 300)
        assertEquals(listOf("nav:BACK"), o.log)
    }

    @Test
    fun holdingScrollButtonRepeats() {
        val o = Fake(true)
        val dock = listOf(DockItem(0.45f, 0.45f, 0.55f, 0.55f, DockAction.SCROLL_DOWN, "▼", "ROLAR"))
        val e = engine(o, dock)
        feed(e, 500); feed(e, 1000, H.PINCH); feed(e, 300)
        assertTrue(o.log.toString(), o.log.size >= 3 && o.log.all { it == "step1" })
    }

    @Test
    fun phoneDockIsOnTheRightEdge() {
        val d = GestureEngine.phoneDock(0.13f, 0.06f)
        assertEquals(4, d.size)
        assertTrue(d.all { it.x1 <= 1f && it.x0 > 0.8f && it.y0 > 0.3f && it.y1 < 0.7f })
    }

    @Test
    fun noisyCameraDoesNothingByItself() {
        val rnd = java.util.Random(7)
        for (shape in listOf(H.OPEN, H.FIST)) {
            val o = Fake(); val e = engine(o)
            repeat(300) {
                val p = hand(0.5f, 0.5f, shape)
                for (i in p.indices) p[i] += (rnd.nextGaussian() * 0.002).toFloat()
                e.onHand(p, 1f, t); t += 33
            }
            assertTrue("$shape: ${o.log}", o.log.isEmpty())
            assertTrue("$shape: ${o.last.toList()}", abs(o.last[0] - 0.5f) < 0.04f && abs(o.last[1] - 0.5f) < 0.04f)
        }
    }
}
