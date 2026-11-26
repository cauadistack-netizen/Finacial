package com.aurora.cam.video

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Medição de movimento entre quadros de vídeo, numa miniatura de luminância (ex.: 90x160)
 * lida da GPU a cada quadro. Barato o bastante para rodar a 30/60 fps na CPU.
 */
object VideoMotion {
    private val LIN = FloatArray(256) { Math.pow(it / 255.0, 2.2).toFloat() }

    /**
     * Retorna d (sub-pixel, em pixels da miniatura) tal que cur[p + d] ≈ prev[p],
     * ou seja, o conteúdo da imagem andou +d do quadro anterior para o atual.
     */
    fun estimate(prev: ByteArray, cur: ByteArray, w: Int, h: Int): FloatArray {
        // nível grosso 1/4
        val w4 = w / 4
        val h4 = h / 4
        val p4 = down4(prev, w, h)
        val c4 = down4(cur, w, h)
        val r4 = 3
        var bx = 0
        var by = 0
        var best = Long.MAX_VALUE
        for (oy in -r4..r4) for (ox in -r4..r4) {
            var s = 0L
            for (y in r4 until h4 - r4) {
                val pr = y * w4
                val cr = (y + oy) * w4 + ox
                for (x in r4 until w4 - r4) s += abs(p4[pr + x] - c4[cr + x])
            }
            s += (abs(ox) + abs(oy)) * 4L
            if (s < best) { best = s; bx = ox; by = oy }
        }
        // refino em resolução da miniatura, ±2 ao redor
        val cx = bx * 4
        val cy = by * 4
        val m = 4 * r4 + 4
        val costs = LongArray(25)
        for (k in 0 until 25) {
            val ox = cx + k % 5 - 2
            val oy = cy + k / 5 - 2
            var s = 0L
            for (y in m until h - m) {
                val pr = y * w
                val cr = (y + oy) * w + ox
                for (x in m until w - m) s += abs((prev[pr + x].toInt() and 0xFF) - (cur[cr + x].toInt() and 0xFF))
            }
            costs[k] = s
        }
        var bk = 12
        for (k in 0 until 25) if (costs[k] < costs[bk]) bk = k
        val kx = bk % 5
        val ky = bk / 5
        // sub-pixel: parábola nos vizinhos
        fun para(a: Long, b: Long, c: Long): Float {
            val den = (a - 2 * b + c).toFloat()
            return if (den <= 0f) 0f else (0.5f * (a - c) / den).coerceIn(-0.5f, 0.5f)
        }
        val fx = if (kx in 1..3) para(costs[ky * 5 + kx - 1], costs[bk], costs[ky * 5 + kx + 1]) else 0f
        val fy = if (ky in 1..3) para(costs[(ky - 1) * 5 + kx], costs[bk], costs[(ky + 1) * 5 + kx]) else 0f
        return floatArrayOf(cx + kx - 2 + fx, cy + ky - 2 + fy)
    }

    private fun down4(src: ByteArray, w: Int, h: Int): IntArray {
        val w4 = w / 4
        val h4 = h / 4
        val out = IntArray(w4 * h4)
        for (y in 0 until h4) for (x in 0 until w4) {
            var s = 0
            for (j in 0 until 4) {
                val r = (y * 4 + j) * w + x * 4
                s += (src[r].toInt() and 0xFF) + (src[r + 1].toInt() and 0xFF) + (src[r + 2].toInt() and 0xFF) + (src[r + 3].toInt() and 0xFF)
            }
            out[y * w4 + x] = s shr 4
        }
        return out
    }

    /**
     * Mapa de luminância local (linear, desfocado) para o tone mapping na GPU.
     * Saída codificada como sqrt(linear) em 0..255 (mais precisão nas sombras).
     * Retorna também a log-média (brilho da cena).
     */
    fun toneMap(lum: ByteArray, w: Int, h: Int, out: ByteArray): Float {
        val lin = FloatArray(w * h)
        var logSum = 0.0
        for (i in lin.indices) {
            val l = LIN[lum[i].toInt() and 0xFF]
            lin[i] = l
            logSum += ln((l + 1e-4f).toDouble())
        }
        val r = max(2, w / 22)   // região do ajuste local ~ igual à da foto
        blur(lin, w, h, r); blur(lin, w, h, r); blur(lin, w, h, r)
        for (i in lin.indices) out[i] = (sqrt(lin[i].coerceIn(0f, 1f)) * 255f + 0.5f).toInt().toByte()
        return exp(logSum / lin.size).toFloat()
    }

    private fun blur(a: FloatArray, w: Int, h: Int, r: Int) {
        val t = FloatArray(a.size)
        val n = 1f / (2 * r + 1)
        for (y in 0 until h) {
            var s = 0f
            for (i in -r..r) s += a[y * w + i.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                t[y * w + x] = s * n
                s += a[y * w + min(x + r + 1, w - 1)] - a[y * w + max(x - r, 0)]
            }
        }
        for (x in 0 until w) {
            var s = 0f
            for (i in -r..r) s += t[i.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                a[y * w + x] = s * n
                s += t[min(y + r + 1, h - 1) * w + x] - t[max(y - r, 0) * w + x]
            }
        }
    }
}

/**
 * Estabilizador digital em tempo real (causal): acumula a trajetória do conteúdo,
 * segue uma versão suavizada dela e devolve a correção, limitada à margem do recorte.
 * Quando o movimento é intencional (panorâmica), a margem "arrasta" a trajetória suave.
 */
class EisSmoother(private val alpha: Float, var marginX: Float, var marginY: Float) {
    private var px = 0f
    private var py = 0f
    private var sx = 0f
    private var sy = 0f

    fun reset() { px = 0f; py = 0f; sx = 0f; sy = 0f }

    /** d: deslocamento do conteúdo neste quadro. Retorna a correção (P - S) a aplicar. */
    fun update(dx: Float, dy: Float): FloatArray {
        px += dx; py += dy
        sx += alpha * (px - sx)
        sy += alpha * (py - sy)
        var cx = px - sx
        var cy = py - sy
        if (abs(cx) > marginX) { cx = marginX * Math.signum(cx); sx = px - cx }
        if (abs(cy) > marginY) { cy = marginY * Math.signum(cy); sy = py - cy }
        return floatArrayOf(cx, cy)
    }
}
