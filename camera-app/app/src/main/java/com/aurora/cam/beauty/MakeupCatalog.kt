package com.aurora.cam.beauty

/**
 * Catálogo com 10 categorias × 100 makes. Cada item tem cor (sRGB → Lab) e estilo/acabamento.
 * Os ids de cor "cat:<categoria>:<n>" podem ser usados em qualquer campo de cor do BeautyOptions.
 */
object MakeupCatalog {
    enum class Cat(val label: String) {
        LIP("Batom"), LIPLINER("Contorno labial"), BLUSH("Blush"), HIGHLIGHT("Iluminador"), SHADOW("Sombra"),
        LINER("Delineador"), MASCARA("Rímel"), BROW("Sobrancelha"), CONTOUR("Contorno"), ART("Artístico")
    }

    class Item(val cat: Cat, val index: Int, val name: String, val rgb: Int, val style: Int, val color: LabColor) {
        val id get() = "cat:${cat.name.lowercase()}:$index"
    }

    private fun lab(rgb: Int): LabColor {
        val L = FloatArray(1); val A = FloatArray(1); val B = FloatArray(1)
        BeautyEngine.toLab(intArrayOf(rgb or (0xFF shl 24)), L, A, B)
        return LabColor(L[0], A[0], B[0])
    }

    private fun p(vararg pairs: Pair<String, Int>) = pairs.toList()

    private val LIP_PAL = p(
        "Nude rosado" to 0xB97A6E, "Nude caramelo" to 0xA8694A, "Nude marrom" to 0x8E5A45, "Café" to 0x6B3F33, "Chocolate" to 0x5A2E25,
        "Terracota" to 0xA9503A, "Tijolo" to 0x96402F, "Cobre" to 0xA55A35, "Laranja queimado" to 0xC1502E, "Coral" to 0xD9604F,
        "Pêssego" to 0xD98A6C, "Vermelho clássico" to 0xB3202A, "Vermelho alaranjado" to 0xC93228, "Cereja" to 0xA3122C, "Framboesa" to 0xB0284F,
        "Bordô" to 0x6E1626, "Vinho" to 0x5C1A2B, "Ameixa" to 0x5A2340, "Berry" to 0x7A2A4A, "Malva" to 0x9A6070,
        "Rosa queimado" to 0xB05C6A, "Rosa" to 0xC96A85, "Fúcsia" to 0xC2266F, "Magenta" to 0x9C1C6B, "Roxo" to 0x5B2A5E)
    private val LIP_FIN = listOf("fosco", "cremoso", "gloss", "degradê coreano")

    private val BLUSH_PAL = p(
        "Pêssego" to 0xE39A7E, "Damasco" to 0xE08A62, "Coral" to 0xE0705A, "Terracota" to 0xC0654A, "Canela" to 0xA85F45,
        "Bronze" to 0xA86A42, "Tijolo" to 0xA9503F, "Rosa quente" to 0xD46F78, "Rosa queimado" to 0xC06A6E, "Rosado" to 0xD9848A,
        "Malva" to 0xB07080, "Berry" to 0xA0485F, "Vinho" to 0x8A3448, "Ameixa" to 0x7C3D57, "Framboesa" to 0xC4466A,
        "Vermelho" to 0xC2403F, "Cereja" to 0xB0304A, "Laranja" to 0xE07A40, "Mel" to 0xC98A55, "Caramelo" to 0xB4774F,
        "Rubor natural" to 0xC8706A, "Rosa chá" to 0xD49A92, "Lilás" to 0xB588A8, "Fúcsia" to 0xD0407A, "Marsala" to 0x8E3B3B)
    private val BLUSH_STY = listOf("clássico", "alto (coreano)", "rubor", "sunburn")

    private val HL_PAL = p(
        "Champagne" to 0xF3DCC0, "Dourado" to 0xF2C97A, "Ouro rosé" to 0xF0B9A0, "Pêssego" to 0xF5B08A, "Laranja suave" to 0xF4A574,
        "Bronze" to 0xD9A066, "Cobre" to 0xD88A5A, "Pérola" to 0xF6EEE6, "Prata" to 0xE8E8EE, "Rosa" to 0xF4C0CC,
        "Lilás" to 0xE6C8EE, "Azul gelo" to 0xCFE6F5, "Menta" to 0xCDEFE0, "Âmbar" to 0xF0B050, "Mel" to 0xE8B870,
        "Areia" to 0xEED6B0, "Coral claro" to 0xF6B49A, "Rosé" to 0xF2C4B8, "Ouro velho" to 0xD8B060, "Caramelo claro" to 0xE6B88A,
        "Cristal" to 0xFFFFFF, "Holográfico" to 0xE8D8F8, "Bronze dourado" to 0xCC9A58, "Cobre rosé" to 0xE0A088, "Pêssego dourado" to 0xF2BE8C)
    private val HL_FIN = listOf("suave", "molhado", "cintilante", "intenso")

