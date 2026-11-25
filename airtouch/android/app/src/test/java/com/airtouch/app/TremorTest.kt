package com.airtouch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Tremor essencial simulado: a mão vibra ~6 vezes por segundo (posição e dobra do dedo),
 * por cima do movimento que a pessoa quer fazer.
 */
class TremorTest {

    private var t = 1000L
    private val hz = 6.0
    private val amp = 0.008f      // ~8% do tamanho da mão (tremor bem visível)
    private val bendAmp = 12f     // graus

    private fun hand(tx: Float, ty: Float): FloatArray {
        val u = 0.1f
        val wx = tx + 0.3f * u; val wy = ty - 0.12f + 1.81f * u
        val p = FloatArray(42)
        fun set(i: Int, x: Float, y: Float) { p[i * 2] = wx + x * u; p[i * 2 + 1] = wy + (y - 0.8f) * u }
        set(0, 0f, 0.8f)
        val mcp = arrayOf(floatArrayOf(-0.3f, -0.2f), floatArrayOf(-0.1f, -0.25f), floatArrayOf(0.1f, -0.2f), floatArrayOf(0.3f, -0.1f))
        for (f in 0..3) {
            val b = 5 + f * 4
            set(b, mcp[f][0], mcp[f][1])
            if (f == 0) { set(b + 1, mcp[f][0], mcp[f][1] - 0.4f); set(b + 2, mcp[f][0], mcp[f][1] - 0.65f); set(b + 3, mcp[f][0], mcp[f][1] - 0.85f) }
            else { set(b + 1, mcp[f][0], mcp[f][1] - 0.3f); set(b + 2, mcp[f][0], mcp[f][1] - 0.15f); set(b + 3, mcp[f][0], mcp[f][1] + 0.1f) }
        }
        set(1, -0.35f, 0.5f); set(2, -0.6f, 0.35f); set(3, -0.55f, 0.1f); set(4, -0.5f, -0.1f)
        return p
    }

    private fun world(deg: Float): FloatArray {
        val w = FloatArray(63)
        fun set(i: Int, x: Float, y: Float, z: Float) { w[i * 3] = x; w[i * 3 + 1] = y; w[i * 3 + 2] = z }
        set(5, -0.02f, -0.08f, 0f)
        val a = Math.toRadians(deg.toDouble())
        for ((k, j) in listOf(6 to 0.03f, 7 to 0.05f, 8 to 0.07f)) set(k, -0.02f, -0.08f - cos(a).toFloat() * j, -sin(a).toFloat() * j)
        return w
    }

    /** Alimenta com tremor. (x, y) vai até (toX, toY); bend em graus vai até toBend. */
    private fun feed(e: GestureEngine, ms: Long, x: Float = 0.5f, y: Float = 0.45f, toX: Float = x, toY: Float = y,
                     bend: Float = 8f, toBend: Float = bend, tremor: Boolean = true, track: ArrayList<FloatArray>? = null,
                     out: GestureEngineTest.Fake? = null) {
        val start = t
        while (t - start < ms) {
            val k = (t - start).toFloat() / ms
            val ph = 2 * PI * hz * t / 1000.0
            val jx = if (tremor) (amp * sin(ph)).toFloat() else 0f
            val jy = if (tremor) (amp * 0.7f * cos(ph * 1.07)).toFloat() else 0f
            val jb = if (tremor) (bendAmp * sin(ph * 0.93)).toFloat() else 0f
            e.onHand(hand(x + (toX - x) * k + jx, y + (toY - y) * k + jy), 1f, t, world((bend + (toBend - bend) * k + jb).coerceAtLeast(0f)))
            if (track != null && out != null) track.add(out.last.copyOf())
            t += 33
        }
    }

    private fun engine(o: Output, tremor: Boolean = true) =
        GestureEngine(o, EngineConfig(reach = 2f / 3f, screenHW = 2f, tremor = tremor)) {}

    private fun spread(v: List<FloatArray>) =
        maxOf(v.maxOf { it[0] } - v.minOf { it[0] }, v.maxOf { it[1] } - v.minOf { it[1] })

    @Test
    fun cursorStaysStillWhileTheHandOnlyTrembles() {
        val on = GestureEngineTest.Fake(); val eOn = engine(on, true)
        val off = GestureEngineTest.Fake(); val eOff = engine(off, false)
        val a = ArrayList<FloatArray>(); val b = ArrayList<FloatArray>()
        feed(eOn, 1000); feed(eOn, 3000, track = a, out = on)
        t = 1000
        feed(eOff, 1000, tremor = true); feed(eOff, 3000, track = b, out = off)
        val sOn = spread(a); val sOff = spread(b)
        println("TREMOR: cursor varia ${"%.4f".format(sOn)} com estabilizador e ${"%.4f".format(sOff)} sem (frações da tela); tremor medido ${"%.4f".format(eOn.tremorAmp)}")
        assertTrue("com estabilizador: $sOn ; sem: $sOff", sOn < 0.006f && sOn * 4 < sOff)
    }

    @Test
    fun realMovementStillFollows() {
        val o = GestureEngineTest.Fake(); val e = engine(o)
        feed(e, 1000)
        feed(e, 1000, x = 0.5f, toX = 0.62f)                 // move de verdade (0,2 da tela)
        feed(e, 700, x = 0.62f)
        assertTrue("x=${o.last[0]}", abs(o.last[0] - 0.7f) < 0.03f)
    }

    @Test
    fun tremblingFingerNeverTouchesByItself() {
        val o = GestureEngineTest.Fake(native = true); val e = engine(o)
        feed(e, 8000, bend = 15f)                             // dedo "esticado" vibrando ±12°
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun aRealTapStillWorksWithTremorAndLandsInPlace() {
        val o = GestureEngineTest.Fake(); val e = engine(o)
        feed(e, 1500, x = 0.56f, y = 0.33f)
        val x = o.last[0]; val y = o.last[1]
        feed(e, 120, x = 0.56f, y = 0.33f, bend = 8f, toBend = 75f)
        feed(e, 200, x = 0.56f, y = 0.33f, bend = 75f)
        feed(e, 120, x = 0.56f, y = 0.33f, bend = 75f, toBend = 8f)
        feed(e, 600, x = 0.56f, y = 0.33f)
        assertEquals(listOf("tap"), o.log)
        val at = o.tapAt!!
        assertTrue("${at.toList()} vs $x,$y", abs(at[0] - x) < 0.02f && abs(at[1] - y) < 0.02f)
    }

    @Test
    fun holdingWithTremorIsLongPressNotDrag() {
        val o = GestureEngineTest.Fake(native = true); val e = engine(o)
        feed(e, 1500)
        feed(e, 120, bend = 8f, toBend = 75f); feed(e, 1500, bend = 75f); feed(e, 120, bend = 75f, toBend = 8f)
        feed(e, 600)
        assertEquals(listOf("down", "up"), o.log)
    }

    @Test
    fun dragStillWorksWithTremor() {
        val o = GestureEngineTest.Fake(native = true); val e = engine(o)
        feed(e, 1500)
        feed(e, 120, bend = 8f, toBend = 75f); feed(e, 200, bend = 75f)
        feed(e, 700, y = 0.45f, toY = 0.3f, bend = 75f)
        feed(e, 300, y = 0.3f, bend = 75f); feed(e, 120, y = 0.3f, bend = 75f, toBend = 8f); feed(e, 600, y = 0.3f)
        assertEquals(listOf("down", "move", "up"), o.log)
    }
}
