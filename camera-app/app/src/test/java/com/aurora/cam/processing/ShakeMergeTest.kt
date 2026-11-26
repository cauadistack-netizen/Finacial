package com.aurora.cam.processing

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Tremor forte de verdade: a mão não só desloca, também gira. Os quadros vêm girados
 * (até ~0,7°) e deslocados (até ~25 px). A fusão não pode deixar costuras nos limites
 * dos blocos de alinhamento nem borrar o detalhe.
 */
class ShakeMergeTest {
    private val W = 768
    private val H = 576

    private fun truth(x: Double, y: Double): Double =
        128 + 45 * sin(x * 0.11) * cos(y * 0.07) + 30 * sin((x + 2 * y) * 0.045) + 20 * cos(x * 0.031 - y * 0.05)

    private fun frame(ang: Double, sx: Double, sy: Double, rnd: Random, sigma: Double): YuvFrame {
        val y = ByteArray(W * H)
        val c = cos(ang); val s = sin(ang); val cx = W / 2.0; val cy = H / 2.0
        for (j in 0 until H) for (i in 0 until W) {
            // pixel (i, j) do quadro vê o ponto da cena girado/deslocado
            val dx = i - cx; val dy = j - cy
            val X = cx + c * dx - s * dy + sx; val Y = cy + s * dx + c * dy + sy
            y[j * W + i] = (truth(X, Y) + rnd.nextDouble(-1.0, 1.0) * sigma * 1.73).toInt().coerceIn(0, 255).toByte()
        }
        val ch = ByteArray((W / 2) * (H / 2)) { 128.toByte() }
        return YuvFrame(W, H, y, ch, ch.copyOf(), 0)
    }

    @Test
    fun rotatedShakeMergesWithoutSeams() {
        val rnd = Random(7)
        val sigma = 10.0
        val ref = frame(0.0, 0.0, 0.0, rnd, sigma)
        val m = Merger(ref, 1f)
        for (k in 1 until 10) {
            val ang = Math.toRadians(rnd.nextDouble(-0.7, 0.7))
            m.add(frame(ang, rnd.nextDouble(-25.0, 25.0), rnd.nextDouble(-25.0, 25.0), rnd, sigma))
        }
        val out = m.result()
        val err = FloatArray(W * H) { i -> (out.y[i] * 255f - truth((i % W).toDouble(), (i / W).toDouble()).toFloat()) }
        val margin = 40
        var se = 0.0; var se1 = 0.0; var n = 0
        for (j in margin until H - margin) for (i in margin until W - margin) {
            val e = err[j * W + i]; se += e * e
            val e1 = (ref.y[j * W + i].toInt() and 0xFF) - truth(i.toDouble(), j.toDouble()); se1 += e1 * e1; n++
        }
        val psnr = 10 * log10(255.0 * 255 / (se / n)); val psnr1 = 10 * log10(255.0 * 255 / (se1 / n))
        // costura: salto do erro entre colunas/linhas vizinhas exatamente no limite de bloco vs. no resto
        var seam = 0.0; var ns = 0; var other = 0.0; var no = 0
        for (j in margin until H - margin) for (i in margin until W - margin - 1) {
            val d = abs(err[j * W + i + 1] - err[j * W + i]).toDouble()
            if ((i + 1) % Aligner.TILE == 0) { seam += d; ns++ } else { other += d; no++ }
        }
        for (j in margin until H - margin - 1) for (i in margin until W - margin) {
            val d = abs(err[(j + 1) * W + i] - err[j * W + i]).toDouble()
            if ((j + 1) % Aligner.TILE == 0) { seam += d; ns++ } else { other += d; no++ }
        }
        val ratio = (seam / ns) / (other / no)
        println("tremor girado: PSNR 1 quadro %.2f dB -> fusão %.2f dB (%d quadros), costura %.3f".format(psnr1, psnr, out.frames, ratio))
        assertTrue("ganho de PSNR baixo: $psnr vs $psnr1", psnr > psnr1 + 5)
        assertTrue("costuras visíveis: $ratio", ratio < 1.15)
    }
}
