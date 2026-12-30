package com.aurora.cam.processing

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Preservação colorimétrica local. Não identifica pessoas, raça, etnia ou um "tom ideal".
 * A máscara é apenas a probabilidade espacial de pele (modelo existente MediaPipe).
 * Cada posição conserva sua própria crominância relativa à luminância original.
 * A cor da pele não é usada para estimar o branco. O ISP já aplicou AWB; uma correção
 * residual pequena só é proposta quando referências ambientais quase neutras concordam.
 */
object SkinTone {
    data class Sample(val w: Int, val h: Int, val y: FloatArray, val u: FloatArray, val v: FloatArray) {
        init { require(w > 0 && h > 0 && y.size == w * h && u.size == y.size && v.size == y.size) }
        /** Thumbnail de detecção. O ganho existe somente aqui; não altera o material da foto. */
        fun segmentationPixels(exposureGain: Float): IntArray {
            val gain = exposureGain.coerceIn(1f, 4f).pow(1f / 2.2f)
            fun byte(x: Float) = (x * gain * 255f + 0.5f).toInt().coerceIn(0, 255)
            return IntArray(y.size) { i ->
                val r = byte(y[i] + 1.402f * v[i])
                val g = byte(y[i] - 0.344136f * u[i] - 0.714136f * v[i])
                val b = byte(y[i] + 1.772f * u[i])
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    /** Mapa efêmero derivado desta captura; sem nomes, categorias de pessoas ou histórico. */
    class Map internal constructor(val w: Int, val h: Int, private val conf: FloatArray,
                                   val neutralU: Float, val neutralV: Float) {
        val hasResidualBalance get() = neutralU != 0f || neutralV != 0f
        /** Coordenadas normalizadas do quadro original. Borda da máscara esfumada. */
        fun at(x: Float, y: Float): Float {
            val fx = (x * w - 0.5f).coerceIn(0f, w - 1f)
            val fy = (y * h - 0.5f).coerceIn(0f, h - 1f)
            val x0 = fx.toInt(); val y0 = fy.toInt()
            val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
            val ax = fx - x0; val ay = fy - y0
            return (conf[y0 * w + x0] * (1f - ax) + conf[y0 * w + x1] * ax) * (1f - ay) +
                (conf[y1 * w + x0] * (1f - ax) + conf[y1 * w + x1] * ax) * ay
        }
        fun correctedU(y: Float, u: Float): Float = u - neutralU * y
        fun correctedV(y: Float, v: Float): Float = v - neutralV * y
    }

    /** Amostra pequena do YUV fundido, com média 2×2 dentro de cada célula. */
    fun sample(img: MergedImage, side: Int = 256): Sample {
        val scale = min(1f, side.coerceIn(32, 512).toFloat() / max(img.width, img.height))
        val w = max(1, (img.width * scale).toInt())
        val h = max(1, (img.height * scale).toInt())
        val yy = FloatArray(w * h); val uu = FloatArray(w * h); val vv = FloatArray(w * h)
        for (sy in 0 until h) for (sx in 0 until w) {
            var l = 0f; var u = 0f; var v = 0f
            for (dy in 0..1) for (dx in 0..1) {
                val x = ((sx + (dx + 0.5f) / 2f) * img.width / w).toInt().coerceIn(0, img.width - 1)
                val y = ((sy + (dy + 0.5f) / 2f) * img.height / h).toInt().coerceIn(0, img.height - 1)
                val ci = (y / 2).coerceAtMost(img.ch - 1) * img.cw + (x / 2).coerceAtMost(img.cw - 1)
                l += img.y[y * img.width + x]; u += img.u[ci]; v += img.v[ci]
            }
            val i = sy * w + sx
            yy[i] = l * 0.25f; uu[i] = u * 0.25f; vv[i] = v * 0.25f
        }
        return Sample(w, h, yy, uu, vv)
    }

    fun analyze(sample: Sample, confidence: (Float, Float) -> Float, allowResidualBalance: Boolean): Map? {
        val n = sample.w * sample.h
        val raw = FloatArray(n) { i ->
            val f = confidence((i % sample.w + 0.5f) / sample.w, (i / sample.w + 0.5f) / sample.h)
            if (f.isFinite()) f.coerceIn(0f, 1f) else 0f
        }
        if (raw.count { it >= 0.60f } < max(8, n / 250)) return null
        val mask = FloatArray(n) {
            val f = ((raw[it] - 0.30f) / 0.45f).coerceIn(0f, 1f)
            f * f * (3f - 2f * f)
        }
        if (!allowResidualBalance) return Map(sample.w, sample.h, mask, 0f, 0f)

        // Consenso em células independentes; jamais usa a cor de uma pessoa como cinza neutro.
        val cnt = IntArray(16)
        val su = FloatArray(16); val sv = FloatArray(16)
        val lumBins = BooleanArray(3)
        var backgrounds = 0; var strongColor = 0; var candidates = 0
        for (i in 0 until n) {
            if (raw[i] > 0.10f) continue
            val y = sample.y[i]; val u = sample.u[i]; val v = sample.v[i]
            if (!y.isFinite() || !u.isFinite() || !v.isFinite() || y < 0.12f) continue
            backgrounds++
            val ur = u / y; val vr = v / y
            if (max(abs(ur), abs(vr)) > 0.23f) strongColor++
            if (y !in 0.20f..0.85f || max(abs(ur), abs(vr)) > 0.12f) continue
            val x = i % sample.w; val yy = i / sample.w
            val cell = (yy * 4 / sample.h) * 4 + (x * 4 / sample.w)
            cnt[cell]++; su[cell] += ur; sv[cell] += vr; candidates++
            lumBins[if (y < 0.38f) 0 else if (y < 0.60f) 1 else 2] = true
        }
        fun noBalance() = Map(sample.w, sample.h, mask, 0f, 0f)
        if (backgrounds < n / 6 || candidates < backgrounds * 0.15f || strongColor > backgrounds * 0.12f ||
            lumBins.count { it } < 2) return noBalance()
        val enough = max(4, n / 400)
        val cells = cnt.indices.filter { cnt[it] >= enough }
        val regions = cells.map { cell -> (cell / 4 / 2) * 2 + (cell % 4 / 2) }.distinct()
        if (cells.size < 6 || regions.size < 3) return noBalance()
        val mu = cells.map { su[it] / cnt[it] }.average().toFloat()
        val mv = cells.map { sv[it] / cnt[it] }.average().toFloat()
        if (cells.any { abs(su[it] / cnt[it] - mu) > 0.027f || abs(sv[it] / cnt[it] - mv) > 0.027f }) return noBalance()
        val mag = sqrt(mu * mu + mv * mv)
        if (mag < 0.014f || mag > 0.105f) return noBalance()
        // ISP AWB continua sendo a referência. Só uma fração, limitada a 0,035 do sinal.
        return Map(sample.w, sample.h, mask, (mu * 0.40f).coerceIn(-0.035f, 0.035f), (mv * 0.40f).coerceIn(-0.035f, 0.035f))
    }
}
