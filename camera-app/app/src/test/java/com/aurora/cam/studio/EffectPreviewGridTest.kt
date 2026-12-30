package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class EffectPreviewGridTest {
    private fun sample(seed: Int = 0): Bitmap {
        val w = 320; val h = 240
        return Bitmap.createBitmap(IntArray(w*h) { i ->
            val x = i % w; val y = i / w
            Color.rgb((x * 3 + seed) % 256, (y * 2 + x / 3) % 256, (x + y * 3) % 256)
        }, w, h, Bitmap.Config.ARGB_8888)
    }
    private fun hash(b: Bitmap): Int {
        val p = IntArray(b.width * b.height); b.getPixels(p, 0, b.width, 0, 0, b.width, b.height)
        return p.contentHashCode()
    }
    @Test fun sourceKeyChangesAndSourceIsOwned() {
        val a = sample(); val b = sample(1)
        val av = PreviewSample.of(a)!!; val bv = PreviewSample.of(b)!!
        assertNotEquals(av.key, bv.key)
        assertEquals(av.key, PreviewSample.of(a)!!.key)
        val original = av.key; a.recycle()
        assertEquals(original, av.key)
        assertFalse(av.source.isRecycled)
        assertEquals(PreviewSample.SIDE, av.source.width)
    }
    @Test fun allLooksRenderSquareAndAreNotOneRepeatedImage() {
        val source = PreviewSample.of(sample())!!
        val hashes = Looks.ALL.map { look ->
            val bmp = source.look(look)
            assertEquals(look.name, PreviewSample.SIDE, bmp.width)
            assertEquals(look.name, PreviewSample.SIDE, bmp.height)
            val sig = hash(bmp); bmp.recycle(); sig
        }
        // Alguns efeitos são alterações temporais quase imperceptíveis no quadro estático.
        // Teste exige pluralidade real, não uma bitmap genérica repetida sob todos os nomes.
        assertTrue("catálogo sem variedade", hashes.distinct().size > Looks.ALL.size * 0.75f)
    }
    @Test fun allInstalledFilmEntriesRenderTheirRealLookupTables() {
        FilmLuts.init(RuntimeEnvironment.getApplication())
        assertTrue("catálogo de filmes ausente", FilmLuts.ALL.size >= 312)
        val source = PreviewSample.of(sample())!!
        val hashes = FilmLuts.ALL.map { entry ->
            val image = source.film(entry.i)
            assertNotNull(entry.name, image)
            val result = image!!
            assertEquals(source.source.width, result.width)
            val sig = hash(result)
            if (result !== source.source) result.recycle()
            sig
        }
        assertTrue("filmes não são prévias distintas", hashes.distinct().size > 250)
    }
    @Test fun dynamicPartyCardsPickAnActiveFrame() {
        for (fx in PartyFx.Fx.entries) {
            val time = PreviewSample.partyTime(PartyFx.Lag.GAME, fx)
            assertTrue(time in 0f..6.2f)
            val p = PartyFx.frame(PartyFx.Lag.GAME, setOf(fx), time, null, 1f)
            val active = when (fx) {
                PartyFx.Fx.GLITCH -> p.glitch > 0f
                PartyFx.Fx.HUD -> p.hud
                PartyFx.Fx.ZOOM -> p.punch > 0f
                PartyFx.Fx.FLASH -> p.flash > 0f
                PartyFx.Fx.RGB -> p.split > 0f
                PartyFx.Fx.SHAKE -> kotlin.math.abs(p.shakeX) + kotlin.math.abs(p.shakeY) > 0f
                PartyFx.Fx.ECHO -> p.layers.size > 1
                PartyFx.Fx.STROBE -> p.dark > 0f
                PartyFx.Fx.FACE_ZOOM -> p.faceZoom > 0f
                PartyFx.Fx.AURA -> p.aura > 0f
                PartyFx.Fx.SPARKLE -> p.sparkle > 0f
            }
            assertTrue("efeito inativo: $fx", active)
        }
    }
}

