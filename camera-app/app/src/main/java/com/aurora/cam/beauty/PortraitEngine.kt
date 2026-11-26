package com.aurora.cam.beauty

import android.graphics.Bitmap
import com.aurora.cam.processing.Finisher
import java.util.stream.IntStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Modo Retrato: separa a pessoa do fundo (IA de segmentação), refina a borda guiado pela
 * própria imagem (cabelo/cachos seguem as bordas reais) e desfoca o fundo como uma lente:
 * desfoque em disco, em luz linear, só com pixels do fundo (sem "halo" da pessoa), e as
 * luzes fortes viram bolinhas (bokeh). Port do protótipo validado em Python.
 */
object PortraitEngine {
    private val toLin = FloatArray(256) { (it / 255f).pow(2.2f) }
    private val toGam = FloatArray(4097) { (it / 4096f).pow(1f / 2.2f) }

    internal fun box(src: FloatArray, w: Int, h: Int, r: Int) = src.copyOf().also { Finisher.boxBlur(it, w, h, r) }

    internal fun guided(I: FloatArray, p: FloatArray, w: Int, h: Int, r: Int, eps: Float): FloatArray {
        val n = I.size
        val mI = box(I, w, h, r); val mP = box(p, w, h, r)
        val mIP = box(FloatArray(n) { I[it] * p[it] }, w, h, r)
        val mII = box(FloatArray(n) { I[it] * I[it] }, w, h, r)
        val a = FloatArray(n); val b = FloatArray(n)
        for (i in 0 until n) {
            val cov = mIP[i] - mI[i] * mP[i]; val v = mII[i] - mI[i] * mI[i]
            a[i] = cov / (v + eps); b[i] = mP[i] - a[i] * mI[i]
        }
        val ma = box(a, w, h, r); val mb = box(b, w, h, r)
        return FloatArray(n) { ma[it] * I[it] + mb[it] }
    }

    /** Desfoque em disco (forma de abertura de lente) por somas de prefixo em cada linha: O(r) por pixel. */
    private fun disc(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val pre = FloatArray((w + 1) * h)
        for (y in 0 until h) { var s = 0f; val o = y * (w + 1); for (x in 0 until w) { s += src[y * w + x]; pre[o + x + 1] = s } }
        val half = IntArray(2 * r + 1) { sqrt((r * r - (it - r) * (it - r)).toFloat()).toInt() }
        val out = FloatArray(w * h)
        IntStream.range(0, h).parallel().forEach { y ->
            for (x in 0 until w) {
                var s = 0f; var cnt = 0
                for (dy in -r..r) {
                    val yy = y + dy
                    if (yy < 0 || yy >= h) continue
                    val hw = half[dy + r]
                    val x0 = max(0, x - hw); val x1 = min(w - 1, x + hw)
                    s += pre[yy * (w + 1) + x1 + 1] - pre[yy * (w + 1) + x0]; cnt += x1 - x0 + 1
                }
                out[y * w + x] = s / max(cnt, 1)
            }
        }
        return out
    }

    @Suppress("unused")
    private fun resize(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val out = FloatArray(dw * dh)
        IntStream.range(0, dh).parallel().forEach { y ->
            val fy = ((y + 0.5f) * sh / dh - 0.5f).coerceIn(0f, sh - 1f); val iy = fy.toInt(); val iy1 = min(iy + 1, sh - 1); val ay = fy - iy
            for (x in 0 until dw) {
                val fx = ((x + 0.5f) * sw / dw - 0.5f).coerceIn(0f, sw - 1f); val ix = fx.toInt(); val ix1 = min(ix + 1, sw - 1); val ax = fx - ix
                out[y * dw + x] = (src[iy * sw + ix] * (1 - ax) + src[iy * sw + ix1] * ax) * (1 - ay) +
                    (src[iy1 * sw + ix] * (1 - ax) + src[iy1 * sw + ix1] * ax) * ay
            }
        }
        return out
    }

