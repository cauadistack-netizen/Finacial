package com.aurora.cam.live

import kotlin.math.PI
import kotlin.math.abs

/**
 * Filtro "One Euro" por coordenada: suaviza muito quando o rosto está parado (sem tremor
 * da maquiagem) e quase nada quando ele se move rápido (sem atraso).
 */
class OneEuro(private val n: Int, private val minCutoff: Float = 1.2f, private val beta: Float = 0.015f, private val dCutoff: Float = 1f) {
    private var x: FloatArray? = null
    private val dx = FloatArray(n)
    private var lastNs = 0L

    private fun alpha(cutoff: Float, dt: Float): Float { val tau = 1f / (2f * PI.toFloat() * cutoff); return 1f / (1f + tau / dt) }

    fun reset() { x = null }

    fun filter(v: FloatArray, tNs: Long): FloatArray {
        val prev = x
        if (prev == null || tNs - lastNs > 500_000_000L) { x = v.copyOf(); dx.fill(0f); lastNs = tNs; return x!!.copyOf() }
        val dt = ((tNs - lastNs) / 1e9f).coerceIn(1e-3f, 0.5f); lastNs = tNs
        val ad = alpha(dCutoff, dt)
        for (i in 0 until n) {
            val d = (v[i] - prev[i]) / dt
            dx[i] += ad * (d - dx[i])
            val a = alpha(minCutoff + beta * abs(dx[i]), dt)
            prev[i] += a * (v[i] - prev[i])
        }
        return prev.copyOf()
    }
}
