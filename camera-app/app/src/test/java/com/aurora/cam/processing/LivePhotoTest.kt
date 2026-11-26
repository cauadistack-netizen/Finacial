package com.aurora.cam.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class LivePhotoTest {
    private val W = 640
    private val H = 480

    // textura não periódica (ruído de valor interpolado em duas escalas), como uma cena real
    private val grid = Random(99).let { r -> Array(200) { IntArray(200) { r.nextInt(256) } } }
    private fun noise(x: Int, y: Int, cell: Int): Double {
        val gx = x / cell; val gy = y / cell
        val fx = (x % cell) / cell.toDouble(); val fy = (y % cell) / cell.toDouble()
        val a = grid[gy % 200][gx % 200]; val b = grid[gy % 200][(gx + 1) % 200]
        val c = grid[(gy + 1) % 200][gx % 200]; val d = grid[(gy + 1) % 200][(gx + 1) % 200]
        return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy
    }
    private fun scene(x: Int, y: Int): Int =
        (0.6 * noise(x, y, 37) + 0.4 * noise(x + 7, y + 3, 9) + 10 * sin(2 * PI * x / 17.0)).toInt().coerceIn(0, 255)

    private fun frame(sx: Int, sy: Int, ts: Long, rnd: Random): YuvFrame {
        val y = ByteArray(W * H)
        for (yy in 0 until H) for (xx in 0 until W)
            y[yy * W + xx] = (scene(xx + sx + 500, yy + sy + 500) + rnd.nextGaussian() * 4).toInt().coerceIn(0, 255).toByte()
        val c = ByteArray(W / 2 * H / 2) { 128.toByte() }
        return YuvFrame(W, H, y, c, c.copyOf(), ts)
    }

    @Test
    fun liveClipIsStabilized() {
        val rnd = Random(3)
        val n = 40
        // tremor forte de mão: passeio aleatório + tremido de alta frequência (até ~±18 px)
        val sx = IntArray(n); val sy = IntArray(n)
        var bx = 0.0; var by = 0.0
        for (i in 0 until n) {
            bx += rnd.nextGaussian() * 1.5; by += rnd.nextGaussian() * 1.5
            sx[i] = (bx + rnd.nextGaussian() * 7).toInt(); sy[i] = (by + rnd.nextGaussian() * 7).toInt()
        }
        val frames = List(n) { frame(sx[it], sy[it], it * 41_666_667L, rnd) }
        for (i in 1 until 8) {
            val g = Aligner.global(frames[i - 1], frames[i], 6)
            println("quadro $i: estimado (${g[0]},${g[1]}) real (${sx[i - 1] - sx[i]},${sy[i - 1] - sy[i]}) coarse16 (${g[2]},${g[3]})")
        }
        val margin = 40
        val o = LiveStabilizer.cropOrigins(frames, margin)
        // posição da cena vista no canto do recorte = origem + deslocamento da câmera
        fun jitter(v: (Int) -> Double): Double {
            var s = 0.0
            for (i in 1 until n) { val d = v(i) - v(i - 1); s += d * d }
            return sqrt(s / (n - 1))
        }
        val before = jitter { sqrt((sx[it] * sx[it] + sy[it] * sy[it]).toDouble()) * 0 + sx[it].toDouble() } +
            jitter { sy[it].toDouble() }
        val after = jitter { (o[it][0] + sx[it]).toDouble() } + jitter { (o[it][1] + sy[it]).toDouble() }
        println("Tremor quadro a quadro: sem estabilizar ${"%.1f".format(before)} px -> estabilizado ${"%.1f".format(after)} px")
        assertTrue("estabilização deve cortar o tremor pela metade ou mais", after < before * 0.5)

        val pts = LiveStabilizer.presentationTimesUs(frames)
        assertEquals(0L, pts[0])
        assertTrue(pts.last() in 1_500_000L..1_700_000L)
    }

    @Test
    fun gapsAreClosedInTimeline() {
        val rnd = Random(1)
        val ts = longArrayOf(0, 41_000_000, 82_000_000, 900_000_000, 941_000_000)
        val frames = ts.map { frame(0, 0, it, rnd) }
        val pts = LiveStabilizer.presentationTimesUs(frames)
        assertTrue("lacuna do burst fechada", pts[3] - pts[2] < 50_000)
    }

    @Test
    fun motionPhotoStructure() {
        val exif = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, 8, 'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + exif +
            byteArrayOf(0xFF.toByte(), 0xDB.toByte(), 0, 3, 7) + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        val mp4 = ByteArray(5000) { (it % 251).toByte() }
        val out = MotionPhoto.assemble(jpeg, mp4, 1_234_567)
        // começa com SOI + Exif intocado, XMP logo depois
        assertEquals(0xFF.toByte(), out[0]); assertEquals(0xD8.toByte(), out[1])
        for (i in exif.indices) assertEquals(exif[i], out[2 + i])
        assertEquals(0xE1.toByte(), out[2 + exif.size + 1])
        val text = String(out, Charsets.ISO_8859_1)
        assertTrue(text.contains("GCamera:MicroVideoOffset=\"5000\""))
        assertTrue(text.contains("Item:Length=\"5000\""))
        assertTrue(text.contains("MotionPhotoPresentationTimestampUs=\"1234567\""))
        // vídeo exatamente no fim do arquivo, logo depois do EOI
        val start = out.size - mp4.size
        assertEquals(0xD9.toByte(), out[start - 1]); assertEquals(0xFF.toByte(), out[start - 2])
        for (i in mp4.indices) assertEquals(mp4[i], out[start + i])
    }

    private fun liveFrame(sx: Int, sy: Int, ts: Long, rnd: Random, sigma: Double, dim: Double): Pair<LiveFrame, ByteArray> {
        val lf = LiveFrame(W, H)
        val truth = ByteArray(W * H)
        val y = ByteArray(W * H)
        for (yy in 0 until H) for (xx in 0 until W) {
            val t = scene(xx + sx + 500, yy + sy + 500)
            truth[yy * W + xx] = t.toByte()
            y[yy * W + xx] = (t * dim + rnd.nextGaussian() * sigma).toInt().coerceIn(0, 255).toByte()
        }
        lf.buf.position(0)
        lf.buf.put(y)
        val c = ByteArray(W * H / 4)
        for (i in c.indices) c[i] = (128 + rnd.nextGaussian() * sigma).toInt().coerceIn(0, 255).toByte()
        lf.buf.put(c); lf.buf.put(c.copyOf())
        lf.timestampNs = ts
        return lf to truth
    }

    @Test
    fun liveVideoGetsPhotoGradeDevelopment() {
        val rnd = Random(11)
        val n = 30
        val frames = ArrayList<LiveFrame>()
        val truths = ArrayList<ByteArray>()
        for (i in 0 until n) {
            val sx = (rnd.nextGaussian() * 6).toInt(); val sy = (rnd.nextGaussian() * 6).toInt()
            // quadros 12..15 mais escuros (AE travado para o HDR da foto)
            val dim = if (i in 12..15) 0.6 else 1.0
            val (lf, t) = liveFrame(sx, sy, i * 41_666_667L, rnd, 12.0, dim)
            frames += lf; truths += t
        }
        val clip = LiveClip(frames, frames[15].timestampNs)
        val plan = LiveProcessor.plan(clip, true)!!
        val neutral = FinishParams(1f, 0f, 1f, 0f, 1f, 0f, 0, 1f, 1f)
        val dev = LiveProcessor.developer(clip, plan, neutral)

        fun psnr(a: ByteArray, b: ByteArray): Double {
            var se = 0.0; var c = 0
            for (yy in 40 until H - 40) for (xx in 40 until W - 40) {
                val d = (a[yy * W + xx].toInt() and 0xFF) - (b[yy * W + xx].toInt() and 0xFF); se += d * d; c++
            }
            return 10 * kotlin.math.log10(255.0 * 255 / (se / c))
        }
        fun mean(a: ByteArray) = a.sumOf { it.toInt() and 0xFF } / a.size.toDouble()

        var rawP = 0.0; var devP = 0.0; var k = 0
        var darkMean = 0.0; var normalMean = 0.0
        val t0 = System.nanoTime()
        for (i in 0 until n) {
            val out = dev(i)
            if (i in 3..9) {
                rawP += psnr(frames[i].toYuv().y, truths[i]); devP += psnr(out.y, truths[i]); k++
                normalMean += mean(out.y)
            }
            if (i == 13) darkMean = mean(out.y)
        }
        val msPerFrame = (System.nanoTime() - t0) / 1e6 / n
        println("Live: revelação ${"%.0f".format(msPerFrame)} ms/quadro em ${W}x$H (inclui medições de PSNR)")
        rawP /= k; devP /= k; normalMean /= k
        println("Live: PSNR quadro cru ${"%.2f".format(rawP)} dB -> revelado ${"%.2f".format(devP)} dB")
        println("Live: brilho quadro escurecido ${"%.1f".format(darkMean)} vs normais ${"%.1f".format(normalMean)}")
        assertTrue("revelação deve reduzir ruído (>= 3 dB)", devP - rawP >= 3.0)
        assertTrue("brilho uniformizado", kotlin.math.abs(darkMean - normalMean) < normalMean * 0.08)
    }
}
