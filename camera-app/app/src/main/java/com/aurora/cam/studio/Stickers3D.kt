package com.aurora.cam.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.sin

/**
 * Figurinhas 3D (Microsoft Fluent Emoji, licença MIT — assets/stickers) com animação leve,
 * e figurinhas de texto com fontes livres (Google Fonts, OFL — assets/fonts).
 */
object Stickers3D {
    private lateinit var appCtx: Context
    private val cache = HashMap<String, Bitmap>()

    fun init(ctx: Context) { appCtx = ctx.applicationContext }

    private val CATALOG: List<Triple<String, String, String>> = listOf(
        // pacote, arquivo, nome
        "Brilhos" to "sparkles:Brilhos,glowing_star:Glow,star:Estrela,dizzy:Estrelinha,shooting_star:Estrela cadente,comet:Cometa,crescent_moon:Lua,sun:Sol,cloud:Nuvem,rainbow:Arco-íris,bubbles:Bolhas,crystal_ball:Bola de cristal",
        "Corações" to "pink_heart:Rosa,red_heart:Vermelho,sparkling_heart:Brilhante,heart_with_ribbon:Com laço,revolving_hearts:Girando,two_hearts:Dois,white_heart:Branco,purple_heart:Roxo,light_blue_heart:Azul,black_heart:Preto,heart_on_fire:Em chamas,heart_with_arrow:Cupido,love_letter:Carta",
        "Flores" to "cherry_blossom:Cerejeira,rose:Rosa,tulip:Tulipa,hibiscus:Hibisco,sunflower:Girassol,blossom:Flor,lotus:Lótus,bouquet:Buquê,four_leaf_clover:Trevo,feather:Pena,butterfly:Borboleta,coral:Coral,spiral_shell:Concha",
        "Glam" to "crown:Coroa,gem_stone:Diamante,ring:Anel,lipstick:Batom,kiss_mark:Beijo,ribbon:Laço,high-heeled_shoe:Salto,handbag:Bolsa,sunglasses:Óculos,camera_with_flash:Câmera,film_frames:Filme",
        "Festa" to "mirror_ball:Globo,party_popper:Festa,confetti_ball:Confete,balloon:Balão,bottle_with_popping_cork:Champanhe,clinking_glasses:Brinde,cocktail_glass:Drink,tropical_drink:Tropical,musical_notes:Notas,microphone:Microfone,headphone:Fone,guitar:Guitarra",
        "Fofos" to "teddy_bear:Ursinho,unicorn:Unicórnio,swan:Cisne,dove:Pomba,bubble_tea:Bubble tea,strawberry:Morango,cherries:Cerejas,peach:Pêssego,shortcake:Bolo,ice_cream:Sorvete,lollipop:Pirulito,candy:Bala,ghost:Fantasminha,alien:Alien,flying_saucer:Disco voador",
        "Vibe" to "fire:Fogo,high_voltage:Raio,collision:Explosão,hundred_points:100,eyes:Olhos,video_game:Videogame,joystick:Joystick,game_die:Dado,smiling_face_with_hearts:Apaixonado,star-struck:Deslumbrado,face_blowing_a_kiss:Beijinho,smiling_face_with_sunglasses:Pose,partying_face:Festeiro",
        "Glam" to "rosette:Roseta,trophy:Troféu,sports_medal:Medalha,money_bag:Grana,dollar_banknote:Dinheiro,credit_card:Cartão,shopping_bags:Compras,dress:Vestido,bikini:Biquíni,kimono:Quimono,womans_hat:Chapéu,billed_cap:Boné,gloves:Luvas,socks:Meias,running_shoe:Tênis,ballet_shoes:Sapatilha,mirror:Espelho,key:Chave,movie_camera:Filmadora,clapper_board:Claquete,camera:Câmera retrô",
        "Flores" to "wilted_flower:Flor murcha,herb:Ramo,leaf_fluttering_in_wind:Folhas ao vento,maple_leaf:Folha,fallen_leaf:Outono,cactus:Cacto",
        "Fofos" to "mushroom:Cogumelo,hot_beverage:Café,teacup_without_handle:Chá,croissant:Croissant,doughnut:Donut,cookie:Cookie,chocolate_bar:Chocolate,cupcake:Cupcake,watermelon:Melancia,lemon:Limão,grapes:Uvas,avocado:Abacate,pizza:Pizza,sushi:Sushi,bento_box:Bentô,rabbit_face:Coelho,cat_face:Gatinho,dog_face:Cachorrinho,panda:Panda,bear:Urso,fox:Raposa,frog:Sapo,snail:Caracol,honeybee:Abelha,peacock:Pavão,flamingo:Flamingo,tropical_fish:Peixe,jellyfish:Água-viva,octopus:Polvo,pouting_cat:Gato bravo,smiling_cat_with_heart-eyes:Gato apaixonado",
        "Brilhos" to "palm_tree:Palmeira,snowflake:Floco de neve,droplet:Gota,water_wave:Onda,sunrise:Nascer do sol,sun_behind_cloud:Sol e nuvem,cloud_with_lightning:Tempestade,milky_way:Via Láctea,ringed_planet:Saturno,candle:Vela,magic_wand:Varinha",
        "Vibe" to "tornado:Tornado,globe_showing_americas:Planeta,shark:Tubarão,skull:Caveira,robot:Robô,clown_face:Palhaço,ogre:Ogro,smiling_face_with_halo:Anjinho,pleading_face:Pidão,hot_face:Calor,cold_face:Frio,exploding_head:Explodindo,woozy_face:Tonto,nerd_face:Nerd,cowboy_hat_face:Cowboy,money-mouth_face:Rico,zany_face:Doidinho,face_with_tears_of_joy:Rindo,rolling_on_the_floor_laughing:Rolando de rir,melting_face:Derretendo,saluting_face:Continência,face_holding_back_tears:Emocionado,hourglass_not_done:Ampulheta,alarm_clock:Despertador,light_bulb:Ideia,television:TV,laptop:Notebook,mobile_phone:Celular,floppy_disk:Disquete,videocassette:VHS,dvd:DVD,roller_skate:Patins,skateboard:Skate,airplane:Avião,rocket:Foguete,motor_scooter:Lambreta,racing_car:Carro de corrida",
        "Festa" to "wine_glass:Vinho,tumbler_glass:Copo,beer_mug:Chopp,popcorn:Pipoca,fireworks:Fogos,sparkler:Estrelinha,wrapped_gift:Presente,speaker_high_volume:Caixa de som,radio:Rádio,saxophone:Sax,trumpet:Trompete,drum:Tambor,musical_keyboard:Teclado,studio_microphone:Mic estúdio",
        "Corações" to "orange_heart:Laranja,yellow_heart:Amarelo,green_heart:Verde,brown_heart:Marrom,grey_heart:Cinza,heart_exclamation:Coração!,broken_heart:Partido",
    ).flatMap { (pack, items) -> items.split(",").map { val (f, n) = it.split(":"); Triple(pack, f, n) } }

