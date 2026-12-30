package com.aurora.cam.studio

import android.graphics.Bitmap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Non-destructive selective lighting. The centre is stored in the original oriented-by-EXIF
 * photo, before the user's mirror/rotation/crop; radius is a fraction of its shorter edge.
 */
data class LocalLight(
    val x: Float, val y: Float, val radius: Float,
    val exposure: Float = 0.7f, val strength: Float = 1f
)

data class LightMarker(val x: Float, val y: Float, val radiusInShortEdge: Float)

internal data class ProjectedLight(val x: Float, val y: Float, val radius: Float)

internal class LocalLightGeometry(
    sourceW: Int, sourceH: Int, rotation: Int, private val mirror: Boolean,
    aspect: Float?, panX: Float, panY: Float
) {
    private val turns = ((rotation / 90) % 4 + 4) % 4
    private val w = if (turns % 2 == 0) sourceW else sourceH
    private val h = if (turns % 2 == 0) sourceH else sourceW
    private val short = min(w, h).toFloat()
    private val cw: Int
    private val ch: Int
    private val left: Int
    private val top: Int

    init {
        var cW = w
        var cH = h
        if (aspect != null && aspect > 0f && aspect.isFinite()) {
            cH = (w / aspect).roundToInt().coerceAtLeast(1)
            if (cH > h) {
                cH = h
                cW = (h * aspect).roundToInt().coerceAtLeast(1)
            }
        }
        cw = cW.coerceIn(1, w); ch = cH.coerceIn(1, h)
        left = ((w - cw) * panX).roundToInt().coerceIn(0, w - cw)
        top = ((h - ch) * panY).roundToInt().coerceIn(0, h - ch)
    }

    fun sourcePoint(x: Float, y: Float): Pair<Float, Float> {
        val a = (left + x.coerceIn(0f, 1f) * cw) / w
        val b = (top + y.coerceIn(0f, 1f) * ch) / h
        val (mx, sy) = when (turns) {
            1 -> b to (1f - a)
            2 -> (1f - a) to (1f - b)
            3 -> (1f - b) to a
            else -> a to b
        }
        return (if (mirror) 1f - mx else mx) to sy
    }

    fun newLight(x: Float, y: Float, visibleRadius: Float): LocalLight {
        val (sx, sy) = sourcePoint(x, y)
        return LocalLight(sx, sy, (visibleRadius * min(cw, ch) / short).coerceIn(0.005f, 1f))
    }

    fun visibleRadius(l: LocalLight): Float = l.radius * short / min(cw, ch)

    fun withVisibleRadius(l: LocalLight, r: Float): LocalLight =
        l.copy(radius = (r * min(cw, ch) / short).coerceIn(0.005f, 1f))

    fun project(l: LocalLight): ProjectedLight {
        val mx = if (mirror) 1f - l.x else l.x
        val (a, b) = when (turns) {
            1 -> (1f - l.y) to mx
            2 -> (1f - mx) to (1f - l.y)
            3 -> l.y to (1f - mx)
            else -> mx to l.y
        }
        return ProjectedLight(a * w - left, b * h - top, l.radius * short)
    }

    fun marker(l: LocalLight): LightMarker {
        val p = project(l)
        return LightMarker(p.x / cw, p.y / ch, p.radius / min(cw, ch))
    }
}

/** Local exposure in linear-light RGB, with a smooth feather, no edits outside the mask. */
internal object LocalLighting {
    const val MAX_POINTS = 16
    private const val TABLE_MAX = 4096
    private val intoLinear = FloatArray(256) { i ->
        val v = i / 255f
        if (v <= 0.04045f) v / 12.92f else ((v + .055f) / 1.055f).pow(2.4f)
    }
    private val intoSrgb = IntArray(TABLE_MAX + 1) { i ->
        val v = i.toFloat() / TABLE_MAX
        ((if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - .055f) * 255f).roundToInt().coerceIn(0, 255)
    }

    /** [d2] is squared distance / squared radius. Smoothstep in squared radius avoids sqrt. */
    fun weight(d2: Float): Float {
        val t = (1f - d2).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun change(pixel: Int, gain: Float): Int {
        if (gain == 1f) return pixel
        fun lit(v: Int): Int = intoSrgb[(intoLinear[v] * gain * TABLE_MAX).roundToInt().coerceIn(0, TABLE_MAX)]
        return (pixel and (0xff shl 24)) or (lit((pixel ushr 16) and 255) shl 16) or
            (lit((pixel ushr 8) and 255) shl 8) or lit(pixel and 255)
    }

    /** Uses one cropped row at a time; avoids an extra full-frame array during full export. */
    fun apply(src: Bitmap, geometry: LocalLightGeometry, lights: List<LocalLight>): Bitmap {
        val active = lights.take(MAX_POINTS).filter {
            it.x.isFinite() && it.y.isFinite() && it.radius.isFinite() && it.radius > 0f &&
                it.exposure.isFinite() && it.exposure != 0f && it.strength.isFinite() && it.strength > 0f
        }
        if (active.isEmpty()) return src
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        for (l in active) {
            val p = geometry.project(l)
            val x0 = floor(p.x - p.radius).toInt().coerceIn(0, out.width)
            val x1 = ceil(p.x + p.radius).toInt().coerceIn(0, out.width)
            val y0 = floor(p.y - p.radius).toInt().coerceIn(0, out.height)
            val y1 = ceil(p.y + p.radius).toInt().coerceIn(0, out.height)
            if (x1 <= x0 || y1 <= y0) continue
            val width = x1 - x0
            val row = IntArray(width)
            val gainDelta = (2f.pow(l.exposure.coerceIn(-3f, 3f)) - 1f) * l.strength.coerceIn(0f, 1f)
            val rr = p.radius * p.radius
            for (y in y0 until y1) {
                out.getPixels(row, 0, width, x0, y, width, 1)
                val dy = y + .5f - p.y
                for (i in row.indices) {
                    val dx = x0 + i + .5f - p.x
                    val amount = weight((dx * dx + dy * dy) / rr)
                    if (amount > 0f) row[i] = change(row[i], 1f + gainDelta * amount)
                }
                out.setPixels(row, 0, width, x0, y, width, 1)
            }
        }
        return out
    }
}
