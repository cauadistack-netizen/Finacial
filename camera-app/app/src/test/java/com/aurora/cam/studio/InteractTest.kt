package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import org.junit.Assert.assertTrue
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
class InteractTest {
    /** Mão sintética: pulso em (x, y), tamanho s, pinça fechada ou aberta. */
    private fun hand(x: Float, y: Float, s: Float, pinch: Boolean): FloatArray {
        val h = FloatArray(42)
        fun p(i: Int, dx: Float, dy: Float) { h[i * 2] = x + dx * s; h[i * 2 + 1] = y + dy * s }
        p(0, 0f, 0f)
        for (i in 1..4) p(i, -0.3f * i, -0.25f * i)                    // polegar
        for (f in 0 until 4) for (j in 0 until 4) p(5 + f * 4 + j, -0.25f + f * 0.17f, -0.9f - 0.3f * j) // dedos
        p(9, 0f, -1f)
        if (pinch) { h[8] = h[16] + 0.01f; h[9] = h[17] + 0.01f } else { h[8] = x - 1.2f * s; h[9] = y - 0.5f * s }
        return h
    }

    private fun track(frames: List<List<FloatArray>>) = Track(30f, frames.map { Parts.Analysis(4, 4, ByteArray(16), null, it) }.toTypedArray())

    @Test
    fun pegarArrastarEJogar() {
        // 10 quadros parada, pinça pega o texto e sobe para a direita em 12 quadros, solta e ele voa
        val frames = ArrayList<List<FloatArray>>()
        for (i in 0 until 10) frames += listOf(hand(0.35f, 0.75f, 0.08f, false))
        for (i in 0 until 12) frames += listOf(hand(0.35f + 0.02f * i, 0.75f - 0.025f * i, 0.08f, true))
        for (i in 0 until 50) frames += listOf(hand(0.6f, 0.5f, 0.08f, false))
        val tr = track(frames)
        val start = hand(0.35f, 0.75f, 0.08f, true)
        val s = Placed(Stickers.ALL[0], (start[8] + start[16]) / 2, (start[9] + start[17]) / 2, size = 0.3f).apply { attach = Interact.Attach.GRAB }
        val p = Interact.path(tr, s, 9f / 16f)
        println("pega: x ${"%.2f".format(p.x[9])}->${"%.2f".format(p.x[21])}, solta e voa: y ${(22 until 72 step 7).joinToString { "%.2f".format(p.y[it]) }}")
        assertTrue("parada antes", p.x[9] == s.x && !p.held[9])
        assertTrue("segue a pinça", p.held[15] && p.x[21] > s.x + 0.15f && p.y[21] < s.y - 0.2f)
        assertTrue("voa para a direita depois de soltar", !p.held[23] && p.x[30] > p.x[21])
        assertTrue("cai com a gravidade e para no chão", p.y[71] > p.y[25] && p.y[71] <= 1f)
    }

    @Test
    fun duasMaosAumentam() {
        val frames = ArrayList<List<FloatArray>>()
        for (i in 0 until 20) frames += listOf(hand(0.4f, 0.6f, 0.08f, true), hand(0.6f + 0.01f * i, 0.6f, 0.08f, true))
        val tr = track(frames)
        val a = hand(0.4f, 0.6f, 0.08f, true)
        val s = Placed(Stickers.ALL[0], (a[8] + a[16]) / 2, (a[9] + a[17]) / 2, size = 0.25f).apply { attach = Interact.Attach.GRAB }
        val p = Interact.path(tr, s, 9f / 16f)
        println("duas mãos: tamanho ${"%.2f".format(p.size[1])} -> ${"%.2f".format(p.size[19])}")
        assertTrue(p.size[19] > p.size[1] * 1.4f)
    }

    @Test
    fun presaAoRosto() {
        // rosto andando para a direita: a figurinha vai junto, no mesmo lugar relativo
        val frames = (0 until 20).map { i ->
            val cat = ByteArray(40 * 40); for (y in 10 until 22) for (x in 8 + i until 18 + i) cat[y * 40 + x] = 3
            Parts.Analysis(40, 40, cat, null, emptyList())
        }
        val tr = Track(30f, frames.toTypedArray())
        val s = Placed(Stickers.ALL[0], 0.32f, 0.18f, size = 0.12f).apply { attach = Interact.Attach.FACE }
        Interact.bind(tr, s, 0f, 1f)
        val p = Interact.path(tr, s, 1f)
        println("rosto: x ${"%.3f".format(p.x[0])} -> ${"%.3f".format(p.x[19])}")
        assertTrue(kotlin.math.abs((p.x[19] - p.x[0]) - 19f / 40f) < 0.06f)
    }

