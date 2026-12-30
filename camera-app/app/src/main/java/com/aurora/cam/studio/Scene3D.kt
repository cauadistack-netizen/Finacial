package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import com.aurora.cam.beauty.PortraitEngine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Foto 3D (parallax): pessoa recortada pela IA, fundo reconstruído atrás dela e uma
 * pseudo-profundidade. Uma "câmera virtual" se mexe e cada ponto anda conforme a
 * profundidade (perto anda mais), deformando as camadas por malha (drawBitmapMesh).
 */
class Scene3D(val photo: Bitmap, person: ((Float, Float) -> Float)?, private val hint: BgRecover.Result? = null) {
    companion object {
        /** Uma thread só para os cálculos "sem buracos" (fora da thread da tela). */
        private val SAFE_EXEC = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "aurora-3d-safe").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
        /** Testes: pinta o buraco do fundo com uma cor (para medir se ele aparece no movimento). */
        var debugHoleColor: Int? = null
    }

    /** Quanto do fundo escondido veio de quadros reais (0..1); o resto é preenchido pela IA. */
    var realBg = 0f; private set
    val w = photo.width
    val h = photo.height
    /** Máscara da pessoa (0..1) numa grade de trabalho. */
    val mw: Int
    val mh: Int
    val mask: FloatArray
    val personLayer: Bitmap?
    val plate: Bitmap
    /** Centro e tamanho da pessoa (normalizados). */
    var pcx = 0.5f; var pcy = 0.55f; var pw = 0.4f; var ph = 0.6f
    /** Caixa da pessoa (normalizada). */
    var px0 = 0.3f; var px1 = 0.7f; var py0 = 0.25f; var py1 = 0.85f
    /**
     * "Sem buracos": a camada da pessoa fica um pouco maior que o buraco que ela deixa no fundo,
     * e o movimento é limitado para nunca passar dessa folga (chega no limite e volta).
     */
    var personScale = 1f

    init {
        val s = min(1f, 360f / max(w, h))
        mw = max(8, (w * s).toInt()); mh = max(8, (h * s).toInt())
        val small = Bitmap.createScaledBitmap(photo, mw, mh, true)
        val px = IntArray(mw * mh); small.getPixels(px, 0, mw, 0, 0, mw, mh); if (small !== photo) small.recycle()
        if (person != null) {
            val g = FloatArray(mw * mh) { i -> val p = px[i]; (((p shr 16) and 255) * 0.299f + ((p shr 8) and 255) * 0.587f + (p and 255) * 0.114f) / 255f }
            val m0 = FloatArray(mw * mh) { i -> person((i % mw + 0.5f) / mw, (i / mw + 0.5f) / mh) }
            val mg = PortraitEngine.guided(g, m0, mw, mh, max(2, mw / 90), 1e-3f)
            // mais "decidida": mão/braço com confiança média (0,5-0,7) ficam sólidos, não meio transparentes
            mask = FloatArray(mw * mh) { ((mg[it].coerceIn(0f, 1f) - 0.42f) * 2.6f + 0.5f).coerceIn(0f, 1f) }
        } else mask = FloatArray(mw * mh)
        // caixa da pessoa
        var sx = 0f; var sy = 0f; var sm = 0f; var x0 = 1f; var x1 = 0f; var y0 = 1f; var y1 = 0f
        for (i in mask.indices) if (mask[i] > 0.5f) {
            val x = (i % mw + 0.5f) / mw; val y = (i / mw + 0.5f) / mh
            sx += x; sy += y; sm += 1f; x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
        }
        // Sem fundo observável, não inventa uma silhueta nem tenta preencher a imagem inteira.
        val hasPerson = sm > mask.size * 0.01f && sm < mask.size * 0.98f
        if (hasPerson) { pcx = sx / sm; pcy = sy / sm; pw = x1 - x0; ph = y1 - y0; px0 = x0; px1 = x1; py0 = y0; py1 = y1 }

        // recorte fino na resolução da foto (borda segue o contorno real, sem halo do fundo)
        personLayer = if (!hasPerson) null else try { Matte.cut(photo, mask, mw, mh) } catch (_: Throwable) { cutout() }
        plate = if (!hasPerson) photo else inpaint()
    }

    fun maskAt(x: Float, y: Float): Float {
        val ix = (x * mw).toInt().coerceIn(0, mw - 1); val iy = (y * mh).toInt().coerceIn(0, mh - 1)
        return mask[iy * mw + ix]
    }

    /** Camada da pessoa: a foto com alfa = máscara (interpolada, borda suave). */
    private fun cutout(): Bitmap {
        val out = photo.copy(Bitmap.Config.ARGB_8888, true)
        val row = IntArray(w)
        for (y in 0 until h) {
            out.getPixels(row, 0, w, 0, y, w, 1)
            val fy = ((y + 0.5f) * mh / h - 0.5f).coerceIn(0f, mh - 1f); val iy = fy.toInt(); val iy1 = min(iy + 1, mh - 1); val ay = fy - iy
            for (x in 0 until w) {
                val fx = ((x + 0.5f) * mw / w - 0.5f).coerceIn(0f, mw - 1f); val ix = fx.toInt(); val ix1 = min(ix + 1, mw - 1); val ax = fx - ix
                val m = (mask[iy * mw + ix] * (1 - ax) + mask[iy * mw + ix1] * ax) * (1 - ay) + (mask[iy1 * mw + ix] * (1 - ax) + mask[iy1 * mw + ix1] * ax) * ay
                val e = ((m - 0.3f) / 0.4f).coerceIn(0f, 1f)
                val a = (e * e * (3 - 2 * e) * 255f).toInt().coerceIn(0, 255)
                row[x] = (a shl 24) or (row[x] and 0xFFFFFF)
            }
            out.setPixels(row, 0, w, 0, y, w, 1)
        }
        out.setHasAlpha(true)
        return out
    }

    /**
     * Fundo sem a pessoa: buraco (pessoa dilatada) preenchido por PatchMatch (textura real do
     * cenário). Só aparece nas frestas que o parallax abre.
     */
    private fun inpaint(): Bitmap {
        val s = if (hint == null) min(1f, 720f / max(w, h)) else 720f / max(w, h)
        val pw0 = max(16, (w * s).toInt()); val ph0 = max(16, (h * s).toInt())
        val small = Bitmap.createScaledBitmap(photo, pw0, ph0, true)
        val px = IntArray(pw0 * ph0); small.getPixels(px, 0, pw0, 0, 0, pw0, ph0); if (small !== photo) small.recycle()
        // buraco = pessoa dilatada (~2,5% da largura)
        val hole = FloatArray(pw0 * ph0) { i -> maskAt((i % pw0 + 0.5f) / pw0, (i / pw0 + 0.5f) / ph0) }
        // buraco = pessoa bem dilatada: a beirada do cabelo/sombra do corpo não pode ficar no fundo
        // (virava um "fantasma" escuro quando a câmera 3D se mexia)
        val dil = (pw0 * 0.045f).toInt().coerceAtLeast(3)
        val hd = PortraitEngine.box(hole, pw0, ph0, dil)
        val known = FloatArray(pw0 * ph0) { if (hd[it] > 0.04f) 0f else 1f }
        // fundo de verdade (da tremedeira/Live/vídeo): entra antes do preenchimento por IA
        hint?.let { hn ->
            if (hn.w == pw0 && hn.h == ph0) {
                var need = 0; var got = 0
                for (i in known.indices) if (known[i] < 0.5f) { need++; if (hn.known[i] >= 0.5f) { px[i] = hn.px[i]; known[i] = 1f; got++ } }
                realBg = if (need == 0) 0f else got.toFloat() / need
            }
        }
        // preenchimento sensível ao conteúdo (PatchMatch): textura real do cenário atrás da pessoa
        val outPx = debugHoleColor?.let { col -> IntArray(px.size) { if (known[it] < 0.5f) col else px[it] } } ?: Inpaint.fill(px, pw0, ph0, BooleanArray(pw0 * ph0) { known[it] < 0.5f })
        val fill = Bitmap.createBitmap(outPx, pw0, ph0, Bitmap.Config.ARGB_8888)
        // compõe: foto original onde é conhecido, preenchimento SÓ onde era a pessoa (+ faixa fina de ~1%
        // para o cabelo/sombra da borda). Antes a faixa larga do buraco (4,5%) também virava preenchimento
        // e aparecia como um borrão em volta de você mesmo parado.
        val tight = PortraitEngine.box(hole, pw0, ph0, (pw0 * 0.012f).toInt().coerceAtLeast(2))
        for (i in hd.indices) hd[i] = tight[i]
        val big = Bitmap.createScaledBitmap(fill, w, h, true); if (big !== fill) fill.recycle()
        val out = photo.copy(Bitmap.Config.ARGB_8888, true)
        val ro = IntArray(w); val rb = IntArray(w)
        for (y in 0 until h) {
            out.getPixels(ro, 0, w, 0, y, w, 1); big.getPixels(rb, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val hv = hd[((y + 0.5f) * ph0 / h).toInt().coerceIn(0, ph0 - 1) * pw0 + ((x + 0.5f) * pw0 / w).toInt().coerceIn(0, pw0 - 1)]
                val k = ((hv - 0.02f) / 0.1f).coerceIn(0f, 1f)
                if (k <= 0f) continue
                val a = ro[x]; val c = rb[x]
                fun mix(sh: Int) = (((a shr sh) and 255) * (1 - k) + ((c shr sh) and 255) * k).toInt()
                ro[x] = (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
            }
            out.setPixels(ro, 0, w, 0, y, w, 1)
        }
        if (big !== photo && !big.isRecycled) big.recycle()
        return out
    }

    // ------------------------------------------------------------------ profundidade e câmera

    /** Profundidade 0 (perto) .. 1 (longe) num ponto normalizado. */
    fun depthBg(x: Float, y: Float): Float {
        // fundo: chão (embaixo) mais perto, topo mais longe; perto da pessoa um pouco mais perto
        val base = 0.95f - 0.35f * y.coerceIn(0f, 1f)
        val dx = (x - pcx) / max(pw, 0.1f); val dy = (y - pcy) / max(ph, 0.1f)
        val near = exp(-(dx * dx + dy * dy) * 1.2f)
        return (base - 0.15f * near).coerceIn(0.45f, 1f)
    }

    fun depthPerson(x: Float, y: Float): Float {
        // "domo": centro do corpo/rosto mais perto que as bordas
        val dx = (x - pcx) / max(pw * 0.6f, 0.05f); val dy = (y - (pcy - ph * 0.15f)) / max(ph * 0.7f, 0.05f)
        return (0.18f + 0.12f * min(1f, dx * dx + dy * dy)).coerceIn(0.1f, 0.35f)
    }

    /** Câmera virtual no tempo t (0..1 do ciclo): deslocamento (fração da largura) e zoom. */
    class Cam(val dx: Float, val dy: Float, val zoom: Float, val dolly: Float)

    enum class Motion(val label: String) {
        ORBIT("Órbita"), ZOOM("Zoom 3D"), SWING("Vai e vem"), ZIGZAG("Zigue-zague"), FIGURE8("Oito"), SPIRAL("Espiral"),
        PENDULUM("Pêndulo"), BOUNCE("Quicar"), WAVE("Onda"), KENBURNS("Cinema (Ken Burns)"), DOLLYOUT("Afastar"), POP("Pulso"),
        SHAKE("Câmera na mão"), TILT("Sobe e desce"), DRIFT("Deriva"), BREATHE("Respirar"), VERTIGO("Vertigo"), RISE("Subida")
    }

    fun cam(motion: Motion, u: Float, amount: Float): Cam {
        val a = 2 * PI.toFloat() * u
        val k = 0.03f * amount
        return when (motion) {
            Motion.ORBIT -> Cam(k * cos(a), k * 0.6f * sin(a), 0.04f * amount, 0f)
            Motion.ZOOM -> { val e = 0.5f - 0.5f * cos(a); Cam(k * 0.3f * sin(a), -k * 0.2f * e, 0.12f * amount * e, 0f) }
            Motion.SWING -> Cam(k * 1.3f * sin(a), 0f, 0.03f * amount, 0f)
            Motion.BREATHE -> Cam(k * 0.4f * sin(a), k * 0.3f * sin(2 * a), 0.05f * amount * (0.5f - 0.5f * cos(a)), 0f)
            Motion.VERTIGO -> { val e = 0.5f - 0.5f * cos(a); Cam(0f, 0f, 0f, 0.35f * amount * e) }
            Motion.RISE -> { val e = 0.5f - 0.5f * cos(a); Cam(0f, k * 1.2f * (e - 0.5f), 0.06f * amount * e, 0f) }
            Motion.ZIGZAG -> {
                // zigue-zague: diagonais retas com viradas suaves
                fun tri(x: Float) = 1f - 4f * kotlin.math.abs(((x % 1f) + 1f) % 1f - 0.5f)
                val zx = tri(u * 3f); val zy = tri(u * 1.5f + 0.25f)
                Cam(k * 1.2f * zx, k * 0.8f * zy, 0.04f * amount, 0f)
            }
            Motion.FIGURE8 -> Cam(k * 1.1f * sin(a), k * 0.7f * sin(2 * a), 0.04f * amount, 0f)
            Motion.SPIRAL -> { val rr = 0.5f - 0.5f * cos(a); Cam(k * 1.2f * rr * cos(3 * a), k * 0.9f * rr * sin(3 * a), 0.1f * amount * rr, 0f) }
            Motion.PENDULUM -> { val sw = sin(a); Cam(k * 1.3f * sw, k * 0.4f * (sw * sw), 0.03f * amount, 0f) }
            Motion.BOUNCE -> { val b = kotlin.math.abs(sin(a * 2f)); Cam(0f, -k * 1.1f * b + k * 0.5f, 0.03f * amount + 0.03f * amount * (1f - b), 0f) }
            Motion.WAVE -> Cam(k * 1.2f * sin(a), k * 0.5f * sin(a * 3f), 0.04f * amount, 0f)
            Motion.KENBURNS -> { val e = u; Cam(k * (1.4f * e - 0.7f), k * (0.4f - 0.8f * e), 0.04f * amount + 0.12f * amount * e, 0f) }
            Motion.DOLLYOUT -> { val e = 0.5f - 0.5f * cos(a); Cam(0f, 0f, 0.14f * amount * (1f - e), 0f) }
            Motion.POP -> { val ph = (u * 4f) % 1f; val p = kotlin.math.exp(-ph * 6f); Cam(k * 0.3f * sin(a), 0f, 0.03f * amount + 0.1f * amount * p, 0f) }
            Motion.SHAKE -> Cam(k * 0.5f * (sin(a * 7f) * 0.6f + sin(a * 13f) * 0.4f), k * 0.4f * (sin(a * 9f + 1f) * 0.6f + sin(a * 17f) * 0.4f), 0.05f * amount, 0f)
            Motion.TILT -> Cam(0f, k * 1.2f * sin(a), 0.04f * amount, 0f)
            Motion.DRIFT -> { val e = 0.5f - 0.5f * cos(a); Cam(k * (e - 0.5f) * 1.6f, k * (e - 0.5f) * 1.0f, 0.06f * amount, 0f) }
        }
    }

    private val safeCache = java.util.concurrent.ConcurrentHashMap<String, FloatArray>()
    private val latestSafe = java.util.concurrent.atomic.AtomicReference<Pair<Motion, Float>?>(null)
    private val safeWorker = java.util.concurrent.atomic.AtomicBoolean(false)
    private val lastSafe = java.util.concurrent.ConcurrentHashMap<Motion, FloatArray>()
    /** Chamado fora da thread de UI quando um cálculo estiver pronto. */
    @Volatile var onSafeReady: (() -> Unit)? = null

    /** Descarta pedidos pendentes de uma cena substituída. */
    fun cancelPendingSafety() { latestSafe.set(null); onSafeReady = null }

    // Arredonda para baixo: nunca ultrapassa a amplitude solicitada pelo usuário.
    private fun q(a: Float): Float = if (a.isFinite()) kotlin.math.floor(a.coerceIn(0f, 3f) * 20f) / 20f else 0f

    /** Só mantém o pedido mais recente enquanto o usuário desliza o controle. */
    private fun scheduleSafe() {
        if (!safeWorker.compareAndSet(false, true)) return
        SAFE_EXEC.execute {
            try {
                while (true) {
                    val (m, a) = latestSafe.getAndSet(null) ?: break
                    val key = "$m/$a"
                    val result = safeCache[key] ?: try { compute(m, a) } catch (_: Exception) { floatArrayOf(1f, 0f) }
                    safeCache[key] = result
                    lastSafe[m] = result
                    onSafeReady?.invoke()
                }
            } finally {
                safeWorker.set(false)
                if (latestSafe.get() != null) scheduleSafe()
            }
        }
    }

    /** Prévia não bloqueia e nunca usa uma aproximação não verificada. */
    fun safeAsync(motion: Motion, amount: Float): FloatArray {
        val a = q(amount)
        if (a == 0f || personLayer == null) return floatArrayOf(1f, a)
        val key = "$motion/$a"
        safeCache[key]?.let { lastSafe[motion] = it; return it }
        latestSafe.set(motion to a)
        scheduleSafe()
        return lastSafe[motion]?.takeIf { it[1] <= a } ?: floatArrayOf(1f, 0f)
    }

    /** Exportação usa o mesmo resultado confirmado da prévia. */
    fun safe(motion: Motion, amount: Float): FloatArray {
        val a = q(amount)
        if (a == 0f || personLayer == null) return floatArrayOf(1f, a)
        return safeCache.getOrPut("$motion/$a") { compute(motion, a) }.also { lastSafe[motion] = it }
    }

    /**
     * Quanto a pessoa precisa crescer para cobrir o buraco durante TODO o movimento, e a força de
     * movimento possível com no máx. 12% de aumento. Devolve [escala, força]. Busca binária (rápida).
     */
    private fun compute(motion: Motion, amount: Float): FloatArray {
        if (personLayer == null) return floatArrayOf(1f, amount)
        // simulação pequena: onde o buraco do fundo aparece descoberto na tela?
        val gw = max(8, (84f * w / max(w, h)).toInt()); val gh = max(8, (84f * h / max(w, h)).toInt())
        val solid = BooleanArray(gw * gh) { maskAt((it % gw + 0.5f) / gw, (it / gw + 0.5f) / gh) > 0.85f }
        val person = BooleanArray(gw * gh) { maskAt((it % gw + 0.5f) / gw, (it / gw + 0.5f) / gh) > 0.5f }
        val rr = 1
        val hole = BooleanArray(gw * gh) { i -> val x = i % gw; val y = i / gw; var any = false
            for (dy in -rr..rr) for (dx in -rr..rr) { val xx = x + dx; val yy = y + dy; if (xx in 0 until gw && yy in 0 until gh && person[yy * gw + xx]) any = true }; any }
        // pontos pré-calculados (só onde interessa)
        val pSrc = ArrayList<FloatArray>()
        for (j in 0 until gh * 2) for (i2 in 0 until gw * 2) if (solid[(j / 2) * gw + i2 / 2]) {
            val x = (i2 + 0.5f) / (gw * 2); val y = (j + 0.5f) / (gh * 2); pSrc += floatArrayOf(x, y, depthPerson(x, y)) }
        val hSrc0 = ArrayList<FloatArray>()
        for (i in 0 until gw * gh) if (hole[i]) { val x = (i % gw + 0.5f) / gw; val y = (i / gw + 0.5f) / gh; hSrc0 += floatArrayOf(x, y, depthBg(x, y)) }
        val hSrc = hSrc0
        val ax = pcx; val ay = pcy
        val cov = BooleanArray(gw * gh)
        val exposed = BooleanArray(gw * gh)
        var restMask: BooleanArray? = null
        /** Células da TELA onde o buraco aparece (descontando as que já aparecem com a foto parada). */
        fun visibleAt(c: Cam, S: Float): Int {
                java.util.Arrays.fill(cov, false); java.util.Arrays.fill(exposed, false)
                val pd = depthPerson(ax, ay)
                val pax = projectAxis(ax, pd, c.dx, c); val pay = projectAxis(ay, pd, c.dy, c)
                for (p0 in pSrc) {
                    val x = projectAxis(p0[0], p0[2], c.dx, c); val y = projectAxis(p0[1], p0[2], c.dy, c)
                    val cx = kotlin.math.floor((pax + (x - pax) * S) * gw).toInt(); val cy = kotlin.math.floor((pay + (y - pay) * S) * gh).toInt()
                    if (cx in 0 until gw && cy in 0 until gh) cov[cy * gw + cx] = true
                }
                var n = 0
                val rm = restMask
                for (h0 in hSrc) {
                    val x = projectAxis(h0[0], h0[2], c.dx, c); val y = projectAxis(h0[1], h0[2], c.dy, c)
                    val cx = kotlin.math.floor(x * gw).toInt(); val cy = kotlin.math.floor(y * gh).toInt()
                    if (cx in 0 until gw && cy in 0 until gh && !cov[cy * gw + cx]) { val i = cy * gw + cx
                        if (!exposed[i]) { exposed[i] = true; if (rm == null || !rm[i]) n++ } }
                }
                return n
        }
        /** Pior quadro do movimento: quantas células novas do buraco ficam descobertas. */
        fun visible(a: Float, S: Float): Int { var worst = 0; for (k in 0..32) worst = max(worst, visibleAt(cam(motion, k / 32f, a), S)); return worst }
        // a faixa fina em volta do contorno já aparece com a foto PARADA (é de propósito): conta só o que
        // o movimento descobre A MAIS que isso; tolerância ~0,3% da tela
        visibleAt(Cam(0f, 0f, 0f, 0f), 1f); restMask = exposed.copyOf()
        val tol = gw * gh * 3 / 1000
        val sizes = floatArrayOf(1f, 1.03f, 1.06f, 1.09f, 1.12f)
        fun best(a: Float): Pair<Float, Int> { var bs = 1f; var bn = Int.MAX_VALUE; for (S in sizes) { val n = visible(a, S); if (n <= tol) return S to n; if (n < bn) { bn = n; bs = S } }; return bs to bn }
        val (s0, n0) = best(amount)
        if (n0 <= tol) return floatArrayOf(s0, amount)
        // O limite inferior precisa ser realmente seguro. Não havia garantia de que 60%
        // (ou 20% no Vertigo) já não abria o buraco. Guardamos apenas candidatos verificados.
        var lo = 0f; var hi = amount; var bestScale = 1f
        repeat(6) {
            val m = (lo + hi) / 2f
            val (sc, n) = best(m)
            if (n <= tol) { lo = m; bestScale = sc } else hi = m
        }
        return floatArrayOf(bestScale, lo)
    }

    /** Projeta um ponto normalizado, sem alocação por vértice no rasterizador. */
    private fun projectAxis(v: Float, d: Float, delta: Float, c: Cam): Float {
        val m = 1f - d
        val sc = 1f + c.zoom * m + c.dolly * (d - 0.2f).coerceAtLeast(0f)
        return 0.5f + (v - 0.5f) * sc + delta * m
    }
    fun project(x: Float, y: Float, d: Float, c: Cam): FloatArray =
        floatArrayOf(projectAxis(x, d, c.dx, c), projectAxis(y, d, c.dy, c))

    private val GX = 32
    private val GY = 40
    private val verts = FloatArray((GX + 1) * (GY + 1) * 2)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** Desenha uma camada com a malha deformada pela profundidade. Saída em [ow, oh] com sobra [over]. */
    /** Desenha outra camada (ex.: a mão/braço que sai da moldura) com o mesmo movimento 3D da pessoa. */
    fun drawLikePerson(cv: Canvas, bmp: Bitmap, ow: Float, oh: Float, c: Cam, amount: Float, p: Paint? = null) =
        drawLayer(cv, bmp, ow, oh, overscan(amount), c, ::depthPerson, p ?: paint, personScale)

    @Synchronized private fun drawLayer(cv: Canvas, bmp: Bitmap, ow: Float, oh: Float, over: Float, c: Cam, depth: (Float, Float) -> Float, p: Paint = paint, grow: Float = 1f) {
        var k = 0
        for (j in 0..GY) for (i in 0..GX) {
            val x = i.toFloat() / GX; val y = j.toFloat() / GY
            val d = depth(x, y)
            // escala para a saída com uma pequena sobra (zoom) para não aparecer borda
            verts[k++] = ((projectAxis(x, d, c.dx, c) - 0.5f) * over + 0.5f) * ow
            verts[k++] = ((projectAxis(y, d, c.dy, c) - 0.5f) * over + 0.5f) * oh
        }
        cv.save()
        if (grow != 1f) {
            // cresce a partir da base (se o corpo sai pela borda de baixo) ou do centro
            val ax = pcx; val ay = pcy
            val pa = project(ax, ay, depth(ax, ay), c)
            cv.scale(grow, grow, ((pa[0] - 0.5f) * over + 0.5f) * ow, ((pa[1] - 0.5f) * over + 0.5f) * oh)
        }
        cv.drawBitmapMesh(bmp, GX, GY, verts, 0, null, 0, p)
        cv.restore()
    }

    /** Sobra de zoom para que as bordas nunca apareçam com o movimento. */
    fun overscan(amount: Float) = 1f + 0.13f * amount.coerceAtLeast(0f)

    fun drawBg(cv: Canvas, ow: Float, oh: Float, c: Cam, amount: Float) = drawLayer(cv, plate, ow, oh, overscan(amount), c, ::depthBg)
    fun drawPerson(cv: Canvas, ow: Float, oh: Float, c: Cam, amount: Float, p: Paint? = null) {
        personLayer?.let { drawLayer(cv, it, ow, oh, overscan(amount), c, ::depthPerson, p ?: paint, personScale) }
    }
    fun toScreen(x: Float, y: Float, d: Float, c: Cam, amount: Float, ow: Float, oh: Float): FloatArray {
        val p = project(x, y, d, c); val o = overscan(amount)
        return floatArrayOf(((p[0] - 0.5f) * o + 0.5f) * ow, ((p[1] - 0.5f) * o + 0.5f) * oh)
    }

    @Suppress("unused") private fun dist(a: Float, b: Float) = sqrt(a * a + b * b) + abs(0f)
}
