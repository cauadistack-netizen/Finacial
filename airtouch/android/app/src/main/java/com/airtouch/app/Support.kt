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
    /** Altura da mão: 0 = alta, 1 = bem baixa. Padrão mais baixo (sentado, braço apoiado). */
    fun height(c: Context): Float = sp(c).getFloat("height", 0.6f)
    fun setHeight(c: Context, v: Float) = sp(c).edit().putFloat("height", v).apply()


    /** Tocar com a pinça (polegar na ponta do indicador). Padrão: ligado. Desligado = dobrar o dedo. */
    /** Como tocar: "push" = aproximar a mão (padrão), "pinch" = pinça, "bend" = dobrar o dedo. */
    fun touchMode(c: Context): String = sp(c).getString("touch", "push") ?: "push"
    fun setTouchMode(c: Context, v: String) = sp(c).edit().putString("touch", v).apply()
    fun pinchMode(c: Context): Boolean = touchMode(c) == "pinch"
    fun pushMode(c: Context): Boolean = touchMode(c) == "push"

    /** Controle remoto (gestos grandes, como o Spatial Touch) em vez de cursor. Padrão: cursor. */
    fun remoteMode(c: Context): Boolean = sp(c).getBoolean("remote2", false)
    fun setRemoteMode(c: Context, v: Boolean) = sp(c).edit().putBoolean("remote2", v).apply()

    /** Estabilizador de tremor (tremor essencial). Vem ligado. */
    fun tremor(c: Context): Boolean = sp(c).getBoolean("tremor", true)
    fun setTremor(c: Context, v: Boolean) = sp(c).edit().putBoolean("tremor", v).apply()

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

/**
 * Estabilizador para TREMOR (ex.: tremor essencial).
 *
 * O tremor é uma vibração rápida (uns 4 a 12 vaivéns por segundo) por cima do movimento que você quer fazer,
 * que é bem mais lento. Aqui:
 *  1. mede o tamanho do seu tremor sozinho, o tempo todo (sem calibrar), pela "sobra" que não é movimento em linha;
 *  2. tira a média de ~170 ms (um vaivém inteiro do tremor some na média);
 *  3. passa por um filtro que NÃO acelera com a vibração (ele olha a velocidade já suavizada);
 *  4. cursor "grudento": enquanto a mão só treme no lugar, o cursor fica parado.
 */
class TremorStabilizer {
    private val win = ArrayDeque<FloatArray>() // t, x, y (sem filtro)
    /** Tamanho estimado do tremor, em frações da tela. */
    var amp = 0f
        private set
    private var sx = Float.NaN
    private var sy = Float.NaN
    private val fx = OneEuro(0.8f, 6f, 1.0f)
    private val fy = OneEuro(0.8f, 6f, 1.0f)

    fun reset() {
        win.clear(); sx = Float.NaN; sy = Float.NaN; fx.reset(); fy.reset()
    }

    fun filter(x: Float, y: Float, t: Long): FloatArray {
        win.addLast(floatArrayOf(t.toFloat(), x, y))
        while (win.size > 2 && t - win.first()[0].toLong() > 400) win.removeFirst()

        // 1) tremor = o "vai e volta" rápido: diferença de cada ponto para a média dos vizinhos
        //    (curvas e movimento intencional quase não entram nessa conta)
        if (win.size >= 5) {
            var ss = 0f; var n = 0
            val l = win.toList()
            for (i in 1 until l.size - 1) {
                val ex = l[i][1] - (l[i - 1][1] + l[i + 1][1]) / 2f
                val ey = l[i][2] - (l[i - 1][2] + l[i + 1][2]) / 2f
                ss += ex * ex + ey * ey; n++
            }
            val rms = kotlin.math.sqrt(ss / n)
            amp += (rms - amp) * 0.08f
        }

        // 2) média curta (~100 ms): tira o tremor de 4–8 Hz sem atrasar
        val avgWin = win.filter { t - it[0].toLong() <= 100 }
        val ax = avgWin.map { it[1] }.average().toFloat()
        val ay = avgWin.map { it[2] }.average().toFloat()

        // 3) filtro adaptativo: parado = bem firme, mexendo = acompanha na hora
        val ox = fx.filter(ax, t)
        val oy = fy.filter(ay, t)

        // 4) zona macia (sem "grudar e pular"): movimentos do tamanho do tremor andam bem pouco,
        //    maiores andam por inteiro. A passagem é contínua, então nunca dá salto.
        if (sx.isNaN()) { sx = ox; sy = oy }
        val dz = (1.5f * amp).coerceIn(0.001f, 0.015f)
        val d = kotlin.math.hypot(ox - sx, oy - sy)
        val k = ((d / dz) * (d / dz)).coerceAtMost(1f)
        sx += (ox - sx) * k; sy += (oy - sy) * k
        return floatArrayOf(sx, sy)
    }
}

/**
 * Ignora uma leitura errada da IA que aparece por um único quadro longe da mão.
 * Se o quadro seguinte confirmar a nova posição, aceita (foi a mão que andou mesmo).
 */
class JumpGuard(private val maxJump: Float = 0.2f) {
    private var lx = Float.NaN
    private var ly = Float.NaN
    private var px = Float.NaN
    private var py = Float.NaN

    fun reset() { lx = Float.NaN; ly = Float.NaN; px = Float.NaN; py = Float.NaN }

    fun filter(x: Float, y: Float): FloatArray {
        if (lx.isNaN() || kotlin.math.hypot(x - lx, y - ly) <= maxJump) {
            lx = x; ly = y; px = Float.NaN
            return floatArrayOf(x, y)
        }
        // longe: só aceita se o quadro anterior também já estava lá
        if (!px.isNaN() && kotlin.math.hypot(x - px, y - py) <= maxJump) {
            lx = x; ly = y; px = Float.NaN
            return floatArrayOf(x, y)
        }
        px = x; py = y
        return floatArrayOf(lx, ly)
    }
}

/** Mediana dos últimos valores (tira "picos" de uma leitura tremida). */
class Median(private val n: Int) {
    private val v = ArrayDeque<Float>()
    fun reset() = v.clear()
    fun add(x: Float): Float {
        v.addLast(x); while (v.size > n) v.removeFirst()
        val s = v.sorted(); return s[s.size / 2]
    }
}
