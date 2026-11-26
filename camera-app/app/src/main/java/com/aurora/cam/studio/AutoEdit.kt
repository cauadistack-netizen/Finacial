package com.aurora.cam.studio

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONObject
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Modo automático e "estilo do feed": cada foto é primeiro NORMALIZADA (exposição, sombras,
 * altas luzes e balanço de branco medidos na própria foto) e depois recebe a MESMA receita
 * criativa — assim todas as fotos do perfil conversam entre si.
 */
object AutoEdit {
    /** Ajuste automático: mede a foto e corrige exposição, sombras, altas luzes e cor. */
    fun analyze(bmp: Bitmap): Adjust {
        val s = 160f / max(bmp.width, bmp.height)
        val sm = Bitmap.createScaledBitmap(bmp, max(8, (bmp.width * s).toInt()), max(8, (bmp.height * s).toInt()), true)
        val px = IntArray(sm.width * sm.height); sm.getPixels(px, 0, sm.width, 0, 0, sm.width, sm.height)
        if (sm !== bmp) sm.recycle()
        val hist = IntArray(256)
        var rs = 0.0; var gs = 0.0; var bs = 0.0; var n = 0
        for (p in px) {
            val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
            val l = (r * 77 + g * 150 + b * 29) shr 8
            hist[l]++
            if (l in 40..215) { rs += r; gs += g; bs += b; n++ }     // meio-tons: balanço de branco
        }
        fun pct(q: Float): Float { var acc = 0; val tot = px.size * q; for (i in 0..255) { acc += hist[i]; if (acc >= tot) return i / 255f }; return 1f }
        val p05 = pct(0.05f); val p50 = pct(0.5f); val p98 = pct(0.98f)
        // exposição: leva a mediana para ~0,42 (100 = 1,5 EV)
        val ev = (ln(0.42f / max(p50, 0.03f).toDouble()) / ln(2.0) * 2.2 * 0.5).toFloat()
        val exposure = (ev / 1.5f * 100f).roundToInt().coerceIn(-50, 60)
        val shadows = if (p05 < 0.06f) 35 else if (p05 < 0.12f) 18 else 0
        val highlights = if (p98 > 0.97f) -35 else if (p98 > 0.9f) -15 else 0
        val blacks = if (p05 > 0.15f) -12 else 0
        // balanço de branco "mundo cinza" com leve calor (favorece pele)
        var warmth = 0; var tint = 0
        if (n > 50) {
            val r = rs / n; val g = gs / n; val b = bs / n
            warmth = (((b - r) / max(g, 1.0)) * 120).roundToInt().coerceIn(-35, 35) + 6
            tint = (((g - (r + b) / 2) / max(g, 1.0)) * 150).roundToInt().coerceIn(-25, 25)
        }
        return Adjust(exposure = exposure, contrast = 6, highlights = highlights, shadows = shadows, blacks = blacks,
            warmth = warmth, tint = tint, vibrance = 15, sharpness = 15)
    }

    // ------------------------------------------------------------------ estilo do feed

    class FeedStyle(val look: String, val strength: Float, val creative: Adjust)

    /** Parte "criativa" de um ajuste (o que deve se repetir em todas as fotos). */
    fun creativePart(a: Adjust) = Adjust(contrast = a.contrast, warmth = a.warmth, tint = a.tint, saturation = a.saturation,
        vibrance = a.vibrance, fade = a.fade, sharpness = a.sharpness, vignette = a.vignette, grain = a.grain, highlights = a.highlights, shadows = a.shadows)

    /** Normalização da foto + receita criativa = aparência igual em todo o feed. */
    fun combine(norm: Adjust, cr: Adjust) = Adjust(
        exposure = norm.exposure, contrast = (norm.contrast + cr.contrast).coerceIn(-100, 100),
        highlights = (norm.highlights + cr.highlights).coerceIn(-100, 100), shadows = (norm.shadows + cr.shadows).coerceIn(-100, 100),
        whites = norm.whites, blacks = norm.blacks, warmth = (norm.warmth + cr.warmth).coerceIn(-100, 100), tint = (norm.tint + cr.tint).coerceIn(-100, 100),
        saturation = cr.saturation, vibrance = (norm.vibrance + cr.vibrance).coerceIn(-100, 100), fade = cr.fade,
        sharpness = max(norm.sharpness, cr.sharpness), vignette = cr.vignette, grain = cr.grain)

    fun save(ctx: Context, st: FeedStyle) {
        val a = st.creative
        val j = JSONObject().put("look", st.look).put("strength", st.strength.toDouble())
            .put("adj", (0 until Adjust.FIELDS.size).joinToString(",") { a.get(it).toString() })
        ctx.getSharedPreferences("feed", Context.MODE_PRIVATE).edit().putString("style", j.toString()).apply()
    }

    fun load(ctx: Context): FeedStyle? = try {
        val j = JSONObject(ctx.getSharedPreferences("feed", Context.MODE_PRIVATE).getString("style", null) ?: return null)
        var a = Adjust()
        j.getString("adj").split(",").forEachIndexed { i, v -> a = a.set(i, v.toInt()) }
        FeedStyle(j.getString("look"), j.getDouble("strength").toFloat(), a)
    } catch (_: Exception) { null }
}
