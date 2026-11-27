package com.aurora.cam.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable

/** Tema Y2K do app: rosa choque, lilás, azul-bebê, vidro roxo e cromado. */
object Y2K {
    val PINK = Color.rgb(255, 79, 184)
    val LILAC = Color.rgb(185, 139, 255)
    val BABY = Color.rgb(143, 216, 255)
    val LIME = Color.rgb(215, 255, 94)
    val DEEP = Color.rgb(18, 7, 31)
    val DIM = Color.rgb(215, 198, 255)

    private fun d(ctx: Context, v: Float) = v * ctx.resources.displayMetrics.density

    /** Chip em pílula: selecionado = degradê rosa→lilás; normal = vidro com borda lilás. */
    fun chip(ctx: Context, on: Boolean, radius: Float = 18f) = if (on) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(PINK, LILAC)).apply {
        cornerRadius = d(ctx, radius); setStroke(d(ctx, 1f).toInt(), Color.argb(150, 255, 255, 255)) }
    else GradientDrawable().apply { cornerRadius = d(ctx, radius); setColor(Color.argb(46, 255, 255, 255)); setStroke(d(ctx, 1f).toInt(), Color.argb(120, 185, 139, 255)) }

    /** Botão principal: degradê rosa→lilás→azul-bebê. */
    fun primary(ctx: Context) = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(PINK, LILAC, BABY)).apply {
        cornerRadius = d(ctx, 20f); setStroke(d(ctx, 1f).toInt(), Color.argb(180, 255, 255, 255)) }

    /** Painel de vidro roxo com borda rosa. */
    fun panel(ctx: Context) = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.argb(235, 34, 13, 58), Color.argb(235, 14, 6, 32))).apply {
        cornerRadius = d(ctx, 22f); setStroke(d(ctx, 1f).toInt(), Color.argb(130, 255, 79, 184)) }

    /** Fundo das telas: roxo profundo com um brilho rosa embaixo. */
    fun screen() = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(DEEP, Color.rgb(28, 8, 40), Color.rgb(45, 10, 52)))

    private var title: Typeface? = null
    /** Fonte retrô arredondada para títulos (Shrikhand, OFL). */
    fun titleFont(ctx: Context): Typeface = title ?: try { Typeface.createFromAsset(ctx.assets, "fonts/Shrikhand-Regular.ttf") } catch (_: Exception) { Typeface.DEFAULT_BOLD }.also { title = it }
}
