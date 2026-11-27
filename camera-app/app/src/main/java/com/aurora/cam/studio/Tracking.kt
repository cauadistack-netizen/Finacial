package com.aurora.cam.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Rastreio no vídeo: em cada quadro a IA acha suas mãos (21 pontos cada), o rosto e as partes
 * (cabelo, roupa, mãos…). Com isso:
 *  - figurinhas/texto ficam presos ao rosto ou à mão;
 *  - você PEGA um texto com a pinça (polegar + indicador), arrasta, SOLTA e ele é jogado com física;
 *    com as duas mãos em pinça, afastar as mãos aumenta o texto;
 *  - a mão (ou outra parte) sai da moldura do feed em cada quadro.
 */
class Track(val fps: Float, val frames: Array<Parts.Analysis?>) {
    val n get() = frames.size

    fun index(srcT: Float): Int { var i = floor(srcT * fps).toInt() % n; if (i < 0) i += n; return i }
    fun at(srcT: Float) = frames[index(srcT)]

    /** Partes que aparecem em pelo menos 10% dos quadros. */
    val kinds: List<Parts.Kind> by lazy {
        val cnt = HashMap<Parts.Kind, Int>()
        for ((i, a) in frames.withIndex()) if (a != null && i % 3 == 0) {
            val seen = HashSet<Parts.Kind>()
            for (v in a.cat) when (v.toInt()) { 0 -> seen += Parts.Kind.BACKGROUND; 1 -> seen += Parts.Kind.HAIR; 3 -> seen += Parts.Kind.FACE; 4 -> seen += Parts.Kind.CLOTHES; 5 -> seen += Parts.Kind.ACCESSORIES }
            if (a.hands.isNotEmpty()) seen += Parts.Kind.HANDS
            seen += Parts.Kind.PERSON
            for (k in seen) cnt[k] = (cnt[k] ?: 0) + 1
        }
        val need = max(1, frames.size / 3 / 10)
        Parts.Kind.entries.filter { (cnt[it] ?: 0) >= need }
    }

    // ---- rosto (suavizado entre quadros vizinhos)
    private val faces: Array<RectF?> by lazy {
        Array(n) { i ->
            var l = 0f; var t = 0f; var r = 0f; var b = 0f; var c = 0
            val rr = min(2, min(i, n - 1 - i))   // janela simétrica: sem atraso nas pontas
            for (k in i - rr..i + rr) frames[k]?.face?.let { l += it.left; t += it.top; r += it.right; b += it.bottom; c++ }
            if (c == 0) null else RectF(l / c, t / c, r / c, b / c)
        }
    }
    fun face(srcT: Float): RectF? = faces[index(srcT)] ?: faces.firstOrNull { it != null }

    /** Mão k no quadro i: [cx, cy, tamanho, pinça?, px, py] (normalizado, tamanho pela largura). */
    fun hand(i: Int, k: Int, aspect: Float): FloatArray? {
        val h = frames[i]?.hands?.getOrNull(k) ?: return null
        val size = hypot((h[0] - h[18]) * aspect, h[1] - h[19]).coerceAtLeast(1e-3f)
        val pinch = hypot((h[8] - h[16]) * aspect, h[9] - h[17]) / size
        return floatArrayOf(h[18], h[19], size, if (pinch < 0.32f) 1f else 0f, (h[8] + h[16]) / 2, (h[9] + h[17]) / 2)
    }

    // ---- máscaras por quadro (para "sem filtro" e "sai do quadro")
    private val maskCache = LinkedHashMap<String, Bitmap?>(16, 0.75f, true)
    /** [card] (normalizada): o que sai da moldura leva junto o braço/corpo de fora ligado a ele. */
    @Synchronized fun mask(srcT: Float, kinds: Set<Parts.Kind>, card: RectF? = null, side: Int = 3): Bitmap? {
        if (kinds.isEmpty()) return null
        val i = index(srcT)
        val key = "$i/${kinds.sorted()}/$card"
        if (maskCache.containsKey(key)) return maskCache[key]
        val a = frames[i]
        val m = a?.let { an -> val parts = Parts.split(an)
            Parts.union(parts.filterKeys { it in kinds }.values)?.let { sel ->
                Parts.maskBitmap(if (card != null) Parts.connectOutside(sel, parts[Parts.Kind.PERSON], an.w, an.h, card, side) else sel, an.w, an.h) } }
        maskCache[key] = m
        while (maskCache.size > 24) maskCache.remove(maskCache.keys.first())
        return m
    }

