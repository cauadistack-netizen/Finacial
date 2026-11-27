package com.aurora.cam.camera

import android.hardware.camera2.CameraMetadata
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Presets de cena do modo Pro com valores REAIS: o brilho de cada situação vem da tabela clássica
 * de valores de exposição (EV a ISO 100) usada em fotometria (ex.: Wikipédia "Exposure value",
 * CC BY-SA), e as regras de cada cena são práticas consagradas de fotografia (congelar movimento
 * ≥ 1/1000 s, rastro de luz 5–20 s a ISO baixo, fogos 2–4 s, regra dos 500 para estrelas…).
 * ISO e velocidade são calculados para a abertura REAL da lente do aparelho:
 *   t = N² / 2^EV × 100/ISO
 */
object ProPresets {
    enum class Mode { NORMAL, FREEZE, TRIPOD, ASTRO }
    class Scene(val cat: String, val name: String, val ev: Float, val kelvin: Int, val mode: Mode = Mode.NORMAL, val evComp: Float = 0f, val shutterS: Float? = null)

    val SCENES: List<Scene> = listOf(
        // ---- dia (tabela EV100)
        Scene("Dia", "Areia ou neve, sol forte", 16f, 5500, evComp = 0.7f),
        Scene("Dia", "Sol forte, sombras marcadas", 15f, 5500),
        Scene("Dia", "Sol com névoa, sombras suaves", 14f, 5800),
        Scene("Dia", "Nublado claro (sem sombras)", 13f, 6500),
        Scene("Dia", "Nublado carregado", 12f, 7000, evComp = 0.3f),
        Scene("Dia", "Sombra aberta em dia de sol", 12f, 7500),
        Scene("Dia", "Arco-íris, céu limpo atrás", 15f, 5500, evComp = -0.3f),
        Scene("Dia", "Arco-íris, céu nublado atrás", 14f, 6500, evComp = -0.3f),
        Scene("Dia", "Praia ao meio-dia", 15.5f, 5500, evComp = 0.3f),
        Scene("Dia", "Floresta / sombra de árvores", 11f, 6000),
        // ---- pôr do sol
        Scene("Pôr do sol", "Pouco antes do pôr do sol", 13f, 5000, evComp = -0.3f),
        Scene("Pôr do sol", "No pôr do sol", 12f, 4500, evComp = -0.7f),
        Scene("Pôr do sol", "Logo após o pôr do sol", 10f, 4500, evComp = -0.3f),
        Scene("Pôr do sol", "Hora azul", 9f, 7500, Mode.TRIPOD),
        Scene("Pôr do sol", "Silhueta contra o céu", 13f, 5000, evComp = -1.7f),
        Scene("Pôr do sol", "Golden hour (retrato)", 12.5f, 4800, evComp = 0.3f),
        // ---- céu e noite natural
        Scene("Céu e lua", "Lua cheia (alta no céu)", 15f, 4300, Mode.TRIPOD),
        Scene("Céu e lua", "Lua gibosa", 14f, 4300, Mode.TRIPOD),
        Scene("Céu e lua", "Lua quarto", 13f, 4300, Mode.TRIPOD),
        Scene("Céu e lua", "Lua crescente", 12f, 4300, Mode.TRIPOD),
        Scene("Céu e lua", "Paisagem ao luar (lua cheia)", -2.5f, 4000, Mode.ASTRO),
        Scene("Céu e lua", "Céu estrelado", -6f, 3900, Mode.ASTRO),
        Scene("Céu e lua", "Via Láctea (centro galáctico)", -9f, 3900, Mode.ASTRO),
        Scene("Céu e lua", "Aurora forte", -3.5f, 3800, Mode.ASTRO),
        Scene("Céu e lua", "Eclipse lunar (lua de sangue)", 1.5f, 4000, Mode.TRIPOD),
        // ---- noite urbana (luz artificial externa)
        Scene("Noite urbana", "Letreiros neon", 9.5f, 4000, evComp = -0.3f),
        Scene("Noite urbana", "Rua bem iluminada", 8f, 3500),
        Scene("Noite urbana", "Rua à noite e vitrines", 7.5f, 3500),
        Scene("Noite urbana", "Parque de diversões", 7f, 4000),
        Scene("Noite urbana", "Prédios e monumentos iluminados", 4f, 3200, Mode.TRIPOD),
        Scene("Noite urbana", "Cidade vista de longe", 2f, 3500, Mode.TRIPOD),
        Scene("Noite urbana", "Luzes de Natal", 4.5f, 3000, evComp = -0.3f),
        Scene("Noite urbana", "Fogueira / fogo", 9f, 2500, evComp = -0.7f),
        Scene("Noite urbana", "Esporte noturno (estádio)", 9f, 4500, Mode.FREEZE),
        // ---- interiores
        Scene("Interiores", "Casa (luz amarela)", 6f, 2900),
        Scene("Interiores", "Casa (luz branca/LED)", 6.5f, 4500),
        Scene("Interiores", "Escritório / trabalho", 7.5f, 4000),
        Scene("Interiores", "Galeria / museu", 9f, 3800),
        Scene("Interiores", "Show / palco", 8.5f, 3500, Mode.FREEZE, evComp = -0.7f),
        Scene("Interiores", "Festa / balada", 5f, 3500, evComp = -0.3f),
        Scene("Interiores", "Restaurante à luz de velas", 4f, 2200),
        Scene("Interiores", "Ginásio / quadra coberta", 8f, 4500, Mode.FREEZE),
        Scene("Interiores", "Espelho / selfie no banheiro", 7f, 4200),
        // ---- movimento
        Scene("Movimento", "Esporte ao sol (congelar)", 15f, 5500, Mode.FREEZE),
        Scene("Movimento", "Crianças e pets correndo", 13f, 5800, Mode.FREEZE),
        Scene("Movimento", "Dança / salto", 12f, 5500, Mode.FREEZE),
        Scene("Movimento", "Carro passando (congelar)", 14f, 5500, Mode.FREEZE),
        Scene("Movimento", "Gotas de água paradas no ar", 15f, 5500, Mode.FREEZE),
        // ---- longa exposição (tripé/apoio)
        Scene("Longa exposição", "Rastro de luz de carros", 5f, 3400, Mode.TRIPOD, shutterS = 10f),
        Scene("Longa exposição", "Fogos de artifício", 12f, 3500, Mode.TRIPOD, shutterS = 3f),
        Scene("Longa exposição", "Água sedosa à noite", 4f, 3800, Mode.TRIPOD, shutterS = 4f),
        Scene("Longa exposição", "Light painting", -2f, 3500, Mode.TRIPOD, shutterS = 15f),
        Scene("Longa exposição", "Roda-gigante girando", 7f, 4000, Mode.TRIPOD, shutterS = 2f),
        Scene("Longa exposição", "Estrelinha (sparkler) escrevendo", 6f, 3000, Mode.TRIPOD, shutterS = 5f),
        // ---- retrato
        Scene("Retrato", "Retrato na sombra (pele suave)", 12f, 6000, evComp = 0.3f),
        Scene("Retrato", "Retrato contra o sol", 14f, 5500, evComp = 1f),
        Scene("Retrato", "Retrato perto da janela", 9f, 5500, evComp = 0.3f),
        Scene("Retrato", "Retrato em casa à noite", 6f, 3000, evComp = 0.3f),
        Scene("Retrato", "Retrato com neon", 9f, 4000, evComp = -0.3f),
    )

