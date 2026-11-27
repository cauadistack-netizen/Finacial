package com.aurora.cam.studio

import android.graphics.BitmapFactory
import android.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Nosso leitor de GIF contra a referência (Pillow): mesmos quadros, transparência e tempos. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class GifTest {
    @Test
    fun igualAReferencia() {
        val dir = File(System.getProperty("aurora.beauty") ?: "", "../../gifs")
        assumeTrue(dir.isDirectory)
        for ((name, frames, delays) in listOf(Triple("star", 12, null), Triple("photo", 8, intArrayOf(40, 80, 120, 40, 40, 40, 200, 40)))) {
            val g = GifDecoder.decode(File(dir, "$name.gif").readBytes(), maxSide = 4096)!!
            assertTrue("$name quadros ${g.frames.size}", g.frames.size == frames)
            if (delays != null) assertTrue("$name tempos ${g.delaysMs.toList()}", g.delaysMs.contentEquals(delays))
            var err = 0.0; var n = 0; var alphaBad = 0
            for (i in 0 until frames) {
                val ref = BitmapFactory.decodeFile(File(dir, "${name}_%02d.png".format(i)).absolutePath)
                val b = g.frames[i]
                for (y in 0 until b.height step 2) for (x in 0 until b.width step 2) {
                    val a = b.getPixel(x, y); val r = ref.getPixel(x, y)
                    if ((Color.alpha(a) > 128) != (Color.alpha(r) > 128)) alphaBad++
                    if (Color.alpha(r) > 128) { err += (kotlin.math.abs(Color.red(a) - Color.red(r)) + kotlin.math.abs(Color.green(a) - Color.green(r)) + kotlin.math.abs(Color.blue(a) - Color.blue(r))) / 3.0; n++ }
                }
            }
            println("gif $name: ${g.frames.size} quadros ${g.width}x${g.height}, erro médio ${"%.2f".format(err / n)}, alfa errado $alphaBad px")
            assertTrue(err / n < 1.0 && alphaBad < 20)
        }
    }
}
