package com.aurora.cam.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import com.aurora.cam.beauty.PortraitEngine
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * IA de partes: separa a foto/quadro em mãos, braços, pernas, pescoço, rosto, cabelo, roupa,
 * acessórios, pessoa e fundo.
 *  - MediaPipe Selfie Multiclass diz o que é cada pixel (cabelo, pele do corpo, pele do rosto, roupa…);
 *  - MediaPipe Hand Landmarker (21 pontos por mão) e Pose Landmarker (33 pontos) dizem de quem é cada
 *    pedaço de "pele do corpo": a mão, o braço, a perna ou o pescoço (o mais perto do esqueleto).
 * As bordas são refinadas pela própria foto (filtro guiado), então o recorte segue os dedos e o cabelo.
 */
object Parts {
    enum class Kind(val label: String) {
        HANDS("✋ Mãos"), ARMS("💪 Braços"), LEGS("🦵 Pernas"), NECK("Pescoço"), FACE("🙂 Rosto"), HAIR("💇 Cabelo"),
        CLOTHES("👕 Roupa"), ACCESSORIES("🎧 Acessórios"), PERSON("🧍 Pessoa toda"), BACKGROUND("🏙 Fundo"),
        THUMB("👍 Polegar"), INDEX("☝ Indicador"), MIDDLE("🖕 Médio"), RING("💍 Anelar"), PINKY("🤙 Mindinho"), PALM("🫲 Palma")
    }

    /**
     * O que a IA viu numa imagem (w×h): categoria por pixel (0 fundo, 1 cabelo, 2 pele do corpo,
     * 3 pele do rosto, 4 roupa, 5 acessórios), pose (33×[x,y,vis]) e mãos (21×[x,y] cada), normalizados.
     */
    class Analysis(val w: Int, val h: Int, val cat: ByteArray, val pose: FloatArray?, val hands: List<FloatArray>, val luma: FloatArray? = null,
                   /** Profundidade de cada ponto da mão (menor = mais perto da câmera). */
                   val handsZ: List<FloatArray> = emptyList()) {
        /** Caixa do rosto (normalizada) pela pele do rosto, ou null. */
        val face: RectF? by lazy {
            var x0 = w; var y0 = h; var x1 = -1; var y1 = -1; var n = 0
            for (y in 0 until h) for (x in 0 until w) if (cat[y * w + x].toInt() == 3) { n++; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
            if (n < w * h / 400) null else RectF(x0 / w.toFloat(), y0 / h.toFloat(), (x1 + 1) / w.toFloat(), (y1 + 1) / h.toFloat())
        }
    }

    private val HAND_BONES = intArrayOf(0, 1, 1, 2, 2, 3, 3, 4, 0, 5, 5, 6, 6, 7, 7, 8, 5, 9, 9, 10, 10, 11, 11, 12, 9, 13, 13, 14, 14, 15, 15, 16, 13, 17, 17, 18, 18, 19, 19, 20, 0, 17)

    private class Seg(val kind: Kind, val ax: Float, val ay: Float, val bx: Float, val by: Float, val r: Float)

    /** Esqueleto em segmentos (coordenadas em pixels da análise). */
    private fun skeleton(a: Analysis): List<Seg> {
        val out = ArrayList<Seg>()
        val W = a.w.toFloat(); val H = a.h.toFloat()
        for (hd in a.hands) {
            // raio = tamanho da mão (pulso -> base do dedo médio) para cobrir a palma e os dedos
            val size = hypot((hd[0] - hd[18]) * W, (hd[1] - hd[19]) * H)
            var i = 0
            while (i < HAND_BONES.size) {
                val p = HAND_BONES[i]; val q = HAND_BONES[i + 1]
                out += Seg(Kind.HANDS, hd[p * 2] * W, hd[p * 2 + 1] * H, hd[q * 2] * W, hd[q * 2 + 1] * H, size * 0.55f); i += 2
            }
        }
        val p = a.pose
        if (p != null) {
            fun v(i: Int) = p[i * 3 + 2] > 0.35f
            fun add(k: Kind, i: Int, j: Int, ext: Float = 1f, r: Float = 1e9f) {
                if (!v(i) || !v(j)) return
                val ax = p[i * 3] * W; val ay = p[i * 3 + 1] * H
                val bx = ax + (p[j * 3] * W - ax) * ext; val by = ay + (p[j * 3 + 1] * H - ay) * ext
                out += Seg(k, ax, ay, bx, by, r)
            }
            if (a.hands.isEmpty()) for ((w, i, t) in listOf(Triple(15, 19, 17), Triple(16, 20, 18))) {
                // sem a IA de mãos: a mão pela pose (pulso -> dedos, um pouco além)
                add(Kind.HANDS, w, i, 1.5f); add(Kind.HANDS, w, t, 1.4f)
            }
            add(Kind.ARMS, 11, 13); add(Kind.ARMS, 13, 15); add(Kind.ARMS, 12, 14); add(Kind.ARMS, 14, 16)
            add(Kind.LEGS, 23, 25); add(Kind.LEGS, 25, 27); add(Kind.LEGS, 24, 26); add(Kind.LEGS, 26, 28)
            if (v(0) && v(11) && v(12)) out += Seg(Kind.NECK, p[0] * W, p[1] * H, (p[33] + p[36]) / 2 * W, (p[34] + p[37]) / 2 * H, 1e9f)
        }
        return out
    }

    private fun segDist(s: Seg, x: Float, y: Float): Float {
        val dx = s.bx - s.ax; val dy = s.by - s.ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 < 1e-6f) 0f else (((x - s.ax) * dx + (y - s.ay) * dy) / l2).coerceIn(0f, 1f)
        return hypot(x - (s.ax + t * dx), y - (s.ay + t * dy))
    }

