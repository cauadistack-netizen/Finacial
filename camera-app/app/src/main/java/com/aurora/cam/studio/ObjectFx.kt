package com.aurora.cam.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * IA de objetos (EfficientDet-Lite2, 80 tipos, no aparelho) + interações animadas presas a cada
 * objeto: vapor na caneca, fumaça no forno/airfryer, tela piscando, caixinha vibrando com a música…
 */
object ObjectFx {
    enum class Effect(val label: String) {
        VIBRATE("Vibrar com som"), STEAM("Vapor"), SMOKE("Fumaça"), SCREEN("Tela brilhando"), HEARTS("Corações"),
        BUTTERFLIES("Borboletas"), PETALS("Pétalas"), SPARKLES("Brilhos"), SPEED("Velocidade"), NOTES("Notas musicais"),
        FIRE("Fogo"), NEON("Contorno neon"), NONE("Nenhum")
    }

    /** Como o PRÓPRIO objeto (recortado da foto) se mexe — funciona mesmo sem 3D. */
    enum class Motion(val label: String) {
        NONE("Parado"), SPIN("Girar"), FLOAT("Flutuar"), SWAY("Balançar"), PULSE("Pulsar"), BOUNCE("Quicar"),
        ORBIT("Órbita"), RAIN("Chover cópias"), RAIN_BEHIND("Chover por trás de mim")
    }

    class Tag(var rect: RectF, first: Effect, val label: String) {
        val seed = (Math.random() * 1000).toInt()
        /** Vários efeitos ao mesmo tempo no mesmo objeto. */
        val effects = linkedSetOf<Effect>().apply { if (first != Effect.NONE) add(first) }
        var motion = Motion.NONE
        /** Objeto recortado (com alfa) e o "remendo" do fundo onde ele estava (quando ele sai do lugar). */
        var cutout: Bitmap? = null
        var fillPatch: Bitmap? = null
        var fillRect: RectF? = null
        /** Silhueta real do objeto (alfa) dentro de [rect]; null = só a caixa. */
        var mask: Bitmap? = null
        /** Contorno (borda da silhueta) para o neon. */
        var edge: Bitmap? = null
    }

    private var segmenter: com.google.mediapipe.tasks.vision.interactivesegmenterlegacy.InteractiveSegmenterLegacy? = null

