package com.airtouch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Pinça (padrão): apertadinha = toque; apertar, segurar e mover = arrastar. */
class PinchTest {

    private var t = 1000L

    /**
     * Mão apontando; (tx, ty) = ponta do indicador ABERTO. pinch 0..1 = o quanto o polegar foi até a ponta
     * (o indicador dobra um pouco para encontrar o polegar, como numa pinça de verdade).
     */
    private fun hand(tx: Float, ty: Float, pinch: Float): FloatArray {
        val u = 0.1f
        val wx = tx + 0.3f * u; val wy = ty - 0.12f + 1.81f * u
        val p = FloatArray(42)
        fun set(i: Int, x: Float, y: Float) { p[i * 2] = wx + x * u; p[i * 2 + 1] = wy + (y - 0.8f) * u }
        set(0, 0f, 0.8f)
        val mcp = arrayOf(floatArrayOf(-0.3f, -0.2f), floatArrayOf(-0.1f, -0.25f), floatArrayOf(0.1f, -0.2f), floatArrayOf(0.3f, -0.1f))
        for (f in 0..3) {
            val b = 5 + f * 4
            set(b, mcp[f][0], mcp[f][1])
            if (f == 0) {
                val k = 1f - 0.3f * pinch
                set(b + 1, -0.3f - 0.05f * pinch, -0.2f - 0.4f * k); set(b + 2, -0.3f - 0.1f * pinch, -0.2f - 0.65f * k)
                set(b + 3, -0.3f - 0.15f * pinch, -0.2f - 0.85f * k)
            } else { set(b + 1, mcp[f][0], mcp[f][1] - 0.3f); set(b + 2, mcp[f][0], mcp[f][1] - 0.15f); set(b + 3, mcp[f][0], mcp[f][1] + 0.1f) }
        }
        set(1, -0.35f, 0.5f); set(2, -0.6f, 0.35f)
        // polegar vai de aberto até a ponta do indicador
        val tipX = -0.3f - 0.15f * pinch; val tipY = -0.2f - 0.85f * (1f - 0.3f * pinch)
        set(3, -0.8f + 0.3f * pinch, 0.1f - 0.5f * pinch)
        set(4, -1.0f + (tipX + 1.0f) * pinch, -0.1f + (tipY + 0.1f) * pinch)
        return p
    }

    /** 3D: distância polegar→ponta de 8 cm (aberta) até 0,8 cm (pinça). */
    private fun world(pinch: Float): FloatArray {
        val w = FloatArray(63)
        fun set(i: Int, x: Float, y: Float, z: Float) { w[i * 3] = x; w[i * 3 + 1] = y; w[i * 3 + 2] = z }
        set(5, -0.02f, -0.08f, 0f)
        val a = Math.toRadians(40.0 * pinch)
        for ((k, j) in listOf(6 to 0.03f, 7 to 0.05f, 8 to 0.07f))
            set(k, -0.02f, -0.08f - kotlin.math.cos(a).toFloat() * j, -kotlin.math.sin(a).toFloat() * j)
        val d = 0.08f - 0.072f * pinch
        set(4, w[8 * 3] - d, w[8 * 3 + 1], w[8 * 3 + 2])
        return w
    }

    private fun feed(e: GestureEngine, ms: Long, x: Float = 0.5f, y: Float = 0.45f, toX: Float = x, toY: Float = y,
                     pinch: Float = 0f, toPinch: Float = pinch, tremor: Float = 0f) {
        val start = t
        while (t - start < ms) {
            val k = (t - start).toFloat() / ms
            val ph = 2 * PI * 6.0 * t / 1000.0
            val j = (tremor * sin(ph)).toFloat()
            val pc = pinch + (toPinch - pinch) * k
            e.onHand(hand(x + (toX - x) * k + j, y + (toY - y) * k + j * 0.7f, pc), 1f, t, world(pc))
            t += 33
        }
    }

    private fun engine(o: Output, tremor: Boolean = false) =
        GestureEngine(o, EngineConfig(reach = 2f / 3f, screenHW = 2f, pinchMode = true, tremor = tremor)) {}

