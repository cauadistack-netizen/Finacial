package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.aurora.cam.ui.PixelIcons
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pixel art: foto/vídeo em pixels grandes com paletas (Game Boy, vaporwave, pastel, arcade, 1-bit
 * rosa) e pontilhado (dither de Bayer), janelinhas pop-up retrô, barra de "carregando", moldura de
 * janela e figurinhas pixeladas animadas — tudo desenhado aqui.
 */
object PixelArt {
    // ------------------------------------------------------------------ paletas
    val PALETTES: List<IntArray> = listOf(
        intArrayOf(),                                                                                     // 0: sem paleta
        intArrayOf(0x0f380f, 0x306230, 0x8bac0f, 0x9bbc0f),                                               // 1: Game Boy
        intArrayOf(0x1a0933, 0x3b1a6e, 0x7b2cbf, 0xff4fb8, 0xff9de2, 0x5ce1e6, 0xb8f2ff, 0xfff1fb),       // 2: vaporwave
        intArrayOf(0x3b2340, 0x8e5a7d, 0xd88fb4, 0xffc4dd, 0xfff0f6, 0xc7b9ff, 0xa8e6ff, 0xfff5c2),       // 3: girly pastel
        intArrayOf(0x000000, 0xff3ccf, 0x3cf6ff, 0xffffff),                                               // 4: arcade (CGA)
        intArrayOf(0x2a0f3d, 0xff7ac8),                                                                   // 5: 1-bit rosa
        intArrayOf(0x14101e, 0x4a3a5c, 0x8f7a9e, 0xd9c7d6, 0xfff4f0, 0xe8a0b4, 0xb06d86, 0x6b8fa3),       // 6: 16 bits suave
    )
    private val BAYER = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

    /** Aplica paleta (com ou sem pontilhado) nos pixels pequenos. */
    fun quantize(b: Bitmap, palette: Int, dither: Boolean) {
        val pal = PALETTES.getOrNull(palette) ?: return
        if (pal.isEmpty()) return
        val w = b.width; val h = b.height
        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
        val spread = 255f / max(2, pal.size - 1) * 0.9f
        for (y in 0 until h) for (x in 0 until w) {
            val c = px[y * w + x]
            val d = if (dither) (BAYER[(y and 3) * 4 + (x and 3)] / 16f - 0.47f) * spread else 0f
            val r = ((c shr 16) and 255) + d; val g = ((c shr 8) and 255) + d; val bl = (c and 255) + d
            var best = 0; var be = Float.MAX_VALUE
            for ((k, p) in pal.withIndex()) {
                val dr = r - ((p shr 16) and 255); val dg = g - ((p shr 8) and 255); val db = bl - (p and 255)
                val e = 0.3f * dr * dr + 0.59f * dg * dg + 0.11f * db * db
                if (e < be) { be = e; best = k }
            }
            px[y * w + x] = (0xFF shl 24) or pal[best]
        }
        b.setPixels(px, 0, w, 0, 0, w, h)
    }

    private var mid: Bitmap? = null
    /** Sem suavizar (o Paint padrão do Android suaviza imagens): pixels quadrados de verdade. */
    private val NEAREST = Paint().apply { isFilterBitmap = false; isAntiAlias = false }

    /** Desenha a cena em pixels grandes ([cells] na largura). */
    fun pixelate(c: Canvas, look: Look, w: Float, h: Float, t: Float, scene: (Canvas) -> Unit) {
        var cells = look.pixel
        // "carregando": a resolução vai subindo em degraus e recomeça (8 -> 16 -> 32 -> ... -> nítido)
        if (look.pixelAnim) {
            val u = (t % 3.2f) / 3.2f
            val steps = intArrayOf(10, 16, 24, 36, 56, 90, 140, 0)
            cells = steps[min(steps.size - 1, (u * steps.size).toInt())]
            if (cells == 0) { scene(c); return }
        }
        val pw = max(4, cells); val ph = max(4, (cells * h / w).roundToInt())
        // desenha em 4x e reduz (média) — sem cintilar nos detalhes
        val mw = pw * 4; val mh = ph * 4
        val m = Bitmap.createBitmap(mw, mh, Bitmap.Config.ARGB_8888)
        m.eraseColor(Color.BLACK)
        val mc = Canvas(m); mc.scale(mw / w, mh / h); scene(mc)
        val small = Bitmap.createScaledBitmap(m, pw, ph, true)
        if (look.palette > 0) quantize(small, look.palette, look.dither)
        // NÃO reciclar: na tela o desenho de verdade acontece depois (thread gráfica) e usar uma imagem
        // já reciclada fecha o app. O coletor de lixo libera sozinho.
        c.drawBitmap(small, null, RectF(0f, 0f, w, h), NEAREST)   // sem filtro: pixels quadrados
    }

