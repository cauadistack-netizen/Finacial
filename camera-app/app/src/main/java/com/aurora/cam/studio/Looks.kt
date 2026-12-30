package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import java.util.Calendar
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** Filtro aesthetic: cor + grão + brilho difuso + luz vazando + vinheta + animações de época. */
data class Look(
    val name: String,
    val matrix: ColorMatrix?,
    val grain: Float = 0f,
    val glow: Float = 0f,
    val glowTint: Int = Color.WHITE,
    val vignette: Float = 0f,
    val leak: Int = 0,
    val date: Boolean = false,
    val vhs: Boolean = false,
    val rgbSplit: Float = 0f,
    val border: Int = 0,
    val category: String = "Clássicos",
    // ---- animações
    /** cintilação de projetor (brilho oscilando a cada quadro) */
    val flicker: Float = 0f,
    /** poeira, fios e arranhões de filme */
    val dust: Float = 0f,
    /** imagem "dançando" no rolo (gate weave) */
    val weave: Float = 0f,
    /** bolhas de luz flutuando (quantidade) e cor */
    val bokeh: Int = 0,
    val bokehTint: Int = Color.WHITE,
    /** brilhos piscando (quantidade) */
    val sparkle: Int = 0,
    /** faixa de luz passando na diagonal */
    val sweep: Float = 0f,
    /** reflexo holográfico de arco-íris passando */
    val rainbow: Float = 0f,
    /** "● REC" + timecode de filmadora */
    val rec: Boolean = false,
    /** lasers de festa */
    val laser: Float = 0f,
    /** brilho difuso pulsando */
    val pulse: Float = 0f,
    // ---- pixel art
    /** pixels na largura (0 = foto normal) */
    val pixel: Int = 0,
    /** paleta (PixelArt.PALETTES) e pontilhado */
    val palette: Int = 0,
    val dither: Boolean = false,
    /** resolução subindo em degraus ("carregando") */
    val pixelAnim: Boolean = false,
    /** corações/estrelas pixelados subindo */
    val pixFloat: Int = 0,
    /** janelinhas pop-up retrô */
    val popups: Boolean = false,
    /** barra "carregando" */
    val loadBar: Boolean = false,
    /** a foto vira uma janela de desktop retrô com este título */
    val window: String? = null,
)

