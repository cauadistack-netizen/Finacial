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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class StudioRenderTest {

    /** Todos os adesivos desenham sem erro e deixam algo visível. */
    @Test
    fun stickersDraw() {
        val n = 160
        val cols = 8
        val all = Stickers.ALL
        val sheet = Bitmap.createBitmap(cols * n, ((all.size + cols - 1) / cols) * n, Bitmap.Config.ARGB_8888)
        val cs = Canvas(sheet); cs.drawColor(Color.rgb(120, 110, 140))
        all.forEachIndexed { i, s ->
            val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            val c = Canvas(b); c.translate(n / 2f, n / 2f); c.scale(n * 0.9f, n * 0.9f)
            s.draw(c, 0.7f)
            val px = IntArray(n * n); b.getPixels(px, 0, n, 0, 0, n, n)
            val vis = px.count { Color.alpha(it) > 20 }
            assertTrue("${s.name} vazio", vis > n * n / 50)
            cs.drawBitmap(b, (i % cols) * n.toFloat(), (i / cols) * n.toFloat(), null)
        }
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        if (dir.isDirectory) File(dir, "stickers_sheet.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("adesivos: ${all.size} em ${Stickers.PACKS.size} coleções")
    }

    @Test
    fun parallaxFrames() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        for (base in listOf("13aeeaa8", "b76ced5d")) {
            val f = File(dir, "$base.in.png"); if (!f.exists()) continue
            val bb = ByteBuffer.wrap(File(dir, "$base.person.bin").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            val mw = bb.int; val mh = bb.int
            val m = FloatArray(mw * mh) { bb.float }
            val photo = BitmapFactory.decodeFile(f.absolutePath).copy(Bitmap.Config.ARGB_8888, false)
            val t0 = System.currentTimeMillis()
            val sc = Scene3D(photo, { x, y -> m[(y * mh).toInt().coerceIn(0, mh - 1) * mw + (x * mw).toInt().coerceIn(0, mw - 1)] })
            println("$base cena 3D: ${System.currentTimeMillis() - t0} ms, pessoa=${sc.personLayer != null} centro=(${sc.pcx}, ${sc.pcy})")
            File(dir, "$base.studio_plate.png").outputStream().use { sc.plate.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val r = StudioRenderer().apply { scene = sc; use3D = true; motion = Scene3D.Motion.ORBIT; amount = 1.4f; look = Looks.ALL.first { it.name == "Y2K digicam" } }
            fun st(name: String) = Stickers.ALL.first { it.name == name }
            r.stickers += Placed(st("Estrela cromada"), sc.pcx - sc.pw * 0.6f, sc.pcy - sc.ph * 0.25f, mode = Placed.Mode.ORBIT)
            r.stickers += Placed(st("Borboleta"), sc.pcx + sc.pw * 0.65f, sc.pcy - sc.ph * 0.1f, mode = Placed.Mode.PASS)
            r.stickers += Placed(st("Coração cromado"), sc.pcx + sc.pw * 0.5f, sc.pcy + sc.ph * 0.25f, size = 0.18f, mode = Placed.Mode.BACK)
            r.stickers += Placed(st("babe"), 0.25f, 0.12f, size = 0.3f, mode = Placed.Mode.FRONT)
            val W = 540; val H = (W / r.aspect).toInt()
            for ((k, t) in listOf(0f, 1f, 2f, 3f).withIndex()) {
                val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
                r.draw(Canvas(out), W.toFloat(), H.toFloat(), t)
                File(dir, "$base.studio_f$k.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            // filtros
            for (lk in Looks.ALL) {
                val r2 = StudioRenderer().apply { scene = sc; use3D = true; amount = 0f; look = lk }
                val out = Bitmap.createBitmap(360, (360 / r2.aspect).toInt(), Bitmap.Config.ARGB_8888)
                r2.draw(Canvas(out), out.width.toFloat(), out.height.toFloat(), 0.5f)
                File(dir, "$base.look_${lk.name.replace(' ', '_')}.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }

    /** Diva no parallax: quadros de uma frase de 8 batidas (para montar GIF de conferência). */
    @Test
    fun divaFrames() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        val base = "13aeeaa8"
        val bb = ByteBuffer.wrap(File(dir, "$base.person.bin").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val mw = bb.int; val mh = bb.int
        val m = FloatArray(mw * mh) { bb.float }
        val photo = BitmapFactory.decodeFile(File(dir, "$base.in.png").absolutePath).copy(Bitmap.Config.ARGB_8888, false)
        val sc = Scene3D(photo, { x, y -> m[(y * mh).toInt().coerceIn(0, mh - 1) * mw + (x * mw).toInt().coerceIn(0, mw - 1)] })
        val r = StudioRenderer().apply {
            scene = sc; use3D = true; motion = Scene3D.Motion.ORBIT; amount = 1.2f; partyPhoto = true; lag = PartyFx.Lag.DIVA; music = MusicSync(128f); effects.addAll(listOf(PartyFx.Fx.AURA, PartyFx.Fx.SPARKLE, PartyFx.Fx.FACE_ZOOM, PartyFx.Fx.FLASH))
            look = Looks.ALL.first { it.name == "Rosé" }
        }
        fun st(name: String) = Stickers.ALL.first { it.name == name }
        r.stickers += Placed(st("Estrela cromada"), sc.pcx - sc.pw * 0.6f, sc.pcy - sc.ph * 0.3f, mode = Placed.Mode.ORBIT)
        r.stickers += Placed(st("Borboleta"), sc.pcx + sc.pw * 0.6f, sc.pcy - sc.ph * 0.15f, mode = Placed.Mode.PASS)
        val out = File(dir, "diva"); out.mkdirs()
        val W = 300; val H = (W / r.aspect).toInt()
        val fps = 20; val n = (8 * 60f / 128f * fps).toInt()
        for (i in 0 until n) {
            val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
            r.draw(Canvas(b), W.toFloat(), H.toFloat(), i / fps.toFloat())
            File(out, "f%03d.png".format(i)).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        println("diva: $n quadros")
    }

    @Test
    fun lagFrames() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        val base = "b76ced5d"
        val bb = ByteBuffer.wrap(File(dir, "$base.person.bin").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val mw = bb.int; val mh = bb.int
        val m = FloatArray(mw * mh) { bb.float }
        val photo = BitmapFactory.decodeFile(File(dir, "$base.in.png").absolutePath).copy(Bitmap.Config.ARGB_8888, false)
        val sc = Scene3D(photo, { x, y -> m[(y * mh).toInt().coerceIn(0, mh - 1) * mw + (x * mw).toInt().coerceIn(0, mw - 1)] })
        val r = StudioRenderer().apply { scene = sc; use3D = true; motion = Scene3D.Motion.SWING; amount = 1.2f; partyPhoto = true; lag = PartyFx.Lag.GAME
            effects.add(PartyFx.Fx.HUD) }
        val out = File(dir, "lag"); out.deleteRecursively(); out.mkdirs()
        val W = 270; val H = (W / r.aspect).toInt()
        for (i in 0 until 120) {
            val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
            r.draw(Canvas(b), W.toFloat(), H.toFloat(), i / 20f)
            File(out, "f%03d.png".format(i)).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** Travadas: com e sem música o tempo avança no geral (sem saltos absurdos) e o lag aparece. */
    @Test
    fun lagTimeline() {
        for (lag in PartyFx.Lag.entries) for (m in listOf(null, MusicSync(128f))) {
            val fr = (0 until 600).map { PartyFx.frame(lag, PartyFx.Fx.entries.toSet(), it / 30f, m, 1f) }
            val s = fr.map { it.layers.last().src }
            val lagging = fr.count { it.glitch > 0.3f }
            println("${lag.label} ${if (m == null) "livre" else "128bpm"}: fim=%.1fs travado=%d%%".format(s.last(), lagging * 100 / fr.size))
            assertTrue(lag.label, s.last() > 4f)
            assertTrue(lag.label, s.all { it > -3f && it < 40f })
        }
    }
}
