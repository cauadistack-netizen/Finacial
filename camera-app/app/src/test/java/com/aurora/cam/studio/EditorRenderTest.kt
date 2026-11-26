package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertTrue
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
class EditorRenderTest {
    @Test
    fun fotoEditadaComFigurinhasETexto() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        Stickers3D.init(RuntimeEnvironment.getApplication())
        assertTrue("figurinhas 3D", Stickers3D.ALL.size >= 85)
        val photo = BitmapFactory.decodeFile(File(dir, "b76ced5d.in.png").absolutePath).copy(Bitmap.Config.ARGB_8888, false)
        // ajustes estilo "editorial quente"
        val adj = Adjust(exposure = 12, contrast = 10, highlights = -30, shadows = 35, warmth = 18, vibrance = 25, fade = 10, sharpness = 25, vignette = 20, grain = 15)
        val t0 = System.currentTimeMillis()
        val base = adj.apply(photo)
        println("ajustes: ${System.currentTimeMillis() - t0} ms em ${photo.width}x${photo.height}")
        val r = StudioRenderer().apply { flat = base; look = Looks.ALL.first { it.name == "Golden hour" }; lookStrength = 0.6f; this.adjust = adj }
        fun st(id: String) = Stickers3D.ALL.first { it.id == "3d:$id" }
        r.stickers += Placed(st("sparkles"), 0.18f, 0.16f, size = 0.2f, mode = Placed.Mode.FRONT)
        r.stickers += Placed(st("cherry_blossom"), 0.84f, 0.12f, size = 0.22f, mode = Placed.Mode.FRONT)
        r.stickers += Placed(st("pink_heart"), 0.86f, 0.62f, size = 0.14f, mode = Placed.Mode.FRONT)
        r.stickers += Placed(st("butterfly"), 0.12f, 0.58f, size = 0.16f, mode = Placed.Mode.FRONT)
        r.stickers += Placed(Stickers3D.text(Stickers3D.TextSpec("golden hour", 0, 4, Color.WHITE)), 0.5f, 0.86f, size = 0.7f, mode = Placed.Mode.FRONT)
        r.stickers += Placed(Stickers3D.text(Stickers3D.TextSpec("NOV · 26", 3, 0, Color.WHITE)), 0.5f, 0.93f, size = 0.32f, mode = Placed.Mode.FRONT)
        val out = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        r.draw(Canvas(out), base.width.toFloat(), base.height.toFloat(), 0.6f)
        Looks.softwareGlow(out, Looks.scaled(r.look, r.lookStrength))
        File(dir, "editor_final.jpg").outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        // folha de estilos de texto
        val sheet = Bitmap.createBitmap(1200, 1400, Bitmap.Config.ARGB_8888); val c = Canvas(sheet); c.drawColor(Color.rgb(60, 45, 70))
        var k = 0
        for (f in Stickers3D.FONTS.indices) for (s in Stickers3D.STYLES.indices.filter { it == f % 5 || it == (f + 2) % 5 }) {
            val sp = Stickers3D.text(Stickers3D.TextSpec(if (f == 3) "AESTHETIC" else "babe ♡", f, s, Stickers3D.COLORS[(f + s) % 6]))
            c.save(); c.translate(300f + (k % 2) * 600f, 100f + (k / 2) * 190f); c.scale(520f, 520f); sp.draw(c, 0.3f); c.restore(); k++
        }
        File(dir, "editor_text.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
