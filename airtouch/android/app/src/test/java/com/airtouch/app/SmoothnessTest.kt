package com.airtouch.app

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * Mede o "travado" (atraso) e o "teleporte" (pulos) do cursor num movimento de verdade,
 * com tremor e ruído de câmera, e com uma leitura errada da IA de vez em quando.
 */
class SmoothnessTest {

    private fun run(tremor: Boolean): DoubleArray {
        val rnd = java.util.Random(9)
        val track = ArrayList<FloatArray>()
        val stab = TremorStabilizer()
        val fx = OneEuro(1.0f, 4f); val fy = OneEuro(1.0f, 4f); val guard = JumpGuard()
        var lagSum = 0.0; var lagN = 0
        var maxStep = 0.0; var stepSum = 0.0; var steps = 0
        var prev: FloatArray? = null
        var t = 0L
        for (i in 0 until 150) {                      // 5 s a 30 quadros/s
            val s = i / 150f
            // movimento de verdade: vai e volta devagar e depois rápido (em frações da tela)
            val tx = 0.5f + 0.3f * sin(2 * PI * (s * 1.5)).toFloat()
            val ty = 0.5f + 0.15f * sin(2 * PI * (s * 0.8)).toFloat()
            val ph = 2 * PI * 6.0 * t / 1000.0
            var x = tx + 0.012f * sin(ph).toFloat() + (rnd.nextGaussian() * 0.003).toFloat()
            var y = ty + 0.008f * sin(ph * 1.1).toFloat() + (rnd.nextGaussian() * 0.003).toFloat()
            if (i % 37 == 20) { x += 0.35f; y -= 0.3f }   // leitura errada da IA por um quadro
            val gg = guard.filter(x, y); x = gg[0]; y = gg[1]
            val o = if (tremor) stab.filter(x, y, t) else floatArrayOf(fx.filter(x, t), fy.filter(y, t))
            if (i > 15) {
                lagSum += hypot((o[0] - tx).toDouble(), (o[1] - ty).toDouble()); lagN++
                prev?.let { val st = hypot((o[0] - it[0]).toDouble(), (o[1] - it[1]).toDouble()); maxStep = max(maxStep, st); stepSum += st; steps++ }
            }
            prev = o.copyOf()
            track.add(o)
            t += 33
        }
        return doubleArrayOf(lagSum / lagN, maxStep, stepSum / steps)
    }

    @Test
    fun cursorIsNeitherStuckNorTeleporting() {
        for (tremor in listOf(true, false)) {
            val (lag, maxStep, avgStep) = run(tremor).toList()
            println("SUAVE tremor=$tremor: distância média do alvo=${"%.3f".format(lag)}  maior pulo=${"%.3f".format(maxStep)}  passo médio=${"%.3f".format(avgStep)}")
            assertTrue("atraso $lag", lag < 0.06)
            assertTrue("pulo $maxStep (médio $avgStep)", maxStep < 0.06)
        }
    }
}
