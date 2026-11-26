package com.aurora.cam.beauty

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import com.aurora.cam.processing.Finisher
import java.nio.ByteBuffer
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Cor em Lab (L 0..100). */
data class LabColor(val l: Float, val a: Float, val b: Float)

/**
 * Opções de beleza. As cores foram escolhidas para pele morena média de subtom quente
 * (medida nas fotos de calibração): rosas frios e tons pastel acinzentam esse tom.
 */
data class BeautyOptions(
    val enabled: Boolean = false,
    val smooth: Float = 0.5f,
    val texture: Float = 0.75f,
    val even: Float = 0.5f,
    val underEye: Float = 0.4f,
    val shine: Float = 0.4f,
    val softLight: Float = 0.25f,
    val lip: Float = 0f,
    val lipColor: String = "natural",
    val blush: Float = 0f,
    val blushColor: String = "terracota",
    val highlight: Float = 0f,
    val highlightColor: String = "dourado",
) {
    companion object {
        val LIP_COLORS = linkedMapOf(
            "natural" to LabColor(40f, 30f, 14f),   // rosado-amarronzado
            "berry" to LabColor(30f, 34f, 12f),     // vinho quente
            "coral" to LabColor(52f, 40f, 30f),
            "tijolo" to LabColor(38f, 42f, 28f),
            "cacau" to LabColor(42f, 20f, 18f),
        )
        val BLUSH_COLORS = linkedMapOf(
            "terracota" to LabColor(52f, 30f, 28f),
            "pessego" to LabColor(66f, 24f, 30f),
            "rosado" to LabColor(54f, 30f, 18f),
            "bronze" to LabColor(48f, 16f, 30f),
        )
        val HIGHLIGHT_COLORS = linkedMapOf(
            "dourado" to LabColor(88f, 4f, 26f),
            "champagne" to LabColor(92f, 3f, 14f),
            "bronze" to LabColor(80f, 10f, 30f),
        )

        /** Looks prontos (testados nas fotos de calibração). */
        val PRESETS = linkedMapOf(
            "Pele" to BeautyOptions(true, smooth = 0.5f, underEye = 0.4f, shine = 0.4f, softLight = 0.25f),
            "Natural" to BeautyOptions(true, smooth = 0.5f, underEye = 0.45f, shine = 0.4f, softLight = 0.25f,
                lip = 0.4f, lipColor = "natural", blush = 0.4f, blushColor = "terracota", highlight = 0.45f, highlightColor = "dourado"),
            "Marcante" to BeautyOptions(true, smooth = 0.6f, underEye = 0.5f, shine = 0.5f, softLight = 0.3f,
                lip = 0.7f, lipColor = "berry", blush = 0.6f, blushColor = "rosado", highlight = 0.7f, highlightColor = "bronze"),
        )
    }
}

/**
 * Motor de beleza: suavização com textura, olheiras, oleosidade, luz 3D, lip tint,
 * blush e iluminador — guiado pela malha 3D de 478 pontos do rosto.
 * Port do protótipo validado em Python (mesmas fórmulas).
 */
object BeautyEngine {
    val FACE_OVAL = intArrayOf(10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109)
    val LIPS_OUT = intArrayOf(61,146,91,181,84,17,314,405,321,375,291,409,270,269,267,0,37,39,40,185)
    val LIPS_IN = intArrayOf(78,95,88,178,87,14,317,402,318,324,308,415,310,311,312,13,82,81,80,191)
    val EYE_R = intArrayOf(33,7,163,144,145,153,154,155,133,173,157,158,159,160,161,246)
    val EYE_L = intArrayOf(263,249,390,373,374,380,381,382,362,398,384,385,386,387,388,466)
    val BROW_R = intArrayOf(46,53,52,65,55,70,63,105,66,107)
    val BROW_L = intArrayOf(276,283,282,295,285,300,293,334,296,336)
    val UNDER_R = intArrayOf(33,7,163,144,145,153,154,155,133,243,112,26,22,23,24,110,25,130)
    val UNDER_L = intArrayOf(263,249,390,373,374,380,381,382,362,463,341,256,252,253,254,339,255,359)
    val CHEEK_R = intArrayOf(117,118,101,36,205,187,123,116)
    val CHEEK_L = intArrayOf(346,347,330,266,425,411,352,345)
    val FOREHEAD_PT = intArrayOf(151,108,69,9,337,299)