    /** Dono de cada pixel de pele do corpo (mão/braço/perna/pescoço). */
    private fun bodyOwner(a: Analysis): ByteArray {
        val segs = skeleton(a)
        val own = ByteArray(a.w * a.h) { -1 }
        val face = a.face
        val step = 2   // decide a cada 2 px (rápido) e completa os vizinhos
        for (y in 0 until a.h step step) for (x in 0 until a.w step step) {
            if (a.cat[y * a.w + x].toInt() != 2) continue
            var best = -1; var bd = Float.MAX_VALUE; var hand = false
            for ((k, s) in segs.withIndex()) {
                val d = segDist(s, x + 0.5f, y + 0.5f)
                if (s.kind == Kind.HANDS && d < s.r) { if (!hand || d < bd) { hand = true; bd = d; best = k } }
                else if (!hand && d < bd) { bd = d; best = k }
            }
            val kind = if (best >= 0) segs[best].kind
                // sem esqueleto: logo abaixo do rosto é pescoço; o resto, braços/mãos
                else if (face != null && y / a.h.toFloat() < face.bottom + face.height() * 0.5f && x / a.w.toFloat() in face.left - 0.05f..face.right + 0.05f) Kind.NECK
                else Kind.ARMS
            for (dy in 0 until step) for (dx in 0 until step) {
                val xx = x + dx; val yy = y + dy
                if (xx < a.w && yy < a.h && a.cat[yy * a.w + xx].toInt() == 2) own[yy * a.w + xx] = kind.ordinal.toByte()
            }
        }
        return own
    }

