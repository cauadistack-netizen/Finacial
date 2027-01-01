package com.aurora.cam.camera

import org.junit.Assert.*
import org.junit.Test

class SingleLightTest {
    @Test fun protectsHighlightsWithoutDarkeningEveryFrame() {
        for (p in LightProfile.entries) {
            assertEquals(0f, AutoLight.singleUnder(2f, p, false), 0f)
            val amount = AutoLight.singleUnder(2f, p, true)
            assertTrue(amount in 0f..0.3f)
            if (p == LightProfile.DARK || p == LightProfile.INDOOR || p == LightProfile.UNKNOWN) assertEquals(0f, amount, 0f)
        }
        assertEquals(0f, AutoLight.singleUnder(Float.NaN, LightProfile.BACKLIGHT, true), 0f)
    }
    @Test fun noTemporalFusionRequiresOnlyShortSelection() {
        assertEquals(1, PhotoStabilization.selectionFrames(false, false, false))
        assertEquals(1, PhotoStabilization.selectionFrames(true, true, true))
        assertEquals(2, PhotoStabilization.selectionFrames(true, true, false))
        assertEquals(4, PhotoStabilization.selectionFrames(true, false, false))
        assertEquals(4, PhotoStabilization.selectionFrames(true, false, true))
        assertEquals(2, PhotoStabilization.fastFrames(4, 6, 200_000_000L))
    }
}
