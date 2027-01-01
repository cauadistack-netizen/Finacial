package com.aurora.cam.ui

import org.junit.Assert.*
import org.junit.Test

class CameraSwipeTest {
    private fun g(x: Float, y: Float, time: Long = 100, multi: Boolean = false) =
        classifyCameraSwipe(x, y, time, multi, 12f, 56f)
    @Test fun fourDirectionsAndTapAreDistinct() {
        assertEquals(CameraSwipe.UP, g(0f, -100f)); assertEquals(CameraSwipe.DOWN, g(0f, 100f))
        assertEquals(CameraSwipe.LEFT, g(-80f, 10f)); assertEquals(CameraSwipe.RIGHT, g(80f, 10f))
        assertEquals(CameraSwipe.TAP, g(2f, 3f)); assertEquals(CameraSwipe.HOLD, g(2f, 3f, 600))
    }
    @Test fun pinchAndDiagonalCannotTriggerOrFocus() {
        assertEquals(CameraSwipe.NONE, g(100f, 0f, multi = true))
        assertEquals(CameraSwipe.NONE, g(80f, 80f))
        assertEquals(CameraSwipe.NONE, g(30f, 20f))
        assertEquals(CameraSwipe.NONE, g(0f, 0f, 400))
        assertEquals(CameraSwipe.NONE, g(Float.NaN, 0f))
    }
}