    val PACKS: List<String> = CATALOG.map { it.first }.distinct()

    fun bmp(file: String): Bitmap? = cache[file] ?: try {
        appCtx.assets.open("stickers/$file.png").use { BitmapFactory.decodeStream(it) }?.also { cache[file] = it }
    } catch (_: Exception) { null }

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    val ALL: List<Sticker> by lazy {
        CATALOG.mapIndexed { i, (pack, file, name) ->
            val sparkly = file in setOf("sparkles", "glowing_star", "star", "dizzy", "shooting_star", "gem_stone", "sparkling_heart", "mirror_ball", "crystal_ball")
            Sticker("3d:$file", pack, name) { c, t ->
                val b = bmp(file) ?: return@Sticker
                // animação leve: flutua, respira e balança (brilhos piscam)
                val ph = i * 0.7f
                val bob = 0.025f * sin(t * 2.2f + ph)
                val rot = 4f * sin(t * 1.6f + ph)
                val sc = 1f + (if (sparkly) 0.07f * sin(t * 5f + ph) else 0.025f * sin(t * 2.5f + ph))
                c.save(); c.translate(0f, bob); c.rotate(rot); c.scale(sc, sc)
                c.drawBitmap(b, null, RectF(-0.5f, -0.5f, 0.5f, 0.5f), paint)
                c.restore()
            }
        }
    }

    // ------------------------------------------------------------------ texto

