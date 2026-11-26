package com.aurora.cam.live

import com.aurora.cam.beauty.BeautyEngine
import com.aurora.cam.beauty.BeautyOptions
import com.aurora.cam.beauty.FaceMesh
import com.aurora.cam.processing.Finisher
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Valores medidos no rosto (cor da pele, boca, luz) que o shader do preview usa. */
class LiveUniforms {
    var mL = 55f; var sL = 8f; var muA = 15f; var muB = 20f; var sat = 0.4f
    var lipL = 40f; var lipA = 25f; var lipB = 14f
    var lightOn = false; var la = 0.2f; val lb = FloatArray(3); var lam = 1f; var meanRatio = 1f
    var p85 = 70f; var p99 = 85f
    var lidL = 50f

    fun blendFrom(o: LiveUniforms, k: Float) {
        fun m(a: Float, b: Float) = a + (b - a) * k
        mL = m(mL, o.mL); sL = m(sL, o.sL); muA = m(muA, o.muA); muB = m(muB, o.muB); sat = m(sat, o.sat)
        lipL = m(lipL, o.lipL); lipA = m(lipA, o.lipA); lipB = m(lipB, o.lipB)
        lightOn = o.lightOn
        la = m(la, o.la); for (i in 0..2) lb[i] = m(lb[i], o.lb[i]); lam = m(lam, o.lam); meanRatio = m(meanRatio, o.meanRatio)
        p85 = m(p85, o.p85); p99 = m(p99, o.p99); lidL = m(lidL, o.lidL)
    }
}

/**
 * Converte a malha do rosto (468 pontos) + a imagem de análise em:
 *  - atributos por vértice para a GPU: posição, normal e "pesos" de cada efeito;
 *  - medidas do rosto (uniforms).
 * A GPU interpola os pesos dentro dos triângulos — as máscaras saem prontas e suaves.
 */
object LiveFaceModel {
    const val NV = 468
    /** floats por vértice: pos(2) normal(3) pesos0(4: pele, lábio, blush, iluminador) pesos1(4: olheira, glow, barba, sombra) */
    const val STRIDE = 13

    val LIP_REGION = intArrayOf(0, 11, 12, 13, 14, 15, 16, 17, 37, 38, 39, 40, 41, 42, 61, 62, 72, 73, 74, 76, 77, 78, 80, 81, 82,
        84, 85, 86, 87, 88, 89, 90, 91, 95, 96, 146, 178, 179, 180, 181, 183, 184, 185, 191, 267, 268, 269, 270, 271, 272, 291,
        292, 302, 303, 304, 306, 307, 308, 310, 311, 312, 314, 315, 316, 317, 318, 319, 320, 321, 324, 325, 375, 402, 403, 404,
        405, 407, 408, 409, 415)
    val BROW_REGION = intArrayOf(46, 52, 53, 55, 63, 65, 66, 70, 105, 107, 223, 276, 282, 283, 285, 293, 295, 296, 300, 334, 336, 443)

    class Result(val vbo: FloatArray, val u: LiveUniforms, val fw: Float)

    private fun distSeg(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 < 1e-6f) 0f else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    private fun distPoly(px: Float, py: Float, xs: FloatArray, ys: FloatArray): Float {
        var d = Float.MAX_VALUE
        for (k in 0 until xs.size - 1) d = min(d, distSeg(px, py, xs[k], ys[k], xs[k + 1], ys[k + 1]))
        return d
    }

