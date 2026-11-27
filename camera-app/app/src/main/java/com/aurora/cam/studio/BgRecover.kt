package com.aurora.cam.studio

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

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
     * Alinha um quadro ao FUNDO da foto. O quadro fica na proporção dele (grade [w]×[fh]) e pode ter
     * enquadramento diferente (vídeo 16:9 x foto 4:3, zoom da estabilização, corte): primeiro procura
     * escala + posição numa versão bem pequena; depois refina por blocos e ajusta uma afim robusta.
     * [prev] = alinhamento do quadro anterior (busca só em volta dele).
     */
    private fun align(kg: FloatArray, w: Int, h: Int, fg: FloatArray, fh: Int, bgOk: (Int, Int) -> Boolean, prev: FloatArray?): FloatArray? {
        // ---- 1) escala + translação em 1/8
        val s = 8; val w8 = w / s; val h8 = h / s; val f8h = fh / s
        fun down(g: FloatArray, gw: Int, gh: Int, ow: Int, oh: Int) = FloatArray(ow * oh) { i -> val x = (i % ow) * s; val y = (i / ow) * s; var a = 0f; var n = 0
            for (dy in 0 until s) for (dx in 0 until s) { val xx = x + dx; val yy = y + dy; if (xx < gw && yy < gh) { a += g[yy * gw + xx]; n++ } }; a / max(1, n) }
        val k8 = down(kg, w, h, w8, h8); val f8 = down(fg, w, fh, w8, f8h)
        val pts = ArrayList<Int>()
        for (y in 1 until h8 - 1) for (x in 1 until w8 - 1) if (bgOk(x * s + s / 2, y * s + s / 2)) pts += y * w8 + x
        if (pts.size < 30) return null
        // normaliza brilho (vídeo e foto saem com exposição diferente)
        fun stats(a: FloatArray, idx: List<Int>?): FloatArray { var m = 0.0; var v = 0.0; val n = idx?.size ?: a.size
            if (idx != null) for (i in idx) m += a[i] else for (x in a) m += x; m /= n
            if (idx != null) for (i in idx) v += (a[i] - m) * (a[i] - m) else for (x in a) v += (x - m) * (x - m); return floatArrayOf(m.toFloat(), sqrt((v / n).toFloat()).coerceAtLeast(1f)) }
        val ks = stats(k8, pts); val fs = stats(f8, null)
        var best = Float.MAX_VALUE; var bs = 1f; var btx = 0f; var bty = 0f
        val scales = if (prev != null) (-4..4).map { prev[0] + it * 0.01f } else (0..36).map { 0.55f + it * 0.025f }
        for (sc in scales) {
            val cx0 = if (prev != null) prev[2] / s else (w8 - sc * w8) / 2f
            val cy0 = if (prev != null) prev[5] / s else (f8h - sc * h8) / 2f
            val R = if (prev != null) 3 else (max(w8, f8h) * 0.35f).toInt()
            var ty = cy0 - R
            while (ty <= cy0 + R) { var tx = cx0 - R
                while (tx <= cx0 + R) {
                    var e = 0f; var n = 0
                    for (pi in pts.indices step 2) { val i = pts[pi]; val qx = sc * (i % w8) + tx; val qy = sc * (i / w8) + ty
                        val xi = qx.toInt(); val yi = qy.toInt(); if (xi < 0 || yi < 0 || xi >= w8 || yi >= f8h) continue
                        e += abs((k8[i] - ks[0]) / ks[1] - (f8[yi * w8 + xi] - fs[0]) / fs[1]); n++ }
                    if (n > pts.size / 5) { e /= n; if (e < best) { best = e; bs = sc; btx = tx; bty = ty } }
                    tx += 1f }
                ty += 1f }
        }
        if (best == Float.MAX_VALUE) return null
        var A = floatArrayOf(bs, 0f, btx * s, 0f, bs, bty * s)
        // ---- 2) blocos de fundo -> correspondências finas em volta da previsão
        val B = max(8, w / 40); val cps = ArrayList<FloatArray>()
        val gainK = ks[1]; val gainF = fs[1]
        var y = B; while (y < h - 2 * B) { var x = B; while (x < w - 2 * B) {
            var bg = true; var mean = 0f
            for (yy in y until y + B step 2) for (xx in x until x + B step 2) { if (!bgOk(xx, yy)) bg = false; mean += kg[yy * w + xx] }
            if (bg) {
                mean /= (B / 2f) * (B / 2f); var v = 0f
                for (yy in y until y + B step 2) for (xx in x until x + B step 2) { val d = kg[yy * w + xx] - mean; v += d * d }
                if (v / ((B / 2f) * (B / 2f)) > 30f) {
                    val px = A[0] * (x + B / 2f) + A[1] * (y + B / 2f) + A[2]; val py = A[3] * (x + B / 2f) + A[4] * (y + B / 2f) + A[5]
                    var e0 = Float.MAX_VALUE; var ex = 0f; var ey = 0f
                    for (dy in -6..6) for (dx in -6..6) {
                        var e = 0f; var ok = true
                        for (yy in y until y + B step 2) { for (xx in x until x + B step 2) {
                            val qx = (A[0] * xx + A[1] * yy + A[2] + dx).toInt(); val qy = (A[3] * xx + A[4] * yy + A[5] + dy).toInt()
                            if (qx < 0 || qy < 0 || qx >= w || qy >= fh) { ok = false; break }
                            e += abs((kg[yy * w + xx] - ks[0]) / gainK - (fg[qy * w + qx] - fs[0]) / gainF) }
                            if (!ok) break }
                        if (ok && e < e0) { e0 = e; ex = px + dx; ey = py + dy }
                    }
                    if (e0 < Float.MAX_VALUE) cps += floatArrayOf(x + B / 2f, y + B / 2f, ex, ey)
                }
            }
            x += B }; y += B }
        fitAffine(cps)?.let { A0 ->
            var a2 = A0
            repeat(2) {
                val good = cps.filter { p -> val ex = a2[0] * p[0] + a2[1] * p[1] + a2[2] - p[2]; val ey = a2[3] * p[0] + a2[4] * p[1] + a2[5] - p[3]; ex * ex + ey * ey < 2.25f }
                if (good.size >= 6) a2 = fitAffine(good) ?: a2
            }
            A = a2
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
        var lastA: FloatArray? = null
        for ((fi, f) in frames.withIndex()) {
            progress(fi.toFloat() / frames.size)
            // o quadro na proporção DELE (antes era esticado para a da foto e nunca alinhava)
            val fh = max(16, (f.height.toFloat() * w / f.width).roundToInt())
            val fp = pixels(f, w, fh); val fg = gray(fp)
            val fm = personOf(f, w, fh) ?: continue
            val fmd = com.aurora.cam.beauty.PortraitEngine.box(fm, w, fh, max(2, w / 80))
            val A = align(kg, w, h, fg, fh, { x, y -> bgSafe[y * w + x] }, lastA) ?: continue
            // amostra o quadro alinhado
            val r = FloatArray(w * h); val g = FloatArray(w * h); val b = FloatArray(w * h); val ok = BooleanArray(w * h)
            val R = FloatArray(w * fh) { ((fp[it] shr 16) and 255).toFloat() }; val G = FloatArray(w * fh) { ((fp[it] shr 8) and 255).toFloat() }; val Bc = FloatArray(w * fh) { (fp[it] and 255).toFloat() }
            val sk = DoubleArray(3); val sf = DoubleArray(3); var n = 0
            var err = 0.0; var en = 0
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                val qx = A[0] * x + A[1] * y + A[2]; val qy = A[3] * x + A[4] * y + A[5]
                val m = sample(fmd, w, fh, qx, qy)
                if (m.isNaN()) continue
                r[i] = sample(R, w, fh, qx, qy); g[i] = sample(G, w, fh, qx, qy); b[i] = sample(Bc, w, fh, qx, qy)
                if (m < 0.03f) ok[i] = true
                if (bgSafe[i] && ok[i]) {
                    val c = kp[i]; sk[0] += ((c shr 16) and 255); sk[1] += ((c shr 8) and 255); sk[2] += (c and 255); sf[0] += r[i]; sf[1] += g[i]; sf[2] += b[i]; n++
                    err += abs(kg[i] - (0.299f * r[i] + 0.587f * g[i] + 0.114f * b[i])); en++
                }
            }
            // calibra a cor do quadro para a foto (vídeo e foto saem com cores um pouco diferentes)
            val gain = FloatArray(3) { if (sf[it] > 0) (sk[it] / sf[it]).toFloat().coerceIn(0.5f, 2f) else 1f }
            // erro no fundo já com a cor calibrada; quadro mal alinhado não entra
            if (en < 200) continue
            var err2 = 0.0; var en2 = 0
            for (i in 0 until w * h step 3) if (bgSafe[i] && ok[i]) { val c = kp[i]
                err2 += abs(0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255) - (0.299f * r[i] * gain[0] + 0.587f * g[i] * gain[1] + 0.114f * b[i] * gain[2])); en2++ }
            if (en2 == 0 || err2 / en2 > 20.0) continue
            lastA = A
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
