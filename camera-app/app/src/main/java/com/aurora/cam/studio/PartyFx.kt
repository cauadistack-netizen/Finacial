package com.aurora.cam.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.ByteArrayOutputStream
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Quadros de um vídeo guardados comprimidos na memória (decodifica sob demanda). */
class VideoSource private constructor(val frames: List<ByteArray>, val fps: Float, val width: Int, val height: Int) {
    val duration get() = frames.size / fps
    private var cacheIdx = -1
    private var cacheBmp: Bitmap? = null
    private val cache2 = LinkedHashMap<Int, Bitmap>(8, 0.75f, true)

    /** Quadro no tempo [s] (segundos, faz laço). */
    @Synchronized fun frameAt(s: Float): Bitmap {
        var i = floor(s * fps).toInt() % frames.size
        if (i < 0) i += frames.size
        cache2[i]?.let { return it }
        val reuse = if (cache2.size >= 6) cache2.entries.first().let { e -> cache2.remove(e.key); e.value } else null
        val bmp = BitmapFactory.decodeByteArray(frames[i], 0, frames[i].size, BitmapFactory.Options().apply {
            inMutable = true; if (reuse != null && !reuse.isRecycled) inBitmap = reuse
        })
        cache2[i] = bmp
        return bmp
    }

    companion object {
        /** GIF como vídeo editável (25 qps, respeitando o tempo de cada quadro; transparência vira branco). */
        fun fromGif(g: Gif, maxSec: Float = 20f): VideoSource {
            val fps = 25f
            val n = max(1, min((g.totalMs / 1000f * fps).roundToInt(), (maxSec * fps).toInt()))
            val out = ArrayList<ByteArray>()
            var last: Bitmap? = null; var lastBytes: ByteArray? = null
            for (k in 0 until n) {
                val f = g.frameAt(k / fps)
                if (f === last && lastBytes != null) { out += lastBytes; continue }
                val flat = Bitmap.createBitmap(f.width, f.height, Bitmap.Config.ARGB_8888).also { b -> android.graphics.Canvas(b).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(f, 0f, 0f, null) } }
                val bo = ByteArrayOutputStream(); flat.compress(Bitmap.CompressFormat.JPEG, 92, bo); flat.recycle()
                lastBytes = bo.toByteArray(); last = f; out += lastBytes
            }
            return VideoSource(out, fps, g.width, g.height)
        }

        /** Lê até [maxSec] segundos, a no máx. 30 qps, com o lado maior em [maxSide] px. */
        fun load(ctx: Context, uri: Uri, maxSec: Float = 12f, maxSide: Int = 1280, progress: (Float) -> Unit): VideoSource? {
            val mr = MediaMetadataRetriever()
            try {
                mr.setDataSource(ctx, uri)
                val count = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: return null
                val durMs = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
                val rot = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val srcFps = count * 1000f / max(1L, durMs)
                val step = max(1, (srcFps / 30f).roundToInt())
                val fps = srcFps / step
                val total = min(count, (maxSec * srcFps).toInt())
                val out = ArrayList<ByteArray>()
                var ow = 0; var oh = 0
                var i = 0
                while (i < total) {
                    val n = min(8 * step, total - i)
                    val batch = try { mr.getFramesAtIndex(i, n) } catch (e: Exception) { emptyList<Bitmap>() }
                    batch.forEachIndexed { k, b ->
                        if (k % step == 0) {
                            val s = min(1f, maxSide.toFloat() / max(b.width, b.height))
                            val m = Matrix().apply { postScale(s, s); if (rot != 0) postRotate(rot.toFloat()) }
                            val sc = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
                            ow = sc.width; oh = sc.height
                            val bo = ByteArrayOutputStream(); sc.compress(Bitmap.CompressFormat.JPEG, 90, bo); out += bo.toByteArray()
                            if (sc !== b) sc.recycle()
                        }
                        b.recycle()
                    }
                    if (batch.isEmpty()) break
                    i += n
                    progress(i.toFloat() / total)
                }
                return if (out.isEmpty()) null else VideoSource(out, fps, ow, oh)
            } catch (e: Exception) {
                android.util.Log.e("AuroraStudio", "video", e); return null
            } finally { mr.release() }
        }
    }
}

/** Música opcional: BPM e onde cai a primeira batida (segundos). */
class MusicSync(val bpm: Float, val phase: Float = 0f)