    @Test
    fun gifPegarEJogar() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        org.junit.Assume.assumeTrue(dir.isDirectory)
        Stickers3D.init(RuntimeEnvironment.getApplication())
        val frames = ArrayList<List<FloatArray>>()
        for (i in 0 until 8) frames += listOf(hand(0.3f, 0.82f, 0.09f, false))
        for (i in 0 until 14) frames += listOf(hand(0.3f + 0.012f * i, 0.82f - 0.03f * i, 0.09f, true))
        for (i in 0 until 40) frames += listOf(hand(0.47f, 0.4f, 0.09f, false))
        val tr = track(frames)
        val bg = Bitmap.createScaledBitmap(BitmapFactory.decodeFile(File(dir, "0f6bcec4.in.png").absolutePath), 405, 540, true)
        val st = hand(0.3f, 0.82f, 0.09f, true)
        val s = Placed(Stickers3D.text(Stickers3D.TextSpec("pega ✦", 2, 3, Color.WHITE)), (st[8] + st[16]) / 2, (st[9] + st[17]) / 2 - 0.02f, size = 0.4f).apply { attach = Interact.Attach.GRAB }
        val r = StudioRenderer().apply { flat = bg; this.track = tr; stickers += s }
        // o renderer usa o tempo do vídeo: simula com a "foto" como fundo e o índice do quadro pelo tempo
        val p = Interact.path(tr, s, 405f / 540f)
        val out = File(dir, "grab"); out.mkdirs()
        for (i in 0 until frames.size step 2) {
            val b = bg.copy(Bitmap.Config.ARGB_8888, true); val c = Canvas(b)
            val keep = floatArrayOf(s.x, s.y, s.size, s.rot)
            s.attach = Interact.Attach.NONE; s.x = p.x[i]; s.y = p.y[i]; s.size = p.size[i]; s.rot = p.rot[i]
            r.draw(c, 405f, 540f, i / 30f)
            s.attach = Interact.Attach.GRAB; s.x = keep[0]; s.y = keep[1]; s.size = keep[2]; s.rot = keep[3]
            val h = frames[i][0]
            val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (p.held[i]) Color.rgb(255, 79, 184) else Color.rgb(143, 216, 255) }
            for (k in 0 until 21) c.drawCircle(h[k * 2] * 405, h[k * 2 + 1] * 540, 5f, dot)
            File(out, "f%03d.png".format(i)).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun letrasAnimadas() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        org.junit.Assume.assumeTrue(dir.isDirectory)
        Stickers3D.init(RuntimeEnvironment.getApplication())
        val out = Bitmap.createBitmap(1200, 1000, Bitmap.Config.ARGB_8888); val c = Canvas(out); c.drawColor(Color.rgb(18, 7, 31))
        val anims = listOf(1, 4, 6, 3)
        val times = listOf(0.15f, 0.4f, 0.8f, 2.0f)
        for ((row, a) in anims.withIndex()) {
            val st = Stickers3D.text(Stickers3D.TextSpec("photo dump", 2, if (a == 4) 2 else 4, Color.rgb(255, 79, 184), a))
            for ((col, t) in times.withIndex()) { c.save(); c.translate(150f + col * 300f, 125f + row * 250f); c.scale(270f, 270f); st.draw(c, if (a == 6) t + 1.6f else t); c.restore() }
        }
        File(dir, "letras.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun linhaDoTempo() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        org.junit.Assume.assumeTrue(dir.isDirectory)
        val ctx = RuntimeEnvironment.getApplication()
        Stickers3D.init(ctx)
        val r = StudioRenderer().apply { flat = BitmapFactory.decodeFile(File(dir, "0f6bcec4.in.png").absolutePath); exportOverride = 15f }
        r.stickers += Placed(Stickers3D.text(Stickers3D.TextSpec("photo dump", 2, 4, Color.WHITE, 1)), 0.5f, 0.2f).apply { tOut = 6f }
        r.stickers += Placed(Stickers3D.ALL[3], 0.3f, 0.5f).apply { tIn = 4f; tOut = 11f; thrown = true }
        r.stickers += Placed(Stickers3D.ALL[10], 0.7f, 0.5f).apply { tIn = 8f }
        r.selected = r.stickers[1]
        val sv = StudioView(ctx, r); sv.pauseAt(5f)
        val tl = TimelineView(ctx, r, sv).apply { musicLabel = "Sua música · 128 BPM" }
        tl.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        tl.layout(0, 0, 1080, tl.measuredHeight)
        val b = Bitmap.createBitmap(1080, tl.measuredHeight, Bitmap.Config.ARGB_8888); val c = Canvas(b); c.drawColor(Color.rgb(18, 7, 31)); tl.draw(c)
        File(dir, "timeline.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(tl.measuredHeight > 100)
    }
}