    /** Máscaras suaves (0..1, w×h) de cada parte que aparece. */
    fun split(a: Analysis, refine: Boolean = true): Map<Kind, FloatArray> {
        val n = a.w * a.h
        val own = bodyOwner(a)
        val out = LinkedHashMap<Kind, FloatArray>()
        fun take(k: Kind, f: (Int) -> Boolean) {
            val m = FloatArray(n); var c = 0
            for (i in 0 until n) if (f(i)) { m[i] = 1f; c++ }
            if (c > n / 1500) out[k] = m
        }
        for (k in listOf(Kind.HANDS, Kind.ARMS, Kind.LEGS, Kind.NECK)) take(k) { a.cat[it].toInt() == 2 && own[it].toInt() == k.ordinal }
        // dedos: cada pixel da mão vai para o osso mais perto (polegar, indicador, médio, anelar, mindinho, palma)
        if (a.hands.isNotEmpty()) {
            val handM = out[Kind.HANDS]
            if (handM != null) {
                val fingers = listOf(Kind.THUMB to intArrayOf(1, 2, 2, 3, 3, 4), Kind.INDEX to intArrayOf(5, 6, 6, 7, 7, 8), Kind.MIDDLE to intArrayOf(9, 10, 10, 11, 11, 12),
                    Kind.RING to intArrayOf(13, 14, 14, 15, 15, 16), Kind.PINKY to intArrayOf(17, 18, 18, 19, 19, 20), Kind.PALM to intArrayOf(0, 5, 0, 17, 5, 9, 9, 13, 13, 17, 0, 9, 0, 1))
                val segs = ArrayList<Seg>(); val segZ = ArrayList<Float>()
                val W = a.w.toFloat(); val H = a.h.toFloat()
                var handSize = 0f
                for ((hi, hd) in a.hands.withIndex()) {
                    handSize = max(handSize, hypot((hd[0] - hd[18]) * W, (hd[1] - hd[19]) * H))
                    val z = a.handsZ.getOrNull(hi)
                    for ((k, bones) in fingers) { var i = 0; while (i < bones.size) { val p = bones[i]; val q = bones[i + 1]
                        segs += Seg(k, hd[p * 2] * W, hd[p * 2 + 1] * H, hd[q * 2] * W, hd[q * 2 + 1] * H, 0f)
                        segZ += if (z != null) (z[p] + z[q]) / 2f else 0f; i += 2 } }
                }
                // largura de um dedo (~1/5 do tamanho da mão): dentro dela, dedos que se cruzam são decididos pela profundidade
                val fingerR = handSize * 0.2f
                val own = arrayOfNulls<Kind>(n)
                for (i in 0 until n) if (handM[i] > 0.5f) {
                    var best: Kind? = null; var bd = Float.MAX_VALUE; var frontZ = Float.MAX_VALUE; var front: Kind? = null
                    for ((si, sg) in segs.withIndex()) {
                        val d = segDist(sg, i % a.w + 0.5f, i / a.w + 0.5f) * (if (sg.kind == Kind.PALM) 1.15f else 1f)
                        if (d < bd) { bd = d; best = sg.kind }
                        if (a.handsZ.isNotEmpty() && d < fingerR && sg.kind != Kind.PALM && segZ[si] < frontZ) { frontZ = segZ[si]; front = sg.kind }
                    }
                    own[i] = front ?: best
                }
                // limpa as listras na divisa entre dedos: cada pixel fica com o dedo da maioria em volta (2 passadas)
                repeat(2) {
                    val prev = own.copyOf()
                    val cnt = IntArray(Kind.entries.size)
                    for (y in 2 until a.h - 2) for (x in 2 until a.w - 2) {
                        val i = y * a.w + x; if (prev[i] == null) continue
                        java.util.Arrays.fill(cnt, 0)
                        for (dy in -2..2) for (dx in -2..2) prev[i + dy * a.w + dx]?.let { cnt[it.ordinal]++ }
                        var bk = prev[i]!!.ordinal; for (k in cnt.indices) if (cnt[k] > cnt[bk]) bk = k
                        own[i] = Kind.entries[bk]
                    }
                }
                for ((k, _) in fingers) take(k) { own[it] == k }
            }
        }
        take(Kind.FACE) { a.cat[it].toInt() == 3 }
        take(Kind.HAIR) { a.cat[it].toInt() == 1 }
        take(Kind.CLOTHES) { a.cat[it].toInt() == 4 }
        take(Kind.ACCESSORIES) { a.cat[it].toInt() == 5 }
        take(Kind.PERSON) { a.cat[it].toInt() != 0 }
        take(Kind.BACKGROUND) { a.cat[it].toInt() == 0 }
        if (refine) for ((k, m) in out) out[k] = soften(m, a)
        return out
    }

