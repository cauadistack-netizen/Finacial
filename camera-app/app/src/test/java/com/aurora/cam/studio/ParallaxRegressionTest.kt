package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ParallaxRegressionTest {
    private val w = 96
    private val h = 144
    private fun photo(): Bitmap = Bitmap.createBitmap(IntArray(w * h) {
        val x = it % w
        val y = it / w
        Color.rgb((x * 7 + y) % 223 + 16, (y * 4 + x) % 223 + 16, (x * 3 + y * 2) % 223 + 16)
    }, w, h, Bitmap.Config.ARGB_8888)
    private fun pixels(b: Bitmap): IntArray = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
    private fun render(r: StudioRenderer, t: Float): IntArray {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        r.draw(Canvas(out), w.toFloat(), h.toFloat(), t)
        return pixels(out).also { out.recycle() }
    }

    @Test fun previewUsesActualParallaxAndKeepsOpaqueEdges() {
        val b = photo()
        val sc = Scene3D(b, null)
        val r = StudioRenderer().apply { flat = b; scene = sc; use3D = true; amount = 2f; noHoles = true; blockingSafe = true }
        for (motion in Scene3D.Motion.entries) {
            r.motion = motion
            val first = render(r, 0f)
            val frames = (1..5).map { render(r, r.period * it / 7f) }
            assertTrue(motion.name, frames.any { !first.contentEquals(it) })
            assertTrue("bordas de ${motion.name}", (listOf(first) + frames).all { f -> f.all { Color.alpha(it) == 255 } })
        }
        r.amount = 0f
        val zero = render(r, 0f)
        r.use3D = false
        assertArrayEquals(render(r, 0f), zero)
    }

    @Test fun safePreviewAndExportAgreeAfterCalculation() {
        val b = photo()
        val sc = Scene3D(b, { x, y ->
            val dx = (x - 0.46f) / 0.24f
            val dy = (y - 0.54f) / 0.38f
            if (dx * dx + dy * dy < 1f) 1f else 0f
        })
        assertNotNull(sc.personLayer)
        assertArrayEquals(floatArrayOf(1f, 0f), sc.safe(Scene3D.Motion.ORBIT, 0f), 0f)
        val safe = sc.safe(Scene3D.Motion.ORBIT, 1.95f)
        assertTrue(safe[0] in 1f..1.12f)
        assertTrue(safe[1] in 0f..1.95f)
        assertArrayEquals(safe, sc.safeAsync(Scene3D.Motion.ORBIT, 1.95f), 0f)
        val r = StudioRenderer().apply { flat = b; scene = sc; use3D = true; amount = 1.95f; noHoles = true }
        r.blockingSafe = false
        val preview = render(r, 1.2f)
        r.blockingSafe = true
        assertArrayEquals(preview, render(r, 1.2f))
        assertArrayEquals(floatArrayOf(1f, 0f), sc.safeAsync(Scene3D.Motion.ORBIT, 0f), 0f)
    }

    @Test fun fullForegroundDoesNotInventMissingBackground() {
        val b = photo()
        val sc = Scene3D(b, { _, _ -> 1f })
        assertNull(sc.personLayer)
        assertSame(b, sc.plate)
        assertEquals(1f, sc.overscan(0f), 0f)
    }
}
