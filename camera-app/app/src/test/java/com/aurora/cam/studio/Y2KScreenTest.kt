package com.aurora.cam.studio

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Looper
import android.view.View
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class Y2KScreenTest {
    @Test
    fun reelsPrint() {
        Stickers3D.init(RuntimeEnvironment.getApplication())
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        val uris = ArrayList(listOf("13aeeaa8", "b76ced5d", "b552abcb").map { Uri.fromFile(File(dir, "$it.in.png")) })
        val intent = Intent(RuntimeEnvironment.getApplication(), ReelActivity::class.java).putParcelableArrayListExtra("uris", uris)
        val act = Robolectric.buildActivity(ReelActivity::class.java, intent).setup().get()
        // espera carregar as fotos (corrotinas)
        for (i in 0 until 200) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        val v: View = act.window.decorView
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)); v.layout(0, 0, 1080, 2340)
        val b = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(dir, "y2k_reels.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun editorPrint() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        val act = Robolectric.buildActivity(StudioActivity::class.java).setup().get()
        for (i in 0 until 20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        val v: View = act.window.decorView
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)); v.layout(0, 0, 1080, 2340)
        val b = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(dir, "y2k_editor.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun receitaSnapseed() {
        val (a, n) = Recipes.parse("Brilho +15, Ambiente +30\nContraste: -10; Saturação +5 | Calor 8 · Realces −20, Sombras +12, Estrutura 10, Exposição +0.5")
        println("receita: $n itens -> $a")
        assertTrue(n == 9 && a.contrast == -10 && a.warmth == 8 && a.highlights < -20 && a.sharpness == 10)
    }

    @Test
    fun filmeReal() {
        FilmLuts.init(RuntimeEnvironment.getApplication())
        assertTrue(FilmLuts.ALL.size == 312)
        // cinza médio passa pelo filme sem virar lixo (e a intensidade 0 não muda nada)
        val b = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(128, 128, 128)) }
        val p0 = FilmLuts.apply(b, 0, 0f).getPixel(0, 0); val p1 = FilmLuts.apply(b, FilmLuts.ALL.indexOfFirst { it.name.contains("Portra 400") }, 1f).getPixel(0, 0)
        println("filme: ${FilmLuts.ALL.first { it.name.contains("Portra 400") }.name} cinza 128 -> ${android.graphics.Color.red(p1)},${android.graphics.Color.green(p1)},${android.graphics.Color.blue(p1)}")
        assertTrue(p0 == b.getPixel(0, 0))
    }
}