/**
 * Travadas (tipo jogo travando) + efeitos visuais, com música OPCIONAL:
 *  - sem música: as travadas acontecem no tempo delas (como um lag de verdade, irregular);
 *  - com música: travadas e efeitos caem nas batidas.
 */
object PartyFx {
    enum class Lag(val label: String) {
        NONE("Sem travada"), GAME("Lag de jogo"), STUTTER("Stutter"), FRAMEDROP("FPS caindo"), FREEZE("Congela"),
        REWIND("Rebobina"), PINGPONG("Ping-pong"), DIVA("Diva ✨"), MIX("Mix de travadas")
    }

    enum class Fx(val label: String) {
        GLITCH("Glitch de jogo"), HUD("HUD (FPS/ping)"), ZOOM("Zoom no impacto"), FLASH("Flash"), RGB("RGB"), SHAKE("Tremida"),
        ECHO("Rastro neon"), STROBE("Strobo"), FACE_ZOOM("Zoom no rosto"), AURA("Aura"), SPARKLE("Brilhos")
    }

    val DEFAULT_FX = setOf(Fx.GLITCH, Fx.ZOOM, Fx.RGB)

    class Layer(val src: Float, val alpha: Float, val tint: Int = 0)
    class Frame(val layers: List<Layer>, val beatU: Float, val beat: Int, val punch: Float, val flash: Float, val split: Float, val dark: Float,
                val faceZoom: Float = 0f, val sparkle: Float = 0f, val shakeX: Float = 0f, val shakeY: Float = 0f, val aura: Float = 0f,
                /** 0..1: quanto o quadro está "travado" (glitch de blocos, HUD vermelho). */
                val glitch: Float = 0f, val hud: Boolean = false, val fps: Int = 60, val ping: Int = 24, val frozenFor: Float = 0f)

    private fun smooth(u: Float) = u * u * (3 - 2 * u)
    private fun rnd(i: Int) = ((kotlin.math.sin(i * 12.9898 + 78.233) * 43758.5453) % 1.0).let { (it - floor(it)).toFloat() }

    /** Tempo de origem + estado da travada. */
    private class Timing(val src: Float, val lagging: Float, val accent: Float, val push: Float, val rewinding: Boolean,
                         val hitAge: Float, val fps: Int, val frozenFor: Float)

    // ------------------------------------------------------------------ sem música: lag irregular, como num jogo
    private class Event(val start: Float, val dur: Float, val type: Int, val q: Float)   // type: 0 congela, 1 stutter, 2 volta, 3 fps baixo
    private val schedules = HashMap<Lag, List<Event>>()

    @Synchronized private fun schedule(lag: Lag): List<Event> = schedules.getOrPut(lag) {
        val out = ArrayList<Event>(); var t = 0.5f; var i = 0
        while (t < 180f) {
            val r = rnd(i * 7 + lag.ordinal * 101)
            val type = when (lag) {
                Lag.FREEZE -> 0; Lag.STUTTER -> 1; Lag.REWIND -> 2; Lag.FRAMEDROP -> 3
                else -> if (r < 0.42f) 0 else if (r < 0.75f) 1 else if (r < 0.88f) 2 else 3
            }
            val dur = when (type) { 0 -> 0.12f + 0.45f * rnd(i * 3 + 1); 1 -> 0.25f + 0.35f * rnd(i * 5 + 2); 2 -> 0.2f + 0.2f * rnd(i + 9); else -> 0.5f + 0.6f * rnd(i + 4) }
            out += Event(t, dur, type, 0.06f + 0.06f * rnd(i * 11 + 3))
            // às vezes um "micro-travadinha" logo depois (bem de jogo)
            if (lag == Lag.GAME && rnd(i * 13) < 0.35f) out += Event(t + dur + 0.12f, 0.06f + 0.05f * rnd(i * 17), 0, 0.08f)
            t += dur + 0.45f + 1.1f * rnd(i * 19 + 5)
            i++
        }
        out
    }

