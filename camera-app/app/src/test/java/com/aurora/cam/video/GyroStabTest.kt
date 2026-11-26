package com.aurora.cam.video

import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Mão tremendo simulada, com eixos/sinais do giroscópio desconhecidos (como num aparelho real):
 * a calibração automática tem que descobrir a relação e o tremor tem que sumir da imagem.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GyroStabTest {
    private fun run(aTrue: FloatArray, srTrue: Float, betaTrue: Float, seed: Int, horizon: Boolean = false): DoubleArray {
        val g = GyroStab(RuntimeEnvironment.getApplication(), "teste$seed", true)
        val rnd = Random(seed)
        // tremor: 4–9 Hz + balanço lento da mão (rad)
        val comps = List(3) { List(4) { Triple(rnd.nextDouble(3.5, 9.0), rnd.nextDouble(0.002, 0.006), rnd.nextDouble(0.0, 6.28)) } +
            Triple(rnd.nextDouble(0.2, 0.6), 0.02, rnd.nextDouble(0.0, 6.28)) }
        fun theta(k: Int, t: Double) = comps[k].sumOf { (f, a, ph) -> a * sin(2 * PI * f * t + ph) }
        fun omega(k: Int, t: Double) = comps[k].sumOf { (f, a, ph) -> a * 2 * PI * f * kotlin.math.cos(2 * PI * f * t + ph) }
        val fps = 30.0; val gyroHz = 400.0; val secs = 12.0
        var tg = 0.0
        val halfDx = 92f
        var prevTh: DoubleArray? = null
        val raw = ArrayList<DoubleArray>(); val stab = ArrayList<DoubleArray>()
        var frame = 0
        while (frame < secs * fps) {
            val tf = frame / fps
            while (tg <= tf + 0.02) {
                g.pushGyro((tg * 1e9).toLong(), (omega(0, tg) + rnd.nextDouble(-0.004, 0.004)).toFloat(),
                    (omega(1, tg) + rnd.nextDouble(-0.004, 0.004)).toFloat(), (omega(2, tg) + rnd.nextDouble(-0.004, 0.004)).toFloat())
                g.pushGravity(sin(theta(2, tg)).toFloat() * 9.8f, kotlin.math.cos(theta(2, tg)).toFloat() * 9.8f)
                tg += 1 / gyroHz
            }
            val th = DoubleArray(3) { theta(it, tf) }
            // posição verdadeira do conteúdo na imagem (px da miniatura) e giro da imagem
            val px = aTrue[0] * th[0] + aTrue[1] * th[1]; val py = aTrue[2] * th[0] + aTrue[3] * th[1]; val rot = srTrue * th[2]
            var d: FloatArray? = null; var dL: FloatArray? = null; var dR: FloatArray? = null
            prevTh?.let { p ->
                val dx = th[0] - p[0]; val dy = th[1] - p[1]; val dz = th[2] - p[2]
                val mu = aTrue[0] * dx + aTrue[1] * dy; val mv = aTrue[2] * dx + aTrue[3] * dy
                fun n() = rnd.nextDouble(-0.12, 0.12)
                d = floatArrayOf((mu + n()).toFloat(), (mv + n()).toFloat())
                val phi = srTrue * dz
                dL = floatArrayOf((mu - betaTrue * mu / 2 + n()).toFloat(), (mv - betaTrue * mv / 2 - phi * halfDx / 2 + n()).toFloat())
                dR = floatArrayOf((mu + betaTrue * mu / 2 + n()).toFloat(), (mv + betaTrue * mv / 2 + phi * halfDx / 2 + n()).toFloat())
            }
            prevTh = th
            val w = g.frame((tf * 1e9).toLong(), 0L, d, dL, dR, halfDx, 0.07f * 180, 0.044f, horizon)
            if (frame > fps * 4) {   // depois de calibrar
                raw += doubleArrayOf(px, py, rot)
                stab += if (w == null) doubleArrayOf(px, py, rot) else doubleArrayOf(px - w.sx, py - w.sy, rot - w.rot)
            }
            frame++
        }
        // tremor = energia da diferença quadro a quadro (alta frequência)
        fun jitter(l: List<DoubleArray>, k: Int) = sqrt((1 until l.size).sumOf { (l[it][k] - l[it - 1][k]).let { v -> v * v } } / (l.size - 1))
        val r = DoubleArray(4)
        r[0] = (jitter(raw, 0) + jitter(raw, 1)) / (jitter(stab, 0) + jitter(stab, 1))
        r[1] = jitter(raw, 2) / jitter(stab, 2).coerceAtLeast(1e-9)
        r[2] = if (g.calibrated) 1.0 else 0.0
        r[3] = g.quality.toDouble()
        println("A=${g.A.joinToString { "%.0f".format(it) }} (real ${aTrue.joinToString { "%.0f".format(it) }}) β=%.2f (real $betaTrue) sinal giro=%.2f (real $srTrue) → tremor ÷%.1f, giro ÷%.1f".format(g.beta, g.sr, r[0], r[1]))
        return r
    }

    @Test fun calibraEEstabiliza() {
        // três "aparelhos" com eixos trocados e sinais diferentes
        for ((i, cfg) in listOf(
            Triple(floatArrayOf(0f, -160f, 160f, 0f), 1f, 0.12f),
            Triple(floatArrayOf(0f, 150f, 150f, 0f), -1f, -0.2f),
            Triple(floatArrayOf(-170f, 0f, 0f, 170f), 1f, 0.05f),
        ).withIndex()) {
            val r = run(cfg.first, cfg.second, cfg.third, i + 1)
            assertTrue("não calibrou", r[2] > 0.5)
            assertTrue("tremor pouco reduzido: ${r[0]}", r[0] > 4.0)
            assertTrue("giro pouco reduzido: ${r[1]}", r[1] > 3.0)
        }
    }
}
