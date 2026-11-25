package com.airtouch.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Um botão da barra lateral (coordenadas 0..1 da tela controlada). */
class DockItem(
    val x0: Float, val y0: Float, val x1: Float, val y1: Float,
    val action: DockAction, val icon: String, val name: String
) {
    fun contains(x: Float, y: Float) = x in x0..x1 && y in y0..y1
}

enum class DockAction { BACK, HOME, RECENTS, NOTIFICATIONS, SCROLL_UP, SCROLL_DOWN, KEYBOARD }

/** Um comando pronto do menu (ex.: abrir YouTube, volume, print). Com [children], abre outra roda. */
class MenuItem(val id: String, val icon: String, val label: String, val children: List<MenuItem> = emptyList())

/** Onde um item do menu está desenhado na tela (centro e "raio" em frações da tela). */
class MenuSlot(val item: MenuItem, val cx: Float, val cy: Float, val rx: Float, val ry: Float) {
    fun contains(x: Float, y: Float): Boolean {
        val dx = (x - cx) / rx
        val dy = (y - cy) / ry
        return dx * dx + dy * dy <= 1.3f
    }
}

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
 * menu      = comandos prontos do menu (mão aberta).
 */
class EngineConfig(
    @Volatile var reach: Float = 1f,
    @Volatile var screenHW: Float = 2f,
    @Volatile var dock: List<DockItem> = emptyList(),
    @Volatile var rightEdgeBack: Boolean = true,  // no PC a borda direita tem os botões
    @Volatile var menu: List<MenuItem> = emptyList(),
    @Volatile var pinchMode: Boolean = false,      // tocar com a pinça em vez de dobrar o dedo
    @Volatile var remoteMode: Boolean = false,     // controle remoto: gestos grandes, sem cursor
    @Volatile var tremor: Boolean = false,         // estabilizar tremor (tremor essencial); no app vem ligado
    @Volatile var height: Float = 0f,              // altura da "tela no ar": 0 = mão alta, 1 = mão bem baixa (sentado)
    @Volatile var pushMode: Boolean = false        // tocar APROXIMANDO a mão da câmera (afastar solta); vence a pinça
)