    /**
     * Recorte por toque ("magic touch"): a partir do centro do objeto, a IA devolve a silhueta
     * exata — até onde o objeto termina. O efeito passa a seguir a forma real (TV inclinada etc.).
     */
    @Synchronized fun refine(ctx: Context, bmp: Bitmap, tag: Tag, px: Float = tag.rect.centerX(), py: Float = tag.rect.centerY()) {
        try {
            val sg = segmenter ?: com.google.mediapipe.tasks.vision.interactivesegmenterlegacy.InteractiveSegmenterLegacy.createFromOptions(ctx,
                com.google.mediapipe.tasks.vision.interactivesegmenterlegacy.InteractiveSegmenterLegacy.InteractiveSegmenterLegacyOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("object_mask.tflite").build())
                    .setOutputConfidenceMasks(true).setOutputCategoryMask(false).build()).also { segmenter = it }
            val s = 512f / max(bmp.width, bmp.height)
            val small = if (s < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true) else bmp
            val roi = com.google.mediapipe.tasks.vision.interactivesegmenterlegacy.InteractiveSegmenterLegacy.RegionOfInterest.create(
                com.google.mediapipe.tasks.components.containers.NormalizedKeypoint.create(px, py))
            val res = sg.segment(BitmapImageBuilder(small).build(), roi)
            if (small !== bmp) small.recycle()
            val m = res.confidenceMasks().orElse(null)?.firstOrNull() ?: return
            val mw = m.width; val mh = m.height
            val fb = com.google.mediapipe.framework.image.ByteBufferExtractor.extract(m).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer()
            val conf = FloatArray(fb.remaining()).also { fb.get(it) }
            // limita à vizinhança da caixa (a IA às vezes "vaza" para algo colado)
            val ex = RectF(tag.rect).apply { inset(-tag.rect.width() * 0.25f, -tag.rect.height() * 0.25f) }
            var x0 = mw; var y0 = mh; var x1 = -1; var y1 = -1; var cnt = 0
            for (y in (ex.top * mh).toInt().coerceAtLeast(0) until (ex.bottom * mh).toInt().coerceAtMost(mh))
                for (x in (ex.left * mw).toInt().coerceAtLeast(0) until (ex.right * mw).toInt().coerceAtMost(mw))
                    if (conf[y * mw + x] > 0.5f) { cnt++; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
            val boxArea = tag.rect.width() * mw * tag.rect.height() * mh
            if (cnt < boxArea * 0.08f || x1 <= x0 || y1 <= y0) return
            val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
            val a = IntArray(bw * bh)
            for (y in 0 until bh) for (x in 0 until bw) {
                val c = conf[(y0 + y) * mw + x0 + x]
                a[y * bw + x] = (((c - 0.35f) / 0.3f).coerceIn(0f, 1f) * 255).toInt() shl 24
            }
            val mask = Bitmap.createBitmap(a, bw, bh, Bitmap.Config.ARGB_8888)
            // borda: silhueta menos ela mesma "encolhida" 2 px
            val e = IntArray(bw * bh)
            for (y in 0 until bh) for (x in 0 until bw) {
                val v = (a[y * bw + x] ushr 24)
                if (v < 128) continue
                var inner = true
                loop@ for (dy in -2..2) for (dx in -2..2) {
                    val yy = y + dy; val xx = x + dx
                    if (yy < 0 || xx < 0 || yy >= bh || xx >= bw || (a[yy * bw + xx] ushr 24) < 128) { inner = false; break@loop }
                }
                if (!inner) e[y * bw + x] = 0xFF shl 24
            }
            tag.mask = mask
            tag.edge = Bitmap.createBitmap(e, bw, bh, Bitmap.Config.ARGB_8888)
            tag.rect = RectF(x0.toFloat() / mw, y0.toFloat() / mh, (x1 + 1f) / mw, (y1 + 1f) / mh)
        } catch (t: Throwable) { android.util.Log.w("AuroraEditor", "recorte do objeto", t) }
    }

