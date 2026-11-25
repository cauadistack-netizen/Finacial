package com.airtouch.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import org.robolectric.RuntimeEnvironment
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Desenha o HUD em imagens (para ver como fica sem precisar do celular). Rode com AIRTOUCH_SNAP=pasta. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class HudSnapshotTest {

    private fun hand(tx: Float, ty: Float, closed: Boolean, palm: Boolean = false): FloatArray {
        val u = 0.1f
        val wx = tx + 0.3f * u; val wy = ty + 1.81f * u
        val p = FloatArray(42)
        fun set(i: Int, x: Float, y: Float) { p[i * 2] = wx + x * u; p[i * 2 + 1] = wy + (y - 0.8f) * u }
        set(0, 0f, 0.8f)
        val mcp = arrayOf(floatArrayOf(-0.3f, -0.2f), floatArrayOf(-0.1f, -0.25f), floatArrayOf(0.1f, -0.2f), floatArrayOf(0.3f, -0.1f))
        for (f in 0..3) {
            val b = 5 + f * 4
            set(b, mcp[f][0], mcp[f][1])
            if (f == 0 || palm) { set(b + 1, mcp[f][0], mcp[f][1] - 0.4f); set(b + 2, mcp[f][0], mcp[f][1] - 0.65f); set(b + 3, mcp[f][0], mcp[f][1] - 0.85f) }
            else { set(b + 1, mcp[f][0], mcp[f][1] - 0.3f); set(b + 2, mcp[f][0], mcp[f][1] - 0.15f); set(b + 3, mcp[f][0], mcp[f][1] + 0.1f) }
        }
        set(1, -0.35f, 0.5f); set(2, -0.6f, 0.35f); set(3, -0.55f, 0.1f); set(4, -0.5f, -0.1f)
        if (closed) { set(6, -0.3f, -0.42f); set(7, -0.3f, -0.56f); set(8, -0.3f, -0.67f) } // dedo dobrado
        return p
    }

    private fun snap(name: String, s: HudState) {
        val dir = System.getenv("AIRTOUCH_SNAP") ?: return
        val v = HudView(RuntimeEnvironment.getApplication())
        val w = 1080; val h = 2340
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        v.update(s)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFF1B2330.toInt()) // "app" de fundo
        v.draw(c)  // 1º quadro (animação de abertura)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(1700))
        v.update(s)
        val bmp2 = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c2 = Canvas(bmp2)
        c2.drawColor(0xFF1B2330.toInt())
        v.draw(c2)
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { bmp2.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun render() {
        val box = floatArrayOf(0.2f, 0.03f, 0.8f, 0.63f)
        val e = GestureEngine(GestureEngineTest.Fake(), EngineConfig(reach = 2f / 3f, screenHW = 2340f / 1080f, menu = GestureEngine.phoneMenu())) {}
        snap("1_apontando", HudState(true, (0.53f - 0.2f) / 0.6f, (0.3f - 0.03f) / 0.6f, 1, false, 0.35f, null, hand(0.53f, 0.3f, false), "● APONTANDO", false, box = box))
        snap("2_tocando", HudState(true, (0.53f - 0.2f) / 0.6f, (0.3f - 0.03f) / 0.6f, 1, true, 0.6f, "SEGURANDO", hand(0.53f, 0.3f, true), "● TOCANDO", false, box = box))
        snap("3_borda", HudState(true, 0.5f, 0.95f, 1, false, 0f, null, hand(0.5f, 0.6f, false), "● APONTANDO", false, box = box, edge = Edge.BOTTOM))
        val slots = e.layoutMenu()
        snap("4_menu", HudState(true, slots[1].cx, slots[1].cy, 1, false, 0f, "MÍDIA ▸", hand(slots[1].cx * 0.6f + 0.2f, slots[1].cy * 0.6f + 0.03f, false), "● MENU: TOQUE NUM ITEM", false, box = box, menu = slots, menuHover = slots[1]))
        val apps = GestureEngine.phoneMenu().first { it.id == "apps" }.children
        val sub = e.layoutMenu(apps)
        snap("4b_submenu_apps", HudState(true, sub[2].cx, sub[2].cy, 1, false, 0f, "INSTAGRAM", hand(sub[2].cx * 0.6f + 0.2f, sub[2].cy * 0.6f + 0.03f, false), "● MENU: TOQUE NUM ITEM", false, box = box, menu = sub, menuHover = sub[2], menuTitle = "APPS", menuDepth = 1))
        snap("6_arrastando", HudState(true, 0.5f, 0.3f, 1, true, 0f, "ARRASTANDO / ROLANDO", hand(0.5f, 0.21f, true), "● TOCANDO", false, box = box, dragFrom = floatArrayOf(0.5f, 0.62f)))
        snap("5_zoom", HudState(true, (0.33f - 0.2f) / 0.6f, (0.3f - 0.03f) / 0.6f, 1, true, 0f, "ZOOM 1,8×", hand(0.33f, 0.3f, true), "● ZOOM", false, box = box, hand2 = hand(0.68f, 0.32f, true), zoom = 1.8f))
    }
}
