package com.aurora.cam.camera

import android.content.Context
import kotlin.math.min

enum class Mode(val label: String) {
    NIGHT("NOITE"), PORTRAIT("RETRATO"), PHOTO("FOTO"), PRO("PRO"), VIDEO("VÍDEO");
    /** Modos que usam o burst multi-frame (HDR+) e a beleza. */
    val burst get() = this == PHOTO || this == NIGHT || this == PORTRAIT
}

enum class FlashMode(val label: String) { OFF("⚡ Off"), ON("⚡ On"), TORCH("🔦 Lanterna") }

/** Preferências persistentes do app. */
class Settings(ctx: Context) {
    private val sp = ctx.getSharedPreferences("aurora", Context.MODE_PRIVATE)

    /** Fusao multi-frame opt-in. Preferencia nova: atualizacoes comecam sem sobreposicao. */
    var photoFusion: Boolean
        get() = sp.getBoolean("photoFusionOptIn", false)
        set(v) = sp.edit().putBoolean("photoFusionOptIn", v).apply()
    var hdrFrames: Int
        get() = sp.getInt("hdrFrames", 8)
        set(v) = sp.edit().putInt("hdrFrames", v).apply()
    var nightFrames: Int
        get() = sp.getInt("nightFrames", 15)
        set(v) = sp.edit().putInt("nightFrames", v).apply()
    /** Subexposição do HDR, em décimos de EV (ex.: 10 = -1.0 EV). */
    var hdrUnderTenths: Int
        get() = sp.getInt("hdrUnder", 10)
        set(v) = sp.edit().putInt("hdrUnder", v).apply()
    /** Luz adaptativa só nos modos automáticos de foto; Pro e RAW ficam intactos. */
    var autoLight: Boolean
        get() = sp.getBoolean("autoLight", true)
        set(v) = sp.edit().putBoolean("autoLight", v).apply()
    /** Preserva a cor individual sem classificar, clarear ou uniformizar peles. Só foto automática. */
    var naturalSkinTone: Boolean
        get() = sp.getBoolean("naturalSkinTone", true)
        set(v) = sp.edit().putBoolean("naturalSkinTone", v).apply()
    var shadowLift: Int        // 0..100
        get() = sp.getInt("shadow", 35)
        set(v) = sp.edit().putInt("shadow", v).apply()
    var sharpen: Int           // 0..100
        get() = sp.getInt("sharpen", 45)
        set(v) = sp.edit().putInt("sharpen", v).apply()
    var saturation: Int        // 80..140 (%)
        get() = sp.getInt("sat", 108)
        set(v) = sp.edit().putInt("sat", v).apply()
    var ghostRobustness: Int   // 50..200 (%) — maior = funde mais, menor = menos fantasma
        get() = sp.getInt("robust", 100)
        set(v) = sp.edit().putInt("robust", v).apply()
    var jpegQuality: Int
        get() = sp.getInt("jpegQ", 97)
        set(v) = sp.edit().putInt("jpegQ", v).apply()
    var saveRaw: Boolean
        get() = sp.getBoolean("raw", false)
        set(v) = sp.edit().putBoolean("raw", v).apply()
    var proHighRes: Boolean
        get() = sp.getBoolean("highRes", true)
        set(v) = sp.edit().putBoolean("highRes", v).apply()
    var saveOriginal: Boolean
        get() = sp.getBoolean("saveOrig", false)
        set(v) = sp.edit().putBoolean("saveOrig", v).apply()
    var ispNoiseReduction: Boolean  // false = desliga a redução de ruído do ISP (melhor detalhe com fusão)
        get() = sp.getBoolean("ispNr", false)
        set(v) = sp.edit().putBoolean("ispNr", v).apply()
    var shutterSound: Boolean
        get() = sp.getBoolean("sound", true)
        set(v) = sp.edit().putBoolean("sound", v).apply()
    var showHistogram: Boolean
        get() = sp.getBoolean("histo", true)
        set(v) = sp.edit().putBoolean("histo", v).apply()
    var focusPeaking: Boolean
        get() = sp.getBoolean("peaking", true)
        set(v) = sp.edit().putBoolean("peaking", v).apply()
    var videoRes: Int           // 2160, 1440, 1080, 720
        get() = sp.getInt("vres", 2160)
        set(v) = sp.edit().putInt("vres", v).apply()
    var videoFps: Int
        get() = sp.getInt("vfps", 30)
        set(v) = sp.edit().putInt("vfps", v).apply()
    var videoHevc: Boolean
        get() = sp.getBoolean("hevc", true)
        set(v) = sp.edit().putBoolean("hevc", v).apply()
    var superSteady: Boolean
        get() = sp.getBoolean("vsuper", false)
        set(v) = sp.edit().putBoolean("vsuper", v).apply()
    var horizonLock: Boolean
        get() = sp.getBoolean("vhorizon", false)
        set(v) = sp.edit().putBoolean("vhorizon", v).apply()
    var videoStab: Boolean
        get() = sp.getBoolean("vstab", true)
        set(v) = sp.edit().putBoolean("vstab", v).apply()
    var grid: Int               // 0 off, 1 terços, 2 quadrado + diagonais
        get() = sp.getInt("grid", 1)
        set(v) = sp.edit().putInt("grid", v).apply()
    var ratio169: Boolean
        get() = sp.getBoolean("r169", false)
        set(v) = sp.edit().putBoolean("r169", v).apply()
    /** Brilho escolhido na tela (décimos de EV). Noite começa um pouco mais escura/natural. */
    init {
        // uma vez: brilho volta ao neutro (escurecer de propósito deixava rostos pretos contra a luz)
        if (!sp.getBoolean("evReset2", false)) sp.edit().putInt("evPhoto", 0).putInt("evNight", -3).putBoolean("evReset2", true).apply()
    }
    var photoEvTenths: Int
        get() = sp.getInt("evPhoto", 0)
        set(v) = sp.edit().putInt("evPhoto", v).apply()
    var nightEvTenths: Int
        get() = sp.getInt("evNight", -3)
        set(v) = sp.edit().putInt("evNight", v).apply()
    /** Estabilizador forte: captura responsiva, encurta exposição pelo giroscópio e descarta quadros tremidos. */
    var stabilizer: Boolean
        get() = sp.getBoolean("stab", true)
        set(v) = sp.edit().putBoolean("stab", v).apply()
    /** Lentes que falharam ao abrir (escondidas da barra de lentes). */
    var brokenIds: Set<String>
        get() = sp.getStringSet("broken", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("broken", v).apply()
    var livePhoto: Boolean
        get() = sp.getBoolean("live", true)
        set(v) = sp.edit().putBoolean("live", v).apply()
    /** Vídeo processado pela GPU com o acabamento da foto. */
    var videoProcessing: Boolean
        get() = sp.getBoolean("vproc", true)
        set(v) = sp.edit().putBoolean("vproc", v).apply()
    var videoHdr: Boolean
        get() = sp.getBoolean("vhdr", true)
        set(v) = sp.edit().putBoolean("vhdr", v).apply()
    var videoDenoise: Int     // 0..90
        get() = sp.getInt("vden", 65)
        set(v) = sp.edit().putInt("vden", v).apply()
    /** Beleza/maquiagem (salva como JSON). */
    var beauty: com.aurora.cam.beauty.BeautyOptions
        get() = try { beautyFromJson(org.json.JSONObject(sp.getString("beauty", "{}")!!)) }
            catch (_: Exception) { com.aurora.cam.beauty.BeautyOptions() }
        set(v) { sp.edit().putString("beauty", beautyToJson(v).toString()).apply() }

    private fun labJ(c: com.aurora.cam.beauty.LabColor?) =
        c?.let { org.json.JSONArray(listOf(it.l.toDouble(), it.a.toDouble(), it.b.toDouble())) }
    private fun jLab(a: org.json.JSONArray?) =
        a?.let { com.aurora.cam.beauty.LabColor(it.getDouble(0).toFloat(), it.getDouble(1).toFloat(), it.getDouble(2).toFloat()) }

    private fun beautyToJson(v: com.aurora.cam.beauty.BeautyOptions): org.json.JSONObject {
        val j = org.json.JSONObject()
        j.put("v", 4)
        j.put("enabled", v.enabled)
        for ((k, x) in listOf("smooth" to v.smooth, "spots" to v.spots, "texture" to v.texture, "even" to v.even,
            "underEye" to v.underEye, "shine" to v.shine, "softLight" to v.softLight, "relight" to v.relight, "glow" to v.glow, "aegyo" to v.aegyo,
            "lip" to v.lip, "lipGradient" to v.lipGradient, "gloss" to v.gloss, "blush" to v.blush, "blushLift" to v.blushLift,
            "highlight" to v.highlight, "shadow" to v.shadow)) j.put(k, x.toDouble())
        j.put("lipColor", v.lipColor); j.put("blushColor", v.blushColor); j.put("blushStyle", v.blushStyle)
        for ((k, x) in listOf("lipLiner" to v.lipLiner, "liner" to v.liner, "mascara" to v.mascara, "brow" to v.brow,
            "contour" to v.contour, "art" to v.art, "hlSparkle" to v.highlightSparkle, "shSparkle" to v.shadowSparkle)) j.put(k, x.toDouble())
        j.put("lipLinerColor", v.lipLinerColor); j.put("linerColor", v.linerColor); j.put("mascaraColor", v.mascaraColor)
        j.put("browColor", v.browColor); j.put("contourColor", v.contourColor); j.put("artItem", v.artItem)
        j.put("lipLinerStyle", v.lipLinerStyle); j.put("linerStyle", v.linerStyle); j.put("mascaraLevel", v.mascaraLevel)
        j.put("browStyle", v.browStyle); j.put("contourStyle", v.contourStyle)
        j.put("highlightColor", v.highlightColor); j.put("shadowColor", v.shadowColor)
        v.custom?.let { c ->
            j.put("custom", org.json.JSONObject().apply {
                put("refSkin", labJ(c.refSkin)); labJ(c.lip)?.let { put("lip", it) }
                labJ(c.blush)?.let { put("blush", it) }; labJ(c.shadow)?.let { put("shadow", it) }
            })
        }
        return j
    }

    private fun beautyFromJson(j: org.json.JSONObject): com.aurora.cam.beauty.BeautyOptions {
        val d = com.aurora.cam.beauty.BeautyOptions()
        fun f(k: String, def: Float) = j.optDouble(k, def.toDouble()).toFloat()
        val cj = j.optJSONObject("custom")
        val custom = cj?.let {
            com.aurora.cam.beauty.CustomMakeup(jLab(it.getJSONArray("refSkin"))!!, jLab(it.optJSONArray("lip")),
                jLab(it.optJSONArray("blush")), jLab(it.optJSONArray("shadow")))
        }
        // v1 -> v2: padrão passou a preservar poros (suavização leve, só manchas); atualiza uma vez
        val old = j.optInt("v", 1) < 2
        // v3 -> v4: estava artificial demais; limita pele/glow/luz ao novo padrão natural (uma vez)
        val v4 = j.optInt("v", 1) < 4
        return com.aurora.cam.beauty.BeautyOptions(
            enabled = j.optBoolean("enabled", d.enabled),
            smooth = if (old || v4) min(f("smooth", d.smooth), d.smooth) else f("smooth", d.smooth),
            spots = if (old) d.spots else f("spots", d.spots),
            texture = if (old) d.texture else f("texture", d.texture), even = if (v4) min(f("even", d.even), d.even) else f("even", d.even), underEye = f("underEye", d.underEye),
            shine = f("shine", d.shine), softLight = if (j.optInt("v", 1) < 3) 0f else f("softLight", d.softLight), relight = if (v4) min(f("relight", d.relight), d.relight) else f("relight", d.relight), glow = if (v4) min(f("glow", d.glow), 0.2f) else f("glow", d.glow), aegyo = f("aegyo", d.aegyo),
            lip = f("lip", d.lip), lipColor = j.optString("lipColor", d.lipColor), lipGradient = f("lipGradient", d.lipGradient),
            gloss = f("gloss", d.gloss), blush = f("blush", d.blush), blushColor = j.optString("blushColor", d.blushColor),
            blushLift = f("blushLift", d.blushLift), blushStyle = j.optString("blushStyle", d.blushStyle), highlight = f("highlight", d.highlight),
            highlightColor = j.optString("highlightColor", d.highlightColor), shadow = f("shadow", d.shadow),
            shadowColor = j.optString("shadowColor", d.shadowColor), custom = custom,
            lipLiner = f("lipLiner", d.lipLiner), lipLinerColor = j.optString("lipLinerColor", d.lipLinerColor), lipLinerStyle = j.optInt("lipLinerStyle", d.lipLinerStyle),
            liner = f("liner", d.liner), linerColor = j.optString("linerColor", d.linerColor), linerStyle = j.optInt("linerStyle", d.linerStyle),
            mascara = f("mascara", d.mascara), mascaraColor = j.optString("mascaraColor", d.mascaraColor), mascaraLevel = j.optInt("mascaraLevel", d.mascaraLevel),
            brow = f("brow", d.brow), browColor = j.optString("browColor", d.browColor), browStyle = j.optInt("browStyle", d.browStyle),
            contour = f("contour", d.contour), contourColor = j.optString("contourColor", d.contourColor), contourStyle = j.optInt("contourStyle", d.contourStyle),
            art = f("art", d.art), artItem = j.optString("artItem", d.artItem),
            highlightSparkle = f("hlSparkle", d.highlightSparkle), shadowSparkle = f("shSparkle", d.shadowSparkle),
        )
    }

    /** Mostrar beleza/maquiagem ao vivo no preview (GPU + IA). */
    var beautyLive: Boolean
        get() = sp.getBoolean("beautyLive", true)
        set(v) = sp.edit().putBoolean("beautyLive", v).apply()
    /** Força do desfoque do modo Retrato (0..100). */
    var portraitBlur: Int
        get() = sp.getInt("pblur", 60)
        set(v) = sp.edit().putInt("pblur", v).apply()
    /** Profundidade do retrato (0 = desfoque igual no fundo todo; 100 = cresce com a distância). */
    /** Filme real aplicado às fotos do modo Pro (-1 = nenhum) e intensidade (0..100). */
    var proFilm: Int
        get() = sp.getInt("proFilm", -1)
        set(v) = sp.edit().putInt("proFilm", v).apply()
    var scenePreset: String
        get() = sp.getString("cameraScenePreset", "") ?: ""
        set(v) = sp.edit().putString("cameraScenePreset", v).apply()
    var studioLook: String
        get() = sp.getString("cameraStudioLook", "Original") ?: "Original"
        set(v) = sp.edit().putString("cameraStudioLook", v).apply()
    var studioLookStrength: Int
        get() = sp.getInt("cameraStudioStrength", 100)
        set(v) = sp.edit().putInt("cameraStudioStrength", v.coerceIn(0, 100)).apply()
    var proFilmStrength: Int
        get() = sp.getInt("proFilmS", 85)
        set(v) = sp.edit().putInt("proFilmS", v).apply()
    var portraitDepth: Int
        get() = sp.getInt("pdepth", 50)
        set(v) = sp.edit().putInt("pdepth", v).apply()
    var lastCameraId: String?
        get() = sp.getString("camId", null)
        set(v) = sp.edit().putString("camId", v).apply()
}
