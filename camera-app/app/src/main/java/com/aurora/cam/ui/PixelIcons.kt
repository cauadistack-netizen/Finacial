package com.aurora.cam.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import kotlin.math.roundToInt

/**
 * Ícones pixelados (16×16) com cara de desktop dos anos 2000: contorno escuro, luz em cima/esquerda,
 * sombra embaixo/direita e sombrinha projetada — desenhados aqui (não copiados de nenhum sistema).
 * Cada ícone é só a "massa" de cor; contorno, luz e sombra são gerados.
 */
object PixelIcons {
    enum class Kind {
        PLAY, PAUSE, NEXT, PREV, MUSIC, CAMERA, FOLDER, STAR, HEART, SPARKLE, SAVE, TRASH, BACK, EXPORT, SCISSORS,
        TEXT, IMAGE, GLOBE, CUBE, CLOCK, HAND, SUN, FACE, DISCO, CROP, GIF, WAND, FILM, PALETTE, VIDEO, PHONE
    }

    val PAL = mapOf(
        'p' to Color.rgb(255, 79, 184), 'd' to Color.rgb(196, 40, 130), 'l' to Color.rgb(185, 139, 255), 'b' to Color.rgb(143, 216, 255),
        'B' to Color.rgb(58, 111, 216), 'y' to Color.rgb(255, 216, 79), 'o' to Color.rgb(255, 154, 60), 'g' to Color.rgb(196, 200, 214),
        'G' to Color.rgb(110, 116, 140), 'r' to Color.rgb(232, 56, 79), 'n' to Color.rgb(79, 216, 122), 'N' to Color.rgb(40, 150, 80),
        'w' to Color.WHITE, 'c' to Color.rgb(63, 224, 224), 'm' to Color.rgb(150, 95, 60), 's' to Color.rgb(240, 190, 150), 'k' to Color.rgb(30, 16, 48)
    )

