package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.aurora.cam.ui.PixelIcons
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PixelIconsTest {
    @Test
    fun folha() {
        val dir = System.getProperty("aurora.beauty")?.takeIf { it.isNotBlank() }?.let { File(it) }
            ?: java.nio.file.Files.createTempDirectory("aurora-pixel-icons").toFile()
        check(dir.isDirectory || dir.mkdirs()) { "Não foi possível criar a pasta de testes" }
        val ks = PixelIcons.Kind.entries
        val cols = 8; val S = 96
        val out = Bitmap.createBitmap(cols * S, ((ks.size + cols - 1) / cols) * S, Bitmap.Config.ARGB_8888)
        val c = Canvas(out); c.drawColor(Color.rgb(46, 22, 70))
        for ((i, k) in ks.withIndex()) c.drawBitmap(PixelIcons.bitmap(k), null, Rect((i % cols) * S + 8, (i / cols) * S + 8, (i % cols) * S + 88, (i / cols) * S + 88), Paint())
        val preview = File(dir, "icons.png")
        preview.outputStream().use { check(out.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        org.junit.Assert.assertTrue("Prévia dos ícones deve conter dados", preview.length() > 0L)
        out.recycle()
    }
}
