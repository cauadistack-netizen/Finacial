package com.airtouch.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Um botão da barra lateral (coordenadas 0..1 da tela controlada). */
class DockItem(
    val x0: Float, val y0: Float, val x1: Float, val y1: Float,
    val action: DockAction, val icon: String, val name: String
) {
    fun contains(x: Float, y: Float) = x in x0..x1 && y in y0..y1
}

enum class DockAction { BACK, HOME, RECENTS, NOTIFICATIONS, SCROLL_UP, SCROLL_DOWN }

/** Bordas da tela, de onde saem os gestos de navegação (igual ao HyperOS do Poco). */
enum class Edge { NONE, BOTTOM, LEFT, RIGHT, TOP }

/** O que o gesto de borda vai fazer quando você soltar. */
enum class EdgeAction(val label: String) {
    HOME("INÍCIO"), RECENTS("APPS RECENTES"), BACK("← VOLTAR"),
    SWITCH_LEFT("◀ TROCAR APP"), SWITCH_RIGHT("TROCAR APP ▶"),
    NOTIFICATIONS("NOTIFICAÇÕES"), QUICK_SETTINGS("CENTRAL DE CONTROLE")
}

/**
 * Configuração que pode mudar com o app ligado.
 * reach     = alcance: maior = a "tela no ar" fica menor (mexe menos a mão).
 * screenHW  = altura / largura da tela controlada (celular em pé ~2.1, PC ~0.56).
 */
class EngineConfig(
    @Volatile var reach: Float = 1f,
    @Volatile var screenHW: Float = 2f,
    @Volatile var dock: List<DockItem> = emptyList(),
    @Volatile var rightEdgeBack: Boolean = true   // no PC a borda direita tem os botões de rolar
)