    private val ART: Map<Kind, List<String>> = mapOf(
        Kind.PLAY to listOf("", "", "..pp", "..pppp", "..pppppp", "..pppppppp", "..pppppppppp", "..pppppppppppp", "..pppppppppppp", "..pppppppppp", "..pppppppp", "..pppppp", "..pppp", "..pp"),
        Kind.PAUSE to listOf("", "", "...pppp..pppp", "...pppp..pppp", "...pppp..pppp", "...pppp..pppp", "...pppp..pppp", "...pppp..pppp", "...pppp..pppp", "...pppp..pppp", "...pppp..pppp", "...pppp..pppp", "...pppp..pppp", "...pppp..pppp"),
        Kind.NEXT to listOf("", "", "", "..pp......ll", "..pppp....ll", "..pppppp..ll", "..pppppppp.ll", "..ppppppppplll".replace("lll", "ll"), "..pppppppp.ll", "..pppppp..ll", "..pppp....ll", "..pp......ll"),
        Kind.PREV to listOf("", "", "", "..ll......pp", "..ll....pppp", "..ll..pppppp", "..ll.pppppppp", "..ll.pppppppp", "..ll.pppppppp", "..ll..pppppp", "..ll....pppp", "..ll......pp"),
        Kind.MUSIC to listOf("", ".....lllllllll", ".....lllllllll", ".....ll.....ll", ".....ll.....ll", ".....ll.....ll", ".....ll.....ll", ".....ll.....ll", ".....ll.....ll", "..pppll..pppll", ".ppppll.ppppll", ".ppppll.ppppll", ".pppp...pppp", "..pp.....pp"),
        Kind.CAMERA to listOf("", "", "", "....llll", "..llllllllllll", "..llllllllllll", "..llllbbbbllyl", "..lllbBBBBblll", "..lllbBwBBblll", "..lllbBBBBblll", "..lllbBBBBblll", "..llllbbbbllll", "..llllllllllll"),
        Kind.FOLDER to listOf("", "", "", "..yyyyy", ".yyyyyyy", ".yyyyyyyyyyyyyy", ".yyyyyyyyyyyyyy", ".oooooooooooooo", ".yyyyyyyyyyyyyy", ".yyyyyyyyyyyyyy", ".yyyyyyyyyyyyyy", ".yyyyyyyyyyyyyy", ".yyyyyyyyyyyyyy"),
        Kind.STAR to listOf("", ".......yy", ".......yy", "......yyyy", "......yyyy", ".yyyyyyyyyyyyyy", "..yyyyyyyyyyyy", "...yyyyyyyyyy", "....yyyyyyyy", "....yyyyyyyy", "...yyyyyyyyyy", "...yyyy..yyyy", "..yyy......yyy", "..yy........yy"),
        Kind.HEART to listOf("", "", "..ppp....ppp", ".ppwpp..ppppp", ".pwppppppppppp", ".pppppppppppppp".substring(0, 15), ".pppppppppppppp".substring(0, 15), "..pppppppppppp", "...pppppppppp", "....pppppppp", ".....pppppp", "......pppp", ".......pp"),
        Kind.SPARKLE to listOf("", ".......b", ".......b", "......bbb", "......bbb", ".....bbwbb", "..bbbbwwwbbbb", "bbbbbwwwwwbbbbb".substring(1), "..bbbbwwwbbbb", ".....bbwbb", "......bbb", "......bbb", ".......b", ".......b"),
        Kind.SAVE to listOf("", ".BBBBBBBBBBBBB", ".BBBggggggBBBB", ".BBBggGgggBBBB", ".BBBggGgggBBBB", ".BBBBBBBBBBBBBB", ".BBwwwwwwwwwwBB", ".BBwwwwwwwwwwBB", ".BBwrrrrrrrrwBB", ".BBwwwwwwwwwwBB", ".BBwwwwwwwwwwBB", ".BBwwwwwwwwwwBB", ".BBBBBBBBBBBBBB"),
        Kind.TRASH to listOf("", "......gggg", "..gggggggggggg", "..gggggggggggg", "...gGgGgGgGgg", "...gGgGgGgGgg", "...gGgGgGgGgg", "...gGgGgGgGgg", "...gGgGgGgGgg", "...gGgGgGgGgg", "...gGgGgGgGgg", "...gGgGgGgGgg", "....gggggggg"),
        Kind.BACK to listOf("", "", "", "......n", ".....nn", "....nnnnnnnnnn", "...nnnnnnnnnnn", "..nnnnnnnnnnnn", "...nnnnnnnnnnn", "....nnnnnnnnnn", ".....nn", "......n"),
        Kind.EXPORT to listOf("", ".......n", "......nnn", ".....nnnnn", "....nnnnnnn", "...nnnnnnnnn", "......nnn", "......nnn", "......nnn", "......nnn", "..b...nnn...b", "..b.........b", "..bbbbbbbbbbb", "..bbbbbbbbbbb"),
        Kind.SCISSORS to listOf("", "..gg......gg", "...gg....gg", "....gg..gg", ".....gggg", "......gg", ".....gggg", "....pp..pp", "...pppp.pppp", "..pp..pppp..pp", "..pp..pp.pp..pp".substring(0, 15), "...pppp...pppp", "....pp.....pp"),
        Kind.TEXT to listOf("", "......ll", ".....llll", ".....llll", "....ll..ll", "....ll..ll", "...ll....ll", "...llllllll", "..llllllllll", "..ll......ll", ".ll........ll", ".ll........ll", "lll........lll"),
        Kind.IMAGE to listOf("", "", ".wwwwwwwwwwwwww", ".wbbbbbbbbbbbbw", ".wbbbbbbbbyybbw", ".wbbbbbbbbyybbw", ".wbbbbbbbbbbbbw", ".wbbbnbbbbbbbbw", ".wbbnnnbbbnbbbw", ".wbnnnnnbnnnbbw", ".wnnnnnnnnnnnnw", ".wNNNNNNNNNNNNw", ".wwwwwwwwwwwwww"),
        Kind.GLOBE to listOf("", ".....bbbbb", "...bbnnbbbbb", "..bnnnnbbbbbb", "..bnnnbbbbnnb", ".bbnnbbbbnnnnb", ".bbbbbbbbnnnnb", ".bbbbnbbbbnnbb", ".bbbnnnbbbbbbb", "..bbnnnnbbbbb", "..bbbnnnbbbbb", "...bbbnbbbbb", ".....bbbbb"),
        Kind.CUBE to listOf("", "......ll", "....llwwll", "..llwwwwwwll", "llwwwwwwwwwwll".substring(0, 14), "..llwwwwwwll".let { "l" + it.substring(1) }, ".lllllwwllldd", ".lllllldddddd", ".lllllldddddd", ".lllllldddddd", ".lllllldddddd", "..llllldddd", "....llldd"),
        Kind.CLOCK to listOf("", ".....BBBBB", "...BBwwwwwBB", "..BwwwwkwwwwB", "..BwwwwkwwwwB", ".BwwwwwkwwwwwB", ".BwwwwwkwwwwwB", ".BwwwwwkkkkwwB", ".BwwwwwwwwwwwB", ".BwwwwwwwwwwwB", "..BwwwwwwwwwB", "..BwwwwwwwwwB", "...BBwwwwwBB", ".....BBBBB"),
        Kind.HAND to listOf("", ".....s", ".....ss.s", ".....ss.ss.s", ".....ss.ss.ss", ".....ss.ss.ss", ".s...ssssssss", ".ss..ssssssss", "..ss.ssssssss", "...ssssssssss", "....sssssssss", ".....sssssss", "......ssssss", "......ssssss"),
        Kind.SUN to listOf("", ".......o", "..o....o....o", "...o.....o", ".....yyyy", "....yyyyyy", ".oo.yyyyyy.oo", "....yyyyyy", ".....yyyy", "...o.....o", "..o....o....o", ".......o"),
        Kind.FACE to listOf("", ".....yyyyy", "...yyyyyyyyy", "..yyyyyyyyyyy", "..yyykyyykyyy", ".yyyykyyykyyyy", ".yyyyyyyyyyyyy", ".yyyyyyyyyyyyy", ".yypyyyyyyypyy", "..yykyyyyykyy", "..yyykkkkkyyy", "...yyyyyyyyy", ".....yyyyy"),
        Kind.DISCO to listOf(".......k", ".......k", ".....lglgl", "...lgwglglgl", "..glglglglglg", "..lglgwglglgl", ".lglglglglglgl", ".glglglglglglg", ".lglglglglglgl", "..lglglglglgl", "..glglglglglg", "...lglglglgl", ".....lglgl"),
        Kind.CROP to listOf("", "...ll", "...ll", ".lllllllllll", ".lllllllllll", "...ll.....ll", "...ll.....ll", "...ll.....ll", "...ll.....ll", "...ll.....ll", "...lllllllllll", "...lllllllllll", ".........ll", ".........ll"),
        Kind.GIF to listOf("", "", "", ".ppppppppppppp", ".pwwwpwpwwwpp", ".pwpppwpwpppp", ".pwpwpwpwwppp", ".pwpwpwpwpppp", ".pwwwpwpwpppp", ".ppppppppppppp"),
        Kind.WAND to listOf("", "..........y", ".........yyy", "..........y", "....y", "...yyy..y", "....y..mm", "......mm", ".....mm", "....mm", "...mm", "..mm", ".mm"),
        Kind.FILM to listOf("", "", ".GGGGGGGGGGGGGG", ".GwGwGwGwGwGwGG", ".GGGGGGGGGGGGGG", ".GbbbbGbbbbGbbG", ".GbbbbGbbbbGbbG", ".GbbbbGbbbbGbbG", ".GbbbbGbbbbGbbG", ".GGGGGGGGGGGGGG", ".GwGwGwGwGwGwGG", ".GGGGGGGGGGGGGG"),
        Kind.PALETTE to listOf("", "....mmmmmm", "..mmmmmmmmmm", ".mmpmmmbmmmmm", ".mmmmmmmmmymm", "mmymmmmmmmmmm".let { "." + it.substring(1) }, ".mmmmm..mmnmm", ".mmmm....mmmm", ".mmmmm..mmmmm", ".mmlmmmmmmmm", "..mmmmmmmmm", "....mmmmmm"),
        Kind.VIDEO to listOf("", "", "", "..lllllllll", "..lllllllll..pp", "..lllllllll.ppp", "..llllllllllppp", "..llllllllllppp", "..lllllllll.ppp", "..lllllllll..pp", "..lllllllll"),
        Kind.PHONE to listOf("", "....GGGGGGG", "....GbbbbbG", "....GbbbbbG", "....GbbbbbG", "....GbbbbbG", "....GbbbbbG", "....GbbbbbG", "....GbbbbbG", "....GbbbbbG", "....GGGGGGG", "....GGGwGGG", "....GGGGGGG")
    )

