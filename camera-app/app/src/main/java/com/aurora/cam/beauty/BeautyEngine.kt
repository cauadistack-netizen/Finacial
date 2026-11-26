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
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Cor em Lab (L 0..100). */
data class LabColor(val l: Float, val a: Float, val b: Float)

/**
 * Make copiada de uma foto de referência. Cores absolutas da foto + a pele de referência,
 * para corrigir metade da diferença de luz/pele ao aplicar em você.
 * Blush é guardado como deslocamento (ΔL, Δa, Δb) em relação à pele.
 */
data class CustomMakeup(
    val refSkin: LabColor,
    val lip: LabColor? = null,
    val blush: LabColor? = null,
    val shadow: LabColor? = null,
)

/**
 * Opções de beleza. Cores escolhidas para pele morena média de subtom quente.
 * Cor "foto" = usar a cor copiada de uma foto ([custom]).
 */
data class BeautyOptions(
    val enabled: Boolean = false,
    val smooth: Float = 0.35f,
    val spots: Float = 0.95f,
    val texture: Float = 1f,
    /** Tamanho do "poro" preservado (fração da largura do rosto). */
    val poreScale: Float = 0.0035f,
    val even: Float = 0.55f,
    val underEye: Float = 0.5f,
    val shine: Float = 0.5f,
    val softLight: Float = 0.3f,
    /** Luz automática: estima direção/dureza da luz pela malha 3D e suaviza sombras duras. */
    val relight: Float = 0.6f,
    val glow: Float = 0.3f,
    val aegyo: Float = 0f,
    val lip: Float = 0f,
    val lipColor: String = "natural",
    val lipGradient: Float = 0f,
    val gloss: Float = 0.3f,
    val blush: Float = 0f,
    val blushColor: String = "terracota",
    val blushLift: Float = 0f,
    val blushStyle: String = "classico",
    val highlight: Float = 0f,
    val highlightColor: String = "pessego",
    val shadow: Float = 0f,
    val shadowColor: String = "marrom",
    val custom: CustomMakeup? = null,
) {
    companion object {
        const val FROM_PHOTO = "foto"
        const val SUNBURN = "sunburn"
        const val RUBOR = "rubor"
        /** Cores de blush relativas à própria pele (ΔL, Δa, Δb): "rubor" = vermelho natural de quem bebeu. */
        val BLUSH_DELTAS = linkedMapOf("rubor" to LabColor(-1f, 10f, -1f))
        const val CLASSIC = "classico"
        val LIP_COLORS = linkedMapOf(
            "natural" to LabColor(40f, 30f, 14f),
            "caramelo" to LabColor(46f, 22f, 22f),
            "cereja" to LabColor(36f, 40f, 20f),
            "vermelho" to LabColor(34f, 40f, 22f),
            "tijolo" to LabColor(36f, 32f, 24f),
            "vinho" to LabColor(30f, 30f, 12f),
            "coral" to LabColor(52f, 40f, 30f),
            "cacau" to LabColor(42f, 20f, 18f),
            "berry" to LabColor(30f, 34f, 12f),
        )
        val BLUSH_COLORS = linkedMapOf(
            "rubor" to LabColor(50f, 32f, 16f),        // só para a amostra; o efeito usa BLUSH_DELTAS
            "vinho" to LabColor(38f, 26f, 14f),
            "terracota" to LabColor(52f, 30f, 28f),
            "pessego" to LabColor(66f, 24f, 30f),
            "coral" to LabColor(58f, 34f, 30f),
            "bronze" to LabColor(48f, 16f, 30f),
            "rosado" to LabColor(54f, 30f, 18f),
        )
        val HIGHLIGHT_COLORS = linkedMapOf(
            "pessego" to LabColor(86f, 14f, 32f),     // laranja suave
            "dourado" to LabColor(88f, 4f, 26f),
            "bronze" to LabColor(80f, 10f, 30f),
            "champagne" to LabColor(92f, 3f, 14f),
        )
        val SHADOW_COLORS = linkedMapOf(
            "marrom" to LabColor(36f, 12f, 18f),
            "bronze" to LabColor(48f, 14f, 30f),
            "pessego" to LabColor(58f, 20f, 26f),
            "vinho" to LabColor(32f, 24f, 8f),
        )

        private val SKIN = BeautyOptions(true, smooth = 0.35f, underEye = 0.55f, shine = 0.5f, softLight = 0f, relight = 0.6f, glow = 0.35f)

        /** Looks prontos — cores pela orientação para pele morena de subtom quente. */
        val PRESETS = linkedMapOf(
            "Pele" to SKIN,
            "Natural" to SKIN.copy(lip = 0.55f, lipColor = "caramelo", gloss = 0.4f, blush = 0.5f, blushColor = "pessego", highlight = 0.8f),
            "Rubor" to SKIN.copy(lip = 0.5f, lipColor = "natural", gloss = 0.6f, blush = 0.6f, blushColor = RUBOR, blushStyle = RUBOR, highlight = 0.8f),
            "Coreano" to SKIN.copy(smooth = 0.55f, texture = 0.9f, glow = 0.6f, aegyo = 0.5f, lip = 0.75f, lipColor = "cereja",
                lipGradient = 1f, gloss = 0.7f, blush = 0.55f, blushColor = "coral", blushLift = 0.7f, highlight = 0.75f),
            "Glow dourado" to SKIN.copy(glow = 0.7f, lip = 0.5f, lipColor = "caramelo", gloss = 0.8f, blush = 0.4f, blushColor = "bronze",
                highlight = 1f, highlightColor = "dourado"),
            "Terracota" to SKIN.copy(lip = 0.65f, lipColor = "tijolo", blush = 0.6f, blushColor = "terracota", highlight = 0.85f,
                highlightColor = "dourado", shadow = 0.45f, shadowColor = "bronze"),
            "Vinho" to SKIN.copy(lip = 0.85f, lipColor = "vinho", gloss = 0.3f, blush = 0.6f, blushColor = RUBOR, blushStyle = RUBOR,
                highlight = 0.8f, highlightColor = "bronze", shadow = 0.5f, shadowColor = "vinho"),
            "Marcante" to SKIN.copy(lip = 0.75f, lipColor = "vermelho", blush = 0.5f, blushColor = "terracota", highlight = 0.9f,
                highlightColor = "dourado", shadow = 0.55f, shadowColor = "marrom"),
        )
    }
}

