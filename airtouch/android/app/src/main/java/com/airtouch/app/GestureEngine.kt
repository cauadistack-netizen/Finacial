package com.airtouch.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/** Um botão da barra lateral (coordenadas 0..1 da tela controlada). */
class DockItem(
    val x0: Float, val y0: Float, val x1: Float, val y1: Float,
    val action: DockAction, val icon: String, val name: String
) {
    fun contains(x: Float, y: Float) = x in x0..x1 && y in y0..y1
}

enum class DockAction { BACK, HOME, RECENTS, NOTIFICATIONS, SCROLL_UP, SCROLL_DOWN }

/**
 * Configuração que pode mudar com o app ligado.
 * screenHW = altura / largura da tela controlada (celular em pé ~2.1, PC ~0.56).
 */
class EngineConfig(
    @Volatile var speed: Float = 1f,
    @Volatile var screenHW: Float = 2f,
    @Volatile var dock: List<DockItem> = emptyList()
)

/**
 * O "cérebro" dos gestos. Só dois movimentos:
 *
 *  • Mexer a mão  → mexe o cursor (como um mouse; a mão pode estar em qualquer parte da câmera)
 *  • Pinça (juntar polegar e indicador):
 *        juntar e soltar  → toque / clique
 *        segurar parado   → toque longo / clique direito
 *        segurar e mover  → arrastar (no celular, é assim que se rola a tela)
 *
 * Voltar, início, recentes e notificações ficam em botões na lateral da tela:
 * leve o cursor até o botão e faça a pinça.
 *
 * Não usa nada do Android, para poder ser testado no computador.
 */
