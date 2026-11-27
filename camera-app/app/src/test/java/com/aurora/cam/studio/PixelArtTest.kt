package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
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
class PixelArtTest {
    @Test
    fun filtrosEFigurinhas() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        Stickers3D.init(RuntimeEnvironment.getApplication())
        val photo = Bitmap.createScaledBitmap(BitmapFactory.decodeFile(File(dir, "13aeeaa8.in.png").absolutePath), 540, 720, true)
        val looks = Looks.ALL.filter { it.category == "Pixel" }
        val W = 360; val H = 480
        val out = Bitmap.createBitmap(W * 4, H * 3, Bitmap.Config.ARGB_8888); val c = Canvas(out)
        for ((i, lk) in looks.withIndex()) {
            val r = StudioRenderer().apply { flat = photo; look = lk; lookStrength = 1f }
            if (i == 3) r.stickers += Placed(PixelArt.STICKERS[5], 0.25f, 0.2f, size = 0.22f, mode = Placed.Mode.FRONT)
            c.save(); c.translate((i % 4) * W.toFloat(), (i / 4) * H.toFloat()); c.clipRect(0, 0, W, H)
            r.draw(c, W.toFloat(), H.toFloat(), if (lk.name == "cute.exe") 2.6f else 1.1f)
            c.restore()
        }
        File(dir, "pixel_looks.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // figurinhas pixel
        val st = PixelArt.STICKERS
        val S = 120; val cols = 9
        val sb = Bitmap.createBitmap(cols * S, ((st.size + cols - 1) / cols) * S, Bitmap.Config.ARGB_8888); val sc = Canvas(sb); sc.drawColor(Color.rgb(46, 22, 70))
        for ((i, s) in st.withIndex()) { sc.save(); sc.translate((i % cols) * S + S / 2f, (i / cols) * S + S / 2f); sc.scale(S * 0.8f, S * 0.8f); s.draw(sc, 0.5f); sc.restore() }
        File(dir, "pixel_stickers.png").outputStream().use { sb.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
