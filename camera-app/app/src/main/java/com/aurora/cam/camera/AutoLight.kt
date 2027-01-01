package com.aurora.cam.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Perfis de iluminação estimada; não inferem localização nem enviam imagens a serviços externos. */
enum class LightProfile(val label: String, val biasEv: Float, val hdrDeltaEv: Float,
                        val shadowBoost: Float, val localGainBoost: Float,
                        val extraChromaDenoise: Int, val saturationScale: Float,
                        val sharpnessScale: Float) {
    UNKNOWN("Analisando", 0f, 0f, 0f, 0f, 0, 1f, 1f),
    OUTDOOR("Luz forte", 0f, 0.25f, 0.04f, 0.25f, 0, 1f, 1f),
    INDOOR("Luz interna", 0.10f, -0.20f, 0.05f, 0.20f, 0, 1f, 1f),
    MIXED("Luzes mistas", -0.10f, 0.25f, 0.12f, 0.35f, 1, 0.97f, 0.90f),
    BACKLIGHT("Contraluz", 0.25f, 0.40f, 0.22f, 0.80f, 0, 1f, 1f),
    DARK("Pouca luz", 0.20f, -0.30f, 0.07f, 0.30f, 1, 0.98f, 0.80f),
}

data class LightSample(
    val mean: Float, val p10: Int, val p90: Int,
    val centerMean: Float, val outerMean: Float,
    val darkFraction: Float, val brightFraction: Float, val saturatedFraction: Float,
)

/** Classificação determinística de um thumbnail da prévia e metadados AE. */
object AutoLight {
    fun sample(pixels: IntArray, width: Int, height: Int): LightSample? {
        if (width < 4 || height < 4 || pixels.size != width * height) return null
        val bins = IntArray(256)
        var sum = 0L
        var centerSum = 0L
        var centerN = 0
        var dark = 0
        var bright = 0
        var sat = 0
        for (y in 0 until height) for (x in 0 until width) {
            val p = pixels[y * width + x]
            val r = (p ushr 16) and 255
            val g = (p ushr 8) and 255
            val b = p and 255
            val l = (77 * r + 150 * g + 29 * b) shr 8
            bins[l]++; sum += l
            if (x >= width / 4 && x < width * 3 / 4 && y >= height / 4 && y < height * 3 / 4) {
                centerN++; centerSum += l
            }
            if (l < 45) dark++
            if (l >= 210) bright++
            val rgbMax = maxOf(r, g, b)
            if (rgbMax > 80 && (rgbMax - minOf(r, g, b)).toFloat() / rgbMax > 0.55f) sat++
        }
        fun quantile(q: Float): Int {
            val n = (pixels.size * q).toInt().coerceAtLeast(1)
            var acc = 0
            for (i in 0..255) { acc += bins[i]; if (acc >= n) return i }
            return 255
        }
        val n = pixels.size.toFloat()
        return LightSample(sum / n, quantile(0.10f), quantile(0.90f),
            centerSum.toFloat() / centerN, (sum - centerSum).toFloat() / (pixels.size - centerN),
            dark / n, bright / n, sat / n)
    }

    fun classify(s: LightSample, exposureNs: Long, iso: Int, aperture: Float): LightProfile {
        if (exposureNs <= 0L || iso <= 0 || !s.mean.isFinite()) return LightProfile.UNKNOWN
        // Produto exposição×ISO (normalizado em f/1.8) é um indicador, não um luxímetro.
        val f = if (aperture.isFinite() && aperture > 0f) aperture else 1.8f
        val load = exposureNs / 1_000_000.0 * (iso / 100.0) * (1.8 / f).pow(2.0)
        val range = s.p90 - s.p10
        if (s.mean < 2f && s.p90 < 4 && load < 180.0) return LightProfile.UNKNOWN
        if (s.saturatedFraction > 0.22f && s.darkFraction > 0.16f && range > 90)
            return LightProfile.MIXED
        if (range > 110 && s.brightFraction > 0.14f &&
            s.centerMean + 28f < s.outerMean && s.centerMean < 125f)
            return LightProfile.BACKLIGHT
        if (load > 180.0 || (load > 35.0 && (s.darkFraction > 0.60f || s.mean < 50f)))
            return LightProfile.DARK
        return if (load < 12.0) LightProfile.OUTDOOR else LightProfile.INDOOR
    }

    /** A escolha manual de EV forte não deve ser compensada pelo automático. */
    fun bias(profile: LightProfile, enabled: Boolean, manualEv: Float): Float =
        if (!enabled || !manualEv.isFinite() || abs(manualEv) > 0.4f) 0f
        else profile.biasEv.coerceIn(-0.30f, 0.30f)

    /** Em foto unica, evite a subexposicao usada para HDR de varios quadros. */
    fun singleUnder(configuredEv: Float, profile: LightProfile, enabled: Boolean): Float =
        if (!enabled || !configuredEv.isFinite()) 0f
        else when (profile) {
            LightProfile.OUTDOOR, LightProfile.BACKLIGHT, LightProfile.MIXED -> configuredEv.coerceIn(0f, 0.30f)
            else -> 0f
        }

    fun hdrUnder(configuredEv: Float, profile: LightProfile, enabled: Boolean): Float =
        if (!enabled) configuredEv else (configuredEv + profile.hdrDeltaEv).coerceIn(0f, 2f)
}

/** Primeiro resultado útil é imediato; mudanças posteriores requerem dois resultados consecutivos. */
class LightProfileTracker {
    var current: LightProfile = LightProfile.UNKNOWN
        private set
    private var candidate = LightProfile.UNKNOWN
    private var matches = 0
    fun update(next: LightProfile): LightProfile {
        if (next == LightProfile.UNKNOWN) return current
        if (current == LightProfile.UNKNOWN) { current = next; candidate = next; matches = 0; return current }
        if (next == current) { candidate = current; matches = 0; return current }
        if (next != candidate) { candidate = next; matches = 1 } else matches++
        if (matches >= 2) { current = next; matches = 0 }
        return current
    }
    fun reset() { current = LightProfile.UNKNOWN; candidate = current; matches = 0 }
}
