package com.aurora.cam.processing

import java.util.stream.IntStream
import kotlin.math.abs

/**
 * Alinhamento hierárquico por blocos (no estilo do HDR+):
 *  1) deslocamento global numa pirâmide 1/16,
 *  2) deslocamento por bloco (tile de 64x64 px) na escala 1/4,
 *  3) refinamento por bloco na resolução cheia.
 * Isso compensa tanto o tremor da mão quanto pequenos movimentos locais.
 */
class Alignment(val tilesX: Int, val tilesY: Int, val dx: IntArray, val dy: IntArray) {
    var globalX = 0
    var globalY = 0
    var coarseX = 0
    var coarseY = 0
    fun index(tx: Int, ty: Int) = ty * tilesX + tx
}

object Aligner {
    const val TILE = 64          // tile em resolução cheia
    private const val TILE4 = TILE / 4
    private const val GLOBAL_R = 12  // ±12 px na escala 1/16 => ±192 px reais (tremor forte)
    private const val TILE_R4 = 2
    private const val FULL_R = 2

    /**
     * Deslocamento global (translação) de [alt] em relação a [ref], com precisão de 1 px.
     * Retorna [dx, dy, dx16, dy16]. Usado no burst e na estabilização da Live Photo.
     */
    fun global(ref: YuvFrame, alt: YuvFrame, gr: Int = GLOBAL_R): IntArray {
        val w = ref.width
        val h = ref.height
        val rl4 = ref.lum4
        val al4 = alt.lum4
        val ry = ref.y
        val ay = alt.y
        // ---------- 1) Global, escala 1/16 ----------
        val w4 = ref.w4
        val h4 = ref.h4
        val r16 = YuvFrame.downsample4(ref.lum4, w4, h4)
        val a16 = YuvFrame.downsample4(alt.lum4, w4, h4)
        val w16 = w4 / 4
        val h16 = h4 / 4
        val m = gr
        val side16 = 2 * gr + 1
        val costs16 = LongArray(side16 * side16)
        for (oy in -gr..gr) for (ox in -gr..gr) {
            var s = 0L
            for (y in m until h16 - m) {
                val rr = y * w16
                val ar = (y + oy) * w16 + ox
                for (x in m until w16 - m) s += abs(r16[rr + x] - a16[ar + x])
            }
            // leve preferência por deslocamentos pequenos
            s += (abs(ox) + abs(oy)).toLong() * (w16 * h16 / 64)
            costs16[(oy + gr) * side16 + ox + gr] = s
        }
        // os 3 melhores candidatos grossos (padrões repetitivos podem enganar a escala 1/16)
        val cand = costs16.indices.sortedBy { costs16[it] }.take(3)

        // ---------- 1b) Refino de cada candidato na escala 1/4 (imagem inteira) ----------
        var g4x = 0
        var g4y = 0
        var gx = 0
        var gy = 0
        run {
            var best = Long.MAX_VALUE
            val mm = 4 * gr + 4
            for (c in cand) {
                val cgx = c % side16 - gr
                val cgy = c / side16 - gr
                for (oy in cgy * 4 - 3..cgy * 4 + 3) for (ox in cgx * 4 - 3..cgx * 4 + 3) {
                    var s = 0L
                    var y = mm
                    while (y < h4 - mm) {
                        val rr = y * w4
                        val ar = (y + oy) * w4 + ox
                        var x = mm
                        while (x < w4 - mm) { s += abs(rl4[rr + x] - al4[ar + x]); x += 1 }
                        y += 1
                    }
                    if (s < best) { best = s; g4x = ox; g4y = oy; gx = cgx; gy = cgy }
                }
            }
        }
        // ---------- 1c) Global exato em resolução cheia (paralelo por candidato) ----------
        var gfx = g4x * 4
        var gfy = g4y * 4
        run {
            val cx = gfx; val cy = gfy
            val mm = 16 * gr + 24
            val R = 4
            val side = 2 * R + 1
            val costs = LongArray(side * side)
            IntStream.range(0, side * side).parallel().forEach { k ->
                val ox = cx + k % side - R
                val oy = cy + k / side - R
                var s = 0L
                var y = mm
                while (y < h - mm) {
                    val rr = y * w
                    val ar = (y + oy) * w + ox
                    var x = mm + (y and 1)
                    while (x < w - mm) {
                        s += abs((ry[rr + x].toInt() and 0xFF) - (ay[ar + x].toInt() and 0xFF)); x += 2
                    }
                    y += 2
                }
                costs[k] = s
            }
            var bk = costs.size / 2
            for (k in costs.indices) if (costs[k] < costs[bk]) bk = k
            gfx = cx + bk % side - R
            gfy = cy + bk / side - R
        }
        return intArrayOf(gfx, gfy, gx, gy)
    }

