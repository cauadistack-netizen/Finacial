package com.aurora.cam.processing

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Simula um burst real: cena com textura fina, tremor de mão (deslocamento global
 * diferente a cada quadro), ruído forte e um objeto se movendo. Verifica que:
 *  - a fusão reduz bastante o ruído (PSNR sobe);
 *  - o objeto em movimento não vira "fantasma";
 *  - o pipeline completo roda e gera uma imagem.
 */
class PipelineTest {
    private val W = 1280
    private val H = 960
    private val margin = 40

    private fun truthY(x: Int, y: Int): Float {
        // fundo em degradê + textura senoidal fina + xadrez + círculo claro (altas luzes)
        var v = 40f + 120f * x / W
        v += 25f * sin(2 * PI * x / 7.0).toFloat() * sin(2 * PI * y / 9.0).toFloat()
        if (x in 200..520 && y in 150..470) v = if (((x / 16) + (y / 16)) % 2 == 0) 30f else 200f
        val dx = x - 900; val dy = y - 650
        if (dx * dx + dy * dy < 120 * 120) v = 245f
        return v.coerceIn(0f, 255f)
    }

    private fun truthU(x: Int, y: Int) = if (x < W / 2) 100f else 160f
    private fun truthV(x: Int, y: Int) = if (y < H / 2) 150f else 110f

    /** objeto que se move: quadrado escuro, posição depende do quadro */
    private fun objectAt(frame: Int, x: Int, y: Int): Boolean {
        val ox = 700 + frame * 25
        return x in ox until ox + 80 && y in 200 until 280
    }

    private fun makeFrame(i: Int, sx: Int, sy: Int, rnd: Random, sigma: Float): YuvFrame {
        val y = ByteArray(W * H)
        val u = ByteArray(W / 2 * H / 2)
        val v = ByteArray(W / 2 * H / 2)
        for (yy in 0 until H) for (xx in 0 until W) {
            // a câmera se moveu (sx, sy): o pixel (xx,yy) vê o ponto da cena (xx+sx, yy+sy)
            val cx = xx + sx; val cy = yy + sy
            var t = if (objectAt(i, cx, cy)) 15f else truthY(cx, cy)
            t += (rnd.nextGaussian() * sigma).toFloat()
            y[yy * W + xx] = t.toInt().coerceIn(0, 255).toByte()
        }
        for (yy in 0 until H / 2) for (xx in 0 until W / 2) {
            val cx = xx * 2 + sx; val cy = yy * 2 + sy
            u[yy * (W / 2) + xx] = (truthU(cx, cy) + rnd.nextGaussian() * sigma).toInt().coerceIn(0, 255).toByte()
            v[yy * (W / 2) + xx] = (truthV(cx, cy) + rnd.nextGaussian() * sigma).toInt().coerceIn(0, 255).toByte()
        }
        return YuvFrame(W, H, y, u, v, i.toLong())
    }

    private fun psnr(get: (Int, Int) -> Float, ref: (Int, Int) -> Float, skip: (Int, Int) -> Boolean): Double {
        var se = 0.0; var n = 0
        for (y in margin until H - margin) for (x in margin until W - margin) {
            if (skip(x, y)) continue
            val d = get(x, y) - ref(x, y)
            se += d * d; n++
        }
        return 10 * log10(255.0 * 255.0 / (se / n))
    }