    /** Bordas: filtro guiado pela luz da foto (segue fios de cabelo e dedos) + anti-serrilhado. */
    private fun soften(m: FloatArray, a: Analysis): FloatArray {
        val l = a.luma
        val r = max(2, min(a.w, a.h) / 160)
        val g = if (l != null) PortraitEngine.guided(l, m, a.w, a.h, r, 2e-3f) else PortraitEngine.box(m, a.w, a.h, 1)
        for (i in g.indices) g[i] = ((g[i] - 0.5f) * 1.6f + 0.5f).coerceIn(0f, 1f)
        return g
    }

    /**
     * O que sai da moldura tem que continuar ligado ao corpo: além da parte escolhida (ex.: a mão),
     * entra todo pedaço da pessoa que está FORA da moldura e encosta nela (o antebraço, a manga…).
     * Sem isso a mão aparece "flutuando" fora do quadro, com o braço cortado.
     */
    fun connectOutside(sel: FloatArray, person: FloatArray?, w: Int, h: Int, card: RectF, side: Int): FloatArray {
        if (person == null) return sel
        val l = (card.left * w).toInt(); val r = (card.right * w).toInt(); val t = (card.top * h).toInt(); val b = (card.bottom * h).toInt()
        // só do lado por onde a parte sai (senão o tronco "vaza" pelas outras bordas)
        fun outside(x: Int, y: Int) = when (side) { 0 -> y < t; 1 -> y >= b; 2 -> x < l; else -> x >= r }
        val seen = BooleanArray(w * h)
        val q = IntArray(w * h); var qh = 0; var qt = 0
        for (i in sel.indices) if (sel[i] > 0.5f) { seen[i] = true; q[qt++] = i }
        while (qh < qt) {
            val i = q[qh++]; val x = i % w; val y = i / w
            for ((dx, dy) in arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                val xx = x + dx; val yy = y + dy
                if (xx < 0 || yy < 0 || xx >= w || yy >= h) continue
                val j = yy * w + xx
                if (seen[j] || person[j] < 0.5f || !outside(xx, yy)) continue
                seen[j] = true; q[qt++] = j
            }
        }
        val out = sel.copyOf()
        // borda suave do pedaço acrescentado (usa a própria máscara suave da pessoa)
        for (i in out.indices) if (seen[i] && person[i] > out[i]) out[i] = person[i]
        // vizinhos de 1 px (meia-borda) também, para não serrilhar na emenda
        for (y in 1 until h - 1) for (x in 1 until w - 1) { val i = y * w + x; if (!seen[i] && person[i] > out[i] && (seen[i - 1] || seen[i + 1] || seen[i - w] || seen[i + w])) out[i] = person[i] }
        return out
    }

    /** Junta várias partes (máximo por pixel). */
    fun union(masks: Collection<FloatArray>): FloatArray? {
        if (masks.isEmpty()) return null
        val o = masks.first().copyOf()
        for (m in masks.drop(1)) for (i in o.indices) if (m[i] > o[i]) o[i] = m[i]
        return o
    }