    private val SHADOW_PAL = p(
        "Marrom" to 0x6B4A3A, "Chocolate" to 0x4E3228, "Bronze" to 0x9A6A3A, "Cobre" to 0xA0582E, "Dourado" to 0xB8904A,
        "Champagne" to 0xD8B890, "Terracota" to 0xA85A40, "Pêssego" to 0xD49072, "Vinho" to 0x6A2A3A, "Ameixa" to 0x5A3050,
        "Roxo" to 0x5A3A7A, "Lilás" to 0x9A7AB0, "Rosa" to 0xC07A8A, "Vermelho" to 0x9A2A2A, "Laranja" to 0xC8642E,
        "Verde oliva" to 0x6A6A3A, "Esmeralda" to 0x1F6A4A, "Azul marinho" to 0x283C6A, "Azul" to 0x2F5FA8, "Turquesa" to 0x2A9A9A,
        "Grafite" to 0x4A4A50, "Preto" to 0x202022, "Prata" to 0xA8A8B0, "Nude" to 0xB08A78, "Café" to 0x5A4030)
    private val SHADOW_STY = listOf("esfumada", "intensa", "cintilante", "esfumada + delineado")

    private val LINER_PAL = p(
        "Preto" to 0x111111, "Marrom" to 0x3E2A20, "Café" to 0x4A3428, "Grafite" to 0x3A3A40, "Azul marinho" to 0x1E2A55,
        "Azul royal" to 0x2446B8, "Turquesa" to 0x1A9AA0, "Esmeralda" to 0x137A4E, "Verde oliva" to 0x55602A, "Roxo" to 0x5A2A90,
        "Ameixa" to 0x4A2040, "Vinho" to 0x5A1A2A, "Bordô" to 0x6E1626, "Dourado" to 0xC8A040, "Prata" to 0xB8B8C0,
        "Branco" to 0xF4F4F4, "Cobre" to 0xA8582E, "Bronze" to 0x8A6030, "Rosa neon" to 0xFF3CA0, "Azul neon" to 0x30B0FF)
    private val LINER_STY = listOf("fino", "gatinho", "gráfico", "esfumado", "inferior")

    private val MASCARA_PAL = p(
        "Preto" to 0x0E0E0E, "Marrom" to 0x3A2418, "Azul" to 0x1E3C9A, "Verde" to 0x1A6A40, "Roxo" to 0x4A2080,
        "Vinho" to 0x5A1A2A, "Dourado" to 0xB89040, "Branco" to 0xF0F0F0, "Rosa" to 0xE0509A, "Grafite" to 0x3A3A40)

    private val BROW_PAL = p(
        "Preto" to 0x1A1614, "Ébano" to 0x241C18, "Castanho escuro" to 0x2E2018, "Chocolate" to 0x3A261C, "Café" to 0x46302A,
        "Castanho" to 0x4E3424, "Castanho médio" to 0x5E402C, "Mogno" to 0x5A2E22, "Avelã" to 0x6A4A34, "Caramelo" to 0x7A5436,
        "Mel" to 0x8A6440, "Loiro escuro" to 0x8A6E4E, "Loiro" to 0xA88A62, "Platinado" to 0xD0C2A8, "Ruivo" to 0x8A3E1E,
        "Acaju" to 0x6A2A22, "Taupe" to 0x6A5A50, "Grafite" to 0x3E3A3A, "Cinza" to 0x6A6666, "Rosa (artístico)" to 0xD0508A)
    private val BROW_STY = listOf("natural", "preenchida", "definida", "laminada", "suave")

    private val CONTOUR_PAL = p(
        "Taupe" to 0x6E5A50, "Marrom" to 0x5E4232, "Chocolate" to 0x4A3026, "Café" to 0x5A3C2C, "Bronze" to 0x8A5A3A,
        "Caramelo" to 0x96603E, "Terracota" to 0x8E4E36, "Canela" to 0x8A5236, "Cacau" to 0x5A3A30, "Mogno" to 0x5E3028,
        "Avelã" to 0x7A5A44, "Amêndoa" to 0x8A6A50, "Castanha" to 0x6A4434, "Bronze dourado" to 0x9A6A3A, "Bronze rosado" to 0x8E5A4E,
        "Sol" to 0xA0643A, "Tijolo" to 0x8A4434, "Ébano" to 0x3A2A24, "Expresso" to 0x4A3228, "Mocha" to 0x6A4C3E,
        "Sândalo" to 0x8A6650, "Sépia" to 0x704A30, "Âmbar escuro" to 0x8A5A2A, "Ferrugem" to 0x8A4A2A, "Cobre escuro" to 0x7A4630)
    private val CONTOUR_STY = listOf("suave", "esculpido", "bronzeado de sol", "nariz")