    private fun freeTiming(lag: Lag, t: Float): Timing {
        if (lag == Lag.NONE) return Timing(t, 0f, 0f, 0f, false, 9f, 60, 0f)
        if (lag == Lag.PINGPONG) { val p = (t / 1.2f) % 2f; val tri = if (p < 1f) p else 2f - p; return Timing(floor(t / 2.4f) * 0.6f + smooth(tri) * 1.2f, 0f, 0f, 0f, p >= 1f, 9f, 60, 0f) }
        val ev = schedule(if (lag == Lag.DIVA || lag == Lag.MIX) Lag.GAME else lag)
        var last: Event? = null
        for (e in ev) { if (e.start > t) break; last = e }
        val e = last ?: return Timing(t, 0f, 0f, 0f, false, 9f, 60, 0f)
        val age = t - e.start
        val after = age - e.dur
        if (after >= 0f) return Timing(t, 0f, 0f, 0f, false, after, 60, 0f)    // passou: pula para o "agora" (alcança o tempo)
        return when (e.type) {
            0 -> Timing(e.start, 1f, 0.6f, 0f, false, age, 1 + (5 * rnd((t * 10).toInt())).toInt(), age)
            1 -> Timing(e.start + (age % e.q), 0.8f, 0.3f, 0f, false, age % e.q, 12 + (8 * rnd((t * 20).toInt())).toInt(), 0f)
            2 -> Timing(e.start - age * 1.8f, 0.6f, 0.4f, 0f, true, age, 24, 0f)
            else -> { val f = 6f + 6f * rnd(e.start.toInt()); Timing(floor(t * f) / f, 0.35f, 0f, 0f, false, (t * f) % 1f / f, f.toInt(), 0f) }
        }
    }

    // ------------------------------------------------------------------ com música: tudo cai nas batidas
    private fun beatTiming(lag0: Lag, t: Float, B: Float, k: Int, u: Float): Timing {
        val lag = if (lag0 == Lag.MIX) arrayOf(Lag.GAME, Lag.STUTTER, Lag.DIVA, Lag.REWIND, Lag.FRAMEDROP)[(k / 8) % 5] else lag0
        val age = u * B
        return when (lag) {
            Lag.NONE, Lag.MIX -> Timing(t, 0f, 0f, 0f, false, age, 60, 0f)
            Lag.GAME -> {
                // compasso de 4: normal, normal, trava na metade, stutter rápido
                val b = k % 4
                when (b) {
                    2 -> if (u < 0.5f) Timing(t, 0f, 0f, 0f, false, age, 60, 0f) else Timing((k + 0.5f) * B, 1f, 0.6f, 0f, false, (u - 0.5f) * B, 3, (u - 0.5f) * B)
                    3 -> { val q = B / 8; Timing((k + 0f) * B - B * 0.5f + (age % q), 0.8f, 0.3f, 0f, false, age % q, 15, 0f) }
                    else -> Timing(t, 0f, 0f, 0f, false, age, 60, 0f)
                }
            }
            Lag.STUTTER -> { val cb = k / 2; val back = k % 2 == 1 && cb % 2 == 1; Timing((cb + if (back) 1f - u else u) * B, if (k % 2 == 1) 0.6f else 0f, 0.3f, 0f, back, age, if (k % 2 == 1) 20 else 60, 0f) }
            Lag.FRAMEDROP -> { val f = if (k % 2 == 0) 8f else 60f; Timing(floor(t * f) / f, if (f < 30f) 0.4f else 0f, 0f, 0f, false, age, f.toInt(), 0f) }
            Lag.FREEZE -> { val fr = u >= 0.6f; Timing((k + if (fr) 0.6f else u) * B, if (fr) 1f else 0f, if (fr) 0.7f else 0f, 0f, false, age, if (fr) 2 else 60, if (fr) (u - 0.6f) * B else 0f) }
            Lag.REWIND -> { val cyc = k / 4; val b = k % 4; val s0 = cyc * 2 * B
                if (b < 3) Timing(s0 + (b + u) * B, 0f, 0f, 0f, false, age, 60, 0f) else Timing(s0 + (3f - smooth(u)) * B, 0.6f, 0.6f, 0f, true, age, 24, 0f) }
            Lag.PINGPONG -> { val p = (k % 2 + u) / 2f; val tri = if (p < 0.5f) p * 2f else 2f - p * 2f; Timing((k / 2) * 0.5f * B + smooth(tri) * B, 0f, 0f, 0f, p >= 0.5f, age, 60, 0f) }
            Lag.DIVA -> {
                val ph = k / 8; val b = k % 8; val s0 = ph * 6 * B
                when (b) {
                    0, 1, 2 -> { val half = if (u < 0.5f) u * 2f else (u - 0.5f) * 2f; Timing(s0 + (b + 0.5f * half) * B, 0.3f, 0f, 0f, false, (if (u < 0.5f) u else u - 0.5f) * B, 60, 0f) }
                    3 -> Timing(s0 + (3f - 2f * smooth(u)) * B, 0.6f, 0.5f, 0f, true, age, 24, 0f)
                    4, 5 -> { val v = (b - 4 + u) / 2f; Timing(s0 + (1f + 0.35f * v) * B, 0f, 0f, smooth(v), false, 9f, 60, 0f) }
                    6 -> Timing(s0 + 1.35f * B, 1f, 1f, 1f - 0.3f * u, false, age, 2, age)
                    else -> { val e = u * u; Timing(s0 + (1.35f + 4.65f * e) * B, 0.2f, 0.3f, 0.7f * (1f - e), false, age, 60, 0f) }
                }
            }
        }
    }

