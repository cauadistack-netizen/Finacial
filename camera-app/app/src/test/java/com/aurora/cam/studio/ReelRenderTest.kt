package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ReelRenderTest {
    @Test
    fun transicoesEGif() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        Stickers3D.init(RuntimeEnvironment.getApplication())
        val photos = listOf("13aeeaa8", "b76ced5d", "b552abcb").map { BitmapFactory.decodeFile(File(dir, "$it.in.png").absolutePath) }
        val r = ReelRenderer().apply { photos.forEachIndexed { i, b -> clips += ReelClip(android.net.Uri.EMPTY, b, null, i) }; clipLen = 2f; transDur = 0.6f
            look = Looks.ALL.first { it.name == "Filme quente 400" }; lookStrength = 0.7f }
        val W = 180; val H = 320
        val ts = ReelRenderer.Trans.entries
        val sheet = Bitmap.createBitmap(6 * W, 2 * (H + 14), Bitmap.Config.ARGB_8888); val cs = Canvas(sheet); cs.drawColor(Color.WHITE)
        val tp = android.graphics.Paint().apply { textSize = 11f; color = Color.BLACK }
        ts.forEachIndexed { i, tr ->
            r.trans = tr
            val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
            r.draw(Canvas(b), W.toFloat(), H.toFloat(), 2f - 0.6f + 0.6f * 0.45f)   // no meio da transição
            cs.drawBitmap(b, (i % 6) * W.toFloat(), (i / 6) * (H + 14f) + 14f, null); cs.drawText(tr.label, (i % 6) * W + 3f, (i / 6) * (H + 14f) + 11f, tp)
        }
        File(dir, "reel_transitions.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // GIF: chicote + coração alternando
        val out = File(dir, "reel"); out.deleteRecursively(); out.mkdirs()
        for (i in 0 until 72) {
            r.trans = if ((i / 24) % 2 == 0) ReelRenderer.Trans.WHIP else ReelRenderer.Trans.HEART
            val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); r.draw(Canvas(b), W.toFloat(), H.toFloat(), i / 12f)
            File(out, "f%03d.png".format(i)).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun objetoRecortadoSeMexe() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        Stickers3D.init(RuntimeEnvironment.getApplication())
        val photo = BitmapFactory.decodeFile(File(dir, "13aeeaa8.in.png").absolutePath).copy(Bitmap.Config.ARGB_8888, false)
        val small = Bitmap.createScaledBitmap(photo, 540, 720, true)
        // "objeto" = a planta à direita (máscara elíptica)
        val tag = ObjectFx.Tag(android.graphics.RectF(0.66f, 0.52f, 0.98f, 0.78f), ObjectFx.Effect.SPARKLES, "Planta")
        val m = Bitmap.createBitmap(120, 100, Bitmap.Config.ARGB_8888); Canvas(m).drawOval(android.graphics.RectF(5f, 5f, 115f, 95f), android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK })
        tag.mask = m; tag.motion = ObjectFx.Motion.SPIN
        val t0 = System.currentTimeMillis(); ObjectFx.prepareMotion(small, tag); println("preparo do objeto: ${System.currentTimeMillis() - t0} ms")
        val r = StudioRenderer().apply { flat = small; objects += tag }
        for ((k, t) in listOf(0.5f, 1.5f).withIndex()) {
            val b = Bitmap.createBitmap(540, 720, Bitmap.Config.ARGB_8888); r.draw(Canvas(b), 540f, 720f, t)
            File(dir, "objmotion_$k.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
