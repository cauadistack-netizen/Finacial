package com.airtouch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Modo controle remoto (como o Spatial Touch): gestos grandes, sem cursor. */
class RemoteModeTest {

    private val o = GestureEngineTest.Fake()
    private val e = GestureEngine(o, EngineConfig(remoteMode = true, screenHW = 2f)) {}
    private var t = 1000L

    /** Mão aberta com o centro da palma em (cx, cy). k = tamanho (1 = perto, 0.5 = longe). */
    private fun hand(cx: Float, cy: Float, pinch: Boolean = false, k: Float = 1f): FloatArray {
        val u = 0.1f * k
        val p = FloatArray(42)
        fun set(i: Int, x: Float, y: Float) { p[i * 2] = cx + x * u; p[i * 2 + 1] = cy + y * u }
        set(0, 0f, 0.8f)
        val mcp = arrayOf(floatArrayOf(-0.3f, -0.2f), floatArrayOf(-0.1f, -0.25f), floatArrayOf(0.1f, -0.2f), floatArrayOf(0.3f, -0.1f))
        for (f in 0..3) {
            val b = 5 + f * 4
            set(b, mcp[f][0], mcp[f][1]); set(b + 1, mcp[f][0], mcp[f][1] - 0.4f)
            set(b + 2, mcp[f][0], mcp[f][1] - 0.65f); set(b + 3, mcp[f][0], mcp[f][1] - 0.85f)
        }
        set(1, -0.35f, 0.5f); set(2, -0.6f, 0.35f); set(3, -0.8f, 0.15f)
        if (pinch) { p[8] = p[16] - 0.002f * k; p[9] = p[17] + 0.002f * k } else set(4, -1.0f, 0f)
        return p
    }

    private fun feed(ms: Long, x: Float = 0.5f, y: Float = 0.5f, toX: Float = x, toY: Float = y,
                     pinch: Boolean = false, k: Float = 1f, noise: Float = 0f, rnd: java.util.Random? = null) {
        val start = t
        while (t - start < ms) {
            val f = (t - start).toFloat() / ms
            val p = hand(x + (toX - x) * f, y + (toY - y) * f, pinch, k)
            if (rnd != null) for (i in p.indices) p[i] += (rnd.nextGaussian() * noise).toFloat()
            e.onHand(p, 1f, t); t += 33
        }
    }

    @Test
    fun swipeUpIsNextAndTheReturnIsIgnored() {
        feed(600, y = 0.65f)
        feed(200, y = 0.65f, toY = 0.35f)     // sobe rápido
        feed(300, y = 0.35f, toY = 0.65f)     // a mão volta
        feed(600, y = 0.65f)
        assertEquals(listOf("fling1"), o.log)
    }

    @Test
    fun swipeDownLeftRight() {
        feed(600, y = 0.35f); feed(200, y = 0.35f, toY = 0.65f); feed(1200, y = 0.65f)
        feed(1500, y = 0.65f, toY = 0.5f, toX = 0.7f)                  // vai devagar até a direita
        feed(200, x = 0.7f, toX = 0.3f); feed(1200, x = 0.3f)          // rápido para a esquerda
        feed(200, x = 0.3f, toX = 0.75f); feed(800, x = 0.75f)         // rápido para a direita
        assertEquals(listOf("fling-1", "nav:BACK", "menu:seek_fwd"), o.log)
    }

    @Test
    fun quickPinchIsPlayPause() {
        feed(600); feed(150, pinch = true); feed(900)
        assertEquals(listOf("tap"), o.log)
    }

    @Test
    fun doublePinchIsLikeOnly() {
        feed(600); feed(130, pinch = true); feed(170); feed(130, pinch = true); feed(900)
        assertEquals(listOf("menu:like"), o.log)
    }

    @Test
    fun pinchHoldAndRaiseIsVolumeUp() {
        feed(600); feed(600, pinch = true)
        feed(700, y = 0.5f, toY = 0.37f, pinch = true)   // sobe ~1,3 mão segurando a pinça
        feed(300, y = 0.37f, pinch = true); feed(600, y = 0.37f)
        assertTrue(o.log.toString(), o.log.isNotEmpty() && o.log.all { it == "menu:vol_up" })
    }

    @Test
    fun farAwayHandStillSwipes() {
        feed(600, y = 0.6f, k = 0.5f); feed(200, y = 0.6f, toY = 0.45f, k = 0.5f); feed(600, y = 0.45f, k = 0.5f)
        assertEquals(listOf("fling1"), o.log)
    }

    @Test
    fun stillShakyHandAndSlowDriftDoNothing() {
        val rnd = java.util.Random(5)
        feed(10_000, noise = 0.003f, rnd = rnd)                       // 10 s parada, tremendo
        feed(3000, x = 0.5f, toX = 0.7f, y = 0.5f, toY = 0.4f)          // andando devagar
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun trackingJumpIsNotASwipe() {
        feed(800, x = 0.3f, y = 0.6f)
        feed(800, x = 0.7f, y = 0.35f)          // a IA "pulou" para outro lugar de um quadro para o outro
        assertTrue(o.log.toString(), o.log.isEmpty())
    }
}