    // ------------------------------------------------------------------ figurinhas pixeladas
    private fun circleRows(f: (Float, Float) -> Char): List<String> = (0 until 16).map { y -> String(CharArray(16) { x -> f(x + 0.5f - 8f, y + 0.5f - 8f) }) }

    private val SPRITES: List<Triple<String, List<String>, Int>> by lazy { listOf(
        // nome, desenho, animação (0 flutua, 1 pisca, 2 gira tipo moeda, 3 pula, 4 balança, 5 aparece)
        Triple("Coração", PixelIcons.ART_PUBLIC(PixelIcons.Kind.HEART), 3),
        Triple("Estrela", PixelIcons.ART_PUBLIC(PixelIcons.Kind.STAR), 1),
        Triple("Brilho", PixelIcons.ART_PUBLIC(PixelIcons.Kind.SPARKLE), 1),
        Triple("Cerejas", listOf("", "........NN", ".......N.N", "......N...N", ".....N....N", "....N......N", "...rrr....rrr", "..rrwrr..rrwrr", "..rrrrr..rrrrr", "..rrrrr..rrrrr", "...rrr....rrr"), 4),
        Triple("Morango", listOf("", "......nNn", ".....nnNnn", "....rrrrrrr", "...rrwrrrwrr", "...rrrrrrrrr", "...rrrwrrrwr", "....rrrrrrr", "....rwrrrwr", ".....rrrrr", "......rrr", ".......r"), 0),
        Triple("Laço", listOf("", "", "", "..pp........pp", "..ppp......ppp", "..pppp....pppp", "..pppppddppppp", "..pppppddppppp", "..pppp....pppp", "..ppp.dddd.ppp", "..pp..pdpp..pp", ".....pp..pp", "....pp....pp"), 4),
        Triple("Borboleta", listOf("", "", "..ll.......ll", ".llll.....llll", ".lllll...lllll", ".llbll.k.llbll", "..llll.k.llll", "...lll.k.lll", "..pppp.k.pppp", ".ppppp.k.ppppp", ".pp.pp...pp.pp", "..ppp.....ppp"), 4),
        Triple("Flor", listOf("", ".....pp..pp", "....pppppppp", "....pppppppp", ".pp..ppyypp..pp", "pppppppyyyypppp", "pppppyyyyyyppp", ".pppppyyyypppp", "..pppppyyppp", "....pppppppp", "....pppppppp", ".....pp.Npp", "........N", "......NNN", ".......N"), 4),
        Triple("Nuvem", listOf("", "", "", "", "", ".....wwww", "...wwwwwwww", "..wwwwwwwwwww", ".wwwwwwwwwwwww", ".wwwwwwwwwwwww", "..wwwwwwwwwww"), 0),
        Triple("Cursor", listOf("..w", "..ww", "..www", "..wwww", "..wwwww", "..wwwwww", "..wwwwwww", "..wwwwwwww", "..wwwwwww", "..www.ww", "..ww..ww", "..w....ww", ".......ww"), 5),
        Triple("CD", circleRows { x, y -> val d = hypot(x, y); when { d < 1.6f -> '.'; d < 2.6f -> 'g'; d < 7.2f -> "lbcpy"[(((atan2(y, x) + Math.PI) / (2 * Math.PI) * 5).toInt()) % 5]; else -> '.' } }, 2),
        Triple("Sol vaporwave", circleRows { x, y -> if (hypot(x, y + 0.5f) > 7f) '.' else if (y > 0.5f && (y.toInt() % 2 == 0)) '.' else if (y < -2.5f) 'y' else if (y < 1f) 'o' else 'p' }, 0),
        Triple("Lua", circleRows { x, y -> if (hypot(x, y) < 6.5f && hypot(x - 3f, y + 2f) > 5f) 'y' else '.' }, 0),
        Triple("Diamante", listOf("", "", "....bbbbbbb", "...bwbbbbbwb", "..bbbbbbbbbbb", ".ccccccccccccc", "..ccccccccccc", "...ccccccccc", "....ccccccc", ".....ccccc", "......ccc", ".......c"), 2),
        Triple("Coroa", listOf("", "", "", "..y....y....y", "..yy..yyy..yy", "..yyy.yyy.yyy", "..yyyyyyyyyyy", "..yyrryybbyyy", "..yyyyyyyyyyy", "..yyyyyyyyyyy"), 1),
        Triple("Boca", listOf("", "", "", "", "...ppp...ppp", "..ppppp.ppppp", ".ppppppppppppp", ".ddddddddddddd", "..ppppppppppp", "...ppppppppp", ".....ppppp"), 3),
        Triple("Flip phone", listOf("....p", "....p", "...pppppp", "...pbbbbp", "...pbbbbp", "...pbbbbp", "...pppppp", "...dddddd", "...pwpwpp", "...pppppp", "...pwpwpp", "...pppppp", "...pwpwpp", "...pppppp"), 4),
        Triple("Cartinha", listOf("", "", "", ".wwwwwwwwwwwwww", ".wpwwwwwwwwwwpw", ".wwppwwwwwwppww", ".wwwwppwwppwwww", ".wwwwwwpppwwwww", ".wwwwwwrrwwwwww", ".wwwwwwwwwwwwww", ".wwwwwwwwwwwwww"), 3),
        Triple("Fantasminha", listOf("", ".....wwwww", "...wwwwwwwww", "..wwwwwwwwwww", "..wwkwwwwkwww", "..wwkwwwwkwww", "..wpwwwwwwpww", "..wwwwwwwwwww", "..wwwwwwwwwww", "..wwwwwwwwwww", "..ww.www.www", "..w...w...ww"), 0),
        Triple("Gatinho", listOf("", "..m.........m", "..mm.......mm", "..mmm.....mmm", "..mmmmmmmmmmm", ".mmmmmmmmmmmmm", ".mmmkmmmmmkmmm", ".mmmkmmmmmkmmm", ".mmmmmmpmmmmmm", ".mpmmmmmmmmmpm", "..mmmmkkkmmmm", "...mmmmmmmmm"), 4),
        Triple("Arco-íris", circleRows { x, y -> val d = hypot(x, y + 3f); if (y > -3f + 0.5f || d < 2.5f || d > 7.6f) '.' else "lbnyor"[((d - 2.5f) / 0.86f).toInt().coerceIn(0, 5)] }, 0),
        Triple("Palmeira", listOf("..nn.....nn", "...nnn.nnn", ".nnnnnnnnnnn", "nn...nmn...nn", "n.....m.....n", "......m", ".......m", ".......m", ".......m", "......m", "......m", ".......m", ".......m", "....yyyyyy"), 4),
        Triple("Janelinha", listOf("", ".ppppppppppprrp", ".wwwwwwwwwwwwww", ".wgggwwwwwwwwww", ".wwwwwwwwwwwwww", ".wggggggggwwwww", ".wwwwwwwwwwwwww", ".wwwwwwlllllwww", ".wwwwwwlllllwww", ".wwwwwwwwwwwwww"), 5),
        Triple("Ampulheta", listOf("", "...mmmmmmmmm", "....wwwwwww", "....wyyyyyw", ".....wyyyw", "......wyw", ".......w", "......wyw", ".....wwyww", "....wwyyyww", "....wyyyyyw", "...mmmmmmmmm"), 2),
        Triple("Smile", PixelIcons.ART_PUBLIC(PixelIcons.Kind.FACE), 3),
        Triple("Bola de disco", PixelIcons.ART_PUBLIC(PixelIcons.Kind.DISCO), 2),
    ) }