    private fun shade(c: Int, f: Float): Int {
        fun ch(v: Int) = if (f > 0) (v + (255 - v) * f).roundToInt() else (v * (1 + f)).roundToInt()
        return Color.argb(Color.alpha(c), ch(Color.red(c)).coerceIn(0, 255), ch(Color.green(c)).coerceIn(0, 255), ch(Color.blue(c)).coerceIn(0, 255))
    }

    private val cache = HashMap<Kind, Bitmap>()

    /** O desenho (grade de letras) de um ícone, para reaproveitar em figurinhas. */
    @Suppress("FunctionName") fun ART_PUBLIC(k: Kind): List<String> = ART[k] ?: emptyList()

    /** O ícone em 16×16 pixels. */
    fun bitmap(k: Kind): Bitmap = cache.getOrPut(k) { render(ART[k] ?: emptyList()) }

    /** Qualquer desenho em grade de letras (mesma paleta, contorno, luz e sombra). */
    fun render(rows: List<String>, size: Int = 16): Bitmap = run {
        val S = size
        val fill = IntArray(S * S)
        for (y in 0 until S) { val r = rows.getOrNull(y) ?: ""; for (x in 0 until S) { val ch = r.getOrNull(x) ?: '.'; fill[y * S + x] = PAL[ch] ?: 0 } }
        fun f(x: Int, y: Int) = x in 0 until S && y in 0 until S && fill[y * S + x] != 0
        val out = IntArray(S * S)
        for (y in 0 until S) for (x in 0 until S) {
            val c = fill[y * S + x]
            out[y * S + x] = when {
                c != 0 && (!f(x, y - 1) || !f(x - 1, y)) -> shade(c, 0.4f)        // luz
                c != 0 && (!f(x, y + 1) || !f(x + 1, y)) -> shade(c, -0.28f)      // sombra
                c != 0 -> c
                f(x - 1, y) || f(x + 1, y) || f(x, y - 1) || f(x, y + 1) -> PAL['k']!!   // contorno
                (f(x - 1, y - 1) || f(x - 2, y - 1)) && !f(x, y) -> Color.argb(70, 0, 0, 0)   // sombrinha
                else -> 0
            }
        }
        Bitmap.createBitmap(out, S, S, Bitmap.Config.ARGB_8888)
    }