    /** Caixa que cobre a parte em todo o vídeo (a moldura não pula de quadro em quadro). */
    fun boxOver(kinds: Set<Parts.Kind>): RectF? {
        var box: RectF? = null
        for (i in 0 until n step max(1, n / 24)) {
            val a = frames[i] ?: continue
            val m = Parts.union(Parts.split(a, refine = false).filterKeys { it in kinds }.values) ?: continue
            val b = Parts.bounds(m, a.w, a.h) ?: continue
            box = box?.apply { union(b) } ?: RectF(b)
        }
        return box
    }

    companion object {
        /** Analisa todos os quadros (mãos no modo vídeo: o rastreio segue entre quadros). */
        fun analyze(ctx: Context, v: VideoSource, progress: (Float) -> Unit): Track {
            Parts.resetVideo()
            val out = arrayOfNulls<Parts.Analysis>(v.frames.size)
            for (i in v.frames.indices) {
                val b = v.frameAt(i / v.fps + 1e-4f)
                out[i] = Parts.analyze(ctx, b, maxSide = 384, withPose = false, timeMs = (i * 1000f / v.fps).toLong())
                progress((i + 1f) / v.frames.size)
            }
            return Track(v.fps, out)
        }
    }
}

/**
 * Interações de uma figurinha com o vídeo, calculadas quadro a quadro (o resultado é o mesmo na
 * prévia e no vídeo exportado).
 */
object Interact {
    enum class Attach(val label: String) { NONE("Solta"), FACE("🙂 Presa ao rosto"), HAND("✋ Presa à mão"), GRAB("🤏 Pegar e jogar") }

    class Path(val x: FloatArray, val y: FloatArray, val size: FloatArray, val rot: FloatArray, val held: BooleanArray)

    private const val G = 2.6f          // gravidade (alturas da tela por s²)
    private const val BOUNCE = 0.55f

    /**
     * Caminho da figurinha [s] no vídeo. [aspect] = largura/altura do vídeo.
     * FACE/HAND: segue com o deslocamento e o tamanho relativos de quando você prendeu.
     * GRAB: parada até uma pinça pegar; segue a pinça; ao soltar vai com a velocidade da mão,
     * cai, quica nas bordas e gira; duas mãos em pinça mudam o tamanho.
     */
    fun path(tr: Track, s: Placed, aspect: Float): Path {
        val n = tr.n
        val px = FloatArray(n); val py = FloatArray(n); val ps = FloatArray(n); val pr = FloatArray(n); val hd = BooleanArray(n)
        val dt = 1f / tr.fps
        when (s.attach) {
            Attach.FACE, Attach.HAND -> {
                for (i in 0 until n) {
                    val ref: FloatArray? = if (s.attach == Attach.FACE) tr.face(i / tr.fps + 1e-4f)?.let { floatArrayOf(it.centerX(), it.centerY(), it.width()) }
                        else (0 until 2).firstNotNullOfOrNull { tr.hand(i, it, aspect) }?.let { floatArrayOf(it[0], it[1], it[2] / aspect * 1.6f) }
                    if (ref == null) { px[i] = if (i > 0) px[i - 1] else s.x; py[i] = if (i > 0) py[i - 1] else s.y; ps[i] = if (i > 0) ps[i - 1] else s.size; pr[i] = s.rot; continue }
                    px[i] = ref[0] + s.relX * ref[2]; py[i] = ref[1] + s.relY * ref[2] * aspect; ps[i] = s.relSize * ref[2]; pr[i] = s.rot
                }
                // suaviza um pouco (sem tremer)
                for (arr in listOf(px, py, ps)) { val c = arr.copyOf(); for (i in 0 until n) { val rr = min(1, min(i, n - 1 - i)); var a = 0f; var k = 0; for (j in i - rr..i + rr) { a += c[j]; k++ }; arr[i] = a / k } }
            }
            Attach.GRAB -> {
                var x = s.x; var y = s.y; var vx = 0f; var vy = 0f; var size = s.size; var rot = s.rot; var spin = 0f
                var held = -1; var ox = 0f; var oy = 0f; var flying = false
                var twoD0 = 0f; var twoS0 = size
                var lastX = x; var lastY = y
                for (i in 0 until n) {
                    val hands = (0 until 2).mapNotNull { tr.hand(i, it, aspect) }
                    if (held >= 0) {
                        val h = hands.getOrNull(held)
                        if (h == null || h[3] < 0.5f) {
                            // soltou: jogado com a velocidade da mão
                            held = -1; flying = true; spin = vx * 360f
                        } else {
                            x = h[4] + ox; y = h[5] + oy
                            vx = 0.5f * vx + 0.5f * (x - lastX) / dt; vy = 0.5f * vy + 0.5f * (y - lastY) / dt
                            // segunda mão também em pinça: afastar/aproximar muda o tamanho
                            val o = hands.getOrNull(1 - held)
                            if (o != null && o[3] > 0.5f) {
                                val d = hypot((o[4] - h[4]) * aspect, o[5] - h[5])
                                if (twoD0 <= 0f) { twoD0 = d; twoS0 = size }
                                size = (twoS0 * d / twoD0).coerceIn(0.05f, 1.2f)
                            } else twoD0 = 0f
                        }
                    } else {
                        // pinça perto da figurinha pega ela
                        for ((k, h) in hands.withIndex()) if (h[3] > 0.5f && hypot((h[4] - x) * aspect, h[5] - y) < size * 0.6f + 0.05f) {
                            held = k; ox = x - h[4]; oy = y - h[5]; flying = false; vx = 0f; vy = 0f; twoD0 = 0f; break
                        }
                        if (held < 0 && flying) {
                            vy += G * dt; x += vx * dt; y += vy * dt; rot += spin * dt
                            val r = size / 2
                            if (x < r / aspect) { x = r / aspect; vx = -vx * BOUNCE; spin = -spin * 0.6f }
                            if (x > 1 - r / aspect) { x = 1 - r / aspect; vx = -vx * BOUNCE; spin = -spin * 0.6f }
                            if (y > 1 - r * 0.5f) { y = 1 - r * 0.5f; vy = -vy * BOUNCE; vx *= 0.8f; spin *= 0.7f; if (kotlin.math.abs(vy) < 0.15f) { vy = 0f } }
                            if (y < -0.3f) { y = -0.3f; vy = kotlin.math.abs(vy) * BOUNCE }
                        }
                    }
                    lastX = x; lastY = y
                    px[i] = x; py[i] = y; ps[i] = size; pr[i] = rot; hd[i] = held >= 0
                }
            }
            Attach.NONE -> for (i in 0 until n) { px[i] = s.x; py[i] = s.y; ps[i] = s.size; pr[i] = s.rot }
        }
        return Path(px, py, ps, pr, hd)
    }