    private val spriteBmps = HashMap<String, Bitmap>()
    private fun sprite(name: String): Bitmap = spriteBmps.getOrPut(name) { PixelIcons.render(SPRITES.first { it.first == name }.second) }

    /** Figurinhas pixeladas animadas (movem em "degraus", como jogo antigo). */
    val STICKERS: List<Sticker> by lazy {
        SPRITES.mapIndexed { i, (name, _, anim) ->
            Sticker("pix:$i", "👾 Pixel", name) { c, t ->
                val b = sprite(name)
                val step = floor(t * 8f) / 8f        // 8 quadros por segundo
                var dy = 0f; var sx = 1f; var sy = 1f; var rot = 0f; var vis = true
                when (anim) {
                    0 -> dy = floor(sin(step * 3f) * 1.5f) / 16f
                    1 -> { val k = if ((step * 4).toInt() % 3 == 0) 0.82f else 1f; sx = k; sy = k }
                    2 -> sx = listOf(1f, 0.6f, 0.15f, 0.6f)[((step * 6).toInt()) % 4]
                    3 -> { val ph = (step * 2f) % 1f; dy = -abs(sin(ph * Math.PI.toFloat())) * 3f / 16f; if (ph < 0.12f) { sx = 1.12f; sy = 0.88f } }
                    4 -> rot = listOf(0f, 8f, 0f, -8f)[((step * 4).toInt()) % 4]
                    5 -> { val ph = (t % 2.4f); vis = ph > 0.2f; val k = if (ph < 0.35f) 0.6f else 1f; sx = k; sy = k }
                }
                if (!vis) return@Sticker
                c.save(); c.translate(0f, dy); c.rotate(rot); c.scale(sx, sy)
                c.drawBitmap(b, null, RectF(-0.5f, -0.5f, 0.5f, 0.5f), NEAREST)
                c.restore()
            }
        }
    }