/**
 * O "cérebro" dos gestos: é como uma tela de toque no ar, com a mão em "L"
 * (indicador para cima, polegar aberto para o lado).
 *
 *  • A ponta do indicador é o cursor: onde o dedo está, o cursor está.
 *  • Fechar o polegar no indicador = encostar na tela; abrir = soltar:
 *        fechar e abrir      → toque / clique
 *        fechar e manter     → toque longo / clique direito
 *        fechar e mover      → arrastar (no celular, é assim que se rola a tela)
 *  • Passar o dedo RÁPIDO para cima/baixo (sem fechar o polegar) → próximo/anterior (feed, reels)
 *
 * Navegação igual à do celular com gestos (HyperOS): feche o polegar NA BORDA e deslize:
 *        de baixo para cima          → início   (subir e segurar → apps recentes)
 *        na borda de baixo, de lado  → trocar de app
 *        da esquerda/direita p/ dentro → voltar
 *        de cima para baixo          → notificações (esquerda) / central de controle (direita)
 * Fechar o polegar na borda SEM deslizar continua sendo um toque normal.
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
    private val fxF = OneEuro(1.0f, 3f)
    private val fyF = OneEuro(1.0f, 3f)
    private var lastT = 0L
    private var handSince = 0L

    // polegar: só toca depois de ter visto o polegar ABERTO (o "L"), para não tocar sozinho
    private var thumbArmed = false
    private var closeN = 0

    // deslizar rápido (feed, reels)
    private val rawHist = ArrayList<FloatArray>() // t, x, y sem filtro
    private var lastFling = -10_000L
    private var lastFlingDir = 0

    // toque
    private var touching = false
    private var touchStart = 0L
    private var anchorX = 0.5f
    private var anchorY = 0.5f
    private var dragging = false
    private var longFired = false
    private var dockHit: DockItem? = null
    private var lastRepeat = 0L
    private var frozenUntil = 0L

    // gesto de borda
    private var edge = Edge.NONE
    private var edgeActive = false
    private var edgeAction: EdgeAction? = null
    private var edgeMovedAt = 0L
    private var edgeLastX = 0f
    private var edgeLastY = 0f

    private var flashLabel: String? = null
    private var flashUntil = 0L

    fun shutdown() = synchronized(lock) {
        endTouch(cancel = true)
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

    /** Área da câmera que vira a tela inteira (a "tela no ar"). */
    fun box(): FloatArray {
        // Fica mais para cima na câmera: o resto da mão fica ABAIXO da ponta do dedo,
        // então mesmo com o dedo na borda de baixo a mão inteira continua aparecendo.
        val w = (0.6f / cfg.reach).coerceIn(0.25f, 0.95f)
        val cy = max(0.33f, w / 2 + 0.02f)
        return floatArrayOf(0.5f - w / 2, cy - w / 2, 0.5f + w / 2, cy + w / 2)
    }

    /** Em qual borda o ponto está (as bordas são largas para ficar fácil com o dedo no ar). */
    fun edgeAt(x: Float, y: Float): Edge = when {
        y > 0.90f -> Edge.BOTTOM
        x < 0.08f -> Edge.LEFT
        x > 0.92f && cfg.rightEdgeBack -> Edge.RIGHT
        y < 0.06f -> Edge.TOP
        else -> Edge.NONE
    }

    private fun state(visible: Boolean, progress: Float, label: String?, p: FloatArray?, status: String) =
        HudState(
            visible, curX, curY, 1, touching, progress, label, p, status, false,
            showCursor = !out.isPc, hover = if (visible) dockAt(curX, curY) else null,
            dock = if (out.isPc) emptyList() else cfg.dock, box = box(),
            edge = when {
                !visible -> Edge.NONE
                touching -> if (edgeActive) edge else Edge.NONE
                dockAt(curX, curY) != null -> Edge.NONE
                else -> edgeAt(curX, curY)
            }
        )

    private fun frame(p: FloatArray?, aspect: Float, now: Long) {
        val dt = if (lastT == 0L) 0.033f else ((now - lastT) / 1000f).coerceIn(0.001f, 0.2f)
        lastT = now
        val pc = if (out.isPc) " → PC" else ""
        if (paused) {
            endTouch(cancel = true)
            hud(state(false, 0f, null, null, "⏸ PAUSADO"))
            return
        }
        if (p == null || p.size < 42) {
            endTouch(cancel = true)
            handSince = 0L
            thumbArmed = false
            closeN = 0
            rawHist.clear()
            fxF.reset(); fyF.reset()
            hud(state(false, 0f, null, null, "MOSTRE O INDICADOR PARA A CÂMERA$pc"))
            return
        }
        if (handSince == 0L) handSince = now

        fun x(i: Int) = p[i * 2] * aspect   // x em unidades iguais às de y (para medir distâncias)
        fun y(i: Int) = p[i * 2 + 1]
        fun d(a: Int, b: Int) = hypot(x(a) - x(b), y(a) - y(b))

        // ---------- cursor = ponta do indicador dentro da "tela no ar"
        val tx = 0.8f * p[16] + 0.2f * p[14]
        val ty = 0.8f * p[17] + 0.2f * p[15]
        val b = box()
        val rx = ((tx - b[0]) / (b[2] - b[0])).coerceIn(-0.05f, 1.05f)
        val ry = ((ty - b[1]) / (b[3] - b[1])).coerceIn(-0.05f, 1.05f)
        val fx = fxF.filter(rx, now).coerceIn(0f, 1f)
        val fy = fyF.filter(ry, now).coerceIn(0f, 1f)
        if (now >= frozenUntil) {
            curX = fx; curY = fy
        }
        hist.add(floatArrayOf(now.toFloat(), curX, curY))
        while (hist.size > 20) hist.removeAt(0)
        rawHist.add(floatArrayOf(now.toFloat(), rx, ry))
        while (rawHist.size > 12) rawHist.removeAt(0)

        // ---------- polegar: aberto (L) ou fechado no indicador
        val size = max(d(0, 9), 0.02f)
        val thumb = minOf(d(4, 5), d(4, 6), d(4, 7), d(4, 8)) / size
        val pointing = d(8, 0) > d(6, 0) * 1.08f          // indicador esticado
        if (thumb > 0.60f && pointing) thumbArmed = true
        closeN = if (thumb < 0.40f) closeN + 1 else 0
        val wantTouch = if (touching) thumb < 0.52f
        else thumbArmed && pointing && closeN >= 2 && now - handSince > 250
        val thumbProgress = if (thumbArmed) ((0.62f - thumb) / 0.22f).coerceIn(0f, 1f) else 0f

        // ---------- deslizar rápido para cima/baixo (só com o polegar aberto)
        if (!touching && thumbArmed) checkFling(now)

        var label: String? = null
        var progress = if (touching) 0f else thumbProgress

        if (wantTouch && !touching) {
            touching = true
            // o lugar do cursor um instante antes (fechar o polegar balança um pouco a mão)
            var best: FloatArray? = null
            var bestDiff = Long.MAX_VALUE
            for (h in hist) {
                val diff = abs(h[0].toLong() - (now - 120))
                if (diff < bestDiff) { bestDiff = diff; best = h }
            }
            anchorX = best?.get(1) ?: curX
            anchorY = best?.get(2) ?: curY
            curX = anchorX; curY = anchorY
            frozenUntil = now + 180
            touchStart = now
            dragging = false
            longFired = false
            dockHit = dockAt(anchorX, anchorY)
            lastRepeat = 0L
            edge = if (dockHit == null) edgeAt(anchorX, anchorY) else Edge.NONE
            edgeActive = false
            edgeAction = null
        } else if (!wantTouch && touching) {
            endTouch(cancel = false)
        }

        if (touching) {
            val dk = dockHit
            if (dk != null) {
                label = dk.name
                if (dk.action == DockAction.SCROLL_UP || dk.action == DockAction.SCROLL_DOWN) {
                    if (now - lastRepeat > 220) {
                        lastRepeat = now
                        out.scrollStep(if (dk.action == DockAction.SCROLL_UP) -1 else 1)
                    }
                }
                curX = anchorX; curY = anchorY
            } else if (edgeActive) {
                updateEdge(now)
                label = edgeAction?.label ?: edgeHint()
                progress = if (edgeAction == EdgeAction.HOME) ((now - edgeMovedAt) / 450f).coerceIn(0f, 1f) else 0f
            } else if (!dragging && !longFired) {
                if (dist(curX - anchorX, curY - anchorY) > 0.04f) {
                    if (edge != Edge.NONE) {
                        // começou na borda e deslizou: é gesto de navegação, não arrastar
                        edgeActive = true
                        edgeMovedAt = now; edgeLastX = curX; edgeLastY = curY
                        updateEdge(now)
                        label = edgeAction?.label ?: edgeHint()
                    } else {
                        dragging = true
                        out.dragStart(anchorX, anchorY)
                    }
                } else {
                    progress = ((now - touchStart) / 700f).coerceIn(0f, 1f)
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
        val status = when {
            touching -> "● TOCANDO"
            !pointing -> "● FAÇA UM L COM A MÃO"
            !thumbArmed -> "● ABRA O POLEGAR (L)"
            else -> "● APONTANDO"
        }
        hud(state(true, progress, label, p, status + pc))
    }

    /** Dedo passou rápido para cima ou para baixo: rola um item (feed, reels, stories). */
    private fun checkFling(now: Long) {
        if (rawHist.size < 4 || now - lastFling < 600) return
        val last = rawHist.last()
        // compara com ~180ms atrás
        var old = rawHist.first()
        for (h in rawHist) if (now - h[0].toLong() <= 180) { old = h; break }
        val dt = (last[0] - old[0]) / 1000f
        if (dt < 0.08f) return
        val dx = last[1] - old[1]
        val dy = last[2] - old[2]
        if (abs(dy) < 0.30f || abs(dy) / dt < 1.8f || abs(dx) > abs(dy) * 0.6f) return
        val dir = if (dy < 0) 1 else -1                     // dedo subiu = próximo
        // a mão voltando depois de um deslize não conta como deslize ao contrário
        if (dir == -lastFlingDir && now - lastFling < 1100) return
        lastFling = now
        lastFlingDir = dir
        out.fling(dir)
        flash(if (dir > 0) "↑ PRÓXIMO" else "↓ ANTERIOR", now)
    }

    private fun edgeHint() = when (edge) {
        Edge.BOTTOM -> "↑ SUBA PARA O INÍCIO"
        Edge.LEFT, Edge.RIGHT -> "DESLIZE PARA DENTRO = VOLTAR"
        Edge.TOP -> "↓ DESÇA"
        Edge.NONE -> null
    }

    /** Decide o gesto de borda pelo caminho do dedo desde o toque. */
    private fun updateEdge(now: Long) {
        if (hypot(curX - edgeLastX, (curY - edgeLastY) * cfg.screenHW) > 0.012f) {
            edgeMovedAt = now; edgeLastX = curX; edgeLastY = curY
        }
        val dx = curX - anchorX
        val dy = curY - anchorY
        edgeAction = when (edge) {
            Edge.BOTTOM -> when {
                abs(dx) > 0.15f && abs(dx) > -dy * cfg.screenHW -> if (dx > 0) EdgeAction.SWITCH_RIGHT else EdgeAction.SWITCH_LEFT
                -dy > 0.10f -> if (now - edgeMovedAt > 450) EdgeAction.RECENTS else EdgeAction.HOME
                else -> null
            }
            Edge.LEFT -> if (dx > 0.12f) EdgeAction.BACK else null
            Edge.RIGHT -> if (-dx > 0.12f) EdgeAction.BACK else null
            Edge.TOP -> if (dy > 0.08f) {
                if (anchorX < 0.5f) EdgeAction.NOTIFICATIONS else EdgeAction.QUICK_SETTINGS
            } else null
            Edge.NONE -> null
        }
    }

    private fun endTouch(cancel: Boolean) {
        if (!touching) return
        val dk = dockHit
        when {
            dragging -> out.dragEnd(curX, curY)
            cancel || longFired -> {}
            edgeActive -> edgeAction?.let { a ->
                when (a) {
                    EdgeAction.HOME -> out.nav(Nav.HOME)
                    EdgeAction.RECENTS -> out.nav(Nav.RECENTS)
                    EdgeAction.BACK -> out.nav(Nav.BACK)
                    EdgeAction.SWITCH_LEFT -> out.switchApp(-1)
                    EdgeAction.SWITCH_RIGHT -> out.switchApp(1)
                    EdgeAction.NOTIFICATIONS -> out.nav(Nav.NOTIFICATIONS)
                    EdgeAction.QUICK_SETTINGS -> out.nav(Nav.QUICK_SETTINGS)
                }
                flash(a.label, lastT)
            }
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
        touching = false
        dragging = false
        longFired = false
        dockHit = null
        thumbArmed = false   // precisa abrir o polegar de novo para o próximo toque
        closeN = 0
        edgeActive = false
        edgeAction = null
        edge = Edge.NONE
    }

    companion object {
        /** Barra lateral do PC (direita da tela). Igual no programa do PC. */
        fun pcDock(): List<DockItem> = stack(
            0.962f, 0.998f, 0.075f,
            listOf(
                Triple(DockAction.SCROLL_UP, "▲", "ROLAR ↑"),
                Triple(DockAction.SCROLL_DOWN, "▼", "ROLAR ↓")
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
