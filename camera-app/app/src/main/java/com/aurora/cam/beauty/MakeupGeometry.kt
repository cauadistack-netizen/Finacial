package com.aurora.cam.beauty

import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Geometria das makes "desenhadas" (delineador, rímel, contorno labial, pintura, carimbos
 * artísticos), calculada a partir dos pontos do rosto. É usada IGUAL pela foto (BeautyEngine)
 * e pelo preview ao vivo (LivePreview) — mesmo traço, mesmo lugar.
 */
object MakeupGeometry {
    const val G_LINER = 0; const val G_MASCARA = 1; const val G_LIPLINER = 2; const val G_PAINT = 3
    const val S_DOT = 0; const val S_SPARKLE = 1; const val S_GEM = 2; const val S_STAR = 3; const val S_HEART = 4

    /** Segmento com espessura variando de w0 a w1 (meia-largura, px) e "suavidade" (borda esfumada, px). */
    class Seg(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val w0: Float, val w1: Float, val group: Int, val soft: Float)
    /** Carimbo: centro, raio (px), tipo, cor, força, rotação (rad). */
    class Stamp(val x: Float, val y: Float, val r: Float, val type: Int, val color: LabColor, val alpha: Float, val rot: Float)
    class Result(val segs: List<Seg>, val stamps: List<Stamp>, val fw: Float)

    // ---------- regiões (topologia da malha: estáveis quadro a quadro) ----------
    private val CHEEK_SET = (BeautyEngine.CHEEK_R + BeautyEngine.CHEEK_L + BeautyEngine.TROUGH_R + BeautyEngine.TROUGH_L +
        intArrayOf(50, 101, 36, 205, 187, 123, 280, 330, 266, 425, 411, 352, 147, 376, 119, 348, 100, 329, 142, 371)).toSet()
    private val NOSE_SET = setOf(168, 6, 197, 195, 5, 4, 45, 275, 1, 2, 51, 281, 3, 248, 196, 419, 122, 351, 188, 412, 174, 399)
    private val LID_SET = (BeautyEngine.LID_R.toList() + BeautyEngine.LID_L.toList() +
        listOf(247, 30, 29, 27, 28, 56, 190, 467, 260, 259, 257, 258, 286, 414, 113, 225, 224, 223, 222, 221, 342, 445, 444, 443, 442, 441)).toSet()
    private val CHEEKBONE_SET = setOf(116, 117, 118, 119, 100, 111, 123, 50, 101, 345, 346, 347, 348, 329, 340, 352, 280, 330, 227, 447, 34, 264)

    private fun regionTris(tris: IntArray, set: Set<Int>, need: Int): IntArray {
        val out = ArrayList<Int>()
        var t = 0
        while (t + 2 < tris.size) {
            val c = (0..2).count { tris[t + it] in set }
            if (c >= need) out += t
            t += 3
        }
        return out.toIntArray()
    }

    private var trisRef: IntArray? = null
    private lateinit var freckleTris: IntArray
    private lateinit var lidTris: IntArray
    private lateinit var cheekboneTris: IntArray

    private fun ensure(tris: IntArray) {
        if (trisRef === tris) return
        freckleTris = regionTris(tris, CHEEK_SET + NOSE_SET, 3)
        lidTris = regionTris(tris, LID_SET, 3)
        cheekboneTris = regionTris(tris, CHEEKBONE_SET, 3)
        trisRef = tris
    }

    /** Ponto estável dentro de um triângulo da malha (escolha e baricêntricas fixas pela semente). */
    private fun onMesh(x: FloatArray, y: FloatArray, tris: IntArray, region: IntArray, rnd: Random): FloatArray {
        val t = region[rnd.nextInt(region.size)]
        var u = rnd.nextFloat(); var v = rnd.nextFloat()
        if (u + v > 1f) { u = 1f - u; v = 1f - v }
        val a = tris[t]; val b = tris[t + 1]; val c = tris[t + 2]
        return floatArrayOf(x[a] + u * (x[b] - x[a]) + v * (x[c] - x[a]), y[a] + u * (y[b] - y[a]) + v * (y[c] - y[a]))
    }

