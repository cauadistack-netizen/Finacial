package com.aurora.cam.live

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt

class OneEuroTest {
    @Test
    fun parado_semTremor_emMovimento_semAtraso() {
        val rnd = Random(1)
        val f = OneEuro(1)
        val dt = 66_000_000L   // ~15 análises por segundo
        // 1) parado com ruído de ±1,5 px (o "tremor" da IA)
        var rawJ = 0.0; var outJ = 0.0; var pr = 0f; var po = 0f
        for (i in 0 until 60) {
            val raw = 500f + (rnd.nextGaussian() * 1.5).toFloat()
            val out = f.filter(floatArrayOf(raw), i * dt)[0]
            if (i > 5) { rawJ += abs(raw - pr); outJ += abs(out - po) }
            pr = raw; po = out
        }
        // 2) movimento rápido: 300 px/s
        var lagMax = 0f
        for (i in 60 until 90) {
            val truth = 500f + (i - 60) * 20f
            val out = f.filter(floatArrayOf(truth + (rnd.nextGaussian() * 1.5).toFloat()), i * dt)[0]
            if (i > 66) lagMax = maxOf(lagMax, abs(truth - out))
        }
        println("Tremor parado: ${"%.2f".format(rawJ / 54)} -> ${"%.2f".format(outJ / 54)} px/quadro; atraso em movimento rápido: ${"%.1f".format(lagMax)} px")
        assertTrue(outJ < rawJ * 0.4)
        assertTrue(lagMax < 20f)   // menos de 1 quadro de atraso a 300 px/s
    }
}
