package com.aurora.cam.ui

import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.aurora.cam.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h720dp-mdpi")
class CameraMenuTest {
    private fun layout(activity: MainActivity, width: Int, height: Int) {
        val v = activity.findViewById<View>(R.id.root)
        v.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, width, height)
    }

    @Test fun captureControlsRemainAvailableAtPhoneAndTabletWidths() {
        // Create but don't resume: tests actual activity/control setup without requiring camera hardware.
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val a = controller.get()
            val ids = intArrayOf(R.id.btnFlash, R.id.btnLive, R.id.btnTimer, R.id.btnGrid,
                R.id.btnRatio, R.id.btnSettings, R.id.thumb, R.id.btnBeauty, R.id.shutter,
                R.id.btnStudio, R.id.btnSwitch)
            for ((w, h) in listOf(320 to 720, 360 to 800, 600 to 960, 800 to 600)) {
                layout(a, w, h)
                for (id in ids) {
                    val control = a.findViewById<View>(id)
                    assertNotNull(control)
                    assertTrue("touch area too short: $id at $w", control.height >= 48)
                    assertTrue("touch area too narrow: $id at $w", control.width >= 48)
                    assertTrue("control lost click action: $id", control.hasOnClickListeners())
                }
                val strip = a.findViewById<HorizontalScrollView>(R.id.captureControlsScroll)
                if (w == 320) assertTrue("capture overflow must remain scrollable", strip.getChildAt(0).width > strip.width)
                val modes = a.findViewById<LinearLayout>(R.id.modeRow)
                assertEquals(com.aurora.cam.camera.Mode.entries.size, modes.childCount)
            }
        } finally { controller.destroy() }
    }

    @Test fun settingsOpenJumpAndCloseThroughActualControls() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val a = controller.get()
            assertTrue(a.findViewById<View>(R.id.btnSettings).performClick())
            layout(a, 320, 720)
            val settingsPage = a.findViewById<View>(R.id.settingsPanel)
            assertEquals(View.VISIBLE, settingsPage.visibility)
            val tabs = a.findViewById<LinearLayout>(R.id.settingsTabs)
            val names = (0 until tabs.childCount).map { (tabs.getChildAt(it) as TextView).text.toString() }
            assertTrue(names.containsAll(listOf("Foto", "Live Photo", "Estabilizador", "Noite", "PRO",
                "Vídeo", "Geral", "Lentes", "Câmeras deste aparelho")))
            val scroll = a.findViewById<ScrollView>(R.id.settingsScroll)
            assertTrue(scroll.getChildAt(0).height > scroll.height)
            assertTrue(tabs.getChildAt(names.indexOf("Estabilizador")).performClick())
            val close = a.findViewById<View>(R.id.settingsClose)
            assertTrue(close.top < scroll.top)
            assertTrue(close.performClick())
            assertEquals(View.GONE, settingsPage.visibility)
        } finally { controller.destroy() }
    }

    @Test fun independentCreativeControlsAndNoFusionDefault() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            val a = controller.get()
            val settings = com.aurora.cam.camera.Settings(a)
            assertFalse("no automatic temporal fusion", settings.photoFusion)
            val root = a.findViewById<View>(R.id.root)
            val strip = root.findViewWithTag<LinearLayout>("cameraCreativeControls")
            val preview = root.findViewWithTag<View>("cameraCreativePreview")
            assertNotNull(strip); assertNotNull(preview)
            assertEquals(View.GONE, preview.visibility)
            for ((w,h) in listOf(320 to 720, 600 to 960)) {
                layout(a,w,h)
                assertEquals(3, strip.childCount)
                val texts = (0 until strip.childCount).map { (strip.getChildAt(it) as TextView).text.toString() }
                assertTrue(texts[0].startsWith("Filme")); assertTrue(texts[1].startsWith("Studio")); assertTrue(texts[2].startsWith("Cena"))
                for (i in 0 until strip.childCount) {
                    val view = strip.getChildAt(i)
                    assertTrue(view.height >= 48 && view.width >= 48 && view.hasOnClickListeners())
                }
            }
            settings.proFilm = 1; settings.studioLook = "Filme 35mm"; settings.scenePreset = "Retrato"
            settings.proFilmStrength = 25; settings.studioLookStrength = 70
            val fresh = com.aurora.cam.camera.Settings(a)
            assertEquals(1, fresh.proFilm); assertEquals("Filme 35mm", fresh.studioLook)
            assertEquals("Retrato", fresh.scenePreset)
            assertEquals(25, fresh.proFilmStrength); assertEquals(70, fresh.studioLookStrength)
            assertFalse(fresh.photoFusion)
        } finally { controller.destroy() }
    }

}
