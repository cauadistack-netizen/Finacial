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
            val vn = FaceMesh.vertexNormals(x, y, z, tris)
            if (base == "b552abcb") {
                // ida e volta da cópia de make
                for (look in listOf("Coreano", "Marcante")) {
                    val p = BeautyOptions.PRESETS[look]!!.copy(smooth = 0f, spots = 0f, underEye = 0f, shine = 0f, softLight = 0f, glow = 0f, aegyo = 0f)
                    val r = bmp.copy(Bitmap.Config.ARGB_8888, true)
                    BeautyEngine.apply(r, BeautyEngine.Face(x, y, facing, up, vn), tris, p)
                    val (o, found) = BeautyEngine.extract(r, BeautyEngine.Face(x, y, facing, up, vn), BeautyOptions())
                    println("EXTRAI $look: $found lip=${o.custom?.lip} grad=${o.lipGradient} blush=${o.custom?.blush}")
                }
            }
            // máscara da IA exportada do Python (float32, mesmo tamanho da foto)
            val fsFile = File(dir, "$base.aiskin.bin")
            val sampler: ((Float, Float) -> Float)? = if (!fsFile.exists()) null else {
                val bb = java.nio.ByteBuffer.wrap(fsFile.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                val arr = FloatArray(bb.remaining()); bb.get(arr)
                val mw = bmp.width; val mh = bmp.height
                val fn: (Float, Float) -> Float = { u, v ->
                    arr[(v * mh).toInt().coerceIn(0, mh - 1) * mw + (u * mw).toInt().coerceIn(0, mw - 1)]
                }
                fn
            }
            // looks artísticos + uma amostra do catálogo (delineador, rímel, sobrancelha, contorno, contorno labial)
            val extra = MakeupCatalog.ART_LOOKS.mapKeys { "art_" + it.key } + mapOf(
                "cat_mix" to listOf(MakeupCatalog.item(MakeupCatalog.Cat.LINER, 0, 1), MakeupCatalog.item(MakeupCatalog.Cat.MASCARA, 0, 7),
                    MakeupCatalog.item(MakeupCatalog.Cat.BROW, 1, 1), MakeupCatalog.item(MakeupCatalog.Cat.CONTOUR, 2, 1),
                    MakeupCatalog.item(MakeupCatalog.Cat.LIPLINER, 3, 1), MakeupCatalog.item(MakeupCatalog.Cat.LIP, 5, 1))
                    .fold(BeautyOptions.PRESETS["Natural"]!!) { acc, i -> MakeupCatalog.apply(acc, i) })
            if (System.getProperty("aurora.art") == "1") for ((name, opt) in extra) {
                val b = bmp.copy(Bitmap.Config.ARGB_8888, true)
                val t0 = System.currentTimeMillis()
                BeautyEngine.apply(b, BeautyEngine.Face(x, y, facing, up, vn), tris, opt, sampler)
                println("$base $name: ${System.currentTimeMillis() - t0} ms")
                File(dir, "$base.kt_$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            if (System.getProperty("aurora.art") != "1") for ((name, opt) in BeautyOptions.PRESETS) {
                val b = bmp.copy(Bitmap.Config.ARGB_8888, true)
                val t0 = System.currentTimeMillis()
                BeautyEngine.apply(b, BeautyEngine.Face(x, y, facing, up, vn), tris, opt, sampler)
                println("$base $name: ${System.currentTimeMillis() - t0} ms (${b.width}x${b.height})")
                File(dir, "$base.kt_$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
