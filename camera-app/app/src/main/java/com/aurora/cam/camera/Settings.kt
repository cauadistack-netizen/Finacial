package com.aurora.cam.camera

import android.content.Context

enum class Mode(val label: String) { NIGHT("NOITE"), PHOTO("FOTO"), PRO("PRO"), VIDEO("VÍDEO") }

enum class FlashMode(val label: String) { OFF("⚡ Off"), ON("⚡ On"), TORCH("🔦 Lanterna") }

/** Preferências persistentes do app. */
class Settings(ctx: Context) {
    private val sp = ctx.getSharedPreferences("aurora", Context.MODE_PRIVATE)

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
    var photoEvTenths: Int
        get() = sp.getInt("evPhoto", 0)
        set(v) = sp.edit().putInt("evPhoto", v).apply()
    var nightEvTenths: Int
        get() = sp.getInt("evNight", -7)
        set(v) = sp.edit().putInt("evNight", v).apply()
    /** Estabilizador forte: espera o momento mais firme, encurta exposição pelo giroscópio e descarta quadros tremidos. */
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
        get() = try {
            val j = org.json.JSONObject(sp.getString("beauty", "{}")!!)
            val d = com.aurora.cam.beauty.BeautyOptions()
            com.aurora.cam.beauty.BeautyOptions(
                enabled = j.optBoolean("enabled", d.enabled),
                smooth = j.optDouble("smooth", d.smooth.toDouble()).toFloat(),
                texture = j.optDouble("texture", d.texture.toDouble()).toFloat(),
                even = j.optDouble("even", d.even.toDouble()).toFloat(),
                underEye = j.optDouble("underEye", d.underEye.toDouble()).toFloat(),
                shine = j.optDouble("shine", d.shine.toDouble()).toFloat(),
                softLight = j.optDouble("softLight", d.softLight.toDouble()).toFloat(),
                lip = j.optDouble("lip", d.lip.toDouble()).toFloat(),
                lipColor = j.optString("lipColor", d.lipColor),
                blush = j.optDouble("blush", d.blush.toDouble()).toFloat(),
                blushColor = j.optString("blushColor", d.blushColor),
                highlight = j.optDouble("highlight", d.highlight.toDouble()).toFloat(),
                highlightColor = j.optString("highlightColor", d.highlightColor),
            )
        } catch (_: Exception) { com.aurora.cam.beauty.BeautyOptions() }
        set(v) {
            val j = org.json.JSONObject()
                .put("enabled", v.enabled).put("smooth", v.smooth.toDouble()).put("texture", v.texture.toDouble())
                .put("even", v.even.toDouble()).put("underEye", v.underEye.toDouble()).put("shine", v.shine.toDouble())
                .put("softLight", v.softLight.toDouble()).put("lip", v.lip.toDouble()).put("lipColor", v.lipColor)
                .put("blush", v.blush.toDouble()).put("blushColor", v.blushColor)
                .put("highlight", v.highlight.toDouble()).put("highlightColor", v.highlightColor)
            sp.edit().putString("beauty", j.toString()).apply()
        }
    var lastCameraId: String?
        get() = sp.getString("camId", null)
        set(v) = sp.edit().putString("camId", v).apply()
}