    /**
     * [x], [y]: pixels na imagem de análise (w×h, origem em cima à esquerda); [z]: mesma escala de x.
     * [lab]: L,a,b da imagem de análise (w*h cada), já calculados.
     */
    fun compute(
        x: FloatArray, y: FloatArray, z: FloatArray, w: Int, h: Int,
        L: FloatArray, A: FloatArray, B: FloatArray, o: BeautyOptions, tris: IntArray,
    ): Result? {
        if (x.size < NV) return null
        val fw = hypot(x[454] - x[234], y[454] - y[234])
        if (fw < 24f) return null
        val xs = x.copyOf(NV); val ys = y.copyOf(NV); val zs = z.copyOf(NV)
        val nrm = FaceMesh.vertexNormals(xs, ys, zs, tris)

        // ---------------- medidas a partir da imagem ----------------
        val r = max(1, (fw * 0.01f).toInt())
        val Lb = L.copyOf().also { Finisher.boxBlur(it, w, h, r) }
        val Ab = A.copyOf().also { Finisher.boxBlur(it, w, h, r) }
        val Bb = B.copyOf().also { Finisher.boxBlur(it, w, h, r) }
        fun at(arr: FloatArray, i: Int): Float {
            val px = x[i].toInt().coerceIn(0, w - 1); val py = y[i].toInt().coerceIn(0, h - 1)
            return arr[py * w + px]
        }
        val cheekIdx = BeautyEngine.CHEEK_R + BeautyEngine.CHEEK_L
        val u = LiveUniforms()
        run {
            val ls = ArrayList<Float>(); val sats = ArrayList<Float>()
            var sa = 0f; var sb = 0f
            for (i in cheekIdx) {
                // amostra uma vizinhança de cada ponto da bochecha (desvio = textura/variação da pele)
                val cx = x[i].toInt(); val cy = y[i].toInt()
                for (dy in -2..2) for (dx in -2..2) {
                    val px = (cx + dx * r).coerceIn(0, w - 1); val py = (cy + dy * r).coerceIn(0, h - 1)
                    ls += L[py * w + px]
                }
                sa += at(Ab, i); sb += at(Bb, i)
                sats += hypot(at(Ab, i), at(Bb, i)) / (at(Lb, i) + 5f)
            }
            ls.sort()
            val core = ls.subList(ls.size / 10, ls.size * 9 / 10)
            val mean = core.average().toFloat()
            u.mL = core[core.size / 2]
            u.sL = max(2f, sqrt(core.map { (it - mean) * (it - mean) }.average()).toFloat())
            u.muA = sa / cheekIdx.size; u.muB = sb / cheekIdx.size
            u.sat = max(0.05f, sats.sorted()[sats.size / 2])
            val lv = LIP_REGION.map { at(Lb, it) }.sorted(); u.lipL = lv[lv.size / 2]
            val av = LIP_REGION.map { at(Ab, it) }.sorted(); u.lipA = av[av.size / 2]
            val bv = LIP_REGION.map { at(Bb, it) }.sorted(); u.lipB = bv[bv.size / 2]
        }

        // ---------------- pesos por vértice ----------------
        val skinW = FloatArray(NV) { 1f }
        for (i in LIP_REGION) skinW[i] = 0f
        for (i in BROW_REGION) skinW[i] = 0f
        for (i in BeautyEngine.EYE_R) skinW[i] = 0f
        for (i in BeautyEngine.EYE_L) skinW[i] = 0f
        for (i in BeautyEngine.FACE_OVAL) skinW[i] = min(skinW[i], 0.5f)   // borda: o efeito vai sumindo

        // fora do lábio = negativo: a interpolação cruza o zero quase em cima do contorno
        // (o shader corta em 0) — borda nítida no lugar certo, sem vazar para a pele
        val lipW = FloatArray(NV) { -8f }
        val gr = o.lipGradient
        for (i in LIP_REGION) lipW[i] = (1 - gr) + gr * 0.6f
        for (i in BeautyEngine.LIPS_IN) lipW[i] = 1f
        for (i in BeautyEngine.LIPS_OUT) lipW[i] = ((1 - gr) + gr * 0.15f) * 0.85f   // contorno do lábio

        fun mix(a: Int, b: Int, t: Float) = floatArrayOf(x[a] * t + x[b] * (1 - t), y[a] * t + y[b] * (1 - t))
        val blushW = FloatArray(NV)
        when (o.blushStyle) {
            BeautyOptions.RUBOR, BeautyOptions.SUNBURN -> {
                val rub = o.blushStyle == BeautyOptions.RUBOR
                val pR = if (rub) mix(118, 50, 0.35f) else mix(50, 117, 0.55f)
                val pL = if (rub) mix(347, 280, 0.35f) else mix(280, 346, 0.55f)
                val oR = if (rub) mix(234, 117, 0.3f) else mix(234, 117, 0.4f)
                val oL = if (rub) mix(454, 346, 0.3f) else mix(454, 346, 0.4f)
                val nb = if (rub) floatArrayOf(x[195], y[195]) else mix(197, 195, 0.6f)
                val lx = floatArrayOf(oR[0], pR[0], nb[0], pL[0], oL[0]); val ly = floatArrayOf(oR[1], pR[1], nb[1], pL[1], oL[1])
                val band = fw * (if (rub) 0.075f else 0.07f)
                val ex = fw * (if (rub) 0.11f else 0.10f); val ey = fw * (if (rub) 0.08f else 0.07f)
                for (i in 0 until NV) {
                    val d = distPoly(x[i], y[i], lx, ly)
                    var wv = exp(-(d / band) * (d / band))
                    for (p in listOf(pR, pL)) {
                        val ux = (x[i] - p[0]) / ex; val uy = (y[i] - p[1]) / ey
                        wv = max(wv, exp(-(ux * ux + uy * uy) * 1.4f))
                    }
                    if (rub) { val dn = hypot(x[i] - x[4], y[i] - y[4]) / (fw * 0.05f); wv = max(wv, 0.5f * exp(-dn * dn)) }
                    blushW[i] = (wv * 0.65f).coerceIn(0f, 1f)   // mesma força do blush da foto (máscara esfumada)
                }
                if (!rub) for (i in intArrayOf(168, 197, 195, 5, 4, 45, 275)) blushW[i] *= 0.65f
            }
            else -> {
                val lift = o.blushLift
                for ((apple, ear, high, under) in listOf(intArrayOf(50, 234, 117, 119), intArrayOf(280, 454, 346, 348)).map { it.toList() }) {
                    var cx = x[apple] * 0.6f + x[high] * 0.25f + x[ear] * 0.15f
                    var cy = y[apple] * 0.6f + y[high] * 0.25f + y[ear] * 0.15f
                    cx = cx * (1 - lift) + (x[under] * 0.7f + x[apple] * 0.3f) * lift
                    cy = cy * (1 - lift) + (y[under] * 0.7f + y[apple] * 0.3f) * lift
                    val ang = atan2(y[ear] - y[apple], x[ear] - x[apple]) - Math.toRadians(15.0).toFloat()
                    val ax = fw * (0.12f - 0.02f * lift); val ay = fw * (0.075f + 0.02f * lift)
                    val ca = cos(ang); val sa = sin(ang)
                    for (i in 0 until NV) {
                        val dx = x[i] - cx; val dy = y[i] - cy
                        val ux = (dx * ca + dy * sa) / ax; val uy = (-dx * sa + dy * ca) / ay
                        blushW[i] = max(blushW[i], (0.85f * exp(-(ux * ux + uy * uy) * 0.9f)).coerceIn(0f, 1f))
                    }
                }
            }
        }

        val hlW = FloatArray(NV)
        run {
            val lines = listOf(intArrayOf(116, 117, 118) to 1f, intArrayOf(345, 346, 347) to 1f, intArrayOf(6, 197, 195) to 0.55f, intArrayOf(151, 9) to 0.35f)
            val s = fw * 0.045f
            val cup = mix(0, 164, 0.7f)
            for (i in 0 until NV) {
                var wv = 0f
                for ((ln, wt) in lines) {
                    val d = distPoly(x[i], y[i], FloatArray(ln.size) { x[ln[it]] }, FloatArray(ln.size) { y[ln[it]] })
                    wv = max(wv, wt * exp(-(d / s) * (d / s)))
                }
                val d1 = hypot(x[i] - cup[0], y[i] - cup[1]) / (fw * 0.03f)
                val d2 = hypot(x[i] - x[175], y[i] - y[175]) / (fw * 0.035f)
                wv = max(wv, max(exp(-d1 * d1), exp(-d2 * d2)))
                hlW[i] = wv * skinW[i].coerceAtLeast(0.3f)
            }
        }

        val underW = FloatArray(NV)
        for (i in BeautyEngine.UNDER_R + BeautyEngine.UNDER_L + BeautyEngine.TROUGH_R + BeautyEngine.TROUGH_L) underW[i] = 1f
        for (i in BeautyEngine.EYE_R + BeautyEngine.EYE_L) underW[i] = 0f

        val glowW = FloatArray(NV)
        run {
            val centers = listOf(mix(117, 50, 0.5f) to 0.11f, mix(346, 280, 0.5f) to 0.11f, mix(151, 9, 0.6f) to 0.10f,
                floatArrayOf(x[6], y[6]) to 0.05f, floatArrayOf(x[175], y[175]) to 0.05f)
            for (i in 0 until NV) for ((p, rr) in centers) {
                val d = hypot(x[i] - p[0], y[i] - p[1]) / (fw * rr * 1.3f)
                glowW[i] = max(glowW[i], exp(-d * d))
            }
        }

        val beardW = FloatArray(NV)
        run {
            val lo = BeautyEngine.LIPS_OUT
            val pxs = FloatArray(lo.size + 1) { x[lo[it % lo.size]] }; val pys = FloatArray(lo.size + 1) { y[lo[it % lo.size]] }
            for (i in 0 until NV) {
                val d = distPoly(x[i], y[i], pxs, pys) / (fw * 0.09f)
                beardW[i] = exp(-d * d)
            }
            for (i in intArrayOf(152, 148, 377, 176, 400, 149, 378, 150, 379)) beardW[i] = 1f
            for (i in LIP_REGION) beardW[i] = 1f
        }

        // ---------------- sombra (pálpebra): forte na linha dos cílios, some até a sobrancelha ----------------
        // (o recorte da IA é girado com o rosto, então aqui "para cima" é sempre -y)
        val shadowW = FloatArray(NV)
        for ((lid, brow, eye) in listOf(Triple(BeautyEngine.LID_R.copyOf(9), BeautyEngine.BROW_R, BeautyEngine.EYE_R),
                Triple(BeautyEngine.LID_L.copyOf(9), BeautyEngine.BROW_L, BeautyEngine.EYE_L))) {
            val lx = FloatArray(lid.size) { x[lid[it]] }; val ly = FloatArray(lid.size) { y[lid[it]] }
            val bx = FloatArray(brow.size) { x[brow[it]] }; val by = FloatArray(brow.size) { y[brow[it]] }
            val ex0 = eye.minOf { x[it] }; val ex1 = eye.maxOf { x[it] }; val ew = ex1 - ex0
            val eyeTop = eye.minOf { y[it] }; val eyeMid = eye.map { y[it] }.average().toFloat()
            for (i in 0 until NV) {
                if (x[i] < ex0 - 0.2f * ew || x[i] > ex1 + 0.25f * ew) continue
                if (y[i] > eyeMid) continue                          // só acima do olho
                val dl = distPoly(x[i], y[i], lx, ly); val db = distPoly(x[i], y[i], bx, by)
                if (y[i] < by.min() - 0.1f * ew) continue
                val t = dl / max(dl + db, 1e-3f)                       // 0 na linha dos cílios, 1 na sobrancelha
                shadowW[i] = max(shadowW[i], ((1f - t) * 1.15f).coerceIn(0f, 1f) * (if (y[i] <= eyeTop + 0.05f * ew) 1f else 0.7f))
            }
        }
        for (i in BROW_REGION) shadowW[i] *= 0.15f
        for (i in BeautyEngine.EYE_R.drop(1).take(8) + BeautyEngine.EYE_L.drop(1).take(8)) shadowW[i] = 0f   // pálpebra de baixo
        run {
            val lv = (0 until NV).filter { shadowW[it] > 0.5f }.map { at(Lb, it) }.sorted()
            if (lv.isNotEmpty()) u.lidL = lv[lv.size / 2]
        }

        // ---------------- luz: Y ≈ a + b·n nos vértices de pele ----------------
        run {
            val rows = ArrayList<FloatArray>(); val yv = ArrayList<Float>(); val wv0 = ArrayList<Float>()
            for (i in 0 until NV) {
                if (skinW[i] < 0.99f || beardW[i] > 0.5f) continue
                val t0 = (at(Lb, i).coerceIn(0f, 100f) + 16f) / 116f
                rows += floatArrayOf(1f, nrm[0][i], nrm[1][i], nrm[2][i]); yv += t0 * t0 * t0; wv0 += 1f
            }
            val fit = fitLight(rows, yv, wv0)
            if (fit != null && o.relight > 0f) {
                val (coef, r2) = fit
                val a = coef[0].toFloat(); val b = floatArrayOf(coef[1].toFloat(), coef[2].toFloat(), coef[3].toFloat())
                val bn = sqrt(b[0] * b[0] + b[1] * b[1] + b[2] * b[2])
                if (bn > 1e-5f && r2 >= 0.25f) {
                    val hard = bn / max(a, 1e-4f)
                    u.lightOn = true; u.la = a; b.copyInto(u.lb)
                    u.lam = 1f - o.relight * 0.85f * ((hard - 0.2f) / 0.6f).coerceIn(0f, 1f)
                    var num = 0f; var den = 0f
                    for (k in rows.indices) {
                        val rr = rows[k]
                        val S = a + b[0] * rr[1] + b[1] * rr[2] + b[2] * rr[3]
                        val T = a + u.lam * (S - a)
                        // ponderado pelo brilho: a média de LUZ do rosto fica igual (não só a média da correção)
                        num += (T / max(S, a * 0.15f)).coerceIn(0.8f, 2.2f) * yv[k]; den += yv[k]
                    }
                    u.meanRatio = if (den > 0) num / den else 1f
                }
            }
            if (!u.lightOn) { u.la = 0.2f; u.lb.fill(0f); u.lb[2] = -0.0001f; u.lam = 1f; u.meanRatio = 1f }
            // percentis de brilho da pele (oleosidade)
            val sl = ArrayList<Float>(); for (i in 0 until NV) if (skinW[i] > 0.99f) sl += at(Lb, i)
            sl.sort()
            if (sl.size > 20) { u.p85 = sl[(sl.size * 0.85f).toInt()]; u.p99 = sl[min(sl.size - 1, (sl.size * 0.99f).toInt())] }
        }

        // ---------------- VBO ----------------
        val vbo = FloatArray(NV * STRIDE)
        for (i in 0 until NV) {
            val k = i * STRIDE
            vbo[k] = x[i] / w * 2f - 1f
            vbo[k + 1] = 1f - y[i] / h * 2f
            vbo[k + 2] = nrm[0][i]; vbo[k + 3] = nrm[1][i]; vbo[k + 4] = nrm[2][i]
            vbo[k + 5] = skinW[i]; vbo[k + 6] = lipW[i]; vbo[k + 7] = blushW[i]; vbo[k + 8] = hlW[i]
            vbo[k + 9] = underW[i]; vbo[k + 10] = glowW[i]; vbo[k + 11] = beardW[i]; vbo[k + 12] = shadowW[i]
        }
        return Result(vbo, u, fw)
    }

