package com.aurora.cam.studio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Receitas de edição coladas como texto (do Snapseed, Lightroom, posts e vídeos):
 * "Brilho +15, Ambiente +30, Contraste -10, Calor +8, Realces -20…" -> ajustes do editor.
 * O "Ambiente" do Snapseed mistura sombras, realces e cor; aqui ele vira essa combinação.
 */
object Recipes {
    private val KEYS: List<Pair<Regex, (Adjust, Int) -> Adjust>> = listOf(
        Regex("(brilho|brightness|luminosidade)") to { a, v -> a.copy(exposure = (a.exposure + v * 0.6f).roundToInt()) },
        Regex("(exposi[cç][aã]o|exposure)") to { a, v -> a.copy(exposure = a.exposure + v) },
        Regex("(contraste|contrast)") to { a, v -> a.copy(contrast = a.contrast + v) },
        Regex("(satura[cç][aã]o|saturation)") to { a, v -> a.copy(saturation = a.saturation + v) },
        Regex("(vibra[cç][aã]o|vibrance|vivacidade)") to { a, v -> a.copy(vibrance = a.vibrance + v) },
        Regex("(ambiente|ambiance|atmosfera)") to { a, v -> a.copy(shadows = a.shadows + (v * 0.45f).roundToInt(), highlights = a.highlights - (v * 0.3f).roundToInt(), vibrance = a.vibrance + (v * 0.4f).roundToInt()) },
        Regex("(realces|highlights|altas luzes)") to { a, v -> a.copy(highlights = a.highlights + v) },
        Regex("(sombras|shadows)") to { a, v -> a.copy(shadows = a.shadows + v) },
        Regex("(brancos|whites)") to { a, v -> a.copy(whites = a.whites + v) },
        Regex("(pretos|blacks)") to { a, v -> a.copy(blacks = a.blacks + v) },
        Regex("(calor|warmth|temperatura|temperature|temp)") to { a, v -> a.copy(warmth = a.warmth + v) },
        Regex("(matiz|tint|tonalidade)") to { a, v -> a.copy(tint = a.tint + v) },
        Regex("(estrutura|structure|nitidez|sharpening|sharpness|detalhes|clarity|claridade|textura|texture)") to { a, v -> a.copy(sharpness = (a.sharpness + kotlin.math.abs(v)).coerceAtMost(100)) },
        Regex("(desbotad|fade|esmaecer)") to { a, v -> a.copy(fade = a.fade + v) },
        Regex("(vinheta|vignette)") to { a, v -> a.copy(vignette = a.vignette + kotlin.math.abs(v)) },
        Regex("(gr[aã]o|grain|granula)") to { a, v -> a.copy(grain = a.grain + kotlin.math.abs(v)) },
    )

    /** Lê a receita; devolve os ajustes e quantos itens reconheceu. */
    fun parse(text: String): Pair<Adjust, Int> {
        var a = Adjust(); var n = 0
        // pares "nome ... número" separados por vírgula, linha, ponto e vírgula ou barra
        for (part in text.lowercase().split(Regex("[,;\\n/|•·]+"))) {
            val num = Regex("([+\\-−]?\\s*\\d+(?:[.,]\\d+)?)").findAll(part).lastOrNull()?.value?.replace("−", "-")?.replace(" ", "")?.replace(",", ".")?.toFloatOrNull() ?: continue
            val v = (if (part.contains("exposi") && kotlin.math.abs(num) <= 5f) num * 66f else num).roundToInt()   // exposição em EV (ex.: +0.5)
            val k = KEYS.firstOrNull { it.first.containsMatchIn(part) } ?: continue
            a = k.second(a, v.coerceIn(-100, 100)); n++
        }
        return clamp(a) to n
    }

    private fun clamp(a: Adjust): Adjust { var r = a; for (i in Adjust.FIELDS.indices) r = r.set(i, r.get(i).coerceIn(-100, 100)); return r }

    // ---- receitas salvas
    fun saved(ctx: Context): List<Pair<String, Adjust>> = try {
        val arr = JSONArray(ctx.getSharedPreferences("recipes", Context.MODE_PRIVATE).getString("list", "[]"))
        (0 until arr.length()).map { k -> val o = arr.getJSONObject(k); var a = Adjust()
            o.getString("adj").split(",").forEachIndexed { i, v -> a = a.set(i, v.toInt()) }; o.getString("name") to a }
    } catch (_: Exception) { emptyList() }

    fun save(ctx: Context, name: String, a: Adjust) {
        val list = saved(ctx).filter { it.first != name } + (name to a)
        val arr = JSONArray(); for ((n, x) in list) arr.put(JSONObject().put("name", n).put("adj", (0 until Adjust.FIELDS.size).joinToString(",") { x.get(it).toString() }))
        ctx.getSharedPreferences("recipes", Context.MODE_PRIVATE).edit().putString("list", arr.toString()).apply()
    }
}
