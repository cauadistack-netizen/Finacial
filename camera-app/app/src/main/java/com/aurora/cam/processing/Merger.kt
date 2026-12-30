package com.aurora.cam.processing

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.max

/**
 * Fusão robusta de vários quadros alinhados (redução de ruído temporal).
 *
 * Cada bloco 2x2 do quadro alternativo é comparado com o de referência; a diferença
 * é normalizada pelo ruído estimado da própria cena. Se for compatível com ruído, o bloco
 * entra com peso total; se parecer movimento real (pessoa andando, folha balançando),
 * o peso cai suavemente até zero — evitando "fantasmas".
 *
 * Os acumuladores usam inteiros com 8 bits de fração, então o resultado final tem mais
 * precisão do que os 8 bits de entrada (menos "banding" depois do tone mapping).
 */
class Merger(private val ref: YuvFrame, private val robustness: Float) {
    val w = ref.width
    val h = ref.height
    private val cw = ref.cw
    private val ch = ref.ch

    private val accY = IntArray(w * h)
    private val accU = IntArray(cw * ch)
    private val accV = IntArray(cw * ch)
    private val wsum = IntArray(cw * ch)   // um peso por bloco 2x2 (vale para Y e UV)

    var framesMerged = 1
        private set
    var lastNoise = 0f
        private set

    init {
        for (i in accY.indices) accY[i] = (ref.y[i].toInt() and 0xFF) shl 8
        for (i in accU.indices) {
            accU[i] = (ref.u[i].toInt() and 0xFF) shl 8
            accV[i] = (ref.v[i].toInt() and 0xFF) shl 8
            wsum[i] = 256
        }
    }