    /**
     * [person]: amostrador da IA (x, y normalizados -> 0..1 de "é pessoa").
     * [strength]: 0..1, quanto o fundo desfoca.
     * [depth]: 0..1, profundidade: 0 = fundo todo igualmente desfocado; 1 = o fundo perto da pessoa
     * fica quase nítido e o desfoque cresce com a distância (pseudo-profundidade a partir da máscara).
     */
    fun apply(bmp: Bitmap, person: (Float, Float) -> Float, strength: Float, depth: Float = 0f) {
        val w = bmp.width; val h = bmp.height
        // ---- máscara refinada a 1/4
        val w4 = max(8, w / 4); val h4 = max(8, h / 4)
        val small = Bitmap.createScaledBitmap(bmp, w4, h4, true)
        val px4 = IntArray(w4 * h4); small.getPixels(px4, 0, w4, 0, 0, w4, h4); small.recycle()
        val g = FloatArray(w4 * h4) { i -> val p = px4[i]; (((p shr 16) and 255) * 0.299f + ((p shr 8) and 255) * 0.587f + (p and 255) * 0.114f) / 255f }
        val m0 = FloatArray(w4 * h4) { i -> person((i % w4 + 0.5f) / w4, (i / w4 + 0.5f) / h4) }
        val mg = guided(g, m0, w4, h4, max(2, w4 / 120), 1e-3f)
        for (i in mg.indices) mg[i] = ((mg[i].coerceIn(0f, 1f) - 0.5f) * 1.6f + 0.5f).coerceIn(0f, 1f)

        // ---- desfoque de lente no fundo, em luz linear, a 1/4
        val n4 = w4 * h4
        val bgw = FloatArray(n4) { (1f - mg[it]).let { v -> v * v } }
        val rad = max(2, (max(w4, h4) * 0.018f * (0.4f + strength)).toInt())
        val ch = Array(3) { FloatArray(n4) }
        for (i in 0 until n4) {
            val p = px4[i]
            val r = toLin[(p shr 16) and 255]; val gg = toLin[(p shr 8) and 255]; val b = toLin[p and 255]
            val y = 0.2126f * r + 0.7152f * gg + 0.0722f * b
            val boost = 1f + 3f * ((y - 0.6f) / 0.4f).coerceIn(0f, 1f)      // luzes fortes -> bokeh
            ch[0][i] = r * boost * bgw[i]; ch[1][i] = gg * boost * bgw[i]; ch[2][i] = b * boost * bgw[i]
        }
        val den = disc(bgw, w4, h4, rad)
        val blur = Array(3) { k -> disc(ch[k], w4, h4, rad).also { a -> for (i in 0 until n4) a[i] = min(a[i] / max(den[i], 1e-4f), 1.5f) } }
        if (depth > 0.01f) {
            // pseudo-profundidade: quanto mais longe da pessoa, mais "fundo" (z -> 1)
            val near = mg.copyOf().also { Finisher.boxBlur(it, w4, h4, max(4, max(w4, h4) / 6)) }
            val z = FloatArray(n4) { ((1f - near[it] * 2.2f).coerceIn(0f, 1f)).let { v -> v * v * (3 - 2 * v) } }
            val rs = max(1, rad / 4)
            val den2 = disc(bgw, w4, h4, rs)
            for (k in 0..2) {
                val sm = disc(ch[k], w4, h4, rs)
                for (i in 0 until n4) {
                    val t = 1f - depth + depth * z[i]
                    blur[k][i] = blur[k][i] * t + min(sm[i] / max(den2[i], 1e-4f), 1.5f) * (1f - t)
                }
            }
        }

        // ---- composição em resolução cheia, em faixas (amostra as versões 1/4 com interpolação: pouca memória)
        val strip = 256
        val row = IntArray(w * strip)
        var y0 = 0
        while (y0 < h) {
            val rows = min(strip, h - y0)
            bmp.getPixels(row, 0, w, 0, y0, w, rows)
            IntStream.range(0, rows).parallel().forEach { ry ->
                val y = y0 + ry
                val fy = ((y + 0.5f) * h4 / h - 0.5f).coerceIn(0f, h4 - 1f); val iy = fy.toInt(); val iy1 = min(iy + 1, h4 - 1); val ay = fy - iy
                for (x in 0 until w) {
                    val fx = ((x + 0.5f) * w4 / w - 0.5f).coerceIn(0f, w4 - 1f); val ix = fx.toInt(); val ix1 = min(ix + 1, w4 - 1); val ax = fx - ix
                    val i00 = iy * w4 + ix; val i01 = iy * w4 + ix1; val i10 = iy1 * w4 + ix; val i11 = iy1 * w4 + ix1
                    fun bil(a: FloatArray) = (a[i00] * (1 - ax) + a[i01] * ax) * (1 - ay) + (a[i10] * (1 - ax) + a[i11] * ax) * ay
                    val m = bil(mg)
                    if (m >= 0.999f) continue
                    val k = ry * w + x
                    val p = row[k]
                    fun mix(c: Int, b: Float): Int {
                        val v = toLin[c] * m + b * (1 - m)
                        return (toGam[(v.coerceIn(0f, 1f) * 4096f).toInt()] * 255f + 0.5f).toInt().coerceIn(0, 255)
                    }
                    row[k] = (0xFF shl 24) or (mix((p shr 16) and 255, bil(blur[0])) shl 16) or
                        (mix((p shr 8) and 255, bil(blur[1])) shl 8) or mix(p and 255, bil(blur[2]))
                }
            }
            bmp.setPixels(row, 0, w, 0, y0, w, rows)
            y0 += rows
        }
    }
}
