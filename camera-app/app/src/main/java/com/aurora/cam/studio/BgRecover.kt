package com.aurora.cam.studio

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fundo de verdade atrás de você, a partir do movimento da mão (tremedeira) de uma Live Photo
 * ou de um vídeo curto no mesmo lugar: em cada quadro você fica numa posição um pouco diferente
 * em relação ao cenário, e o pedaço de parede/céu que estava escondido aparece. Os quadros são
 * alinhados ao FUNDO da foto (não a você), e cada pixel escondido recebe a mediana dos quadros
 * em que ele estava visível. O que nenhum quadro mostrou fica para a IA de preenchimento.
 */
object BgRecover {
    /** [px] cores na grade de trabalho e [known] 0..1 (quanto daquele pixel veio de quadros reais). */
    class Result(val w: Int, val h: Int, val px: IntArray, val known: FloatArray, val coverage: Float, val used: Int)

    private fun gray(px: IntArray) = FloatArray(px.size) { val c = px[it]; 0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255) }

    private fun pixels(b: Bitmap, w: Int, h: Int): IntArray {
        val s = Bitmap.createScaledBitmap(b, w, h, true)
        val p = IntArray(w * h); s.getPixels(p, 0, w, 0, 0, w, h); if (s !== b) s.recycle(); return p
    }

    private fun sample(g: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        if (x < 0 || y < 0 || x > w - 1.001f || y > h - 1.001f) return Float.NaN
        val ix = x.toInt(); val iy = y.toInt(); val ax = x - ix; val ay = y - iy; val i = iy * w + ix
        return (g[i] * (1 - ax) + g[i + 1] * ax) * (1 - ay) + (g[i + w] * (1 - ax) + g[i + w + 1] * ax) * ay
    }

    /** Afim: x' = a0*x + a1*y + a2, y' = a3*x + a4*y + a5 (posição no quadro de um ponto da foto). */
    private fun fitAffine(pts: List<FloatArray>): FloatArray? {
        if (pts.size < 6) return null
        // mínimos quadrados para cada saída (3 incógnitas)
        fun solve(col: Int): FloatArray? {
            val m = Array(3) { DoubleArray(4) }
            for (p in pts) { val v = doubleArrayOf(p[0].toDouble(), p[1].toDouble(), 1.0); val o = p[col].toDouble()
                for (i in 0..2) { for (j in 0..2) m[i][j] += v[i] * v[j]; m[i][3] += v[i] * o } }
            for (c in 0..2) {
                var piv = c; for (r in c + 1..2) if (abs(m[r][c]) > abs(m[piv][c])) piv = r
                val t = m[c]; m[c] = m[piv]; m[piv] = t
                if (abs(m[c][c]) < 1e-9) return null
                for (r in 0..2) if (r != c) { val f = m[r][c] / m[c][c]; for (k in c..3) m[r][k] -= f * m[c][k] }
            }
            return FloatArray(3) { (m[it][3] / m[it][it]).toFloat() }
        }
        val a = solve(2) ?: return null; val b = solve(3) ?: return null
        return floatArrayOf(a[0], a[1], a[2], b[0], b[1], b[2])
    }

    /**
     * Alinha [fg] (quadro) ao fundo de [kg] (foto) usando só blocos de fundo com textura.
     * Grosso (translação global) e fino (blocos -> afim robusta).
     */
    private fun align(kg: FloatArray, fg: FloatArray, w: Int, h: Int, bgOk: (Int, Int) -> Boolean): FloatArray? {
        // 1) translação global grossa em 1/4, só no fundo
        val s = 4; val w4 = w / s; val h4 = h / s
        fun down(g: FloatArray) = FloatArray(w4 * h4) { i -> val x = (i % w4) * s; val y = (i / w4) * s; var a = 0f; for (dy in 0 until s) for (dx in 0 until s) a += g[(y + dy) * w + x + dx]; a / (s * s) }
        val k4 = down(kg); val f4 = down(fg)
        val R = (w4 * 0.12f).toInt().coerceAtLeast(4)
        var bx = 0; var by = 0; var best = Float.MAX_VALUE
        for (dy in -R..R) for (dx in -R..R) {
            var e = 0f; var n = 0
            var y = R; while (y < h4 - R) { var x = R; while (x < w4 - R) {
                if (bgOk(x * s, y * s)) { e += abs(k4[y * w4 + x] - f4[(y + dy) * w4 + x + dx]); n++ }
                x += 2 }; y += 2 }
            if (n > 20) { e /= n; if (e < best) { best = e; bx = dx; by = dy } }
        }
        // 2) blocos de fundo -> correspondências finas (busca ±6 px em volta da grossa)
        val B = max(8, w / 40); val pts = ArrayList<FloatArray>()
        var y = B; while (y < h - 2 * B) { var x = B; while (x < w - 2 * B) {
            var bg = true; var mean = 0f
            for (yy in y until y + B step 2) for (xx in x until x + B step 2) { if (!bgOk(xx, yy)) bg = false; mean += kg[yy * w + xx] }
            if (bg) {
                mean /= (B / 2f) * (B / 2f); var v = 0f
                for (yy in y until y + B step 2) for (xx in x until x + B step 2) { val d = kg[yy * w + xx] - mean; v += d * d }
                if (v / ((B / 2f) * (B / 2f)) > 30f) {   // tem textura (parede lisa não diz nada)
                    var e0 = Float.MAX_VALUE; var ex = 0; var ey = 0
                    for (dy in -6..6) for (dx in -6..6) {
                        val ox = bx * s + dx; val oy = by * s + dy
                        if (x + ox < 0 || y + oy < 0 || x + B + ox >= w || y + B + oy >= h) continue
                        var e = 0f
                        for (yy in y until y + B step 2) for (xx in x until x + B step 2) e += abs(kg[yy * w + xx] - fg[(yy + oy) * w + xx + ox])
                        if (e < e0) { e0 = e; ex = ox; ey = oy }
                    }
                    if (e0 < Float.MAX_VALUE) pts += floatArrayOf(x + B / 2f, y + B / 2f, x + B / 2f + ex, y + B / 2f + ey)
                }
            }
            x += B }; y += B }
        // 3) afim robusta: ajusta, descarta os que erram > 1,5 px, ajusta de novo
        var A = fitAffine(pts) ?: return floatArrayOf(1f, 0f, bx * s.toFloat(), 0f, 1f, by * s.toFloat())
        repeat(2) {
            val good = pts.filter { p -> val ex = A[0] * p[0] + A[1] * p[1] + A[2] - p[2]; val ey = A[3] * p[0] + A[4] * p[1] + A[5] - p[3]; ex * ex + ey * ey < 2.25f }
            if (good.size >= 6) A = fitAffine(good) ?: A
        }
        return A
    }

    /**
     * [key] a foto; [keyMask] pessoa na foto (0..1, grade [mw]×[mh]); [frames] quadros do mesmo lugar;
     * [personOf] máscara da pessoa em cada quadro (mesma grade proporcional, w×h pedidos).
     */
    fun recover(key: Bitmap, keyMask: FloatArray, mw: Int, mh: Int, frames: List<Bitmap>, personOf: (Bitmap, Int, Int) -> FloatArray?, side: Int = 720, progress: (Float) -> Unit = {}): Result? {
        val s = side.toFloat() / max(key.width, key.height)
        val w = max(16, (key.width * s).toInt()); val h = max(16, (key.height * s).toInt())   // mesma grade do 3D
        val kp = pixels(key, w, h); val kg = gray(kp)
        fun km(x: Int, y: Int) = keyMask[min(mh - 1, y * mh / h) * mw + min(mw - 1, x * mw / w)]
        // fundo "seguro" da foto: longe de você (para alinhar e calibrar a cor)
        val near = FloatArray(w * h) { km(it % w, it / w) }
        val nd = com.aurora.cam.beauty.PortraitEngine.box(near, w, h, max(2, w / 30))
        val bgSafe = BooleanArray(w * h) { nd[it] < 0.02f }
        // o que precisa: você (dilatado como o buraco do 3D)
        val hd = com.aurora.cam.beauty.PortraitEngine.box(near, w, h, (w * 0.045f).toInt().coerceAtLeast(3))
        val need = BooleanArray(w * h) { hd[it] > 0.04f }
        val cand = Array(3) { ArrayList<FloatArray>() }   // por canal: lista de valores por quadro
        val samples = ArrayList<Pair<FloatArray, BooleanArray>>()   // (rgb planos, válido) de cada quadro alinhado
        var used = 0
        for ((fi, f) in frames.withIndex()) {
            progress(fi.toFloat() / frames.size)
            val fp = pixels(f, w, h); val fg = gray(fp)
            val fm = personOf(f, w, h) ?: continue
            val fmd = com.aurora.cam.beauty.PortraitEngine.box(fm, w, h, max(2, w / 80))
            val A = align(kg, fg, w, h) { x, y -> bgSafe[y * w + x] && fmd[y * w + x] < 0.05f } ?: continue
            // amostra o quadro alinhado
            val r = FloatArray(w * h); val g = FloatArray(w * h); val b = FloatArray(w * h); val ok = BooleanArray(w * h)
            val R = FloatArray(w * h) { ((fp[it] shr 16) and 255).toFloat() }; val G = FloatArray(w * h) { ((fp[it] shr 8) and 255).toFloat() }; val Bc = FloatArray(w * h) { (fp[it] and 255).toFloat() }
            val sk = DoubleArray(3); val sf = DoubleArray(3); var n = 0
            var err = 0.0; var en = 0
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                val qx = A[0] * x + A[1] * y + A[2]; val qy = A[3] * x + A[4] * y + A[5]
                val m = sample(fmd, w, h, qx, qy)
                if (m.isNaN()) continue
                r[i] = sample(R, w, h, qx, qy); g[i] = sample(G, w, h, qx, qy); b[i] = sample(Bc, w, h, qx, qy)
                if (m < 0.03f) ok[i] = true
                if (bgSafe[i] && ok[i]) {
                    val c = kp[i]; sk[0] += ((c shr 16) and 255); sk[1] += ((c shr 8) and 255); sk[2] += (c and 255); sf[0] += r[i]; sf[1] += g[i]; sf[2] += b[i]; n++
                    err += abs(kg[i] - (0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i])); en++
                }
            }
            // quadro mal alinhado (erro alto no fundo) não entra
            if (en < 200 || err / en > 14.0) continue
            // calibra a cor do quadro para a foto (vídeo e foto saem com cores um pouco diferentes)
            val gain = FloatArray(3) { if (sf[it] > 0) (sk[it] / sf[it]).toFloat().coerceIn(0.7f, 1.4f) else 1f }
            for (i in 0 until w * h) { r[i] *= gain[0]; g[i] *= gain[1]; b[i] *= gain[2] }
            samples += r to ok
            cand[0] += r; cand[1] += g; cand[2] += b
            used++
        }
        progress(1f)
        if (used == 0) return null
        val out = kp.copyOf(); val known = FloatArray(w * h)
        var needN = 0; var gotN = 0
        val vals = Array(3) { FloatArray(used) }
        for (i in 0 until w * h) {
            if (!need[i]) { known[i] = 1f; continue }
            needN++
            var k = 0
            for (fi in 0 until used) if (samples[fi].second[i]) { vals[0][k] = cand[0][fi][i]; vals[1][k] = cand[1][fi][i]; vals[2][k] = cand[2][fi][i]; k++ }
            if (k == 0) continue
            // mediana por canal (ignora um quadro com alguém passando, borrão etc.)
            fun med(a: FloatArray): Int { val c = a.copyOf(k); c.sort(); return c[k / 2].roundToInt().coerceIn(0, 255) }
            out[i] = (0xFF shl 24) or (med(vals[0]) shl 16) or (med(vals[1]) shl 8) or med(vals[2])
            known[i] = min(1f, k / 2f)    // 1 quadro = meio confiável; 2+ = confiável
            gotN++
        }
        return Result(w, h, out, known, if (needN == 0) 1f else gotN.toFloat() / needN, used)
    }
}
