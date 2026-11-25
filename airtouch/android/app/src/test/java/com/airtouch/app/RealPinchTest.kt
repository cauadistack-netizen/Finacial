package com.airtouch.app

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Pinça em QUALQUER ângulo: pontos que a IA de mão (MediaPipe) tirou de fotos REAIS —
 * sinal de "OK" girado em 8 direções, inclinado, de lado e de longe — e de outras poses
 * (punho, apontando, V, joinha, mãos relaxadas), nas mesmas variações.
 */
class RealPinchTest {

    private class Pose(val foto: String, val variacao: String, val pinca: Boolean, val aspect: Float, val p: FloatArray)

    private fun load(): List<Pose> {
        val txt = javaClass.classLoader!!.getResource("real/poses_reais.json")!!.readText()
        val obj = Regex("\\{[^{}]*\\}").findAll(txt).map { it.value }
        return obj.map { o ->
            fun str(k: String) = Regex("\"$k\":\\s*\"([^\"]*)\"").find(o)!!.groupValues[1]
            val aspect = Regex("\"aspect\":\\s*([0-9.eE-]+)").find(o)!!.groupValues[1].toFloat()
            val nums = Regex("\"p\":\\s*\\[([^\\]]*)\\]").find(o)!!.groupValues[1].split(",").map { it.trim().toFloat() }
            Pose(str("foto"), str("variacao"), str("tipo") == "pinca", aspect, nums.toFloatArray())
        }.toList()
    }

    @Test
    fun pinchIsRecognizedAtEveryAngleAndNothingElseIs() {
        val poses = load()
        assertTrue("carregou ${poses.size}", poses.size > 90)
        val misses = poses.filter { it.pinca && !GestureEngine.pinchPose(it.p, it.aspect) }
        val falses = poses.filter { !it.pinca && GestureEngine.pinchPose(it.p, it.aspect) }
        println("PINÇA REAL: ${poses.count { it.pinca }} pinças, ${misses.size} não reconhecidas; " +
            "${poses.count { !it.pinca }} outras poses, ${falses.size} confundidas")
        assertTrue("pinças não reconhecidas: " + misses.joinToString { "${it.variacao}" }, misses.isEmpty())
        assertTrue("confundidas com pinça: " + falses.joinToString { "${it.foto} ${it.variacao}" }, falses.isEmpty())
    }

    @Test
    fun pinchWithOtherFingersCurledIsNotMistakenForAFist() {
        // medido com a IA em fotos reais: punho = ponta do indicador a 1,7–2,0 cm da base; pinça "OK" = 6–7 cm.
        // Pinça com os outros dedos fechados na frente: a ponta continua longe da base (~4–6 cm), mesmo que
        // na imagem o polegar fique perto da junta do meio do indicador.
        assertTrue(GestureEngine.isPinch(0.20f, 0.15f, 0.90f, 4.5f))   // pinça fechadinha: antes era recusada
        assertTrue(GestureEngine.isPinch(0.17f, 0.67f, 1.26f, 6.9f))   // "OK" medido
        assertFalse(GestureEngine.isPinch(0.18f, 0.13f, 0.95f, 1.7f))  // punho medido
        assertFalse(GestureEngine.isPinch(0.22f, 0.12f, 0.91f, 2.0f))  // punho girado medido
        assertFalse(GestureEngine.isPinch(1.00f, 0.88f, 0.82f, 2.4f))  // joinha medido
    }
}