    // ------------------------------------------------------------------ sobreposições
    private val pixFont: Typeface by lazy { Stickers3D.pixelTypeface() }

    /** Corações/estrelas/brilhos pixelados subindo, em degraus. */
    fun floaters(c: Canvas, w: Float, h: Float, t: Float, n: Int) {
        val names = listOf("Coração", "Estrela", "Brilho", "Coração", "Laço")
        val unit = max(2f, (w / 120f).roundToInt().toFloat())
        val p = NEAREST
        for (i in 0 until n) {
            val rnd = ((sin(i * 12.9898) * 43758.5453) % 1.0).let { abs(it) }.toFloat()
            val speed = 0.08f + 0.08f * rnd
            val u = ((t * speed + rnd * 3f) % 1.2f) - 0.1f
            val x = floor((w * ((rnd * 7.3f + i * 0.137f) % 1f)) / unit) * unit
            val y = floor((h * (1.05f - u)) / unit) * unit
            val s = unit * 16 * (0.6f + 0.6f * ((rnd * 3.1f) % 1f))
            val b = sprite(names[i % names.size])
            c.drawBitmap(b, null, RectF(x, y, x + s, y + s), p)
        }
    }

    private val POPUPS = listOf("você é linda demais ♡" to "cute.exe", "glow up concluído: 100%" to "update.exe", "erro: fofura demais" to "sistema", "salvar este momento?" to "memórias", "nova mensagem de: crush" to "msn ♡")

    /** Moldura de janela retrô de desktop (barra de título em degradê, botões _ □ ×). */
    fun window(c: Canvas, r: RectF, title: String, unit: Float, active: Boolean = true) {
        val bar = unit * 11
        // borda em relevo
        c.drawRect(r, Paint().apply { color = Color.rgb(255, 240, 250) })
        c.drawRect(r.left, r.bottom - unit, r.right, r.bottom, Paint().apply { color = Color.rgb(120, 70, 140) })
        c.drawRect(r.right - unit, r.top, r.right, r.bottom, Paint().apply { color = Color.rgb(120, 70, 140) })
        val tb = RectF(r.left + unit, r.top + unit, r.right - unit, r.top + unit + bar)
        c.drawRect(tb, Paint().apply { shader = LinearGradient(tb.left, 0f, tb.right, 0f, if (active) intArrayOf(Color.rgb(255, 79, 184), Color.rgb(185, 139, 255), Color.rgb(143, 216, 255)) else intArrayOf(Color.GRAY, Color.LTGRAY), null, Shader.TileMode.CLAMP) })
        c.drawText(title, tb.left + unit * 3, tb.bottom - unit * 2.5f, Paint().apply { color = Color.WHITE; textSize = unit * 9; typeface = pixFont })
        // botões
        for ((k, ch) in listOf("_", "□", "×").withIndex()) {
            val bx = tb.right - (3 - k) * unit * 10
            val br = RectF(bx, tb.top + unit * 1.5f, bx + unit * 9, tb.bottom - unit * 1.5f)
            c.drawRect(br, Paint().apply { color = if (ch == "×") Color.rgb(255, 90, 130) else Color.rgb(255, 230, 245) })
            c.drawText(ch, br.left + unit * 2.2f, br.bottom - unit * 1.8f, Paint().apply { color = if (ch == "×") Color.WHITE else Color.rgb(120, 70, 140); textSize = unit * 7; typeface = pixFont })
        }
    }