    /**
     * Landmarks já no espaço do bitmap: x, y em pixels; z na mesma escala de x.
     * [facing]/[up]: por vértice, quanto a superfície encara a câmera / aponta para cima
     * (calculados no espaço "em pé" do rosto).
     */
    class Face(val x: FloatArray, val y: FloatArray, val facing: FloatArray, val up: FloatArray)

    // ------------------------------------------------------------------ Lab

    private val toLinLut = FloatArray(256) { val c = it / 255f; if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f) }
    private val toSrgbLut = FloatArray(4097) { val v = it / 4096f; if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f }
    private const val XN = 0.950456f
    private const val ZN = 1.088754f

    private fun f(t: Float) = if (t > 0.008856f) cbrt(t) else 7.787f * t + 16f / 116f
    private fun finv(t: Float): Float { val t3 = t * t * t; return if (t3 > 0.008856f) t3 else (t - 16f / 116f) / 7.787f }

    fun toLab(px: IntArray, L: FloatArray, A: FloatArray, B: FloatArray) {
        IntStream.range(0, px.size).parallel().forEach { i ->
            val p = px[i]
            val r = toLinLut[(p shr 16) and 255]; val g = toLinLut[(p shr 8) and 255]; val b = toLinLut[p and 255]
            val x = (0.412453f * r + 0.357580f * g + 0.180423f * b) / XN
            val y = 0.212671f * r + 0.715160f * g + 0.072169f * b
            val z = (0.019334f * r + 0.119193f * g + 0.950227f * b) / ZN
            val fx = f(x); val fy = f(y); val fz = f(z)
            L[i] = 116f * fy - 16f; A[i] = 500f * (fx - fy); B[i] = 200f * (fy - fz)
        }
    }

    private fun lin2srgb(v: Float): Int = (toSrgbLut[(v.coerceIn(0f, 1f) * 4096f).toInt()] * 255f + 0.5f).toInt().coerceIn(0, 255)

    fun fromLab(L: FloatArray, A: FloatArray, B: FloatArray, px: IntArray) {
        IntStream.range(0, px.size).parallel().forEach { i ->
            val fy = (L[i].coerceIn(0f, 100f) + 16f) / 116f
            val fx = fy + A[i] / 500f
            val fz = fy - B[i] / 200f
            val x = finv(fx) * XN; val y = finv(fy); val z = finv(fz) * ZN
            val r = 3.240479f * x - 1.537150f * y - 0.498535f * z
            val g = -0.969256f * x + 1.875992f * y + 0.041556f * z
            val b = 0.055648f * x - 0.204043f * y + 1.057311f * z
            px[i] = (0xFF shl 24) or (lin2srgb(r) shl 16) or (lin2srgb(g) shl 8) or lin2srgb(b)
        }
    }

    // ------------------------------------------------------------------ filtros

    private fun gauss(src: FloatArray, w: Int, h: Int, sigma: Float): FloatArray {
        val out = src.copyOf()
        // 3 passadas de caixa ~ gaussiana
        val r = max(1, (sqrt(12f * sigma * sigma / 3f + 1f) - 1f).toInt() / 2)
        repeat(3) { Finisher.boxBlur(out, w, h, r) }
        return out
    }

    private fun box(src: FloatArray, w: Int, h: Int, r: Int) = src.copyOf().also { Finisher.boxBlur(it, w, h, r) }

    private fun guided(I: FloatArray, w: Int, h: Int, r: Int, eps: Float): FloatArray {
        val n = I.size
        val mI = box(I, w, h, r)
        val ii = FloatArray(n) { I[it] * I[it] }
        val mII = box(ii, w, h, r)
        val a = FloatArray(n)
        val b = FloatArray(n)
        for (i in 0 until n) {
            val v = mII[i] - mI[i] * mI[i]
            a[i] = v / (v + eps)
            b[i] = mI[i] - a[i] * mI[i]
        }
        val ma = box(a, w, h, r)
        val mb = box(b, w, h, r)
        return FloatArray(n) { ma[it] * I[it] + mb[it] }
    }

    // ------------------------------------------------------------------ máscaras (desenhadas com Canvas)

    private class MaskCanvas(val w: Int, val h: Int) {
        val bmp: Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val canvas = Canvas(bmp)
        val paint = Paint().apply { isAntiAlias = true; color = 0xFF000000.toInt() }
        fun clear() = bmp.eraseColor(0)
        fun toFloat(): FloatArray {
            val buf = ByteBuffer.allocate(bmp.rowBytes * h)
            bmp.copyPixelsToBuffer(buf)
            val arr = buf.array()
            val out = FloatArray(w * h)
            val rb = bmp.rowBytes
            for (y in 0 until h) for (x in 0 until w) out[y * w + x] = (arr[y * rb + x].toInt() and 0xFF) / 255f
            return out
        }
    }

    private fun hullPath(xs: FloatArray, ys: FloatArray, hull: Boolean): Path {
        val idx = xs.indices.toMutableList()
        val order = if (!hull) idx else convexHull(xs, ys)
        val p = Path()
        order.forEachIndexed { k, i -> if (k == 0) p.moveTo(xs[i], ys[i]) else p.lineTo(xs[i], ys[i]) }
        p.close()
        return p
    }

    private fun convexHull(xs: FloatArray, ys: FloatArray): List<Int> {
        val pts = xs.indices.sortedWith(compareBy({ xs[it] }, { ys[it] }))
        fun cross(o: Int, a: Int, b: Int) = (xs[a] - xs[o]) * (ys[b] - ys[o]) - (ys[a] - ys[o]) * (xs[b] - xs[o])
        val lower = ArrayList<Int>()
        for (p in pts) { while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0) lower.removeAt(lower.size - 1); lower += p }
        val upper = ArrayList<Int>()
        for (p in pts.reversed()) { while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0) upper.removeAt(upper.size - 1); upper += p }
        lower.removeAt(lower.size - 1); upper.removeAt(upper.size - 1)
        return lower + upper
    }

    // ------------------------------------------------------------------ principal

    /**
     * Aplica a beleza no [bmp] (mutável, ARGB_8888) para o rosto [face].
     * [tris]: triângulos da malha (854 x 3 índices).
     */
    fun apply(bmp: Bitmap, face: Face, tris: IntArray, o: BeautyOptions) {
        val W = bmp.width
        val H = bmp.height
        val fw = abs(face.x[454] - face.x[234]).coerceAtLeast(20f)
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (i in FACE_OVAL) { minX = min(minX, face.x[i]); maxX = max(maxX, face.x[i]); minY = min(minY, face.y[i]); maxY = max(maxY, face.y[i]) }
        val x0 = max(0, (minX - fw * 0.25f).toInt())
        val y0 = max(0, (minY - fw * 0.25f).toInt())
        val x1 = min(W, (maxX + fw * 0.25f).toInt())
        val y1 = min(H, (maxY + fw * 0.25f).toInt())
        val cw = x1 - x0
        val ch = y1 - y0
        if (cw < 32 || ch < 32) return
        val n = cw * ch
        val px = IntArray(n)
        bmp.getPixels(px, 0, cw, x0, y0, cw, ch)
        val fx = FloatArray(face.x.size) { face.x[it] - x0 }
        val fy = FloatArray(face.y.size) { face.y[it] - y0 }
        fun xs(idx: IntArray) = FloatArray(idx.size) { fx[idx[it]] }
        fun ys(idx: IntArray) = FloatArray(idx.size) { fy[idx[it]] }

        val L = FloatArray(n); val A = FloatArray(n); val B = FloatArray(n)
        toLab(px, L, A, B)

        val mc = MaskCanvas(cw, ch)
        fun polys(vararg sets: IntArray, hull: Boolean = true): FloatArray {
            mc.clear()
            for (s in sets) mc.canvas.drawPath(hullPath(xs(s), ys(s), hull), mc.paint)
            return mc.toFloat()
        }

        // ---------------- máscara de pele ----------------
        val faceM = polys(FACE_OVAL)
        val holesRaw = polys(EYE_R, EYE_L, BROW_R, BROW_L, LIPS_OUT)
        val holes = dilate(holesRaw, cw, ch, max(1, (fw * 0.012f).toInt()))
        val cheeks = polys(CHEEK_R, CHEEK_L)
        val cheekVals = ArrayList<Float>()
        for (i in 0 until n) if (cheeks[i] > 0.5f) cheekVals += L[i]
        if (cheekVals.size < 50) return
        cheekVals.sort()
        val p10 = cheekVals[cheekVals.size / 10]; val p90 = cheekVals[cheekVals.size * 9 / 10]
        var sumL = 0.0; var sumL2 = 0.0; var sa = 0.0; var sb = 0.0; var saa = 0.0; var sbb = 0.0; var sab = 0.0; var cnt = 0
        val refL = ArrayList<Float>()
        for (i in 0 until n) if (cheeks[i] > 0.5f && L[i] > p10 && L[i] < p90) {
            sumL += L[i]; sumL2 += L[i] * L[i]; refL += L[i]
            sa += A[i]; sb += B[i]; saa += A[i] * A[i]; sbb += B[i] * B[i]; sab += A[i] * B[i]; cnt++
        }
        refL.sort()
        val mL = refL[refL.size / 2]
        val sL = sqrt(max(sumL2 / cnt - (sumL / cnt) * (sumL / cnt), 1.0)).toFloat()
        val muA = (sa / cnt).toFloat(); val muB = (sb / cnt).toFloat()
        val cAA = (saa / cnt - muA * muA).toFloat() + 4f
        val cBB = (sbb / cnt - muB * muB).toFloat() + 4f
        val cAB = (sab / cnt - muA * muB).toFloat()
        val det = cAA * cBB - cAB * cAB
        val iAA = cBB / det; val iBB = cAA / det; val iAB = -cAB / det

        val Lsmall = gauss(L, cw, ch, fw * 0.004f)
        val faceHoles = FloatArray(n) { faceM[it] * (1f - holes[it]) }
        val faceF = gauss(faceHoles, cw, ch, fw * 0.01f)
        val dark = FloatArray(n)
        val skin = FloatArray(n)
        for (i in 0 until n) {
            val da = A[i] - muA; val db = B[i] - muB
            val maha = da * da * iAA + 2f * da * db * iAB + db * db * iBB
            val pc = exp(-maha / 18f)
            // pelos (barba, bigode) são bem mais escuros que a pele -> fora da máscara
            dark[i] = ((mL - 2.6f * sL - Lsmall[i]) / (1.2f * sL)).coerceIn(0f, 1f)
            skin[i] = (faceF[i] * pc * (1f - dark[i])).coerceIn(0f, 1f)
        }

        val oL = L.copyOf(); val oA = A.copyOf(); val oB = B.copyOf()
        val cheeksWide = gauss(polys(CHEEK_R, CHEEK_L, FOREHEAD_PT), cw, ch, fw * 0.03f)

        // ---------------- suavização com textura ----------------
        val s = o.smooth
        if (s > 0f) {
            val r = max(2, (fw * 0.016f).toInt())
            val base = guided(L, cw, ch, r, (0.45f * sL) * (0.45f * sL))
            val g1 = gauss(L, cw, ch, fw * 0.0018f)
            val gA = gauss(A, cw, ch, fw * 0.03f)
            val gB = gauss(B, cw, ch, fw * 0.03f)
            val ev = o.even * s
            for (i in 0 until n) {
                val fine = L[i] - g1[i]
                val target = base[i] + fine * o.texture
                oL[i] = L[i] + skin[i] * s * (target - L[i])
                oA[i] = A[i] + skin[i] * ev * (gA[i] - A[i])
                oB[i] = B[i] + skin[i] * ev * (gB[i] - B[i])
            }
        }

        // ---------------- olheiras ----------------
        if (o.underEye > 0f) {
            val bandRaw = polys(UNDER_R, UNDER_L)
            val eyes = polys(EYE_R, EYE_L)
            for (i in 0 until n) bandRaw[i] = (bandRaw[i] - eyes[i]).coerceIn(0f, 1f)
            val band = gauss(bandRaw, cw, ch, fw * 0.02f)
            val lb = gauss(oL, cw, ch, fw * 0.012f)
            val k = o.underEye
            for (i in 0 until n) {
                val bm = band[i] * (1f - dark[i])
                if (bm <= 0.001f) continue
                oL[i] += bm * k * max(0f, mL - lb[i]) * 0.8f
                oA[i] += bm * k * (muA - oA[i]) * 0.5f
                oB[i] += bm * k * (muB - oB[i]) * 0.5f
            }
        }

        // ---------------- 3D: mapas de luz frontal / de cima a partir da malha ----------------
        val fmap: FloatArray
        val umap: FloatArray
        run {
            val bmpF = Bitmap.createBitmap(cw, ch, Bitmap.Config.ALPHA_8)
            val bmpU = Bitmap.createBitmap(cw, ch, Bitmap.Config.ALPHA_8)
            val cF = Canvas(bmpF); val cU = Canvas(bmpU)
            val paint = Paint().apply { isAntiAlias = false; xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
            val path = Path()
            var t = 0
            while (t + 2 < tris.size) {
                val a = tris[t]; val b = tris[t + 1]; val c = tris[t + 2]
                path.reset()
                path.moveTo(fx[a], fy[a]); path.lineTo(fx[b], fy[b]); path.lineTo(fx[c], fy[c]); path.close()
                paint.alpha = (255 * (face.facing[a] + face.facing[b] + face.facing[c]) / 3f).toInt().coerceIn(0, 255)
                cF.drawPath(path, paint)
                paint.alpha = (255 * (face.up[a] + face.up[b] + face.up[c]) / 3f).toInt().coerceIn(0, 255)
                cU.drawPath(path, paint)
                t += 3
            }
            fun read(b: Bitmap): FloatArray {
                val buf = ByteBuffer.allocate(b.rowBytes * ch); b.copyPixelsToBuffer(buf)
                val arr = buf.array(); val rb = b.rowBytes
                return FloatArray(n) { i -> (arr[(i / cw) * rb + i % cw].toInt() and 0xFF) / 255f }
            }
            fmap = gauss(read(bmpF), cw, ch, fw * 0.02f)
            umap = gauss(read(bmpU), cw, ch, fw * 0.02f)
            bmpF.recycle(); bmpU.recycle()
        }
        if (o.softLight > 0f) {
            val lb = gauss(oL, cw, ch, fw * 0.05f)
            for (i in 0 until n) {
                val shade = (mL - 1.2f * sL - lb[i]).coerceIn(0f, 2.5f * sL)
                oL[i] += skin[i] * o.softLight * fmap[i].coerceIn(0f, 1f).pow(1.5f) * shade * 0.5f
            }
        }

        // ---------------- oleosidade ----------------
        if (o.shine > 0f) {
            val vals = ArrayList<Float>()
            for (i in 0 until n step 3) if (skin[i] > 0.5f) vals += oL[i]
            if (vals.size > 100) {
                vals.sort()
                val p85 = vals[(vals.size * 0.85).toInt()]
                val p99 = vals[min(vals.size - 1, (vals.size * 0.995).toInt())]
                val den = max(p99 - p85, 1f)
                for (i in 0 until n) {
                    val spec = ((oL[i] - p85) / den).coerceIn(0f, 1f)
                    if (spec > 0f) oL[i] -= skin[i] * o.shine * spec * (oL[i] - p85) * 0.7f
                }
            }
        }

        // ---------------- preservação do tom (média da pele = original) ----------------
        run {
            var sw = 0.0; var dl = 0.0; var da = 0.0; var db = 0.0
            for (i in 0 until n) {
                val wv = skin[i] * cheeksWide[i]
                sw += wv; dl += (oL[i] - L[i]) * wv; da += (oA[i] - A[i]) * wv; db += (oB[i] - B[i]) * wv
            }
            if (sw > 1e-3) {
                val kl = (dl / sw).toFloat(); val ka = (da / sw).toFloat(); val kb = (db / sw).toFloat()
                for (i in 0 until n) { oL[i] -= skin[i] * kl; oA[i] -= skin[i] * ka; oB[i] -= skin[i] * kb }
            }
        }

        // ---------------- lip tint ----------------
        if (o.lip > 0f) {
            val T = BeautyOptions.LIP_COLORS[o.lipColor] ?: BeautyOptions.LIP_COLORS.values.first()
            val outer = polys(LIPS_OUT, hull = false)
            val inner = polys(LIPS_IN, hull = false)
            for (i in 0 until n) outer[i] = (outer[i] - inner[i]).coerceIn(0f, 1f)
            val lips = gauss(outer, cw, ch, fw * 0.005f)
            val core = ArrayList<Int>()
            for (i in 0 until n) if (lips[i] > 0.5f) core += i
            if (core.size > 20) {
                fun med(arr: FloatArray): Float { val v = core.map { arr[it] }.sorted(); return v[v.size / 2] }
                val lipL = med(L); val lipA = med(A); val lipB = med(B)
                for (i in 0 until n) {
                    val k = (lips[i] * o.lip).coerceIn(0f, 0.85f)
                    if (k <= 0f) continue
                    oA[i] += k * (T.a - lipA)
                    oB[i] += k * (T.b - lipB)
                    oL[i] += k * (T.l - lipL) * (0.6f + 0.4f * (oL[i] / max(lipL, 1f)).coerceIn(0f, 1.5f))
                }
            }
        }

        // ---------------- blush ----------------
        if (o.blush > 0f) {
            val T = BeautyOptions.BLUSH_COLORS[o.blushColor] ?: BeautyOptions.BLUSH_COLORS.values.first()
            mc.clear()
            for ((apple, ear, high) in listOf(Triple(50, 234, 117), Triple(280, 454, 346))) {
                val cx = fx[apple] * 0.6f + fx[high] * 0.25f + fx[ear] * 0.15f
                val cy = fy[apple] * 0.6f + fy[high] * 0.25f + fy[ear] * 0.15f
                val ang = Math.toDegrees(atan2((fy[ear] - fy[apple]).toDouble(), (fx[ear] - fx[apple]).toDouble())).toFloat()
                mc.canvas.save()
                mc.canvas.rotate(ang - 15f, cx, cy)
                mc.canvas.drawOval(RectF(cx - fw * 0.12f, cy - fw * 0.075f, cx + fw * 0.12f, cy + fw * 0.075f), mc.paint)
                mc.canvas.restore()
            }
            val bm = gauss(mc.toFloat(), cw, ch, fw * 0.05f)
            for (i in 0 until n) {
                val k = (bm[i] * skin[i] * o.blush * 1.4f).coerceIn(0f, 0.7f)
                if (k <= 0f) continue
                oA[i] += k * (T.a - muA) * 0.8f
                oB[i] += k * (T.b - muB) * 0.8f
                oL[i] += k * (T.l - mL) * 0.3f
            }
        }

        // ---------------- iluminador ----------------
        if (o.highlight > 0f) {
            val T = BeautyOptions.HIGHLIGHT_COLORS[o.highlightColor] ?: BeautyOptions.HIGHLIGHT_COLORS.values.first()
            mc.clear()
            val stroke = Paint(mc.paint).apply { style = Paint.Style.STROKE; strokeWidth = max(2f, fw * 0.035f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
            for (line in listOf(intArrayOf(116, 117, 118), intArrayOf(345, 346, 347), intArrayOf(168, 6, 197, 195), intArrayOf(151, 9))) {
                val p = Path()
                line.forEachIndexed { k, i -> if (k == 0) p.moveTo(fx[i], fy[i]) else p.lineTo(fx[i], fy[i]) }
                mc.canvas.drawPath(p, stroke)
            }
            mc.canvas.drawCircle(fx[0] * 0.7f + fx[164] * 0.3f, fy[0] * 0.7f + fy[164] * 0.3f, fw * 0.02f, mc.paint)
            mc.canvas.drawCircle(fx[175], fy[175], fw * 0.025f, mc.paint)
            val hm = gauss(mc.toFloat(), cw, ch, fw * 0.025f)
            for (i in 0 until n) {
                val sheen = (0.35f + 0.65f * (0.6f * fmap[i] + 0.4f * umap[i])).coerceIn(0f, 1f)
                val k = (hm[i] * skin[i] * o.highlight * sheen * 1.2f).coerceIn(0f, 0.9f)
                if (k <= 0f) continue
                oL[i] += k * (T.l - oL[i]) * 0.45f
                oA[i] += k * (T.a - oA[i]) * 0.35f
                oB[i] += k * (T.b - oB[i]) * 0.35f
            }
        }

        // proteção: qualquer valor inválido volta ao pixel original (nunca sai preto)
        for (i in 0 until n) {
            if (oL[i].isNaN() || oA[i].isNaN() || oB[i].isNaN()) { oL[i] = L[i]; oA[i] = A[i]; oB[i] = B[i] }
        }
        fromLab(oL, oA, oB, px)
        bmp.setPixels(px, 0, cw, x0, y0, cw, ch)
        mc.bmp.recycle()
    }

    private fun dilate(m: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        // dilatação aproximada: caixa + limiar
        val b = box(m, w, h, r)
        return FloatArray(m.size) { if (b[it] > 0.02f) 1f else 0f }
    }
}