    @Test
    fun burstMergeReducesNoiseWithoutGhosts() {
        val rnd = Random(42)
        val sigma = 14f
        val shifts = listOf(0 to 0, 5 to -3, -7 to 4, 11 to 9, -4 to -10, 3 to 6, -12 to 2, 8 to -6)
        val frames = shifts.mapIndexed { i, (sx, sy) -> makeFrame(i, sx, sy, rnd, sigma) }
        val ref = frames[0]
        val t0 = System.currentTimeMillis()
        val merger = Merger(ref, 1f)
        for (f in frames.drop(1)) merger.add(f)
        val merged = merger.result()
        val ms = System.currentTimeMillis() - t0

        // alinhamento: confere deslocamento global estimado num tile central
        val al = Aligner.align(ref, frames[3])
        val ti = al.index(al.tilesX / 2 + 3, al.tilesY / 2 + 2)
        println("Offset estimado quadro 3: (${al.dx[ti]}, ${al.dy[ti]}) esperado (-11, -9)")
        val okTiles = al.dx.indices.count { al.dx[it] == -11 && al.dy[it] == -9 }
        println("Tiles com offset exato: $okTiles de ${al.dx.size}")
        val wrong = al.dx.indices.filter { !(al.dx[it] == -11 && al.dy[it] == -9) }.take(12).map { "(${it % al.tilesX},${it / al.tilesX})=${al.dx[it]},${al.dy[it]}" }
        println("Exemplos divergentes: $wrong")

        val truth = { x: Int, y: Int -> if (objectAt(0, x, y)) 15f else truthY(x, y) }
        // região do objeto em movimento (em qualquer quadro) analisada à parte
        val moving = { x: Int, y: Int -> x in 650..950 && y in 170..310 }
        val psnrSingle = psnr({ x, y -> (ref.y[y * W + x].toInt() and 0xFF).toFloat() }, truth, moving)
        val psnrMerged = psnr({ x, y -> merged.y[y * W + x] * 255f }, truth, moving)
        // fantasma: dentro do objeto (posição do quadro de referência) o valor deve continuar escuro
        var objSum = 0f; var objN = 0
        for (y in 205 until 275) for (x in 705 until 775) { objSum += merged.y[y * W + x] * 255f; objN++ }
        val objMean = objSum / objN
        println("Fusão de ${merged.frames} quadros em ${ms} ms · ruído estimado ${"%.1f".format(merged.noise)}")
        println("PSNR quadro único: ${"%.2f".format(psnrSingle)} dB  ->  fundido: ${"%.2f".format(psnrMerged)} dB")
        println("Média dentro do objeto móvel: ${"%.1f".format(objMean)} (verdade 15, fundo ~150)")

        assertTrue("Fusão deve ganhar pelo menos 5 dB", psnrMerged - psnrSingle > 5.0)
        assertTrue("Objeto móvel não pode virar fantasma", objMean < 45f)

        // pipeline completo -> PNG para inspeção visual
        val outDir = File(System.getProperty("aurora.out", "build/aurora-test")).apply { mkdirs() }
        save(Merger(ref, 1f).result(), FinishParams(1f, 0f, 1f, 0f, 1f, 0f, 0, 1f, 1f), File(outDir, "1_quadro_unico.ppm"))
        save(merged, FinishParams(1f, 0f, 1f, 0f, 1f, 0f, 0, 1f, 1f), File(outDir, "2_fundido_neutro.ppm"))
        save(merger.result(), FinishParams(), File(outDir, "3_fundido_final.ppm"))
    }

    private fun save(img: MergedImage, p: FinishParams, f: File) {
        val rgb = ByteArray(img.width * img.height * 3)
        Finisher.render(img, p) { y0, rows, px ->
            for (i in 0 until rows * img.width) {
                val o = (y0 * img.width + i) * 3
                rgb[o] = (px[i] shr 16).toByte(); rgb[o + 1] = (px[i] shr 8).toByte(); rgb[o + 2] = px[i].toByte()
            }
        }
        f.outputStream().use { it.write("P6\n${img.width} ${img.height}\n255\n".toByteArray()); it.write(rgb) }
    }

    /** borra o quadro na horizontal (simula a mão tremendo durante a exposição) */
    private fun motionBlur(f: YuvFrame, len: Int): YuvFrame {
        val y = ByteArray(f.y.size)
        for (yy in 0 until H) for (xx in 0 until W) {
            var s = 0; var n = 0
            for (k in 0 until len) { val x = (xx + k).coerceAtMost(W - 1); s += f.y[yy * W + x].toInt() and 0xFF; n++ }
            y[yy * W + xx] = (s / n).toByte()
        }
        return YuvFrame(W, H, y, f.u, f.v, f.timestampNs)
    }

    @Test
    fun strongTremorAlignmentAndBlurRejection() {
        val rnd = Random(7)
        val ref = makeFrame(0, 0, 0, rnd, 10f)
        val far = makeFrame(1, 150, -120, rnd, 10f)
        val al = Aligner.align(ref, far)
        val ok = al.dx.indices.count { al.dx[it] == -150 && al.dy[it] == 120 }
        println("global=${al.globalX},${al.globalY} coarse16=${al.coarseX},${al.coarseY}")
        println("Tremor forte (150,-120): $ok de ${al.dx.size} tiles exatos")
        assertTrue("alinhamento com tremor forte", ok > al.dx.size / 2)

        val sharp = makeFrame(2, 4, 3, rnd, 10f).sharpness()
        val blurred = motionBlur(makeFrame(3, -5, 2, rnd, 10f), 12).sharpness()
        val ratio = blurred.toDouble() / sharp
        println("Nitidez quadro tremido / firme: ${"%.2f".format(ratio)} (descarta abaixo de 0.62)")
        assertTrue("quadro tremido deve ser descartado", ratio < 0.62)
    }
}
