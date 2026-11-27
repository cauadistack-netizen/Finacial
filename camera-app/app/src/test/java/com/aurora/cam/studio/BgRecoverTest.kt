package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/**
 * Cena montada com as suas fotos: um cenário real (prédio/palmeiras) e você recortado na frente.
 * A "tremedeira" mexe o celular: o cenário anda pouco e você anda mais (parallax). Sabemos o fundo
 * verdadeiro atrás de você, então medimos o quanto dele volta de verdade.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class BgRecoverTest {
    @Test
    fun fundoDaTremedeira() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory && File(dir, "../../parts/b552abcb.cat.png").exists())
        val W = 600; val H = 800; val M = 60
        val src = BitmapFactory.decodeFile(File(dir, "13aeeaa8.in.png").absolutePath)
        val bg = Bitmap.createBitmap(src, 700, 0, 650, 867).let { Bitmap.createScaledBitmap(it, W + 2 * M, H + 2 * M, true) }
        val me = BitmapFactory.decodeFile(File(dir, "b552abcb.in.png").absolutePath).let { Bitmap.createScaledBitmap(it, W, H, true) }
        val cat = Bitmap.createScaledBitmap(BitmapFactory.decodeFile(File(dir, "../../parts/b552abcb.cat.png").absolutePath), W, H, false)
        val cp = IntArray(W * H); cat.getPixels(cp, 0, W, 0, 0, W, H)
        val pm = FloatArray(W * H) { if ((cp[it] and 255) != 0) 1f else 0f }
        val person = Parts.cutout(me, Parts.maskBitmap(pm, W, H))
        fun frame(bx: Float, by: Float, px: Float, py: Float): Pair<Bitmap, FloatArray> {
            val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); val c = Canvas(b)
            c.drawBitmap(bg, -M + bx, -M + by, Paint(Paint.FILTER_BITMAP_FLAG))
            c.drawBitmap(person, px, py, Paint(Paint.FILTER_BITMAP_FLAG))
            val m = FloatArray(W * H); val ix = px.toInt(); val iy = py.toInt()
            for (y in 0 until H) for (x in 0 until W) { val sx = x - ix; val sy = y - iy; if (sx in 0 until W && sy in 0 until H) m[y * W + x] = pm[sy * W + sx] }
            return b to m
        }
        val (key, keyMask) = frame(0f, 0f, 0f, 0f)
        val truth = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(bg, -M.toFloat(), -M.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG)) }
        // tremedeira: fundo anda 2..7 px, você anda ~6x mais (está bem mais perto)
        val rnd = java.util.Random(5)
        val shakes = (0 until 10).map { val bx = (rnd.nextFloat() - 0.5f) * 14f; val by = (rnd.nextFloat() - 0.5f) * 10f; frame(bx, by, bx * 6f, by * 6f) }
        val masks = shakes.associate { System.identityHashCode(it.first) to it.second }
        val t0 = System.currentTimeMillis()
        val res = BgRecover.recover(key, keyMask, W, H, shakes.map { it.first }, { b, w, h ->
            val m = masks[System.identityHashCode(b)]!!; FloatArray(w * h) { i -> m[(i / w) * H / h * W + (i % w) * W / w] } })!!
        // erro no fundo recuperado contra o fundo verdadeiro
        val tp = IntArray(res.w * res.h); Bitmap.createScaledBitmap(truth, res.w, res.h, true).getPixels(tp, 0, res.w, 0, 0, res.w, res.h)
        var e = 0.0; var n = 0
        val hole = FloatArray(res.w * res.h) { keyMask[(it / res.w) * H / res.h * W + (it % res.w) * W / res.w] }
        for (i in tp.indices) if (hole[i] > 0.5f && res.known[i] >= 0.5f) {
            val a = res.px[i]; val b = tp[i]
            e += (abs(((a shr 16) and 255) - ((b shr 16) and 255)) + abs(((a shr 8) and 255) - ((b shr 8) and 255)) + abs((a and 255) - (b and 255))) / 3.0; n++
        }
        println("tremedeira: ${res.used}/10 quadros, ${"%.0f".format(res.coverage * 100)}% do fundo escondido recuperado de verdade, erro ${"%.1f".format(e / n)}/255, ${System.currentTimeMillis() - t0} ms")
        // a faixa que o 3D realmente abre: até ~4% da largura em volta do seu contorno
        val outsideHole = FloatArray(res.w * res.h) { if (hole[it] > 0.5f) 0f else 1f }
        val near = com.aurora.cam.beauty.PortraitEngine.box(outsideHole, res.w, res.h, (res.w * 0.04f).toInt())
        var bandN = 0; var bandGot = 0
        for (i in near.indices) if (hole[i] > 0.5f && near[i] > 0.01f) { bandN++; if (res.known[i] >= 0.5f) bandGot++ }
        println("faixa que o 3D abre: ${"%.0f".format(100f * bandGot / bandN)}% com fundo de verdade")
        assertTrue(bandGot.toFloat() / bandN > 0.5f && e / n < 12)
        // comparação dos fundos do 3D: só IA x tremedeira + IA x verdade
        val fn: (Float, Float) -> Float = { x, y -> keyMask[(y * H).toInt().coerceIn(0, H - 1) * W + (x * W).toInt().coerceIn(0, W - 1)] }
        val a = Scene3D(key, fn).plate; val b = Scene3D(key, fn, res).plate
        println("3D com fundo real: ${"%.0f".format(Scene3D(key, fn, res).realBg * 100)}% do buraco")
        val out = Bitmap.createBitmap(W * 3, H, Bitmap.Config.ARGB_8888); val c = Canvas(out)
        for ((k, bm) in listOf(a, b, truth).withIndex()) c.drawBitmap(bm, null, Rect(k * W, 0, k * W + W, H), Paint(Paint.FILTER_BITMAP_FLAG))
        File(dir, "bg_recover.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Como uma Live de verdade: vídeo 16:9 mais aberto/fechado que a foto 4:3, outra exposição. */
    @Test
    fun fundoDaLiveComEnquadramentoDiferente() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory && File(dir, "../../parts/b552abcb.cat.png").exists())
        val W = 600; val H = 800; val M = 160
        val src = BitmapFactory.decodeFile(File(dir, "13aeeaa8.in.png").absolutePath)
        val bg = Bitmap.createBitmap(src, 700, 0, 650, 867).let { Bitmap.createScaledBitmap(it, W + 2 * M, H + 2 * M, true) }
        val me = BitmapFactory.decodeFile(File(dir, "b552abcb.in.png").absolutePath).let { Bitmap.createScaledBitmap(it, W, H, true) }
        val cat = Bitmap.createScaledBitmap(BitmapFactory.decodeFile(File(dir, "../../parts/b552abcb.cat.png").absolutePath), W, H, false)
        val cp = IntArray(W * H); cat.getPixels(cp, 0, W, 0, 0, W, H)
        val pm = FloatArray(W * H) { if ((cp[it] and 255) != 0) 1f else 0f }
        val person = Parts.cutout(me, Parts.maskBitmap(pm, W, H))
        // foto
        val key = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { val c = Canvas(it); c.drawBitmap(bg, -M.toFloat(), -M.toFloat(), null); c.drawBitmap(person, 0f, 0f, null) }
        // quadros "da Live": 16:9 em pé (540x960), a cena um pouco menor (zoom 0,92), mais escuros, tremendo
        val rnd = java.util.Random(9)
        val fw = 540; val fhh = 960; val z = 0.92f * fw / W
        val frames = ArrayList<Bitmap>(); val masks = HashMap<Int, FloatArray>()
        repeat(10) {
            val bx = (rnd.nextFloat() - 0.5f) * 16f; val by = (rnd.nextFloat() - 0.5f) * 12f
            val f = Bitmap.createBitmap(fw, fhh, Bitmap.Config.ARGB_8888); val c = Canvas(f)
            c.translate(fw / 2f, fhh / 2f); c.scale(z, z); c.translate(-W / 2f, -H / 2f)
            c.drawBitmap(bg, -M + bx, -M + by, Paint(Paint.FILTER_BITMAP_FLAG)); c.drawBitmap(person, bx * 6, by * 6, Paint(Paint.FILTER_BITMAP_FLAG))
            c.drawColor(android.graphics.Color.argb(50, 0, 0, 0))   // exposição diferente
            frames += f
            // máscara da pessoa no quadro (como a IA daria)
            val m = FloatArray(fw * fhh)
            for (yy in 0 until fhh) for (xx in 0 until fw) { val sx = ((xx - fw / 2f) / z + W / 2f - bx * 6).toInt(); val sy = ((yy - fhh / 2f) / z + H / 2f - by * 6).toInt()
                if (sx in 0 until W && sy in 0 until H) m[yy * fw + xx] = pm[sy * W + sx] }
            masks[System.identityHashCode(f)] = m
        }
        val res = BgRecover.recover(key, pm, W, H, frames, { b, w, h -> val m = masks[System.identityHashCode(b)]!!
            FloatArray(w * h) { i -> m[((i / w) * b.height / h) * b.width + (i % w) * b.width / w] } })
        println("live 16:9 com zoom: ${res?.used ?: 0}/10 quadros alinhados, ${"%.0f".format((res?.coverage ?: 0f) * 100)}% do fundo escondido")
        assertTrue(res != null && res.used >= 7)
    }
}
