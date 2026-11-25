package com.airtouch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Aproximar a mão da câmera = encostar; afastar = soltar. */
class PushTest {
    private var t = 1000L

    /** Mão apontando; k = tamanho (1 = normal, 1,2 = 20% mais perto). Perto da câmera a imagem "abre" do meio. */
    private fun hand(tx: Float, ty: Float, k: Float, thumbOut: Boolean = false): FloatArray {
        val u = 0.1f
        val wx = tx + 0.3f * u; val wy = ty - 0.12f + 1.81f * u
        val p = FloatArray(42)
        fun set(i: Int, x: Float, y: Float) { p[i * 2] = wx + x * u; p[i * 2 + 1] = wy + (y - 0.8f) * u }
        set(0, 0f, 0.8f)
        val mcp = arrayOf(floatArrayOf(-0.3f, -0.2f), floatArrayOf(-0.1f, -0.25f), floatArrayOf(0.1f, -0.2f), floatArrayOf(0.3f, -0.1f))
        for (f in 0..3) {
            val b = 5 + f * 4; val mx = mcp[f][0]; val my = mcp[f][1]
            set(b, mx, my)
            if (f == 0) { set(b + 1, mx, my - 0.4f); set(b + 2, mx, my - 0.65f); set(b + 3, mx, my - 0.85f) }
            else { set(b + 1, mx, my - 0.3f); set(b + 2, mx, my - 0.15f); set(b + 3, mx, my + 0.1f) }
        }
        set(1, -0.35f, 0.5f); set(2, -0.6f, 0.35f)
        if (thumbOut) { set(3, -0.8f, 0.15f); set(4, -1.0f, 0.0f) } else { set(3, -0.55f, 0.1f); set(4, -0.5f, -0.1f) }
        // perspectiva: tudo se afasta do meio da imagem na proporção k
        for (i in 0 until 21) { p[i * 2] = 0.5f + (p[i * 2] - 0.5f) * k; p[i * 2 + 1] = 0.5f + (p[i * 2 + 1] - 0.5f) * k }
        return p
    }

    private fun feed(e: GestureEngine, ms: Long, x: Float = 0.6f, y: Float = 0.35f, toX: Float = x, toY: Float = y,
                     k: Float = 1f, toK: Float = k, tremor: Float = 0f) {
        val start = t
        while (t - start < ms) {
            val a = (t - start).toFloat() / ms
            val j = (tremor * sin(2 * PI * 6.0 * t / 1000.0)).toFloat()
            e.onHand(hand(x + (toX - x) * a + j, y + (toY - y) * a + j * 0.7f, k + (toK - k) * a), 1f, t, null)
            t += 33
        }
    }

    private fun engine(o: Output, tremor: Boolean = false) =
        GestureEngine(o, EngineConfig(reach = 2f / 3f, screenHW = 2f, pushMode = true, tremor = tremor,
            menu = GestureEngine.phoneMenu())) {}

    private fun pushTap(e: GestureEngine, tremor: Float = 0f) {
        feed(e, 130, k = 1f, toK = 1.2f, tremor = tremor)     // aproxima rapidinho (~4 cm)
        feed(e, 100, k = 1.2f, tremor = tremor)
        feed(e, 130, k = 1.2f, toK = 1f, tremor = tremor)     // afasta
        feed(e, 700, tremor = tremor)
    }

    @Test
    fun quickPushIsATapWhereTheCursorWas() {
        for (native in listOf(false, true)) for (tremor in listOf(false, true)) {
            val o = GestureEngineTest.Fake(native = native); val e = engine(o, tremor)
            feed(e, 1200, tremor = if (tremor) 0.006f else 0f)
            val x = o.last[0]; val y = o.last[1]
            pushTap(e, if (tremor) 0.006f else 0f)
            assertTrue("native=$native tremor=$tremor ${o.log}", o.log == listOf("tap") || o.log == listOf("down", "up"))
            if (!native) assertTrue("${o.tapAt!!.toList()} vs $x,$y", abs(o.tapAt!![0] - x) < 0.03f && abs(o.tapAt!![1] - y) < 0.03f)
        }
    }

    @Test
    fun cursorDoesNotSlideWhenTheHandComesCloser() {
        val o = GestureEngineTest.Fake(); val e = engine(o)
        feed(e, 1200)
        val x = o.last[0]; val y = o.last[1]
        var worst = 0f
        val start = t
        while (t - start < 200) {
            val a = (t - start) / 200f
            e.onHand(hand(0.6f, 0.35f, 1f + 0.2f * a), 1f, t, null); t += 33
            worst = maxOf(worst, abs(o.last[0] - x), abs(o.last[1] - y))
        }
        assertTrue("escorregou $worst", worst < 0.02f)
    }

    @Test
    fun slowlyComingCloserDoesNotTouch() {
        val o = GestureEngineTest.Fake(); val e = engine(o)
        feed(e, 1200)
        feed(e, 4000, k = 1f, toK = 1.35f)       // chega 35% mais perto, devagar (4 s)
        feed(e, 4000, k = 1.35f, toK = 1f)
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun pushHoldAndMoveDragsAndPullingBackReleases() {
        val o = GestureEngineTest.Fake(native = true); val e = engine(o)
        feed(e, 1200)
        feed(e, 130, k = 1f, toK = 1.2f); feed(e, 200, k = 1.2f)
        feed(e, 600, y = 0.35f, toY = 0.2f, k = 1.2f)
        feed(e, 130, y = 0.2f, k = 1.2f, toK = 1f); feed(e, 600, y = 0.2f)
        assertEquals(listOf("down", "move", "up"), o.log)
    }

    @Test
    fun pushAndHoldStillIsLongPressAndTapsAgainAfter() {
        val o = GestureEngineTest.Fake(); val e = engine(o)
        feed(e, 1200)
        feed(e, 130, k = 1f, toK = 1.2f); feed(e, 1200, k = 1.2f)
        feed(e, 130, k = 1.2f, toK = 1f); feed(e, 900)
        pushTap(e)
        assertEquals(listOf("long", "tap"), o.log)
    }
}