    private fun squeeze(e: GestureEngine, holdMs: Long, x: Float = 0.5f, y: Float = 0.45f, tremor: Float = 0f) {
        feed(e, 100, x, y, pinch = 0f, toPinch = 1f, tremor = tremor)
        feed(e, holdMs, x, y, pinch = 1f, tremor = tremor)
        feed(e, 100, x, y, pinch = 1f, toPinch = 0f, tremor = tremor)
        feed(e, 500, x, y, tremor = tremor)
    }

    @Test
    fun veryQuickSqueezeWithTremorStillTaps() {
        // apertadinha bem rápida (dedos juntos só ~100 ms), com o modo tremor ligado e a mão tremendo,
        // e também no celular de verdade (toque nativo)
        for (native in listOf(false, true)) {
            val o = GestureEngineTest.Fake(native = native); val e = engine(o, tremor = true)
            feed(e, 900, 0.6f, 0.35f, tremor = 0.006f)
            feed(e, 66, 0.6f, 0.35f, pinch = 0f, toPinch = 1f, tremor = 0.006f)
            feed(e, 100, 0.6f, 0.35f, pinch = 1f, tremor = 0.006f)
            feed(e, 66, 0.6f, 0.35f, pinch = 1f, toPinch = 0f, tremor = 0.006f)
            feed(e, 600, 0.6f, 0.35f, tremor = 0.006f)
            assertTrue("native=$native ${o.log}", o.log == listOf("tap") || o.log == listOf("down", "up"))
        }
    }

    @Test
    fun quickSqueezeIsATapRightWhereTheCursorWas() {
        val o = GestureEngineTest.Fake(); val e = engine(o)
        feed(e, 900, 0.6f, 0.35f)
        val x = o.last[0]; val y = o.last[1]
        squeeze(e, 120, 0.6f, 0.35f)
        assertEquals(listOf("tap"), o.log)
        assertTrue("${o.tapAt!!.toList()} vs $x,$y", abs(o.tapAt!![0] - x) < 0.02f && abs(o.tapAt!![1] - y) < 0.02f)
    }

    @Test
    fun squeezingDoesNotMoveTheCursor() {
        val o = GestureEngineTest.Fake(); val e = engine(o)
        feed(e, 900, 0.6f, 0.35f)
        val x = o.last[0]; val y = o.last[1]
        feed(e, 100, 0.6f, 0.35f, pinch = 0f, toPinch = 1f); feed(e, 400, 0.6f, 0.35f, pinch = 1f)
        assertTrue("${o.last.toList()} vs $x,$y", abs(o.last[0] - x) < 0.015f && abs(o.last[1] - y) < 0.015f)
    }

    @Test
    fun squeezeHoldAndMoveDrags() {
        val o = GestureEngineTest.Fake(native = true); val e = engine(o)
        feed(e, 900)
        feed(e, 100, pinch = 0f, toPinch = 1f); feed(e, 200, pinch = 1f)
        feed(e, 600, y = 0.45f, toY = 0.3f, pinch = 1f)
        feed(e, 100, y = 0.3f, pinch = 1f, toPinch = 0f); feed(e, 500, y = 0.3f)
        assertEquals(listOf("down", "move", "up"), o.log)
    }

    @Test
    fun squeezeAndHoldStillIsLongPress() {
        val o = GestureEngineTest.Fake(native = true); val e = engine(o)
        feed(e, 900); squeeze(e, 1200)
        assertEquals(listOf("down", "up"), o.log)
    }

    @Test
    fun halfwayFingersDoNotTouch() {
        val o = GestureEngineTest.Fake(native = true); val e = engine(o)
        feed(e, 900); feed(e, 3000, pinch = 0.55f)   // dedos perto (~4 cm) mas sem encostar
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun pinchWorksWithTremor() {
        val o = GestureEngineTest.Fake(); val e = engine(o, tremor = true)
        feed(e, 1500, tremor = 0.008f)
        squeeze(e, 150, tremor = 0.008f)
        feed(e, 3000, tremor = 0.008f)
        assertEquals(listOf("tap"), o.log)
    }
}
