package com.aurora.cam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class AutoLightTest {
    private val w = 48
    private val h = 64
    private fun gray(v: Int): Int = -0x1000000 or (v shl 16) or (v shl 8) or v
    private fun sample(fn: (Int, Int) -> Int): LightSample =
        AutoLight.sample(IntArray(w * h) { fn(it % w, it / w) }, w, h)!!

    @Test fun brightOutdoorAndNormalRoomHaveDifferentExposureProtection() {
        val day = sample { x, _ -> gray(if (x < 20) 230 else 155) }
        val room = sample { x, _ -> gray(if (x < 20) 105 else 170) }
        val d = AutoLight.classify(day, 3_000_000L, 100, 1.8f)
        val i = AutoLight.classify(room, 25_000_000L, 400, 1.8f)
        assertEquals(LightProfile.OUTDOOR, d)
        assertEquals(LightProfile.INDOOR, i)
        assertTrue(AutoLight.hdrUnder(1f, d, true) > AutoLight.hdrUnder(1f, i, true))
    }

    @Test fun backlightRecognizesDarkCentralSubjectAgainstBrightBackground() {
        val s = sample { x, y ->
            gray(if (x in w / 4 until w * 3 / 4 && y in h / 4 until h * 3 / 4) 45 else 230)
        }
        val profile = AutoLight.classify(s, 9_000_000L, 100, 1.8f)
        assertEquals(LightProfile.BACKLIGHT, profile)
        assertTrue(profile.shadowBoost > 0.20f)
        assertTrue(profile.hdrDeltaEv > 0f)
    }

    @Test fun coloredMixedPartyLightingDoesNotBecomeArtificialDaylight() {
        val s = sample { x, _ -> when {
            x < 16 -> 0xff0a0a14.toInt()
            x < 32 -> 0xfffa129f.toInt()
            else -> 0xffe3ecfa.toInt()
        } }
        val p = AutoLight.classify(s, 22_000_000L, 600, 1.8f)
        assertEquals(LightProfile.MIXED, p)
        assertTrue(p.saturationScale in 0.9f..1f)
        assertTrue(p.hdrDeltaEv > 0f)
    }

    @Test fun veryDarkSceneChoosesNoiseControlWithoutDefeatingTremorCap() {
        val s = sample { x, _ -> gray(if (x < 30) 20 else 90) }
        val p = AutoLight.classify(s, 80_000_000L, 1800, 1.8f)
        assertEquals(LightProfile.DARK, p)
        assertTrue(p.extraChromaDenoise > 0)
        val desired = (80_000_000 * 2.0.pow(AutoLight.bias(p, true, 0f).toDouble())).toLong()
        val cap = PhotoStabilization.sharpExposureNs(0.50f, 3000.0)
        val e = PhotoStabilization.limitExposure(desired, 1800, cap, 100_000L, 1_000_000_000L, 50, 3200)
        assertTrue(e.ns <= cap)
        assertEquals(3200, e.iso)
    }

    @Test fun manualOffAndStrongEvAreRespectedAndBoundsHold() {
        for (p in LightProfile.values()) {
            assertEquals(0f, AutoLight.bias(p, false, 0f))
            assertEquals(0f, AutoLight.bias(p, true, -1.5f))
            assertEquals(0.9f, AutoLight.hdrUnder(0.9f, p, false))
            assertTrue(AutoLight.hdrUnder(2f, p, true) in 0f..2f)
            assertTrue(AutoLight.hdrUnder(0f, p, true) in 0f..2f)
        }
    }

    @Test fun invalidOrBlackUnavailablePreviewDoesNotProduceFalseProfile() {
        assertNull(AutoLight.sample(IntArray(1), 1, 1))
        assertNull(AutoLight.sample(IntArray(10), 4, 4))
        val black = sample { _, _ -> gray(0) }
        assertEquals(LightProfile.UNKNOWN, AutoLight.classify(black, 3_000_000L, 100, 1.8f))
        assertEquals(LightProfile.UNKNOWN, AutoLight.classify(black, 0L, 100, 1.8f))
        assertNotNull(black)
    }

    @Test fun profileTrackerRequiresConfirmationAndIgnoresUnavailableFrame() {
        val t = LightProfileTracker()
        assertEquals(LightProfile.INDOOR, t.update(LightProfile.INDOOR))
        assertEquals(LightProfile.INDOOR, t.update(LightProfile.OUTDOOR))
        assertEquals(LightProfile.INDOOR, t.update(LightProfile.INDOOR))
        assertEquals(LightProfile.INDOOR, t.update(LightProfile.DARK))
        assertEquals(LightProfile.DARK, t.update(LightProfile.DARK))
        assertEquals(LightProfile.DARK, t.update(LightProfile.UNKNOWN))
        t.reset()
        assertEquals(LightProfile.UNKNOWN, t.current)
    }
}