    /** Drawable nítido (sem suavizar os pixels) de [sizeDp]. */
    fun drawable(ctx: Context, k: Kind, sizeDp: Int = 22): Drawable {
        val px = (sizeDp * ctx.resources.displayMetrics.density).roundToInt()
        val scale = (px / 16).coerceAtLeast(1)
        val big = Bitmap.createScaledBitmap(bitmap(k), 16 * scale, 16 * scale, false)
        return BitmapDrawable(ctx.resources, big).apply { paint.isFilterBitmap = false; setBounds(0, 0, 16 * scale, 16 * scale) }
    }

    /** Ícone para um rótulo de botão/aba (pelo assunto), ou null. */
    fun forLabel(s: String): Kind? {
        val l = s.lowercase()
        return when {
            "beleza" in l -> Kind.FACE; "ajuste" in l -> Kind.SUN; "filtro" in l || "filme" in l -> Kind.FILM
            "figurinha" in l -> Kind.STAR; "objeto" in l -> Kind.WAND; "parte" in l -> Kind.HAND; "texto" in l -> Kind.TEXT
            "tempo" in l -> Kind.CLOCK; "corte" in l -> Kind.CROP; "trecho" in l -> Kind.SCISSORS; "3d" in l -> Kind.CUBE
            "festa" in l -> Kind.DISCO; "gif" in l -> Kind.GIF; "export" in l || "postar" in l -> Kind.EXPORT; "auto" in l -> Kind.SPARKLE
            "galeria" in l -> Kind.IMAGE; "feed" in l -> Kind.PHONE; "reels" in l || "vídeo" in l -> Kind.VIDEO; "salvar" in l -> Kind.SAVE
            "música" in l || "musica" in l -> Kind.MUSIC
            else -> null
        }
    }

    /** Tira o emoji do começo ("✨ Beleza" -> "Beleza"). */
    fun stripEmoji(s: String): String { val i = s.indexOf(' '); return if (i in 1..3 && !s[0].isLetterOrDigit()) s.substring(i + 1) else s }

    /** Só o ícone (botão sem texto). */
    fun iconOnly(tv: android.widget.TextView, k: Kind) {
        tv.text = ""; tv.setCompoundDrawables(drawable(tv.context, k, 22), null, null, null); tv.compoundDrawablePadding = 0
    }

    /** Põe o ícone pixelado à esquerda do texto (e tira o emoji). */
    fun decorate(tv: android.widget.TextView, label: String = tv.text.toString()) {
        val k = forLabel(label) ?: return
        tv.text = stripEmoji(label)
        tv.setCompoundDrawables(drawable(tv.context, k, 20), null, null, null)
        tv.compoundDrawablePadding = (5 * tv.resources.displayMetrics.density).roundToInt()
    }
}
