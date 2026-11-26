package com.aurora.cam.video

import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

class VideoMotionTest {
    private val W = 180
    private val H = 320
    private val grid = Random(5).let { r -> Array(64) { DoubleArray(64) { r.nextDouble() * 255 } } }

    /** cena contínua (ruído de valor suave) amostrada com deslocamento fracionário */
    private fun scene(x: Double, y: Double): Double {
        val c = 6.0
        val gx = floor(x / c); val gy = floor(y / c)
        val fx = x / c - gx; val fy = y / c - gy
        fun g(i: Double, j: Double) = grid[((j.toInt() % 64) + 64) % 64][((i.toInt() % 64) + 64) % 64]
        return (g(gx, gy) * (1 - fx) + g(gx + 1, gy) * fx) * (1 - fy) + (g(gx, gy + 1) * (1 - fx) + g(gx + 1, gy + 1) * fx) * fy
    }

    private fun frame(sx: Double, sy: Double, rnd: Random) = ByteArray(W * H) { i ->
        val x = i % W; val y = i / W
        (scene(x + sx + 100, y + sy + 100) + rnd.nextGaussian() * 2).toInt().coerceIn(0, 255).toByte()
    }

    @Test
    fun subPixelMotion() {
        val rnd = Random(1)
        var maxErr = 0.0
        val cases = listOf(0.0 to 0.0, 1.3 to -0.6, -4.7 to 2.2, 9.4 to -7.8, -12.2 to 11.5, 0.5 to 6.25)
        for ((dx, dy) in cases) {
            // câmera anda (dx,dy) => conteúdo anda (-dx,-dy)
            val a = frame(0.0, 0.0, rnd)
            val b = frame(dx, dy, rnd)
            val d = VideoMotion.estimate(a, b, W, H)
            val err = sqrt((d[0] + dx) * (d[0] + dx) + (d[1] + dy) * (d[1] + dy))
            println("movimento real (${-dx}, ${-dy}) -> estimado (${"%.2f".format(d[0])}, ${"%.2f".format(d[1])})")
            maxErr = maxOf(maxErr, err)
        }
        println("Erro máximo: ${"%.2f".format(maxErr)} px da miniatura")
        assertTrue(maxErr < 0.6)
    }

    @Test
    fun eisRemovesTremorButFollowsPan() {
        val rnd = Random(2)
        val eis = EisSmoother(0.06f, 7.2f, 12.8f)
        var pos = 0.0
        var prevCam = 0.0
        var rawJ = 0.0; var stabJ = 0.0
        var prevOut = 0.0
        for (i in 0 until 300) {
            // panorâmica lenta (0.15 px/quadro) + tremor forte (±3 px)
            val cam = i * 0.15 + rnd.nextGaussian() * 3
            val d = (cam - prevCam).toFloat(); prevCam = cam
            val c = eis.update(d, 0f)
            pos = cam - c[0]            // posição exibida = conteúdo - correção
            if (i > 30) {
                rawJ += abs(d.toDouble()); stabJ += abs(pos - prevOut)
            }
            prevOut = pos
            assertTrue("correção dentro da margem", abs(c[0]) <= 7.2f + 1e-3f)
        }
        println("Tremor exibido por quadro: sem EIS ${"%.2f".format(rawJ / 269)} px -> com EIS ${"%.2f".format(stabJ / 269)} px")
        assertTrue(stabJ < rawJ * 0.35)
    }
}
