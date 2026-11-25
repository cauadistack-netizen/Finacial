package com.airtouch.app

import org.junit.Assert.assertTrue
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
}
