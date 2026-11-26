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

    @Test
    fun filtrosEObjetos() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        Stickers3D.init(RuntimeEnvironment.getApplication())
        val photo = BitmapFactory.decodeFile(File(dir, "13aeeaa8.in.png").absolutePath).copy(Bitmap.Config.ARGB_8888, false)
        val tw = 180; val th = (tw * photo.height / photo.width.toFloat()).toInt()
        val small = Bitmap.createScaledBitmap(photo, tw, th, true)
        val looks = Looks.ALL
        val cols = 10; val rows = (looks.size + cols - 1) / cols
        val sheet = Bitmap.createBitmap(cols * tw, rows * (th + 16), Bitmap.Config.ARGB_8888); val cs = Canvas(sheet); cs.drawColor(Color.WHITE)
        val tp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = Color.BLACK }
        looks.forEachIndexed { i, lk ->
            val r = StudioRenderer().apply { flat = small; look = lk; lookStrength = 1f }
            val b = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
            r.draw(Canvas(b), tw.toFloat(), th.toFloat(), 1.3f)
            Looks.softwareGlow(b, lk)
            cs.drawBitmap(b, (i % cols) * tw.toFloat(), (i / cols) * (th + 16f) + 16f, null)
            cs.drawText(lk.name, (i % cols) * tw + 3f, (i / cols) * (th + 16f) + 12f, tp)
        }
        File(dir, "looks_all.jpg").outputStream().use { sheet.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        println("filtros: ${looks.size - 1}")
        // interações de objeto (retângulos marcados à mão na foto)
        val r = StudioRenderer().apply { flat = photo }
        r.objects += ObjectFx.Tag(android.graphics.RectF(0.02f, 0.62f, 0.3f, 0.82f), ObjectFx.Effect.STEAM, "Caneca")
        r.objects += ObjectFx.Tag(android.graphics.RectF(0.7f, 0.25f, 0.98f, 0.5f), ObjectFx.Effect.VIBRATE, "Caixinha")
        r.objects += ObjectFx.Tag(android.graphics.RectF(0.72f, 0.55f, 0.98f, 0.75f), ObjectFx.Effect.BUTTERFLIES, "Planta")
        r.objects += ObjectFx.Tag(android.graphics.RectF(0.05f, 0.25f, 0.28f, 0.45f), ObjectFx.Effect.SCREEN, "TV")
        val W = 540; val H = (W * photo.height / photo.width.toFloat()).toInt()
        for ((k, t) in listOf(0.3f, 1.1f).withIndex()) {
            val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); r.draw(Canvas(b), W.toFloat(), H.toFloat(), t)
            File(dir, "objects_$k.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun efeitoSegueSilhueta() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        Stickers3D.init(RuntimeEnvironment.getApplication())
        val photo = BitmapFactory.decodeFile(File(dir, "13aeeaa8.in.png").absolutePath).copy(Bitmap.Config.ARGB_8888, false)
        // "TV" inclinada: quadrilátero torto como silhueta
        fun quadMask(w: Int, h: Int): Pair<Bitmap, Bitmap> {
            val m = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(m)
            val path = android.graphics.Path().apply { moveTo(w * 0.1f, h * 0.25f); lineTo(w * 0.95f, 0f); lineTo(w * 0.85f, h * 0.8f); lineTo(0f, h * 1f); close() }
            c.drawPath(path, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK })
            val e = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(e).drawPath(path, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; style = android.graphics.Paint.Style.STROKE; strokeWidth = 4f })
            return m to e
        }
        val r = StudioRenderer().apply { flat = photo }
        val tv = ObjectFx.Tag(android.graphics.RectF(0.03f, 0.05f, 0.38f, 0.3f), ObjectFx.Effect.SCREEN, "TV").apply { val (m, e) = quadMask(200, 140); mask = m; edge = e }
        val nn = ObjectFx.Tag(android.graphics.RectF(0.62f, 0.05f, 0.97f, 0.3f), ObjectFx.Effect.NEON, "Quadro").apply { val (m, e) = quadMask(200, 140); mask = m; edge = e }
        val vb = ObjectFx.Tag(android.graphics.RectF(0.62f, 0.55f, 0.97f, 0.8f), ObjectFx.Effect.VIBRATE, "Caixinha").apply { val (m, e) = quadMask(200, 140); mask = m; edge = e }
        r.objects += listOf(tv, nn, vb)
        val W = 540; val H = (W * photo.height / photo.width.toFloat()).toInt()
        val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); r.draw(Canvas(b), W.toFloat(), H.toFloat(), 0.02f)
        File(dir, "objects_mask.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