    /** Artístico: 10 tipos × 10 cores. */
    val ART_TYPES = listOf("Sardas", "Glitter nas pálpebras", "Strass sob os olhos", "Estrelas", "Corações",
        "Lágrimas de glitter", "Delineado gráfico", "Pintura no rosto", "Glitter nas maçãs", "Bolinhas")
    private val ART_PAL = p("Dourado" to 0xE8C060, "Prata" to 0xD8D8E0, "Rosa" to 0xF070A8, "Azul" to 0x3080F0, "Verde" to 0x30C080,
        "Roxo" to 0x9040E0, "Vermelho" to 0xE03030, "Preto" to 0x151515, "Branco" to 0xFFFFFF, "Arco-íris" to 0xFF60C0)
    private val FRECKLE_PAL = p("Natural" to 0x7A4A32, "Suave" to 0x9A6A50, "Canela" to 0x8A4E30, "Escuro" to 0x5A3424, "Ruivo" to 0xA0522D,
        "Caramelo" to 0x9A6A40, "Café" to 0x5E3E2E, "Avelã" to 0x8A6040, "Dourado" to 0xC89848, "Rosado" to 0xB86A60)
    const val RAINBOW = 9

    private fun build(cat: Cat, pal: List<Pair<String, Int>>, styles: List<String>): List<Item> {
        val out = ArrayList<Item>(100)
        for ((ci, c) in pal.withIndex()) for ((si, st) in styles.withIndex()) {
            val idx = out.size
            out += Item(cat, idx, "${c.first} · $st", c.second, si, lab(c.second))
            if (out.size >= 100) return out
        }
        return out
    }

    val items: Map<Cat, List<Item>> by lazy {
        val m = LinkedHashMap<Cat, List<Item>>()
        m[Cat.LIP] = build(Cat.LIP, LIP_PAL, LIP_FIN)
        // contorno labial: 50 cores (as do batom + versões mais escuras) × 2 traços
        val linerPal = LIP_PAL + LIP_PAL.map { (n, c) ->
            val r = ((c shr 16) and 255) * 3 / 4; val g = ((c shr 8) and 255) * 3 / 4; val b = (c and 255) * 3 / 4
            "$n escuro" to ((r shl 16) or (g shl 8) or b)
        }
        m[Cat.LIPLINER] = build(Cat.LIPLINER, linerPal, listOf("fino", "marcado"))
        m[Cat.BLUSH] = build(Cat.BLUSH, BLUSH_PAL, BLUSH_STY)
        m[Cat.HIGHLIGHT] = build(Cat.HIGHLIGHT, HL_PAL, HL_FIN)
        m[Cat.SHADOW] = build(Cat.SHADOW, SHADOW_PAL, SHADOW_STY)
        m[Cat.LINER] = build(Cat.LINER, LINER_PAL, LINER_STY)
        m[Cat.MASCARA] = ArrayList<Item>().also { l ->
            for ((ci, c) in MASCARA_PAL.withIndex()) for (lv in 1..10) {
                val nm = when { lv <= 3 -> "natural"; lv <= 6 -> "volume"; lv <= 8 -> "alongado"; else -> "dramático" }
                l += Item(Cat.MASCARA, l.size, "${c.first} · $nm $lv", c.second, lv, lab(c.second))
            }
        }
        m[Cat.BROW] = build(Cat.BROW, BROW_PAL, BROW_STY)
        m[Cat.CONTOUR] = build(Cat.CONTOUR, CONTOUR_PAL, CONTOUR_STY)
        m[Cat.ART] = ArrayList<Item>().also { l ->
            for ((ti, t) in ART_TYPES.withIndex()) {
                val pal = if (ti == 0) FRECKLE_PAL else ART_PAL
                for ((ci, c) in pal.withIndex()) l += Item(Cat.ART, l.size, "$t · ${c.first}", c.second, ti * 10 + ci, lab(c.second))
            }
        }
        m
    }