    fun frame(lag: Lag, fx: Set<Fx>, t: Float, music: MusicSync?, intensity: Float): Frame {
        val B = if (music != null) 60f / music.bpm else 0.5f
        val tb = if (music != null) t - music.phase else t
        val k = floor(tb / B).toInt(); val u = tb / B - k
        val tm = if (music != null) beatTiming(lag, t, B, k, u) else freeTiming(lag, t)
        val I = intensity
        // impacto: na batida (com música) ou no começo de cada travada (sem música)
        val hit = if (music != null) exp(-u * 7f) else exp(-tm.hitAge / 0.09f) * (if (tm.lagging > 0f || tm.hitAge < 0.3f) 1f else 0f)
        val bar = music != null && k % 4 == 0
        val acc = tm.accent
        val punch = if (Fx.ZOOM in fx) 0.07f * I * hit * (if (bar) 1.4f else 1f) else 0f
        val flash = if (Fx.FLASH in fx) (0.22f * I * hit * (if (music == null || bar) 1f else 0.45f) + 0.35f * I * acc * hit).coerceAtMost(0.8f) else 0f
        val split = if (Fx.RGB in fx) 0.005f * I * hit + 0.008f * I * tm.lagging + (if (tm.rewinding) 0.008f * I else 0f) else 0f
        var shx = 0f; var shy = 0f
        if (Fx.SHAKE in fx) { val a = (0.008f * hit + 0.006f * tm.lagging) * I; shx = a * kotlin.math.sin(t * 61f); shy = a * 0.7f * kotlin.math.cos(t * 47f) }
        val dark = if (Fx.STROBE in fx && music != null && floor(u * 4).toInt() % 2 == 1) 0.5f * I else if (Fx.STROBE in fx && tm.lagging > 0.5f && (t * 16).toInt() % 2 == 0) 0.4f * I else 0f
        val faceZoom = if (Fx.FACE_ZOOM in fx) 0.15f * I * max(tm.push, if (music != null && lag != Lag.DIVA) 0.5f * smooth(((k % 4) + u) / 4f) else 0.08f * tm.lagging) else 0f
        val moment = max(acc, if (bar) exp(-u * 3f) * 0.6f else 0f)
        val layers = ArrayList<Layer>()
        if (Fx.ECHO in fx) {
            val d = if (music != null) B / 4 else 0.1f
            layers += Layer(tm.src - 3 * d, 0.2f * I, 0xFF00E5FF.toInt()); layers += Layer(tm.src - 2 * d, 0.28f * I, 0xFFFF2BD6.toInt())
            layers += Layer(tm.src - d, 0.38f * I, 0xFFFFD36B.toInt())
        }
        layers += Layer(tm.src, 1f)
        val glitch = if (Fx.GLITCH in fx) (tm.lagging * I).coerceIn(0f, 1f) else 0f
        val ping = if (tm.lagging > 0.5f) 400 + (599 * rnd((t * 7).toInt())).toInt() else 18 + (14 * rnd((t * 3).toInt())).toInt()
        return Frame(layers, u, k, punch, flash, split, dark, faceZoom, if (Fx.SPARKLE in fx) moment * I else 0f, shx, shy,
            if (Fx.AURA in fx) moment * I else 0f, glitch, Fx.HUD in fx, tm.fps, ping, tm.frozenFor)
    }
}