    /** Máscara -> bitmap branco com alfa (para recortar com DST_IN). */
    fun maskBitmap(m: FloatArray, w: Int, h: Int): Bitmap {
        val px = IntArray(w * h) { ((m[it] * 255f).roundToInt().coerceIn(0, 255) shl 24) or 0xFFFFFF }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Recorte: [src] só onde a máscara (qualquer resolução, mesma proporção) deixa. */
    fun cutout(src: Bitmap, mask: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawBitmap(src, 0f, 0f, null)
        c.drawBitmap(mask, null, Rect(0, 0, src.width, src.height), Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
        out.setHasAlpha(true)
        return out
    }

    /** Caixa (normalizada) da máscara. */
    fun bounds(m: FloatArray, w: Int, h: Int): RectF? {
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) for (x in 0 until w) if (m[y * w + x] > 0.5f) { if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
        return if (x1 < 0) null else RectF(x0 / w.toFloat(), y0 / h.toFloat(), (x1 + 1) / w.toFloat(), (y1 + 1) / h.toFloat())
    }

    fun lumaOf(b: Bitmap): FloatArray {
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return FloatArray(px.size) { val c = px[it]; (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)) / 255f }
    }

    // ------------------------------------------------------------------ MediaPipe

    private var segmenter: ImageSegmenter? = null
    private var pose: PoseLandmarker? = null
    private var hands: HandLandmarker? = null
    private var handsVideo: HandLandmarker? = null

    @Synchronized private fun seg(ctx: Context) = segmenter ?: ImageSegmenter.createFromOptions(ctx, ImageSegmenter.ImageSegmenterOptions.builder()
        .setBaseOptions(BaseOptions.builder().setModelAssetPath("selfie_multiclass.tflite").build())
        .setRunningMode(RunningMode.IMAGE).setOutputCategoryMask(true).setOutputConfidenceMasks(false).build()).also { segmenter = it }

    @Synchronized private fun poseLm(ctx: Context) = pose ?: PoseLandmarker.createFromOptions(ctx, PoseLandmarker.PoseLandmarkerOptions.builder()
        .setBaseOptions(BaseOptions.builder().setModelAssetPath("pose_landmarker.task").build())
        .setRunningMode(RunningMode.IMAGE).setNumPoses(1).build()).also { pose = it }

    @Synchronized private fun handLm(ctx: Context, video: Boolean): HandLandmarker {
        (if (video) handsVideo else hands)?.let { return it }
        val h = HandLandmarker.createFromOptions(ctx, HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
            .setRunningMode(if (video) RunningMode.VIDEO else RunningMode.IMAGE).setNumHands(2)
            .setMinHandDetectionConfidence(0.4f).setMinTrackingConfidence(0.4f).build())
        if (video) handsVideo = h else hands = h
        return h
    }

    /** Reinicia o rastreio de mãos (um vídeo novo começa do zero). */
    @Synchronized fun resetVideo() { try { handsVideo?.close() } catch (_: Exception) {}; handsVideo = null }

    /**
     * Roda a IA na imagem (reduzida a [maxSide]). Em vídeo passe [timeMs] (rastreio de mãos contínuo)
     * e [withPose] = false (mais rápido).
     */
    @Synchronized fun analyze(ctx: Context, bmp: Bitmap, maxSide: Int = 768, withPose: Boolean = true, timeMs: Long? = null): Analysis? = try {
        val s = min(1f, maxSide.toFloat() / max(bmp.width, bmp.height))
        val small = if (s < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * s).roundToInt().coerceAtLeast(1), (bmp.height * s).roundToInt().coerceAtLeast(1), true) else bmp
        val img = BitmapImageBuilder(small).build()
        val res = seg(ctx).segment(img)
        val cm = res.categoryMask().get()
        val buf = ByteBufferExtractor.extract(cm)
        val cat = ByteArray(buf.remaining()); buf.get(cat)
        val ps = if (withPose) poseLm(ctx).detect(img).landmarks().firstOrNull()?.let { l ->
            FloatArray(l.size * 3).also { o -> for ((i, p) in l.withIndex()) { o[i * 3] = p.x(); o[i * 3 + 1] = p.y(); o[i * 3 + 2] = p.visibility().orElse(1f) } }
        } else null
        val hr = if (timeMs != null) handLm(ctx, true).detectForVideo(img, timeMs) else handLm(ctx, false).detect(img)
        val hs = hr.landmarks().map { l -> FloatArray(l.size * 2).also { o -> for ((i, p) in l.withIndex()) { o[i * 2] = p.x(); o[i * 2 + 1] = p.y() } } }
        val hz = hr.landmarks().map { l -> FloatArray(l.size) { l[it].z() } }
        val a = Analysis(cm.width, cm.height, cat, ps, hs, if (small.width == cm.width) lumaOf(small) else null, hz)
        if (small !== bmp) small.recycle()
        a
    } catch (t: Throwable) { android.util.Log.e("AuroraParts", "análise", t); null }

    fun close() {
        for (x in listOf(segmenter, pose, hands, handsVideo)) try { x?.close() } catch (_: Exception) {}
        segmenter = null; pose = null; hands = null; handsVideo = null
    }

    @Suppress("unused") private fun unused() = sqrt(1f)
}
