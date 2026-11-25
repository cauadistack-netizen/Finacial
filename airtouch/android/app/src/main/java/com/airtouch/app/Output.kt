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

enum class Nav { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS }

/**
 * Para onde vão as ações decididas pelo GestureEngine.
 * Coordenadas sempre de 0..1 (0,0 = canto de cima à esquerda).
 */
interface Output {
    /** true quando o alvo é um computador (muda os nomes mostrados na tela). */
    val isPc: Boolean

    /**
     * true = toque "de verdade": o dedo virtual encosta, segue a mão e sai.
     * Quem decide se foi toque, toque longo ou arrastar é o próprio sistema (como numa tela).
     */
    val nativeTouch: Boolean get() = false
    fun touchDown(x: Float, y: Float) = dragStart(x, y)
    fun touchMove(x: Float, y: Float) = dragMove(x, y)
    fun touchUp(x: Float, y: Float) = dragEnd(x, y)

    /** Posição do cursor (no PC isso mexe o mouse; no celular só o HUD mostra). */
    fun move(x: Float, y: Float) {}
    fun tap(x: Float, y: Float)
    fun longPress(x: Float, y: Float)
    fun dragStart(x: Float, y: Float)
    fun dragMove(x: Float, y: Float)
    fun dragEnd(x: Float, y: Float)
    fun scrollBegin(x: Float, y: Float)
    fun scrollMove(x: Float, y: Float)
    fun scrollEnd(x: Float, y: Float)

    /** Rolagem de um "passo". dir = -1 sobe, +1 desce. */
    fun scrollStep(dir: Int)
    fun nav(n: Nav)

    /** Trocar de app (como deslizar na barrinha de baixo). dir = -1 esquerda, +1 direita. */
    fun switchApp(dir: Int)

    /** Deslize rápido (feed, reels). dir = +1 próximo (dedo subiu), -1 anterior. */
    fun fling(dir: Int)

    /** Zoom com as duas mãos: começa no ponto (x, y); scale = 1 no começo. */
    fun zoomStart(x: Float, y: Float)
    fun zoomUpdate(scale: Float)
    fun zoomEnd()

    /** Comando pronto do menu (abrir app, volume, print...). */
    fun menuAction(id: String, x: Float, y: Float)

    /** O menu abriu/fechou (o PC desenha o menu dele). */
    fun menuShown(open: Boolean) {}
    fun close() {}
}

/** Controla este celular pelo serviço de acessibilidade. */
class PhoneOutput : Output {
    private val s get() = AirAccessibilityService.instance
    override val isPc = false
    override val nativeTouch get() = true
    override fun touchDown(x: Float, y: Float) { s?.touchDown(x, y) }
    override fun touchUp(x: Float, y: Float) { s?.touchUp(x, y) }

    override fun tap(x: Float, y: Float) { s?.tap(x, y) }
    override fun longPress(x: Float, y: Float) { s?.longPress(x, y) }
    override fun dragStart(x: Float, y: Float) { s?.dragStart(x, y) }
    override fun dragMove(x: Float, y: Float) { s?.dragMove(x, y) }
    override fun dragEnd(x: Float, y: Float) { s?.dragEnd(x, y) }

    // No celular, rolar é arrastar a tela com o "dedo".
    override fun scrollBegin(x: Float, y: Float) = dragStart(x, y)
    override fun scrollMove(x: Float, y: Float) = dragMove(x, y)
    override fun scrollEnd(x: Float, y: Float) = dragEnd(x, y)

    override fun scrollStep(dir: Int) {
        if (dir < 0) s?.swipe(0.5f, 0.35f, 0.5f, 0.70f, 300)
        else s?.swipe(0.5f, 0.70f, 0.5f, 0.35f, 300)
    }

    override fun nav(n: Nav) {
        s?.nav(n)
    }

    override fun zoomStart(x: Float, y: Float) { s?.zoomStart(x, y) }
    override fun zoomUpdate(scale: Float) { s?.zoomUpdate(scale) }
    override fun zoomEnd() { s?.zoomEnd() }
    override fun menuAction(id: String, x: Float, y: Float) { s?.runCommand(id) }

    // Igual ao seu dedo deslizando rápido no feed/reels.
    override fun fling(dir: Int) {
        if (dir > 0) s?.swipe(0.5f, 0.75f, 0.5f, 0.25f, 140)
        else s?.swipe(0.5f, 0.25f, 0.5f, 0.75f, 140)
    }

    // Igual ao seu dedo: desliza de lado na barrinha de navegação lá embaixo.
    override fun switchApp(dir: Int) {
        if (dir > 0) s?.swipe(0.25f, 0.993f, 0.75f, 0.993f, 220)
        else s?.swipe(0.75f, 0.993f, 0.25f, 0.993f, 220)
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
    override fun scrollBegin(x: Float, y: Float) = send("sbegin ${f(x)} ${f(y)}")
    override fun scrollMove(x: Float, y: Float) = send("smove ${f(x)} ${f(y)}")
    override fun scrollEnd(x: Float, y: Float) = send("send ${f(x)} ${f(y)}")
    override fun scrollStep(dir: Int) = send("step $dir")
    override fun nav(n: Nav) = send("nav ${n.name.lowercase(Locale.US)}")
    override fun switchApp(dir: Int) = send("switch $dir")
    override fun fling(dir: Int) = send("fling $dir")
    override fun zoomStart(x: Float, y: Float) = send("zstart ${f(x)} ${f(y)}")
    override fun zoomUpdate(scale: Float) = send("zoom ${f(scale)}")
    override fun zoomEnd() = send("zend")
    override fun menuAction(id: String, x: Float, y: Float) = send("menu $id")
    override fun menuShown(open: Boolean) = send("menushow ${if (open) 1 else 0}")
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