    fun byId(id: String?): Item? {
        if (id == null || !id.startsWith("cat:")) return null
        val parts = id.split(":")
        if (parts.size != 3) return null
        val cat = Cat.entries.firstOrNull { it.name.lowercase() == parts[1] } ?: return null
        return items[cat]?.getOrNull(parts[2].toIntOrNull() ?: return null)
    }

    fun lab(id: String?): LabColor? = byId(id)?.color

    /** Cor de um carimbo artístico (arco-íris: matiz muda a cada carimbo). */
    fun artColor(item: Item, k: Int): LabColor {
        if (item.style / 10 != 0 && item.style % 10 == RAINBOW) {
            val h = (k * 47 % 360) / 60f
            val x = 1 - kotlin.math.abs(h % 2 - 1)
            val (r, g, b) = when (h.toInt()) { 0 -> Triple(1f, x, 0f); 1 -> Triple(x, 1f, 0f); 2 -> Triple(0f, 1f, x); 3 -> Triple(0f, x, 1f); 4 -> Triple(x, 0f, 1f); else -> Triple(1f, 0f, x) }
            val rgb = ((60 + 195 * r).toInt() shl 16) or ((60 + 195 * g).toInt() shl 8) or (60 + 195 * b).toInt()
            return lab(rgb)
        }
        return item.color
    }

    /** Aplica a escolha de um item ao conjunto de opções (cor + estilo + intensidade padrão). */
    fun apply(o: BeautyOptions, it: Item): BeautyOptions = when (it.cat) {
        Cat.LIP -> o.copy(enabled = true, lipColor = it.id, lip = if (o.lip == 0f) 0.5f else o.lip,
            gloss = when (it.style) { 0 -> 0f; 1 -> 0.35f; 2 -> 0.9f; else -> 0.6f }, lipGradient = if (it.style == 3) 1f else 0f)
        Cat.LIPLINER -> o.copy(enabled = true, lipLinerColor = it.id, lipLinerStyle = it.style, lipLiner = if (o.lipLiner == 0f) 0.4f else o.lipLiner)
        Cat.BLUSH -> o.copy(enabled = true, blushColor = if (it.name.startsWith("Rubor natural")) BeautyOptions.RUBOR else it.id,
            blush = if (o.blush == 0f) 0.36f else o.blush,
            blushStyle = when (it.style) { 2 -> BeautyOptions.RUBOR; 3 -> BeautyOptions.SUNBURN; else -> BeautyOptions.CLASSIC },
            blushLift = if (it.style == 1) 0.7f else 0f)
        Cat.HIGHLIGHT -> o.copy(enabled = true, highlightColor = it.id,
            highlight = when (it.style) { 0 -> 0.35f; 3 -> 0.7f; else -> 0.55f },
            glow = if (it.style == 1) maxOf(o.glow, 0.7f) else o.glow,
            highlightSparkle = if (it.style == 2) 1f else 0f)
        Cat.SHADOW -> o.copy(enabled = true, shadowColor = it.id,
            shadow = when (it.style) { 0 -> 0.35f; 1 -> 0.6f; else -> 0.45f },
            shadowSparkle = if (it.style == 2) 1f else 0f,
            liner = if (it.style == 3) maxOf(o.liner, 0.6f) else o.liner,
            linerColor = if (it.style == 3) it.id else o.linerColor, linerStyle = if (it.style == 3) 3 else o.linerStyle)
        Cat.LINER -> o.copy(enabled = true, linerColor = it.id, linerStyle = it.style, liner = if (o.liner == 0f) 0.6f else o.liner)
        Cat.MASCARA -> o.copy(enabled = true, mascaraColor = it.id, mascaraLevel = it.style, mascara = if (o.mascara == 0f) 0.65f else o.mascara)
        Cat.BROW -> o.copy(enabled = true, browColor = it.id, browStyle = it.style, brow = if (o.brow == 0f) 0.42f else o.brow)
        Cat.CONTOUR -> o.copy(enabled = true, contourColor = it.id, contourStyle = it.style, contour = if (o.contour == 0f) 0.35f else o.contour)
        Cat.ART -> o.copy(enabled = true, artItem = it.id, art = if (o.art == 0f) 0.75f else o.art)
    }

    /** id de um item: cor [c] e estilo [st] (ordem de construção: cor × estilos). */
    fun item(cat: Cat, c: Int, st: Int): Item {
        val per = when (cat) { Cat.LIPLINER -> 2; Cat.LINER, Cat.BROW -> 5; Cat.MASCARA, Cat.ART -> 10; else -> 4 }
        return items[cat]!![c * per + st]
    }