    /** Desenha [block] só dentro da silhueta do objeto (se houver). */
    private fun masked(c: Canvas, r: RectF, mask: Bitmap?, block: () -> Unit) {
        if (mask == null) { block(); return }
        val sc = c.saveLayer(RectF(r).apply { inset(-r.width(), -r.height()) }, null)
        block()
        c.drawBitmap(mask, null, r, Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) })
        c.restoreToCount(sc)
    }

    // nomes em português e efeito automático por tipo (classes COCO)
    private val MAP: Map<String, Pair<String, Effect>> = mapOf(
        "cup" to ("Caneca" to Effect.STEAM), "wine glass" to ("Taça" to Effect.SPARKLES), "bottle" to ("Garrafa" to Effect.SPARKLES),
        "bowl" to ("Tigela" to Effect.STEAM), "oven" to ("Forno/airfryer" to Effect.SMOKE), "microwave" to ("Micro-ondas" to Effect.STEAM),
        "toaster" to ("Torradeira/airfryer" to Effect.SMOKE), "refrigerator" to ("Geladeira" to Effect.SPARKLES), "sink" to ("Pia" to Effect.SPARKLES),
        "tv" to ("TV" to Effect.SCREEN), "laptop" to ("Notebook" to Effect.SCREEN), "cell phone" to ("Celular" to Effect.SCREEN),
        "remote" to ("Controle" to Effect.NEON), "keyboard" to ("Teclado" to Effect.NEON), "mouse" to ("Mouse" to Effect.NEON),
        "potted plant" to ("Planta" to Effect.BUTTERFLIES), "vase" to ("Vaso" to Effect.PETALS), "dog" to ("Cachorro" to Effect.HEARTS),
        "cat" to ("Gato" to Effect.HEARTS), "bird" to ("Pássaro" to Effect.NOTES), "teddy bear" to ("Ursinho" to Effect.HEARTS),
        "cake" to ("Bolo" to Effect.SPARKLES), "donut" to ("Donut" to Effect.SPARKLES), "pizza" to ("Pizza" to Effect.STEAM),
        "sandwich" to ("Lanche" to Effect.STEAM), "hot dog" to ("Cachorro-quente" to Effect.STEAM), "car" to ("Carro" to Effect.SPEED),
        "bus" to ("Ônibus" to Effect.SPEED), "motorcycle" to ("Moto" to Effect.SPEED), "bicycle" to ("Bicicleta" to Effect.SPEED),
        "train" to ("Trem" to Effect.SPEED), "clock" to ("Relógio" to Effect.SPARKLES), "book" to ("Livro" to Effect.SPARKLES),
        "chair" to ("Cadeira" to Effect.NONE), "couch" to ("Sofá" to Effect.HEARTS), "bed" to ("Cama" to Effect.HEARTS),
        "handbag" to ("Bolsa" to Effect.SPARKLES), "backpack" to ("Mochila" to Effect.NONE), "umbrella" to ("Guarda-chuva" to Effect.PETALS),
        "tie" to ("Gravata" to Effect.SPARKLES), "suitcase" to ("Mala" to Effect.SPARKLES), "dining table" to ("Mesa" to Effect.NONE),
    )

    private var detector: ObjectDetector? = null

    /** Detecta objetos (normalizado 0..1). Pessoas ficam de fora (o rosto já tem a beleza). */
    @Synchronized fun detect(ctx: Context, bmp: Bitmap): List<Tag> {
        val d = detector ?: ObjectDetector.createFromOptions(ctx, ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("object_detector.tflite").build())
            .setRunningMode(RunningMode.IMAGE).setMaxResults(10).setScoreThreshold(0.32f).build()).also { detector = it }
        val s = 640f / max(bmp.width, bmp.height)
        val small = if (s < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true) else bmp
        val res = d.detect(BitmapImageBuilder(small).build())
        val out = ArrayList<Tag>()
        for (det in res.detections()) {
            val cat = det.categories().firstOrNull() ?: continue
            val name = cat.categoryName()
            if (name == "person") continue
            val bb = det.boundingBox()
            val r = RectF(bb.left / small.width, bb.top / small.height, bb.right / small.width, bb.bottom / small.height)
            val (pt, eff) = MAP[name] ?: (name to Effect.SPARKLES)
            out += Tag(r, eff, pt)
        }
        if (small !== bmp) small.recycle()
        return out
    }

    fun close() {
        try { detector?.close() } catch (_: Exception) {}; detector = null
        try { segmenter?.close() } catch (_: Exception) {}; segmenter = null
    }

    // ------------------------------------------------------------------ desenho

    private fun rnd(i: Int) = ((sin(i * 12.9898 + 78.233) * 43758.5453) % 1.0).let { (it - kotlin.math.floor(it)).toFloat() }
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    // ------------------------------------------------------------------ objeto se mexendo

    /**
     * Prepara o objeto para se mexer: recorte com alfa + remendo do fundo (PatchMatch) para o
     * lugar onde ele estava não mostrar o objeto duplicado.
     */
    fun prepareMotion(base: Bitmap, tag: Tag) {
        if (tag.cutout != null) return
        val W = base.width; val H = base.height
        val r = tag.rect
        val x0 = (r.left * W).toInt().coerceIn(0, W - 2); val y0 = (r.top * H).toInt().coerceIn(0, H - 2)
        val x1 = (r.right * W).toInt().coerceIn(x0 + 1, W); val y1 = (r.bottom * H).toInt().coerceIn(y0 + 1, H)
        val crop = Bitmap.createBitmap(base, x0, y0, x1 - x0, y1 - y0)
        val cut = crop.copy(Bitmap.Config.ARGB_8888, true).apply { setHasAlpha(true) }   // sem isso o recorte vira um quadrado preto
        tag.mask?.let { m -> Canvas(cut).drawBitmap(m, null, RectF(0f, 0f, cut.width.toFloat(), cut.height.toFloat()),
            Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) }) }
        tag.cutout = cut
        // remendo: área do objeto + margem, buraco = silhueta (ou a caixa) um pouco dilatada
        val mx = ((x1 - x0) * 0.2f).toInt(); val my = ((y1 - y0) * 0.2f).toInt()
        val fx0 = max(0, x0 - mx); val fy0 = max(0, y0 - my); val fx1 = min(W, x1 + mx); val fy1 = min(H, y1 + my)
        val fw = fx1 - fx0; val fh = fy1 - fy0
        val sc = min(1f, 360f / max(fw, fh))
        val pw = max(16, (fw * sc).toInt()); val ph = max(16, (fh * sc).toInt())
        val region = Bitmap.createScaledBitmap(Bitmap.createBitmap(base, fx0, fy0, fw, fh), pw, ph, true)
        val px = IntArray(pw * ph); region.getPixels(px, 0, pw, 0, 0, pw, ph)
        val hole = BooleanArray(pw * ph)
        val mask = tag.mask
        val ma = mask?.let { m -> IntArray(m.width * m.height).also { m.getPixels(it, 0, m.width, 0, 0, m.width, m.height) } }
        for (y in 0 until ph) for (x in 0 until pw) {
            val ix = fx0 + x / sc; val iy = fy0 + y / sc
            if (ix < x0 - 3 || ix >= x1 + 3 || iy < y0 - 3 || iy >= y1 + 3) continue
            hole[y * pw + x] = if (mask == null || ma == null) true else {
                // dilata a silhueta ~3 px
                var any = false
                for (dy in -3..3) for (dx in -3..3) {
                    val mx2 = (((ix + dx - x0) / (x1 - x0)) * mask.width).toInt(); val my2 = (((iy + dy - y0) / (y1 - y0)) * mask.height).toInt()
                    if (mx2 in 0 until mask.width && my2 in 0 until mask.height && (ma[my2 * mask.width + mx2] ushr 24) > 60) { any = true }
                }
                any
            }
        }
        val filled = Inpaint.fill(px, pw, ph, hole, tag.seed)
        tag.fillPatch = Bitmap.createBitmap(filled, pw, ph, Bitmap.Config.ARGB_8888)
        tag.fillRect = RectF(fx0.toFloat() / W, fy0.toFloat() / H, fx1.toFloat() / W, fy1.toFloat() / H)
    }

    /** Desenha o objeto recortado se mexendo. [behind]: redesenha a pessoa por cima (chover por trás). */
    fun drawMotion(c: Canvas, tag: Tag, r: RectF, t: Float, screenW: Float, screenH: Float, behind: (() -> Unit)?) {
        val cut = tag.cutout ?: return
        val w = r.width(); val h = r.height(); val S = tag.seed
        fun put(cx: Float, cy: Float, sc: Float, rot: Float, alpha: Int = 255) {
            c.save(); c.translate(cx, cy); c.rotate(rot); c.scale(sc, sc)
            c.drawBitmap(cut, null, RectF(-w / 2, -h / 2, w / 2, h / 2), Paint(bmpPaint).apply { this.alpha = alpha })
            c.restore()
        }
        val cx = r.centerX(); val cy = r.centerY()
        when (tag.motion) {
            Motion.NONE -> {}
            Motion.SPIN -> put(cx, cy, 1f, (t * 90f) % 360f)
            Motion.FLOAT -> put(cx, cy - h * 0.08f * (0.5f + 0.5f * sin(t * 2f)), 1f + 0.02f * sin(t * 2f), 3f * sin(t * 1.3f))
            Motion.SWAY -> put(cx, cy, 1f, 10f * sin(t * 2.5f))
            Motion.PULSE -> put(cx, cy, 1f + 0.12f * abs(sin(t * 3.2f)), 0f)
            Motion.BOUNCE -> { val b = abs(sin(t * 3f)); put(cx, cy - h * 0.25f * b, 1f + 0.05f * (1f - b), 0f) }
            Motion.ORBIT -> { val a = t * 1.5f; put(cx + cos(a) * w * 0.6f, cy + sin(a) * h * 0.25f, 0.85f + 0.15f * sin(a), 0f) }
            Motion.RAIN, Motion.RAIN_BEHIND -> {
                put(cx, cy, 1f, 0f)    // o original continua no lugar
                for (i in 0 until 9) {
                    val p = ((t * 0.28f + rnd(S + i)) % 1f)
                    val x = screenW * (0.05f + 0.9f * rnd(S + i * 7)) + sin(t * 1.5f + i) * screenW * 0.02f
                    val y = -h + p * (screenH + 2 * h)
                    put(x, y, 0.35f + 0.3f * rnd(S + i * 3), (t * 60f + i * 40f) % 360f, 235)
                }
                behind?.invoke()
            }
        }
    }

    /** Desenha as interações (vários efeitos juntos). [r] em pixels da tela; [base] = fundo (para "vibrar"). */
    fun draw(c: Canvas, tag: Tag, r: RectF, t: Float, base: Bitmap?, baseRect: RectF?, bpm: Float?) {
        for (e in tag.effects.toList()) drawEffect(c, tag, e, r, t, base, baseRect, bpm)
    }

    private fun drawEffect(c: Canvas, tag: Tag, eff: Effect, r: RectF, t: Float, base: Bitmap?, baseRect: RectF?, bpm: Float?) {
        val w = r.width(); val h = r.height(); val sz = max(w, h)
        val S = tag.seed
        when (eff) {
            Effect.NONE -> {}
            Effect.VIBRATE -> {
                // o próprio objeto pula no ritmo (recorte da foto ampliado) + ondas de som
                val B = 60f / (bpm ?: 120f)
                val u = (t % B) / B
                val k = kotlin.math.exp(-u * 6f)
                if (base != null && baseRect != null) {
                    val sx = base.width / baseRect.width(); val sy = base.height / baseRect.height()
                    val src = Rect(((r.left - baseRect.left) * sx).toInt(), ((r.top - baseRect.top) * sy).toInt(), ((r.right - baseRect.left) * sx).toInt(), ((r.bottom - baseRect.top) * sy).toInt())
                    val sc = 1f + 0.07f * k
                    val jx = 0.012f * w * sin(t * 90f) * k
                    val dst = RectF(r.centerX() - w * sc / 2 + jx, r.centerY() - h * sc / 2, r.centerX() + w * sc / 2 + jx, r.centerY() + h * sc / 2)
                    masked(c, dst, tag.mask) { c.drawBitmap(base, src, dst, bmpPaint) }
                }
                val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = max(2f, sz * 0.025f); strokeCap = Paint.Cap.ROUND }
                for (i in 0 until 3) {
                    val p = ((u + i / 3f) % 1f)
                    wave.color = Color.argb((200 * (1f - p)).toInt(), 255, 255, 255)
                    val rr = sz * (0.55f + 0.5f * p)
                    for (side in listOf(-1f, 1f)) c.drawArc(RectF(r.centerX() - rr, r.centerY() - rr, r.centerX() + rr, r.centerY() + rr),
                        if (side < 0) 150f else -30f, 60f, false, wave)
                }
                notes(c, r, t, S, 3)
            }
            Effect.STEAM, Effect.SMOKE -> {
                val smoke = eff == Effect.SMOKE
                val n = if (smoke) 16 else 12
                for (i in 0 until n) {
                    val p = ((t * (if (smoke) 0.35f else 0.45f) + rnd(S + i)) % 1f)
                    val x = r.centerX() + (rnd(S + i * 7) - 0.5f) * w * 0.5f + sin(t * 1.5f + i) * w * 0.12f * p
                    val y = r.top + h * 0.1f - p * sz * (if (smoke) 1.4f else 1.1f)
                    val rad = sz * (0.08f + 0.22f * p) * (if (smoke) 1.3f else 1f)
                    val a = ((1f - p) * min(1f, p * 6f) * (if (smoke) 150 else 140)).toInt()
                    val col = if (smoke) Color.argb(a, 190, 190, 198) else Color.argb(a, 250, 250, 255)
                    // contorno levemente acinzentado: o vapor aparece até sobre fundo claro
                    c.drawCircle(x, y, rad * 1.15f, Paint().apply { shader = RadialGradient(x, y, rad * 1.15f, intArrayOf(Color.TRANSPARENT, Color.argb(a / 4, 120, 125, 140), Color.TRANSPARENT), floatArrayOf(0.55f, 0.8f, 1f), Shader.TileMode.CLAMP) })
                    c.drawCircle(x, y, rad, Paint().apply { shader = RadialGradient(x, y, rad, col, Color.TRANSPARENT, Shader.TileMode.CLAMP) })
                }
            }
            Effect.SCREEN -> {
                // tela "viva": brilho que respira + varredura fina, só dentro da silhueta da tela
                val fl = 0.5f + 0.5f * sin(t * 3f) * sin(t * 1.3f)
                masked(c, r, tag.mask) {
                    c.drawRect(r, Paint().apply { color = Color.argb((18 + 22 * fl).toInt(), 170, 210, 255); blendMode = android.graphics.BlendMode.SCREEN })
                    val by = r.top + ((t * 0.4f) % 1.2f - 0.1f) * h
                    c.drawRect(r.left, by, r.right, by + h * 0.06f, Paint().apply {
                        shader = android.graphics.LinearGradient(0f, by, 0f, by + h * 0.06f, Color.TRANSPARENT, Color.argb(45, 255, 255, 255), Shader.TileMode.MIRROR)
                        blendMode = android.graphics.BlendMode.SCREEN })
                }
                tag.edge?.let { e -> c.drawBitmap(e, null, r, Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = android.graphics.PorterDuffColorFilter(Color.argb((70 * fl).toInt(), 150, 210, 255), android.graphics.PorterDuff.Mode.SRC_IN) }) }
            }
            Effect.HEARTS -> floaters(c, r, t, S, "pink_heart", 6, 0.3f, rise = true)
            Effect.NOTES -> notes(c, r, t, S, 5)
            Effect.BUTTERFLIES -> {
                val b = Stickers3D.bmp("butterfly") ?: return
                for (i in 0 until 3) {
                    val a = t * (0.6f + 0.2f * i) + i * 2.1f
                    val x = r.centerX() + cos(a) * w * (0.5f + 0.1f * i); val y = r.top + h * 0.2f + sin(a * 1.3f) * h * 0.4f - h * 0.2f * i
                    val s = sz * 0.34f; val flap = 0.6f + 0.4f * abs(cos(t * 9f + i))
                    c.save(); c.translate(x, y); c.scale(flap, 1f); c.drawBitmap(b, null, RectF(-s / 2, -s / 2, s / 2, s / 2), bmpPaint); c.restore()
                }
            }
            Effect.PETALS -> floaters(c, r, t, S, "cherry_blossom", 8, 0.2f, rise = false)
            Effect.SPARKLES -> {
                for (i in 0 until 7) {
                    val x = r.left + rnd(S + i * 3) * w; val y = r.top + rnd(S + i * 5) * h
                    val tw = abs(sin(t * 3f + i * 1.7f))
                    val s = sz * (0.05f + 0.07f * rnd(S + i)) * tw
                    c.save(); c.translate(x, y); c.rotate(t * 40f + i * 30)
                    c.drawPath(Stickers.sparkle(s * 1.8f), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb((90 * tw).toInt(), 255, 230, 170) })
                    c.drawPath(Stickers.sparkle(s), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
                    c.restore()
                }
            }
            Effect.SPEED -> {
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
                for (i in 0 until 9) {
                    val y = r.top + h * (0.15f + 0.7f * rnd(S + i))
                    val ph = ((t * 2.2f + rnd(S + i * 3)) % 1f)
                    val len = w * (0.3f + 0.4f * rnd(S + i * 7))
                    val x = r.left - w * 0.1f - ph * w * 0.6f
                    p.strokeWidth = max(2f, h * 0.02f); p.color = Color.argb((200 * (1f - ph)).toInt(), 255, 255, 255)
                    c.drawLine(x, y, x - len, y, p)
                }
            }
            Effect.FIRE -> {
                for (i in 0 until 18) {
                    val p = ((t * 0.9f + rnd(S + i)) % 1f)
                    val x = r.left + w * (0.15f + 0.7f * rnd(S + i * 3)) + sin(t * 5f + i) * w * 0.05f
                    val y = r.top + h * 0.2f - p * sz * 0.8f
                    val rad = sz * 0.12f * (1f - p * 0.7f)
                    val col = Color.argb((200 * (1f - p)).toInt(), 255, (200 - 150 * p).toInt(), 40)
                    c.drawCircle(x, y, rad, Paint().apply { shader = RadialGradient(x, y, rad, col, Color.TRANSPARENT, Shader.TileMode.CLAMP); blendMode = android.graphics.BlendMode.SCREEN })
                }
            }
            Effect.NEON -> {
                val pul = 0.6f + 0.4f * sin(t * 4f)
                val col = if ((S % 2) == 0) Color.rgb(255, 60, 200) else Color.rgb(0, 230, 255)
                val edge = tag.edge
                if (edge != null) {
                    for ((k, a) in listOf(1.03f to 70, 1.015f to 120, 1f to 255)) {
                        val rr = RectF(r.centerX() - r.width() * k / 2, r.centerY() - r.height() * k / 2, r.centerX() + r.width() * k / 2, r.centerY() + r.height() * k / 2)
                        c.drawBitmap(edge, null, rr, Paint(Paint.FILTER_BITMAP_FLAG).apply {
                            colorFilter = android.graphics.PorterDuffColorFilter(col, android.graphics.PorterDuff.Mode.SRC_IN); alpha = (a * pul).toInt().coerceIn(0, 255)
                            blendMode = android.graphics.BlendMode.SCREEN })
                    }
                    return
                }
                for ((k, a) in listOf(0.05f to 50, 0.03f to 90, 0.012f to 230)) c.drawRoundRect(r, sz * 0.06f, sz * 0.06f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE; strokeWidth = sz * k; color = col; alpha = (a * pul).toInt() })
            }
        }
    }

    private fun floaters(c: Canvas, r: RectF, t: Float, S: Int, file: String, n: Int, size: Float, rise: Boolean) {
        val b = Stickers3D.bmp(file) ?: return
        val sz = max(r.width(), r.height())
        for (i in 0 until n) {
            val p = ((t * 0.35f + rnd(S + i)) % 1f)
            val x = r.left + r.width() * rnd(S + i * 5) + sin(t * 2f + i) * sz * 0.06f
            val y = if (rise) r.top + r.height() * 0.3f - p * sz * 1.1f else r.top - sz * 0.3f + p * sz * 1.4f
            val s = sz * size * (0.7f + 0.5f * rnd(S + i * 9))
            val a = (255 * min(1f, p * 5f) * min(1f, (1f - p) * 3f)).toInt()
            c.save(); c.translate(x, y); c.rotate((if (rise) 12f else 90f) * sin(t + i))
            c.drawBitmap(b, null, RectF(-s / 2, -s / 2, s / 2, s / 2), Paint(bmpPaint).apply { alpha = a.coerceIn(0, 255) })
            c.restore()
        }
    }

    private fun notes(c: Canvas, r: RectF, t: Float, S: Int, n: Int) = floaters(c, r, t, S + 50, "musical_notes", n, 0.28f, rise = true)
}
