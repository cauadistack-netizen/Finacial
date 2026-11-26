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
            run {
                val probe = IntArray(4); bmp.getPixels(probe, 0, 2, bmp.width / 2, bmp.height / 2, 2, 2)
                println("$base pixels centro: " + probe.joinToString { "%08X".format(it) })
                val b0 = bmp.copy(Bitmap.Config.ARGB_8888, true)
                BeautyEngine.apply(b0, BeautyEngine.Face(x, y, facing, up), tris,
                    BeautyOptions(true, smooth = 0f, underEye = 0f, shine = 0f, softLight = 0f))
                val q = IntArray(4); b0.getPixels(q, 0, 2, bmp.width / 2, bmp.height / 2, 2, 2)
                println("$base identidade centro: " + q.joinToString { "%08X".format(it) })
                val zero = BeautyOptions(true, smooth = 0f, underEye = 0f, shine = 0f, softLight = 0f)
                val single = linkedMapOf(
                    "smooth" to zero.copy(smooth = 0.5f), "underEye" to zero.copy(underEye = 0.5f),
                    "softLight" to zero.copy(softLight = 0.5f), "shine" to zero.copy(shine = 0.5f),
                    "lip" to zero.copy(lip = 0.5f), "blush" to zero.copy(blush = 0.5f), "highlight" to zero.copy(highlight = 0.5f),
                )
                if (base == "13aeeaa8") for ((nm, op) in single) {
                    val b1 = bmp.copy(Bitmap.Config.ARGB_8888, true)
                    BeautyEngine.apply(b1, BeautyEngine.Face(x, y, facing, up), tris, op)
                    val all = IntArray(b1.width * b1.height); b1.getPixels(all, 0, b1.width, 0, 0, b1.width, b1.height)
                    println("$nm: pixels pretos = ${all.count { (it and 0xFFFFFF) == 0 }}")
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