    /** Funde [alt]. Se [given] for passado, usa esse alinhamento (ex.: só translação, mais rápido). */
    fun add(alt: YuvFrame, given: Alignment? = null) {
        if (alt.width != w || alt.height != h) return
        val al = given ?: Aligner.align(ref, alt)

        // --- Estima o nível de ruído (mediana da diferença por bloco) ---
        val hist = IntArray(256)
        val ry = ref.y
        val ay = alt.y
        val tilesX = al.tilesX
        run {
            var by = 0
            while (by < ch) {
                var bx = 0
                while (bx < cw) {
                    val d = blockDiff(ry, ay, bx, by, al)
                    if (d >= 0) hist[minOf(d, 255)]++
                    bx += 7
                }
                by += 7
            }
        }
        val total = hist.sum()
        var acc = 0
        var median = 0
        for (i in 0 until 256) {
            acc += hist[i]
            if (acc * 2 >= total) { median = i; break }
        }
        // diff está em unidades de (soma de 4 pixels); sigma do bloco ~ 1.48 * mediana
        // A mediana de uma cena em movimento não é só ruído. Evita tolerância ilimitada.
        val sigma = (1.4826f * median).coerceIn(4f, 112f)
        lastNoise = sigma / 4f
        val strength = robustness.coerceIn(0.35f, 2.5f)
        val t1 = sigma * 1.5f * strength
        val t2 = sigma * 4.0f * strength
        val invRange = 256f / (t2 - t1)
        val c1 = max(12f, sigma * 0.88f) * strength
        val c2 = max(25f, sigma * 1.9f) * strength
        val invColor = 256f / (c2 - c1)

        val ru = alt.u
        val rv = alt.v
        // Campo de deslocamento contínuo: interpola os deslocamentos dos blocos entre os centros
        // dos blocos (bilinear, sub-pixel). Com tremor forte a mão também gira, e blocos com
        // deslocamentos inteiros diferentes deixavam "costuras" retangulares e borrão picado.
        val tilesY = al.tilesY
        val T = Aligner.TILE.toFloat()
        val fdx = FloatArray(al.dx.size) { al.dx[it].toFloat() }
        val fdy = FloatArray(al.dy.size) { al.dy[it].toFloat() }
        IntStream.range(0, ch).parallel().forEach { by ->
            val y = by * 2
            val gy = ((y + 1f - T / 2f) / T).coerceIn(0f, tilesY - 1f)
            val ty0 = gy.toInt(); val ty1 = minOf(ty0 + 1, tilesY - 1); val wy = gy - ty0
            for (bx in 0 until cw) {
                val x = bx * 2
                val gx = ((x + 1f - T / 2f) / T).coerceIn(0f, tilesX - 1f)
                val tx0 = gx.toInt(); val tx1 = minOf(tx0 + 1, tilesX - 1); val wx = gx - tx0
                val i00 = ty0 * tilesX + tx0; val i01 = ty0 * tilesX + tx1
                val i10 = ty1 * tilesX + tx0; val i11 = ty1 * tilesX + tx1
                val ox = (fdx[i00] * (1 - wx) + fdx[i01] * wx) * (1 - wy) + (fdx[i10] * (1 - wx) + fdx[i11] * wx) * wy
                val oy = (fdy[i00] * (1 - wx) + fdy[i01] * wx) * (1 - wy) + (fdy[i10] * (1 - wx) + fdy[i11] * wx) * wy
                val sxf = x + ox
                val syf = y + oy
                if (sxf < 0f || syf < 0f || sxf + 2f >= w || syf + 2f >= h) continue
                val sx = sxf.toInt(); val sy = syf.toInt()
                val fx = sxf - sx; val fy = syf - sy
                // pesos bilineares em 8 bits
                val ax = (fx * 256f).toInt(); val ay8 = (fy * 256f).toInt()
                val w00 = (256 - ax) * (256 - ay8); val w01 = ax * (256 - ay8); val w10 = (256 - ax) * ay8; val w11 = ax * ay8
                fun samp(q: Int): Int = ((ay[q].toInt() and 0xFF) * w00 + (ay[q + 1].toInt() and 0xFF) * w01 +
                    (ay[q + w].toInt() and 0xFF) * w10 + (ay[q + w + 1].toInt() and 0xFF) * w11 + 32768) shr 16
                val q = sy * w + sx
                val a0 = samp(q)
                val a1 = samp(q + 1)
                val a2 = samp(q + w)
                val a3 = samp(q + w + 1)

                val p = y * w + x
                // DC (mudança média) e AC (mudança de textura). Usar apenas a soma
                // aceita 2x2 invertido/objeto fino quando diferenças de sinais opostos se anulam.
                val d0 = a0 - (ry[p].toInt() and 255)
                val d1 = a1 - (ry[p + 1].toInt() and 255)
                val d2 = a2 - (ry[p + w].toInt() and 255)
                val d3 = a3 - (ry[p + w + 1].toInt() and 255)
                val dc = abs(d0 + d1 + d2 + d3).toFloat()
                val sad = (abs(d0) + abs(d1) + abs(d2) + abs(d3)).toFloat()
                val metric = max(dc, 0.75f * (sad - dc))
                fun weight(d: Float, low: Float, high: Float, inv: Float): Int = when {
                    d <= low -> 256
                    d >= high -> 0
                    else -> (256f - (d - low) * inv).toInt()
                }
                var wgt = weight(metric, t1, t2, invRange)
                if (wgt <= 0) continue

                // A cor também se move quando Y não muda (ex. roupa, luz, objeto colorido).
                // Amostragem bilinear na grade UV evita uma borda de cor serrilhada em tremor ímpar.
                val ci = by * cw + bx
                val ux = sxf * 0.5f; val uy = syf * 0.5f
                val cx0 = ux.toInt().coerceIn(0, cw - 1); val cy0 = uy.toInt().coerceIn(0, ch - 1)
                val cx1 = minOf(cx0 + 1, cw - 1); val cy1 = minOf(cy0 + 1, ch - 1)
                val mixX = ux - cx0; val mixY = uy - cy0
                fun color(a: ByteArray): Int {
                    val aa = (a[cy0 * cw + cx0].toInt() and 255) * (1f - mixX) + (a[cy0 * cw + cx1].toInt() and 255) * mixX
                    val bb = (a[cy1 * cw + cx0].toInt() and 255) * (1f - mixX) + (a[cy1 * cw + cx1].toInt() and 255) * mixX
                    return (aa * (1f - mixY) + bb * mixY + 0.5f).toInt()
                }
                val au = color(ru); val av = color(rv)
                val cd = max(abs(au - (ref.u[ci].toInt() and 255)), abs(av - (ref.v[ci].toInt() and 255))).toFloat()
                wgt = minOf(wgt, weight(cd, c1, c2, invColor))
                if (wgt <= 0) continue

                accY[p] += a0 * wgt
                accY[p + 1] += a1 * wgt
                accY[p + w] += a2 * wgt
                accY[p + w + 1] += a3 * wgt

                accU[ci] += au * wgt
                accV[ci] += av * wgt
                wsum[ci] += wgt
            }
        }
        framesMerged++
    }

