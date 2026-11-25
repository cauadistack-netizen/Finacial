package com.airtouch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reproduz gravações REAIS da IA de mão (MediaPipe rodando sobre a foto de uma mão de verdade,
 * mexida como uma câmera veria). Os arquivos ficam em src/test/resources/real/.
 */
class RealRecordingTest {

    /** Lê {"aspect": a, "frames": [[ [x,y,x,y...] ], [], ...]} sem biblioteca. */
    private fun load(name: String): Pair<Float, List<FloatArray?>> {
        val txt = javaClass.classLoader!!.getResource("real/$name.json")!!.readText()
        val aspect = Regex("\"aspect\":\\s*([0-9.]+)").find(txt)!!.groupValues[1].toFloat()
        val body = txt.substring(txt.indexOf("\"frames\""))
        val frames = ArrayList<FloatArray?>()
        var depth = 0
        val num = StringBuilder()
        var cur: ArrayList<Float>? = null
        var hasHand = false
        for (ch in body) {
            when (ch) {
                '[' -> { depth++; if (depth == 2) hasHand = false; if (depth == 3) { cur = ArrayList(); hasHand = true } }
                ']' -> {
                    if (num.isNotEmpty()) { cur?.add(num.toString().toFloat()); num.clear() }
                    if (depth == 3) { frames.add(cur!!.toFloatArray()); cur = null }
                    if (depth == 2 && !hasHand) frames.add(null)
                    depth--
                }
                ',' -> if (num.isNotEmpty()) { cur?.add(num.toString().toFloat()); num.clear() }
                else -> if (depth == 3 && (ch.isDigit() || ch == '.' || ch == '-' || ch == 'e' || ch == 'E')) num.append(ch)
            }
        }
        return aspect to frames
    }

    private fun play(name: String, cfg: EngineConfig): List<String> {
        val o = GestureEngineTest.Fake()
        val e = GestureEngine(o, cfg) {}
        val (aspect, frames) = load(name)
        var t = 1000L
        for (f in frames) { e.onHand(f, aspect, t); t += 33 }
        repeat(20) { e.onHand(frames.last(), aspect, t); t += 33 }
        return o.log
    }

    private fun remote() = EngineConfig(remoteMode = true, screenHW = 2.1f)

    @Test fun recordingsLoad() = assertEquals(90, load("parada_3s").second.size)
    @Test fun realStillHandDoesNothing() = assertEquals(emptyList<String>(), play("parada_3s", remote()))
    @Test fun realSlowDriftDoesNothing() = assertEquals(emptyList<String>(), play("anda_devagar", remote()))
    @Test fun realFastUpIsNext() = assertEquals(listOf("fling1"), play("sobe_rapido", remote()))
    // (a câmera é espelhada: na gravação a mão vai para a DIREITA de quem está na frente)
    @Test fun realFastRightIsSeekForward() = assertEquals(listOf("menu:seek_fwd"), play("direita_rapido", remote()))

    @Test
    fun realRecordingsInCursorModeDontTouchByThemselves() {
        for (n in listOf("parada_3s", "anda_devagar")) {
            val log = play(n, EngineConfig(screenHW = 2.1f))
            assertTrue("$n: $log", log.none { it == "tap" || it == "long" || it.startsWith("drag") })
        }
    }
}
