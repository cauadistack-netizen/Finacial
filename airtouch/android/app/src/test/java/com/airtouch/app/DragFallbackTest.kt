package com.airtouch.app

import android.accessibilityservice.GestureDescription
import android.graphics.PathMeasure
import android.view.ViewConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * O plano B do arrastar (pequenas deslizadas) NUNCA pode mandar um gesto curto demais:
 * o Android trataria como toque e abriria o que está embaixo do dedo.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class DragFallbackTest {

    private fun length(g: GestureDescription): Float {
        var total = 0f
        for (i in 0 until g.strokeCount) total += PathMeasure(g.getStroke(i).path, false).length
        return total
    }

    private fun run(steps: List<Pair<Float, Float>>): List<GestureDescription> {
        val svc = Robolectric.setupService(AirAccessibilityService::class.java)
        AirAccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(svc)
        val sent = ArrayList<GestureDescription>()
        svc.gestureSink = { sent.add(it) }
        svc.liveBroken = true                       // simula o HyperOS cancelando o dedo contínuo
        svc.touchDown(steps.first().first, steps.first().second)
        for ((x, y) in steps) {
            svc.dragMove(x, y)
            ShadowLooper.idleMainLooper(33, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        svc.touchUp(steps.last().first, steps.last().second)
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        return sent
    }

    @Test
    fun slowDragNeverSendsATapSizedGesture() {
        // arrasta devagar 40% da tela para cima, em 60 passinhos
        val steps = (0..60).map { 0.5f to (0.7f - 0.4f * it / 60f) }
        val sent = run(steps)
        val slop = ViewConfiguration.get(RuntimeEnvironment.getApplication()).scaledTouchSlop
        assertTrue("mandou ${sent.size} deslizadas", sent.size >= 3)
        for (g in sent) assertTrue("gesto de ${length(g)}px vira toque (limite $slop px)", length(g) > 2f * slop)
    }

    @Test
    fun noMovementIsExactlyOneTap() {
        val sent = run(List(10) { 0.5f to 0.5f })
        assertEquals(1, sent.size)
        assertTrue(length(sent[0]) < 1f)
    }
}
