package com.airtouch.app

import android.content.Context
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.Executors

enum class Nav { BACK, HOME, RECENTS, NOTIFICATIONS }

/**
 * Para onde vão as ações decididas pelo GestureEngine.
 * Coordenadas sempre de 0..1 (0,0 = canto de cima à esquerda).
 */
interface Output {
    /** true quando o alvo é um computador (muda os nomes mostrados na tela). */
    val isPc: Boolean

    /** Posição do cursor (no PC isso mexe o mouse; no celular só o HUD mostra). */
    fun move(x: Float, y: Float) {}
    fun tap(x: Float, y: Float)
    fun longPress(x: Float, y: Float)
    fun dragStart(x: Float, y: Float)
    fun dragMove(x: Float, y: Float)
    fun dragEnd(x: Float, y: Float)

    /** Rolagem automática enquanto a pinça do dedo do meio dura. v de -1 (sobe rápido) a +1 (desce rápido). */
    fun autoScroll(v: Float)
    fun autoScrollEnd() {}

    /** Rolagem de um "passo". dir = -1 sobe, +1 desce. */
    fun scrollStep(dir: Int)
    fun nav(n: Nav)

    /** Mostra (ou esconde) a bolinha da calibração dos olhos na tela controlada. */
    fun showCalibration(x: Float, y: Float, active: Boolean) {}
    fun close() {}
}

/** Controla este celular pelo serviço de acessibilidade. */
class PhoneOutput : Output {
    private val s get() = AirAccessibilityService.instance
    override val isPc = false

    override fun tap(x: Float, y: Float) { s?.tap(x, y) }
    override fun longPress(x: Float, y: Float) { s?.longPress(x, y) }
    override fun dragStart(x: Float, y: Float) { s?.dragStart(x, y) }
    override fun dragMove(x: Float, y: Float) { s?.dragMove(x, y) }
    override fun dragEnd(x: Float, y: Float) { s?.dragEnd(x, y) }

    // Rolagem automática: uma deslizada a cada ~0,3s, maior quanto mais longe a mão foi.
    private var lastAuto = 0L
    override fun autoScroll(v: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        if (kotlin.math.abs(v) < 0.1f || now - lastAuto < 320) return
        lastAuto = now
        val half = (0.10f + 0.18f * kotlin.math.min(kotlin.math.abs(v), 1f))
        // mão para cima = ver o que está acima = o dedo desliza para baixo
        if (v < 0) s?.swipe(0.5f, 0.5f - half, 0.5f, 0.5f + half, 260)
        else s?.swipe(0.5f, 0.5f + half, 0.5f, 0.5f - half, 260)
    }

    override fun scrollStep(dir: Int) {
        if (dir < 0) s?.swipe(0.5f, 0.35f, 0.5f, 0.70f, 300)
        else s?.swipe(0.5f, 0.70f, 0.5f, 0.35f, 300)
    }

    override fun nav(n: Nav) {
        s?.nav(n)
    }
}

/**
 * Manda as ações para o programa "AirTouch PC" pela rede Wi-Fi (UDP).
 * Cada mensagem: "AT1 <código> <comando> <valores...>"
 */
class PcOutput(host: String, private val code: String) : Output {
    override val isPc = true
    private val exec = Executors.newSingleThreadExecutor()
    private val socket = DatagramSocket()
    private val addr = InetSocketAddress(host, PcLink.PORT)
    private var lastMove = 0L

    private fun send(cmd: String) {
        val msg = "AT1 $code $cmd".toByteArray()
        exec.execute {
            runCatching { socket.send(DatagramPacket(msg, msg.size, addr)) }
        }
    }

    private fun f(v: Float) = String.format(Locale.US, "%.4f", v)

    fun hello() = send("hello")

    override fun move(x: Float, y: Float) {
        val now = System.currentTimeMillis()
        if (now - lastMove < 15) return
        lastMove = now
        send("move ${f(x)} ${f(y)}")
    }

    override fun tap(x: Float, y: Float) = send("tap ${f(x)} ${f(y)}")
    override fun longPress(x: Float, y: Float) = send("long ${f(x)} ${f(y)}")
    override fun dragStart(x: Float, y: Float) = send("down ${f(x)} ${f(y)}")
    override fun dragMove(x: Float, y: Float) = send("drag ${f(x)} ${f(y)}")
    override fun dragEnd(x: Float, y: Float) = send("up ${f(x)} ${f(y)}")
    private var lastAuto = 0L
    override fun autoScroll(v: Float) {
        val now = System.currentTimeMillis()
        if (now - lastAuto < 30) return
        lastAuto = now
        send("ascroll ${f(v)}")
    }
    override fun autoScrollEnd() = send("aend")
    override fun scrollStep(dir: Int) = send("step $dir")
    override fun nav(n: Nav) = send("nav ${n.name.lowercase(Locale.US)}")
    override fun showCalibration(x: Float, y: Float, active: Boolean) =
        if (active) send("cal ${f(x)} ${f(y)}") else send("calend")

    override fun close() {
        exec.execute { runCatching { socket.close() } }
        exec.shutdown()
    }
}

object PcLink {
    const val PORT = 47777
    const val BEACON_PORT = 47778

    class Found(val name: String, val host: String)

    /** Escuta por alguns segundos os computadores com o AirTouch PC aberto. */
    fun discover(c: Context, seconds: Int, onDone: (List<Found>) -> Unit) {
        Thread {
            val found = LinkedHashMap<String, Found>()
            val wifi = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val lock = runCatching { wifi?.createMulticastLock("airtouch")?.apply { acquire() } }.getOrNull()
            try {
                DatagramSocket(null).use { sock ->
                    sock.reuseAddress = true
                    sock.broadcast = true
                    sock.bind(InetSocketAddress(BEACON_PORT))
                    sock.soTimeout = 500
                    val buf = ByteArray(512)
                    val end = System.currentTimeMillis() + seconds * 1000L
                    while (System.currentTimeMillis() < end) {
                        val pk = DatagramPacket(buf, buf.size)
                        try {
                            sock.receive(pk)
                        } catch (_: SocketTimeoutException) {
                            continue
                        }
                        val text = String(pk.data, 0, pk.length)
                        if (!text.startsWith("AIRTOUCH_PC ")) continue
                        val name = text.removePrefix("AIRTOUCH_PC ").trim().ifEmpty { "Computador" }
                        val host = (pk.address as InetAddress).hostAddress ?: continue
                        found[host] = Found(name, host)
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { lock?.release() }
            }
            onDone(found.values.toList())
        }.start()
    }
}
