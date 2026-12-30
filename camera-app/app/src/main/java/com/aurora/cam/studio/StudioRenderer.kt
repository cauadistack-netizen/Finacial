package com.aurora.cam.studio

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Adesivo colocado: posição/tamanho normalizados e como ele se mexe em relação a você. */
class Placed(val sticker: Sticker, var x: Float, var y: Float, var size: Float = 0.24f, var rot: Float = 0f, var mode: Mode = Mode.PASS) {
    val phase = (Math.random() * 1.0).toFloat()
    enum class Mode(val label: String) { PASS("Sai de trás"), ORBIT("Órbita"), BACK("Atrás de mim"), FRONT("Na frente"), RAIN("Chuva") }
    /** Onde foi desenhado no último quadro (para tocar e arrastar). */
    val lastRect = RectF()
    /** Vídeo rastreado: presa ao rosto/mão ou "pegar e jogar" com a pinça. */
    var attach = Interact.Attach.NONE
    var relX = 0f; var relY = 0f; var relSize = 0.3f
    /** Jogada com o dedo: voa com essa velocidade (telas/s), cai e quica. */
    var thrown = false
    var throwVx = 0f; var throwVy = 0f
    /** Sendo arrastada agora (mostra onde o dedo está, sem física). */
    @Transient var dragging = false
    /** Aparece só entre esses tempos do post (linha do tempo), em segundos. */
    var tIn = 0f
    var tOut = Float.MAX_VALUE
    /** Partes do corpo/objetos que ficam NA FRENTE desta figurinha (ela passa por trás delas). */
    val behind = linkedSetOf<String>()
    val behindKey get() = behind.sorted().joinToString(",")
}

class StudioRenderer {
    var scene: Scene3D? = null
    /** Foto editada (beleza + ajustes + corte) mostrada "plana" quando o 3D está desligado. */
    @Volatile var flat: android.graphics.Bitmap? = null
    var use3D = false
    /** Ajustes: vinheta/grão (sobreposição) e cor dos quadros do vídeo. */
    var adjust = Adjust()
    /** Filme real nos quadros do vídeo (na foto ele entra no PhotoEdit). */
    var film = -1
    var filmStrength = 1f
    // vídeo: trecho e velocidade
    var trimA = 0f
    var trimB = Float.MAX_VALUE
    var speed = 1f
    var video: VideoSource? = null
    var motion = Scene3D.Motion.ORBIT
    /** 3D sem mostrar o fundo escondido (pessoa um pouco maior e movimento limitado). */
    var noHoles = true
    /** Exportação/testes: espera o cálculo "sem buracos" (a prévia nunca espera). */
    var blockingSafe = false
    var amount = 1f
    var period = 4f
    var look: Look = Looks.ALL[0]
    /** Intensidade do filtro (0..1). */
    var lookStrength = 0.7f
    val stickers = ArrayList<Placed>()
    /** Objetos com interação (IA ou marcados à mão), em coordenadas normalizadas da foto. */
    val objects = ArrayList<ObjectFx.Tag>()
    var selected: Placed? = null
    var lag = PartyFx.Lag.GAME
    val effects = PartyFx.DEFAULT_FX.toMutableSet()
    /** Música opcional (null = travadas no tempo delas, sem batida). */
    var music: MusicSync? = null
    var bpm = 128f
    var partyIntensity = 1f
    var partyOn = true
    /** Festa também na foto 3D (parallax no ritmo). */
    var partyPhoto = false
    private val partyActive get() = if (isVideo) partyOn else partyPhoto

    // ---- partes (IA): sem filtro e "sai do quadro"
    /** Pixels originais (sem filtro/ajuste) das partes protegidas, do tamanho da foto plana. */
    @Volatile var protectCut: android.graphics.Bitmap? = null
    /** Recorte das partes que saem da moldura (já com ajustes/filme). */
    @Volatile var popCut: android.graphics.Bitmap? = null
    /** Caixa (normalizada) do que sai da moldura; null = moldura desligada. */
    var popBox: RectF? = null
    /** Lado por onde sai: -1 auto, 0 cima, 1 baixo, 2 esquerda, 3 direita. */
    var popSide = -1
    enum class PopAnim(val label: String) { POP("Pula pra fora"), FIXO("Parado"), BALANCO("Balanço"), BATIDA("Na batida") }
    var popAnim = PopAnim.POP
    /** Moldura: 0 polaroid, 1 borda fina, 2 sem borda. */
    var frameStyle = 0
    /** Vídeo: (máscara sem filtro, máscara que sai do quadro) do quadro de origem no tempo dado. */
    var videoMasks: ((Float) -> Pair<android.graphics.Bitmap?, android.graphics.Bitmap?>)? = null
    val popOn get() = popBox != null && (isVideo || popCut != null)
    private val partsOutside get() = popOn || protectCut != null || (isVideo && videoMasks != null)

