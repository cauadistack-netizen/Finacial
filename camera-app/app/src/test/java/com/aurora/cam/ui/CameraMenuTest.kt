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
}