    /** Prende a figurinha onde ela está agora (guarda a posição relativa ao rosto/mão do quadro atual). */
    fun bind(tr: Track, s: Placed, srcT: Float, aspect: Float) {
        val i = tr.index(srcT)
        val ref = when (s.attach) {
            Attach.FACE -> tr.face(srcT)?.let { floatArrayOf(it.centerX(), it.centerY(), it.width()) }
            Attach.HAND -> ((0 until 2).firstNotNullOfOrNull { tr.hand(i, it, aspect) }
                ?: (0 until tr.n).firstNotNullOfOrNull { j -> tr.hand(j, 0, aspect) })?.let { floatArrayOf(it[0], it[1], it[2] / aspect * 1.6f) }
            else -> null
        } ?: return
        s.relX = (s.x - ref[0]) / ref[2]; s.relY = (s.y - ref[1]) / (ref[2] * aspect); s.relSize = s.size / ref[2]
    }
}

/** Física de arremesso com o dedo (fotos e vídeos sem rastreio): a figurinha voa, cai e quica. */
object Throw {
    fun at(s: Placed, t: Float, aspect: Float): FloatArray {
        // repete a cada ciclo de 4 s: sai de onde você soltou, com a velocidade do seu dedo
        val u = t % 4f
        var x = s.x; var y = s.y; var vx = s.throwVx; var vy = s.throwVy; var rot = s.rot; val spin = vx * 300f
        val dt = 1f / 60f
        var k = 0f
        while (k < u) {
            vy += 2.6f * dt; x += vx * dt; y += vy * dt; rot += spin * dt * (if (vy == 0f) 0f else 1f)
            val r = s.size / 2
            if (x < r / aspect) { x = r / aspect; vx = -vx * 0.55f }
            if (x > 1 - r / aspect) { x = 1 - r / aspect; vx = -vx * 0.55f }
            if (y > 1 - r * 0.5f) { y = 1 - r * 0.5f; vy = if (kotlin.math.abs(vy) < 0.2f) 0f else -vy * 0.55f; vx *= 0.85f }
            k += dt
        }
        return floatArrayOf(x, y, rot)
    }
}