    /** Referencial de cada olho: origem no canto externo, x para fora, y para baixo (gira com o rosto). */
    private class EyeFrame(val ox: Float, val oy: Float, val ux: Float, val uy: Float, val vx: Float, val vy: Float, val w: Float) {
        fun at(a: Float, b: Float) = floatArrayOf(ox + ux * a + vx * b, oy + uy * a + vy * b)
    }

    private fun eyeFrame(x: FloatArray, y: FloatArray, outer: Int, inner: Int, chinX: Float, chinY: Float): EyeFrame {
        var ux = x[outer] - x[inner]; var uy = y[outer] - y[inner]
        val l = hypot(ux, uy).coerceAtLeast(1e-3f); ux /= l; uy /= l
        // "para baixo" = perpendicular apontando para o queixo
        var vx = -uy; var vy = ux
        if ((chinX - x[outer]) * vx + (chinY - y[outer]) * vy < 0) { vx = -vx; vy = -vy }
        return EyeFrame(x[outer], y[outer], ux, uy, vx, vy, l)
    }

    private fun polySegs(px: FloatArray, py: FloatArray, w: FloatArray, group: Int, soft: Float, closed: Boolean, out: MutableList<Seg>) {
        val n = px.size
        val last = if (closed) n else n - 1
        for (i in 0 until last) {
            val j = (i + 1) % n
            out += Seg(px[i], py[i], px[j], py[j], w[i], w[j], group, soft)
        }
    }