    /** Pop-ups aparecendo (com o cursor pixelado clicando em OK). */
    fun popups(c: Canvas, w: Float, h: Float, t: Float) {
        val unit = max(2f, w / 130f)
        for (k in 0 until 2) {
            val cyc = 3.6f; val tt = t + k * cyc / 2
            val idx = ((tt / cyc).toInt() + k * 2) % POPUPS.size
            val u = (tt % cyc) / cyc
            if (u > 0.85f) continue
            val (msg, title) = POPUPS[idx]
            val ww = w * 0.74f; val hh = unit * 46
            val seed = (tt / cyc).toInt() * 7 + k
            val x = min(w * (0.04f + 0.3f * ((seed * 0.37f) % 1f)), w - ww - unit * 4); val y = min(h * (0.12f + 0.55f * ((seed * 0.61f) % 1f)), h - hh - unit * 4)
            val pop = if (u < 0.05f) 0.6f else 1f
            c.save(); c.scale(pop, pop, x + ww / 2, y + hh / 2)
            val r = RectF(x, y, x + ww, y + hh)
            c.drawRect(RectF(r).apply { offset(unit * 2, unit * 2) }, Paint().apply { color = Color.argb(90, 40, 0, 60) })
            window(c, r, title, unit)
            c.drawText(msg, x + unit * 6, y + unit * 25, Paint().apply { color = Color.rgb(60, 30, 80); textSize = unit * 9f; typeface = pixFont })
            val ok = RectF(x + ww / 2 - unit * 12, y + hh - unit * 15, x + ww / 2 + unit * 12, y + hh - unit * 5)
            val pressed = u in 0.62f..0.7f
            c.drawRect(ok, Paint().apply { color = if (pressed) Color.rgb(255, 79, 184) else Color.rgb(255, 214, 236) })
            c.drawRect(ok.left, ok.bottom - unit, ok.right, ok.bottom, Paint().apply { color = Color.rgb(150, 80, 150) })
            c.drawText("OK", ok.centerX() - unit * 5, ok.bottom - unit * 3, Paint().apply { color = if (pressed) Color.WHITE else Color.rgb(120, 40, 110); textSize = unit * 7; typeface = pixFont })
            // cursor indo até o OK
            if (u > 0.35f) {
                val e = ((u - 0.35f) / 0.27f).coerceIn(0f, 1f)
                val cx = floor((ok.centerX() + (1 - e) * ww * 0.4f) / unit) * unit; val cy = floor((ok.centerY() + (1 - e) * hh * 0.8f) / unit) * unit
                c.drawBitmap(sprite("Cursor"), null, RectF(cx, cy, cx + unit * 16, cy + unit * 16), NEAREST)
            }
            c.restore()
        }
    }

    /** Barra "carregando" segmentada embaixo. */
    fun loading(c: Canvas, w: Float, h: Float, t: Float) {
        val unit = max(2f, w / 140f)
        val p = ((t % 3.2f) / 3.2f)
        val r = RectF(w * 0.12f, h - unit * 30, w * 0.88f, h - unit * 18)
        c.drawRect(r, Paint().apply { color = Color.rgb(255, 240, 250) })
        val segs = 20; val sw = (r.width() - unit * 4) / segs
        for (i in 0 until (p * segs).toInt()) c.drawRect(r.left + unit * 2 + i * sw + unit * 0.5f, r.top + unit * 2, r.left + unit * 2 + (i + 1) * sw - unit * 0.5f, r.bottom - unit * 2,
            Paint().apply { color = if (i % 2 == 0) Color.rgb(255, 79, 184) else Color.rgb(185, 139, 255) })
        c.drawText("carregando glow up… ${(p * 100).toInt()}%", r.left, r.top - unit * 3, Paint().apply { color = Color.WHITE; textSize = unit * 10; typeface = pixFont; setShadowLayer(unit, unit, unit, Color.rgb(120, 40, 110)) })
    }

    /** A foto inteira como uma janela de desktop retrô. */
    fun frame(c: Canvas, w: Float, h: Float, title: String) {
        val unit = max(2f, w / 150f)
        val bar = unit * 13
        val p = Paint().apply { color = Color.rgb(255, 240, 250) }
        c.drawRect(0f, 0f, w, bar, p); c.drawRect(0f, 0f, unit * 2, h, p); c.drawRect(w - unit * 2, 0f, w, h, p); c.drawRect(0f, h - unit * 2, w, h, p)
        window(c, RectF(0f, 0f, w, bar + unit), title, unit)
    }
}