    /** Looks artísticos prontos (combinações de itens do catálogo). */
    val ART_LOOKS: Map<String, BeautyOptions> by lazy {
        val base = BeautyOptions.PRESETS["Pele"]!!
        fun look(vararg its: Item, tweak: (BeautyOptions) -> BeautyOptions = { it }) = tweak(its.fold(base) { acc, i -> apply(acc, i) })
        linkedMapOf(
            "Festival" to look(item(Cat.ART, 1, 0), item(Cat.LINER, 0, 1), item(Cat.MASCARA, 0, 6), item(Cat.LIP, 9, 2),
                item(Cat.HIGHLIGHT, 1, 2), item(Cat.BLUSH, 0, 0)),
            "Euphoria" to look(item(Cat.ART, 2, 1), item(Cat.SHADOW, 11, 2), item(Cat.LINER, 9, 0), item(Cat.LIP, 0, 2)),
            "Neon" to look(item(Cat.LINER, 19, 2), item(Cat.ART, 6, 2), item(Cat.LIP, 22, 0), item(Cat.MASCARA, 0, 7)),
            "Sardas" to look(item(Cat.ART, 0, 0), item(Cat.BLUSH, 20, 2), item(Cat.LIP, 0, 1), item(Cat.HIGHLIGHT, 3, 0)),
            "Estrelinha" to look(item(Cat.ART, 3, 0), item(Cat.HIGHLIGHT, 0, 2), item(Cat.LIP, 13, 2), item(Cat.LINER, 0, 0)),
            "Boneca" to look(item(Cat.BLUSH, 9, 1), item(Cat.LIP, 21, 3), item(Cat.MASCARA, 0, 9)) { it.copy(aegyo = 0.6f) },
            "Gótica" to look(item(Cat.LIP, 16, 0), item(Cat.LINER, 0, 2), item(Cat.SHADOW, 21, 1), item(Cat.CONTOUR, 17, 1),
                item(Cat.BROW, 0, 2), item(Cat.MASCARA, 0, 8)),
            "Disco" to look(item(Cat.ART, 8, RAINBOW), item(Cat.SHADOW, 22, 2), item(Cat.LIP, 23, 2), item(Cat.LINER, 0, 1)),
            "Sereia" to look(item(Cat.SHADOW, 19, 2), item(Cat.ART, 5, 3), item(Cat.HIGHLIGHT, 11, 1), item(Cat.LIP, 10, 2)),
            "Carnaval" to look(item(Cat.ART, 9, RAINBOW), item(Cat.SHADOW, 4, 1), item(Cat.LIP, 11, 0), item(Cat.LINER, 13, 1),
                item(Cat.MASCARA, 0, 7)),
        )
    }

    /** Intensidade atual da categoria (0 = desligada). */
    fun amount(o: BeautyOptions, c: Cat) = when (c) {
        Cat.LIP -> o.lip; Cat.LIPLINER -> o.lipLiner; Cat.BLUSH -> o.blush; Cat.HIGHLIGHT -> o.highlight; Cat.SHADOW -> o.shadow
        Cat.LINER -> o.liner; Cat.MASCARA -> o.mascara; Cat.BROW -> o.brow; Cat.CONTOUR -> o.contour; Cat.ART -> o.art
    }

    fun setAmount(o: BeautyOptions, c: Cat, v: Float) = when (c) {
        Cat.LIP -> o.copy(lip = v); Cat.LIPLINER -> o.copy(lipLiner = v); Cat.BLUSH -> o.copy(blush = v)
        Cat.HIGHLIGHT -> o.copy(highlight = v); Cat.SHADOW -> o.copy(shadow = v); Cat.LINER -> o.copy(liner = v)
        Cat.MASCARA -> o.copy(mascara = v); Cat.BROW -> o.copy(brow = v); Cat.CONTOUR -> o.copy(contour = v); Cat.ART -> o.copy(art = v)
    }

    /** Item atualmente escolhido na categoria (para destacar na grade). */
    fun selectedId(o: BeautyOptions, c: Cat): String? = when (c) {
        Cat.LIP -> o.lipColor; Cat.LIPLINER -> o.lipLinerColor; Cat.BLUSH -> o.blushColor; Cat.HIGHLIGHT -> o.highlightColor
        Cat.SHADOW -> o.shadowColor; Cat.LINER -> o.linerColor; Cat.MASCARA -> o.mascaraColor; Cat.BROW -> o.browColor
        Cat.CONTOUR -> o.contourColor; Cat.ART -> o.artItem
    }
}