    fun compute(x: FloatArray, y: FloatArray, o: BeautyOptions, tris: IntArray): Result {
        ensure(tris)
        val fw = hypot(x[454] - x[234], y[454] - y[234]).coerceAtLeast(20f)
        val segs = ArrayList<Seg>()
        val stamps = ArrayList<Stamp>()
        val eyes = listOf(eyeFrame(x, y, 33, 133, x[152], y[152]) to BeautyEngine.LID_R.copyOf(9),
            eyeFrame(x, y, 263, 362, x[152], y[152]) to BeautyEngine.LID_L.copyOf(9))
        val lowers = listOf(BeautyEngine.LOWER_LID_R, BeautyEngine.LOWER_LID_L)

        // ---------------- delineador ----------------
        if (o.liner > 0f) {
            for ((k, ef) in eyes.withIndex()) {
                val (f, lid) = ef
                val st = o.linerStyle
                if (st == 4) {   // inferior
                    val lw = lowers[k]
                    val px = FloatArray(lw.size) { x[lw[it]] + f.vx * fw * 0.003f }; val py = FloatArray(lw.size) { y[lw[it]] + f.vy * fw * 0.003f }
                    val w = FloatArray(lw.size) { i -> fw * 0.0035f * (0.5f + 0.5f * (1f - abs(i - lw.size / 2f) / (lw.size / 2f))) }
                    polySegs(px, py, w, G_LINER, fw * 0.003f, false, segs)
                    continue
                }
                val base = when (st) { 0 -> 0.0045f; 1 -> 0.007f; 2 -> 0.011f; else -> 0.010f } * fw
                val n = lid.size
                // pontos da linha dos cílios, levemente acima (o traço fica sobre a pálpebra)
                val px = FloatArray(n) { x[lid[it]] - f.vx * base * 0.5f }; val py = FloatArray(n) { y[lid[it]] - f.vy * base * 0.5f }
                val w = FloatArray(n) { i -> base * (1f - 0.6f * i / (n - 1f)) }   // mais grosso no canto externo
                polySegs(px, py, w, G_LINER, if (st == 3) base * 1.6f else fw * 0.0025f, false, segs)
                if (st == 1 || st == 2) {   // asa: para fora e para cima
                    val len = fw * (if (st == 1) 0.06f else 0.10f)
                    val ang = 0.45f
                    val dx = f.ux * kotlin.math.cos(ang) - f.vx * kotlin.math.sin(ang)
                    val dy = f.uy * kotlin.math.cos(ang) - f.vy * kotlin.math.sin(ang)
                    segs += Seg(px[0], py[0], px[0] + dx * len, py[0] + dy * len, base, base * 0.08f, G_LINER, fw * 0.002f)
                }
            }
        }

        // ---------------- rímel / cílios ----------------
        if (o.mascara > 0f) {
            val lv = o.mascaraLevel.coerceIn(1, 10)
            for ((k, ef) in eyes.withIndex()) {
                val (f, lid) = ef
                val n = lid.size
                val lw = fw * (0.0025f + 0.0006f * lv)
                val px = FloatArray(n) { x[lid[it]] - f.vx * lw * 0.4f }; val py = FloatArray(n) { y[lid[it]] - f.vy * lw * 0.4f }
                polySegs(px, py, FloatArray(n) { lw }, G_MASCARA, fw * 0.002f, false, segs)
                // fios: curvos para cima e para fora, mais longos no canto externo
                val strands = 6 + lv
                for (s in 0 until strands) {
                    val t = s / (strands - 1f) * (n - 1)
                    val i0 = t.toInt().coerceIn(0, n - 2); val ft = t - i0
                    val bx = px[i0] + (px[i0 + 1] - px[i0]) * ft; val by = py[i0] + (py[i0 + 1] - py[i0]) * ft
                    val outward = 1f - s / (strands - 1f)   // 1 no canto externo
                    val len = fw * (0.010f + 0.0018f * lv) * (0.6f + 0.6f * outward)
                    val dx = -f.vx * 0.85f + f.ux * 0.5f * outward; val dy = -f.vy * 0.85f + f.uy * 0.5f * outward
                    val dl = hypot(dx, dy)
                    segs += Seg(bx, by, bx + dx / dl * len, by + dy / dl * len, fw * 0.0016f, fw * 0.0004f, G_MASCARA, fw * 0.0012f)
                }
                if (lv >= 6) {   // cílios de baixo
                    val lo = lowers[k]
                    for (s in 1 until lo.size - 1 step 2) {
                        val bx = x[lo[s]]; val by = y[lo[s]]; val len = fw * 0.007f
                        segs += Seg(bx, by, bx + f.vx * len, by + f.vy * len, fw * 0.0010f, fw * 0.0003f, G_MASCARA, fw * 0.001f)
                    }
                }
            }
        }

        // ---------------- contorno labial ----------------
        if (o.lipLiner > 0f) {
            val lo = BeautyEngine.LIPS_OUT
            val w = fw * (if (o.lipLinerStyle == 1) 0.010f else 0.006f) * 0.5f
            polySegs(FloatArray(lo.size) { x[lo[it]] }, FloatArray(lo.size) { y[lo[it]] }, FloatArray(lo.size) { w }, G_LIPLINER, fw * 0.003f, true, segs)
        }

        // ---------------- artístico ----------------
        val artItem = MakeupCatalog.byId(o.artItem)
        if (o.art > 0f && artItem != null) {
            val type = artItem.style / 10
            val rnd = Random(1000L + type)   // semente fixa: posições estáveis
            var k = 0
            fun col() = MakeupCatalog.artColor(artItem, k++)
            when (type) {
                0 -> repeat(70) {   // sardas
                    val p = onMesh(x, y, tris, freckleTris, rnd)
                    stamps += Stamp(p[0], p[1], fw * (0.0035f + 0.004f * rnd.nextFloat()), S_DOT, col(), 0.35f + 0.45f * rnd.nextFloat(), 0f)
                }
                1 -> repeat(56) {   // glitter nas pálpebras
                    val p = onMesh(x, y, tris, lidTris, rnd)
                    stamps += Stamp(p[0], p[1], fw * (0.004f + 0.006f * rnd.nextFloat()), S_SPARKLE, col(), 0.5f + 0.5f * rnd.nextFloat(), rnd.nextFloat())
                }
                2 -> for ((f, _) in eyes) for (i in 0 until 5) {   // strass: arco sob o canto externo
                    val a = -0.15f + i * 0.28f
                    val p = f.at(f.w * (0.05f - a * 0.55f), f.w * (0.42f + 0.12f * a * a + 0.02f * i))
                    stamps += Stamp(p[0], p[1], fw * (0.011f - 0.0012f * i), S_GEM, col(), 1f, 0f)
                }
                3 -> for ((f, _) in eyes) {   // estrelas
                    for ((a, b, r) in listOf(Triple(0.35f, 0.25f, 0.022f), Triple(0.25f, 0.62f, 0.014f), Triple(0.55f, -0.15f, 0.011f))) {
                        val p = f.at(f.w * a, f.w * b)
                        stamps += Stamp(p[0], p[1], fw * r, S_STAR, col(), 1f, rnd.nextFloat())
                    }
                }
                4 -> for ((idx, ef) in eyes.withIndex()) {   // corações nas maçãs
                    val f = ef.first
                    val p = f.at(f.w * -0.1f, f.w * 0.95f)
                    stamps += Stamp(p[0], p[1], fw * (if (idx == 0) 0.032f else 0.024f), S_HEART, col(), 1f, 0f)
                }
                5 -> for ((f, _) in eyes) for (i in 0 until 12) {   // lágrimas de glitter
                    val p = f.at(-f.w * (0.45f + 0.04f * (rnd.nextFloat() - 0.5f)), f.w * (0.35f + i * 0.09f))
                    stamps += Stamp(p[0], p[1], fw * (0.007f - 0.0003f * i), S_SPARKLE, col(), 0.9f, rnd.nextFloat())
                }
                6 -> for ((f, lid) in eyes) {   // delineado gráfico flutuante (sobre o vinco)
                    val n = lid.size
                    val px = FloatArray(n) { lid[it].let { j -> x[j] - f.vx * f.w * 0.32f } }
                    val py = FloatArray(n) { lid[it].let { j -> y[j] - f.vy * f.w * 0.32f } }
                    val w = FloatArray(n) { fw * 0.004f }
                    polySegs(px, py, w, G_PAINT, fw * 0.002f, false, segs)
                    val e = f.at(f.w * 0.35f, -f.w * 0.55f)
                    segs += Seg(px[0], py[0], e[0], e[1], fw * 0.004f, fw * 0.0008f, G_PAINT, fw * 0.002f)
                }
                7 -> for ((f, _) in eyes) for (i in 0 until 3) {   // pintura: 3 traços na bochecha
                    val a = f.at(-f.w * (0.05f + 0.25f * i), f.w * (0.75f + 0.1f * i))
                    val b = f.at(f.w * (0.25f - 0.25f * i), f.w * (1.05f + 0.1f * i))
                    segs += Seg(a[0], a[1], b[0], b[1], fw * 0.006f, fw * 0.003f, G_PAINT, fw * 0.003f)
                }
                8 -> repeat(56) {   // glitter nas maçãs
                    val p = onMesh(x, y, tris, cheekboneTris, rnd)
                    stamps += Stamp(p[0], p[1], fw * (0.004f + 0.006f * rnd.nextFloat()), S_SPARKLE, col(), 0.5f + 0.5f * rnd.nextFloat(), rnd.nextFloat())
                }
                else -> for ((f, _) in eyes) for (i in 0 until 7) {   // bolinhas em arco
                    val a = i / 6f
                    val p = f.at(f.w * (0.25f - 0.4f * a), f.w * (0.2f + 0.85f * a))
                    stamps += Stamp(p[0], p[1], fw * (0.012f - 0.0007f * i), S_DOT, col(), 1f, 0f)
                }
            }
        }
        // acabamentos cintilantes (iluminador/sombra "cintilante")
        if (o.highlightSparkle > 0f && o.highlight > 0f) {
            val rnd = Random(77L)
            val c = BeautyOptions.colorOf(o.highlightColor, BeautyOptions.HIGHLIGHT_COLORS)
            repeat(40) {
                val p = onMesh(x, y, tris, cheekboneTris, rnd)
                stamps += Stamp(p[0], p[1], fw * (0.003f + 0.004f * rnd.nextFloat()), S_SPARKLE, c, 0.35f + 0.4f * rnd.nextFloat(), rnd.nextFloat())
            }
        }
        if (o.shadowSparkle > 0f && o.shadow > 0f) {
            val rnd = Random(88L)
            val c = BeautyOptions.colorOf(o.shadowColor, BeautyOptions.SHADOW_COLORS)
            val lc = LabColor(min(100f, c.l + 35f), c.a, c.b)
            repeat(40) {
                val p = onMesh(x, y, tris, lidTris, rnd)
                stamps += Stamp(p[0], p[1], fw * (0.003f + 0.004f * rnd.nextFloat()), S_SPARKLE, lc, 0.35f + 0.4f * rnd.nextFloat(), rnd.nextFloat())
            }
        }
        return Result(segs, stamps, fw)
    }

