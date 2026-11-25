package com.airtouch.app

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

/** O que o AirTouch vai controlar: este celular ou um computador na mesma rede Wi-Fi. */
enum class Target { PHONE, PC }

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
    val showCursor: Boolean = true,
    val hover: DockItem? = null,          // botão da lateral embaixo do cursor
    val dock: List<DockItem> = emptyList(),
    val box: FloatArray? = null,          // área da câmera que vira a tela (x0, y0, x1, y1)
    val edge: Edge = Edge.NONE,           // borda acesa (de onde dá para deslizar)
    val hand2: FloatArray? = null,        // a outra mão (duas mãos)
    val menu: List<MenuSlot>? = null,     // menu de comandos aberto
    val menuHover: MenuSlot? = null,
    val zoom: Float = 0f,                 // > 0 enquanto faz zoom com as duas mãos
    val menuTitle: String = "COMANDOS",
    val menuDepth: Int = 0,               // > 0 dentro de uma roda de dentro (o meio vira "voltar")
    val dragFrom: FloatArray? = null,     // de onde o arrasto começou (para o "elástico")
    val remote: Boolean = false           // modo controle remoto (sem cursor)
)

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("airtouch", Context.MODE_PRIVATE)

    fun target(c: Context): Target = Target.values()[sp(c).getInt("target", 0).coerceIn(0, 1)]
    fun setTarget(c: Context, t: Target) = sp(c).edit().putInt("target", t.ordinal).apply()

    fun pcHost(c: Context): String = sp(c).getString("pcHost", "") ?: ""
    fun setPcHost(c: Context, v: String) = sp(c).edit().putString("pcHost", v.trim()).apply()

    fun pcCode(c: Context): String = sp(c).getString("pcCode", "") ?: ""
    fun setPcCode(c: Context, v: String) = sp(c).edit().putString("pcCode", v.trim()).apply()

    /** Velocidade do cursor. */
    /** Alcance: maior = a "tela no ar" fica menor (mexe menos a mão). */
    fun reach(c: Context): Float = sp(c).getFloat("reach", 1.0f)
    fun setReach(c: Context, v: Float) = sp(c).edit().putFloat("reach", v).apply()


    /** Tocar com a pinça (polegar na ponta do indicador) em vez de dobrar o dedo. */
    fun pinchMode(c: Context): Boolean = sp(c).getBoolean("pinch2", false)
    fun setPinchMode(c: Context, v: Boolean) = sp(c).edit().putBoolean("pinch2", v).apply()

    /** Controle remoto (gestos grandes, como o Spatial Touch) em vez de cursor. Padrão: ligado. */
    fun remoteMode(c: Context): Boolean = sp(c).getBoolean("remote", true)
    fun setRemoteMode(c: Context, v: Boolean) = sp(c).edit().putBoolean("remote", v).apply()

    fun gpu(c: Context): Boolean = sp(c).getBoolean("gpu", false)
    fun setGpu(c: Context, v: Boolean) = sp(c).edit().putBoolean("gpu", v).apply()
}

/** Guarda os "cérebros" de IA no celular (baixados uma vez só). */
object ModelStore {
    private const val HAND_URL =
        "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task"

    fun handFile(c: Context) = File(c.filesDir, "hand_landmarker.task")
    fun ready(c: Context) = handFile(c).length() > 0

    fun download(c: Context, onProgress: (Int) -> Unit, onDone: (Boolean, String?) -> Unit) {
        Thread {
            try {
                val items = listOf(HAND_URL to handFile(c))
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
