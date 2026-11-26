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

/**
 * Roda o motor de beleza (Kotlin) sobre fotos + landmarks exportados do protótipo Python.
 * Só executa se a pasta indicada em -Daurora.beauty existir (fotos ficam fora do repositório).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class BeautyEngineTest {
    @Test
    fun runOnCalibrationPhotos() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        val tris = File(dir, "tris.txt").readText().trim().split(" ").map { it.toInt() }.toIntArray()
        for (f in dir.listFiles { x -> x.name.endsWith(".in.png") }!!) {
            val base = f.name.removeSuffix(".in.png")
            val lmTxt = File(dir, "$base.lm.txt").readText().trim().split(" ").map { it.toFloat() }
            val n = lmTxt.size / 3
            val src = BitmapFactory.decodeFile(f.absolutePath)
            val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
            val x = FloatArray(n) { lmTxt[it * 3] * bmp.width }
            val y = FloatArray(n) { lmTxt[it * 3 + 1] * bmp.height }
            val z = FloatArray(n) { lmTxt[it * 3 + 2] * bmp.width }
            val (facing, up) = FaceMesh.computeNormals(x, y, z, tris)
            if (base == "b552abcb") {
                // ida e volta da cópia de make
                for (look in listOf("Coreano", "Marcante")) {
                    val p = BeautyOptions.PRESETS[look]!!.copy(smooth = 0f, spots = 0f, underEye = 0f, shine = 0f, softLight = 0f, glow = 0f, aegyo = 0f)
                    val r = bmp.copy(Bitmap.Config.ARGB_8888, true)
                    BeautyEngine.apply(r, BeautyEngine.Face(x, y, facing, up), tris, p)
                    val (o, found) = BeautyEngine.extract(r, BeautyEngine.Face(x, y, facing, up), BeautyOptions())
                    println("EXTRAI $look: $found lip=${o.custom?.lip} grad=${o.lipGradient} blush=${o.custom?.blush}")
                }
            }
            for ((name, opt) in BeautyOptions.PRESETS) {
                val b = bmp.copy(Bitmap.Config.ARGB_8888, true)
                val t0 = System.currentTimeMillis()
                BeautyEngine.apply(b, BeautyEngine.Face(x, y, facing, up), tris, opt)
                println("$base $name: ${System.currentTimeMillis() - t0} ms (${b.width}x${b.height})")
                File(dir, "$base.kt_$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
