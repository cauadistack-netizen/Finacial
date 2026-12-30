package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalLightingTest {
    @Test fun maskBrightensOnlyTheSelectedAreaAndCanDarken() {
        val b = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(90, 90, 90)) }
        val geometry = LocalLightGeometry(32, 32, 0, false, null, .5f, .5f)
        val l = geometry.newLight(.5f, .5f, .25f)
        val out = LocalLighting.apply(b, geometry, listOf(l.copy(exposure = 2f)))
        assertEquals(b.getPixel(0, 0), out.getPixel(0, 0))
        assertTrue(Color.red(out.getPixel(15, 15)) > Color.red(out.getPixel(21, 15)))
        assertTrue(Color.red(out.getPixel(21, 15)) > Color.red(b.getPixel(21, 15)))
        assertEquals(90, Color.red(b.getPixel(15, 15)))
        val dark = LocalLighting.apply(b, geometry, listOf(l.copy(exposure = -2f)))
        assertTrue(Color.red(dark.getPixel(15, 15)) < 90)
        assertSame(b, LocalLighting.apply(b, geometry, listOf(l.copy(strength = 0f))))
        b.recycle(); out.recycle(); dark.recycle()
    }

    @Test fun projectionKeepsSourceAnchorThroughRotationMirrorCropAndResolution() {
        for (r in listOf(0, 90, 180, 270)) for (mirror in listOf(false, true)) {
            val g = LocalLightGeometry(800, 600, r, mirror, 1f, .2f, .8f)
            val l = g.newLight(.27f, .63f, .25f)
            val m = g.marker(l)
            assertEquals(.27f, m.x, .002f)
            assertEquals(.63f, m.y, .002f)
            assertEquals(.25f, m.radiusInShortEdge, .002f)
            val hi = LocalLightGeometry(1600, 1200, r, mirror, 1f, .2f, .8f).marker(l)
            assertEquals(m.x, hi.x, .002f)
            assertEquals(m.y, hi.y, .002f)
            assertEquals(m.radiusInShortEdge, hi.radiusInShortEdge, .002f)
        }
        val l = LocalLight(.1f, .2f, .25f)
        val g = LocalLightGeometry(800, 600, 90, true, null, .5f, .5f).marker(l)
        assertEquals(.8f, g.x, .001f)
        assertEquals(.9f, g.y, .001f)
    }

    @Test fun maskIsSmoothAndPreservesAlpha() {
        assertEquals(1f, LocalLighting.weight(0f), .0001f)
        assertEquals(0f, LocalLighting.weight(1f), .0001f)
        assertEquals(0f, LocalLighting.weight(2f), .0001f)
        assertTrue(LocalLighting.weight(.2f) > LocalLighting.weight(.5f))
        assertEquals(120, Color.alpha(LocalLighting.change(Color.argb(120, 90, 100, 80), 2f)))
    }
}