    fun align(ref: YuvFrame, alt: YuvFrame): Alignment {
        val w = ref.width
        val h = ref.height
        val tilesX = (w + TILE - 1) / TILE
        val tilesY = (h + TILE - 1) / TILE
        val dx = IntArray(tilesX * tilesY)
        val dy = IntArray(tilesX * tilesY)

        val rl4 = ref.lum4
        val al4 = alt.lum4
        val ry = ref.y
        val ay = alt.y
        val w4 = ref.w4
        val h4 = ref.h4
        val g = global(ref, alt)
        val gfx = g[0]
        val gfy = g[1]
        val gx = g[2]
        val gy = g[3]
        val gx4 = Math.floorDiv(gfx + 2, 4)
        val gy4 = Math.floorDiv(gfy + 2, 4)

        IntStream.range(0, tilesY).parallel().forEach { ty ->
            for (tx in 0 until tilesX) {
                // ---------- 2) Por tile, escala 1/4 ----------
                val x0 = tx * TILE4
                val y0 = ty * TILE4
                val x1 = minOf(x0 + TILE4, w4)
                val y1 = minOf(y0 + TILE4, h4)
                var best = Long.MAX_VALUE
                var predCost = Long.MAX_VALUE
                var bx = gx4
                var by = gy4
                for (oy in gy4 - TILE_R4..gy4 + TILE_R4) for (ox in gx4 - TILE_R4..gx4 + TILE_R4) {
                    var s = 0L
                    var n = 0
                    for (y in y0 until y1) {
                        val sy = y + oy
                        if (sy < 0 || sy >= h4) continue
                        val rr = y * w4
                        val ar = sy * w4
                        for (x in x0 until x1) {
                            val sx = x + ox
                            if (sx < 0 || sx >= w4) continue
                            s += abs(rl4[rr + x] - al4[ar + sx])
                            n++
                        }
                    }
                    if (n < 16) continue
                    s = s * 256 / n
                    if (ox == gx4 && oy == gy4) predCost = s
                    if (s < best) { best = s; bx = ox; by = oy }
                }
                // Em áreas lisas (céu, parede) mantém o global para evitar "saltos".
                if (predCost != Long.MAX_VALUE && best * 100 >= predCost * 97) { bx = gx4; by = gy4 }

                // ---------- 3) Refinamento em resolução cheia ----------
                val fx0 = tx * TILE
                val fy0 = ty * TILE
                val fx1 = minOf(fx0 + TILE, w)
                val fy1 = minOf(fy0 + TILE, h)
                val cx = bx * 4
                val cy = by * 4
                var bestF = Long.MAX_VALUE
                var rx = cx
                var ryy = cy
                // o passo da escala 1/4 quantiza em 4 px, então ±2 px cobre o erro
                for (oy in cy - FULL_R..cy + FULL_R) {
                    for (ox in cx - FULL_R..cx + FULL_R) {
                        var s = 0L
                        var n = 0
                        var y = fy0
                        while (y < fy1) {
                            val sy = y + oy
                            if (sy in 0 until h) {
                                val rr = y * w
                                val ar = sy * w
                                var x = fx0
                                while (x < fx1) {
                                    val sx = x + ox
                                    if (sx in 0 until w) {
                                        s += abs((ry[rr + x].toInt() and 0xFF) - (ay[ar + sx].toInt() and 0xFF))
                                        n++
                                    }
                                    x += 2
                                }
                            }
                            y += 2
                        }
                        if (n < 64) continue
                        s = s * 1024 / n + (abs(ox - cx) + abs(oy - cy)) * 8L
                        if (s < bestF) { bestF = s; rx = ox; ryy = oy }
                    }
                }
                // custo do deslocamento global exato neste tile: se for tão bom quanto o local,
                // fica com o global (o tremor de mão é quase só translação)
                var sg = 0L
                var ng = 0
                run {
                    var y = fy0
                    while (y < fy1) {
                        val sy = y + gfy
                        if (sy in 0 until h) {
                            val rr = y * w
                            val ar = sy * w
                            var x = fx0
                            while (x < fx1) {
                                val sx = x + gfx
                                if (sx in 0 until w) {
                                    sg += abs((ry[rr + x].toInt() and 0xFF) - (ay[ar + sx].toInt() and 0xFF)); ng++
                                }
                                x += 2
                            }
                        }
                        y += 2
                    }
                }
                if (ng >= 64) {
                    val costG = sg * 1024 / ng
                    if (costG * 100 <= bestF * 102 + 25600) { rx = gfx; ryy = gfy }
                }
                val i = ty * tilesX + tx
                dx[i] = rx
                dy[i] = ryy
            }
        }
        return Alignment(tilesX, tilesY, dx, dy).also { it.globalX = gfx; it.globalY = gfy; it.coarseX = gx; it.coarseY = gy }
    }
}