    val FONTS = listOf("Great Vibes" to "GreatVibes-Regular.ttf", "Pacifico" to "Pacifico-Regular.ttf", "Playfair" to "PlayfairDisplayItalic.ttf",
        "Cinzel" to "Cinzel.ttf", "Dancing" to "DancingScript.ttf", "Neon" to "Monoton-Regular.ttf",
        "Sacramento" to "Sacramento-Regular.ttf", "Parisienne" to "Parisienne-Regular.ttf", "Allura" to "Allura-Regular.ttf",
        "Lobster" to "Lobster-Regular.ttf", "Abril" to "AbrilFatface-Regular.ttf", "Bodoni" to "BodoniModa.ttf",
        "Cormorant" to "CormorantGaramondItalic.ttf", "Caveat" to "Caveat.ttf", "Shrikhand" to "Shrikhand-Regular.ttf",
        "Bungee" to "Bungee-Regular.ttf", "Pixel" to "PressStart2P-Regular.ttf", "Terminal" to "VT323-Regular.ttf", "Simples" to "")
    val STYLE_HINT = "limpo, contorno, neon, cromado, dourado, rosé, holográfico"
    val STYLES = listOf("Limpo", "Contorno", "Neon", "Cromado", "Dourado", "Rosé gold", "Holográfico")
    val COLORS = listOf(Color.WHITE, Color.rgb(255, 182, 213), Color.rgb(255, 92, 170), Color.rgb(255, 214, 120), Color.rgb(170, 210, 255),
        Color.rgb(200, 170, 255), Color.rgb(20, 20, 24))
    private val faces = HashMap<String, Typeface>()

    fun typeface(i: Int): Typeface {
        val f = FONTS[i.coerceIn(0, FONTS.size - 1)].second
        if (f.isEmpty()) return Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        return faces.getOrPut(f) { try { Typeface.createFromAsset(appCtx.assets, "fonts/$f") } catch (_: Exception) { Typeface.DEFAULT_BOLD } }
    }

    /** Fonte pixelada (VT323, OFL) para janelinhas e textos retrô. */
    fun pixelTypeface(): Typeface = faces.getOrPut("VT323-Regular.ttf") { try { Typeface.createFromAsset(appCtx.assets, "fonts/VT323-Regular.ttf") } catch (_: Exception) { Typeface.MONOSPACE } }
    /** Fonte pixelada de títulos (Silkscreen, OFL). */
    fun pixelTitle(): Typeface = faces.getOrPut("Silkscreen-Bold.ttf") { try { Typeface.createFromAsset(appCtx.assets, "fonts/Silkscreen-Bold.ttf") } catch (_: Exception) { Typeface.MONOSPACE } }

    class TextSpec(var text: String, var font: Int, var style: Int, var color: Int, var anim: Int = 0)

    /** Animações das letras (começam junto com o post). */
    val ANIMS = listOf("Parado", "⬇ Letras caindo", "〰 Onda", "⌨ Digitando", "⤴ Pulando", "↻ Balançando", "💥 Explodindo")