/**
 * O "cérebro" dos gestos: é como uma tela de toque no ar, com o dedo indicador.
 *
 *  • A ponta do indicador é o cursor: onde o dedo está, o cursor está.
 *  • Dobrar o dedo rapidinho (como tocar numa tela) = encostar; esticar = soltar:
 *        dobrar e esticar    → toque / clique
 *        dobrar e manter     → toque longo / clique direito
 *        dobrar e mover      → arrastar (no celular, é assim que se rola a tela)
 *    (opcional: pinça, polegar na ponta do indicador)
 *  • Dedo RÁPIDO para cima/baixo → próximo/anterior (feed, reels)
 *  • Mão ABERTA parada (meio segundo) → abre/fecha o menu de comandos prontos
 *  • DUAS mãos apontando: dobre os dois dedos e afaste/aproxime → zoom
 *
 * Navegação igual à do celular com gestos (HyperOS): toque NA BORDA e deslize:
 *        de baixo para cima          → início   (subir e segurar → apps recentes)
 *        na borda de baixo, de lado  → trocar de app
 *        da esquerda/direita p/ dentro → voltar
 *        de cima para baixo          → notificações (esquerda) / central de controle (direita)
 * Tocar na borda SEM deslizar continua sendo um toque normal.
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

    /** O que dá para saber de uma mão num quadro. */
    private class HandInfo(
        val p: FloatArray,
        val tipX: Float, val tipY: Float,   // ponta do indicador (na imagem)
        val thumb: Float,                    // distância polegar→indicador (em "tamanhos de mão")
        val pointing: Boolean,               // indicador esticado
        val palmOpen: Boolean,               // mão aberta (os 4 dedos e o polegar)
        val size: Float,
        val cx: Float, val cy: Float,        // centro da palma
        val mcpX: Float, val mcpY: Float,    // junta da base do indicador (x já em unidades de y)
        val dirX: Float, val dirY: Float,    // direção base→ponta do indicador
        val len: Float,                      // tamanho visível do indicador (encolhe quando dobra)
        val tipOut: Float,                   // ponta longe do pulso (no punho fica perto)
        val tipRatio: Float,                 // polegar→ponta do indicador (pinça)
        val aspect: Float,
        val bend: Float,                     // dobra REAL do indicador em graus (3D), NaN se não tiver 3D
        val pinchCm: Float,                  // distância polegar→ponta em cm (3D) — NÃO usada na pinça (a IA erra a profundidade)
        val thumbBase: Float,                // polegar→base do indicador ÷ palma (na pinça fica longe; no punho, perto)
        val idx3d: Float = Float.NaN,        // ponta→base do indicador em cm (3D): punho 1,7–2,0 | pinça 6–7
        val palm: Float = 0f,                // tamanho da palma na imagem (cresce quando a mão chega perto)
        val lShape: Boolean = false          // "L": indicador para cima, polegar para o lado, outros fechados
    )

    /**
     * Reconhece o "toque" de uma mão.
     * Dedo: dobrar o indicador rápido (como tocar numa tela) = encostar; esticar = soltar.
     * Pinça (opcional): polegar na ponta do indicador.
     * Também calcula o ponto do cursor que NÃO pula quando o dedo dobra:
     * junta da base + direção do dedo × tamanho do dedo esticado.
     */
    private inner class Presser {
        var baseRatio = Float.NaN   // tamanho do dedo esticado / tamanho da mão
        var baseLen = Float.NaN     // tamanho do dedo esticado na imagem
        var lastStraight = -10_000L
        var downN = 0
        var upN = 0
        var flex = 1f

        fun reset() {
            baseRatio = Float.NaN; baseLen = Float.NaN; downN = 0; upN = 0; flex = 1f; bend = Float.NaN; bendMed.reset()
            pinch = Float.NaN; pinchMed.reset(); offX = Float.NaN; offY = Float.NaN; lastPressed = false
            sizeHist.clear(); pushMed.reset(); push = 1f; pressBase = Float.NaN; scale = 1f
        }

        // ---- aproximar: a palma fica maior na imagem quando a mão chega perto da câmera
        private val sizeHist = ArrayDeque<FloatArray>()  // t, tamanho da palma
        private val pushMed = Median(3)
        var push = 1f              // tamanho agora ÷ tamanho de antes (1 = parado)
        private var pressBase = Float.NaN
        private var scale = 1f     // para tirar o "escorregar" do cursor quando a mão chega perto

        /** Tamanho da palma de um instante antes (0,5 a 1,2 s atrás): aproximar devagar não conta. */
        private fun baseSize(now: Long): Float {
            var sum = 0f; var n = 0
            for (e in sizeHist) { val age = now - e[0].toLong(); if (age in 500..1200) { sum += e[1]; n++ } }
            if (n > 0) return sum / n
            val first = sizeHist.firstOrNull() ?: return Float.NaN
            return if (now - first[0].toLong() >= 250) first[1] else Float.NaN
        }

        private fun pushUpdate(h: HandInfo, now: Long, pressed: Boolean): Boolean {
            sizeHist.addLast(floatArrayOf(now.toFloat(), h.palm))
            while (sizeHist.size > 2 && now - sizeHist.first()[0].toLong() > 1300) sizeHist.removeFirst()
            if (!pressed) {
                val base = baseSize(now)
                if (base.isNaN() || base <= 0f) { push = 1f; scale = 1f; downN = 0; return false }
                val r = h.palm / base
                push = if (cfg.tremor) pushMed.add(r) else r
                scale = r
                downN = if (push > PUSH_IN) downN + 1 else 0
                if (downN >= 2) { pressBase = base; upN = 0; return true }
                return false
            }
            val r = h.palm / pressBase
            push = if (cfg.tremor) pushMed.add(r) else r
            scale = r
            upN = if (push < PUSH_OUT) upN + 1 else 0
            if (upN >= 2) {
                // soltou: começa a medir de novo a partir de agora (a mão está mais longe)
                sizeHist.clear(); sizeHist.addLast(floatArrayOf(now.toFloat(), h.palm)); pushMed.reset()
                downN = 0; push = 1f; scale = 1f
                return false
            }
            return true
        }

        fun update(h: HandInfo, now: Long, pressed: Boolean): Boolean {
            lastPressed = pressed
            if (cfg.pushMode) { flex = 1f; return pushUpdate(h, now, pressed) }
            if (cfg.pinchMode) {
                flex = 1f
                // Pinça medida NA IMAGEM, relativa ao tamanho da palma (funciona em qualquer ângulo).
                // Medido em fotos reais giradas, inclinadas e de longe:
                //   pinça: polegar→ponta 0,12–0,21 | polegar→base do indicador 0,40–0,70 | ponta→pulso 1,11–1,31
                //   punho: polegar→ponta 0,16–0,23 | polegar→base 0,10–0,18           | ponta→pulso 0,92–0,95
                //   outras poses: polegar→ponta ≥ 0,37
                // Encostar: valor cru, 2 quadros seguidos (~70 ms) — uma apertadinha rápida já conta.
                // Soltar: com tremor usa a mediana (a mão vibrando não "solta" sem querer no meio do arrasto).
                val med = pinchMed.add(h.tipRatio)
                pinch = h.tipRatio
                return if (!pressed) {
                    upN = 0
                    downN = if (isPinch(h.tipRatio, h.thumbBase, h.tipOut, h.idx3d)) downN + 1 else 0
                    downN >= 2
                } else {
                    downN = 0
                    val v = if (cfg.tremor) med else h.tipRatio
                    upN = if (v > PINCH_OPEN) upN + 1 else 0
                    upN < 2
                }
                return if (!pressed) {
                    downN = if (h.tipRatio < 0.30f && h.tipOut > 1.05f) downN + 1 else 0
                    downN >= 2
                } else {
                    upN = if (h.tipRatio > 0.45f) upN + 1 else 0
                    upN < 2
                }
            }
            if (!h.bend.isNaN()) {
                // Ângulo real do dedo em 3D: não muda quando você abaixa, inclina ou gira a mão.
                // Esticado fica abaixo de ~30°; um toque dobra para mais de 55° em menos de 0,4 s.
                // com tremor: mediana dos últimos 5 quadros (o dedo vibrando não cruza o limite várias vezes)
                bend = if (cfg.tremor) bendMed.add(h.bend) else h.bend
                if (bend > 45f) lastBent = now
                if (bend < 32f) {
                    lastStraight = now
                    baseLen = if (baseLen.isNaN()) h.len else baseLen + (h.len - baseLen) * 0.2f
                }
                val pressAt = if (cfg.tremor) 58f else 55f
                val releaseAt = if (cfg.tremor) 36f else 38f
                val need = if (cfg.tremor) 3 else 2
                return if (!pressed) {
                    downN = if (bend > pressAt && now - lastStraight < (if (cfg.tremor) 500 else 400)) downN + 1 else 0
                    downN >= need
                } else {
                    upN = if (bend < releaseAt) upN + 1 else 0
                    upN < need
                }
            }
            val r = h.len / h.size
            if (baseRatio.isNaN()) baseRatio = r
            if (!pressed) baseRatio = if (r > baseRatio) r else baseRatio + (r - baseRatio) * 0.01f
            flex = r / baseRatio
            if (flex > 0.9f) {
                lastStraight = now
                baseLen = if (baseLen.isNaN()) h.len else baseLen + (h.len - baseLen) * 0.2f
            }
            return if (!pressed) {
                // (sem 3D) só vale dobrada RÁPIDA a partir do dedo esticado
                downN = if (flex < 0.72f && now - lastStraight < 350) downN + 1 else 0
                downN >= 2
            } else {
                upN = if (flex > 0.86f) upN + 1 else 0
                upN < 2
            }
        }

        private val bendMed = Median(5)
        private val pinchMed = Median(5)
        var pinch = Float.NaN
        var lastPressed = false
        private var offX = Float.NaN    // ponta do indicador − junta da base (na imagem), medido com a pinça ABERTA
        private var offY = Float.NaN
        var bend = Float.NaN
        var lastBent = -10_000L   // última vez que o dedo estava dobrado (o deslize rápido não vale logo depois)

        /** Quanto falta para tocar (0..1), para o anel do cursor. */
        fun progress(): Float = when {
            cfg.pushMode -> ((push - 1f) / (PUSH_IN - 1f)).coerceIn(0f, 1f)   // anel enche ao aproximar
            cfg.pinchMode && !pinch.isNaN() -> ((0.62f - pinch) / (0.62f - PINCH_CLOSE)).coerceIn(0f, 1f)  // anel enche ao aproximar os dedos
            cfg.pinchMode -> 0f
            !bend.isNaN() -> ((bend - 25f) / 30f).coerceIn(0f, 1f)
            else -> ((1f - flex) / 0.28f).coerceIn(0f, 1f)
        }

        /** Ponto do cursor na imagem (x normal, não em unidades de y). */
        fun point(h: HandInfo): FloatArray {
            if (cfg.pushMode) {
                // chegar perto da câmera "abre" a imagem a partir do meio: desfaz isso, para o cursor não escorregar
                val k = scale.coerceIn(0.7f, 1.6f)
                return floatArrayOf(0.5f + (h.tipX - 0.5f) / k, 0.5f + (h.tipY - 0.5f) / k)
            }
            if (cfg.pinchMode) {
                // Pinça: o cursor fica preso na junta da base do indicador (quase não mexe ao juntar os dedos)
                // + a distância até a ponta medida com a pinça ABERTA. Juntar os dedos não tira o cursor do lugar.
                val mx = h.mcpX / h.aspect; val my = h.mcpY
                val closing = lastPressed || (!pinch.isNaN() && pinch < 0.45f)
                if (offX.isNaN() || !closing) {
                    val ox = h.tipX - mx; val oy = h.tipY - my
                    if (offX.isNaN()) { offX = ox; offY = oy } else { offX += (ox - offX) * 0.15f; offY += (oy - offY) * 0.15f }
                }
                return floatArrayOf(mx + offX, my + offY)
            }
            if (baseLen.isNaN()) return floatArrayOf(h.tipX, h.tipY)
            return floatArrayOf((h.mcpX + h.dirX * baseLen) / h.aspect, h.mcpY + h.dirY * baseLen)
        }
    }

    private val presser = Presser()
    private val presser2 = Presser()

    private var curX = 0.5f
    private var curY = 0.5f
    private val hist = ArrayList<FloatArray>() // t, x, y
    private val fxF = OneEuro(1.0f, 4f)
    private val fyF = OneEuro(1.0f, 4f)
    private val guard = JumpGuard()
    private val stab = TremorStabilizer()
    private var fastX = 0.5f
    private var fastY = 0.5f
    /** Tamanho do tremor medido agora (frações da tela). */
    val tremorAmp get() = stab.amp

    /** Área de tolerância para virar arrasto: cresce com o tamanho do tremor. */
    private fun slop() = if (cfg.tremor) max(0.05f, 3.5f * stab.amp) else 0.05f
    private var lastT = 0L
    private var handSince = 0L
    private var lastTipX = Float.NaN
    private var lastTipY = Float.NaN

    // segunda mão (zoom)
    private var zooming = false
    private var zoomD0 = 1f
    private var zoomScale = 1f

    // deslizar rápido (feed, reels)
    private val rawHist = ArrayList<FloatArray>() // t, x, y sem filtro
    private var lastFling = -10_000L
    private var lastFlingDir = 0

    // menu de comandos prontos
    private var menu: List<MenuSlot>? = null
    private var menuOpenedAt = 0L
    private var palmSince = 0L
    private var palmFired = false
    private var palmX = 0f
    private var palmY = 0f
    private var menuTouch = false
    private var menuTitle = "COMANDOS"
    private val menuStack = ArrayList<Pair<String, List<MenuItem>>>() // rodas anteriores (para voltar)
    private var lastHandAt = 0L
    private var openN = 0
    private var dragAnchorRawX = 0f
    private var dragAnchorRawY = 0f

    // toque "de verdade" no celular: o dedo virtual fica encostado e o Android decide
    // se é toque, toque longo ou arrastar (igual ao seu dedo na tela)
    private var native = false
    private var nativeDown = false
    private var nativeMoved = false
    private var exceedX = 0f
    private var exceedY = 0f
    private var nativeX = 0f
    private var nativeY = 0f
    private var slopN = 0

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
        stopZoom()
        endTouch(cancel = true)
        menu = null
        hud(HudState(false, 0f, 0f, 0, false, 0f, null, null, "", false))
    }

    /** Uma mão só (ou nenhuma). p = 21 pontos (x,y) já espelhados. aspect = largura/altura da imagem. */
    fun onHand(p: FloatArray?, aspect: Float, now: Long, world: FloatArray? = null) =
        onHands(if (p == null) emptyList() else listOf(p), aspect, now, if (world == null) null else listOf(world))

    /**
     * Todas as mãos que a câmera viu (0, 1 ou 2).
     * worlds = os mesmos 21 pontos em 3D (x, y, z em metros), um por mão, para medir a dobra real do dedo.
     */
    fun onHands(hands: List<FloatArray>, aspect: Float, now: Long, worlds: List<FloatArray>? = null) = synchronized(lock) {
        val ok = hands.indices.filter { hands[it].size >= 42 }
        frame(ok.map { hands[it] }, aspect, now, ok.map { worlds?.getOrNull(it)?.takeIf { w -> w.size >= 63 } })
    }

    /** Distância real entre a ponta do polegar e a ponta do indicador, em centímetros (3D). */
    private fun pinchCmOf(w: FloatArray?): Float {
        if (w == null) return Float.NaN
        val dx = w[4 * 3] - w[8 * 3]; val dy = w[4 * 3 + 1] - w[8 * 3 + 1]; val dz = w[4 * 3 + 2] - w[8 * 3 + 2]
        return kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) * 100f
    }

    /** Distância real da ponta do indicador até a base dele, em cm (3D). No punho a ponta encosta na palma. */
    private fun idxCmOf(w: FloatArray?): Float {
        if (w == null) return Float.NaN
        val dx = w[8 * 3] - w[5 * 3]; val dy = w[8 * 3 + 1] - w[5 * 3 + 1]; val dz = w[8 * 3 + 2] - w[5 * 3 + 2]
        val cm = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) * 100f
        return if (cm > 0.1f) cm else Float.NaN
    }

    /** Ângulo entre a palma (pulso→base do indicador) e o indicador (base→ponta), em 3D. */
    private fun bendOf(w: FloatArray?): Float {
        if (w == null) return Float.NaN
        fun v(a: Int, b: Int) = floatArrayOf(w[b * 3] - w[a * 3], w[b * 3 + 1] - w[a * 3 + 1], w[b * 3 + 2] - w[a * 3 + 2])
        val a = v(0, 5); val b = v(5, 8)
        val na = kotlin.math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
        val nb = kotlin.math.sqrt(b[0] * b[0] + b[1] * b[1] + b[2] * b[2])
        if (na < 1e-6f || nb < 1e-6f) return Float.NaN
        val c = ((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]) / (na * nb)).coerceIn(-1f, 1f)
        return Math.toDegrees(kotlin.math.acos(c).toDouble()).toFloat()
    }

    private fun flash(text: String, now: Long) {
        flashLabel = text
        flashUntil = now + 700
    }

    private fun dist(dx: Float, dy: Float) = hypot(dx, dy * cfg.screenHW)

    private fun dockAt(x: Float, y: Float) = if (menu != null) null else cfg.dock.firstOrNull { it.contains(x, y) }

    private fun slotAt(x: Float, y: Float) = menu?.firstOrNull { it.contains(x, y) }

    /** Área da câmera que vira a tela inteira (a "tela no ar"). */
    fun box(): FloatArray {
        // Fica mais para cima na câmera: o resto da mão fica ABAIXO da ponta do dedo,
        // então mesmo com o dedo na borda de baixo a mão inteira continua aparecendo.
        // 40% da câmera = tela inteira: um movimento pequeno da mão já leva o cursor longe
        val w = (0.40f / cfg.reach).coerceIn(0.2f, 0.95f)
        // Altura ajustável: sentado, a mão fica mais baixa na câmera; a tela no ar desce junto.
        val lo = max(0.33f, w / 2 + 0.02f)
        val hi = max(lo, 0.97f - w / 2)
        val cy = lo + (hi - lo) * cfg.height.coerceIn(0f, 1f)
        return floatArrayOf(0.5f - w / 2, cy - w / 2, 0.5f + w / 2, cy + w / 2)
    }

    /** Ponto da imagem da câmera → ponto da tela (0..1). */
    private fun toScreen(ix: Float, iy: Float): FloatArray {
        val b = box()
        return floatArrayOf(
            ((ix - b[0]) / (b[2] - b[0])).coerceIn(0f, 1f),
            ((iy - b[1]) / (b[3] - b[1])).coerceIn(0f, 1f)
        )
    }

    /** Em qual borda o ponto está (as bordas são largas para ficar fácil com o dedo no ar). */
    fun edgeAt(x: Float, y: Float): Edge = when {
        menu != null -> Edge.NONE
        y > 0.90f -> Edge.BOTTOM
        x < 0.08f -> Edge.LEFT
        x > 0.92f && cfg.rightEdgeBack -> Edge.RIGHT
        y < 0.06f -> Edge.TOP
        else -> Edge.NONE
    }

    /** Menu em roda no meio da tela (redondo de verdade, em celular em pé ou PC deitado). */
    fun layoutMenu(items: List<MenuItem> = cfg.menu): List<MenuSlot> {
        val hw = cfg.screenHW
        val ux = if (hw >= 1f) 1f else hw       // "unidade" = lado menor da tela
        val uy = if (hw >= 1f) 1f / hw else 1f
        val r = 0.34f
        return items.mapIndexed { i, it ->
            val a = -PI / 2 + 2 * PI * i / items.size
            val rr = if (cfg.tremor) 0.108f else 0.095f   // com tremor, itens maiores
            MenuSlot(it, 0.5f + (r * cos(a)).toFloat() * ux, 0.5f + (r * sin(a)).toFloat() * uy, rr * ux, rr * uy)
        }
    }

    private fun analyze(p: FloatArray, aspect: Float, world: FloatArray? = null): HandInfo {
        fun x(i: Int) = p[i * 2] * aspect   // x em unidades iguais às de y (para medir distâncias)
        fun y(i: Int) = p[i * 2 + 1]
        fun d(a: Int, b: Int) = hypot(x(a) - x(b), y(a) - y(b))
        fun ext(tip: Int, pip: Int) = d(tip, 0) > d(pip, 0) * 1.08f
        val size = max(d(0, 9), 0.02f)
        val thumb = minOf(d(4, 5), d(4, 6), d(4, 7), d(4, 8)) / size
        val pointing = ext(8, 6)
        val palmOpen = pointing && ext(12, 10) && ext(16, 14) && ext(20, 18) && thumb > 0.55f
        val len = max(d(5, 8), 1e-4f)
        return HandInfo(
            p, 0.8f * p[16] + 0.2f * p[14], 0.8f * p[17] + 0.2f * p[15], thumb, pointing, palmOpen, size,
            (x(0) + x(5) + x(17)) / 3f, (y(0) + y(5) + y(17)) / 3f,
            x(5), y(5), (x(8) - x(5)) / len, (y(8) - y(5)) / len, len,
            d(8, 0) / size, d(4, 8) / size, aspect, bendOf(world), pinchCmOf(world),
            d(4, 5) / size, idxCmOf(world),
            (d(0, 5) + d(0, 17) + d(5, 17)) / 3f,
            pointing && !ext(12, 10) && !ext(16, 14) && !ext(20, 18) && thumb > 0.55f
        )
    }

    private fun state(visible: Boolean, progress: Float, label: String?, p: FloatArray?, status: String, p2: FloatArray? = null) =
        HudState(
            visible, curX, curY, 1, touching || zooming, progress, label, p, status, false,
            showCursor = !out.isPc, hover = if (visible) dockAt(curX, curY) else null,
            dock = if (out.isPc) emptyList() else cfg.dock, box = box(),
            edge = when {
                !visible -> Edge.NONE
                touching -> if (edgeActive) edge else Edge.NONE
                dockAt(curX, curY) != null -> Edge.NONE
                else -> edgeAt(curX, curY)
            },
            hand2 = p2, menu = menu, menuHover = if (visible) slotAt(curX, curY) else null,
            zoom = if (zooming) zoomScale else 0f, menuTitle = menuTitle, menuDepth = menuStack.size,
            dragFrom = null
        )

    private fun frame(hands: List<FloatArray>, aspect: Float, now: Long, worlds: List<FloatArray?>) {
        lastT = now
        val pc = if (out.isPc) " → PC" else ""
        if (paused) {
            stopZoom()
            endTouch(cancel = true)
            hud(state(false, 0f, null, null, "⏸ PAUSADO"))
            return
        }
        if (hands.isEmpty() && (touching || zooming) && now - lastHandAt < 250) {
            return // a câmera perdeu a mão por um instante (movimento rápido): não solta o toque
        }
        if (hands.isEmpty()) {
            stopZoom()
            endTouch(cancel = true)
            handSince = 0L
            presser.reset(); presser2.reset()
            rHist.clear(); rPinch = false; rPinchN = 0
            rawHist.clear()
            palmSince = 0L
            lastTipX = Float.NaN
            fxF.reset(); fyF.reset(); stab.reset(); guard.reset()
            hud(state(false, 0f, null, null, "MOSTRE O INDICADOR PARA A CÂMERA$pc"))
            return
        }
        if (handSince == 0L) handSince = now
        lastHandAt = now

        // ---------- qual mão é a do cursor: a que continua de onde o dedo estava
        val infos = hands.mapIndexed { i, h -> analyze(h, aspect, worlds.getOrNull(i)) }
        if (cfg.remoteMode) {
            // controle remoto: usa a mão maior (a mais perto da câmera)
            remoteFrame(infos.maxByOrNull { it.size }!!, now)
            return
        }
        val prim = if (infos.size == 1 || lastTipX.isNaN()) {
            infos.firstOrNull { it.pointing } ?: infos[0]
        } else {
            infos.minByOrNull { hypot(it.tipX - lastTipX, it.tipY - lastTipY) }!!
        }
        val sec = infos.firstOrNull { it !== prim }
        lastTipX = prim.tipX; lastTipY = prim.tipY

        // ---------- toque: dedo dobrando (ou pinça)
        val pressed = presser.update(prim, now, touching || zooming)
        // um toque NOVO só começa com o dedo para fora (num punho a ponta fica perto do pulso)
        val wantTouch = pressed && now - handSince > 250 &&
            (touching || zooming || cfg.pinchMode || cfg.pushMode || (prim.tipOut > 1.0f && !(prim.bend > 110f)))
        val pressProgress = presser.progress()

        // ---------- cursor = onde a ponta do indicador estaria com o dedo esticado
        val b = box()
        val pt = presser.point(prim)
        val g0 = guard.filter(((pt[0] - b[0]) / (b[2] - b[0])), ((pt[1] - b[1]) / (b[3] - b[1])))
        val rx = g0[0].coerceIn(-0.05f, 1.05f)
        val ry = g0[1].coerceIn(-0.05f, 1.05f)
        // filtro rápido (sempre calculado): é o que o arrastar usa, para a tela seguir a mão sem atraso
        fastX = fxF.filter(rx, now).coerceIn(0f, 1f)
        fastY = fyF.filter(ry, now).coerceIn(0f, 1f)
        val fx: Float
        val fy: Float
        if (cfg.tremor) {
            val st = stab.filter(rx, ry, now)
            fx = st[0].coerceIn(0f, 1f); fy = st[1].coerceIn(0f, 1f)
        } else {
            fx = fastX; fy = fastY
        }
        if (now >= frozenUntil && !zooming) {
            curX = fx; curY = fy
        }
        hist.add(floatArrayOf(now.toFloat(), curX, curY))
        while (hist.size > 20) hist.removeAt(0)
        rawHist.add(floatArrayOf(now.toFloat(), rx, ry))
        while (rawHist.size > 12) rawHist.removeAt(0)

        // ---------- segunda mão (para o zoom): o mesmo "toque"
        val secClosed = if (sec != null) presser2.update(sec, now, zooming) else { presser2.reset(); false }

        var label: String? = null
        var progress = if (touching) 0f else pressProgress

        // fechou a mão em punho no meio de um toque (sem arrastar): cancela, não é toque
        if (touching && !dragging && !nativeMoved && !cfg.pinchMode && !cfg.pushMode && (prim.tipOut < 0.95f || prim.bend > 110f)) {
            endTouch(cancel = true)
            presser.lastStraight = -10_000L // só toca de novo depois de esticar o dedo
        }

        // ---------- ZOOM com as duas mãos
        if (zooming) {
            if (!wantTouch || !secClosed || sec == null) {
                stopZoom()
                // terminou o zoom: este quadro não começa um toque novo (o outro polegar ainda pode estar fechando)
                hud(state(true, 0f, flashLabel, prim.p, "● ZOOM$pc", sec?.p))
                out.move(curX, curY)
                return
            } else {
                val d = hypot((prim.tipX - sec.tipX) * aspect, prim.tipY - sec.tipY)
                zoomScale = (d / zoomD0).coerceIn(0.2f, 5f)
                out.zoomUpdate(zoomScale)
                label = "ZOOM ${"%.1f".format(zoomScale)}×"
                hud(state(true, 0f, label, prim.p, "● ZOOM$pc", sec.p))
                out.move(curX, curY)
                return
            }
        } else if (touching && secClosed && sec != null && !dragging && !longFired && dockHit == null &&
            !edgeActive && !menuTouch && !nativeDown
        ) {
            // as duas mãos fecharam o polegar: vira zoom (o toque da primeira não conta)
            touching = false
            dragging = false
            zooming = true
            zoomD0 = max(hypot((prim.tipX - sec.tipX) * aspect, prim.tipY - sec.tipY), 0.02f)
            zoomScale = 1f
            val c = toScreen((prim.tipX + sec.tipX) / 2f, (prim.tipY + sec.tipY) / 2f)
            out.zoomStart(c[0], c[1])
            hud(state(true, 0f, "ZOOM", prim.p, "● ZOOM$pc", sec.p))
            return
        }

        // ---------- menu: um "L" em cada mão (parado meio segundo) abre/fecha
        if (!touching && sec != null && prim.lShape && sec.lShape) {
            if (palmSince == 0L || hypot(prim.cx - palmX, prim.cy - palmY) > prim.size * 0.35f) {
                palmSince = now; palmX = prim.cx; palmY = prim.cy
            }
            if (!palmFired) {
                progress = ((now - palmSince) / 650f).coerceIn(0f, 1f)
                label = if (menu == null) "MENU (L + L)" else "FECHAR MENU"
                if (progress >= 1f && cfg.menu.isNotEmpty()) {
                    palmFired = true
                    if (menu == null) {
                        menu = layoutMenu(); menuOpenedAt = now
                        out.menuShown(true)
                    } else {
                        closeMenu()
                    }
                    progress = 0f
                }
            }
        } else {
            palmSince = 0L
            palmFired = false
        }
        if (menu != null && !touching && now - menuOpenedAt > 10_000) closeMenu()

        // ---------- deslizar rápido para cima/baixo (só com o polegar aberto, sem menu)
        val fingerStraight = if (presser.bend.isNaN()) presser.flex > 0.85f else presser.bend < 35f && now - presser.lastBent > 400
        if (!touching && fingerStraight && menu == null && !prim.palmOpen) checkFling(now)

        if (wantTouch && !touching) {
            touching = true
            // o lugar do cursor um instante antes (tocar balança um pouco a mão)
            var best: FloatArray? = null
            var bestDiff = Long.MAX_VALUE
            for (h in hist) {
                val diff = abs(h[0].toLong() - (now - 120))
                if (diff < bestDiff) { bestDiff = diff; best = h }
            }
            anchorX = best?.get(1) ?: curX
            anchorY = best?.get(2) ?: curY
            if (cfg.tremor) {
                // com tremor: o toque cai na MÉDIA de onde o cursor esteve um pouco antes (não num ponto só)
                val w = hist.filter { now - it[0].toLong() in 100..450 }
                if (w.isNotEmpty()) {
                    anchorX = w.map { it[1] }.average().toFloat(); anchorY = w.map { it[2] }.average().toFloat()
                }
            }
            curX = anchorX; curY = anchorY
            frozenUntil = now + 180
            touchStart = now
            dragging = false
            longFired = false
            menuTouch = menu != null
            dockHit = dockAt(anchorX, anchorY)
            lastRepeat = 0L
            edge = if (dockHit == null) edgeAt(anchorX, anchorY) else Edge.NONE
            edgeActive = false
            edgeAction = null
            native = out.nativeTouch && !menuTouch && dockHit == null && edge == Edge.NONE
            nativeDown = false; nativeMoved = false; slopN = 0
            nativeX = anchorX; nativeY = anchorY
        } else if (!wantTouch && touching) {
            endTouch(cancel = false)
        }

        if (touching) {
            val dk = dockHit
            if (menuTouch) {
                label = slotAt(anchorX, anchorY)?.item?.let { if (it.children.isNotEmpty()) "${it.label} ▸" else it.label }
                    ?: if (menuCenterHit(anchorX, anchorY) && menuStack.isNotEmpty()) "◀ VOLTAR" else "FECHAR MENU"
            } else if (dk != null) {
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
            } else if (native) {
                // fora da área de tolerância por 2 quadros seguidos = a mão quer arrastar de verdade
                slopN = if (dist(curX - anchorX, curY - anchorY) > slop()) slopN + 1 else 0
                if (!nativeMoved && slopN >= 2) {
                    nativeMoved = true
                    exceedX = fastX; exceedY = fastY
                }
                // encosta o dedo virtual depois de um instante (punho fechando ou zoom ainda podem cancelar)
                val wait = if (sec != null) 250L else 100L
                if (!nativeDown && (now - touchStart >= wait || nativeMoved)) {
                    nativeDown = true
                    out.touchDown(anchorX, anchorY)
                }
                if (nativeMoved) {
                    // o dedo sai de onde encostou (sem pulo) e anda quase o dobro da mão
                    val g = if (out.isPc) 1.3f else 1.8f
                    nativeX = (anchorX + (fastX - exceedX) * g).coerceIn(0f, 1f)
                    nativeY = (anchorY + (fastY - exceedY) * g).coerceIn(0f, 1f)
                    out.touchMove(nativeX, nativeY)
                    curX = nativeX; curY = nativeY
                    label = "ARRASTANDO / ROLANDO"
                } else {
                    // parado: o dedo virtual não treme (o Android vê um dedo parado = toque longo)
                    curX = anchorX; curY = anchorY
                    progress = ((now - touchStart) / 550f).coerceIn(0f, 1f)
                    label = if (progress >= 1f) "TOQUE LONGO (pode arrastar)" else "SEGURE = TOQUE LONGO"
                }
            } else if (!dragging && !longFired) {
                slopN = if (dist(curX - anchorX, curY - anchorY) > slop()) slopN + 1 else 0
                if (slopN >= 2) {
                    if (edge != Edge.NONE) {
                        // começou na borda e deslizou: é gesto de navegação, não arrastar
                        edgeActive = true
                        edgeMovedAt = now; edgeLastX = curX; edgeLastY = curY
                        updateEdge(now)
                        label = edgeAction?.label ?: edgeHint()
                    } else if (now - touchStart > 250 || sec == null) {
                        // (com duas mãos espera um instante: pode ser o começo de um zoom)
                        dragging = true
                        dragAnchorRawX = fastX; dragAnchorRawY = fastY
                        out.dragStart(anchorX, anchorY)
                    }
                } else if (slopN == 0) {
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
                // arrastar rende mais que o movimento da mão (rolar uma página inteira sem esticar o braço)
                val g = if (out.isPc) 1.3f else 1.8f
                curX = (anchorX + (fastX - dragAnchorRawX) * g).coerceIn(0f, 1f)
                curY = (anchorY + (fastY - dragAnchorRawY) * g).coerceIn(0f, 1f)
                out.dragMove(curX, curY)
                label = if (out.isPc) "ARRASTANDO" else "ARRASTANDO / ROLANDO"
            }
        }

        // pinça quase fechada mas não contou: diz o porquê (ajuda a acertar o gesto)
        if (cfg.pinchMode && !cfg.pushMode && !touching && menu == null && label == null && prim.tipRatio < 0.5f) {
            label = when {
                prim.tipRatio >= PINCH_CLOSE -> "JUNTE MAIS O POLEGAR NA PONTA"
                !isPinch(prim.tipRatio, prim.thumbBase, prim.tipOut, prim.idx3d) -> "PARECE PUNHO: ABRA UM POUCO O INDICADOR"
                else -> null
            }
        }
        out.move(curX, curY)
        if (flashLabel != null && now < flashUntil) label = flashLabel
        val status = when {
            touching -> "● TOCANDO"
            menu != null -> "● MENU: TOQUE NUM ITEM"
            prim.palmOpen -> "● MÃO ABERTA"
            !prim.pointing -> "● APONTE COM O INDICADOR"
            sec != null -> "● DUAS MÃOS"
            else -> "● APONTANDO"
        }
        val steady = if (cfg.tremor && stab.amp > 0.004f) " · ESTABILIZANDO" else ""
        hud(state(true, progress, label, prim.p, status + steady + pc, sec?.p))
    }

    // ==================================================================
    // CONTROLE REMOTO (como o Spatial Touch): gestos grandes, cada um faz uma ação pronta
    // ==================================================================

    private val rTipMed = Median(5)
    private val rHist = ArrayList<FloatArray>()   // t, x, y do centro da palma (na imagem), tamanho da mão
    private var rLastSwipe = -10_000L
    private var rLastDir = 0
    private var rPinch = false
    private var rPinchN = 0
    private var rOpenN = 0
    private var rPinchStart = 0L
    private var rPinchY = 0f
    private var rVolSteps = 0
    private var rLastRelease = -10_000L
    private var rPendingTap = false
    private var rAction: String? = null
    private var rActionAt = 0L

    private fun rFlash(text: String, now: Long) { rAction = text; rActionAt = now; flash(text, now) }

    private fun remoteFrame(h: HandInfo, now: Long) {
        val pc = if (out.isPc) " → PC" else ""
        // os movimentos são medidos em "tamanhos de mão": funciona igual de perto e de longe
        // (divide só o DESLOCAMENTO pelo tamanho; dividir a posição faria a tremida do tamanho virar movimento)
        val ux = h.cx
        val uy = h.cy
        // salto impossível de um quadro para o outro (a IA perdeu/trocou a mão): não é gesto
        rHist.lastOrNull()?.let { if (hypot(ux - it[1], uy - it[2]) / h.size > 1.2f) rHist.clear() }
        rHist.add(floatArrayOf(now.toFloat(), ux, uy, h.size))
        while (rHist.isNotEmpty() && now - rHist[0][0].toLong() > 320) rHist.removeAt(0)

        // ---- pinça (polegar na ponta do indicador)
        val tr = if (cfg.tremor) rTipMed.add(h.tipRatio) else h.tipRatio
        val pinchNow = isPinch(tr, h.thumbBase, h.tipOut, h.idx3d)
        if (!rPinch) {
            rPinchN = if (pinchNow) rPinchN + 1 else 0
            if (rPinchN >= 2 && now - handSince > 300) {
                rPinch = true; rPinchStart = now; rPinchY = uy; rVolSteps = 0
            }
        } else {
            rOpenN = if (tr > PINCH_OPEN) rOpenN + 1 else 0
            val held = now - rPinchStart
            if (held > 450) {
                // pinça segurando: subir/descer a mão = volume (um passo a cada 0,6 mão)
                val steps = ((rPinchY - uy) / h.size / 0.6f).toInt()
                while (rVolSteps < steps) { rVolSteps++; out.menuAction("vol_up", 0.5f, 0.5f); rFlash("🔊 VOLUME +", now) }
                while (rVolSteps > steps) { rVolSteps--; out.menuAction("vol_down", 0.5f, 0.5f); rFlash("🔉 VOLUME −", now) }
            }
            if (rOpenN >= 2) {
                rPinch = false; rOpenN = 0
                if (held <= 450 && rVolSteps == 0) {
                    if (rPendingTap && now - rLastRelease < 500) {
                        rPendingTap = false
                        out.menuAction("like", 0.5f, 0.45f)              // pinça dupla = curtir
                        rFlash("❤ CURTIR", now)
                    } else {
                        rPendingTap = true                                 // espera para ver se vem a segunda
                    }
                    rLastRelease = now
                }
                rHist.clear()                                              // soltar a pinça não é deslize
            }
        }
        if (rPendingTap && !rPinch && now - rLastRelease > 500) {
            rPendingTap = false
            out.tap(0.5f, 0.45f)                                           // pinça = pausar/continuar
            rFlash("⏯ PAUSAR / CONTINUAR", now)
        }

        // ---- deslizar a mão rápido (não vale com a pinça fechada)
        if (!rPinch && rHist.size >= 3 && now - rLastSwipe > 650 && now - handSince > 350) {
            val a = rHist.first(); val b = rHist.last()
            val dt = (b[0] - a[0]) / 1000f
            val sz = rHist.map { it[3] }.average().toFloat()
            val dx = (b[1] - a[1]) / sz; val dy = (b[2] - a[2]) / sz
            val dist = hypot(dx, dy)
            // medido em gravação real: deslize rápido ≈ 1,4–1,5 mão em 0,3 s; parada 0,02; devagar 0,12
            if (dt > 0.06f && dist > 0.9f && dist / dt > 3f) {
                val dir = if (abs(dy) > abs(dx)) (if (dy < 0) 1 else 3) else (if (dx < 0) 4 else 2) // 1 cima 2 dir 3 baixo 4 esq
                val opposite = (dir + 2 - 1) % 4 + 1
                // a mão voltando depois de um deslize não conta como deslize ao contrário
                if (!(opposite == rLastDir && now - rLastSwipe < 1000)) {
                    rLastSwipe = now; rLastDir = dir
                    when (dir) {
                        1 -> { out.fling(1); rFlash("⬆ PRÓXIMO", now) }
                        3 -> { out.fling(-1); rFlash("⬇ ANTERIOR", now) }
                        4 -> { out.nav(Nav.BACK); rFlash("◀ VOLTAR", now) }
                        2 -> { out.menuAction("seek_fwd", 0.8f, 0.45f); rFlash("⏩ +10 s", now) }
                    }
                    rHist.clear()
                } else {
                    rHist.clear()
                }
            }
        }

        val label = if (rAction != null && now - rActionAt < 900) rAction else null
        hud(
            HudState(
                true, 0.5f, 0.5f, 1, rPinch, if (rPinch) ((now - rPinchStart) / 450f).coerceIn(0f, 1f) else 0f,
                label, h.p, (if (rPinch) "● PINÇA" else "● CONTROLE REMOTO") + pc, false,
                showCursor = false, remote = true, box = box()
            )
        )
    }

    private fun closeMenu() {
        if (menu == null) return
        menu = null
        menuStack.clear()
        menuTitle = "COMANDOS"
        out.menuShown(false)
    }

    /** Toque no meio da roda: volta para a roda anterior (ou fecha). */
    private fun menuCenterHit(x: Float, y: Float): Boolean {
        val hw = cfg.screenHW
        val ux = if (hw >= 1f) 1f else hw
        val uy = if (hw >= 1f) 1f / hw else 1f
        val dx = (x - 0.5f) / (0.13f * ux); val dy = (y - 0.5f) / (0.13f * uy)
        return dx * dx + dy * dy <= 1f
    }

    private fun stopZoom() {
        if (!zooming) return
        zooming = false
        out.zoomEnd()
        flash("ZOOM ${"%.1f".format(zoomScale)}×", lastT)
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
            native -> when {
                nativeDown -> out.touchUp(nativeX, nativeY) // tirar o dedo (o Android já decidiu o que era)
                !cancel -> {
                    out.tap(anchorX, anchorY)
                    flash(if (out.isPc) "CLIQUE" else "TOQUE", lastT)
                }
            }
            menuTouch -> if (!cancel) {
                val s = slotAt(anchorX, anchorY)
                when {
                    s != null && s.item.children.isNotEmpty() -> {
                        // abre a roda de dentro (ex.: APPS ▸)
                        menuStack.add(menuTitle to (menu?.map { it.item } ?: cfg.menu))
                        menuTitle = s.item.label
                        menu = layoutMenu(s.item.children)
                        menuOpenedAt = lastT
                    }
                    s != null -> {
                        closeMenu()
                        out.menuAction(s.item.id, anchorX, anchorY)
                        flash(s.item.label, lastT)
                    }
                    menuCenterHit(anchorX, anchorY) && menuStack.isNotEmpty() -> {
                        val (title, items) = menuStack.removeAt(menuStack.size - 1)
                        menuTitle = title
                        menu = layoutMenu(items)
                        menuOpenedAt = lastT
                    }
                    else -> closeMenu()
                }
            }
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
                    DockAction.KEYBOARD -> out.menuAction("keyboard", anchorX, anchorY)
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
        menuTouch = false
        native = false
        nativeDown = false
        nativeMoved = false
        openN = 0
        dockHit = null
        edgeActive = false
        edgeAction = null
        edge = Edge.NONE
    }

    companion object {
        const val PUSH_IN = 1.12f      // palma 12% maior que um instante antes = encostou
        const val PUSH_OUT = 1.05f     // voltou para perto do tamanho de antes = soltou
        const val PINCH_CLOSE = 0.32f   // polegar→ponta do indicador ÷ palma: abaixo disso junta
        const val PINCH_OPEN = 0.40f    // acima disso solta

        /** Pinça: polegar na PONTA do indicador, longe da BASE dele, com o indicador para fora (não é punho). */
        fun isPinch(tipRatio: Float, thumbBase: Float, tipOut: Float, idx3d: Float = Float.NaN): Boolean {
            if (tipRatio >= PINCH_CLOSE) return false
            // Com 3D (sempre no celular): punho = ponta do indicador encostada na palma (1,7–2,0 cm da base);
            // pinça = 6–7 cm, mesmo com os outros dedos fechados na frente. Não depende de como a mão está virada.
            if (!idx3d.isNaN()) return idx3d > 3.5f
            // só 2D: polegar longe da BASE do indicador (punho ≤ 0,19) e ponta para fora (punho ≤ 0,95)
            return thumbBase > 0.24f && tipOut > 0.98f
        }

        /** Para testes: classifica uma mão (21 pontos x,y) como pinça ou não. */
        fun pinchPose(p: FloatArray, aspect: Float): Boolean {
            fun d(a: Int, b: Int) = hypot((p[a * 2] - p[b * 2]) * aspect, p[a * 2 + 1] - p[b * 2 + 1])
            val s = max(d(0, 9), 0.02f)
            return isPinch(d(4, 8) / s, d(4, 5) / s, d(8, 0) / s)
        }

        /** Barra lateral do PC (direita da tela). Igual no programa do PC. */
        fun pcDock(): List<DockItem> = stack(
            0.962f, 0.998f, 0.075f,
            listOf(
                Triple(DockAction.SCROLL_UP, "▲", "ROLAR ↑"),
                Triple(DockAction.SCROLL_DOWN, "▼", "ROLAR ↓"),
                Triple(DockAction.KEYBOARD, "⌨", "TECLADO")
            )
        )

        /** Comandos prontos do celular (mão aberta abre o menu). Itens com ▸ abrem outra roda. */
        fun phoneMenu() = listOf(
            MenuItem("apps", "📱", "APPS", listOf(
                MenuItem("camera", "📷", "CÂMERA"),
                MenuItem("youtube", "▶", "YOUTUBE"),
                MenuItem("instagram", "📸", "INSTAGRAM"),
                MenuItem("whatsapp", "💬", "WHATSAPP"),
                MenuItem("tiktok", "🎵", "TIKTOK"),
                MenuItem("spotify", "🎧", "SPOTIFY"),
                MenuItem("browser", "🌐", "NAVEGADOR"),
                MenuItem("gallery", "🖼", "GALERIA"),
                MenuItem("settings", "⚙", "AJUSTES")
            )),
            MenuItem("media", "🎶", "MÍDIA", listOf(
                MenuItem("play_pause", "⏯", "TOCAR/PAUSAR"),
                MenuItem("next", "⏭", "PRÓXIMA"),
                MenuItem("prev", "⏮", "ANTERIOR"),
                MenuItem("vol_up", "🔊", "VOLUME +"),
                MenuItem("vol_down", "🔉", "VOLUME −"),
                MenuItem("mute", "🔇", "MUDO")
            )),
            MenuItem("system", "⚙", "SISTEMA", listOf(
                MenuItem("flashlight", "🔦", "LANTERNA"),
                MenuItem("wifi", "📶", "WI-FI"),
                MenuItem("notifications", "🔔", "NOTIFICAÇÕES"),
                MenuItem("quick_settings", "🎛", "CENTRAL"),
                MenuItem("recents", "▢", "RECENTES"),
                MenuItem("lock", "🔒", "BLOQUEAR")
            )),
            MenuItem("like", "❤", "CURTIR"),
            MenuItem("screenshot", "✂", "PRINT"),
            MenuItem("play_pause", "⏯", "TOCAR/PAUSAR")
        )

        /** Comandos prontos do PC (iguais aos do programa do PC). */
        fun pcMenu() = listOf(
            MenuItem("keyboard", "⌨", "TECLADO"),
            MenuItem("browser", "🌐", "NAVEGADOR"),
            MenuItem("youtube", "▶", "YOUTUBE"),
            MenuItem("files", "📁", "ARQUIVOS"),
            MenuItem("screenshot", "✂", "PRINT"),
            MenuItem("play_pause", "⏯", "TOCAR/PAUSAR"),
            MenuItem("vol_up", "🔊", "VOLUME +"),
            MenuItem("vol_down", "🔉", "VOLUME −")
        )

        private fun stack(x0: Float, x1: Float, h: Float, items: List<Triple<DockAction, String, String>>): List<DockItem> {
            val top = 0.5f - h * items.size / 2f
            return items.mapIndexed { i, (a, icon, name) ->
                DockItem(x0, top + i * h, x1, top + (i + 1) * h, a, icon, name)
            }
        }
    }
}
