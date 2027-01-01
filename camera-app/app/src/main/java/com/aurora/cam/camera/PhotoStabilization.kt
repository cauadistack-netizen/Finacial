package com.aurora.cam.camera

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Política de captura responsiva. Independente do Android para testes de regressão. */
object PhotoStabilization {
    const val FOCUS_WAIT_MS = 150L
    const val IMAGE_DRAIN_MS = 220L
    private const val BURST_BUDGET_NS = 420_000_000L
    private const val MAX_FAST_FRAMES = 6

    data class Exposure(val ns: Long, val iso: Int)

    /** Sem giroscópio recente, não presumir tripé nem exigir imobilidade. */
    fun isStable(energy: Float, peak: Float, gyroAgeMs: Long): Boolean =
        gyroAgeMs in 0..250 && energy < 0.0004f && peak < 0.0025f

    fun sharpExposureNs(shakeRadS: Float, focalPx: Double): Long {
        val motion = max(if (shakeRadS.isFinite()) shakeRadS.toDouble() else 0.04, 0.008)
        val pixels = if (motion > 0.12) 1.0 else 1.5
        return (pixels * 1e9 / (motion * max(1.0, focalPx))).toLong()
            .coerceIn(1_000_000L, 1_000_000_000L)
    }

    /** Nunca alongar a exposição para compensar ISO saturado: ruído é preferível a borrão. */
    fun limitExposure(ns: Long, iso: Int, capNs: Long, minNs: Long, maxNs: Long,
                      minIso: Int, maxIso: Int): Exposure {
        val exp = min(ns, capNs).coerceIn(minNs, maxNs)
        val target = ns.toDouble() * iso / exp
        return Exposure(exp, target.roundToInt().coerceIn(minIso, maxIso))
    }

    /** O tempo mínimo anunciado pelo sensor evita pedir uma rajada impossível na janela. */
    fun fastFrames(wanted: Int, memoryLimit: Int, framePeriodNs: Long): Int {
        val period = framePeriodNs.coerceAtLeast(33_333_333L)
        val byTime = (BURST_BUDGET_NS / period).toInt().coerceAtLeast(1)
        return minOf(wanted, memoryLimit, MAX_FAST_FRAMES, byTime).coerceAtLeast(1)
    }

    /** Selecao de um so quadro: no maximo quatro candidatos, sem esperar imobilidade. */
    fun selectionFrames(stabilize: Boolean, stable: Boolean, night: Boolean): Int =
        if (!stabilize || (stable && night)) 1 else if (stable) 2 else 4

    /** Limite de espera do aplicativo; câmera/ISP e salvamento não são instantâneos. */
    fun fastSequenceTimeoutMs(frames: Int, framePeriodNs: Long): Long {
        val expectedMs = max(framePeriodNs, 33_333_333L) / 1_000_000L * frames
        return (expectedMs + 600L).coerceIn(900L, 1600L)
    }
}