/**
 * Motor de beleza guiado pela malha 3D de 478 pontos do rosto.
 * Port do protótipo validado em Python (mesmas fórmulas, mesma ordem).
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
    val LID_R = intArrayOf(33,246,161,160,159,158,157,173,133,55,65,52,53,46)
    val LID_L = intArrayOf(263,466,388,387,386,385,384,398,362,285,295,282,283,276)
    val LOWER_LID_R = intArrayOf(33,7,163,144,145,153,154,155,133)
    val LOWER_LID_L = intArrayOf(263,249,390,373,374,380,381,382,362)
    val NOSE_REF = intArrayOf(168,6,197,195,5)
    val TROUGH_R = intArrayOf(228,229,230,231,232,233,117,118,119,120,121,128,245)
    val TROUGH_L = intArrayOf(448,449,450,451,452,453,346,347,348,349,350,357,465)
    val NOSE_LOW = intArrayOf(48,64,98,97,2,326,327,294,278,344,440,275,4,45,220,115)
    val NOSE_BRIDGE = intArrayOf(168,197,195,5,4,45,275)

    class Face(val x: FloatArray, val y: FloatArray, val facing: FloatArray, val up: FloatArray,
               /** normais unitárias por vértice [nx, ny, nz] (para estimar a luz) */
               val normals: Array<FloatArray>? = null)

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
        val r = max(1, (sqrt(12f * sigma * sigma / 3f + 1f) - 1f).toInt() / 2)
        repeat(3) { Finisher.boxBlur(out, w, h, r) }
        return out
    }

    private fun box(src: FloatArray, w: Int, h: Int, r: Int) = src.copyOf().also { Finisher.boxBlur(it, w, h, r) }

    private fun guided(I: FloatArray, w: Int, h: Int, r: Int, eps: Float): FloatArray {
        val n = I.size
        val mI = box(I, w, h, r)
        val mII = box(FloatArray(n) { I[it] * I[it] }, w, h, r)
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

    /** Máximo/mínimo numa janela quadrada (2r+1), separável, O(n) por deque. */
    private fun rankFilter(src: FloatArray, w: Int, h: Int, r: Int, isMax: Boolean): FloatArray {
        val tmp = FloatArray(src.size)
        val out = FloatArray(src.size)
        fun better(a: Float, b: Float) = if (isMax) a >= b else a <= b
        IntStream.range(0, h).parallel().forEach { y ->
            val dq = IntArray(w); var head = 0; var tail = 0
            val row = y * w
            var nextIn = 0
            for (x in 0 until w) {
                val hi = min(w - 1, x + r)
                while (nextIn <= hi) {
                    val v = src[row + nextIn]
                    while (tail > head && better(v, src[row + dq[tail - 1]])) tail--
                    dq[tail++] = nextIn; nextIn++
                }
                while (dq[head] < x - r) head++
                tmp[row + x] = src[row + dq[head]]
            }
        }
        IntStream.range(0, w).parallel().forEach { x ->
            val dq = IntArray(h); var head = 0; var tail = 0
            var nextIn = 0
            for (y in 0 until h) {
                val hi = min(h - 1, y + r)
                while (nextIn <= hi) {
                    val v = tmp[nextIn * w + x]
                    while (tail > head && better(v, tmp[dq[tail - 1] * w + x])) tail--
                    dq[tail++] = nextIn; nextIn++
                }
                while (dq[head] < y - r) head++
                out[y * w + x] = tmp[dq[head] * w + x]
            }
        }
        return out
    }

    // ------------------------------------------------------------------ máscaras (Canvas)

    private class MaskCanvas(val w: Int, val h: Int) {
        val bmp: Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
        val canvas = Canvas(bmp)
        val paint = Paint().apply { isAntiAlias = true; color = 0xFF000000.toInt() }
        fun clear() = bmp.eraseColor(0)
        fun toFloat(): FloatArray {
            val buf = ByteBuffer.allocate(bmp.rowBytes * h)
            bmp.copyPixelsToBuffer(buf)
            val arr = buf.array()
            val rb = bmp.rowBytes
            return FloatArray(w * h) { i -> (arr[(i / w) * rb + i % w].toInt() and 0xFF) / 255f }
        }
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

    /** Contexto do rosto recortado (compartilhado por aplicar e extrair). */
    private class Ctx(bmp: Bitmap, face: Face) {
        val W = bmp.width
        val H = bmp.height
        val fw = abs(face.x[454] - face.x[234]).coerceAtLeast(20f)
        val x0: Int; val y0: Int; val cw: Int; val ch: Int
        val n: Int
        val px: IntArray
        val fx: FloatArray
        val fy: FloatArray
        val L: FloatArray; val A: FloatArray; val B: FloatArray
        val mc: MaskCanvas

        init {
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (i in FACE_OVAL) { minX = min(minX, face.x[i]); maxX = max(maxX, face.x[i]); minY = min(minY, face.y[i]); maxY = max(maxY, face.y[i]) }
            x0 = max(0, (minX - fw * 0.4f).toInt())
            y0 = max(0, (minY - fw * 0.4f).toInt())
            val x1 = min(W, (maxX + fw * 0.4f).toInt())
            val y1 = min(H, (maxY + fw * 0.4f).toInt())
            cw = max(1, x1 - x0); ch = max(1, y1 - y0)
            n = cw * ch
            px = IntArray(n)
            bmp.getPixels(px, 0, cw, x0, y0, cw, ch)
            fx = FloatArray(face.x.size) { face.x[it] - x0 }
            fy = FloatArray(face.y.size) { face.y[it] - y0 }
            L = FloatArray(n); A = FloatArray(n); B = FloatArray(n)
            toLab(px, L, A, B)
            mc = MaskCanvas(cw, ch)
        }

        fun xs(idx: IntArray) = FloatArray(idx.size) { fx[idx[it]] }
        fun ys(idx: IntArray) = FloatArray(idx.size) { fy[idx[it]] }
        fun pt(i: Int) = floatArrayOf(fx[i], fy[i])

        fun path(idx: IntArray, hull: Boolean, close: Boolean = true): Path {
            val xs = xs(idx); val ys = ys(idx)
            val order = if (hull) convexHull(xs, ys) else idx.indices.toList()
            val p = Path()
            order.forEachIndexed { k, i -> if (k == 0) p.moveTo(xs[i], ys[i]) else p.lineTo(xs[i], ys[i]) }
            if (close) p.close()
            return p
        }

        fun polys(vararg sets: IntArray, hull: Boolean = true): FloatArray {
            mc.clear()
            for (s in sets) mc.canvas.drawPath(path(s, hull), mc.paint)
            return mc.toFloat()
        }

        fun lines(width: Float, vararg sets: Pair<IntArray, Float>, closed: Boolean = false, dy: Float = 0f): FloatArray {
            mc.clear()
            val p = Paint(mc.paint).apply {
                style = Paint.Style.STROKE; strokeWidth = width; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
                xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
            }
            for ((idx, wgt) in sets) {
                val path = Path()
                idx.forEachIndexed { k, i -> if (k == 0) path.moveTo(fx[i], fy[i] + dy) else path.lineTo(fx[i], fy[i] + dy) }
                if (closed) path.close()
                p.alpha = (255 * wgt).toInt().coerceIn(0, 255)
                mc.canvas.drawPath(path, p)
            }
            return mc.toFloat()
        }

        fun stats(mask: FloatArray): FloatArray {   // [medianaL, desvioL, médiaA, médiaB]
            val vals = ArrayList<Float>()
            for (i in 0 until n) if (mask[i] > 0.5f) vals += L[i]
            if (vals.size < 20) return floatArrayOf(50f, 8f, 15f, 20f)
            vals.sort()
            val lo = vals[vals.size / 10]; val hi = vals[vals.size * 9 / 10]
            val sel = ArrayList<Int>()
            for (i in 0 until n) if (mask[i] > 0.5f && L[i] > lo && L[i] < hi) sel += i
            if (sel.isEmpty()) return floatArrayOf(vals[vals.size / 2], 8f, 15f, 20f)
            val ls = sel.map { L[it] }.sorted()
            val mean = ls.average().toFloat()
            val sd = sqrt(ls.map { (it - mean) * (it - mean) }.average()).toFloat() + 1e-3f
            return floatArrayOf(ls[ls.size / 2], sd, sel.map { A[it] }.average().toFloat(), sel.map { B[it] }.average().toFloat())
        }
    }

    private fun gaussOf(c: Ctx, a: FloatArray, sigma: Float) = gauss(a, c.cw, c.ch, sigma)
    private fun median(vals: List<Float>) = vals.sorted()[vals.size / 2]

    // ------------------------------------------------------------------ aplicar

    /**
     * [faceSkin]: amostrador da IA de segmentação (x, y normalizados no bitmap -> 0..1 de "pele do rosto"),
     * ou null para usar só a malha + cor.
     */
    fun apply(bmp: Bitmap, face: Face, tris: IntArray, o: BeautyOptions, faceSkin: ((Float, Float) -> Float)? = null) {
        val c = Ctx(bmp, face)
        if (c.cw < 32 || c.ch < 32) return
        val n = c.n; val cw = c.cw; val ch = c.ch; val fw = c.fw
        val L = c.L; val A = c.A; val B = c.B
        val fx = c.fx; val fy = c.fy

        // ---------------- máscara de pele ----------------
        val faceM = c.polys(FACE_OVAL)
        val holesRaw = c.polys(EYE_R, EYE_L, BROW_R, BROW_L, LIPS_OUT)
        val holes = box(holesRaw, cw, ch, max(1, (fw * 0.012f).toInt())).let { b -> FloatArray(n) { if (b[it] > 0.02f) 1f else 0f } }
        val cheeks = c.polys(CHEEK_R, CHEEK_L)
        val st = c.stats(cheeks)
        val mL = st[0]; val sL = st[1]; val muA = st[2]; val muB = st[3]
        // cor da pele independente da luz: croma relativo ao brilho (pele na sombra mantém a proporção)
        val Lsm = gaussOf(c, L, fw * 0.004f)
        val Asm = gaussOf(c, A, fw * 0.004f); val Bsm = gaussOf(c, B, fw * 0.004f)
        val nA = FloatArray(n) { Asm[it] / (Lsm[it] + 5f) }
        val nB = FloatArray(n) { Bsm[it] / (Lsm[it] + 5f) }
        val refIdx = ArrayList<Int>()
        run {
            val vals = ArrayList<Float>(); for (i in 0 until n) if (cheeks[i] > 0.5f) vals += L[i]
            vals.sort()
            val lo = vals[vals.size / 10]; val hi = vals[vals.size * 9 / 10]
            for (i in 0 until n) if (cheeks[i] > 0.5f && L[i] > lo && L[i] < hi) refIdx += i
        }
        val sc = mL + 5f
        var muNA = 0.0; var muNB = 0.0
        for (i in refIdx) { muNA += nA[i]; muNB += nB[i] }
        muNA /= refIdx.size; muNB /= refIdx.size
        var saa = 0.0; var sbb = 0.0; var sab = 0.0
        for (i in refIdx) {
            val da = (nA[i] - muNA) * sc; val db = (nB[i] - muNB) * sc
            saa += da * da; sbb += db * db; sab += da * db
        }
        val cnt = refIdx.size
        val cAA = (saa / max(cnt - 1, 1)).toFloat() + 4f
        val cBB = (sbb / max(cnt - 1, 1)).toFloat() + 4f
        val cAB = (sab / max(cnt - 1, 1)).toFloat()
        val det = cAA * cBB - cAB * cAB
        val iAA = cBB / det; val iBB = cAA / det; val iAB = -cAB / det
        // pelo preto/escuro é quase sem cor; a pele na sombra continua colorida
        val A6 = gaussOf(c, A, fw * 0.006f); val B6 = gaussOf(c, B, fw * 0.006f); val L6 = gaussOf(c, L, fw * 0.006f)
        val satR = FloatArray(n) { hypot(A6[it], B6[it]) / (L6[it] + 5f) }
        val satSkin = median(refIdx.map { satR[it] })

        // pelos: muito escuro = pelo; moderadamente escuro só com textura de fios
        // (sombra lisa e manchinhas isoladas NÃO são pelo)
        val Lb = gaussOf(c, L, fw * 0.01f)
        val L2b = gaussOf(c, FloatArray(n) { L[it] * L[it] }, fw * 0.01f)
        val ai: FloatArray? = faceSkin?.let { sampler ->
            val raw = FloatArray(n) { i -> sampler((c.x0 + i % cw + 0.5f) / c.W, (c.y0 + i / cw + 0.5f) / c.H) }
            gaussOf(c, raw, fw * 0.012f)
        }
        // zona de barba (bigode, cantos da boca, cavanhaque): pelos ralos também contam
        val lipsM = c.polys(LIPS_OUT)
        val zoneA = rankFilter(lipsM, cw, ch, max(1, (fw * 0.07f).toInt()), true)
        val zoneB = c.polys(LIPS_OUT + intArrayOf(152, 148, 377, 176, 400))
        val beardZone = gaussOf(c, FloatArray(n) { (zoneA[it] + zoneB[it]).coerceIn(0f, 1f) }, fw * 0.02f)
        // eixo queixo (t=0) -> meio da testa (t=1)
        val axX = fx[10] - fx[152]; val axY = fy[10] - fy[152]
        val ln2 = axX * axX + axY * axY + 1e-6f
        val tAxis = FloatArray(n) { i -> ((i % cw - fx[152]) * axX + (i / cw - fy[152]) * axY) / ln2 }
        val dark0 = FloatArray(n)
        val pcA = FloatArray(n)
        for (i in 0 until n) {
            val da = ((nA[i] - muNA) * sc).toFloat(); val db = ((nB[i] - muNB) * sc).toFloat()
            pcA[i] = exp(-(da * da * iAA + 2f * da * db * iAB + db * db * iBB) / 18f)
            val hairness = ((0.8f * satSkin - satR[i]) / (0.35f * satSkin)).coerceIn(0f, 1f)
            val std = sqrt(max(0f, L2b[i] - Lb[i] * Lb[i]))
            val tex = ((std - 0.6f * sL) / (0.6f * sL)).coerceIn(0f, 1f)
            val very = ((mL - 4f * sL - Lb[i]) / (1.2f * sL)).coerceIn(0f, 1f)
            val mod = ((mL - 2.6f * sL - Lb[i]) / (1.2f * sL)).coerceIn(0f, 1f)
            val mod2 = ((mL - 1.5f * sL - Lb[i]) / sL).coerceIn(0f, 1f)
            val lowFace = ((0.6f - tAxis[i]) / 0.15f).coerceIn(0f, 1f)   // barba não cresce na testa
            dark0[i] = max(max(very, mod * tex * lowFace) * hairness, beardZone[i] * mod2)
        }
        val dark = dark0
        val darkF = gaussOf(c, dark0, fw * 0.004f)
        // transição suave: o efeito vai sumindo numa faixa larga depois do contorno do rosto
        val ovalSoft = gaussOf(c, rankFilter(faceM, cw, ch, max(1, (fw * 0.03f).toInt()), true), fw * 0.05f)
        val holesF = gaussOf(c, holes, fw * 0.01f)
        // região: com a IA vai até a linha do cabelo e só some abaixo do queixo
        val region = FloatArray(n) { i ->
            if (ai == null) ovalSoft[i] else {
                val up = ((tAxis[i] + 0.25f) / 0.3f).coerceIn(0f, 1f)
                max(ovalSoft[i], up) * (ai[i] * 1.25f).coerceIn(0f, 1f)
            }
        }
        val skin = FloatArray(n) { i -> (region[i] * (1f - holesF[i]) * pcA[i] * (1f - darkF[i])).coerceIn(0f, 1f) }
        val cheeksWide = gaussOf(c, c.polys(CHEEK_R, CHEEK_L, FOREHEAD_PT), fw * 0.03f)
        var oL = L.copyOf(); var oA = A.copyOf(); var oB = B.copyOf()

        // ---------------- suavização (base natural) ----------------
        val s = o.smooth
        if (s > 0f) {
            val r = max(2, (fw * 0.016f).toInt())
            val base = guided(L, cw, ch, r, (0.45f * sL) * (0.45f * sL))
            val g1 = gaussOf(c, L, fw * o.poreScale)   // poros (até ~3-4 px numa foto de 12 MP) voltam
            val gA = gaussOf(c, A, fw * 0.03f); val gB = gaussOf(c, B, fw * 0.03f)
            val ev = o.even * s
            for (i in 0 until n) {
                val target = base[i] + (L[i] - g1[i]) * o.texture
                oL[i] = L[i] + skin[i] * s * (target - L[i])
                oA[i] = A[i] + skin[i] * ev * (gA[i] - A[i])
                oB[i] = B[i] + skin[i] * ev * (gB[i] - B[i])
            }
        }

        // ---------------- remoção pontual de imperfeições ----------------
        if (o.spots > 0f) {
            val k = max(3, (fw * 0.04f).toInt()) or 1
            val r = k / 2
            val healed = gaussOf(c, rankFilter(rankFilter(oL, cw, ch, r, true), cw, ch, r, false), fw * 0.006f)
            val sm = gaussOf(c, oL, fw * 0.004f)
            val bgA = gaussOf(c, oA, fw * 0.03f)
            val bgB = gaussOf(c, oB, fw * 0.03f)
            val smA = gaussOf(c, oA, fw * 0.004f)
            val spot = FloatArray(n) { i ->
                val ds = ((healed[i] - sm[i] - 0.15f * sL) / (0.4f * sL)).coerceIn(0f, 1f)
                val red = ((smA[i] - bgA[i] - 1.5f) / 3f).coerceIn(0f, 1f)
                max(ds, red)
            }
            val ri = ((k / 2) or 1) / 2
            val innerRaw = rankFilter(FloatArray(n) { if (skin[it] > 0.6f) 1f else 0f }, cw, ch, ri, false)
            val noseLow = c.polys(NOSE_LOW)
            val faceIn = gaussOf(c, rankFilter(FloatArray(n) { if (region[it] > 0.5f) 1f else 0f }, cw, ch, max(1, (fw * 0.03f).toInt()), false), fw * 0.05f)
            for (i in 0 until n) {
                if (noseLow[i] > 0.5f) innerRaw[i] = 0f                           // narinas não são manchas
                innerRaw[i] *= (1f - (beardZone[i] * 1.5f).coerceIn(0f, 1f))      // pontos na barba são fios
                innerRaw[i] *= faceIn[i]                                          // contorno do rosto não é mancha
            }
            val inner = gaussOf(c, innerRaw, fw * 0.04f)
            val bm = gaussOf(c, spot, fw * 0.004f)
            val g2 = gaussOf(c, oL, fw * 0.0018f)
            val mean = gaussOf(c, oL, fw * 0.012f)
            for (i in 0 until n) {
                val kk = (bm[i] * skin[i] * inner[i] * o.spots * 1.2f).coerceIn(0f, 1f)
                if (kk <= 0f) continue
                // alvo = média da pele em volta: só a mancha sobe; textura de poro volta
                val fine = (oL[i] - g2[i]).coerceIn(-0.2f * sL, 0.35f * sL)
                val tgt = (mean[i] + fine * o.texture).coerceIn(oL[i], oL[i] + 2f * sL)
                oL[i] += kk * (tgt - oL[i])
                oA[i] += kk * (bgA[i] - oA[i])
                oB[i] += kk * (bgB[i] - oB[i])
            }
        }

        // ---------------- olheiras ----------------
        if (o.underEye > 0f) {
            val bandRaw = c.polys(UNDER_R, UNDER_L)
            val eyes = c.polys(EYE_R, EYE_L)
            val trough = c.polys(TROUGH_R, TROUGH_L)   // sulco entre a pálpebra e a maçã do rosto
            val band = gaussOf(c, FloatArray(n) { max((bandRaw[it] - eyes[it]).coerceIn(0f, 1f), trough[it]) }, fw * 0.025f)
            val lb = gaussOf(c, oL, fw * 0.012f)
            val lbWide = gaussOf(c, oL, fw * 0.05f)
            val k = o.underEye
            for (i in 0 until n) {
                val bm = band[i] * (1f - dark[i])
                if (bm <= 0.001f) continue
                // escuro em relação ao rosto OU à pele em volta
                val lift = max(max(0f, mL - lb[i]), (lbWide[i] - lb[i]).coerceIn(0f, 2f * sL))
                oL[i] += bm * k * lift * 0.85f
                oA[i] += bm * k * (muA - oA[i]) * 0.5f
                oB[i] += bm * k * (muB - oB[i]) * 0.5f
            }
        }

        // ---------------- 3D: mapas a partir da malha ----------------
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
                val a = tris[t]; val b = tris[t + 1]; val cc = tris[t + 2]
                path.reset(); path.moveTo(fx[a], fy[a]); path.lineTo(fx[b], fy[b]); path.lineTo(fx[cc], fy[cc]); path.close()
                paint.alpha = (255 * (face.facing[a] + face.facing[b] + face.facing[cc]) / 3f).toInt().coerceIn(0, 255)
                cF.drawPath(path, paint)
                paint.alpha = (255 * (face.up[a] + face.up[b] + face.up[cc]) / 3f).toInt().coerceIn(0, 255)
                cU.drawPath(path, paint)
                t += 3
            }
            fun read(b: Bitmap): FloatArray {
                val buf = ByteBuffer.allocate(b.rowBytes * ch); b.copyPixelsToBuffer(buf)
                val arr = buf.array(); val rb = b.rowBytes
                return FloatArray(n) { i -> (arr[(i / cw) * rb + i % cw].toInt() and 0xFF) / 255f }
            }
            fmap = gaussOf(c, read(bmpF), fw * 0.02f).also { for (i in it.indices) it[i] = it[i].coerceIn(0f, 1f) }
            umap = gaussOf(c, read(bmpU), fw * 0.02f).also { for (i in it.indices) it[i] = it[i].coerceIn(0f, 1f) }
            bmpF.recycle(); bmpU.recycle()
        }
        // ---------------- luz automática: estima de onde vem a luz e para onde reflete ----------------
        val LT: LightResult? = if (face.normals != null && (o.relight > 0f || o.highlight > 0f || o.glow > 0f))
            estimateLight(c, L, skin, face.normals, tris, o.relight) else null
        if (LT != null && o.relight > 0f) {
            for (i in 0 until n) {
                val f0 = LT.factor[i]
                if (f0 == 1f) continue
                val t0 = (oL[i].coerceIn(0f, 100f) + 16f) / 116f
                val y = (t0 * t0 * t0 * f0).coerceIn(0f, 1f)
                oL[i] = 116f * cbrt(y) - 16f
            }
        }
        if (o.softLight > 0f) {
            val lb = gaussOf(c, oL, fw * 0.05f)
            for (i in 0 until n) {
                val shade = (mL - 1.2f * sL - lb[i]).coerceIn(0f, 2.5f * sL)
                oL[i] += skin[i] * o.softLight * fmap[i].pow(1.5f) * shade * 0.5f
            }
        }
        if (o.shine > 0f) {
            val vals = ArrayList<Float>()
            for (i in 0 until n) if (skin[i] > 0.5f) vals += oL[i]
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

        // ---------------- preservação do tom ----------------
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

        val cust = o.custom
        fun adapt(col: LabColor): LabColor {
            val rs = cust?.refSkin ?: return col
            return LabColor(col.l + 0.5f * (mL - rs.l), col.a + 0.5f * (muA - rs.a), col.b + 0.5f * (muB - rs.b))
        }

        // ---------------- glow ----------------
        if (o.glow > 0f) {
            c.mc.clear()
            fun mix(a: Int, b: Int, t: Float) = floatArrayOf(fx[a] * t + fx[b] * (1 - t), fy[a] * t + fy[b] * (1 - t))
            for ((pp, rr) in listOf(mix(117, 50, 0.5f) to 0.11f, mix(346, 280, 0.5f) to 0.11f, mix(151, 9, 0.6f) to 0.10f,
                    c.pt(6) to 0.05f, c.pt(175) to 0.05f)) {
                c.mc.canvas.drawCircle(pp[0], pp[1], fw * rr, c.mc.paint)
            }
            val gm0 = gaussOf(c, c.mc.toFloat(), fw * 0.06f)
            val lb = gaussOf(c, oL, fw * 0.03f)
            for (i in 0 until n) {
                val where = if (LT != null) 0.5f * fmap[i] + 0.5f * (LT.spec[i] * 1.5f).coerceIn(0f, 1f) else fmap[i]
                val gm = gm0[i] * skin[i] * (0.3f + 0.7f * where)
                if (gm <= 0f) continue
                oL[i] += o.glow * gm * max(0f, oL[i] - lb[i] + 0.25f * sL) * 0.9f
            }
        }

        // ---------------- aegyo-sal ----------------
        if (o.aegyo > 0f) {
            val am0 = c.lines(max(2f, (fw * 0.02f).toInt().toFloat()), LOWER_LID_R to 1f, LOWER_LID_L to 1f, dy = fw * 0.022f)
            val am = gaussOf(c, am0, fw * 0.012f)
            for (i in 0 until n) {
                val v = am[i] * (1f - dark[i])
                if (v > 0f) oL[i] += o.aegyo * v * max(0f, mL + 6f - oL[i]) * 0.6f
            }
        }

        // ---------------- sombra ----------------
        if (o.shadow > 0f) {
            val T = if (o.shadowColor == BeautyOptions.FROM_PHOTO && cust?.shadow != null) adapt(cust.shadow)
            else BeautyOptions.SHADOW_COLORS[o.shadowColor] ?: BeautyOptions.SHADOW_COLORS.values.first()
            val lidA = c.polys(LID_R, LID_L)
            val lidH = c.polys(EYE_R, EYE_L, BROW_R, BROW_L)
            val lid = FloatArray(n) { (lidA[it] - lidH[it]).coerceIn(0f, 1f) }
            val lash = gaussOf(c, c.lines(max(2f, (fw * 0.03f).toInt().toFloat()), LID_R.copyOf(9) to 1f, LID_L.copyOf(9) to 1f), fw * 0.025f)
            val lashMax = (lash.maxOrNull() ?: 1f) + 1e-6f
            val lidF = gaussOf(c, lid, fw * 0.012f)
            val lidVals = ArrayList<Float>(); for (i in 0 until n) if (lid[i] > 0.5f) lidVals += L[i]
            val lidL = if (lidVals.isNotEmpty()) median(lidVals) else mL
            for (i in 0 until n) {
                val k = (lidF[i] * (0.4f + 0.6f * lash[i] / lashMax) * o.shadow * 1.3f).coerceIn(0f, 0.9f) * (1f - dark[i] * 0.7f)
                if (k <= 0f) continue
                oA[i] += k * (T.a - oA[i]) * 0.8f
                oB[i] += k * (T.b - oB[i]) * 0.8f
                oL[i] += k * (T.l - lidL) * 0.8f
            }
        }

        // ---------------- lip tint (cheio ou degradê) + brilho ----------------
        if (o.lip > 0f) {
            val T = if (o.lipColor == BeautyOptions.FROM_PHOTO && cust?.lip != null) adapt(cust.lip)
            else BeautyOptions.LIP_COLORS[o.lipColor] ?: BeautyOptions.LIP_COLORS.values.first()
            val outer = c.polys(LIPS_OUT, hull = false)
            val inner = c.polys(LIPS_IN, hull = false)
            val lips = FloatArray(n) { (outer[it] - inner[it]).coerceIn(0f, 1f) }
            var lipsF = gaussOf(c, lips, fw * 0.005f)
            val core = ArrayList<Int>(); for (i in 0 until n) if (lipsF[i] > 0.5f) core += i
            if (core.size > 20) {
                val lipL = median(core.map { L[it] }); val lipA = median(core.map { A[it] }); val lipB = median(core.map { B[it] })
                val gr = o.lipGradient
                var wgt: FloatArray? = null
                if (gr > 0f) {
                    val line = gaussOf(c, c.lines(max(2f, (fw * 0.02f).toInt().toFloat()), LIPS_IN to 1f, closed = true), fw * 0.022f)
                    val cv = core.map { line[it] }.sorted()
                    val p95 = cv[min(cv.size - 1, (cv.size * 0.95).toInt())] + 1e-6f
                    wgt = FloatArray(n) { i -> (1f - gr) + gr * (0.15f + 0.85f * (line[i] / p95).coerceIn(0f, 1f).pow(0.8f)) }
                    lipsF = gaussOf(c, lips, fw * 0.012f)
                }
                for (i in 0 until n) {
                    val lf = lipsF[i]
                    if (lf <= 0f) continue
                    val k = (lf * o.lip * (wgt?.get(i) ?: 1f) * 1.15f).coerceIn(0f, 0.95f)
                    oA[i] += k * (T.a - lipA)
                    oB[i] += k * (T.b - lipB)
                    oL[i] += k * (T.l - lipL) * (0.6f + 0.4f * (oL[i] / max(lipL, 1f)).coerceIn(0f, 1.5f))
                }
                if (o.gloss > 0f) {   // boca "suculenta": realça as luzes dos lábios já tingidos
                    val lm = gaussOf(c, oL, fw * 0.01f)
                    for (i in 0 until n) if (lipsF[i] > 0f) oL[i] += o.gloss * lipsF[i] * max(0f, oL[i] - lm[i]) * 1.6f
                }
            }
        }

        // ---------------- blush ----------------
        if (o.blush > 0f) {
            c.mc.clear()
            val lift = o.blushLift
            for (q in listOf(intArrayOf(50, 234, 117, 119), intArrayOf(280, 454, 346, 348))) {
                val (apple, ear, high, under) = q.toList()
                var cx = fx[apple] * 0.6f + fx[high] * 0.25f + fx[ear] * 0.15f
                var cy = fy[apple] * 0.6f + fy[high] * 0.25f + fy[ear] * 0.15f
                cx = cx * (1 - lift) + (fx[under] * 0.7f + fx[apple] * 0.3f) * lift
                cy = cy * (1 - lift) + (fy[under] * 0.7f + fy[apple] * 0.3f) * lift
                val ang = Math.toDegrees(atan2((fy[ear] - fy[apple]).toDouble(), (fx[ear] - fx[apple]).toDouble())).toFloat()
                val ax = fw * (0.12f - 0.02f * lift); val ay = fw * (0.075f + 0.02f * lift)
                c.mc.canvas.save(); c.mc.canvas.rotate(ang - 15f, cx, cy)
                c.mc.canvas.drawOval(RectF(cx - ax, cy - ay, cx + ax, cy + ay), c.mc.paint)
                c.mc.canvas.restore()
            }
            val bm: FloatArray
            if (o.blushStyle == BeautyOptions.RUBOR) {
                // rubor de quem bebeu: alto nas bochechas, ponte e um pouco da ponta do nariz
                c.mc.clear()
                fun mix(a: Int, b: Int, t: Float) = floatArrayOf(fx[a] * t + fx[b] * (1 - t), fy[a] * t + fy[b] * (1 - t))
                val uR = mix(118, 50, 0.35f); val uL = mix(347, 280, 0.35f)
                val oR = mix(234, 117, 0.3f); val oLft = mix(454, 346, 0.3f)
                val st = Paint(c.mc.paint).apply { style = Paint.Style.STROKE; strokeWidth = max(2f, (fw * 0.13f).toInt().toFloat()); strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
                val path = Path().apply { moveTo(oR[0], oR[1]); lineTo(uR[0], uR[1]); lineTo(fx[195], fy[195]); lineTo(uL[0], uL[1]); lineTo(oLft[0], oLft[1]) }
                c.mc.canvas.drawPath(path, st)
                for (p0 in listOf(uR, uL)) c.mc.canvas.drawOval(RectF(p0[0] - fw * 0.11f, p0[1] - fw * 0.08f, p0[0] + fw * 0.11f, p0[1] + fw * 0.08f), c.mc.paint)
                val half = Paint(c.mc.paint).apply { alpha = 128; xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
                c.mc.canvas.drawCircle(fx[4], fy[4], (fw * 0.035f).toInt().toFloat(), half)
                val band = gaussOf(c, c.mc.toFloat(), fw * 0.07f)
                val nose = gaussOf(c, c.polys(NOSE_BRIDGE), fw * 0.02f)
                bm = FloatArray(n) { i -> band[i] * (skin[i] + nose[i] * 0.8f).coerceIn(0f, 1f) }
            } else if (o.blushStyle == BeautyOptions.SUNBURN) {
                // "W": maçãs do rosto passando pela ponte do nariz (sem a ponta)
                c.mc.clear()
                fun mix(a: Int, b: Int, t: Float) = floatArrayOf(fx[a] * t + fx[b] * (1 - t), fy[a] * t + fy[b] * (1 - t))
                val pR = mix(50, 117, 0.55f); val pL = mix(280, 346, 0.55f)
                val oR = mix(234, 117, 0.4f); val oLft = mix(454, 346, 0.4f)
                val nb = mix(197, 195, 0.6f)
                val st = Paint(c.mc.paint).apply { style = Paint.Style.STROKE; strokeWidth = max(2f, (fw * 0.10f).toInt().toFloat()); strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
                val path = Path().apply { moveTo(oR[0], oR[1]); lineTo(pR[0], pR[1]); lineTo(nb[0], nb[1]); lineTo(pL[0], pL[1]); lineTo(oLft[0], oLft[1]) }
                c.mc.canvas.drawPath(path, st)
                for (p0 in listOf(pR, pL)) c.mc.canvas.drawOval(RectF(p0[0] - fw * 0.10f, p0[1] - fw * 0.07f, p0[0] + fw * 0.10f, p0[1] + fw * 0.07f), c.mc.paint)
                val band = gaussOf(c, c.mc.toFloat(), fw * 0.05f)
                val nose = gaussOf(c, c.polys(NOSE_BRIDGE), fw * 0.02f)
                bm = FloatArray(n) { i -> band[i] * (1f - 0.35f * nose[i]) * (skin[i] + nose[i] * 0.8f).coerceIn(0f, 1f) }
            } else {
                bm = gaussOf(c, c.mc.toFloat(), fw * (0.05f + 0.02f * lift))
            }
            val delta: LabColor? = BeautyOptions.BLUSH_DELTAS[o.blushColor]
                ?: if (o.blushColor == BeautyOptions.FROM_PHOTO) cust?.blush else null
            val useCustom = delta != null
            val T = BeautyOptions.BLUSH_COLORS[o.blushColor] ?: BeautyOptions.BLUSH_COLORS.values.first()
            val litB = gaussOf(c, oL, fw * 0.02f)
            for (i in 0 until n) {
                val lit = ((litB[i] - (mL - 2f * sL)) / (1.5f * sL)).coerceIn(0.25f, 1f)   // sombra: menos cor (evita hematoma)
                val k = (bm[i] * (if (o.blushStyle == BeautyOptions.SUNBURN || o.blushStyle == BeautyOptions.RUBOR) 1f else skin[i]) * o.blush * 1.4f).coerceIn(0f, 0.7f) * lit
                if (k <= 0f) continue
                if (useCustom) {
                    val d = delta!!
                    oA[i] += k * d.a / 0.7f; oB[i] += k * d.b / 0.7f; oL[i] += k * d.l / 0.7f
                } else {
                    oA[i] += k * (T.a - muA) * 0.8f
                    oB[i] += k * (T.b - muB) * 0.8f
                    oL[i] += k * min(0f, T.l - mL) * 0.3f
                }
            }
        }

        // ---------------- iluminador ----------------
        if (o.highlight > 0f) {
            val T = BeautyOptions.HIGHLIGHT_COLORS[o.highlightColor] ?: BeautyOptions.HIGHLIGHT_COLORS.values.first()
            val lw = max(2f, (fw * 0.045f).toInt().toFloat())
            val hm0 = c.lines(lw, intArrayOf(116, 117, 118) to 1f, intArrayOf(345, 346, 347) to 1f,
                intArrayOf(6, 197, 195) to 0.55f, intArrayOf(151, 9) to 0.35f)
            // círculos (arco do cupido, queixo): desenhados por cima na mesma máscara
            run {
                val tmp = MaskCanvas(cw, ch)
                tmp.canvas.drawCircle(fx[0] * 0.7f + fx[164] * 0.3f, fy[0] * 0.7f + fy[164] * 0.3f, (fw * 0.022f).toInt().toFloat(), tmp.paint)
                tmp.canvas.drawCircle(fx[175], fy[175], (fw * 0.028f).toInt().toFloat(), tmp.paint)
                val cm = tmp.toFloat(); tmp.bmp.recycle()
                for (i in 0 until n) if (cm[i] > hm0[i]) hm0[i] = cm[i]
            }
            val hm = gaussOf(c, hm0, fw * 0.035f)
            for (i in 0 until n) {
                // brilho onde a luz bate (n·l) e onde ela reflete de volta para a câmera
                val sheen = if (LT != null) (0.3f + 0.7f * (0.55f * LT.ndl[i] + 0.45f * (LT.spec[i] * 1.5f).coerceIn(0f, 1f))).coerceIn(0f, 1f)
                    else (0.3f + 0.7f * (0.6f * fmap[i] + 0.4f * umap[i])).coerceIn(0f, 1f)
                val k = (hm[i] * skin[i] * o.highlight * sheen * 1.6f).coerceIn(0f, 0.95f)
                if (k <= 0f) continue
                oL[i] += k * oL[i].coerceIn(0f, 100f) * 0.28f * (T.l / 88f)
                oB[i] += k * (T.b - oB[i]) * 0.35f
                oA[i] += k * (T.a - oA[i]) * 0.2f
            }
        }

        for (i in 0 until n) {
            if (oL[i].isNaN() || oA[i].isNaN() || oB[i].isNaN()) { oL[i] = L[i]; oA[i] = A[i]; oB[i] = B[i] }
        }
        fromLab(oL, oA, oB, c.px)
        bmp.setPixels(c.px, 0, cw, c.x0, c.y0, cw, ch)
        c.mc.bmp.recycle()
    }

    // ------------------------------------------------------------------ estimativa de luz

    class LightResult(val factor: FloatArray, val ndl: FloatArray, val spec: FloatArray,
                      val dir: FloatArray, val hardness: Float, val quality: Float)

    /** Preenche um triângulo com [v] (rasterização simples por centro de pixel). */
    private fun fillTri(dst: FloatArray, w: Int, h: Int, x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, v: Float) {
        val minX = max(0, kotlin.math.floor(min(x0, min(x1, x2))).toInt()); val maxX = min(w - 1, kotlin.math.ceil(max(x0, max(x1, x2))).toInt())
        val minY = max(0, kotlin.math.floor(min(y0, min(y1, y2))).toInt()); val maxY = min(h - 1, kotlin.math.ceil(max(y0, max(y1, y2))).toInt())
        val area = (x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0)
        if (abs(area) < 1e-6f) return
        for (yy in minY..maxY) for (xx in minX..maxX) {
            val px = xx.toFloat(); val py = yy.toFloat()
            val w0 = (x1 - px) * (y2 - py) - (y1 - py) * (x2 - px)
            val w1 = (x2 - px) * (y0 - py) - (y2 - py) * (x0 - px)
            val w2 = (x0 - px) * (y1 - py) - (y0 - py) * (x1 - px)
            if ((w0 >= 0 && w1 >= 0 && w2 >= 0) || (w0 <= 0 && w1 <= 0 && w2 <= 0)) dst[yy * w + xx] = v
        }
    }

    /**
     * Ajusta Y ≈ a + b·n (iluminação de 1ª ordem) nos vértices de pele, com mínimos quadrados
     * robustos. b aponta para a luz; |b|/a é a "dureza". Depois:
     *  - fator de luz: atenua a parte direcional (sombras duras) mantendo volume e brilho médio;
     *  - n·l: onde a luz bate; reflexo: onde a luz volta para a câmera (vetor meio-caminho).
     */
    private fun estimateLight(c: Ctx, L: FloatArray, skin: FloatArray, nv: Array<FloatArray>, tris: IntArray, strength: Float): LightResult? {
        val cw = c.cw; val ch = c.ch; val n = c.n; val fw = c.fw
        val Lb = gaussOf(c, L, fw * 0.01f)
        val rows = ArrayList<FloatArray>(); val ys = ArrayList<Float>(); val ws0 = ArrayList<Float>()
        for (i in nv[0].indices) {
            val x = c.fx[i].toInt(); val y = c.fy[i].toInt()
            if (x < 0 || y < 0 || x >= cw || y >= ch) continue
            val sk = skin[y * cw + x]
            if (sk <= 0.6f) continue
            val t0 = (Lb[y * cw + x].coerceIn(0f, 100f) + 16f) / 116f
            rows += floatArrayOf(1f, nv[0][i], nv[1][i], nv[2][i]); ys += t0 * t0 * t0; ws0 += sk
        }
        if (ys.size < 40) return null
        val m = ys.size
        val w = DoubleArray(m) { ws0[it].toDouble() }
        var coef = DoubleArray(4)
        repeat(3) {
            val M = Array(4) { DoubleArray(4) }; val v = DoubleArray(4)
            for (k in 0 until m) { val r = rows[k]; for (a in 0..3) { v[a] += w[k] * r[a] * ys[k]; for (b in 0..3) M[a][b] += w[k] * r[a] * r[b] } }
            coef = solve4(M, v) ?: return null
            var s2 = 0.0; var s = 0.0
            val res = DoubleArray(m) { k -> ys[k] - (0..3).sumOf { coef[it] * rows[k][it] } }
            for (k in 0 until m) { s += res[k]; s2 += res[k] * res[k] }
            val sd = sqrt(max(0.0, s2 / m - (s / m) * (s / m))) + 1e-6
            for (k in 0 until m) if (abs(res[k]) > 2.2 * sd) w[k] *= 0.1
        }
        var sw = 0.0; var sy = 0.0
        for (k in 0 until m) { sw += w[k]; sy += w[k] * ys[k] }
        val ym = sy / sw
        var ssr = 0.0; var sst = 0.0
        for (k in 0 until m) {
            val pred = (0..3).sumOf { coef[it] * rows[k][it] }
            ssr += w[k] * (ys[k] - pred) * (ys[k] - pred); sst += w[k] * (ys[k] - ym) * (ys[k] - ym)
        }
        val r2 = (1 - ssr / max(sst, 1e-12)).toFloat()
        val a = coef[0].toFloat(); val b = floatArrayOf(coef[1].toFloat(), coef[2].toFloat(), coef[3].toFloat())
        val bn = sqrt(b[0] * b[0] + b[1] * b[1] + b[2] * b[2])
        if (bn < 1e-5f || r2 < 0.25f) return null
        val hard = bn / max(a, 1e-4f)
        val ld = floatArrayOf(b[0] / bn, b[1] / bn, b[2] / bn)

        // mapas de normais por pixel (média por triângulo, suavizada e renormalizada)
        val mx = FloatArray(n); val my = FloatArray(n); val mz = FloatArray(n); val cov = FloatArray(n)
        var t = 0
        while (t + 2 < tris.size) {
            val i0 = tris[t]; val i1 = tris[t + 1]; val i2 = tris[t + 2]; t += 3
            val X0 = c.fx[i0]; val Y0 = c.fy[i0]; val X1 = c.fx[i1]; val Y1 = c.fy[i1]; val X2 = c.fx[i2]; val Y2 = c.fy[i2]
            fillTri(mx, cw, ch, X0, Y0, X1, Y1, X2, Y2, (nv[0][i0] + nv[0][i1] + nv[0][i2]) / 3f)
            fillTri(my, cw, ch, X0, Y0, X1, Y1, X2, Y2, (nv[1][i0] + nv[1][i1] + nv[1][i2]) / 3f)
            fillTri(mz, cw, ch, X0, Y0, X1, Y1, X2, Y2, (nv[2][i0] + nv[2][i1] + nv[2][i2]) / 3f)
            fillTri(cov, cw, ch, X0, Y0, X1, Y1, X2, Y2, 1f)
        }
        val sg = fw * 0.02f
        val gx = gaussOf(c, mx, sg); val gy = gaussOf(c, my, sg); val gz = gaussOf(c, mz, sg); val gc = gaussOf(c, cov, sg)
        val lam = 1f - strength * 0.85f * ((hard - 0.2f) / 0.6f).coerceIn(0f, 1f)
        val ratio = FloatArray(n); val wv = FloatArray(n)
        val ndl = FloatArray(n); val spec = FloatArray(n)
        var hx = ld[0]; var hy = ld[1]; var hz = ld[2] - 1f
        val hl = sqrt(hx * hx + hy * hy + hz * hz) + 1e-6f; hx /= hl; hy /= hl; hz /= hl
        var num = 0.0; var den = 0.0
        for (i in 0 until n) {
            val cv = max(gc[i], 1e-3f)
            var nx = gx[i] / cv; var ny = gy[i] / cv; var nz = gz[i] / cv
            val nl = sqrt(nx * nx + ny * ny + nz * nz) + 1e-6f; nx /= nl; ny /= nl; nz /= nl
            val covc = gc[i].coerceIn(0f, 1f)
            val S = a + b[0] * nx + b[1] * ny + b[2] * nz
            val T = a + lam * (S - a)
            ratio[i] = (T / max(S, a * 0.15f)).coerceIn(0.8f, 2.2f)
            wv[i] = skin[i] * (covc * 1.2f).coerceIn(0f, 1f)
            num += ratio[i] * wv[i]; den += wv[i]
            ndl[i] = (nx * ld[0] + ny * ld[1] + nz * ld[2]).coerceIn(0f, 1f) * covc
            spec[i] = (nx * hx + ny * hy + nz * hz).coerceIn(0f, 1f).pow(12) * covc
        }
        val mean = (num / max(den, 1e-6)).toFloat()
        val factor = FloatArray(n) { i -> 1f + wv[i] * (ratio[i] / mean - 1f) }
        return LightResult(factor, ndl, spec, ld, hard, r2)
    }

    private fun solve4(M: Array<DoubleArray>, v: DoubleArray): DoubleArray? {
        val a = Array(4) { r -> DoubleArray(5) { c -> if (c < 4) M[r][c] else v[r] } }
        for (col in 0..3) {
            var piv = col
            for (r in col + 1..3) if (abs(a[r][col]) > abs(a[piv][col])) piv = r
            if (abs(a[piv][col]) < 1e-12) return null
            val tmp = a[col]; a[col] = a[piv]; a[piv] = tmp
            for (r in 0..3) if (r != col) {
                val f = a[r][col] / a[col][col]
                for (c in col..4) a[r][c] -= f * a[col][c]
            }
        }
        return DoubleArray(4) { a[it][4] / a[it][it] }
    }

    // ------------------------------------------------------------------ copiar make de uma foto

    /**
     * Mede a make de uma foto de referência. Batom sempre; blush só se bem marcado;
     * sombra só se colorida; iluminador não (o brilho natural da pele confunde).
     * Devolve as opções atuais [base] com a make da foto aplicada.
     */
    fun extract(bmp: Bitmap, face: Face, base: BeautyOptions): Pair<BeautyOptions, String> {
        val c = Ctx(bmp, face)
        val n = c.n; val fw = c.fw
        val L = c.L; val A = c.A; val B = c.B
        val ref = c.stats(c.polys(FOREHEAD_PT, NOSE_REF))
        val mL = ref[0]; val muA = ref[2]; val muB = ref[3]
        var o = base.copy(enabled = true)
        val found = ArrayList<String>()
        var lipC: LabColor? = null; var blushC: LabColor? = null; var shadowC: LabColor? = null

        // batom
        val outer = c.polys(LIPS_OUT, hull = false)
        val inner = c.polys(LIPS_IN, hull = false)
        val lipsBin = FloatArray(n) { if (outer[it] - inner[it] > 0.5f) 1f else 0f }
        val lips = rankFilter(lipsBin, c.cw, c.ch, max(1, (fw * 0.006f).toInt()), false)
        val li = (0 until n).filter { lips[it] > 0.5f }
        if (li.size > 30) {
            val lab = floatArrayOf(median(li.map { L[it] }), median(li.map { A[it] }), median(li.map { B[it] }))
            val dE = sqrt((lab[0] - (mL - 14)).pow(2) + (lab[1] - (muA + 8)).pow(2) + (lab[2] - (muB - 4)).pow(2))
            lipC = LabColor(lab[0], lab[1], lab[2])
            o = o.copy(lip = (0.4f + (dE - 8f) / 25f).coerceIn(0.4f, 0.95f), lipColor = BeautyOptions.FROM_PHOTO)
            val line = c.lines(max(2f, (fw * 0.02f).toInt().toFloat()), LIPS_IN to 1f, closed = true)
            val lineF = gaussOf(c, line, fw * 0.01f)
            val inn = li.filter { lineF[it] > 0.3f }
            val out = li.filter { lineF[it] <= 0.3f }
            var grad = 0f
            if (inn.size > 10 && out.size > 10) {
                val cin = hypot(inn.map { A[it] }.average(), inn.map { B[it] }.average())
                val cout = hypot(out.map { A[it] }.average(), out.map { B[it] }.average())
                grad = ((cin - cout) / 8.0).toFloat().coerceIn(0f, 1f)
            }
            o = o.copy(lipGradient = grad)
            found += if (grad > 0.4f) "batom (degradê)" else "batom"
        }
        // blush
        val ck = c.stats(c.polys(CHEEK_R, CHEEK_L))
        val da = ck[2] - muA; val db = ck[3] - muB; val dL = ck[0] - mL
        if (da > 6f) {
            blushC = LabColor(min(dL, 0f) * 0.5f, da, db * 0.6f)
            o = o.copy(blush = (da / 10f).coerceIn(0.4f, 0.9f), blushColor = BeautyOptions.FROM_PHOTO)
            found += "blush"
        }
        // sombra
        val lidA = c.polys(LID_R, LID_L)
        val lidH = c.polys(EYE_R, EYE_L, BROW_R, BROW_L)
        val lid = (0 until n).filter { lidA[it] - lidH[it] > 0.5f }
        if (lid.size > 30) {
            val lab = floatArrayOf(median(lid.map { L[it] }), median(lid.map { A[it] }), median(lid.map { B[it] }))
            val chroma = hypot(lab[1] - muA, lab[2] - muB)
            if (chroma > 12f) {
                shadowC = LabColor(lab[0], lab[1], lab[2])
                o = o.copy(shadow = (chroma / 20f).coerceIn(0.4f, 0.9f), shadowColor = BeautyOptions.FROM_PHOTO)
                found += "sombra"
            }
        }
        c.mc.bmp.recycle()
        o = o.copy(custom = CustomMakeup(LabColor(mL, muA, muB), lipC, blushC, shadowC))
        return o to (if (found.isEmpty()) "nenhuma make clara encontrada" else found.joinToString(", "))
    }
}
