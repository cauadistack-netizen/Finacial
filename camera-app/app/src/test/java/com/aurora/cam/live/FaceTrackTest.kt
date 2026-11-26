package com.aurora.cam.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import com.aurora.cam.video.VideoMotion
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs
import kotlin.random.Random

/** Rastreio do rosto quadro a quadro (recorte 64x64) em fotos reais deslocadas de quantidades conhecidas. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class FaceTrackTest {
    @Test
    fun rastreiaDeslocamento() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        val rnd = Random(3)
        var errSum = 0.0; var n = 0; var worst = 0.0
        for (f in dir.listFiles { x -> x.name.endsWith(".in.png") }!!) {
            val base = f.name.removeSuffix(".in.png")
            val lm = File(dir, "$base.lm.txt").readText().trim().split(" ").map { it.toFloat() }
            val img = BitmapFactory.decodeFile(f.absolutePath)
            val xs = (0 until lm.size / 3).map { lm[it * 3] * img.width }; val ys = (0 until lm.size / 3).map { lm[it * 3 + 1] * img.height }
            val cx = xs.average().toFloat(); val cy = ys.average().toFloat()
            val fw = (xs.max() - xs.min()).toFloat()
            val side = fw * 1.15f
            fun patch(ox: Float, oy: Float): ByteArray {
                // conteúdo deslocado de (ox, oy) px; recorte sempre no mesmo lugar (como no app)
                val b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                val c = Canvas(b)
                val m = Matrix().apply { postTranslate(-(cx - side / 2) + ox, -(cy - side / 2) + oy); postScale(64f / side, 64f / side) }
                c.drawBitmap(img, m, Paint(Paint.FILTER_BITMAP_FLAG))
                val px = IntArray(64 * 64); b.getPixels(px, 0, 64, 0, 0, 64, 64)
                return ByteArray(px.size) { val p = px[it]; ((((p shr 16) and 255) * 77 + ((p shr 8) and 255) * 150 + (p and 255) * 29) shr 8).toByte() }
            }
            val p0 = patch(0f, 0f)
            repeat(6) {
                val tx = rnd.nextDouble(-0.12, 0.12).toFloat() * fw; val ty = rnd.nextDouble(-0.12, 0.12).toFloat() * fw
                val d = VideoMotion.estimate(p0, patch(tx, ty), 64, 64)
                val ex = d[0] * side / 64 - tx; val ey = d[1] * side / 64 - ty
                val e = kotlin.math.hypot(ex, ey) / fw
                errSum += e; n++; worst = maxOf(worst, e.toDouble())
            }
        }
        println("rastreio: erro médio %.2f%% do rosto, pior %.2f%%".format(errSum / n * 100, worst * 100))
        assertTrue(errSum / n < 0.02)
    }
}
