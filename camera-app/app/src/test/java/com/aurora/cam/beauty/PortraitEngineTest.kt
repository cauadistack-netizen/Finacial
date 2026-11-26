package com.aurora.cam.beauty

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
class PortraitEngineTest {
    @Test
    fun retratoNasFotos() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        for (f in dir.listFiles { x -> x.name.endsWith(".in.png") }!!) {
            val base = f.name.removeSuffix(".in.png")
            val bb = ByteBuffer.wrap(File(dir, "$base.person.bin").readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            val mw = bb.int; val mh = bb.int
            val m = FloatArray(mw * mh) { bb.float }
            for (depth in listOf(0f, 1f)) {
                val bmp = BitmapFactory.decodeFile(f.absolutePath).copy(Bitmap.Config.ARGB_8888, true)
                val t0 = System.currentTimeMillis()
                PortraitEngine.apply(bmp, { x, y -> m[(y * mh).toInt().coerceIn(0, mh - 1) * mw + (x * mw).toInt().coerceIn(0, mw - 1)] }, 0.8f, depth)
                println("$base retrato prof=$depth: ${System.currentTimeMillis() - t0} ms")
                File(dir, "$base.kt_portrait_d${depth.toInt()}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
