package com.airtouch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sentado: a "tela no ar" desce, para não precisar levantar a mão. */
class HeightTest {
    private fun box(h: Float) = GestureEngine(GestureEngineTest.Fake(), EngineConfig(height = h)) {}.box()

    @Test
    fun lowerHeightMovesAirScreenDownWithoutLeavingTheCamera() {
        val high = box(0f); val app = box(0.6f); val low = box(1f)
        assertTrue("padrão do app mais baixo: ${app.toList()}", app[1] > high[1] + 0.2f)
        assertTrue(low[1] > high[1] + 0.3f)
        assertTrue("sai da câmera: ${low.toList()}", low[3] <= 0.98f)
        assertEquals(high[3] - high[1], low[3] - low[1], 1e-5f)
    }
}