    /** Mínimos quadrados robustos de Y = c0 + c1 nx + c2 ny + c3 nz. Devolve (coef, R²). */
    fun fitLight(rows: List<FloatArray>, ys: List<Float>, ws: List<Float>): Pair<DoubleArray, Float>? {
        val m = ys.size
        if (m < 40) return null
        val w = DoubleArray(m) { ws[it].toDouble() }
        var coef = DoubleArray(4)
        repeat(3) {
            val M = Array(4) { DoubleArray(5) }
            for (k in 0 until m) { val r = rows[k]; for (a in 0..3) { M[a][4] += w[k] * r[a] * ys[k]; for (b in 0..3) M[a][b] += w[k] * r[a] * r[b] } }
            for (col in 0..3) {
                var piv = col
                for (rr in col + 1..3) if (abs(M[rr][col]) > abs(M[piv][col])) piv = rr
                if (abs(M[piv][col]) < 1e-12) return null
                val t = M[col]; M[col] = M[piv]; M[piv] = t
                for (rr in 0..3) if (rr != col) { val f = M[rr][col] / M[col][col]; for (cc in col..4) M[rr][cc] -= f * M[col][cc] }
            }
            coef = DoubleArray(4) { M[it][4] / M[it][it] }
            val res = DoubleArray(m) { k -> ys[k] - (0..3).sumOf { coef[it] * rows[k][it] } }
            val mean = res.average(); val sd = sqrt(res.map { (it - mean) * (it - mean) }.average()) + 1e-6
            for (k in 0 until m) if (abs(res[k]) > 2.2 * sd) w[k] *= 0.1
        }
        var sw = 0.0; var sy = 0.0
        for (k in 0 until m) { sw += w[k]; sy += w[k] * ys[k] }
        val ym = sy / sw
        var ssr = 0.0; var sst = 0.0
        for (k in 0 until m) {
            val p = (0..3).sumOf { coef[it] * rows[k][it] }
            ssr += w[k] * (ys[k] - p) * (ys[k] - p); sst += w[k] * (ys[k] - ym) * (ys[k] - ym)
        }
        return coef to (1 - ssr / max(sst, 1e-12)).toFloat()
    }
}
