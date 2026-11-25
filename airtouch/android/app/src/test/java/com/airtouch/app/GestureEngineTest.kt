package com.airtouch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GestureEngineTest {

    class Fake(override val isPc: Boolean = false, private val native: Boolean = false) : Output {
        override val nativeTouch get() = native
        override fun touchDown(x: Float, y: Float) { log.add("down") }
        override fun touchMove(x: Float, y: Float) { if (log.lastOrNull() != "move") log.add("move") }
        override fun touchUp(x: Float, y: Float) { log.add("up") }
        val log = ArrayList<String>()
        var last = floatArrayOf(0.5f, 0.5f)
        var tapAt: FloatArray? = null
        override fun move(x: Float, y: Float) { last = floatArrayOf(x, y) }
        override fun tap(x: Float, y: Float) { log.add("tap"); tapAt = floatArrayOf(x, y) }
        override fun longPress(x: Float, y: Float) { log.add("long") }
        override fun dragStart(x: Float, y: Float) { log.add("dragStart") }
        var dragAt = floatArrayOf(0f, 0f)
        override fun dragMove(x: Float, y: Float) { dragAt = floatArrayOf(x, y); if (log.lastOrNull() != "dragMove") log.add("dragMove") }
        override fun dragEnd(x: Float, y: Float) { log.add("dragEnd") }
        override fun scrollBegin(x: Float, y: Float) {}
        override fun scrollMove(x: Float, y: Float) {}
        override fun scrollEnd(x: Float, y: Float) {}
        override fun scrollStep(dir: Int) { log.add("step$dir") }
        override fun nav(n: Nav) { log.add("nav:$n") }
        override fun switchApp(dir: Int) { log.add("switch$dir") }
        override fun fling(dir: Int) { log.add("fling$dir") }
        var lastZoom = 0f
        override fun zoomStart(x: Float, y: Float) { log.add("zoomStart") }
        override fun zoomUpdate(scale: Float) { lastZoom = scale }
        override fun zoomEnd() { log.add("zoomEnd") }
        override fun menuAction(id: String, x: Float, y: Float) { log.add("menu:$id") }
    }

    /**
     * Mão apontando com o indicador. (tx, ty) = ponta do indicador (esticado) na câmera.
     * closed = dedo dobrado "tocando" (o dedo encolhe na imagem, sem mudar de direção).
     * bend = quanto dobrou (0 esticado .. 1 dobrado), para dobradas graduais.
     * A "tela no ar" dos testes vai de 0.2 a 0.8 em x e de 0.03 a 0.63 em y.
     */
    private fun hand(tx: Float, ty: Float, closed: Boolean = false, indexUp: Boolean = true, palm: Boolean = false,
                     bend: Float = if (closed) 1f else 0f, thumbOut: Boolean = false): FloatArray {
        val u = 0.1f
        val wx = tx + 0.3f * u; val wy = ty - 0.12f + 1.81f * u
        val p = FloatArray(42)
        fun set(i: Int, x: Float, y: Float) { p[i * 2] = wx + x * u; p[i * 2 + 1] = wy + (y - 0.8f) * u }
        set(0, 0f, 0.8f)
        val mcp = arrayOf(floatArrayOf(-0.3f, -0.2f), floatArrayOf(-0.1f, -0.25f), floatArrayOf(0.1f, -0.2f), floatArrayOf(0.3f, -0.1f))
        for (f in 0..3) {
            val b = 5 + f * 4
            val mx = mcp[f][0]; val my = mcp[f][1]
            set(b, mx, my)
            if ((f == 0 && indexUp) || palm) {
                val k = if (f == 0 && !palm) 1f - 0.45f * bend else 1f
                set(b + 1, mx, my - 0.4f * k); set(b + 2, mx, my - 0.65f * k); set(b + 3, mx, my - 0.85f * k)
            } else {
                set(b + 1, mx, my - 0.3f); set(b + 2, mx, my - 0.15f); set(b + 3, mx, my + 0.1f)
            }
        }
        set(1, -0.35f, 0.5f); set(2, -0.6f, 0.35f)
        if (palm || thumbOut) { set(3, -0.8f, 0.15f); set(4, -1.0f, 0.0f) }
        else { set(3, -0.55f, 0.1f); set(4, -0.5f, -0.1f) }        // polegar relaxado
        return p
    }

    /**
     * A mesma mão em 3D (metros), como a IA entrega: o que importa é o ÂNGULO do indicador.
     * bend 0..1 = 0°..80° de dobra; punho = 135°.
     */
    private fun world(bend: Float, indexUp: Boolean = true): FloatArray {
        val w = FloatArray(63)
        fun set(i: Int, x: Float, y: Float, z: Float) { w[i * 3] = x; w[i * 3 + 1] = y; w[i * 3 + 2] = z }
        set(0, 0f, 0f, 0f); set(5, -0.02f, -0.08f, 0f)
        val ang = Math.toRadians((if (indexUp) 80.0 * bend else 135.0)).toFloat()
        val dy = -kotlin.math.cos(ang); val dz = -kotlin.math.sin(ang)
        for ((k, j) in listOf(6 to 0.03f, 7 to 0.05f, 8 to 0.07f)) set(k, -0.02f, -0.08f + dy * j, dz * j)
        return w
    }

    private var t = 1000L

    private fun feed(e: GestureEngine, ms: Long, tx: Float = 0.5f, ty: Float = 0.45f, toX: Float = tx, toY: Float = ty,
                     closed: Boolean = false, indexUp: Boolean = true, palm: Boolean = false,
                     bend: Float = if (closed) 1f else 0f, toBend: Float = bend, with3d: Boolean = true) {
        val start = t
        while (t - start < ms) {
            val k = (t - start).toFloat() / ms
            val b = bend + (toBend - bend) * k
            e.onHand(hand(tx + (toX - tx) * k, ty + (toY - ty) * k, closed, indexUp, palm, b), 1f, t,
                if (with3d) world(b, indexUp) else null)
            t += 33
        }
    }

    /** Um "L" em cada mão (indicador para cima, polegar para o lado, outros dedos fechados). */
    private fun feedLL(e: GestureEngine, ms: Long) {
        val start = t
        while (t - start < ms) {
            e.onHands(listOf(hand(0.5f, 0.45f, thumbOut = true), hand(0.75f, 0.45f, thumbOut = true)), 1f, t,
                listOf(world(0f), world(0f)))
            t += 33
        }
    }

    private fun engine(o: Output, dock: List<DockItem> = emptyList()) =
        GestureEngine(o, EngineConfig(reach = 2f / 3f, screenHW = 2f, dock = dock, menu = GestureEngine.phoneMenu())) {}

    /** Duas mãos ao mesmo tempo. a/b = ponta do indicador de cada uma. */
    private fun feed2(e: GestureEngine, ms: Long, ax: Float, ay: Float, bx: Float, by: Float,
                      closedA: Boolean, closedB: Boolean, toAx: Float = ax, toBx: Float = bx) {
        val start = t
        while (t - start < ms) {
            val k = (t - start).toFloat() / ms
            e.onHands(listOf(hand(ax + (toAx - ax) * k, ay, closedA), hand(bx + (toBx - bx) * k, by, closedB)), 1f, t,
                listOf(world(if (closedA) 1f else 0f), world(if (closedB) 1f else 0f)))
            t += 33
        }
    }

    /** Fecha o polegar, mantém holdMs e abre. */
    private fun close(e: GestureEngine, tx: Float = 0.5f, ty: Float = 0.45f, holdMs: Long = 150) {
        feed(e, holdMs, tx, ty, closed = true)
        feed(e, 400, tx, ty)
    }

    @Test
    fun cursorIsWhereTheFingerIs() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        assertTrue("${o.last.toList()}", abs(o.last[0] - 0.5f) < 0.03f && abs(o.last[1] - 0.5f) < 0.03f)
        feed(e, 800, toX = 0.68f); feed(e, 400, tx = 0.68f)
        assertTrue("x=${o.last[0]}", abs(o.last[0] - 0.8f) < 0.04f)
    }

    @Test
    fun bendingTheFingerTapsWhereItWasPointing() {
        val o = Fake(); val e = engine(o)
        feed(e, 800, 0.6f, 0.35f)
        val x = o.last[0]; val y = o.last[1]
        close(e, 0.6f, 0.35f)
        assertEquals(listOf("tap"), o.log)
        assertTrue(abs(o.tapAt!![0] - x) < 0.02f && abs(o.tapAt!![1] - y) < 0.02f)
    }

    @Test
    fun keepingTheFingerBentIsLongPress() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); close(e, holdMs = 900)
        assertEquals(listOf("long"), o.log)
    }

    @Test
    fun bentFingerAndMoveDrags() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); feed(e, 150, closed = true)
        feed(e, 600, toY = 0.3f, closed = true); feed(e, 300, ty = 0.3f)
        assertEquals(listOf("dragStart", "dragMove", "dragEnd"), o.log)
    }

    @Test
    fun handThatShowsUpAlreadyBentDoesNotTapUntilItStraightens() {
        val o = Fake(); val e = engine(o)
        feed(e, 1500, closed = true)
        assertTrue(o.log.toString(), o.log.isEmpty())
        feed(e, 400); close(e)
        assertEquals(listOf("tap"), o.log)
    }

    @Test
    fun fistIsNotATouch() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); feed(e, 1500, closed = true, indexUp = false); feed(e, 300)
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    // ---------------------------------------------------------------- deslizar rápido (feed, reels)

    @Test
    fun fastUpIsNextFastDownIsPrevious() {
        var o = Fake(); var e = engine(o)
        feed(e, 600, ty = 0.5f); feed(e, 200, ty = 0.5f, toY = 0.2f); feed(e, 600, ty = 0.2f)
        assertEquals(listOf("fling1"), o.log)
        o = Fake(); e = engine(o)
        feed(e, 600, ty = 0.2f); feed(e, 200, ty = 0.2f, toY = 0.5f); feed(e, 600, ty = 0.5f)
        assertEquals(listOf("fling-1"), o.log)
    }

    @Test
    fun handComingBackAfterAFlickIsNotTheOppositeFlick() {
        val o = Fake(); val e = engine(o)
        feed(e, 600, ty = 0.5f); feed(e, 200, ty = 0.5f, toY = 0.2f)
        feed(e, 250, ty = 0.2f, toY = 0.5f)          // volta a mão rápido
        feed(e, 600, ty = 0.5f)
        assertEquals(listOf("fling1"), o.log)
    }

    @Test
    fun normalCursorMovesAreNotFlicks() {
        val o = Fake(); val e = engine(o)
        feed(e, 600, ty = 0.55f); feed(e, 900, ty = 0.55f, toY = 0.15f)   // subir em ritmo normal
        feed(e, 200, tx = 0.3f, ty = 0.15f, toX = 0.7f)                     // de lado rápido
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun fastDragWithFingerBentIsADragNotAFlick() {
        val o = Fake(); val e = engine(o)
        feed(e, 600, ty = 0.5f); feed(e, 150, ty = 0.5f, closed = true)
        feed(e, 200, ty = 0.5f, toY = 0.2f, closed = true); feed(e, 300, ty = 0.2f)
        assertEquals(listOf("dragStart", "dragMove", "dragEnd"), o.log)
    }

    // ---------------------------------------------------------------- gestos de borda (HyperOS)

    private fun edgeSwipe(e: GestureEngine, fx: Float, fy: Float, tx: Float, ty: Float, holdMs: Long = 0) {
        feed(e, 600, fx, fy)
        feed(e, 200, fx, fy, closed = true)
        feed(e, 300, fx, fy, toX = tx, toY = ty, closed = true)
        if (holdMs > 0) feed(e, holdMs, tx, ty, closed = true)
        feed(e, 300, tx, ty)
    }

    @Test
    fun edgeGesturesLikeHyperOS() {
        val cases = listOf(
            floatArrayOf(0.5f, 0.74f, 0.5f, 0.55f, 0f) to "nav:HOME",
            floatArrayOf(0.5f, 0.74f, 0.5f, 0.55f, 700f) to "nav:RECENTS",
            floatArrayOf(0.35f, 0.74f, 0.6f, 0.73f, 0f) to "switch1",
            floatArrayOf(0.21f, 0.45f, 0.4f, 0.45f, 0f) to "nav:BACK",
            floatArrayOf(0.79f, 0.45f, 0.6f, 0.45f, 0f) to "nav:BACK",
            floatArrayOf(0.3f, 0.16f, 0.3f, 0.35f, 0f) to "nav:NOTIFICATIONS",
            floatArrayOf(0.7f, 0.16f, 0.7f, 0.35f, 0f) to "nav:QUICK_SETTINGS"
        )
        for ((c, want) in cases) {
            val o = Fake(); val e = engine(o)
            edgeSwipe(e, c[0], c[1], c[2], c[3], c[4].toLong())
            assertEquals("caso ${c.toList()}", listOf(want), o.log)
        }
    }

    @Test
    fun tapOnEdgeWithoutSlidingIsANormalTap() {
        val o = Fake(); val e = engine(o)
        feed(e, 800, 0.21f, 0.16f); close(e, 0.21f, 0.16f)
        assertEquals(listOf("tap"), o.log)
    }

    @Test
    fun noisyCameraDoesNothingByItself() {
        val rnd = java.util.Random(7)
        val o = Fake(); val e = engine(o)
        repeat(400) {
            val p = hand(0.5f, 0.45f)
            for (i in p.indices) p[i] += (rnd.nextGaussian() * 0.002).toFloat()
            e.onHand(p, 1f, t); t += 33
        }
        assertTrue(o.log.toString(), o.log.isEmpty())
        assertTrue("${o.last.toList()}", abs(o.last[0] - 0.5f) < 0.03f && abs(o.last[1] - 0.5f) < 0.03f)
    }

    // ---------------------------------------------------------------- duas mãos: zoom

    @Test
    fun twoHandsClosingAndSpreadingIsZoomIn() {
        val o = Fake(); val e = engine(o)
        feed2(e, 600, 0.4f, 0.4f, 0.6f, 0.4f, false, false)                 // duas mãos em L
        feed2(e, 200, 0.4f, 0.4f, 0.6f, 0.4f, true, true)                   // fecha os dois polegares
        feed2(e, 600, 0.4f, 0.4f, 0.6f, 0.4f, true, true, toAx = 0.3f, toBx = 0.7f) // afasta
        feed2(e, 300, 0.3f, 0.4f, 0.7f, 0.4f, false, false)                 // solta
        assertEquals(listOf("zoomStart", "zoomEnd"), o.log)
        assertTrue("zoom=${o.lastZoom}", o.lastZoom > 1.7f)
    }

    @Test
    fun bringingHandsTogetherIsZoomOut() {
        val o = Fake(); val e = engine(o)
        feed2(e, 600, 0.3f, 0.4f, 0.7f, 0.4f, false, false)
        feed2(e, 200, 0.3f, 0.4f, 0.7f, 0.4f, true, true)
        feed2(e, 600, 0.3f, 0.4f, 0.7f, 0.4f, true, true, toAx = 0.42f, toBx = 0.58f)
        feed2(e, 300, 0.42f, 0.4f, 0.58f, 0.4f, false, false)
        assertTrue("zoom=${o.lastZoom}", o.lastZoom < 0.5f)
        assertTrue(o.log.toString(), "tap" !in o.log)
    }

    @Test
    fun secondHandJustVisibleDoesNotBreakNormalTap() {
        val o = Fake(); val e = engine(o)
        feed2(e, 600, 0.4f, 0.4f, 0.65f, 0.4f, false, false)
        feed2(e, 150, 0.4f, 0.4f, 0.65f, 0.4f, true, false)                 // só a primeira fecha
        feed2(e, 400, 0.4f, 0.4f, 0.65f, 0.4f, false, false)
        assertEquals(listOf("tap"), o.log)
    }

    // ---------------------------------------------------------------- menu de comandos

    private fun goTo(e: GestureEngine, slot: MenuSlot) {
        // tela → câmera: x*0.6+0.2 ; y*0.6+0.15
        val fx = slot.cx * 0.6f + 0.2f; val fy = slot.cy * 0.6f + 0.15f
        feed(e, 500, 0.5f, 0.45f, toX = fx, toY = fy)
        feed(e, 400, fx, fy)
        close(e, fx, fy)
        feed(e, 300, fx, fy, toX = 0.5f, toY = 0.45f)
    }

    @Test
    fun twoLsOpenMenuAndSubmenuRunsTheCommand() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        feedLL(e, 900)                                    // L nas duas mãos, parado: abre o menu
        goTo(e, e.layoutMenu().first { it.item.id == "apps" })        // APPS ▸ abre outra roda
        assertTrue(o.log.toString(), o.log.isEmpty())
        val apps = GestureEngine.phoneMenu().first { it.id == "apps" }.children
        goTo(e, e.layoutMenu(apps).first { it.item.id == "youtube" })
        assertEquals(listOf("menu:youtube"), o.log)
    }

    @Test
    fun centerOfSubmenuGoesBack() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); feedLL(e, 900)
        goTo(e, e.layoutMenu().first { it.item.id == "media" })
        feed(e, 300); close(e)                            // toque no meio = voltar
        goTo(e, e.layoutMenu().first { it.item.id == "like" })        // de novo na roda principal
        assertEquals(listOf("menu:like"), o.log)
    }

    @Test
    fun tappingOutsideTheMenuJustClosesIt() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); feedLL(e, 900); feed(e, 600)
        close(e)                                          // toque no meio (fora dos itens)
        assertTrue(o.log.toString(), o.log.isEmpty())
        close(e)                                          // agora sem menu: toque normal
        assertEquals(listOf("tap"), o.log)
    }

    @Test
    fun openPalmOrOneLDoesNotOpenTheMenu() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); feed(e, 1500, palm = true)          // mão aberta: não é mais o menu
        val start = t
        while (t - start < 1500) { e.onHand(hand(0.5f, 0.45f, thumbOut = true), 1f, t, world(0f)); t += 33 }  // um L só
        feed(e, 300)
        close(e)                                          // sem menu aberto: toque normal
        assertEquals(listOf("tap"), o.log)
    }

    @Test
    fun menuItemsFitOnScreen() {
        for (hw in listOf(2.1f, 0.5625f)) {
            val e = GestureEngine(Fake(), EngineConfig(reach = 2f / 3f, screenHW = hw, menu = GestureEngine.phoneMenu())) {}
            val slots = e.layoutMenu()
            assertTrue(slots.all { it.cx - it.rx > 0f && it.cx + it.rx < 1f && it.cy - it.ry > 0f && it.cy + it.ry < 1f })
            // não se sobrepõem
            for (a in slots) for (b in slots) if (a !== b) {
                val dx = (a.cx - b.cx) / a.rx; val dy = (a.cy - b.cy) / a.ry
                assertTrue("hw=$hw", dx * dx + dy * dy > 4f)
            }
        }
    }

    // ---------------------------------------------------------------- arrastar firme

    @Test
    fun dragSurvivesTheCameraLosingTheHandForAMoment() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); feed(e, 150, closed = true)
        feed(e, 300, toY = 0.38f, closed = true)
        repeat(4) { e.onHands(emptyList(), 1f, t); t += 33 }   // ~130ms sem ver a mão
        feed(e, 300, ty = 0.38f, toY = 0.3f, closed = true)
        feed(e, 300, ty = 0.3f)
        assertEquals(listOf("dragStart", "dragMove", "dragEnd"), o.log)
    }

    @Test
    fun oneFrameStraightBlipDoesNotDropTheDrag() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); feed(e, 150, closed = true)
        feed(e, 300, toY = 0.38f, closed = true)
        feed(e, 33, ty = 0.38f)                                 // 1 quadro "aberto" (tremida da leitura)
        feed(e, 300, ty = 0.38f, toY = 0.3f, closed = true)
        feed(e, 300, ty = 0.3f)
        assertEquals(listOf("dragStart", "dragMove", "dragEnd"), o.log)
    }

    @Test
    fun dragGoesFurtherThanTheHand() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); feed(e, 150, closed = true)
        feed(e, 500, toY = 0.33f, closed = true)               // mão sobe 0.12 da câmera = 0.2 da tela
        feed(e, 200, ty = 0.33f, closed = true)
        assertTrue("arrastou ${0.5f - o.dragAt[1]}", 0.5f - o.dragAt[1] > 0.25f) // mão andou 0.2
    }

    // ---------------------------------------------------------------- toque com o dedo

    @Test
    fun slowlyTiltingTheFingerIsNotATouch() {
        val o = Fake(); val e = engine(o)
        feed(e, 600)
        feed(e, 1500, bend = 0f, toBend = 1f)       // dobra devagar (girar a mão)
        feed(e, 1500, bend = 1f, toBend = 0f)
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun bendingDoesNotMoveTheCursor() {
        val o = Fake(); val e = engine(o)
        feed(e, 800, 0.62f, 0.3f)
        val x = o.last[0]; val y = o.last[1]
        feed(e, 300, 0.62f, 0.3f, closed = true)
        assertTrue("${o.last.toList()} vs $x,$y", abs(o.last[0] - x) < 0.015f && abs(o.last[1] - y) < 0.015f)
    }

    @Test
    fun closingIntoAFistIsNotATap() {
        val o = Fake(); val e = engine(o)
        feed(e, 600); feed(e, 600, closed = true, indexUp = false); feed(e, 600)
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun pinchModeStillWorks() {
        val o = Fake()
        val e = GestureEngine(o, EngineConfig(reach = 2f / 3f, screenHW = 2f, pinchMode = true)) {}
        feed(e, 600)
        val p = hand(0.5f, 0.45f)
        // polegar na ponta do indicador
        p[8] = p[16] - 0.002f; p[9] = p[17] + 0.002f
        repeat(5) { e.onHand(p, 1f, t); t += 33 }
        feed(e, 400)
        assertEquals(listOf("tap"), o.log)
    }

    // ---------------------------------------------------------------- toque "de verdade" (celular)

    @Test
    fun nativeQuickBendIsATap() {
        val o = Fake(native = true); val e = engine(o)
        feed(e, 600); feed(e, 200, closed = true); feed(e, 400)
        assertTrue(o.log.toString(), o.log == listOf("down", "up") || o.log == listOf("tap"))
    }

    @Test
    fun nativeHoldingStillWithShakyHandNeverMoves() {
        val o = Fake(native = true); val e = engine(o)
        val rnd = java.util.Random(3)
        feed(e, 600)
        repeat(40) {                                   // ~1,3 s dobrado, mão tremendo
            val p = hand(0.5f, 0.45f, closed = true)
            for (i in p.indices) p[i] += (rnd.nextGaussian() * 0.002).toFloat()
            e.onHand(p, 1f, t, world(1f)); t += 33
        }
        feed(e, 400)
        assertEquals("o Android vê um dedo parado = toque longo", listOf("down", "up"), o.log)
    }

    @Test
    fun nativeHoldThenMoveIsLongPressThenDrag() {
        val o = Fake(native = true); val e = engine(o)
        feed(e, 600); feed(e, 900, closed = true)          // segura (toque longo do Android)
        feed(e, 500, toY = 0.35f, closed = true)           // depois arrasta (ex.: mover um ícone)
        feed(e, 400, ty = 0.35f)
        assertEquals(listOf("down", "move", "up"), o.log)
    }

    @Test
    fun nativeDragStartsExactlyWhereTheFingerTouched() {
        val o = object : Output by Fake(native = true) {
            val moves = ArrayList<FloatArray>()
            var down: FloatArray? = null
            override val nativeTouch get() = true
            override fun touchDown(x: Float, y: Float) { down = floatArrayOf(x, y) }
            override fun touchMove(x: Float, y: Float) { moves.add(floatArrayOf(x, y)) }
            override fun touchUp(x: Float, y: Float) {}
        }
        val e = engine(o)
        feed(e, 600); feed(e, 200, closed = true)
        feed(e, 500, toY = 0.3f, closed = true); feed(e, 300, ty = 0.3f)
        val first = o.moves.first(); val d = o.down!!
        assertTrue("sem pulo: ${first.toList()} vs ${d.toList()}", abs(first[0] - d[0]) < 0.02f && abs(first[1] - d[1]) < 0.03f)
        assertTrue("arrastou para cima", o.moves.last()[1] < d[1] - 0.2f)
    }

    // ---------------------------------------------------------------- dobra real (3D)

    @Test
    fun loweringOrTiltingTheHandIsNotATouch() {
        // na imagem o dedo encolhe (mão abaixando/inclinando), mas em 3D ele continua ESTICADO
        val o = Fake(native = true); val e = engine(o)
        val start = t
        while (t - start < 3000) {
            val k = ((t - start) % 1000) / 1000f
            val squash = if (k < 0.5f) k * 2 else (1 - k) * 2   // vai e volta
            e.onHand(hand(0.5f, 0.45f, bend = squash), 1f, t, world(0.05f)); t += 33
        }
        assertTrue(o.log.toString(), o.log.isEmpty())
    }

    @Test
    fun afterDraggingItReleasesEvenWithTheHandLowered() {
        val o = Fake(native = true); val e = engine(o)
        feed(e, 600); feed(e, 150, closed = true)
        feed(e, 500, toY = 0.3f, closed = true)
        // estica o dedo, mas a mão está abaixada: na imagem o dedo ainda parece curto
        repeat(10) { e.onHand(hand(0.5f, 0.3f, bend = 0.9f), 1f, t, world(0f)); t += 33 }
        assertEquals("soltou sozinho", "up", o.log.last())
        val n = o.log.size
        repeat(30) { e.onHand(hand(0.5f, 0.3f, bend = 0.9f), 1f, t, world(0f)); t += 33 }
        assertEquals("não toca de novo sozinho", n, o.log.size)
    }

    @Test
    fun noEndlessTappingWithShakyCamera() {
        val rnd = java.util.Random(11)
        val o = Fake(native = true); val e = engine(o)
        repeat(450) {                                   // 15 s apontando, imagem e 3D tremendo
            val p = hand(0.5f, 0.45f)
            for (i in p.indices) p[i] += (rnd.nextGaussian() * 0.003).toFloat()
            val w = world((rnd.nextGaussian() * 0.12).toFloat().coerceIn(0f, 0.35f))
            e.onHand(p, 1f, t, w); t += 33
        }
        assertTrue(o.log.toString(), o.log.isEmpty())
    }
}