    // ---------------- contorno do rosto (peso suave, sem traço) ----------------
    fun contourLines(x: FloatArray, y: FloatArray, style: Int): List<Triple<FloatArray, FloatArray, Float>> {
        val fw = hypot(x[454] - x[234], y[454] - y[234]).coerceAtLeast(20f)
        var dx = x[152] - x[10]; var dy = y[152] - y[10]; val dl = hypot(dx, dy).coerceAtLeast(1f); dx /= dl; dy /= dl
        fun pt(i: Int, down: Float = 0f) = floatArrayOf(x[i] + dx * fw * down, y[i] + dy * fw * down)
        fun mix(a: Int, b: Int, t: Float, down: Float = 0f) = floatArrayOf(x[a] + (x[b] - x[a]) * t + dx * fw * down, y[a] + (y[b] - y[a]) * t + dy * fw * down)
        fun line(vararg p: FloatArray, w: Float) = Triple(FloatArray(p.size) { p[it][0] }, FloatArray(p.size) { p[it][1] }, w)
        val out = ArrayList<Triple<FloatArray, FloatArray, Float>>()
        val hollowR = line(pt(234, 0.03f), mix(234, 61, 0.48f, 0.0f), w = 1f)
        val hollowL = line(pt(454, 0.03f), mix(454, 291, 0.48f, 0.0f), w = 1f)
        when (style) {
            0 -> { out += hollowR; out += hollowL }
            1 -> {
                out += hollowR; out += hollowL
                val jaw = intArrayOf(172, 136, 150, 149, 176, 148, 152, 377, 400, 378, 379, 365, 397)
                out += Triple(FloatArray(jaw.size) { x[jaw[it]] }, FloatArray(jaw.size) { y[jaw[it]] }, 0.6f)
                out += line(pt(193), pt(122), pt(196), pt(3), pt(51), w = 0.5f)
                out += line(pt(417), pt(351), pt(419), pt(248), pt(281), w = 0.5f)
                out += line(pt(54), pt(21), w = 0.5f); out += line(pt(284), pt(251), w = 0.5f)
            }
            2 -> {   // bronzeado: onde o sol bate
                out += line(pt(109), pt(10), pt(338), w = 0.8f)
                out += line(pt(117), pt(6), pt(346), w = 1f)
                out += line(pt(5), pt(4), w = 0.7f)
            }
            else -> {   // nariz
                out += line(pt(193), pt(122), pt(196), pt(3), pt(51), w = 0.8f)
                out += line(pt(417), pt(351), pt(419), pt(248), pt(281), w = 0.8f)
                out += line(pt(2, 0.01f), w = 0.5f)
            }
        }
        return out
    }

