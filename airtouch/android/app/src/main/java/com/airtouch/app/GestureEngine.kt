package com.airtouch.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Configuração que pode mudar com o app ligado.
 * screenHW = altura / largura da tela controlada (celular em pé ~2.1, PC ~0.56).
 */
class EngineConfig(
    @Volatile var mode: Mode = Mode.HAND,
    @Volatile var handGain: Float = 1f,
    @Volatile var eyeGain: Float = 1f,
    @Volatile var dwell: Boolean = false,
    @Volatile var edgeScroll: Boolean = false,
    @Volatile var screenHW: Float = 2f
)

/**
 * O "cérebro" dos gestos. Recebe os pontos da mão e do rosto, decide o que a pessoa
 * quer fazer e manda para um [Output] (este celular ou um PC).
 *
 * Não usa nada do Android, para poder ser testado no computador.
 * Todas as funções recebem o tempo atual em milissegundos.
 */
class GestureEngine(
    private val out: Output,
    val cfg: EngineConfig,
    private val hud: (HudState) -> Unit
) {
    private val lock = Any()

    @Volatile
    var paused = false

    // ------------------------------------------------------------------ cursor
    private var curX = 0.5f
    private var curY = 0.5f
    // filtro da posição da palma na câmera (o cursor anda pela diferença, como um mouse)
    private val hxF = OneEuro(2.0f, 25f)
    private val hyF = OneEuro(2.0f, 25f)
    private var palmX = Float.NaN
    private var palmY = Float.NaN
    private var palmT = 0L
    private var lastHandMove = 0L     // última vez que a mão mexeu o cursor ou fez pinça
    private var scrollStartY = 0f     // onde a palma estava ao começar a rolagem
    private var gazeFollow = false    // modo mãos+olhos: o cursor está indo para onde você olha
    private val gxF = OneEuro(0.6f, 2.5f)
    private val gyF = OneEuro(0.6f, 2.5f)
    private val hist = ArrayList<FloatArray>() // t, x, y (só da mão)

    // ------------------------------------------------------------------ mão
    private var handSince = 0L
    private var lastHandSeen = 0L

    /** 0 = sem pinça, 1 = polegar+indicador (tocar/arrastar), 2 = polegar+médio (rolar). */
    private var pinch = 0
    private var activePinch = 0 // a pinça que começou de verdade (para saber o que terminar)
    private var pinchStart = 0L
    private var anchorX = 0.5f
    private var anchorY = 0.5f
    private var dragging = false
    private var longFired = false

    private var holdPose = Pose.NONE
    private var holdSince = 0L
    private var holdFired = false
    private var holdPx = 0f
    private var holdPy = 0f
    private var lastNav = 0L

    // ------------------------------------------------------------------ olhos
    private val calPoints = arrayOf(
        floatArrayOf(0.5f, 0.5f),
        floatArrayOf(0.12f, 0.12f),
        floatArrayOf(0.88f, 0.12f),
        floatArrayOf(0.88f, 0.88f),
        floatArrayOf(0.12f, 0.88f)
    )
    private val calStepMs = 1600L
    private val calSettleMs = 650L
    private var calStart = -1L      // -1 = precisa calibrar quando o rosto aparecer
    private var calibrating = false
    private val calSamples = ArrayList<FloatArray>() // tx, ty, h, v, nx, ny

    private var modelX: FloatArray? = null // a0, a1(h), a2(nx)
    private var modelY: FloatArray? = null // b0, b1(v), b2(ny)

    private var eyesClosed = false
    private var closeStart = 0L
    private val gazeHist = ArrayList<FloatArray>()
    private var dwellX = 0.5f
    private var dwellY = 0.5f
    private var dwellSince = 0L
    private var dwellFired = true
    private var edgeDir = 0
    private var edgeSince = 0L
    private var lastEdgeScroll = 0L

    // ------------------------------------------------------------------ aviso na tela
    private var flashLabel: String? = null
    private var flashUntil = 0L

    // ==================================================================
    // Entradas
    // ==================================================================

    fun recalibrate() = synchronized(lock) {
        calStart = -1L
        calibrating = false
        eyesClosed = false
        // mostra "procurando o rosto" até a calibração começar
        hud(HudState(true, 0.5f, 0.5f, 2, false, 0f, null, null, "RECALIBRANDO: OLHE PARA A CÂMERA", true))
    }

    fun shutdown() = synchronized(lock) {
        endPinch(curX, curY, cancel = true)
        if (calibrating) out.showCalibration(0.5f, 0.5f, false)
        hud(HudState(false, 0f, 0f, 0, false, 0f, null, null, "", false))
    }

    /** p = 21 pontos (x,y) da mão já espelhada, ou null. aspect = largura/altura da imagem. */
    fun onHand(p: FloatArray?, aspect: Float, now: Long) = synchronized(lock) { handLocked(p, aspect, now) }

    /** p = 478 pontos (x,y) do rosto, ou null. blink = 0..1 quanto cada olho está fechado. */
    fun onFace(p: FloatArray?, blinkL: Float, blinkR: Float, now: Long) =
        synchronized(lock) { faceLocked(p, blinkL, blinkR, now) }

    // ==================================================================
    // Mão
    // ==================================================================

    private fun dist(dx: Float, dy: Float) = hypot(dx, dy * cfg.screenHW)

    private fun handLocked(p: FloatArray?, aspect: Float, now: Long) {
        lastNow = now
        if (cfg.mode == Mode.EYES) return
        if (calibrating) return
        if (paused) {
            endPinch(curX, curY, cancel = true)
            push(HudState(false, curX, curY, 0, false, 0f, null, null, "⏸ PAUSADO", false, showCursor = !out.isPc))
            return
        }

        if (p == null || p.size < 42) {
            endPinch(curX, curY, cancel = false)
            holdPose = Pose.NONE
            handSince = 0L
            hxF.reset(); hyF.reset()
            palmX = Float.NaN
            if (cfg.mode == Mode.HAND || now - lastFaceUse > 400) {
                push(HudState(false, curX, curY, 0, false, 0f, null, null, "MÃO: NÃO VEJO", false))
            }
            return
        }
        if (handSince == 0L) handSince = now
        lastHandSeen = now

        fun x(i: Int) = p[i * 2]
        fun y(i: Int) = p[i * 2 + 1]
        fun d(a: Int, b: Int) = hypot((x(a) - x(b)) * aspect, y(a) - y(b))

        val size = max(d(0, 9), 0.01f)
        fun ext(tip: Int, pip: Int) = d(tip, 0) > d(pip, 0) * 1.08f
        val idx = ext(8, 6)
        val mid = ext(12, 10)
        val ring = ext(16, 14)
        val pnk = ext(20, 18)

        val rIdx = d(4, 8) / size
        val rMid = d(4, 12) / size
        // No punho fechado o polegar encosta no indicador; isso NÃO é pinça.
        val idxOut = d(8, 0) > size * 1.05f
        val midOut = d(12, 0) > size * 1.05f

        // ---- cursor: segue o centro da palma (não treme quando você faz a pinça)
        val cx = (x(0) + x(5) + x(9) + x(13) + x(17)) / 5f
        val cy = (y(0) + y(5) + y(9) + y(13) + y(17)) / 5f
        // Igual a um mouse: o cursor anda o quanto a mão anda, não importa em que
        // parte da câmera ela está. (Antes a posição na câmera virava a posição na
        // tela, e com a mão num canto da imagem o cursor ficava preso no canto.)
        val fx = hxF.filter(cx, now)
        val fy = hyF.filter(cy, now)
        if (!palmX.isNaN()) {
            val dx = fx - palmX
            val dy = fy - palmY
            val dt = max((now - palmT) / 1000f, 0.001f)
            val speed = hypot(dx, dy) / dt                        // em "câmeras por segundo"
            val accel = 0.55f + 0.9f * min(speed, 1.5f)            // devagar = preciso, rápido = longe
            val g = 2.6f * cfg.handGain * accel
            if (hypot(dx, dy) > 0.0012f && activePinch != 2) {   // ignora tremidinha; parado ao rolar
                curX = (curX + dx * g).coerceIn(0f, 1f)
                curY = (curY + dy * g * 1.1f).coerceIn(0f, 1f)
                if (hypot(dx, dy) > 0.004f) lastHandMove = now
            }
        }
        palmX = fx; palmY = fy; palmT = now
        hist.add(floatArrayOf(now.toFloat(), curX, curY))
        while (hist.size > 20) hist.removeAt(0)

        // ---- pinças
        val prev = pinch
        if (pinch == 0 && now - handSince > 150) {
            if (rIdx < 0.30f && rIdx <= rMid && idxOut) pinch = 1
            else if (rMid < 0.30f && midOut) pinch = 2
        } else if (pinch == 1 && rIdx > 0.45f) {
            pinch = 0
        } else if (pinch == 2 && rMid > 0.45f) {
            pinch = 0
        }

        var label: String? = null
        var progress = 0f

        if (pinch != 0 && prev == 0) startPinch(now)
        if (pinch == 0 && prev != 0) endPinch(curX, curY, cancel = false)

        if (pinch == 1) {
            val moved = dist(curX - anchorX, curY - anchorY)
            if (!dragging && !longFired) {
                if (moved > 0.05f) {
                    dragging = true
                    out.dragStart(anchorX, anchorY)
                } else {
                    progress = ((now - pinchStart) / 650f).coerceIn(0f, 1f)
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
            } else if (!longFired) {
                label = "SEGURANDO"
            }
        } else if (pinch == 2) {
            // rolagem automática: suba ou desça a mão a partir de onde começou (como um joystick)
            var sv = ((palmY - scrollStartY) / 0.10f).coerceIn(-1f, 1f)
            if (abs(sv) < 0.15f) sv = 0f
            out.autoScroll(sv)
            label = if (sv < 0f) "ROLANDO ↑" else if (sv > 0f) "ROLANDO ↓" else "ROLAR: SUBA OU DESÇA A MÃO"
        }
        if (pinch != 0) lastHandMove = now

        if (pinch != 2) out.move(if (pinch == 1 && !dragging) anchorX else curX, if (pinch == 1 && !dragging) anchorY else curY)

        // ---- gestos de segurar parado (voltar, início...)
        val pose = when {
            pinch != 0 -> Pose.NONE
            !idx && !mid && !ring && !pnk -> Pose.FIST
            idx && !mid && !ring && !pnk -> Pose.POINT
            idx && mid && !ring && !pnk -> Pose.PEACE
            idx && mid && ring && !pnk -> Pose.THREE
            idx && !mid && !ring && pnk -> Pose.ROCK
            idx && mid && ring && pnk -> Pose.PALM
            else -> Pose.OTHER
        }
        val nav = when (pose) {
            Pose.FIST -> Nav.BACK
            Pose.PEACE -> Nav.HOME
            Pose.THREE -> Nav.RECENTS
            Pose.ROCK -> Nav.NOTIFICATIONS
            else -> null
        }
        if (nav != null && now - handSince > 400) {
            if (holdPose != pose) {
                holdPose = pose; holdSince = now; holdFired = false; holdPx = cx; holdPy = cy
            }
            // se a mão está andando, não é um gesto: recomeça a contagem
            if (hypot(cx - holdPx, cy - holdPy) > 0.05f) {
                holdSince = now; holdPx = cx; holdPy = cy
            }
            if (!holdFired) {
                progress = ((now - holdSince) / 800f).coerceIn(0f, 1f)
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
            holdPose = Pose.NONE
        }

        if (flashLabel != null && now < flashUntil) label = flashLabel
        push(HudState(true, curX, curY, 1, pinch != 0, progress, label, p, if (out.isPc) "● MÃO → PC" else "● MÃO", false, showCursor = !out.isPc))
    }

    private fun navName(n: Nav) = when (n) {
        Nav.BACK -> "VOLTAR"
        Nav.HOME -> if (out.isPc) "ÁREA DE TRABALHO" else "INÍCIO"
        Nav.RECENTS -> if (out.isPc) "JANELAS" else "RECENTES"
        Nav.NOTIFICATIONS -> "NOTIFICAÇÕES"
    }

    private fun startPinch(now: Long) {
        // o cursor de ~120ms atrás: antes da mão balançar para fazer a pinça
        var best: FloatArray? = null
        var bestDiff = Long.MAX_VALUE
        for (h in hist) {
            val diff = abs(h[0].toLong() - (now - 120))
            if (diff < bestDiff) { bestDiff = diff; best = h }
        }
        anchorX = best?.get(1) ?: curX
        anchorY = best?.get(2) ?: curY
        pinchStart = now
        activePinch = pinch
        dragging = false
        longFired = false
        if (pinch == 2) {
            scrollStartY = palmY
            curX = anchorX; curY = anchorY
        }
    }

    private fun endPinch(x: Float, y: Float, cancel: Boolean) {
        val kind = activePinch
        activePinch = 0
        pinch = 0
        when (kind) {
            1 -> when {
                dragging -> out.dragEnd(x, y)
                !longFired && !cancel -> {
                    out.tap(anchorX, anchorY)
                    flash(if (out.isPc) "CLIQUE" else "TOQUE", flashNow())
                }
            }
            2 -> out.autoScrollEnd()
        }
        dragging = false
        longFired = false
    }

    private var lastNow = 0L
    private fun flashNow() = lastNow

    // ==================================================================
    // Olhos
    // ==================================================================

    private var lastFaceUse = 0L

    private fun faceLocked(p: FloatArray?, blinkL: Float, blinkR: Float, now: Long) {
        lastNow = now
        if (cfg.mode == Mode.HAND) return
        if (paused) {
            if (cfg.mode == Mode.EYES) {
                push(HudState(false, curX, curY, 0, false, 0f, null, null, "⏸ PAUSADO", false))
            }
            return
        }

        if (p == null || p.size < 478 * 2) {
            eyesClosed = false
            closeStart = 0L
            if (cfg.mode == Mode.EYES || (now - lastHandSeen > 600 && !calibrating)) {
                push(HudState(false, curX, curY, 0, false, 0f, null, null, "OLHOS: NÃO VEJO O ROSTO", calibrating,
                    calPoint()[0], calPoint()[1]))
            }
            return
        }

        fun px(i: Int) = p[i * 2]
        fun py(i: Int) = p[i * 2 + 1]
        fun hr(iris: Int, c1: Int, c2: Int): Float {
            val lo = min(px(c1), px(c2))
            val hi = max(px(c1), px(c2))
            return (px(iris) - lo) / max(hi - lo, 1e-4f)
        }
        fun vr(iris: Int, t: Int, b: Int) = (py(iris) - py(t)) / max(py(b) - py(t), 1e-4f)

        // Olho na horizontal: íris entre os cantos do olho.
        val h = (hr(468, 33, 133) + hr(473, 362, 263)) / 2f
        // Olho na vertical: íris em relação à linha dos cantos do olho.
        // (Antes usava as pálpebras: quando o olho fechava um pouco o número explodia
        //  e o cursor ficava preso no fim da tela.)
        fun vc(iris: Int, c1: Int, c2: Int) =
            (py(iris) - (py(c1) + py(c2)) / 2f) / max(abs(px(c2) - px(c1)), 1e-4f)
        val v = (vc(468, 33, 133) + vc(473, 362, 263)) / 2f
        // Para onde o rosto aponta: o nariz em relação ao contorno do rosto.
        // Não muda se você só afastar/aproximar ou mudar o celular de lugar.
        val fw = max(abs(px(454) - px(234)), 1e-4f)
        val fh = max(abs(py(152) - py(10)), 1e-4f)
        val nx = (px(1) - (px(234) + px(454)) / 2f) / fw
        val ny = (py(1) - (py(10) + py(152)) / 2f) / fh
        val closed = (blinkL + blinkR) / 2f

        // ---- calibração: olhe para 5 pontos
        if (calStart < 0L) {
            calStart = now; calibrating = true; calSamples.clear()
            endPinch(curX, curY, cancel = true)
        }
        if (calibrating) {
            val step = ((now - calStart) / calStepMs).toInt()
            if (step < calPoints.size) {
                val inStep = (now - calStart) % calStepMs
                val t = calPoints[step]
                if (inStep > calSettleMs && closed < 0.4f) {
                    calSamples.add(floatArrayOf(t[0], t[1], h, v, nx, ny))
                }
                val prog = (now - calStart) / (calStepMs * calPoints.size).toFloat()
                out.showCalibration(t[0], t[1], true)
                push(HudState(true, t[0], t[1], 2, false, prog, null, null, "CALIBRANDO OS OLHOS", true, t[0], t[1]))
                return
            }
            calibrating = false
            out.showCalibration(0.5f, 0.5f, false)
            fit()
            gxF.reset(); gyF.reset()
            dwellFired = true
        }

        // Mãos e olhos se completam: os olhos levam o cursor até o lugar,
        // a mão faz o ajuste fino e todas as ações (clicar, arrastar, rolar, voltar...).
        val both = cfg.mode == Mode.BOTH
        val handHere = both && now - lastHandSeen < 300
        if (handHere && (activePinch != 0 || now - lastHandMove < 450)) return // a mão está trabalhando
        lastFaceUse = now
        val eyesOnly = cfg.mode == Mode.EYES

        // ---- só olhos: fechar os olhos e abrir = toque (meio segundo) ou voltar (segurando mais)
        if (!eyesOnly) eyesClosed = false
        if (!eyesOnly && closed > 0.5f) return // piscando: o olhar fica impreciso, ignora
        if (eyesOnly && !eyesClosed && closed > 0.6f) {
            eyesClosed = true
            closeStart = now
            // volta o cursor para onde estava antes de começar a fechar o olho
            var best: FloatArray? = null
            var bestDiff = Long.MAX_VALUE
            for (gz in gazeHist) {
                val diff = abs(gz[0].toLong() - (now - 180))
                if (diff < bestDiff) { bestDiff = diff; best = gz }
            }
            if (best != null) { curX = best[1]; curY = best[2] }
        }
        if (eyesClosed) {
            if (closed < 0.35f) {
                eyesClosed = false
                val dur = now - closeStart
                if (dur in 400L until 1300L && !cfg.dwell) {
                    out.tap(curX, curY)
                    flash(if (out.isPc) "CLIQUE" else "TOQUE", now)
                    dwellX = curX; dwellY = curY; dwellSince = now; dwellFired = true
                } else if (dur in 1300L..3000L) {
                    out.nav(Nav.BACK)
                    flash("VOLTAR", now)
                }
                gxF.reset(); gyF.reset()
            } else {
                val held = now - closeStart
                val prog = if (held < 1300) (held / 1300f).coerceIn(0f, 1f) else 1f
                val lab = when {
                    held > 3000 -> "ABRA O OLHO (CANCELADO)"
                    held >= 1300 -> "ABRA = VOLTAR"
                    held >= 400 && !cfg.dwell -> if (out.isPc) "ABRA = CLIQUE" else "ABRA = TOQUE"
                    else -> null
                }
                push(HudState(true, curX, curY, 2, false, prog, lab, null, eyeStatus(), false, showCursor = !out.isPc))
                return
            }
        }

        // ---- para onde o olhar aponta
        val mx = modelX
        val my = modelY
        var gx = if (mx != null) mx[0] + mx[1] * h + mx[2] * nx else 0.5f
        var gy = if (my != null) my[0] + my[1] * v + my[2] * ny else 0.5f
        gx = 0.5f + (gx - 0.5f) * cfg.eyeGain
        gy = 0.5f + (gy - 0.5f) * cfg.eyeGain
        // Se o cursor fica "empurrado" para fora da tela, recentraliza aos poucos
        // (você mudou de posição desde a calibração).
        if (mx != null && my != null) {
            val k = 0.03f / max(cfg.eyeGain, 0.1f)
            if (gx > 1.02f) mx[0] -= (gx - 1.02f) * k else if (gx < -0.02f) mx[0] -= (gx + 0.02f) * k
            if (gy > 1.02f) my[0] -= (gy - 1.02f) * k else if (gy < -0.02f) my[0] -= (gy + 0.02f) * k
        }
        val gzX = gxF.filter(gx, now).coerceIn(0f, 1f)
        val gzY = gyF.filter(gy, now).coerceIn(0f, 1f)
        gazeHist.add(floatArrayOf(now.toFloat(), gzX, gzY))
        while (gazeHist.size > 20) gazeHist.removeAt(0)
        if (handHere) {
            // mão parada na câmera: o cursor só pula se você olhar para longe dele
            val far = dist(gzX - curX, gzY - curY)
            if (far > 0.22f) gazeFollow = true else if (far < 0.06f) gazeFollow = false
            if (!gazeFollow) {
                push(HudState(true, curX, curY, 1, false, 0f, null, null, "● OLHOS + MÃO", false, showCursor = !out.isPc))
                return
            }
        } else {
            gazeFollow = false
        }
        curX = gzX
        curY = gzY
        out.move(curX, curY)

        var progress = 0f
        var label: String? = null

        // ---- só olhos: clicar olhando parado (opcional, substitui a piscada)
        if (eyesOnly && cfg.dwell) {
            if (dist(curX - dwellX, curY - dwellY) > 0.12f) {
                dwellX = curX; dwellY = curY; dwellSince = now; dwellFired = false
            }
            if (!dwellFired) {
                progress = ((now - dwellSince) / 1600f).coerceIn(0f, 1f)
                if (progress >= 1f) {
                    dwellFired = true
                    out.tap(dwellX, dwellY)
                    flash(if (out.isPc) "CLIQUE" else "TOQUE", now)
                    progress = 0f
                }
            }
        }

        // ---- olhar no topo ou no rodapé rola a tela
        val edge = if (!cfg.edgeScroll || !eyesOnly) 0 else when {
            curY < 0.06f -> -1
            curY > 0.94f -> 1
            else -> 0
        }
        if (edge != 0) {
            if (edgeDir != edge) {
                edgeDir = edge; edgeSince = now
            } else if (now - edgeSince > 700 && now - lastEdgeScroll > 900) {
                lastEdgeScroll = now
                out.scrollStep(edge)
                flash(if (edge < 0) "ROLAR ↑" else "ROLAR ↓", now)
            }
        } else {
            edgeDir = 0
        }

        if (flashLabel != null && now < flashUntil) label = flashLabel
        push(HudState(true, curX, curY, 2, false, progress, label, null, eyeStatus(), false, showCursor = !out.isPc))
    }

    private fun eyeStatus() = (if (cfg.mode == Mode.BOTH) "● OLHOS + MÃO" else "● OLHOS") + if (out.isPc) " → PC" else ""

    private fun calPoint(): FloatArray {
        if (!calibrating || calStart < 0) return calPoints[0]
        val step = ((lastNow - calStart) / calStepMs).toInt().coerceIn(0, calPoints.size - 1)
        return calPoints[step]
    }

    /** Mínimos quadrados: x = a0 + a1*h + a2*nx  e  y = b0 + b1*v + b2*ny. */
    private fun fit() {
        if (calSamples.size < 12) { // quase não viu o rosto: usa um modelo padrão
            defaultModel(); return
        }
        modelX = solve3(calSamples.map { floatArrayOf(it[2], it[4], it[0]) })
        modelY = solve3(calSamples.map { floatArrayOf(it[3], it[5], it[1]) })
        if (modelX == null || modelY == null) defaultModel()
    }

    private fun defaultModel() {
        val s = calSamples
        val h0 = if (s.isEmpty()) 0.5f else s.map { it[2] }.average().toFloat()
        val v0 = if (s.isEmpty()) 0.5f else s.map { it[3] }.average().toFloat()
        val nx0 = if (s.isEmpty()) 0.5f else s.map { it[4] }.average().toFloat()
        val ny0 = if (s.isEmpty()) 0.5f else s.map { it[5] }.average().toFloat()
        modelX = floatArrayOf(0.5f - 2f * h0 - 4f * nx0, 2f, 4f)
        modelY = floatArrayOf(0.5f - 3f * v0 - 5f * ny0, 3f, 5f)
    }

    /** rows = (f1, f2, alvo). Resolve [1 f1 f2] * w = alvo com um pouco de regularização. */
    private fun solve3(rows: List<FloatArray>): FloatArray? {
        val a = Array(3) { DoubleArray(3) }
        val b = DoubleArray(3)
        for (r in rows) {
            val f = doubleArrayOf(1.0, r[0].toDouble(), r[1].toDouble())
            for (i in 0..2) {
                for (j in 0..2) a[i][j] += f[i] * f[j]
                b[i] += f[i] * r[2]
            }
        }
        val lam = 1e-4 * rows.size
        a[1][1] += lam; a[2][2] += lam
        // eliminação de Gauss
        val m = Array(3) { i -> doubleArrayOf(a[i][0], a[i][1], a[i][2], b[i]) }
        for (c in 0..2) {
            var piv = c
            for (r in c + 1..2) if (abs(m[r][c]) > abs(m[piv][c])) piv = r
            if (abs(m[piv][c]) < 1e-12) return null
            val tmp = m[c]; m[c] = m[piv]; m[piv] = tmp
            for (r in 0..2) {
                if (r == c) continue
                val k = m[r][c] / m[c][c]
                for (j in c..3) m[r][j] -= k * m[c][j]
            }
        }
        val w = FloatArray(3) { (m[it][3] / m[it][it]).toFloat() }
        if (w.any { it.isNaN() || it.isInfinite() }) return null
        // checagem de sanidade: o modelo precisa "andar" na direção certa e não exagerar
        val preds = rows.map { w[0] + w[1] * it[0] + w[2] * it[1] }
        val spread = (preds.maxOrNull() ?: 0f) - (preds.minOrNull() ?: 0f)
        if (spread < 0.2f || spread > 3f) return null
        return w
    }

    // ==================================================================

    private fun flash(text: String, now: Long) {
        flashLabel = text
        flashUntil = now + 700
    }

    private fun push(state: HudState) = hud(state)
}