    /** Rastreio de mãos/rosto do vídeo (null = não analisado). */
    var track: Track? = null
    private val paths = HashMap<Placed, Pair<String, Interact.Path>>()
    val currentSrcT get() = lastSrcT

    /** Desenha a figurinha no vídeo: solta, presa ao rosto/mão, pega pela pinça ou jogada. */
    private fun videoSticker(c: Canvas, s: Placed, w: Float, h: Float, t: Float) {
        val tr = track
        if (tr != null && s.attach != Interact.Attach.NONE && !s.dragging) {
            val key = "${s.attach}/${s.x}/${s.y}/${s.size}/${s.rot}/${s.relX}/${s.relY}/${s.relSize}/${tr.n}"
            val p = paths[s]?.takeIf { it.first == key }?.second ?: Interact.path(tr, s, w / h).also { paths[s] = key to it }
            val i = tr.index(lastSrcT)
            val keepR = s.rot; val keepS = s.size
            s.rot = p.rot[i]; s.size = p.size[i]
            drawSticker(c, s, p.x[i] * w, p.y[i] * h, 1f, 1f, w, t)
            s.rot = keepR; s.size = keepS
            return
        }
        if (s.thrown && !s.dragging) {
            val q = Throw.at(s, t, w / h); val keepR = s.rot; s.rot = q[2]
            drawSticker(c, s, q[0] * w, q[1] * h, 1f, 1f, w, t); s.rot = keepR; return
        }
        drawSticker(c, s, s.x * w, s.y * h, 1f, 1f, w, t)
    }

    /** Recortes (já no tamanho da foto plana) das partes que ficam na frente, por chave de [Placed.behindKey]. */
    val occluders = HashMap<String, android.graphics.Bitmap>()
    private val layered get() = !isVideo && stickers.any { it.behind.isNotEmpty() }

    /** Figurinhas "atrás de" partes: desenha a figurinha e depois as partes por cima (mesmo lugar da foto). */
    private fun drawLayered(c: Canvas, w: Float, h: Float, t: Float) {
        for (st in stickers) {
            if (st.behind.isEmpty()) continue
            drawStickerAt(c, st, w, h, t)
            occluders[st.behindKey]?.let { oc -> c.drawBitmap(oc, null, coverRect(oc, w, h), bmpPaint) }
        }
    }

    private fun drawStickerAt(c: Canvas, st: Placed, w: Float, h: Float, t: Float) {
        if (st.mode == Placed.Mode.RAIN) {
            val p = ((t / period + st.phase) % 1f)
            drawSticker(c, st, (st.x + 0.03f * sin(t * 2f + st.phase * 6f)) * w, (-0.1f + 1.2f * p) * h, 1f, 1f, w, t)
        } else videoSticker(c, st, w, h, t)
    }

    val isVideo get() = video != null
    /** Proporção (largura/altura) do conteúdo. */
    val aspect: Float get() = video?.let { it.width.toFloat() / it.height }
        ?: (if (use3D) scene?.let { it.w.toFloat() / it.h } else null) ?: flat?.let { it.width.toFloat() / it.height }
        ?: scene?.let { it.w.toFloat() / it.h } ?: (9f / 16f)
    private val animated get() = isVideo || use3D || partyPhoto
    private val clipLen get() = video?.let { (min(trimB, it.duration) - trimA).coerceAtLeast(0.2f) } ?: 1f

    /** Duração escolhida para o post (15/30/60/90 s) ou null = automática. */
    var exportOverride: Float? = null

    /** Tempo dentro do post (o laço da prévia/exportação). */
    fun postTime(t: Float): Float { val L = exportSeconds(); return if (L > 0f) t % L else t }