    val CATEGORIES get() = SCENES.map { it.cat }.distinct()

    /** Modo de balanço de branco mais próximo da temperatura de cor. */
    fun awbFor(k: Int): Int = when {
        k < 3300 -> CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT
        k < 4300 -> CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT
        k < 5000 -> CameraMetadata.CONTROL_AWB_MODE_WARM_FLUORESCENT
        k < 6000 -> CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT
        k < 7000 -> CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT
        else -> CameraMetadata.CONTROL_AWB_MODE_SHADE
    }

    class Result(val iso: Int, val exposureNs: Long, val awb: Int, val evSteps: Int, val note: String)

    /** Calcula ISO/velocidade para a lente e os limites do aparelho. */
    fun compute(s: Scene, info: CameraInfo): Result {
        val n = info.apertures.firstOrNull()?.takeIf { it > 0f } ?: 1.8f
        val isoMin = info.isoRange.lower; val isoMax = info.isoRange.upper
        val tMin = info.expRange.lower / 1e9; val tMax = info.expRange.upper / 1e9
        val ev = s.ev - s.evComp                       // compensação: +EV = mais claro
        fun tFor(iso: Double) = n * n / 2.0.pow(ev.toDouble()) * 100.0 / iso
        fun isoFor(t: Double) = n * n / 2.0.pow(ev.toDouble()) * 100.0 / t
        var iso: Double; var t: Double
        when (s.mode) {
            Mode.FREEZE -> { t = 1.0 / 1000; iso = isoFor(t).coerceIn(isoMin.toDouble(), min(isoMax, 3200).toDouble()); t = tFor(iso).coerceAtMost(1.0 / 250) }
            Mode.TRIPOD -> { iso = isoMin.toDouble(); t = s.shutterS?.toDouble() ?: tFor(iso)
                if (s.shutterS != null) iso = isoFor(t).coerceIn(isoMin.toDouble(), 800.0) }
            // regra dos 500 com equivalente ~25 mm: até ~20 s sem as estrelas virarem traço
            Mode.ASTRO -> { t = min(tMax, 20.0); iso = isoFor(t).coerceIn(isoMin.toDouble(), min(isoMax, 3200).toDouble()) }
            Mode.NORMAL -> {
                iso = isoMin.toDouble(); t = tFor(iso)
                if (t > 1.0 / 30) { t = 1.0 / 30; iso = isoFor(t) }               // limite para foto na mão
                if (iso > 1600) { iso = 1600.0; t = tFor(iso) }
            }
        }
        val tc = t.coerceIn(tMin, tMax); val ic = iso.roundToInt().coerceIn(isoMin, isoMax)
        val note = when (s.mode) { Mode.TRIPOD, Mode.ASTRO -> "Apoie o celular (tripé)"; Mode.FREEZE -> "Congela movimento"; else -> "" }
        @Suppress("UNUSED_VARIABLE") val unused = ln(1.0)
        return Result(ic, (tc * 1e9).toLong(), awbFor(s.kelvin), (s.evComp / info.evStep).roundToInt().coerceIn(info.evRange.lower, info.evRange.upper), note)
    }
}