    /** Texto como figurinha: cabe na largura da caixa unitária; altura proporcional. */
    fun text(spec: TextSpec): Sticker = Sticker("txt:${System.nanoTime()}", "Texto", spec.text) { c, t ->
        val lines = spec.text.split("\n")
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = typeface(spec.font); textAlign = Paint.Align.CENTER; textSize = 100f }
        val wMax = lines.maxOf { p.measureText(it) }.coerceAtLeast(1f)
        val lh = p.fontSpacing
        val s = 0.95f / wMax          // 100 px de fonte -> unidade
        c.save(); c.scale(s, s)
        val total = lh * lines.size
        val y0 = -total / 2 - p.ascent() * 0.85f
        var gi = 0
        for ((k, line) in lines.withIndex()) {
            val y = y0 + k * lh
            if (spec.anim == 0) {
                // contorno único por letra: fontes cursivas têm traços sobrepostos que viravam
                // "linhas por dentro" no contorno/cromado
                val raw = android.graphics.Path(); p.getTextPath(line, 0, line.length, 0f, y, raw)
                raw.fillType = android.graphics.Path.FillType.WINDING
                styled(c, spec, android.graphics.Path().apply { op(raw, android.graphics.Path(), android.graphics.Path.Op.UNION) }, y, lh, t)
                continue
            }
            // letra por letra
            val pl = Paint(p).apply { textAlign = Paint.Align.LEFT }
            val x0 = -pl.measureText(line) / 2
            for (j in line.indices) {
                val idx = gi++
                if (line[j] == ' ') continue
                val cx = x0 + pl.measureText(line, 0, j); val cw = pl.measureText(line, j, j + 1)
                val px = cx + cw / 2; val py = y - lh * 0.3f
                var dy = 0f; var rot = 0f; var sc = 1f; var dx = 0f; var alpha = 1f
                when (spec.anim) {
                    1 -> { // caindo uma a uma e quicando
                        val u = t - idx * 0.07f
                        if (u < 0f) continue
                        dy = if (u < 0.35f) -500f * (1f - (u / 0.35f) * (u / 0.35f)) else { val b = u - 0.35f; -70f * kotlin.math.abs(sin(b * 10f)) * kotlin.math.exp(-b * 6f) }
                        rot = (1f - (u / 0.5f).coerceAtMost(1f)) * (if (idx % 2 == 0) 30f else -30f)
                    }
                    2 -> dy = sin(t * 5f - idx * 0.6f) * 16f
                    3 -> { if (t * 12f < idx) continue }
                    4 -> { val b = kotlin.math.max(0f, sin(t * 6f - idx * 0.5f)); val e = b * b * b * b; sc = 1f + 0.35f * e; dy = -28f * e }
                    5 -> rot = sin(t * 4f + idx * 0.7f) * 14f
                    6 -> { // explode e volta para o lugar
                        val u = (t % 3f); val e = if (u < 1.6f) 0f else if (u < 2.2f) (u - 1.6f) / 0.6f else 1f - (u - 2.2f) / 0.8f
                        val ang = idx * 2.39f
                        dx = kotlin.math.cos(ang) * 260f * e; dy = kotlin.math.sin(ang) * 260f * e - 80f * e; rot = 200f * e * (if (idx % 2 == 0) 1 else -1); alpha = 1f - 0.4f * e
                    }
                }
                val gp = android.graphics.Path(); pl.getTextPath(line, j, j + 1, cx, y, gp)
                val save = if (alpha < 0.99f) c.saveLayerAlpha(null, (255 * alpha).toInt()) else c.save()
                c.translate(dx, dy); c.rotate(rot, px, py); c.scale(sc, sc, px, py)
                styled(c, spec, gp, y, lh, t)
                c.restoreToCount(save)
            }
        }
        c.restore()
    }

    /** Desenha o contorno de texto no estilo escolhido (contorno, neon, cromado, ouro…). */
    private fun styled(c: Canvas, spec: TextSpec, path: android.graphics.Path, y: Float, lh: Float, t: Float) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        when (spec.style) {
            1 -> {
                c.drawPath(path, Paint(fill).apply { style = Paint.Style.STROKE; strokeWidth = 10f; strokeJoin = Paint.Join.ROUND
                    color = if (Color.luminance(spec.color) > 0.5f) Color.rgb(30, 20, 40) else Color.WHITE })
                c.drawPath(path, Paint(fill).apply { color = spec.color })
            }
            2 -> {
                val a = 0.75f + 0.25f * sin(t * 6f)
                for ((w, al) in listOf(26f to 40, 16f to 70, 8f to 120)) c.drawPath(path, Paint(fill).apply {
                    style = Paint.Style.STROKE; strokeWidth = w; strokeJoin = Paint.Join.ROUND; color = spec.color; alpha = (al * a).toInt() })
                c.drawPath(path, Paint(fill).apply { color = Color.WHITE })
            }
            3, 4, 5, 6 -> {
                val cols = if (spec.style == 5) intArrayOf(Color.rgb(255, 225, 220), Color.rgb(220, 150, 140), Color.rgb(255, 210, 200), Color.rgb(180, 110, 105), Color.rgb(245, 190, 180))
                    else if (spec.style == 6) intArrayOf(Color.rgb(255, 170, 230), Color.rgb(170, 220, 255), Color.rgb(200, 255, 220), Color.rgb(255, 240, 170), Color.rgb(220, 180, 255))
                    else if (spec.style == 3) intArrayOf(Color.WHITE, Color.rgb(170, 180, 205), Color.rgb(250, 250, 255), Color.rgb(95, 105, 135), Color.rgb(225, 230, 245))
                    else intArrayOf(Color.rgb(255, 245, 200), Color.rgb(230, 180, 80), Color.rgb(255, 236, 160), Color.rgb(170, 120, 40), Color.rgb(250, 215, 130))
                val shift = (t * 30f) % 200f
                c.save(); c.translate(3f, 4f); c.drawPath(path, Paint(fill).apply { color = Color.argb(90, 0, 0, 0) }); c.restore()
                c.drawPath(path, Paint(fill).apply { shader = LinearGradient(0f, y - lh + shift - 100f, 0f, y + shift, cols, null, Shader.TileMode.MIRROR) })
            }
            else -> {
                c.save(); c.translate(2f, 3f); c.drawPath(path, Paint(fill).apply { color = Color.argb(70, 0, 0, 0) }); c.restore()
                c.drawPath(path, Paint(fill).apply { color = spec.color })
            }
        }
    }
}
