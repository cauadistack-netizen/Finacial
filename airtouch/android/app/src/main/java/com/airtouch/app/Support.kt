package com.airtouch.app

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

enum class Mode { HAND, EYES, BOTH }

/** O que o AirTouch vai controlar: este celular ou um computador na mesma rede Wi-Fi. */
enum class Target { PHONE, PC }

enum class Pose { NONE, POINT, PEACE, THREE, ROCK, PALM, FIST, OTHER }

/** Tudo que o visual (HUD) precisa saber para desenhar um quadro. */
class HudState(
    val visible: Boolean,
    val x: Float,              // 0..1 na tela
    val y: Float,              // 0..1 na tela
    val source: Int,           // 0 nada, 1 mão, 2 olhos
    val grabbing: Boolean,
    val progress: Float,       // 0..1 (anel de progresso)
    val label: String?,
    val hand: FloatArray?,     // 21 pontos (x,y) da mão na câmera
    val status: String,
    val calibrating: Boolean,
    val calX: Float = 0.5f,    // alvo da calibração
    val calY: Float = 0.5f,
    val showCursor: Boolean = true
)

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("airtouch", Context.MODE_PRIVATE)

    fun mode(c: Context): Mode = Mode.values()[sp(c).getInt("mode", 0).coerceIn(0, 2)]
    fun setMode(c: Context, m: Mode) = sp(c).edit().putInt("mode", m.ordinal).apply()

    fun target(c: Context): Target = Target.values()[sp(c).getInt("target", 0).coerceIn(0, 1)]
    fun setTarget(c: Context, t: Target) = sp(c).edit().putInt("target", t.ordinal).apply()

    fun pcHost(c: Context): String = sp(c).getString("pcHost", "") ?: ""
    fun setPcHost(c: Context, v: String) = sp(c).edit().putString("pcHost", v.trim()).apply()

    fun pcCode(c: Context): String = sp(c).getString("pcCode", "") ?: ""
    fun setPcCode(c: Context, v: String) = sp(c).edit().putString("pcCode", v.trim()).apply()

    // Clique olhando parado: desligado de fábrica (causava toques sem querer).
    fun dwell(c: Context): Boolean = sp(c).getBoolean("dwell2", false)
    fun setDwell(c: Context, v: Boolean) = sp(c).edit().putBoolean("dwell2", v).apply()

    fun edgeScroll(c: Context): Boolean = sp(c).getBoolean("edge", false)
    fun setEdgeScroll(c: Context, v: Boolean) = sp(c).edit().putBoolean("edge", v).apply()

    fun eyeGain(c: Context): Float = sp(c).getFloat("sens", 1.0f)
    fun setEyeGain(c: Context, v: Float) = sp(c).edit().putFloat("sens", v).apply()

    /** Alcance da mão: quanto maior, menos você precisa mexer a mão. */
    fun handGain(c: Context): Float = sp(c).getFloat("handGain", 1.0f)
    fun setHandGain(c: Context, v: Float) = sp(c).edit().putFloat("handGain", v).apply()

    fun gpu(c: Context): Boolean = sp(c).getBoolean("gpu", false)
    fun setGpu(c: Context, v: Boolean) = sp(c).edit().putBoolean("gpu", v).apply()
}

/** Guarda os "cérebros" de IA no celular (baixados uma vez só). */
object ModelStore {
    private const val HAND_URL =
        "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task"
    private const val FACE_URL =
        "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task"

    fun handFile(c: Context) = File(c.filesDir, "hand_landmarker.task")
    fun faceFile(c: Context) = File(c.filesDir, "face_landmarker.task")
    fun ready(c: Context) = handFile(c).length() > 0 && faceFile(c).length() > 0

    fun download(c: Context, onProgress: (Int) -> Unit, onDone: (Boolean, String?) -> Unit) {
        Thread {
            try {
                val items = listOf(HAND_URL to handFile(c), FACE_URL to faceFile(c))
                items.forEachIndexed { i, (url, file) ->
                    if (file.length() > 0) {
                        onProgress(((i + 1) * 100) / items.size)
                        return@forEachIndexed
                    }
                    val tmp = File(file.path + ".part")
                    val conn = URL(url).openConnection() as HttpURLConnection
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    try {
                        if (conn.responseCode !in 200..299) {
                            throw IllegalStateException("Servidor respondeu ${conn.responseCode}")
                        }
                        val total = conn.contentLength.toLong()
                        conn.inputStream.use { input ->
                            tmp.outputStream().use { out ->
                                val buf = ByteArray(32 * 1024)
                                var done = 0L
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    if (total > 0) {
                                        val pct = (done * 100 / total).toInt()
                                        onProgress((i * 100 + pct) / items.size)
                                    }
                                }
                                if (total > 0 && done != total) {
                                    throw IllegalStateException("Download incompleto, tente de novo")
                                }
                            }
                        }
                    } finally {
                        conn.disconnect()
                    }
                    file.delete()
                    if (!tmp.renameTo(file)) throw IllegalStateException("Não consegui salvar o arquivo")
                }
                onDone(true, null)
            } catch (e: Exception) {
                onDone(false, e.message ?: "Erro desconhecido")
            }
        }.start()
    }
}

/** Filtro que deixa o cursor suave quando parado e rápido quando se mexe. */
class OneEuro(private val minCutoff: Float, private val beta: Float, private val dCutoff: Float = 1f) {
    private var xPrev = 0f
    private var dxPrev = 0f
    private var tPrev = 0L
    private var started = false

    fun reset() {
        started = false
    }

    private fun alpha(cutoff: Float, dt: Float): Float {
        val tau = 1f / (2f * Math.PI.toFloat() * cutoff)
        return 1f / (1f + tau / dt)
    }

    fun filter(x: Float, tMs: Long): Float {
        if (!started) {
            started = true
            xPrev = x
            dxPrev = 0f
            tPrev = tMs
            return x
        }
        val dt = ((tMs - tPrev) / 1000f).coerceAtLeast(0.001f)
        tPrev = tMs
        val dx = (x - xPrev) / dt
        val aD = alpha(dCutoff, dt)
        val dxHat = aD * dx + (1 - aD) * dxPrev
        val cutoff = minCutoff + beta * abs(dxHat)
        val a = alpha(cutoff, dt)
        val xHat = a * x + (1 - a) * xPrev
        xPrev = xHat
        dxPrev = dxHat
        return xHat
    }
}
