package com.aurora.cam.studio

import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/**
 * Preenchimento "sensível ao conteúdo" (PatchMatch multiescala, Barnes et al. 2009 / Wexler et al.):
 * cada pedacinho do buraco é preenchido com o pedacinho MAIS PARECIDO do próprio cenário, e os
 * pedaços votam a cor final. Reconstrói parede, janela, teto… com textura de verdade (sem borrão
 * nem "fantasma" esticado da borda). Usado atrás da pessoa no 3D.
 */
object Inpaint {
    private const val R = 3                    // patch 7x7

    private class Level(val w: Int, val h: Int, val r: FloatArray, val g: FloatArray, val b: FloatArray, val hole: BooleanArray)

    fun fill(px: IntArray, w: Int, h: Int, hole: BooleanArray, seed: Int = 1): IntArray {
        // ---- pirâmide
        val levels = ArrayList<Level>()
        var cur = Level(w, h, FloatArray(w * h) { ((px[it] shr 16) and 255).toFloat() }, FloatArray(w * h) { ((px[it] shr 8) and 255).toFloat() },
            FloatArray(w * h) { (px[it] and 255).toFloat() }, hole.copyOf())
        levels += cur
        while (min(cur.w, cur.h) > 48) {
            val nw = cur.w / 2; val nh = cur.h / 2
            val r = FloatArray(nw * nh); val g = FloatArray(nw * nh); val b = FloatArray(nw * nh); val ho = BooleanArray(nw * nh)
            for (y in 0 until nh) for (x in 0 until nw) {
                var sr = 0f; var sg = 0f; var sb = 0f; var n = 0; var anyHole = false
                for (dy in 0..1) for (dx in 0..1) {
                    val i = (y * 2 + dy) * cur.w + x * 2 + dx
                    if (cur.hole[i]) anyHole = true else { sr += cur.r[i]; sg += cur.g[i]; sb += cur.b[i]; n++ }
                }
                val j = y * nw + x
                ho[j] = anyHole
                if (n > 0) { r[j] = sr / n; g[j] = sg / n; b[j] = sb / n }
            }
            cur = Level(nw, nh, r, g, b, ho); levels += cur
        }
        // ---- nível mais grosso: começa com difusão das bordas
        diffuse(levels.last())
        var nnfX: IntArray? = null; var nnfY: IntArray? = null; var pw = 0
        val rnd = Random(seed)
        for (li in levels.indices.reversed()) {
            val L = levels[li]
            if (li < levels.size - 1) {
                // sobe a solução do nível de baixo: cores do buraco e o mapa de correspondências
                val c = levels[li + 1]
                for (y in 0 until L.h) for (x in 0 until L.w) {
                    val i = y * L.w + x
                    if (!L.hole[i]) continue
                    val j = min(y / 2, c.h - 1) * c.w + min(x / 2, c.w - 1)
                    L.r[i] = c.r[j]; L.g[i] = c.g[j]; L.b[i] = c.b[j]
                }
            }
            val ok = sourceOk(L)
            val nx = IntArray(L.w * L.h); val ny = IntArray(L.w * L.h)
            val px0 = nnfX; val py0 = nnfY
            for (y in 0 until L.h) for (x in 0 until L.w) {
                val i = y * L.w + x
                var sx: Int; var sy: Int
                if (px0 != null && py0 != null && pw > 0) {
                    val j = min(y / 2, py0.size / pw - 1) * pw + min(x / 2, pw - 1)
                    sx = (px0[j] * 2 + (x and 1)).coerceIn(R, L.w - R - 1); sy = (py0[j] * 2 + (y and 1)).coerceIn(R, L.h - R - 1)
                    if (!ok[sy * L.w + sx]) { sx = rnd.nextInt(R, L.w - R); sy = rnd.nextInt(R, L.h - R) }
                } else { sx = rnd.nextInt(R, L.w - R); sy = rnd.nextInt(R, L.h - R) }
                nx[i] = sx; ny[i] = sy
            }
            val iters = if (li == levels.size - 1) 6 else if (li == 0) 2 else 3
            repeat(iters) { it ->
                patchMatch(L, ok, nx, ny, rnd, it % 2 == 1)
                vote(L, nx, ny)
            }
            nnfX = nx; nnfY = ny; pw = L.w
        }
        val L = levels[0]
        return IntArray(w * h) { i ->
            if (!hole[i]) px[i] else (0xFF shl 24) or (L.r[i].toInt().coerceIn(0, 255) shl 16) or (L.g[i].toInt().coerceIn(0, 255) shl 8) or L.b[i].toInt().coerceIn(0, 255)
        }
    }

    /** Centros de patch válidos como fonte: patch inteiro conhecido e dentro da imagem. */
    private fun sourceOk(L: Level): BooleanArray {
        val w = L.w; val h = L.h
        val integ = IntArray((w + 1) * (h + 1))
        for (y in 0 until h) { var s = 0; for (x in 0 until w) { if (L.hole[y * w + x]) s++; integ[(y + 1) * (w + 1) + x + 1] = integ[y * (w + 1) + x + 1] + s } }
        val ok = BooleanArray(w * h)
        for (y in R until h - R) for (x in R until w - R) {
            val x0 = x - R; val y0 = y - R; val x1 = x + R + 1; val y1 = y + R + 1
            val n = integ[y1 * (w + 1) + x1] - integ[y0 * (w + 1) + x1] - integ[y1 * (w + 1) + x0] + integ[y0 * (w + 1) + x0]
            ok[y * w + x] = n == 0
        }
        return ok
    }