    /** Duração sugerida do MP4 exportado. */
    fun exportSeconds(): Float = exportOverride ?: if (isVideo) {
        if (partyOn) music?.let { (60f / it.bpm) * 32f } ?: 12f else clipLen / speed
    } else if (partyPhoto) music?.let { (60f / it.bpm) * 32f } ?: 12f else period * 2f

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** Desenha o quadro do tempo [t] num retângulo 0..w, 0..h. */
    @Synchronized fun draw(cv: Canvas, w: Float, h: Float, t: Float, showSelection: Boolean = false) {
        val pf = if (partyActive) PartyFx.frame(lag, effects, t, music, partyIntensity) else null
        aura = if (isVideo) 0f else pf?.aura ?: 0f
        val b0 = Looks.scaled(look, lookStrength)
        val base = if (adjust.vignette == 0 && adjust.grain == 0) b0 else b0.copy(
            grain = b0.grain + max(0, adjust.grain) / 100f * 0.6f, vignette = (b0.vignette + adjust.vignette / 100f * 0.6f).coerceAtLeast(0f))
        val lk = if (pf != null && pf.split > 0f) base.copy(rgbSplit = base.rgbSplit + pf.split) else base
        Looks.draw(cv, lk, w, h, t) { c ->
            // zoom de impacto/diva mirando o ROSTO (na foto 3D) ou o centro (vídeo)
            val fcx = scene?.let { it.pcx * w } ?: (w / 2); val fcy = scene?.let { (it.pcy - it.ph * 0.25f) * h } ?: (h / 2)
            if (pf != null) {
                c.translate(pf.shakeX * w, pf.shakeY * h)
                val s = 1f + pf.punch + pf.faceZoom
                if (s != 1f) c.scale(s, s, fcx, fcy)
            }
            if (popOn) drawPopFrame(c, w, h, t, pf)
            else if (isVideo) drawVideo(c, w, h, t, pf)
            else if (!use3D && !partyPhoto || scene == null) drawFlat(c, w, h, t)
            else if (pf == null) drawPhoto(c, w, h, t)
            else for (l in pf.layers) {
                // cada camada = a cena 3D num "tempo" remapeado (vai, volta, congela) — rastros coloridos por cima
                if (l.tint != 0 || l.alpha < 0.99f) {
                    val p = Paint().apply {
                        alpha = (255 * l.alpha).toInt().coerceIn(0, 255)
                        if (l.tint != 0) { colorFilter = PorterDuffColorFilter(l.tint, PorterDuff.Mode.MULTIPLY); blendMode = android.graphics.BlendMode.SCREEN }
                    }
                    c.saveLayer(0f, 0f, w, h, p); drawPhoto(c, w, h, max(0f, l.src)); c.restore()
                } else drawPhoto(c, w, h, max(0f, l.src))
            }
            if (pf != null && pf.sparkle > 0.02f) drawSparkles(c, fcx, fcy, w, t, pf.sparkle)
        }
        if (pf != null && pf.glitch > 0.02f) drawGlitch(cv, w, h, t, pf.glitch)
        if (pf != null && pf.hud) drawHud(cv, w, h, t, pf)
        if (pf != null) {
            if (pf.flash > 0f) cv.drawRect(0f, 0f, w, h, Paint().apply { color = Color.argb((255 * pf.flash).toInt().coerceIn(0, 255), 255, 255, 255) })
            if (pf.dark > 0f) cv.drawRect(0f, 0f, w, h, Paint().apply { color = Color.argb((255 * pf.dark).toInt().coerceIn(0, 255), 0, 0, 0) })
        }
        if (partsOutside && (isVideo || !use3D)) drawPartsAndStickers(cv, w, h, t)
        if (showSelection) selected?.let { s ->
            cv.drawRect(s.lastRect, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = max(2f, w / 300f); color = Color.argb(220, 255, 79, 184)
                pathEffect = android.graphics.DashPathEffect(floatArrayOf(w / 60f, w / 90f), 0f)
            })
        }
    }

    /** Foto plana (editada) + figurinhas/texto por cima. */
    private fun drawFlat(c: Canvas, w: Float, h: Float, t: Float) {
        val b = flat ?: scene?.photo ?: return
        val s = max(w / b.width, h / b.height)
        val dw = b.width * s; val dh = b.height * s
        val dst = RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2)
        c.drawBitmap(b, null, dst, bmpPaint)
        fun scr(n: RectF) = RectF(dst.left + n.left * dw, dst.top + n.top * dh, dst.left + n.right * dw, dst.top + n.bottom * dh)
        // objeto que sai do lugar: primeiro o remendo do fundo (sem objeto duplicado)
        for (o in objects) if (o.motion != ObjectFx.Motion.NONE && o.motion != ObjectFx.Motion.RAIN && o.motion != ObjectFx.Motion.RAIN_BEHIND)
            o.fillPatch?.let { fp -> o.fillRect?.let { fr -> c.drawBitmap(fp, null, scr(fr), bmpPaint) } }
        for (o in objects) ObjectFx.draw(c, o, scr(o.rect), t, b, dst, music?.bpm)
        val person = scene?.personLayer
        for (o in objects) if (o.motion != ObjectFx.Motion.NONE) ObjectFx.drawMotion(c, o, scr(o.rect), t, w, h,
            if (o.motion == ObjectFx.Motion.RAIN_BEHIND && person != null) ({ c.drawBitmap(person, null, dst, bmpPaint) }) else null)
        if (layered && !popOn) drawLayered(c, w, h, t)
        if (!partsOutside) flatStickers(c, w, h, t)
    }

    private fun flatStickers(c: Canvas, w: Float, h: Float, t: Float) {
        for (st in stickers) {
            if (st.behind.isNotEmpty()) continue
            if (st.mode == Placed.Mode.RAIN) {
                val p = ((t / period + st.phase) % 1f)
                drawSticker(c, st, (st.x + 0.03f * sin(t * 2f + st.phase * 6f)) * w, (-0.1f + 1.2f * p) * h, 1f, 1f, w, t)
            } else videoSticker(c, st, w, h, t)
        }
    }

    // quadros do vídeo com os ajustes de cor (cache pequeno por quadro)
    private val adjCache = LinkedHashMap<Int, android.graphics.Bitmap>(8, 0.75f, true)
    private var adjVersion: Adjust? = null
    private fun videoFrame(v: VideoSource, s: Float): android.graphics.Bitmap {
        val raw = v.frameAt(s)
        if (adjust.isIdentity && film < 0) return raw
        val key = adjust.copy(vignette = film, grain = (filmStrength * 100).toInt())
        if (adjVersion != key) { adjCache.clear(); adjVersion = key }
        var i = kotlin.math.floor(s * v.fps).toInt() % v.frames.size; if (i < 0) i += v.frames.size
        adjCache[i]?.let { return it }
        var a = adjust.apply(raw)
        if (film >= 0) a = FilmLuts.apply(a, film, filmStrength)
        adjCache[i] = a
        while (adjCache.size > 8) adjCache.remove(adjCache.keys.first())
        return a
    }

    private fun drawVideo(c: Canvas, w: Float, h: Float, t: Float, pf: PartyFx.Frame?) {
        val v = video ?: return
        val layers = pf?.layers ?: listOf(PartyFx.Layer(t, 1f))
        val len = clipLen
        for (l in layers) {
            // trecho escolhido + velocidade (laço dentro do trecho)
            val local = ((l.src * speed) % len + len) % len
            if (l.alpha >= 0.99f) lastSrcT = trimA + local
            val b = videoFrame(v, trimA + local)
            val p = if (l.tint != 0) Paint(bmpPaint).apply {
                colorFilter = PorterDuffColorFilter(l.tint, PorterDuff.Mode.MULTIPLY); alpha = (255 * l.alpha).toInt().coerceIn(0, 255)
                blendMode = android.graphics.BlendMode.SCREEN
            } else bmpPaint.also { it.alpha = (255 * l.alpha).toInt().coerceIn(0, 255) }
            // preenche cortando o excesso (center-crop)
            val s = max(w / b.width, h / b.height)
            val dw = b.width * s; val dh = b.height * s
            c.drawBitmap(b, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), p)
        }
        bmpPaint.alpha = 255
        if (!partsOutside) for (s in stickers) videoSticker(c, s, w, h, t)
    }

    // ------------------------------------------------------------------ partes: sem filtro / sai do quadro

    private var lastSrcT = 0f
    private val cutCache = HashMap<String, android.graphics.Bitmap>()
    private fun videoCut(kind: Int, mask: android.graphics.Bitmap?): android.graphics.Bitmap? {
        val v = video ?: return null
        mask ?: return null
        val key = "$kind/${System.identityHashCode(mask)}"
        cutCache[key]?.let { return it }
        if (cutCache.size > 6) cutCache.clear()
        // sem filtro = quadro cru; sai do quadro = quadro com ajustes/filme (igual ao de dentro da moldura)
        val src = if (kind == 0) v.frameAt(lastSrcT) else videoFrame(v, lastSrcT)
        return Parts.cutout(src, mask).also { cutCache[key] = it }
    }

    /** Moldura (normalizada) que corta a parte escolhida: ela fica metade dentro, metade fora. */
    /** Lado por onde a parte sai (0 cima, 1 baixo, 2 esquerda, 3 direita) — calculado em [cardRect]. */
    var usedSide = 3; private set

    fun cardRect(w: Float, h: Float): RectF {
        var l = 0.08f; var tp = 0.1f; var r = 0.92f; var b = 0.9f
        popBox?.let { pb ->
            val side = if (popSide >= 0) popSide else listOf(pb.top - 0.06f, 1f - pb.bottom, pb.left, 1f - pb.right).withIndex().minBy { it.value }.index
            usedSide = side
            when (side) {
                0 -> tp = (pb.top + pb.height() * 0.5f).coerceIn(0.1f, 0.5f)
                1 -> b = (pb.bottom - pb.height() * 0.5f).coerceIn(0.5f, 0.9f)
                2 -> l = (pb.left + pb.width() * 0.5f).coerceIn(0.08f, 0.5f)
                else -> r = (pb.right - pb.width() * 0.5f).coerceIn(0.5f, 0.92f)
            }
        }
        return RectF(l * w, tp * h, r * w, b * h)
    }

    private fun popPulse(t: Float): Float = when (popAnim) {
        PopAnim.FIXO -> 0f
        PopAnim.BALANCO -> 0.35f
        PopAnim.BATIDA -> { val bpm = music?.bpm ?: bpm; val ph = (t * bpm / 60f) % 1f; kotlin.math.exp(-ph * 5f) }
        PopAnim.POP -> { val u = (t / period) % 1f; val e = if (u < 0.3f) u / 0.3f else if (u < 0.75f) 1f else 1f - (u - 0.75f) / 0.25f; e * e * (3 - 2 * e) }
    }
    private fun cardTilt(t: Float) = when (popAnim) { PopAnim.BALANCO -> 3f * sin(t * 2f * PI.toFloat() / period); PopAnim.FIXO -> -2f; else -> -2f + 1.2f * sin(t * 1.3f) }

    private var backdrop: android.graphics.Bitmap? = null
    private var backdropOf: Any? = null

    /** A foto/vídeo dentro de uma moldura que balança, e a parte escolhida saindo dela (de verdade, com recorte). */
    private fun drawPopFrame(c: Canvas, w: Float, h: Float, t: Float, pf: PartyFx.Frame?) {
        val base = flat ?: video?.frameAt(lastSrcT)
        // fundo: a própria foto bem desfocada e escura
        if (base != null && backdropOf !== (flat ?: video)) {
            val sm = android.graphics.Bitmap.createScaledBitmap(base, max(2, base.width / 28), max(2, base.height / 28), true)
            backdrop = sm; backdropOf = flat ?: video
        }
        backdrop?.let { c.drawBitmap(it, null, RectF(0f, 0f, w, h), bmpPaint) }
        c.drawRect(0f, 0f, w, h, Paint().apply { color = Color.argb(110, 18, 7, 31) })
        val card = cardRect(w, h)
        val pulse = popPulse(t)
        c.save(); c.rotate(cardTilt(t), card.centerX(), card.centerY())
        // moldura (polaroid / borda fina) com sombra
        val bw = when (frameStyle) { 0 -> w * 0.035f; 1 -> w * 0.012f; else -> 0f }
        val outer = RectF(card.left - bw, card.top - bw, card.right + bw, card.bottom + bw * (if (frameStyle == 0) 3.2f else 1f))
        c.drawRoundRect(RectF(outer).apply { offset(w * 0.01f, w * 0.018f) }, w * 0.012f, w * 0.012f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(90, 0, 0, 0) })
        if (bw > 0f) c.drawRoundRect(outer, w * 0.012f, w * 0.012f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(250, 248, 244) })
        val sc3 = if (use3D && !isVideo) scene else null
        c.save(); c.clipRect(card)
        if (sc3 != null) drawPhoto(c, w, h, t) else if (isVideo) drawVideo(c, w, h, t, pf) else drawFlat(c, w, h, t)
        c.restore()
        // a parte saindo: mesma posição da foto (encaixa perfeito) e pulando um pouco para fora
        val cut = if (isVideo) videoCut(1, videoMasks?.invoke(lastSrcT)?.second) else popCut
        val pb = popBox
        if (cut != null && pb != null) {
            // sem aumentar o recorte (o braço tem que continuar contínuo na borda da moldura):
            // o "pulo" é a parte se soltando da foto — sombra que cresce e se afasta
            val dst = coverRect(cut, w, h)
            c.save()
            // no 3D a parte anda junto com você (mesma câmera da camada da pessoa)
            val cam3 = sc3?.let { camAt(it, t) }
            fun put(p: Paint) { if (sc3 != null && cam3 != null) sc3.drawLikePerson(c, cut, w, h, cam3.first, cam3.second, p) else c.drawBitmap(cut, null, dst, p) }
            for ((k, al) in listOf(1f to 70, 2.2f to 45)) {
                c.save(); c.translate(w * 0.006f * k * (0.6f + 2.4f * pulse), w * 0.010f * k * (0.6f + 2.4f * pulse))
                put(Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = PorterDuffColorFilter(Color.argb(al, 0, 0, 0), PorterDuff.Mode.SRC_IN) })
                c.restore()
            }
            put(bmpPaint)
            c.restore()
        }
        // figurinhas "atrás de" partes: com a mesma inclinação da foto, as partes por cima
        if (layered && sc3 == null && !isVideo) drawLayered(c, w, h, t)
        c.restore()
    }

    private fun coverRect(b: android.graphics.Bitmap, w: Float, h: Float): RectF {
        val s = max(w / b.width, h / b.height); val dw = b.width * s; val dh = b.height * s
        return RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2)
    }

    /** Depois do filtro: partes sem filtro por cima (no mesmo lugar) e as figurinhas. */
    private fun drawPartsAndStickers(c: Canvas, w: Float, h: Float, t: Float) {
        val prot = if (isVideo) videoCut(0, videoMasks?.invoke(lastSrcT)?.first) else protectCut
        if (prot != null) {
            c.save()
            if (popOn) { val card = cardRect(w, h); c.rotate(cardTilt(t), card.centerX(), card.centerY()); c.clipRect(card) }
            c.drawBitmap(prot, null, coverRect(prot, w, h), bmpPaint)
            c.restore()
        }
        if (isVideo) for (s in stickers) videoSticker(c, s, w, h, t) else flatStickers(c, w, h, t)
    }

    /** Aura da pose (0..1), definida a cada quadro da festa. */
    private var aura = 0f

    /** Câmera 3D no tempo t (e a força usada). */
    private fun camAt(sc: Scene3D, t: Float): Pair<Scene3D.Cam, Float> {
        // na festa a câmera dá uma volta por compasso (4 batidas) e mais ampla: o vai-e-volta aparece
        val party = partyActive
        val u = if (party) ((t / (music?.let { 4f * 60f / it.bpm } ?: (period * 0.6f))) % 1f) else (t / period) % 1f
        val amt0 = if (party) amount * 1.5f else amount
        // sem buracos: pessoa um pouco maior + movimento que volta antes de mostrar o fundo escondido
        val sf = if (!noHoles) floatArrayOf(1f, amt0) else if (blockingSafe) sc.safe(motion, amt0) else sc.safeAsync(motion, amt0)
        sc.personScale = sf[0]
        return sc.cam(motion, u, sf[1]) to sf[1]
    }

    private fun drawPhoto(c: Canvas, w: Float, h: Float, t: Float) {
        val sc = scene ?: return
        val (cam, amt) = camAt(sc, t)
        // Intensidade zero (ou aguardando um cálculo seguro) conserva a foto original.
        // Ainda compõe as camadas quando há adesivos/objetos com oclusão.
        if (amt == 0f && stickers.isEmpty() && objects.isEmpty() && aura <= 0.02f) {
            drawFlat(c, w, h, t); return
        }
        sc.drawBg(c, w, h, cam, amt)
        val front = ArrayList<() -> Unit>()
        for (s in stickers) {
            val st = stickerState(sc, s, t)
            val p = sc.toScreen(st[0], st[1], st[3], cam, amt, w, h)
            val draw = { drawSticker(c, s, p[0], p[1], st[2], st[4], w, t) }
            if (st[5] > 0.5f) draw() else front += draw
        }
        // interações dos objetos: presas ao fundo (andam com ele no 3D), atrás de você
        for (o in objects) {
            val a = sc.toScreen(o.rect.left, o.rect.top, sc.depthBg(o.rect.centerX(), o.rect.centerY()), cam, amt, w, h)
            val b2 = sc.toScreen(o.rect.right, o.rect.bottom, sc.depthBg(o.rect.centerX(), o.rect.centerY()), cam, amt, w, h)
            val rr = RectF(a[0], a[1], b2[0], b2[1])
            if (o.motion != ObjectFx.Motion.NONE && o.motion != ObjectFx.Motion.RAIN && o.motion != ObjectFx.Motion.RAIN_BEHIND) o.fillPatch?.let { fp -> o.fillRect?.let { fr ->
                val fa = sc.toScreen(fr.left, fr.top, sc.depthBg(fr.centerX(), fr.centerY()), cam, amt, w, h); val fb = sc.toScreen(fr.right, fr.bottom, sc.depthBg(fr.centerX(), fr.centerY()), cam, amt, w, h)
                c.drawBitmap(fp, null, RectF(fa[0], fa[1], fb[0], fb[1]), bmpPaint) } }
            ObjectFx.draw(c, o, rr, t, flat, flat?.let { RectF(0f, 0f, w, h) }, music?.bpm)
            // no 3D a pessoa é desenhada depois: "chover por trás" acontece naturalmente
            if (o.motion != ObjectFx.Motion.NONE) ObjectFx.drawMotion(c, o, rr, t, w, h, null)
        }
        if (aura > 0.02f) {
            // aura de diva: silhueta rosa/dourada brilhando atrás de você
            val fx = sc.pcx * w; val fy = (sc.pcy - sc.ph * 0.2f) * h
            for ((k, col) in listOf(1.06f to Color.rgb(255, 120, 210), 1.03f to Color.rgb(255, 225, 150))) {
                c.save(); c.scale(k, k, fx, fy)
                sc.drawPerson(c, w, h, cam, amt, Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = PorterDuffColorFilter(col, PorterDuff.Mode.SRC_IN); alpha = (200 * aura).toInt().coerceIn(0, 255)
                })
                c.restore()
            }
        }
        sc.drawPerson(c, w, h, cam, amt)
        front.forEach { it() }
    }

    /** [x, y, escala, profundidade, opacidade, atrás(1/0)] do adesivo no tempo t. */
    private fun stickerState(sc: Scene3D, s: Placed, t: Float): FloatArray {
        val cyc = t / period + s.phase
        val p = cyc - floor(cyc)
        return when (s.mode) {
            Placed.Mode.FRONT -> floatArrayOf(s.x, s.y, 1f, 0.08f, 1f, 0f)
            Placed.Mode.BACK -> floatArrayOf(s.x, s.y, 1f, 0.55f, 1f, 1f)
            Placed.Mode.ORBIT -> {
                val a = 2 * PI.toFloat() * p
                val rx = max(abs(s.x - sc.pcx), sc.pw * 0.62f)
                val z = sin(a)                             // >0 = na frente
                floatArrayOf(sc.pcx + rx * cos(a), s.y + 0.025f * z, 1f + 0.28f * z, (0.3f - 0.22f * z).coerceIn(0.05f, 0.6f), 1f, if (z < 0f) 1f else 0f)
            }
            Placed.Mode.PASS -> {
                // nasce atrás de você (perto do centro) e sai para a posição escolhida, crescendo
                val e = p * p * (3 - 2 * p)
                val sx = sc.pcx + (s.x - sc.pcx) * 0.12f; val sy = sc.pcy + (s.y - sc.pcy) * 0.3f
                val x = sx + (s.x - sx) * e; val y = sy + (s.y - sy) * e
                val behind = sc.maskAt(x, y) > 0.35f && e < 0.85f
                val a = min(1f, p / 0.08f) * min(1f, (1f - p) / 0.1f)
                floatArrayOf(x, y, 0.45f + 0.7f * e, if (behind) 0.4f else 0.1f, a, if (behind) 1f else 0f)
            }
            Placed.Mode.RAIN -> {
                val y = -0.1f + 1.2f * p
                val behind = (floor(cyc).toInt() + (s.phase * 10).toInt()) % 2 == 0
                floatArrayOf(s.x + 0.03f * sin(t * 2f + s.phase * 6f), y, if (behind) 0.8f else 1.1f, if (behind) 0.6f else 0.08f, 1f, if (behind) 1f else 0f)
            }
        }
    }

    private fun drawSticker(c: Canvas, s: Placed, px: Float, py: Float, scale: Float, alpha: Float, w: Float, t: Float) {
        val size = s.size * w * scale
        s.lastRect.set(px - size / 2, py - size / 2, px + size / 2, py + size / 2)
        if (alpha <= 0.01f) return
        // linha do tempo: só aparece no trecho escolhido (o tempo do post)
        if (s.tIn > 0f || s.tOut < Float.MAX_VALUE) { val pt = postTime(t); if (pt < s.tIn || pt > s.tOut) return }
        val save = if (alpha < 0.99f) c.saveLayerAlpha(s.lastRect.left - size, s.lastRect.top - size, s.lastRect.right + size, s.lastRect.bottom + size, (255 * alpha).toInt())
        else c.save()
        c.translate(px, py); c.rotate(s.rot); c.scale(size, size)
        // textos animados começam junto com o post (letras caindo etc.)
        val st = if (s.sticker.id.startsWith("txt:")) postTime(t) - s.tIn.coerceAtMost(postTime(t)) else t + s.phase * 3f
        try { s.sticker.draw(c, st) } catch (_: Exception) {}
        c.restoreToCount(save)
    }

    // ------------------------------------------------------------------ travada de jogo

    /**
     * Glitch de jogo: faixas horizontais do próprio quadro deslocadas (como vídeo corrompido)
     * e blocos de "pixel corrompido".
     */
    private fun drawGlitch(cv: Canvas, w: Float, h: Float, t: Float, a: Float) {
        val key = (t * 12).toInt()
        val rnd = kotlin.random.Random(key)
        // faixas: desenha a própria cena de novo deslocada, recortada em faixas finas
        val n = 3 + (5 * a).toInt()
        for (i in 0 until n) {
            val y = rnd.nextFloat() * h; val hh = h * (0.01f + 0.05f * rnd.nextFloat())
            val dx = (rnd.nextFloat() - 0.5f) * w * 0.12f * a
            cv.save(); cv.clipRect(0f, y, w, y + hh); cv.translate(dx, 0f)
            val p = Paint().apply { color = if (i % 2 == 0) Color.argb(70, 255, 0, 150) else Color.argb(70, 0, 230, 255); blendMode = android.graphics.BlendMode.SCREEN }
            cv.drawRect(-dx, y, w - dx, y + hh, p)
            cv.restore()
        }
        // blocos de "pixel corrompido" com cores do próprio quadro (tons neutros + neon)
        val nb = (6 + 14 * a).toInt()
        for (i in 0 until nb) {
            val bw = w * (0.03f + 0.1f * rnd.nextFloat()); val bh = bw * (0.3f + 0.7f * rnd.nextFloat())
            val x = rnd.nextFloat() * (w - bw); val y = rnd.nextFloat() * (h - bh)
            val c = when (rnd.nextInt(5)) { 0 -> Color.rgb(255, 0, 140); 1 -> Color.rgb(0, 230, 255); 2 -> Color.rgb(140, 255, 0); 3 -> Color.BLACK; else -> Color.WHITE }
            cv.drawRect(x, y, x + bw, y + bh, Paint().apply { color = c; alpha = (110 + 120 * rnd.nextFloat() * a).toInt().coerceIn(0, 255); blendMode = android.graphics.BlendMode.DIFFERENCE })
        }
        // linhas de varredura
        if (a > 0.5f) {
            val lp = Paint().apply { color = Color.argb((40 * a).toInt(), 0, 0, 0) }
            var y = 0f; val step = max(3f, h / 240f)
            while (y < h) { cv.drawRect(0f, y, w, y + step * 0.5f, lp); y += step }
        }
    }

    /** HUD de jogo: FPS e ping no canto, ficam vermelhos e disparam quando trava; "carregando" se congelar. */
    private fun drawHud(cv: Canvas, w: Float, h: Float, t: Float, f: PartyFx.Frame) {
        val bad = f.fps < 30
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = w * 0.038f; typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
            color = if (bad) Color.rgb(255, 60, 60) else Color.rgb(120, 255, 120); setShadowLayer(w * 0.006f, 0f, 0f, Color.BLACK)
        }
        cv.drawText("FPS %2d".format(f.fps), w * 0.05f, h * 0.07f, tp)
        tp.color = if (f.ping > 200) Color.rgb(255, 60, 60) else Color.rgb(255, 230, 120)
        cv.drawText("PING %dms".format(f.ping), w * 0.05f, h * 0.07f + w * 0.05f, tp)
        if (f.frozenFor > 0.15f) {
            // "carregando…": anel girando no meio
            val r = w * 0.06f; val cx = w / 2; val cy = h / 2
            val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = r * 0.22f; strokeCap = Paint.Cap.ROUND; color = Color.WHITE }
            cv.drawCircle(cx, cy, r * 1.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(110, 0, 0, 0) })
            cv.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), (t * 400f) % 360f, 270f, false, ring)
        }
    }

    /** Explosão de brilhos em volta do rosto (momento "pose" da Diva). */
    private fun drawSparkles(c: Canvas, cx: Float, cy: Float, w: Float, t: Float, a: Float) {
        val sc = scene
        // em volta do ROSTO (≈ 45% da largura da pessoa)
        val rx = ((sc?.pw ?: 0.4f) * w * 0.42f).coerceAtLeast(w * 0.12f); val ry = rx * 1.25f
        for (i in 0 until 18) {
            val ang = i * 2.399f + 0.3f
            val rr = 0.9f + 0.7f * ((i * 0.618f) % 1f)
            val x = cx + kotlin.math.cos(ang) * rx * rr; val y = cy + kotlin.math.sin(ang) * ry * rr
            val tw = 0.5f + 0.5f * sin(t * 9f + i * 1.7f)
            val size = w * (0.03f + 0.045f * ((i * 0.37f) % 1f)) * (0.6f + 0.6f * tw) * a
            val col = if (i % 3 == 0) Color.rgb(255, 215, 120) else if (i % 3 == 1) Color.rgb(255, 170, 230) else Color.WHITE
            c.save(); c.translate(x, y); c.rotate(t * 90f + i * 20f)
            c.drawPath(Stickers.sparkle(size * 1.8f), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; alpha = (90 * a).toInt().coerceIn(0, 255) })
            c.drawPath(Stickers.sparkle(size), Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; alpha = (255 * a).toInt().coerceIn(0, 255) })
            c.restore()
        }
    }

    /** Adesivo sob o dedo (de cima para baixo). */
    fun hit(x: Float, y: Float): Placed? = stickers.lastOrNull { val r = RectF(it.lastRect); r.inset(-r.width() * 0.15f, -r.height() * 0.15f); r.contains(x, y) }
}
