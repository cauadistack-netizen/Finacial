package com.aurora.cam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoStabilizationTest {
    @Test fun persistentTremorDoesNotRequireStillness() {
        for (motion in listOf(0.03f, 0.12f, 0.25f, 0.5f, 1f)) {
            assertFalse(PhotoStabilization.isStable(motion * motion, motion * motion, 10))
            val limit = PhotoStabilization.sharpExposureNs(motion, 3000.0)
            val e = PhotoStabilization.limitExposure(100_000_000L, 1600, limit,
                100_000L, 1_000_000_000L, 50, 3200)
            assertTrue(e.ns <= limit)
            assertTrue(e.iso <= 3200)
            assertTrue(PhotoStabilization.fastFrames(15, 8, 50_000_000L) in 1..6)
        }
    }

    @Test fun saturatedIsoNeverExtendsExposure() {
        val e = PhotoStabilization.limitExposure(50_000_000L, 800, 1_000_000L,
            100_000L, 1_000_000_000L, 50, 3200)
        assertEquals(1_000_000L, e.ns)
        assertEquals(3200, e.iso)
    }

    @Test fun unavailableOrStaleGyroscopeCannotEnableTripodNightExposure() {
        assertFalse(PhotoStabilization.isStable(0f, 0f, Long.MAX_VALUE))
        assertFalse(PhotoStabilization.isStable(0f, 0f, 251))
        assertTrue(PhotoStabilization.isStable(0.0001f, 0.0002f, 10))
    }

    @Test fun slowSensorAndMemoryBudgetLimitFrameCount() {
        assertEquals(6, PhotoStabilization.fastFrames(15, 20, 33_333_333L))
        assertEquals(4, PhotoStabilization.fastFrames(15, 20, 100_000_000L))
        assertEquals(1, PhotoStabilization.fastFrames(15, 1, 33_333_333L))
        assertEquals(1, PhotoStabilization.fastFrames(15, 20, 500_000_000L))
        for (period in listOf(33_333_333L, 100_000_000L, 500_000_000L, 2_000_000_000L)) {
            val count = PhotoStabilization.fastFrames(15, 20, period)
            assertTrue(PhotoStabilization.fastSequenceTimeoutMs(count, period) in 900L..1600L)
        }
    }

    @Test fun digitalZoomShortensExposure() {
        val ordinary = PhotoStabilization.sharpExposureNs(0.04f, 2000.0)
        val zoom = PhotoStabilization.sharpExposureNs(0.04f, 4000.0)
        assertTrue(zoom < ordinary)
    }
}