    private fun dist(L: Level, x: Int, y: Int, sx: Int, sy: Int, best: Float): Float {
        val w = L.w; var d = 0f; var n = 0
        for (dy in -R..R) {
            val ty = y + dy; if (ty < 0 || ty >= L.h) continue
            val sRow = (sy + dy) * w; val tRow = ty * w
            for (dx in -R..R) {
                val tx = x + dx; if (tx < 0 || tx >= w) continue
                val t = tRow + tx; val s = sRow + sx + dx
                val dr = L.r[t] - L.r[s]; val dg = L.g[t] - L.g[s]; val db = L.b[t] - L.b[s]
                d += dr * dr + dg * dg + db * db; n++
            }
            if (d > best * n.coerceAtLeast(1) * 1.0f && n > 7) return Float.MAX_VALUE   // corte cedo
        }
        return d / max(n, 1)
    }

    /** Pixels-alvo: centros cujo patch encosta no buraco. */
    private fun isTarget(L: Level, x: Int, y: Int): Boolean {
        for (dy in -R..R) { val yy = y + dy; if (yy < 0 || yy >= L.h) continue
            for (dx in -R..R) { val xx = x + dx; if (xx >= 0 && xx < L.w && L.hole[yy * L.w + xx]) return true } }
        return false
    }

    private fun patchMatch(L: Level, ok: BooleanArray, nx: IntArray, ny: IntArray, rnd: Random, reverse: Boolean) {
        val w = L.w; val h = L.h
        val ys = if (reverse) (h - 1 downTo 0) else (0 until h)
        val xs = if (reverse) (w - 1 downTo 0) else (0 until w)
        val step = if (reverse) -1 else 1
        for (y in ys) for (x in xs) {
            val i = y * w + x
            if (!L.hole[i] && !isTarget(L, x, y)) continue
            var bx = nx[i]; var by = ny[i]
            var bd = dist(L, x, y, bx, by, Float.MAX_VALUE)
            // propagação: vizinho já resolvido sugere a fonte deslocada
            for ((ox, oy) in arrayOf(intArrayOf(-step, 0), intArrayOf(0, -step))) {
                val qx = x + ox; val qy = y + oy
                if (qx < 0 || qy < 0 || qx >= w || qy >= h) continue
                val q = qy * w + qx
                val cx = nx[q] - ox; val cy = ny[q] - oy
                if (cx < R || cy < R || cx >= w - R || cy >= h - R || !ok[cy * w + cx]) continue
                val d = dist(L, x, y, cx, cy, bd)
                if (d < bd) { bd = d; bx = cx; by = cy }
            }
            // busca aleatória em janelas cada vez menores
            var rad = max(w, h)
            while (rad >= 1) {
                val cx = (bx + rnd.nextInt(-rad, rad + 1)).coerceIn(R, w - R - 1)
                val cy = (by + rnd.nextInt(-rad, rad + 1)).coerceIn(R, h - R - 1)
                if (ok[cy * w + cx]) { val d = dist(L, x, y, cx, cy, bd); if (d < bd) { bd = d; bx = cx; by = cy } }
                rad /= 2
            }
            nx[i] = bx; ny[i] = by
        }
    }

    /** Votação: cada pixel do buraco = média das cores que os patches vizinhos propõem. */
    private fun vote(L: Level, nx: IntArray, ny: IntArray) {
        val w = L.w; val h = L.h
        val ar = FloatArray(w * h); val ag = FloatArray(w * h); val ab = FloatArray(w * h); val an = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (!L.hole[i] && !isTarget(L, x, y)) continue
            val sx = nx[i]; val sy = ny[i]
            for (dy in -R..R) { val ty = y + dy; if (ty < 0 || ty >= h) continue
                for (dx in -R..R) { val tx = x + dx; if (tx < 0 || tx >= w) continue
                    val t = ty * w + tx; if (!L.hole[t]) continue
                    val s = (sy + dy) * w + sx + dx
                    ar[t] += L.r[s]; ag[t] += L.g[s]; ab[t] += L.b[s]; an[t] += 1f } }
        }
        for (i in 0 until w * h) if (L.hole[i] && an[i] > 0f) { L.r[i] = ar[i] / an[i]; L.g[i] = ag[i] / an[i]; L.b[i] = ab[i] / an[i] }
    }

    /** Difusão simples das bordas para dentro (só para começar no nível mais grosso). */
    private fun diffuse(L: Level) {
        val w = L.w; val h = L.h
        val known = BooleanArray(w * h) { !L.hole[it] }
        var changed = true; var guard = 0
        while (changed && guard++ < w + h) {
            changed = false
            val nk = known.copyOf()
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x; if (known[i]) continue
                var sr = 0f; var sg = 0f; var sb = 0f; var n = 0
                for ((dx, dy) in arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))) {
                    val xx = x + dx; val yy = y + dy
                    if (xx < 0 || yy < 0 || xx >= w || yy >= h || !known[yy * w + xx]) continue
                    val j = yy * w + xx; sr += L.r[j]; sg += L.g[j]; sb += L.b[j]; n++
                }
                if (n > 0) { L.r[i] = sr / n; L.g[i] = sg / n; L.b[i] = sb / n; nk[i] = true; changed = true }
            }
            System.arraycopy(nk, 0, known, 0, known.size)
        }
    }
}
