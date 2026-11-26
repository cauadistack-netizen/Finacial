package com.aurora.cam.studio

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** "Print" da tela Meu feed (perfil e publicações) com fotos de exemplo. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class FeedScreenTest {
    @Test
    fun prints() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory)
        val files = listOf("13aeeaa8", "b76ced5d", "b552abcb", "0f6bcec4", "f0f65866", "13aeeaa8", "b552abcb", "b76ced5d", "0f6bcec4")
            .map { File(dir, "$it.in.png").absolutePath }
        for (screen in 0..1) {
            val intent = Intent(RuntimeEnvironment.getApplication(), FeedActivity::class.java).putStringArrayListExtra("demo", ArrayList(files)).putExtra("screen", screen)
            val act = Robolectric.buildActivity(FeedActivity::class.java, intent).setup().get()
            val v: View = act.window.decorView
            val w = 1080; val h = 2340
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, w, h)
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
            File(dir, "feed_screen_$screen.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