    private fun blockDiff(ry: ByteArray, ay: ByteArray, bx: Int, by: Int, al: Alignment): Int {
        val x = bx * 2
        val y = by * 2
        val ti = (y / Aligner.TILE) * al.tilesX + x / Aligner.TILE
        val sx = x + al.dx[ti]
        val sy = y + al.dy[ti]
        if (sx < 0 || sy < 0 || sx + 1 >= w || sy + 1 >= h) return -1
        val p = y * w + x
        val q = sy * w + sx
        val r = (ry[p].toInt() and 0xFF) + (ry[p + 1].toInt() and 0xFF) +
            (ry[p + w].toInt() and 0xFF) + (ry[p + w + 1].toInt() and 0xFF)
        val a = (ay[q].toInt() and 0xFF) + (ay[q + 1].toInt() and 0xFF) +
            (ay[q + w].toInt() and 0xFF) + (ay[q + w + 1].toInt() and 0xFF)
        return abs(a - r)
    }

    /**
     * Resultado normalizado: Y em [0,1] (float, alta precisão), U/V centrados em 0 ([-0.5, 0.5]).
     * Reutiliza os acumuladores para não dobrar o uso de memória.
     */
    fun result(): MergedImage {
        val yOut = FloatArray(w * h)
        val uOut = FloatArray(cw * ch)
        val vOut = FloatArray(cw * ch)
        IntStream.range(0, ch).parallel().forEach { by ->
            for (bx in 0 until cw) {
                val ci = by * cw + bx
                val ws = wsum[ci].toFloat() * 255f
                val p = by * 2 * w + bx * 2
                yOut[p] = accY[p] / ws
                yOut[p + 1] = accY[p + 1] / ws
                yOut[p + w] = accY[p + w] / ws
                yOut[p + w + 1] = accY[p + w + 1] / ws
                uOut[ci] = accU[ci] / ws - 128f / 255f
                vOut[ci] = accV[ci] / ws - 128f / 255f
            }
        }
        return MergedImage(w, h, yOut, uOut, vOut, framesMerged, lastNoise)
    }
}

/** Alinhamento só de translação (todas as tiles com o mesmo deslocamento). */
fun uniformAlignment(w: Int, h: Int, dx: Int, dy: Int): Alignment {
    val tx = (w + Aligner.TILE - 1) / Aligner.TILE
    val ty = (h + Aligner.TILE - 1) / Aligner.TILE
    return Alignment(tx, ty, IntArray(tx * ty) { dx }, IntArray(tx * ty) { dy })
}

class MergedImage(
    val width: Int,
    val height: Int,
    val y: FloatArray,
    val u: FloatArray,
    val v: FloatArray,
    val frames: Int,
    val noise: Float,
) {
    val cw get() = width / 2
    val ch get() = height / 2
}
