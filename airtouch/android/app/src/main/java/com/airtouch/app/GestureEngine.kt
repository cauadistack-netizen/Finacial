package com.airtouch.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Configuração que pode mudar com o app ligado.
 * screenHW = altura / largura da tela controlada (celular em pé ~2.1, PC ~0.56).
 */
class EngineConfig(
    @Volatile var speed: Float = 1f,
    @Volatile var screenHW: Float = 2f
)

/**
 * O "cérebro" dos gestos: tudo é feito com o dedo indicador.
 *
 *  • Indicador levantado e mexendo           → mexe o cursor (como um mouse)
 *  • Abrir o polegar e fechar de novo         → toque / clique (o cursor não sai do lugar)
 *  • Pinça (polegar na ponta do indicador)    → segurar = toque longo / clique direito, mover = arrastar
 *  • Indicador + dedo do meio levantados     → rolar (subindo/descendo a mão)
 *  • Fechar o indicador                      → o cursor fica parado (para reposicionar a mão)
 *  • Punho / mão aberta / três dedos / chifrinho, parados → voltar / início / recentes / notificações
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

    enum class P { NONE, POINT, SCROLL, FIST, PALM, THREE, ROCK, OTHER }

    // cursor (0..1 na tela)
    private var curX = 0.5f
    private var curY = 0.5f
    private val hist = ArrayList<FloatArray>() // t, x, y

    // ponta do dedo (filtrada, em unidades da imagem)
    private val fxF = OneEuro(1.2f, 6f)
    private val fyF = OneEuro(1.2f, 6f)
    private var refX = Float.NaN   // "guia": o cursor só anda quando o dedo se afasta dela
    private var refY = Float.NaN
    private var lastT = 0L

    private var handSince = 0L

    // pose com "confirmação" (2 quadros seguidos) para não piscar entre gestos
    private var pose = P.NONE
    private var candidate = P.NONE
    private var candidateN = 0

    // clique: "piscada" do polegar (abre e fecha)
    private var thumbClosed = true
    private var thumbOpenAt = -10_000L
    private var clickPendingAt = 0L    // esperando 90ms para ter certeza que não é pinça
    private var frozenUntil = 0L       // segura o cursor parado no instante do clique
    private var anchorX = 0.5f
    private var anchorY = 0.5f

    // pinça: segurar / arrastar
    private var pinchOn = false
    private var pinchEndAt = -10_000L // logo depois de soltar a pinça o polegar volta: isso não é clique
    private var pressed = false
    private var pressStart = 0L
    private var dragging = false
    private var longFired = false

    // rolar
    private var scrolling = false
    private var scrollRefY = 0f

    // gestos de segurar
    private var holdPose = P.NONE
    private var holdSince = 0L
    private var holdFired = false
    private var holdX = 0f
    private var holdY = 0f
    private var lastNav = -10_000L

    private var flashLabel: String? = null
    private var flashUntil = 0L

    fun shutdown() = synchronized(lock) {
        release()
        stopScroll()
        hud(HudState(false, 0f, 0f, 0, false, 0f, null, null, "", false))
    }

    /** p = 21 pontos (x,y) da mão já espelhada, ou null. aspect = largura/altura da imagem. */
    fun onHand(p: FloatArray?, aspect: Float, now: Long) = synchronized(lock) { frame(p, aspect, now) }

    private fun flash(text: String, now: Long) {
        flashLabel = text
        flashUntil = now + 700
    }

    private fun dist(dx: Float, dy: Float) = hypot(dx, dy * cfg.screenHW)

    private fun frame(p: FloatArray?, aspect: Float, now: Long) {
        val pcSuffix = if (out.isPc) " → PC" else ""
        if (paused) {
            release(); stopScroll()
            pinchOn = false
            clickPendingAt = 0L
            hud(HudState(false, curX, curY, 0, false, 0f, null, null, "⏸ PAUSADO", false, showCursor = !out.isPc))
            return
        }
        if (p == null || p.size < 42) {
            release(); stopScroll()
            pinchOn = false
            clickPendingAt = 0L
            thumbClosed = true
            handSince = 0L
            refX = Float.NaN
            fxF.reset(); fyF.reset()
            pose = P.NONE; candidate = P.NONE; candidateN = 0
            holdPose = P.NONE
            hud(HudState(false, curX, curY, 0, false, 0f, null, null, "MÃO: NÃO VEJO$pcSuffix", false))
            return
        }
        if (handSince == 0L) handSince = now

        fun x(i: Int) = p[i * 2] * aspect   // x em unidades iguais às de y
        fun y(i: Int) = p[i * 2 + 1]
        fun d(a: Int, b: Int) = hypot(x(a) - x(b), y(a) - y(b))

        val size = max(d(0, 9), 0.02f)
        fun ext(tip: Int, pip: Int) = d(tip, 0) > d(pip, 0) * 1.08f
        val idx = ext(8, 6)
        val mid = ext(12, 10)
        val ring = ext(16, 14)
        val pnk = ext(20, 18)

        val raw = when {
            idx && !mid && !ring && !pnk -> P.POINT
            idx && mid && !ring && !pnk -> P.SCROLL
            !idx && !mid && !ring && !pnk -> P.FIST
            idx && mid && ring && pnk -> P.PALM
            idx && mid && ring && !pnk -> P.THREE
            idx && !mid && !ring && pnk -> P.ROCK
            else -> P.OTHER
        }
        if (raw == candidate) candidateN++ else { candidate = raw; candidateN = 1 }
        if (candidateN >= 2 || pose == P.NONE) pose = candidate

        // polegar: aberto (arminha) ou fechado (encostado no lado do indicador)
        val thumb = min(d(4, 5), d(4, 6)) / size
        if (thumb > 0.70f && !pinchOn) thumbOpenAt = now
        val wasClosed = thumbClosed
        if (thumbClosed && thumb > 0.62f) thumbClosed = false
        else if (!thumbClosed && thumb < 0.42f) thumbClosed = true

        // pinça: polegar na PONTA do indicador, com o indicador esticado para fora
        // (no punho fechado o polegar também encosta na ponta, mas o dedo fica perto do pulso)
        val tipRatio = d(4, 8) / size
        val tipOut = d(8, 0) / size
        if (!pinchOn && tipRatio < 0.30f && tipOut > 1.15f && now - handSince > 200) pinchOn = true
        else if (pinchOn && (tipRatio > 0.45f || tipOut < 1.0f)) pinchOn = false

        // ponta do dedo: um pouco da junta de baixo junto, treme menos
        val tx = 0.75f * x(8) + 0.25f * x(7)
        val ty = 0.75f * y(8) + 0.25f * y(7)
        val fx = fxF.filter(tx, now)
        val fy = fyF.filter(ty, now)
        val dt = if (lastT == 0L) 0.033f else max((now - lastT) / 1000f, 0.001f)
        lastT = now

        var label: String? = null
        var progress = 0f

        // ---------------- mover (só com o indicador levantado)
        val canMove = pose == P.POINT || pressed
        if (refX.isNaN() || !canMove) {
            refX = fx; refY = fy
        } else {
            val vx = fx - refX
            val vy = fy - refY
            val dd = hypot(vx, vy)
            val dz = 0.018f * size // folga pequena: tremidinha não mexe, movimento lento SIM
            if (dd > dz) {
                val k = (dd - dz) / dd
                val mx = vx * k
                val my = vy * k
                refX += mx; refY += my
                val hu = hypot(mx, my) / size                    // em "tamanhos de mão"
                val speed = hu / dt
                val accel = (0.35f + 0.32f * speed).coerceIn(0.35f, 2.4f) // devagar = preciso, rápido = longe
                val g = 0.55f * cfg.speed * accel
                val frozen = now < frozenUntil || clickPendingAt != 0L || (pressed && now - pressStart < 220)
                if (!frozen) {
                    curX = (curX + mx / size * g).coerceIn(0f, 1f)
                    curY = (curY + my / size * g / sqrt(max(cfg.screenHW, 0.3f))).coerceIn(0f, 1f)
                }
            }
        }
        hist.add(floatArrayOf(now.toFloat(), curX, curY))
        while (hist.size > 20) hist.removeAt(0)

        // ---------------- clique: abrir e fechar o polegar
        if (!wasClosed && thumbClosed && now - thumbOpenAt < 1500 && now - pinchEndAt > 700 &&
            pose == P.POINT && raw == P.POINT && !pinchOn && !pressed && now - handSince > 200
        ) {
            clickPendingAt = now
            setAnchor(now - 100)
            curX = anchorX; curY = anchorY
        }
        if (clickPendingAt != 0L) {
            if (pinchOn || pose != P.POINT) {
                clickPendingAt = 0L // virou pinça ou fechou a mão: não é clique
            } else if (now - clickPendingAt >= 90) {
                clickPendingAt = 0L
                frozenUntil = now + 150
                out.tap(anchorX, anchorY)
                flash(if (out.isPc) "CLIQUE" else "TOQUE", now)
            }
        }

        // ---------------- pinça: segurar = toque longo, mover = arrastar
        if (pinchOn && !pressed) {
            pressed = true
            pressStart = now
            dragging = false
            longFired = false
            setAnchor(now - 120)
            curX = anchorX; curY = anchorY
        } else if (!pinchOn && pressed) {
            release()
            pinchEndAt = now
        }
        if (pressed) {
            if (!dragging && !longFired) {
                if (dist(curX - anchorX, curY - anchorY) > 0.035f) {
                    dragging = true
                    out.dragStart(anchorX, anchorY)
                } else {
                    progress = ((now - pressStart) / 650f).coerceIn(0f, 1f)
                    label = "SEGURANDO"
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
                label = "ARRASTANDO"
            }
        }

        // ---------------- rolar (indicador + dedo do meio)
        if (pose == P.SCROLL && !pressed) {
            if (!scrolling) {
                scrolling = true
                scrollRefY = fy
                out.scrollBegin(curX, curY)
            }
            val dy = (fy - scrollRefY) / size * 0.6f / sqrt(max(cfg.screenHW, 0.3f)) * cfg.speed
            out.scrollMove(curX, (curY + dy).coerceIn(0f, 1f))
            label = "ROLANDO"
        } else {
            stopScroll()
        }

        // ---------------- gestos de segurar parado
        val nav = when (pose) {
            P.FIST -> Nav.BACK
            P.PALM -> Nav.HOME
            P.THREE -> Nav.RECENTS
            P.ROCK -> Nav.NOTIFICATIONS
            else -> null
        }
        if (nav != null && !pressed && now - handSince > 400) {
            val hx = x(9); val hy = y(9)
            if (holdPose != pose) {
                holdPose = pose; holdSince = now; holdFired = false; holdX = hx; holdY = hy
            }
            if (hypot(hx - holdX, hy - holdY) > size * 0.35f) { // a mão está andando: não conta
                holdSince = now; holdX = hx; holdY = hy
            }
            if (!holdFired) {
                val need = if (pose == P.PALM) 1000f else 800f
                progress = ((now - holdSince) / need).coerceIn(0f, 1f)
                label = navName(nav)
                if (progress >= 1f && now - lastNav > 1200) {
                    holdFired = true
                    lastNav = now
                    out.nav(nav)
                    flash(navName(nav), now)
                    progress = 0f
                }
            }
        } else {
            holdPose = P.NONE
        }

        out.move(curX, curY)
        if (flashLabel != null && now < flashUntil) label = flashLabel
        val status = when {
            pressed -> "● PINÇA"
            pose == P.POINT -> "● DEDO"
            pose == P.SCROLL -> "● ROLAR"
            else -> "● MÃO (levante o indicador)"
        } + pcSuffix
        hud(HudState(true, curX, curY, 1, pressed, progress, label, p, status, false, showCursor = !out.isPc))
    }

    private fun navName(n: Nav) = when (n) {
        Nav.BACK -> "VOLTAR"
        Nav.HOME -> if (out.isPc) "ÁREA DE TRABALHO" else "INÍCIO"
        Nav.RECENTS -> if (out.isPc) "JANELAS" else "RECENTES"
        Nav.NOTIFICATIONS -> "NOTIFICAÇÕES"
    }

    private fun setAnchor(t: Long) {
        // o lugar do cursor um instante antes (antes do dedo balançar com o polegar)
        var best: FloatArray? = null
        var bestDiff = Long.MAX_VALUE
        for (h in hist) {
            val diff = abs(h[0].toLong() - t)
            if (diff < bestDiff) { bestDiff = diff; best = h }
        }
        anchorX = best?.get(1) ?: curX
        anchorY = best?.get(2) ?: curY
    }

    private fun release() {
        if (!pressed) return
        pressed = false
        if (dragging) out.dragEnd(curX, curY)
        dragging = false
        longFired = false
    }

    private fun stopScroll() {
        if (!scrolling) return
        scrolling = false
        out.scrollEnd(curX, curY)
    }
}