    /** Peso do contorno num ponto (mesma função na foto e nos vértices do preview). */
    fun contourWeight(px: Float, py: Float, lines: List<Triple<FloatArray, FloatArray, Float>>, fw: Float, style: Int): Float {
        val s = fw * (if (style == 2) 0.09f else 0.045f)
        var w = 0f
        for ((lx, ly, wt) in lines) {
            var d = Float.MAX_VALUE
            if (lx.size == 1) d = hypot(px - lx[0], py - ly[0])
            for (i in 0 until lx.size - 1) d = min(d, distSeg(px, py, lx[i], ly[i], lx[i + 1], ly[i + 1]))
            w = max(w, wt * exp(-(d / s) * (d / s)))
        }
        return w
    }

    fun distSeg(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 < 1e-6f) 0f else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    /** Cobertura de um segmento no ponto (0..1), com espessura interpolada. */
    fun segCoverage(px: Float, py: Float, s: Seg): Float {
        val dx = s.x1 - s.x0; val dy = s.y1 - s.y0
        val l2 = dx * dx + dy * dy
        val t = if (l2 < 1e-6f) 0f else (((px - s.x0) * dx + (py - s.y0) * dy) / l2).coerceIn(0f, 1f)
        val d = hypot(px - (s.x0 + t * dx), py - (s.y0 + t * dy))
        val hw = s.w0 + (s.w1 - s.w0) * t
        return ((hw + s.soft - d) / (2f * s.soft)).coerceIn(0f, 1f)
    }