class GestureEngine(
    private val out: Output,
    val cfg: EngineConfig,
    private val hud: (HudState) -> Unit
) {
    private val lock = Any()

    @Volatile
    var paused = false

    private var curX = 0.5f
    private var curY = 0.5f
    private val hist = ArrayList<FloatArray>() // t, x, y

    // centro da palma (filtrado). O cursor anda quando a palma se afasta da "guia".
    private val fxF = OneEuro(1.2f, 6f)
    private val fyF = OneEuro(1.2f, 6f)
    private var refX = Float.NaN
    private var refY = Float.NaN
    private var lastT = 0L
    private var handSince = 0L

    // pinça
    private var pinchOn = false
    private var pressStart = 0L
    private var anchorX = 0.5f
    private var anchorY = 0.5f
    private var dragging = false
    private var longFired = false
    private var dockHit: DockItem? = null
    private var lastRepeat = 0L
    private var frozenUntil = 0L

    private var flashLabel: String? = null
    private var flashUntil = 0L

    fun shutdown() = synchronized(lock) {
        endPinch(cancel = true)
        hud(HudState(false, 0f, 0f, 0, false, 0f, null, null, "", false))
    }

    /** p = 21 pontos (x,y) da mão já espelhada, ou null. aspect = largura/altura da imagem. */
    fun onHand(p: FloatArray?, aspect: Float, now: Long) = synchronized(lock) { frame(p, aspect, now) }

    private fun flash(text: String, now: Long) {
        flashLabel = text
        flashUntil = now + 700
    }

    private fun dist(dx: Float, dy: Float) = hypot(dx, dy * cfg.screenHW)

    private fun dockAt(x: Float, y: Float) = cfg.dock.firstOrNull { it.contains(x, y) }

    private fun state(visible: Boolean, progress: Float, label: String?, p: FloatArray?, status: String) =
        HudState(
            visible, curX, curY, 1, pinchOn, progress, label, p, status, false,
            showCursor = !out.isPc, hover = if (visible) dockAt(curX, curY) else null,
            dock = if (out.isPc) emptyList() else cfg.dock
        )

    private fun frame(p: FloatArray?, aspect: Float, now: Long) {
        lastT = now
        val pc = if (out.isPc) " → PC" else ""
        if (paused) {
            endPinch(cancel = true)
            hud(state(false, 0f, null, null, "⏸ PAUSADO"))
            return
        }
        if (p == null || p.size < 42) {
            endPinch(cancel = true)
            handSince = 0L
            refX = Float.NaN
            fxF.reset(); fyF.reset()
            hud(state(false, 0f, null, null, "MOSTRE A MÃO PARA A CÂMERA$pc"))
            return
        }
        if (handSince == 0L) handSince = now

        fun x(i: Int) = p[i * 2] * aspect   // x em unidades iguais às de y
        fun y(i: Int) = p[i * 2 + 1]
        fun d(a: Int, b: Int) = hypot(x(a) - x(b), y(a) - y(b))
        val size = max(d(0, 9), 0.02f)

        // ---------- cursor: segue o centro da palma (quase não mexe quando você junta os dedos)
        val cx = (x(0) + x(5) + x(9) + x(13) + x(17)) / 5f
        val cy = (y(0) + y(5) + y(9) + y(13) + y(17)) / 5f
        val fx = fxF.filter(cx, now)
        val fy = fyF.filter(cy, now)
        if (refX.isNaN()) {
            refX = fx; refY = fy
        } else {
            val vx = fx - refX
            val vy = fy - refY
            val dd = hypot(vx, vy)
            val dz = 0.015f * size // folga pequena: tremidinha não mexe, movimento lento SIM
            if (dd > dz) {
                val k = (dd - dz) / dd
                val mx = vx * k
                val my = vy * k
                refX += mx; refY += my
                val dt = max(hist.lastOrNull()?.let { (now - it[0].toLong()) / 1000f } ?: 0.033f, 0.001f)
                val speed = hypot(mx, my) / size / dt                      // "tamanhos de mão" por segundo
                val accel = (0.45f + 0.35f * speed).coerceIn(0.45f, 2.6f)  // devagar = preciso, rápido = longe
                val g = 0.9f * cfg.speed * accel
                if (now >= frozenUntil) {
                    curX = (curX + mx / size * g).coerceIn(0f, 1f)
                    curY = (curY + my / size * g / sqrt(max(cfg.screenHW, 0.3f))).coerceIn(0f, 1f)
                }
            }
        }
        hist.add(floatArrayOf(now.toFloat(), curX, curY))
        while (hist.size > 20) hist.removeAt(0)

        // ---------- pinça: polegar na ponta do indicador
        // (no punho fechado o polegar também encosta, mas o indicador fica perto do pulso)
        val tipRatio = d(4, 8) / size
        val tipOut = d(8, 0) / size
        val was = pinchOn
        if (!pinchOn && tipRatio < 0.30f && tipOut > 1.05f && now - handSince > 200) pinchOn = true
        else if (pinchOn && tipRatio > 0.45f) pinchOn = false

        var label: String? = null
        var progress = 0f

        if (pinchOn && !was) {
            // o lugar do cursor ~120ms antes: antes da mão balançar para juntar os dedos
            var best: FloatArray? = null
            var bestDiff = Long.MAX_VALUE
            for (h in hist) {
                val diff = abs(h[0].toLong() - (now - 120))
                if (diff < bestDiff) { bestDiff = diff; best = h }
            }
            anchorX = best?.get(1) ?: curX
            anchorY = best?.get(2) ?: curY
            curX = anchorX; curY = anchorY
            frozenUntil = now + 200
            pressStart = now
            dragging = false
            longFired = false
            dockHit = dockAt(anchorX, anchorY)
            lastRepeat = 0L
        } else if (!pinchOn && was) {
            pinchOn = true // para o endPinch saber o que terminar
            endPinch(cancel = false)
        }

        if (pinchOn) {
            val dk = dockHit
            if (dk != null) {
                // botão da lateral: rolar repete enquanto segura; os outros agem ao soltar
                label = dk.name
                if (dk.action == DockAction.SCROLL_UP || dk.action == DockAction.SCROLL_DOWN) {
                    if (now - lastRepeat > 220) {
                        lastRepeat = now
                        out.scrollStep(if (dk.action == DockAction.SCROLL_UP) -1 else 1)
                    }
                }
                curX = anchorX; curY = anchorY
            } else if (!dragging && !longFired) {
                if (dist(curX - anchorX, curY - anchorY) > 0.035f) {
                    dragging = true
                    out.dragStart(anchorX, anchorY)
                } else {
                    progress = ((now - pressStart) / 700f).coerceIn(0f, 1f)
                    if (progress >= 1f) {
                        longFired = true
                        out.longPress(anchorX, anchorY)
                        flash(if (out.isPc) "CLIQUE DIREITO" else "TOQUE LONGO", now)
                        progress = 0f
                    }
                }
            }
            if (dragging) {
                out.dragMove(curX, curY)
                label = if (out.isPc) "ARRASTANDO" else "ARRASTANDO / ROLANDO"
            }
        }

        out.move(curX, curY)
        if (flashLabel != null && now < flashUntil) label = flashLabel
        hud(state(true, progress, label, p, (if (pinchOn) "● PINÇA" else "● MÃO") + pc))
    }

    private fun endPinch(cancel: Boolean) {
        if (!pinchOn) return
        val dk = dockHit
        when {
            dragging -> out.dragEnd(curX, curY)
            cancel || longFired -> {}
            dk != null -> {
                when (dk.action) {
                    DockAction.BACK -> out.nav(Nav.BACK)
                    DockAction.HOME -> out.nav(Nav.HOME)
                    DockAction.RECENTS -> out.nav(Nav.RECENTS)
                    DockAction.NOTIFICATIONS -> out.nav(Nav.NOTIFICATIONS)
                    DockAction.SCROLL_UP, DockAction.SCROLL_DOWN ->
                        if (lastRepeat == 0L) out.scrollStep(if (dk.action == DockAction.SCROLL_UP) -1 else 1)
                }
                flash(dk.name, lastT)
            }
            else -> {
                out.tap(anchorX, anchorY)
                flash(if (out.isPc) "CLIQUE" else "TOQUE", lastT)
            }
        }
        pinchOn = false
        dragging = false
        longFired = false
        dockHit = null
    }

    companion object {
        /** Barra lateral do PC (direita da tela). Igual no programa do PC. */
        fun pcDock(): List<DockItem> = stack(
            0.962f, 0.998f, 0.075f,
            listOf(
                Triple(DockAction.SCROLL_UP, "▲", "ROLAR ↑"),
                Triple(DockAction.SCROLL_DOWN, "▼", "ROLAR ↓"),
                Triple(DockAction.BACK, "◀", "VOLTAR"),
                Triple(DockAction.HOME, "⌂", "ÁREA DE TRABALHO"),
                Triple(DockAction.RECENTS, "▢", "JANELAS")
            )
        )

        /** Barra lateral do celular. w/h = largura/altura do botão em frações da tela. */
        fun phoneDock(w: Float, h: Float): List<DockItem> = stack(
            1f - w - 0.01f, 0.99f, h,
            listOf(
                Triple(DockAction.BACK, "◀", "VOLTAR"),
                Triple(DockAction.HOME, "●", "INÍCIO"),
                Triple(DockAction.RECENTS, "▢", "RECENTES"),
                Triple(DockAction.NOTIFICATIONS, "▼", "NOTIFICAÇÕES")
            )
        )

        private fun stack(x0: Float, x1: Float, h: Float, items: List<Triple<DockAction, String, String>>): List<DockItem> {
            val top = 0.5f - h * items.size / 2f
            return items.mapIndexed { i, (a, icon, name) ->
                DockItem(x0, top + i * h, x1, top + (i + 1) * h, a, icon, name)
            }
        }
    }
}
