package com.airtouch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class GestureEngineTest {

    class Fake(override val isPc: Boolean = true) : Output {
        val log = ArrayList<String>()
        var last = floatArrayOf(0.5f, 0.5f)
        var tapAt: FloatArray? = null
        override fun move(x: Float, y: Float) { last = floatArrayOf(x, y) }
        override fun tap(x: Float, y: Float) { log.add("tap"); tapAt = floatArrayOf(x, y) }
        override fun longPress(x: Float, y: Float) { log.add("long") }
        override fun dragStart(x: Float, y: Float) { log.add("dragStart") }
        override fun dragMove(x: Float, y: Float) { if (log.lastOrNull() != "dragMove") log.add("dragMove") }
        override fun dragEnd(x: Float, y: Float) { log.add("dragEnd") }
        override fun scrollBegin(x: Float, y: Float) { log.add("scrollBegin") }
        override fun scrollMove(x: Float, y: Float) { if (log.lastOrNull() != "scrollMove") log.add("scrollMove") }
        override fun scrollEnd(x: Float, y: Float) { log.add("scrollEnd") }
        override fun scrollStep(dir: Int) { log.add("step$dir") }
        override fun nav(n: Nav) { log.add("nav:$n") }
    }

    /**
     * Formas da mão. POINT = indicador levantado com o polegar aberto (arminha);
     * REST = indicador levantado com o polegar encostado no lado (o jeito normal de apontar);
     * PINCH = polegar na ponta do indicador.
     */
    enum class H { POINT, REST, PINCH, SCROLL, FIST, PALM }

    private fun hand(cx: Float, cy: Float, h: H): FloatArray {
        val u = 0.1f
        val p = FloatArray(42)
        fun set(i: Int, x: Float, y: Float) { p[i * 2] = cx + x * u; p[i * 2 + 1] = cy + y * u }
        set(0, 0f, 0.8f)
        val mcp = arrayOf(floatArrayOf(-0.3f, -0.2f), floatArrayOf(-0.1f, -0.25f), floatArrayOf(0.1f, -0.2f), floatArrayOf(0.3f, -0.1f))
        val ext = when (h) {
            H.POINT, H.REST, H.PINCH -> booleanArrayOf(true, false, false, false)
            H.SCROLL -> booleanArrayOf(true, true, false, false)
            H.FIST -> booleanArrayOf(false, false, false, false)
            H.PALM -> booleanArrayOf(true, true, true, true)
        }
        for (f in 0..3) {
            val b = 5 + f * 4
            val mx = mcp[f][0]; val my = mcp[f][1]
            set(b, mx, my)
            if (ext[f]) {
                set(b + 1, mx, my - 0.4f); set(b + 2, mx, my - 0.65f); set(b + 3, mx, my - 0.85f)
            } else {
                set(b + 1, mx, my - 0.3f); set(b + 2, mx, my - 0.15f); set(b + 3, mx, my + 0.1f)
            }
        }
        set(1, -0.35f, 0.5f); set(2, -0.6f, 0.4f); set(3, -0.8f, 0.3f)
        when (h) {
            H.REST -> set(4, -0.42f, -0.35f)                    // encostado no lado do indicador
            H.FIST -> { set(4, -0.3f, 0.05f) }                  // por cima do indicador dobrado
            H.PINCH -> { set(7, -0.42f, -0.8f); set(8, -0.45f, -0.95f); set(4, -0.47f, -0.93f) }
            else -> set(4, -1.0f, 0.2f)                         // aberto
        }
        return p
    }

    private var t = 1000L

    private fun feed(e: GestureEngine, ms: Long, h: H = H.POINT, cx: Float = 0.5f, cy: Float = 0.5f,
                     toX: Float = cx, toY: Float = cy, jitter: Float = 0f) {
        val start = t
        while (t - start < ms) {
            val k = (t - start).toFloat() / ms
            val j = jitter * sin(t / 7.0).toFloat()
            e.onHand(hand(cx + (toX - cx) * k + j, cy + (toY - cy) * k - j, h), 1f, t)
            t += 33
        }
    }

    private fun engine(o: Output) = GestureEngine(o, EngineConfig(screenHW = 0.56f)) {}

    @Test
    fun pointingMovesCursorAndSlowMovementIsNotLost() {
        val o = Fake(); val e = engine(o)
        feed(e, 500)
        feed(e, 600, toX = 0.6f)
        assertTrue("rápido x=${o.last[0]}", o.last[0] > 0.6f)
        val x = o.last[0]
        feed(e, 3000, cx = 0.6f, toX = 0.63f)          // bem devagar
        assertTrue("devagar ${o.last[0]} vs $x", o.last[0] > x + 0.01f)
    }

    @Test
    fun jitterDoesNotDriftCursor() {
        val o = Fake(); val e = engine(o)
        feed(e, 500)
        val x = o.last[0]; val y = o.last[1]
        feed(e, 3000, jitter = 0.0015f)
        assertTrue("${o.last.toList()}", abs(o.last[0] - x) < 0.01f && abs(o.last[1] - y) < 0.01f)
    }

    @Test
    fun handPositionInCameraDoesNotMatter() {
        val o = Fake(); val e = engine(o)
        feed(e, 1000, cx = 0.85f, cy = 0.85f)
        assertTrue("${o.last.toList()}", abs(o.last[0] - 0.5f) < 0.01f && abs(o.last[1] - 0.5f) < 0.01f)
    }

    @Test
    fun thumbFlickClicksExactlyWhereCursorWas() {
        val o = Fake(); val e = engine(o)
        feed(e, 500, H.REST); feed(e, 400, H.REST, toX = 0.55f); feed(e, 300, H.REST, cx = 0.55f)
        val x = o.last[0]; val y = o.last[1]
        feed(e, 200, H.POINT, cx = 0.55f)   // abre o polegar
        feed(e, 400, H.REST, cx = 0.55f)    // fecha: clique
        assertEquals(listOf("tap"), o.log)
        val at = o.tapAt!!
        assertTrue("${at.toList()} vs $x,$y", abs(at[0] - x) < 0.01f && abs(at[1] - y) < 0.01f)
    }

    @Test
    fun restingThumbOrOpenThumbNeverClicks() {
        for (shape in listOf(H.REST, H.POINT)) {
            val o = Fake(); val e = engine(o)
            feed(e, 3000, shape, toX = 0.6f)
            assertTrue("$shape ${o.log}", o.log.isEmpty())
            assertTrue(o.last[0] > 0.55f) // mas mexe o cursor
        }
    }

    @Test
    fun pinchHoldIsLongPressAndReleaseIsNotAClick() {
        val o = Fake(); val e = engine(o)
        feed(e, 500, H.REST); feed(e, 900, H.PINCH); feed(e, 600, H.REST)
        assertEquals(listOf("long"), o.log)
    }

    @Test
    fun pinchAndMoveDragsWithoutExtraClick() {
        val o = Fake(); val e = engine(o)
        feed(e, 500, H.REST); feed(e, 250, H.PINCH)
        feed(e, 600, H.PINCH, toX = 0.6f)
        feed(e, 600, H.REST, cx = 0.6f)
        assertEquals(listOf("dragStart", "dragMove", "dragEnd"), o.log)
    }

    @Test
    fun closingHandIntoFistIsNotAClick() {
        val o = Fake(); val e = engine(o)
        feed(e, 500, H.POINT); feed(e, 300, H.FIST, toX = 0.6f); feed(e, 300, H.POINT, cx = 0.6f)
        assertTrue(o.log.toString(), o.log.none { it == "tap" })
    }

    @Test
    fun twoFingersScroll() {
        val o = Fake(); val e = engine(o)
        feed(e, 500); feed(e, 600, H.SCROLL, toY = 0.4f); feed(e, 300, cy = 0.4f)
        assertEquals(listOf("scrollBegin", "scrollMove", "scrollEnd"), o.log)
    }

    @Test
    fun closingIndexFreezesCursor() {
        val o = Fake(); val e = engine(o)
        feed(e, 500)
        val x = o.last[0]
        feed(e, 600, H.FIST, toX = 0.7f)   // mão fechada andando: cursor parado, e não é "voltar"
        assertTrue("${o.last[0]} vs $x", abs(o.last[0] - x) < 0.005f)
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun fistHeldStillGoesBackOnce() {
        val o = Fake(); val e = engine(o)
        feed(e, 500); feed(e, 2500, H.FIST); feed(e, 300)
        assertEquals(listOf("nav:BACK"), o.log)
    }

    @Test
    fun palmHeldStillGoesHome() {
        val o = Fake(); val e = engine(o)
        feed(e, 500); feed(e, 1500, H.PALM)
        assertEquals(listOf("nav:HOME"), o.log)
    }

    @Test
    fun handLeavingKeepsCursor() {
        val o = Fake(); val e = engine(o)
        feed(e, 500); feed(e, 500, toX = 0.6f)
        val x = o.last[0]
        repeat(10) { e.onHand(null, 1f, t); t += 33 }
        feed(e, 800, cx = 0.2f, cy = 0.8f)
        assertTrue("${o.last[0]} vs $x", abs(o.last[0] - x) < 0.01f)
    }

    @Test
    fun noisyCameraForTenSecondsDoesNothingByItself() {
        val rnd = java.util.Random(7)
        for (shape in listOf(H.POINT, H.REST, H.SCROLL)) {
            val o = Fake(); val e = engine(o)
            repeat(300) {
                val p = hand(0.5f, 0.5f, shape)
                for (i in p.indices) p[i] += (rnd.nextGaussian() * 0.002).toFloat()
                e.onHand(p, 1f, t); t += 33
            }
            val acts = o.log.filter { it != "scrollBegin" && it != "scrollMove" && it != "scrollEnd" }
            assertTrue("$shape: $acts", acts.isEmpty())
            assertTrue("$shape: ${o.last.toList()}", abs(o.last[0] - 0.5f) < 0.03f && abs(o.last[1] - 0.5f) < 0.03f)
        }
    }
}