    /** Desenho de um carimbo no ponto: (cobertura de cor, brilho extra 0..1). Mesmas fórmulas do shader. */
    fun stampAt(px: Float, py: Float, s: Stamp): FloatArray {
        val dx = px - s.x; val dy = py - s.y
        val r = s.r
        if (abs(dx) > r * 2.2f || abs(dy) > r * 2.2f) return ZERO
        val c = kotlin.math.cos(s.rot * 6.283f); val sn = kotlin.math.sin(s.rot * 6.283f)
        val qx = (c * dx + sn * dy) / r; val qy = (-sn * dx + c * dy) / r
        return when (s.type) {
            S_DOT -> floatArrayOf(exp(-(qx * qx + qy * qy) * 2.2f) * s.alpha, 0f)
            S_SPARKLE -> {
                val core = exp(-(qx * qx + qy * qy) * 7f)
                val rays = exp(-(qx / 0.09f) * (qx / 0.09f)) * exp(-qy * qy * 1.3f) + exp(-(qy / 0.09f) * (qy / 0.09f)) * exp(-qx * qx * 1.3f)
                floatArrayOf(min(1f, core * 1.2f) * s.alpha, min(1f, core + rays * 0.8f) * s.alpha)
            }
            S_GEM -> {
                val d = sqrt(qx * qx + qy * qy)
                val inside = ((1f - d) / 0.12f).coerceIn(0f, 1f)
                val hx = qx + 0.32f; val hy = qy + 0.32f
                val spec = exp(-(hx * hx + hy * hy) * 30f)
                val rim = exp(-((d - 0.9f) / 0.08f) * ((d - 0.9f) / 0.08f))
                floatArrayOf(inside * s.alpha, min(1f, spec + 0.25f * inside * (1f - d)) * s.alpha - rim * 0.3f)
            }
            S_STAR -> {
                val sd = starSdf(qx, qy)
                floatArrayOf(((0.04f - sd) / 0.08f).coerceIn(0f, 1f) * s.alpha, 0.15f * ((0.04f - sd) / 0.08f).coerceIn(0f, 1f))
            }
            else -> {
                val sd = heartSdf(qx * 0.9f, -qy * 0.9f + 0.45f)
                floatArrayOf(((0.03f - sd) / 0.06f).coerceIn(0f, 1f) * s.alpha, 0f)
            }
        }
    }
    private val ZERO = floatArrayOf(0f, 0f)

    /** Estrela de 5 pontas (aprox. polar: raio entre 0,45 e 1). Mesma fórmula do shader. */
    fun starSdf(px: Float, py: Float): Float {
        val ang = kotlin.math.atan2(px, -py)                       // ponta para cima
        val k = 0.5f + 0.5f * kotlin.math.cos(5f * ang)
        val rr = 0.45f + 0.55f * k * k * k
        return (sqrt(px * px + py * py) - rr) * 0.8f
    }

    /** Coração (distância com sinal). Mesma fórmula do shader. */
    fun heartSdf(px0: Float, py: Float): Float {
        val px = abs(px0)
        return if (py + px > 1f) {
            val ax = px - 0.25f; val ay = py - 0.75f
            sqrt(ax * ax + ay * ay) - sqrt(2f) / 4f
        } else {
            val ax = px; val ay = py - 1f
            val m = 0.5f * max(px + py, 0f)
            val bx = px - m; val by = py - m
            min(ax * ax + ay * ay, bx * bx + by * by).let { sqrt(it) } * (if (px - py > 0f) 1f else -1f)
        }
    }
}
