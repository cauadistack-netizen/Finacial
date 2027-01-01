package com.aurora.cam.studio

import org.junit.Assert.*
import org.junit.Test

class CreativeSelectionTest {
    @Test fun independentEffectsAndIntensities() {
        val default = CreativeSelection()
        assertFalse(default.active)
        assertTrue(default.copy(film = 3).active)
        assertTrue(default.copy(lookName = "Y2K").active)
        assertFalse(default.copy(film = 3, filmStrength = 0f).active)
        val combined = CreativeSelection(3, .25f, "Y2K", .8f)
        assertTrue(combined.active)
        assertTrue(combined.copy(filmStrength = 0f).active)
        assertTrue(combined.copy(lookStrength = 0f).active)
        assertFalse(combined.copy(filmStrength = 0f, lookStrength = 0f).active)
    }
}
