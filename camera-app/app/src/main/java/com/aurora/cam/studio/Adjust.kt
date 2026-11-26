package com.aurora.cam.studio

import android.graphics.Bitmap
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Ajustes de luz e cor (valores -100..100), aplicados por pixel na CPU (foto e quadros de vídeo). */
data class Adjust(
    val exposure: Int = 0, val contrast: Int = 0, val highlights: Int = 0, val shadows: Int = 0,
    val whites: Int = 0, val blacks: Int = 0, val warmth: Int = 0, val tint: Int = 0,
    val saturation: Int = 0, val vibrance: Int = 0, val fade: Int = 0, val sharpness: Int = 0,
    val vignette: Int = 0, val grain: Int = 0,
) {
    val isIdentity get() = this.copy(vignette = 0, grain = 0) == Adjust()

    companion object {
        val FIELDS = listOf("Exposição", "Contraste", "Realces", "Sombras", "Brancos", "Pretos", "Temperatura", "Matiz",
            "Saturação", "Vibração", "Desbotado", "Nitidez", "Vinheta", "Grão")
    }

    fun get(i: Int) = when (i) { 0 -> exposure; 1 -> contrast; 2 -> highlights; 3 -> shadows; 4 -> whites; 5 -> blacks; 6 -> warmth
        7 -> tint; 8 -> saturation; 9 -> vibrance; 10 -> fade; 11 -> sharpness; 12 -> vignette; else -> grain }

    fun set(i: Int, v: Int) = when (i) { 0 -> copy(exposure = v); 1 -> copy(contrast = v); 2 -> copy(highlights = v); 3 -> copy(shadows = v)
        4 -> copy(whites = v); 5 -> copy(blacks = v); 6 -> copy(warmth = v); 7 -> copy(tint = v); 8 -> copy(saturation = v)
        9 -> copy(vibrance = v); 10 -> copy(fade = v); 11 -> copy(sharpness = v); 12 -> copy(vignette = v); else -> copy(grain = v) }

    /** Curva de tons (0..255 -> 0..255) igual para os 3 canais. */
    private fun curve(): IntArray {
        val ex = 2f.pow(exposure / 100f * 1.5f)
        return IntArray(256) { i ->
            var g = (i / 255f).pow(2.2f) * ex
            g = g.pow(1f / 2.2f).coerceIn(0f, 1.2f)
            g += shadows / 100f * 0.28f * exp(-((g - 0.18f) / 0.2f).let { it * it })
            g += highlights / 100f * 0.28f * exp(-((g - 0.85f) / 0.18f).let { it * it })
            val sw = ((g - 0.6f) / 0.4f).coerceIn(0f, 1f); g += whites / 100f * 0.15f * sw * sw * (3 - 2 * sw)
            val sb = 1f - (g / 0.4f).coerceIn(0f, 1f); g += blacks / 100f * 0.12f * sb * sb
            g = 0.5f + (g - 0.5f) * (1f + contrast / 100f * 0.5f)
            if (fade > 0) g = fade / 100f * 0.14f + g * (1f - fade / 100f * 0.14f)
            (g.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        }
    }

    /** Devolve uma cópia ajustada (ou a própria se nada mudar). */
    fun apply(src: Bitmap): Bitmap {
        if (isIdentity) return src
        val w = src.width; val h = src.height
        val px = IntArray(w * h); src.getPixels(px, 0, w, 0, 0, w, h)
        val lut = curve()
        val rG = 1f + warmth / 100f * 0.12f; val bG = 1f - warmth / 100f * 0.12f; val gG = 1f - tint / 100f * 0.08f
        val sat = 1f + saturation / 100f; val vib = vibrance / 100f
        val out = IntArray(w * h)
        IntStream.range(0, h).parallel().forEach { y ->
            for (x in 0 until w) {
                val i = y * w + x; val p = px[i]
                var r = lut[(p shr 16) and 255] * rG; var g = lut[(p shr 8) and 255] * gG; var b = lut[p and 255] * bG
                val l = 0.299f * r + 0.587f * g + 0.114f * b
                val s0 = (max(r, max(g, b)) - min(r, min(g, b))) / 255f
                val f = sat * (1f + vib * (1f - s0) * (if (vib > 0) 0.8f else 0.5f))
                r = l + (r - l) * f; g = l + (g - l) * f; b = l + (b - l) * f
                out[i] = (p and -0x1000000) or (r.toInt().coerceIn(0, 255) shl 16) or (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)
            }
        }
        if (sharpness > 0) {
            // nitidez: realça a diferença para a média 3x3 (só luminância, com limiar)
            val k = sharpness / 100f * 0.9f
            val res = out.copyOf()
            IntStream.range(1, h - 1).parallel().forEach { y ->
                for (x in 1 until w - 1) {
                    val i = y * w + x
                    fun lum(q: Int) = ((q shr 16) and 255) * 77 + ((q shr 8) and 255) * 150 + (q and 255) * 29 shr 8
                    var s = 0
                    for (dy in -1..1) for (dx in -1..1) s += lum(out[i + dy * w + dx])
                    val d0 = lum(out[i]) - s / 9f
                    if (abs(d0) < 2f) continue
                    val d = (d0 * k).toInt()
                    val q = out[i]
                    res[i] = (q and -0x1000000) or ((((q shr 16) and 255) + d).coerceIn(0, 255) shl 16) or ((((q shr 8) and 255) + d).coerceIn(0, 255) shl 8) or ((q and 255) + d).coerceIn(0, 255)
                }
            }
            return Bitmap.createBitmap(res, w, h, Bitmap.Config.ARGB_8888)
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }
}
