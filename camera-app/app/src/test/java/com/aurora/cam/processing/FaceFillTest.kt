package com.aurora.cam.processing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Rosto contra a luz: a "luz no rosto" clareia o rosto sem mexer no céu. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class FaceFillTest {
    @Test
    fun clareiaRostoContraLuz() {
        val dir = File(System.getProperty("aurora.backlit") ?: "")
        assumeTrue(dir.isDirectory)
        val src = BitmapFactory.decodeFile(File(dir, "in.jpg").absolutePath)
        val w = src.width / 2 * 2; val h = src.height / 2 * 2
        val px = IntArray(w * h); src.getPixels(px, 0, w, 0, 0, w, h)
        fun img(): MergedImage {
            val y = FloatArray(w * h); val u = FloatArray(w * h / 4); val v = FloatArray(w * h / 4)
            for (i in px.indices) { val p = px[i]; y[i] = (((p shr 16) and 255) * 0.299f + ((p shr 8) and 255) * 0.587f + (p and 255) * 0.114f) / 255f }
            for (by in 0 until h / 2) for (bx in 0 until w / 2) {
                val p = px[by * 2 * w + bx * 2]; val r = ((p shr 16) and 255) / 255f; val g = ((p shr 8) and 255) / 255f; val b = (p and 255) / 255f
                u[by * (w / 2) + bx] = -0.1687f * r - 0.3313f * g + 0.5f * b; v[by * (w / 2) + bx] = 0.5f * r - 0.4187f * g - 0.0813f * b
            }
            return MergedImage(w, h, y, u, v, 8, 0.01f)
        }
        val face = floatArrayOf(0.57f, 0.47f, 0.2f, 0.2f)
        val base = FinishParams()
        var faceMean = DoubleArray(2); var skyMean = DoubleArray(2)
        for ((k, p) in listOf(base, base.copy(face = face)).withIndex()) {
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Finisher.render(img(), p) { y0, rows, pix -> out.setPixels(pix, 0, w, 0, y0, w, rows) }
            File(dir, "out$k.jpg").outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            fun mean(x0: Float, y0: Float, x1: Float, y1: Float): Double {
                var s = 0.0; var n = 0
                for (yy in (y0 * h).toInt() until (y1 * h).toInt() step 4) for (xx in (x0 * w).toInt() until (x1 * w).toInt() step 4) {
                    val c = out.getPixel(xx, yy); s += ((c shr 16) and 255) * 0.3 + ((c shr 8) and 255) * 0.59 + (c and 255) * 0.11; n++ }
                return s / n
            }
            faceMean[k] = mean(0.45f, 0.4f, 0.7f, 0.6f); skyMean[k] = mean(0.7f, 0.02f, 0.98f, 0.2f)
        }
        println("rosto: %.0f -> %.0f   teto/céu: %.0f -> %.0f".format(faceMean[0], faceMean[1], skyMean[0], skyMean[1]))
        assertTrue(faceMean[1] > faceMean[0] * 1.3)   // contido de propósito: só pele, sem auréola
        assertTrue(kotlin.math.abs(skyMean[1] - skyMean[0]) < 8)
    }

    /** Rosto já "ok" mas meio escuro (fotos do dia a dia): sobe para perto de sRGB 135-145, fundo quase igual. */
    @Test
    fun rostoMeioEscuroFicaBemExposto() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        val cat = File(dir, "../../parts/0f6bcec4.cat.png")
        assumeTrue(cat.exists())
        val src = BitmapFactory.decodeFile(File(dir, "0f6bcec4.in.png").absolutePath)
        val w = src.width / 2 * 2; val h = src.height / 2 * 2
        val px = IntArray(w * h); src.getPixels(px, 0, w, 0, 0, w, h)
        val cb = Bitmap.createScaledBitmap(BitmapFactory.decodeFile(cat.absolutePath), w, h, false)
        val cp = IntArray(w * h); cb.getPixels(cp, 0, w, 0, 0, w, h)
        var x0 = w; var x1 = 0; var y0 = h; var y1 = 0
        for (i in cp.indices) if ((cp[i] and 255) == 3) { val x = i % w; val y = i / w; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
        val face = floatArrayOf((x0 + x1) / 2f / w, (y0 + y1) / 2f / h, (x1 - x0).toFloat() / w, (y1 - y0).toFloat() / h)
        fun img(): MergedImage {
            val y = FloatArray(w * h); val u = FloatArray(w * h / 4); val v = FloatArray(w * h / 4)
            for (i in px.indices) { val p = px[i]; y[i] = (((p shr 16) and 255) * 0.299f + ((p shr 8) and 255) * 0.587f + (p and 255) * 0.114f) / 255f }
            for (by in 0 until h / 2) for (bx in 0 until w / 2) {
                val p = px[by * 2 * w + bx * 2]; val r = ((p shr 16) and 255) / 255f; val g = ((p shr 8) and 255) / 255f; val b = (p and 255) / 255f
                u[by * (w / 2) + bx] = -0.1687f * r - 0.3313f * g + 0.5f * b; v[by * (w / 2) + bx] = 0.5f * r - 0.4187f * g - 0.0813f * b
            }
            return MergedImage(w, h, y, u, v, 8, 0.01f)
        }
        val fm = DoubleArray(2); val bm = DoubleArray(2)
        for ((k, p) in listOf(FinishParams(), FinishParams(face = face)).withIndex()) {
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Finisher.render(img(), p) { yy, rows, pix -> out.setPixels(pix, 0, w, 0, yy, w, rows) }
            File(dir, "facefill_$k.jpg").outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            var sf = 0.0; var nf = 0; var sb = 0.0; var nb = 0
            for (i in cp.indices step 7) { val c = out.getPixel(i % w, i / w); val l = ((c shr 16) and 255) * 0.299 + ((c shr 8) and 255) * 0.587 + (c and 255) * 0.114
                if ((cp[i] and 255) == 3) { sf += l; nf++ } else if ((cp[i] and 255) == 0) { sb += l; nb++ } }
            fm[k] = sf / nf; bm[k] = sb / nb
        }
        println("rosto do dia a dia: %.0f -> %.0f   fundo: %.0f -> %.0f".format(fm[0], fm[1], bm[0], bm[1]))
        assertTrue(fm[1] > fm[0] + 12 && fm[1] < 160 && kotlin.math.abs(bm[1] - bm[0]) < 6)
    }
}