object Looks {
    private fun cm(vararg ops: (ColorMatrix) -> Unit) = ColorMatrix().also { m -> ops.forEach { it(m) } }
    private fun sat(s: Float): (ColorMatrix) -> Unit = { m -> m.postConcat(ColorMatrix().apply { setSaturation(s) }) }
    private fun gain(r: Float, g: Float, b: Float): (ColorMatrix) -> Unit = { m -> m.postConcat(ColorMatrix().apply { setScale(r, g, b, 1f) }) }
    /** Contraste em torno do meio-tom + brilho (em 0..255). */
    private fun contrast(c: Float, bright: Float = 0f): (ColorMatrix) -> Unit = { m ->
        val t = 128f * (1 - c) + bright
        m.postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f)))
    }
    /** Pretos "lavados" (filme): out = in*(1-f) + f*cor. */
    private fun fade(f: Float, r: Int = 40, g: Int = 35, b: Int = 45): (ColorMatrix) -> Unit = { m ->
        m.postConcat(ColorMatrix(floatArrayOf(1 - f, 0f, 0f, 0f, f * r, 0f, 1 - f, 0f, 0f, f * g, 0f, 0f, 1 - f, 0f, f * b, 0f, 0f, 0f, 1f, 0f)))
    }
    private fun sepia(): (ColorMatrix) -> Unit = { m ->
        m.postConcat(ColorMatrix(floatArrayOf(0.393f, 0.769f, 0.189f, 0f, 0f, 0.349f, 0.686f, 0.168f, 0f, 0f, 0.272f, 0.534f, 0.131f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
    }

    private fun hue(deg: Float): (ColorMatrix) -> Unit = { m -> m.postConcat(ColorMatrix().apply {
        val r = Math.toRadians(deg.toDouble()); val c = kotlin.math.cos(r).toFloat(); val sn = kotlin.math.sin(r).toFloat()
        set(floatArrayOf(
            0.213f + c * 0.787f - sn * 0.213f, 0.715f - c * 0.715f - sn * 0.715f, 0.072f - c * 0.072f + sn * 0.928f, 0f, 0f,
            0.213f - c * 0.213f + sn * 0.143f, 0.715f + c * 0.285f + sn * 0.140f, 0.072f - c * 0.072f - sn * 0.283f, 0f, 0f,
            0.213f - c * 0.213f - sn * 0.787f, 0.715f - c * 0.715f + sn * 0.715f, 0.072f + c * 0.928f + sn * 0.072f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f)) }) }
    /** Sombras tingidas (split toning simples): soma cor nos escuros via deslocamento. */
    private fun tintShadows(r: Int, g: Int, b: Int, k: Float): (ColorMatrix) -> Unit = { m ->
        m.postConcat(ColorMatrix(floatArrayOf(1 - k, 0f, 0f, 0f, r * k, 0f, 1 - k, 0f, 0f, g * k, 0f, 0f, 1 - k, 0f, b * k, 0f, 0f, 0f, 1f, 0f))) }

    val CATEGORIES = listOf("Filme", "Y2K", "Pixel", "VHS", "Dreamy", "Cinema", "Clean", "Festa", "Glam")
    private const val PX = "Pixel"
    private const val F = "Filme"; private const val Y = "Y2K"; private const val V = "VHS"; private const val D = "Dreamy"
    private const val C = "Cinema"; private const val L = "Clean"; private const val P = "Festa"; private const val G = "Glam"
    private val PINK = Color.rgb(255, 150, 210); private val GOLD = Color.rgb(255, 205, 120); private val CYAN = Color.rgb(90, 220, 255)

    val ALL = listOf(
        Look("Original", null, category = L),
        // ---- Pixel art (desktop retrô, vaporwave, girly)
        Look("8-bit", cm(contrast(1.12f), sat(1.2f)), category = PX, pixel = 96),
        Look("Game Boy", null, category = PX, pixel = 120, palette = 1, dither = true, vignette = 0.15f),
        Look("Pixel vaporwave", cm(contrast(1.1f)), category = PX, pixel = 110, palette = 2, dither = true, vhs = true),
        Look("Pixel girly", null, category = PX, pixel = 104, palette = 3, dither = true, pixFloat = 10),
        Look("16 bits suave", null, category = PX, pixel = 150, palette = 6, dither = true),
        Look("Arcade", null, category = PX, pixel = 84, palette = 4, dither = true),
        Look("1-bit rosa", null, category = PX, pixel = 170, palette = 5, dither = true),
        Look("Carregando…", cm(sat(1.1f)), category = PX, pixelAnim = true, loadBar = true),
        Look("cute.exe", cm(fade(0.06f, 70, 40, 80), sat(1.08f), gain(1.04f, 0.98f, 1.06f)), category = PX, popups = true, pixFloat = 6, glow = 0.2f, glowTint = PINK),
        Look("Janela retrô", cm(contrast(1.04f), sat(1.05f)), category = PX, window = "photo_dump.jpg", sparkle = 6),
        Look("Corações pixel", cm(fade(0.05f, 80, 40, 70), gain(1.05f, 0.97f, 1.03f)), category = PX, pixFloat = 18, glow = 0.25f, glowTint = PINK),
        Look("Desktop vaporwave", cm(tintShadows(60, 20, 110, 0.18f), gain(1.05f, 0.95f, 1.1f), sat(1.15f)), category = PX, window = "ａｅｓｔｈｅｔｉｃ.bmp", pixel = 220, palette = 2, dither = false, vhs = true, rgbSplit = 0.002f),
        // ---- Filme
        Look("Filme 35mm", cm(fade(0.12f, 50, 40, 30), gain(1.06f, 1.0f, 0.9f), contrast(1.05f), sat(0.92f)), grain = 0.45f, vignette = 0.3f, leak = Color.rgb(255, 120, 40), category = F, flicker = 0.25f, dust = 0.35f, weave = 0.2f),
        Look("Filme quente 400", cm(fade(0.08f, 60, 45, 30), gain(1.08f, 1.0f, 0.86f), sat(1.05f)), grain = 0.4f, vignette = 0.25f, leak = Color.rgb(255, 140, 60), category = F, flicker = 0.2f, dust = 0.25f, weave = 0.15f),
        Look("Filme frio 200", cm(fade(0.08f, 35, 45, 55), gain(0.95f, 1.02f, 1.08f), sat(0.9f)), grain = 0.35f, vignette = 0.25f, category = F, flicker = 0.2f, dust = 0.25f, weave = 0.15f),
        Look("Cine tungstênio 800", cm(tintShadows(20, 60, 80, 0.12f), gain(0.95f, 1.0f, 1.1f), contrast(1.1f)), grain = 0.45f, glow = 0.35f, glowTint = Color.rgb(255, 90, 70), vignette = 0.3f, category = F, flicker = 0.2f, weave = 0.15f),
        Look("Filme vencido", cm(hue(-12f), fade(0.2f, 80, 40, 70), sat(0.85f), contrast(0.95f)), grain = 0.5f, vignette = 0.35f, leak = Color.rgb(255, 60, 120), category = F, flicker = 0.4f, dust = 0.5f, weave = 0.3f),
        Look("Super 8", cm(gain(1.1f, 1.0f, 0.82f), contrast(1.12f), sat(0.95f), fade(0.1f, 60, 40, 20)), grain = 0.6f, vignette = 0.6f, leak = Color.rgb(255, 120, 30), category = F, flicker = 0.7f, dust = 0.7f, weave = 0.6f),
        Look("P&B granulado", cm(sat(0f), contrast(1.2f), fade(0.06f)), grain = 0.65f, vignette = 0.4f, category = F, flicker = 0.4f, dust = 0.6f, weave = 0.3f),
        Look("Polaroid", cm(fade(0.14f, 60, 50, 45), gain(1.04f, 1.02f, 0.95f), sat(0.9f)), grain = 0.2f, glow = 0.2f, border = Color.rgb(250, 248, 240), category = F, flicker = 0.1f),
        Look("Instantânea fria", cm(fade(0.16f, 40, 60, 70), gain(0.96f, 1.03f, 1.06f), sat(0.85f)), grain = 0.25f, glow = 0.15f, border = Color.rgb(248, 248, 246), category = F, flicker = 0.1f),
        Look("Sépia", cm(sepia(), contrast(1.05f), fade(0.08f)), grain = 0.35f, vignette = 0.35f, category = F, flicker = 0.35f, dust = 0.5f, weave = 0.25f),
        // ---- Y2K
        Look("Y2K digicam", cm(contrast(1.18f, 6f), gain(0.96f, 1.0f, 1.1f), sat(1.15f)), grain = 0.25f, glow = 0.15f, vignette = 0.25f, date = true, category = Y, sparkle = 4),
        Look("Flash de festa", cm(contrast(1.25f, 10f), gain(0.98f, 1.0f, 1.06f), sat(1.1f)), grain = 0.2f, vignette = 0.45f, date = true, category = Y, flicker = 0.3f, sparkle = 6),
        Look("Webcam 2006", cm(sat(0.75f), gain(0.95f, 1.05f, 0.95f), contrast(0.95f, 6f)), grain = 0.45f, rgbSplit = 0.002f, category = Y, flicker = 0.15f),
        Look("CCD azul", cm(gain(0.92f, 1.0f, 1.12f), contrast(1.08f, 12f), sat(1.05f)), grain = 0.2f, glow = 0.2f, glowTint = CYAN, date = true, category = Y, sparkle = 5),
        Look("Rosa MySpace", cm(gain(1.08f, 0.94f, 1.06f), sat(1.3f), contrast(1.1f)), glow = 0.35f, glowTint = PINK, vignette = 0.4f, category = Y, sparkle = 8, pulse = 0.3f),
        Look("Celular antigo", cm(contrast(0.9f, 8f), sat(0.85f), fade(0.1f)), grain = 0.55f, category = Y, flicker = 0.1f),
        Look("Cybershot", cm(contrast(1.15f), sat(1.25f), gain(1.0f, 1.02f, 1.04f)), grain = 0.15f, date = true, category = Y),
        // ---- VHS
        Look("VHS 2000", cm(fade(0.1f), contrast(1.1f), sat(1.25f), gain(1.05f, 0.98f, 1.0f)), grain = 0.35f, vignette = 0.3f, vhs = true, rgbSplit = 0.003f, category = V, flicker = 0.15f),
        Look("Filmadora 90", cm(fade(0.12f), sat(1.15f), gain(1.04f, 1.0f, 0.95f)), grain = 0.4f, vignette = 0.3f, rgbSplit = 0.003f, category = V, rec = true, flicker = 0.2f),
        Look("TV de tubo", cm(contrast(1.15f), sat(1.2f)), grain = 0.3f, vignette = 0.6f, vhs = true, rgbSplit = 0.005f, category = V, flicker = 0.3f, glow = 0.2f),
        Look("Fita gasta", cm(fade(0.18f, 50, 40, 60), sat(0.9f), hue(8f)), grain = 0.5f, vignette = 0.4f, vhs = true, rgbSplit = 0.007f, category = V, flicker = 0.5f, weave = 0.4f),
        Look("Fliperama", cm(sat(1.5f), contrast(1.2f)), glow = 0.4f, glowTint = Color.rgb(255, 60, 220), vignette = 0.5f, vhs = true, rgbSplit = 0.004f, category = V, pulse = 0.4f),
        // ---- Dreamy
        Look("Dreamy", cm(contrast(0.92f, 10f), gain(1.05f, 0.97f, 1.05f), sat(1.05f)), grain = 0.1f, glow = 0.55f, glowTint = Color.rgb(255, 190, 230), vignette = 0.15f, category = D, bokeh = 8, bokehTint = PINK),
        Look("Névoa pêssego", cm(contrast(0.9f, 14f), gain(1.08f, 0.98f, 0.92f), sat(0.95f)), glow = 0.5f, glowTint = Color.rgb(255, 200, 160), category = D, bokeh = 6, bokehTint = Color.rgb(255, 210, 170), pulse = 0.2f),
        Look("Lavanda", cm(gain(1.0f, 0.95f, 1.1f), contrast(0.94f, 10f), sat(0.9f)), glow = 0.45f, glowTint = Color.rgb(200, 170, 255), category = D, bokeh = 7, bokehTint = Color.rgb(210, 180, 255)),
        Look("Algodão-doce", cm(gain(1.06f, 0.96f, 1.08f), contrast(0.92f, 12f), sat(1.1f)), glow = 0.5f, glowTint = PINK, category = D, bokeh = 10, bokehTint = Color.rgb(170, 210, 255), sparkle = 5),
        Look("Anjo", cm(contrast(0.9f, 20f), sat(0.85f), gain(1.03f, 1.02f, 1.0f)), glow = 0.7f, glowTint = Color.WHITE, category = D, sparkle = 10, pulse = 0.3f),
        Look("Pastel", cm(fade(0.15f, 70, 60, 75), sat(0.8f), contrast(0.92f, 10f)), glow = 0.3f, glowTint = Color.rgb(255, 220, 240), category = D, bokeh = 5, bokehTint = Color.rgb(200, 240, 230)),
        Look("Rosé", cm(gain(1.08f, 0.95f, 1.04f), contrast(0.97f, 8f), sat(1.05f)), glow = 0.35f, glowTint = Color.rgb(255, 170, 200), grain = 0.15f, category = D, bokeh = 6, bokehTint = PINK),
        Look("Sonho de verão", cm(gain(1.1f, 1.0f, 0.88f), contrast(0.95f, 10f), sat(1.1f)), glow = 0.45f, glowTint = GOLD, leak = Color.rgb(255, 170, 80), category = D, sweep = 0.4f),
        // ---- Cinema
        Look("Teal & laranja", cm(tintShadows(0, 70, 90, 0.1f), gain(1.08f, 1.0f, 0.92f), contrast(1.1f), sat(1.1f)), grain = 0.2f, vignette = 0.35f, category = C, weave = 0.1f),
        Look("Moody", cm(contrast(1.15f, -10f), sat(0.75f), tintShadows(20, 30, 40, 0.1f)), grain = 0.35f, vignette = 0.5f, category = C, flicker = 0.1f),
        Look("Noir", cm(sat(0f), contrast(1.3f, -6f)), grain = 0.4f, vignette = 0.45f, category = C, flicker = 0.2f, dust = 0.2f),
        Look("Bleach", cm(sat(0.45f), contrast(1.35f)), grain = 0.3f, vignette = 0.3f, category = C),
        Look("Matte", cm(fade(0.2f, 30, 30, 35), contrast(0.95f), sat(0.9f)), grain = 0.2f, category = C),
        Look("Golden hour", cm(gain(1.12f, 1.0f, 0.82f), contrast(1.05f, 4f), sat(1.1f)), glow = 0.35f, glowTint = Color.rgb(255, 200, 120), leak = Color.rgb(255, 160, 60), vignette = 0.2f, category = C, sweep = 0.3f),
        Look("Hora azul", cm(gain(0.9f, 0.98f, 1.15f), contrast(1.05f), sat(1.0f)), glow = 0.3f, glowTint = CYAN, vignette = 0.3f, category = C, bokeh = 5, bokehTint = CYAN),
        Look("Euforia roxa", cm(hue(-15f), gain(1.05f, 0.9f, 1.15f), sat(1.3f), contrast(1.1f)), glow = 0.45f, glowTint = Color.rgb(200, 90, 255), vignette = 0.4f, category = C, sparkle = 8, bokeh = 6, bokehTint = Color.rgb(220, 120, 255)),
        Look("Neon noturno", cm(gain(0.95f, 0.95f, 1.12f), sat(1.35f), contrast(1.15f)), glow = 0.5f, glowTint = Color.rgb(255, 60, 200), vignette = 0.45f, rgbSplit = 0.003f, category = C, bokeh = 9, bokehTint = CYAN),
        Look("Verde Hong Kong", cm(gain(0.95f, 1.08f, 0.92f), contrast(1.1f), sat(1.1f), fade(0.06f, 20, 40, 20)), grain = 0.35f, vignette = 0.4f, category = C, flicker = 0.25f, weave = 0.2f),
        Look("Vermelho paixão", cm(gain(1.12f, 0.92f, 0.92f), contrast(1.12f), sat(1.15f)), glow = 0.35f, glowTint = Color.rgb(255, 60, 80), vignette = 0.45f, category = C, pulse = 0.25f),
        // ---- Clean
        Look("Clean girl", cm(contrast(0.95f, 14f), gain(1.04f, 1.0f, 0.95f), sat(0.95f)), glow = 0.25f, glowTint = Color.rgb(255, 235, 215), category = L),
        Look("Brilho suave", cm(contrast(0.97f, 10f), sat(1.0f)), glow = 0.35f, category = L, sweep = 0.15f),
        Look("Claro e arejado", cm(contrast(0.9f, 22f), sat(0.9f), gain(1.0f, 1.01f, 1.03f)), glow = 0.2f, category = L),
        Look("Pele quente", cm(gain(1.06f, 1.0f, 0.93f), contrast(1.02f, 6f), sat(1.05f)), glow = 0.15f, glowTint = GOLD, category = L),
        Look("Natural vivo", cm(contrast(1.06f), sat(1.18f)), category = L),
        Look("Minimal", cm(sat(0.7f), contrast(0.95f, 16f)), category = L),
        Look("Indie", cm(fade(0.18f, 35, 45, 40), gain(0.97f, 1.04f, 0.95f), sat(0.8f)), grain = 0.3f, vignette = 0.2f, category = L),
        Look("Lomo", cm(sat(1.4f), contrast(1.2f), gain(1.0f, 1.05f, 0.95f)), vignette = 0.6f, category = L),
        // ---- Festa
        Look("Disco", cm(sat(1.3f), contrast(1.1f)), glow = 0.45f, glowTint = Color.rgb(255, 200, 255), vignette = 0.4f, category = P, sparkle = 12, bokeh = 10, bokehTint = Color.rgb(255, 120, 220), rainbow = 0.3f),
        Look("Clube neon", cm(gain(1.0f, 0.9f, 1.12f), sat(1.4f), contrast(1.15f)), glow = 0.5f, glowTint = Color.rgb(255, 40, 200), vignette = 0.5f, rgbSplit = 0.004f, category = P, pulse = 0.6f, laser = 0.5f),
        Look("Strobo", cm(contrast(1.3f), sat(1.1f)), vignette = 0.4f, category = P, flicker = 1f),
        Look("Laser rosa", cm(gain(1.06f, 0.92f, 1.06f), sat(1.2f)), glow = 0.35f, glowTint = PINK, vignette = 0.45f, category = P, laser = 1f),
        Look("Glitter", cm(contrast(1.08f, 4f), sat(1.15f)), glow = 0.6f, glowTint = Color.rgb(255, 230, 255), grain = 0.2f, vignette = 0.2f, category = P, sparkle = 16, pulse = 0.3f),
        Look("Cyber", cm(contrast(1.15f), gain(0.9f, 1.0f, 1.15f), sat(1.3f)), glow = 0.3f, glowTint = Color.rgb(255, 60, 220), vignette = 0.35f, rgbSplit = 0.004f, leak = Color.rgb(0, 220, 255), category = P, pulse = 0.3f),
        // ---- Glam
        Look("Diamante", cm(gain(0.98f, 1.0f, 1.06f), contrast(1.08f, 6f)), glow = 0.4f, glowTint = Color.rgb(220, 240, 255), category = G, sparkle = 14, sweep = 0.35f),
        Look("Champanhe", cm(gain(1.08f, 1.02f, 0.88f), contrast(1.02f, 8f)), glow = 0.45f, glowTint = GOLD, category = G, bokeh = 10, bokehTint = GOLD, sparkle = 6),
        Look("Bokeh dourado", cm(gain(1.06f, 1.0f, 0.9f), contrast(1.05f)), glow = 0.3f, glowTint = GOLD, vignette = 0.3f, category = G, bokeh = 14, bokehTint = GOLD),
        Look("Holográfico", cm(sat(1.15f), contrast(1.05f, 8f)), glow = 0.35f, glowTint = Color.rgb(220, 220, 255), category = G, rainbow = 0.6f, sparkle = 8),
        Look("Prisma", cm(contrast(1.03f, 6f), sat(1.1f)), glow = 0.25f, category = G, rainbow = 0.4f, sweep = 0.25f),
        Look("Pérola", cm(contrast(0.95f, 16f), sat(0.85f), gain(1.02f, 1.0f, 1.04f)), glow = 0.5f, glowTint = Color.rgb(255, 245, 250), category = G, sparkle = 8, sweep = 0.3f),
    )

    // ---- grão (textura de ruído repetida)
    private val grainBmp: Bitmap by lazy {
        val n = 256; val r = Random(5)
        val px = IntArray(n * n) { val v = (128 + r.nextGaussian() * 45).toInt().coerceIn(0, 255); Color.rgb(v, v, v) }
        Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
    }
    private fun Random.nextGaussian(): Double { var s: Double; var u: Double; var v: Double
        do { u = nextDouble() * 2 - 1; v = nextDouble() * 2 - 1; s = u * u + v * v } while (s >= 1 || s == 0.0)
        return u * kotlin.math.sqrt(-2 * kotlin.math.ln(s) / s) }

    private val dateText: String by lazy {
        val c = Calendar.getInstance()
        "'%02d %d %d".format(c.get(Calendar.YEAR) % 100, c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    }

    /**
     * Desenha [scene] (que desenha a cena em 0..w, 0..h) com o filtro. Em Android 12+ usa
     * RenderNode + desfoque da GPU para o brilho difuso; antes, sem o brilho.
     */
    /** Filtro dosado: [s] 0..1 mistura a cor com a original e escala grão/brilho/vinheta/luz. */
    fun scaled(l: Look, s: Float): Look {
        if (s >= 0.999f) return l
        val m = l.matrix?.let { src ->
            val a = src.array; val id = ColorMatrix().array
            ColorMatrix(FloatArray(20) { id[it] * (1 - s) + a[it] * s })
        }
        return l.copy(matrix = m, grain = l.grain * s, glow = l.glow * s, vignette = l.vignette * s, leak = if (s < 0.25f) 0 else l.leak,
            vhs = l.vhs && s > 0.3f, rgbSplit = l.rgbSplit * s, flicker = l.flicker * s, dust = l.dust * s, weave = l.weave * s,
            bokeh = (l.bokeh * s).toInt(), sparkle = (l.sparkle * s).toInt(), sweep = l.sweep * s, rainbow = l.rainbow * s, laser = l.laser * s, pulse = l.pulse * s)
    }

    fun draw(cv: Canvas, look: Look, w: Float, h: Float, t: Float, scene00: (Canvas) -> Unit) {
        // pixel art: a cena é desenhada pequena e ampliada sem suavizar (com paleta/pontilhado)
        val scene0: (Canvas) -> Unit = if (look.pixel > 0 || look.pixelAnim) { c -> PixelArt.pixelate(c, look, w, h, t, scene00) } else scene00
        val scene: (Canvas) -> Unit = if (look.weave <= 0f) scene0 else { c ->
            val r = Random((t * 24).toInt() * 7 + 3)
            c.save(); c.translate((r.nextFloat() - 0.5f) * w * 0.006f * look.weave, (r.nextFloat() - 0.5f) * h * 0.008f * look.weave)
            c.scale(1f + 0.01f * look.weave, 1f + 0.01f * look.weave, w / 2, h / 2)
            scene0(c); c.restore()
        }
        if (!cv.isHardwareAccelerated) {
            // caminho em software (testes / aparelhos sem GPU no Canvas): cor + sobreposições, sem brilho difuso
            cv.saveLayer(0f, 0f, w, h, Paint().apply { look.matrix?.let { colorFilter = ColorMatrixColorFilter(it) } })
            if (look.rgbSplit > 0f) {
                // Mesmo deslocamento de canais da trilha GPU, inclusive nas miniaturas.
                val src = Bitmap.createBitmap(w.toInt().coerceAtLeast(1), h.toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                scene(Canvas(src))
                val d = look.rgbSplit * w * (1f + 0.6f * sin(t * 7f))
                val red = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))) }
                val gb = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))); blendMode = BlendMode.PLUS }
                cv.drawBitmap(src, -d, 0f, red)
                cv.drawBitmap(src, d * 0.3f, 0f, gb)
                src.recycle()
            } else scene(cv)
            cv.restore()
            overlays(cv, look, w, h, t)
            return
        }
        val node = RenderNode("scene").apply { setPosition(0, 0, w.toInt(), h.toInt()) }
        val rc = node.beginRecording(w.toInt(), h.toInt())
        if (look.rgbSplit > 0f) {
            // separação RGB: canal vermelho deslocado, verde+azul no lugar
            val d = look.rgbSplit * w * (1f + 0.6f * sin(t * 7f))
            val inner = RenderNode("inner").apply { setPosition(0, 0, w.toInt(), h.toInt()) }
            scene(inner.beginRecording(w.toInt(), h.toInt())); inner.endRecording()
            val red = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))) }
            val gb = Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f))); blendMode = BlendMode.PLUS }
            rc.saveLayer(0f, 0f, w, h, red); rc.translate(-d, 0f); rc.drawRenderNode(inner); rc.restore()
            rc.saveLayer(0f, 0f, w, h, gb); rc.translate(d * 0.3f, 0f); rc.drawRenderNode(inner); rc.restore()
        } else scene(rc)
        node.endRecording()

        // cor
        val colorPaint = Paint().apply { look.matrix?.let { colorFilter = ColorMatrixColorFilter(it) } }
        cv.saveLayer(0f, 0f, w, h, colorPaint)
        cv.drawRenderNode(node)
        // brilho difuso (halation): cena desfocada somada em "screen"
        if (look.glow > 0f && Build.VERSION.SDK_INT >= 31) {
            val g = RenderNode("glow").apply {
                setPosition(0, 0, w.toInt(), h.toInt())
                val r = max(w, h) * 0.025f
                setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP))
                val pul = 1f + look.pulse * 0.6f * sin(t * 4.2f)
                setUseCompositingLayer(true, Paint().apply {
                    blendMode = BlendMode.SCREEN; alpha = (255 * look.glow * 0.75f * pul).toInt().coerceIn(0, 255)
                    colorFilter = android.graphics.PorterDuffColorFilter(look.glowTint, android.graphics.PorterDuff.Mode.MULTIPLY)
                })
            }
            g.beginRecording(w.toInt(), h.toInt()).drawRenderNode(node); g.endRecording()
            cv.drawRenderNode(g)
        }
        cv.restore()
        overlays(cv, look, w, h, t)
    }

    /** Brilho difuso em software (para a foto salva): cópia bem reduzida, ampliada suave, somada em "screen". */
    fun softwareGlow(bmp: android.graphics.Bitmap, look: Look) {
        if (look.glow <= 0f) return
        val sw = max(8, bmp.width / 24); val sh = max(8, bmp.height / 24)
        val small = android.graphics.Bitmap.createScaledBitmap(bmp, sw, sh, true)
        val mid = android.graphics.Bitmap.createScaledBitmap(small, sw * 3, sh * 3, true)
        val cv = Canvas(bmp)
        val p = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            blendMode = BlendMode.SCREEN; alpha = (255 * look.glow * 0.6f).toInt().coerceIn(0, 255)
            colorFilter = android.graphics.PorterDuffColorFilter(look.glowTint, android.graphics.PorterDuff.Mode.MULTIPLY)
        }
        cv.drawBitmap(mid, null, android.graphics.RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat()), p)
        small.recycle(); mid.recycle()
    }

    private fun rnd(i: Int) = ((sin(i * 12.9898 + 78.233) * 43758.5453) % 1.0).let { (it - kotlin.math.floor(it)).toFloat() }

    private fun animated(cv: Canvas, look: Look, w: Float, h: Float, t: Float) {
        val fr = (t * 24).toInt()
        val sz = max(w, h)
        // bokeh: bolhas de luz flutuando devagar
        for (i in 0 until look.bokeh) {
            val sp = 0.02f + 0.03f * rnd(i * 3)
            val x = ((rnd(i) + t * sp * (if (i % 2 == 0) 1f else -0.7f)) % 1f + 1f) % 1f * w
            val y = ((rnd(i * 7) - t * sp * 0.6f) % 1f + 1f) % 1f * h
            val rad = sz * (0.03f + 0.06f * rnd(i * 11))
            val a = (55 + 60 * (0.5f + 0.5f * sin(t * 1.3f + i))).toInt()
            val col = Color.argb(a, Color.red(look.bokehTint), Color.green(look.bokehTint), Color.blue(look.bokehTint))
            cv.drawCircle(x, y, rad, Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = RadialGradient(x, y, rad, intArrayOf(col, col, Color.TRANSPARENT), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP); blendMode = BlendMode.SCREEN })
        }
        // brilhos piscando
        for (i in 0 until look.sparkle) {
            val x = rnd(i * 5 + 1) * w; val y = rnd(i * 13 + 2) * h
            val tw = max(0f, sin(t * (2.5f + rnd(i) * 2f) + i * 2.1f))
            if (tw < 0.05f) continue
            val s = sz * (0.012f + 0.02f * rnd(i * 17)) * tw
            cv.save(); cv.translate(x, y); cv.rotate(t * 30f + i * 25f)
            cv.drawPath(Stickers.sparkle(s * 2f), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((80 * tw).toInt(), 255, 240, 220) })
            cv.drawPath(Stickers.sparkle(s), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((240 * tw).toInt(), 255, 255, 255) })
            cv.restore()
        }
        // faixa de luz passando (brilho de vitrine)
        if (look.sweep > 0f) {
            val ph = (t * 0.25f) % 1.6f - 0.3f
            val cx = ph * (w + h)
            val p = Paint().apply {
                shader = LinearGradient(cx - sz * 0.15f, 0f, cx + sz * 0.15f, sz * 0.3f, intArrayOf(Color.TRANSPARENT, Color.argb((120 * look.sweep).toInt(), 255, 255, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                blendMode = BlendMode.SCREEN
            }
            cv.drawRect(0f, 0f, w, h, p)
        }
        // holográfico: arco-íris passando
        if (look.rainbow > 0f) {
            val off = (t * 0.15f) % 1f * w * 2f
            val p = Paint().apply {
                shader = LinearGradient(off - w, 0f, off, h * 0.6f, intArrayOf(0x00FF4FD8, 0x40FF4FD8, 0x40FFD36B, 0x405BFF9E, 0x405BC8FF, 0x40B06BFF, 0x00B06BFF),
                    null, Shader.TileMode.MIRROR)
                alpha = (255 * look.rainbow).toInt().coerceIn(0, 255); blendMode = BlendMode.SCREEN
            }
            cv.drawRect(0f, 0f, w, h, p)
        }
        // lasers
        if (look.laser > 0f) {
            for (i in 0 until 6) {
                val a = -70f + i * 28f + 30f * sin(t * 1.5f + i)
                val col = if (i % 2 == 0) Color.rgb(255, 60, 200) else Color.rgb(60, 230, 255)
                cv.save(); cv.translate(w * (if (i % 2 == 0) 0.1f else 0.9f), h * 1.02f); cv.rotate(a)
                for ((wd, al) in listOf(sz * 0.012f to 60, sz * 0.004f to 200)) cv.drawLine(0f, 0f, 0f, -sz * 1.6f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = col; alpha = (al * look.laser).toInt(); strokeWidth = wd; blendMode = BlendMode.SCREEN })
                cv.restore()
            }
        }
        // poeira, fios e arranhões de filme (mudam a cada quadro)
        if (look.dust > 0f) {
            val r = Random(fr * 31 + 7)
            val n = (look.dust * 10).toInt()
            for (i in 0 until n) {
                val x = r.nextFloat() * w; val y = r.nextFloat() * h; val s = sz * (0.0015f + 0.004f * r.nextFloat())
                cv.drawCircle(x, y, s, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (r.nextBoolean()) Color.argb(170, 255, 255, 255) else Color.argb(150, 20, 15, 10) })
            }
            if (r.nextFloat() < look.dust * 0.6f) {
                val x = r.nextFloat() * w
                cv.drawLine(x, 0f, x + (r.nextFloat() - 0.5f) * w * 0.02f, h, Paint().apply { color = Color.argb(70, 255, 255, 255); strokeWidth = max(1f, w / 900f) })
            }
            if (r.nextFloat() < look.dust * 0.3f) {
                val x = r.nextFloat() * w; val y = r.nextFloat() * h; val l = sz * 0.03f
                cv.drawArc(android.graphics.RectF(x, y, x + l, y + l * 0.6f), 0f, 160f, false, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = max(1f, w / 700f); color = Color.argb(140, 30, 20, 15) })
            }
        }
        // cintilação de projetor/strobo
        if (look.flicker > 0f) {
            val v = (Random(fr * 13 + 1).nextFloat() - 0.5f) * look.flicker
            if (look.flicker >= 0.99f) {
                if (fr % 4 < 2) cv.drawRect(0f, 0f, w, h, Paint().apply { color = Color.argb(150, 255, 255, 255); blendMode = BlendMode.SCREEN })
            } else if (v > 0f) cv.drawRect(0f, 0f, w, h, Paint().apply { color = Color.argb((v * 70).toInt(), 255, 245, 230); blendMode = BlendMode.SCREEN })
            else cv.drawRect(0f, 0f, w, h, Paint().apply { color = Color.argb((-v * 90).toInt(), 0, 0, 0) })
        }
        // filmadora: ● REC piscando + timecode
        if (look.rec) {
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = w * 0.045f; typeface = Typeface.MONOSPACE; setShadowLayer(w * 0.005f, 0f, 0f, Color.BLACK) }
            if ((t * 1.5f).toInt() % 2 == 0) cv.drawCircle(w * 0.08f, h * 0.07f - tp.textSize * 0.35f, tp.textSize * 0.35f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 40, 40) })
            cv.drawText("REC", w * 0.12f, h * 0.07f, tp)
            val sec = t.toInt(); cv.drawText("00:%02d:%02d".format(sec / 60, sec % 60), w * 0.62f, h * 0.07f, tp)
            val pb = Paint().apply { style = Paint.Style.STROKE; strokeWidth = w * 0.004f; color = Color.argb(200, 255, 255, 255) }
            val m = w * 0.05f; val l = w * 0.08f
            for ((x, y, dx, dy) in listOf(arrayOf(m, m * 2.2f, 1f, 1f), arrayOf(w - m, m * 2.2f, -1f, 1f), arrayOf(m, h - m, 1f, -1f), arrayOf(w - m, h - m, -1f, -1f)).map { it.toList() }) {
                cv.drawLine(x, y, x + l * dx, y, pb); cv.drawLine(x, y, x, y + l * dy, pb)
            }
        }
    }

    private fun overlays(cv: Canvas, look: Look, w: Float, h: Float, t: Float) {
        animated(cv, look, w, h, t)
        if (look.pixFloat > 0) PixelArt.floaters(cv, w, h, t, look.pixFloat)
        look.window?.let { PixelArt.frame(cv, w, h, it) }
        if (look.loadBar) PixelArt.loading(cv, w, h, t)
        if (look.popups) PixelArt.popups(cv, w, h, t)
        // vazamento de luz (canto, respira devagar)
        if (look.leak != 0) {
            val a = (70 + 50 * sin(t * 1.3f)).toInt().coerceIn(0, 255)
            val p = Paint().apply {
                shader = RadialGradient(w * (0.9f + 0.05f * sin(t * 0.7f)), h * 0.1f, max(w, h) * 0.6f,
                    Color.argb(a, Color.red(look.leak), Color.green(look.leak), Color.blue(look.leak)), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                blendMode = BlendMode.SCREEN
            }
            cv.drawRect(0f, 0f, w, h, p)
        }
        // vinheta
        if (look.vignette > 0f) {
            val p = Paint().apply {
                shader = RadialGradient(w / 2, h / 2, max(w, h) * 0.75f, intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb((255 * look.vignette).toInt(), 0, 0, 0)),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            }
            cv.drawRect(0f, 0f, w, h, p)
        }
        // VHS: linhas, faixa de ruído rolando e texto "PLAY"
        if (look.vhs) {
            val line = Paint().apply { color = Color.argb(40, 0, 0, 0) }
            var y = 0f; val step = max(3f, h / 360f)
            while (y < h) { cv.drawRect(0f, y, w, y + step * 0.45f, line); y += step }
            val by = ((t * 0.25f) % 1f) * h * 1.2f - h * 0.1f
            cv.drawRect(0f, by, w, by + h * 0.03f, Paint().apply { color = Color.argb(45, 255, 255, 255); blendMode = BlendMode.SCREEN })
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = w * 0.045f; typeface = Typeface.MONOSPACE; setShadowLayer(w * 0.004f, 0f, 0f, Color.BLACK) }
            cv.drawText("PLAY ▶", w * 0.06f, h * 0.08f, tp)
            val s = (t % 60).toInt()
            cv.drawText("SP 0:00:%02d".format(s), w * 0.06f, h * 0.94f, tp)
        }
        // grão
        if (look.grain > 0f) {
            val r = Random((t * 24).toInt())
            val p = Paint().apply {
                shader = BitmapShader(grainBmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                    setLocalMatrix(android.graphics.Matrix().apply { setScale(max(1f, w / 900f), max(1f, w / 900f)); postTranslate(r.nextFloat() * 256, r.nextFloat() * 256) })
                }
                blendMode = BlendMode.OVERLAY; alpha = (255 * look.grain * 0.5f).toInt()
            }
            cv.drawRect(0f, 0f, w, h, p)
        }
        // data laranja de câmera digital
        if (look.date) {
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(255, 150, 40); textSize = w * 0.05f; typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textAlign = Paint.Align.RIGHT; setShadowLayer(w * 0.008f, 0f, 0f, Color.argb(200, 255, 90, 0))
            }
            cv.drawText(dateText, w * 0.94f, h * 0.95f, tp)
        }
        if (look.border != 0) {
            val p = Paint().apply { color = look.border }
            val b = w * 0.04f
            cv.drawRect(0f, 0f, w, b, p); cv.drawRect(0f, h - b * 3.5f, w, h, p); cv.drawRect(0f, 0f, b, h, p); cv.drawRect(w - b, 0f, w, h, p)
        }
    }

    @Suppress("unused") private val unused = LinearGradient(0f, 0f, 1f, 1f, 0, 0, Shader.TileMode.CLAMP)
}
