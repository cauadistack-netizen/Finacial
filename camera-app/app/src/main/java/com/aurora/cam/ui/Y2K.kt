package com.aurora.cam.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * Tema do app: desktop retrô dos anos 2000 (janelas com barra de título em degradê, botões
 * "gel" com brilho e relevo) + vaporwave (céu roxo→rosa, sol listrado, grade em perspectiva) +
 * girly pop (rosa choque, lilás, azul-bebê, brilhinhos). Tudo desenhado aqui.
 */
object Y2K {
    val PINK = Color.rgb(255, 79, 184)
    val LILAC = Color.rgb(185, 139, 255)
    val BABY = Color.rgb(143, 216, 255)
    val LIME = Color.rgb(215, 255, 94)
    val DEEP = Color.rgb(18, 7, 31)
    val DIM = Color.rgb(215, 198, 255)

    private fun d(ctx: Context, v: Float) = v * ctx.resources.displayMetrics.density

    /**
     * Botão "gel" de desktop: degradê vertical, faixa de brilho na metade de cima, luz no topo,
     * sombra embaixo e contorno escuro.
     */
    class Gel(private val dens: Float, private val top: Int, private val bottom: Int, private val stroke: Int, private val radius: Float, private val horizontal: IntArray? = null) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas) {
            val b = RectF(bounds); if (b.isEmpty) return
            val r = min(radius * dens, b.height() / 2)
            p.shader = if (horizontal != null) LinearGradient(b.left, 0f, b.right, 0f, horizontal, null, Shader.TileMode.CLAMP)
                else LinearGradient(0f, b.top, 0f, b.bottom, top, bottom, Shader.TileMode.CLAMP)
            p.style = Paint.Style.FILL
            c.drawRoundRect(b, r, r, p)
            // brilho "gel" na metade de cima
            val g = RectF(b.left + 2 * dens, b.top + 1.5f * dens, b.right - 2 * dens, b.top + b.height() * 0.5f)
            p.shader = LinearGradient(0f, g.top, 0f, g.bottom, Color.argb(120, 255, 255, 255), Color.argb(10, 255, 255, 255), Shader.TileMode.CLAMP)
            c.drawRoundRect(g, r * 0.8f, r * 0.8f, p)
            p.shader = null
            // relevo: luz em cima, sombra embaixo
            p.style = Paint.Style.STROKE; p.strokeWidth = dens
            p.color = Color.argb(150, 255, 255, 255); c.drawLine(b.left + r, b.top + 1.2f * dens, b.right - r, b.top + 1.2f * dens, p)
            p.color = Color.argb(110, 30, 0, 50); c.drawLine(b.left + r, b.bottom - 1.2f * dens, b.right - r, b.bottom - 1.2f * dens, p)
            p.color = stroke; c.drawRoundRect(RectF(b).apply { inset(0.5f * dens, 0.5f * dens) }, r, r, p)
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Chip: selecionado = gel rosa; normal = gel de vidro lilás escuro. */
    fun chip(ctx: Context, on: Boolean, radius: Float = 10f): Drawable = if (on)
        Gel(ctx.resources.displayMetrics.density, Color.rgb(255, 140, 214), Color.rgb(226, 40, 150), Color.rgb(120, 20, 90), radius)
    else Gel(ctx.resources.displayMetrics.density, Color.argb(215, 92, 58, 140), Color.argb(225, 42, 20, 74), Color.argb(200, 185, 139, 255), radius)

    /** Botão principal: gel rosa→lilás→azul-bebê. */
    fun primary(ctx: Context): Drawable = Gel(ctx.resources.displayMetrics.density, 0, 0, Color.rgb(110, 30, 120), 10f, intArrayOf(PINK, LILAC, BABY))

    /** Corpo de janela: vidro roxo com borda lilás em relevo. */
    fun panel(ctx: Context): Drawable = Gel(ctx.resources.displayMetrics.density, Color.argb(238, 40, 16, 66), Color.argb(238, 16, 6, 34), Color.argb(200, 185, 139, 255), 8f)

    /** Fundo vaporwave: céu roxo→rosa, sol listrado no horizonte, grade em perspectiva e estrelinhas pixel. */
    class Vapor : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas) {
            val w = bounds.width().toFloat(); val h = bounds.height().toFloat(); if (w <= 0f) return
            val hz = h * 0.8f
            p.shader = LinearGradient(0f, 0f, 0f, hz, intArrayOf(DEEP, Color.rgb(40, 10, 70), Color.rgb(110, 25, 110), Color.rgb(200, 60, 140)), floatArrayOf(0f, 0.45f, 0.8f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, hz, p)
            // sol listrado
            val sr = w * 0.28f; val sx = w * 0.5f
            c.save(); c.clipRect(0f, 0f, w, hz)
            p.shader = LinearGradient(0f, hz - sr, 0f, hz, Color.rgb(255, 220, 120), Color.rgb(255, 80, 170), Shader.TileMode.CLAMP)
            p.alpha = 150
            c.drawCircle(sx, hz, sr, p)
            p.shader = null; p.alpha = 255; p.color = Color.rgb(170, 45, 125)
            var y = hz - sr * 0.45f; var gap = 2f
            while (y < hz) { c.drawRect(sx - sr, y, sx + sr, y + gap * 1.6f, p); y += gap * 6; gap += 1.2f }
            c.restore()
            // chão com grade
            p.shader = LinearGradient(0f, hz, 0f, h, Color.rgb(45, 8, 60), DEEP, Shader.TileMode.CLAMP)
            c.drawRect(0f, hz, w, h, p); p.shader = null
            p.strokeWidth = max(1f, w / 400f); p.color = Color.argb(150, 255, 79, 184)
            for (i in -12..12) c.drawLine(sx + i * w * 0.02f, hz, sx + i * w * 0.16f, h, p)
            var k = 0f
            while (k < 1f) { val yy = hz + (h - hz) * k * k; c.drawLine(0f, yy, w, yy, p); k += 0.12f }
            // estrelinhas pixel (cruzinhas)
            p.color = Color.argb(200, 255, 255, 255)
            val u = max(2f, w / 300f)
            for (i in 0 until 26) {
                val fx = ((i * 0.6180339f) % 1f) * w; val fy = ((i * 0.3819f * 7) % 1f) * hz * 0.7f
                c.drawRect(fx, fy, fx + u, fy + u, p)
                if (i % 3 == 0) { c.drawRect(fx - u, fy, fx, fy + u, p); c.drawRect(fx + u, fy, fx + 2 * u, fy + u, p); c.drawRect(fx, fy - u, fx + u, fy, p); c.drawRect(fx, fy + u, fx + u, fy + 2 * u, p) }
            }
            // brilho rosa no horizonte
            p.shader = RadialGradient(sx, hz, w * 0.7f, Color.argb(90, 255, 79, 184), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            c.drawRect(0f, hz - w * 0.4f, w, hz + w * 0.3f, p); p.shader = null
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.OPAQUE
    }

    /** Fundo das telas. */
    fun screen(): Drawable = Vapor()

    private var title: Typeface? = null
    /** Fonte retrô arredondada para títulos (Shrikhand, OFL). */
    fun titleFont(ctx: Context): Typeface = title ?: try { Typeface.createFromAsset(ctx.assets, "fonts/Shrikhand-Regular.ttf") } catch (_: Exception) { Typeface.DEFAULT_BOLD }.also { title = it }

    private var pixel: Typeface? = null
    /** Fonte pixelada (Silkscreen, OFL) para barras de título e rótulos. */
    fun pixelFont(ctx: Context): Typeface = pixel ?: try { Typeface.createFromAsset(ctx.assets, "fonts/Silkscreen-Regular.ttf") } catch (_: Exception) { Typeface.MONOSPACE }.also { pixel = it }

    /** Barra de título de janela: degradê rosa→lilás→azul-bebê, ícone, título pixelado e _ □ ×. */
    private class TitleBar(ctx: Context, title: String, icon: PixelIcons.Kind?) : LinearLayout(ctx) {
        init {
            val dn = ctx.resources.displayMetrics.density
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((6 * dn).toInt(), (3 * dn).toInt(), (4 * dn).toInt(), (3 * dn).toInt())
            background = Gel(dn, 0, 0, Color.rgb(110, 30, 120), 7f, intArrayOf(PINK, LILAC, BABY))
            if (icon != null) addView(View(ctx).apply { background = PixelIcons.drawable(ctx, icon, 16) }, LayoutParams((16 * dn).toInt(), (16 * dn).toInt()).apply { marginEnd = (6 * dn).toInt() })
            addView(TextView(ctx).apply {
                text = title; textSize = 11f; setTextColor(Color.WHITE); typeface = pixelFont(ctx); isSingleLine = true
                setShadowLayer(1.5f * dn, dn, dn, Color.rgb(120, 30, 110))
            }, LayoutParams(0, -2, 1f))
            for (s in listOf("_", "□", "×")) addView(TextView(ctx).apply {
                text = s; textSize = 10f; gravity = Gravity.CENTER; setTextColor(if (s == "×") Color.WHITE else Color.rgb(110, 40, 120)); typeface = Typeface.DEFAULT_BOLD
                background = if (s == "×") Gel(dn, Color.rgb(255, 120, 150), Color.rgb(225, 40, 90), Color.rgb(120, 20, 60), 4f)
                    else Gel(dn, Color.rgb(255, 250, 255), Color.rgb(230, 210, 245), Color.rgb(140, 80, 150), 4f)
            }, LayoutParams((20 * dn).toInt(), (17 * dn).toInt()).apply { marginStart = (3 * dn).toInt() })
        }
    }

    /** Embrulha [content] numa janela retrô com barra de título. */
    fun window(ctx: Context, title: String, content: View, icon: PixelIcons.Kind? = null): LinearLayout {
        val dn = ctx.resources.displayMetrics.density
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = panel(ctx)
            setPadding((2 * dn).toInt(), (2 * dn).toInt(), (2 * dn).toInt(), (3 * dn).toInt())
            addView(TitleBar(ctx, title, icon), LinearLayout.LayoutParams(-1, (26 * dn).toInt()))
            val lp = content.layoutParams as? LinearLayout.LayoutParams
            addView(content, LinearLayout.LayoutParams(-1, lp?.height ?: -2, lp?.weight ?: 0f))
        }
    }
}
