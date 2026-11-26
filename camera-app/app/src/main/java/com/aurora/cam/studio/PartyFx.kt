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

/**
 * Edição de festa no ritmo (BPM): o tempo do vídeo é remapeado batida a batida.
 * Cada estilo devolve as camadas (tempo de origem, opacidade) a desenhar no tempo t.
 */
object PartyFx {
    enum class Style(val label: String) {
        DIVA("Diva ✨"), STUTTER("Vai e volta"), REWIND("Rebobina DJ"), VELOCITY("Velocity"), ECHO("Eco neon"), STROBE("Strobo"), MIX("Mix festa")
    }

    class Layer(val src: Float, val alpha: Float, val tint: Int = 0)
    class Frame(val layers: List<Layer>, val beatU: Float, val beat: Int, val punch: Float, val flash: Float, val split: Float, val dark: Float,
                /** zoom extra em direção ao rosto (0..) e explosão de brilhos (0..1). */
                val faceZoom: Float = 0f, val sparkle: Float = 0f, val shakeX: Float = 0f, val shakeY: Float = 0f)

    private fun smooth(u: Float) = u * u * (3 - 2 * u)

    fun frame(style0: Style, t: Float, bpm: Float, intensity: Float): Frame {
        val B = 60f / bpm
        val k = floor(t / B).toInt()
        val u = t / B - k
        val style = if (style0 == Style.MIX) arrayOf(Style.DIVA, Style.STUTTER, Style.REWIND, Style.VELOCITY, Style.ECHO)[(k / 8) % 5] else style0
        val hit = exp(-u * 7f)
        var punch = 0.07f * intensity * hit
        var flash = 0f
        var split = 0.004f * intensity * hit
        var dark = 0f
        var faceZoom = 0f; var sparkle = 0f; var shx = 0f; var shy = 0f
        val layers: List<Layer> = when (style) {
            Style.DIVA -> {
                // frase de 8 batidas: ta-ta (stutter) · rebobina brilhando · câmera lenta no rosto · POSE (congela + flash + brilhos) · arranque
                val ph = k / 8; val b = k % 8; val s0 = ph * 6 * B
                when (b) {
                    0, 1, 2 -> {
                        // cada batida: metade toca, metade repete ("ta-ta")
                        val half = if (u < 0.5f) u * 2f else (u - 0.5f) * 2f
                        punch = 0.09f * intensity * (if (u < 0.5f) exp(-u * 12f) else exp(-(u - 0.5f) * 12f))
                        if (b == 0) flash = 0.35f * intensity * exp(-u * 9f)
                        listOf(Layer(s0 + (b + 0.5f * half) * B, 1f))
                    }
                    3 -> {
                        val e = smooth(u)
                        split = 0.012f * intensity * (1f - u)
                        shx = 0.012f * intensity * kotlin.math.sin(u * 40f) * (1f - u); shy = 0.008f * intensity * kotlin.math.cos(u * 33f) * (1f - u)
                        val s = s0 + (3f - 2f * e) * B
                        listOf(Layer(s - 0.12f, 0.35f * intensity, 0xFFFF4FD8.toInt()), Layer(s - 0.06f, 0.45f * intensity, 0xFFFFD36B.toInt()), Layer(s, 1f))
                    }
                    4, 5 -> {
                        // câmera lenta entrando no rosto
                        val v = (b - 4 + u) / 2f
                        faceZoom = 0.16f * intensity * smooth(v)
                        listOf(Layer(s0 + (1f + 0.35f * v) * B, 1f))
                    }
                    6 -> {
                        // POSE: congela, flash forte e brilhos
                        faceZoom = 0.16f * intensity * (1f - 0.3f * u)
                        flash = 0.6f * intensity * exp(-u * 7f)
                        sparkle = exp(-u * 1.5f) * intensity
                        punch = 0.06f * intensity * exp(-u * 8f)
                        listOf(Layer(s0 + 1.35f * B, 1f))
                    }
                    else -> {
                        // arranque: rápido, com rastro rosa/dourado
                        val e = u * u
                        faceZoom = 0.11f * intensity * (1f - e)
                        val s = s0 + (1.35f + 4.65f * e) * B
                        listOf(Layer(s - 0.15f, 0.3f * intensity, 0xFFFFD36B.toInt()), Layer(s - 0.08f, 0.4f * intensity, 0xFFFF4FD8.toInt()), Layer(s, 1f))
                    }
                }
            }
            Style.STUTTER -> {
                // cada batida de conteúdo toca duas vezes; na 2ª vez, batidas ímpares tocam para trás
                val cb = k / 2; val rep = k % 2
                val back = rep == 1 && cb % 2 == 1
                if (rep == 1) flash = 0.25f * intensity * exp(-u * 10f)
                listOf(Layer((cb + if (back) 1f - u else u) * B, 1f))
            }
            Style.REWIND -> {
                // 3 batidas para frente, 1 rebobinando (tipo scratch); avança 2 batidas por ciclo
                val cyc = k / 4; val b = k % 4; val s0 = cyc * 2 * B
                val s = if (b < 3) s0 + (b + u) * B else s0 + (3f - smooth(u)) * B
                if (b == 3) { split = 0.01f * intensity; punch = 0.05f * intensity }
                if (b == 0) flash = 0.3f * intensity * exp(-u * 9f)
                listOf(Layer(s, 1f))
            }
            Style.VELOCITY -> {
                // rápido saindo da batida e câmera lenta chegando na próxima
                val e = 1f - (1f - u) * (1f - u) * (1f - u)
                punch = 0.1f * intensity * hit
                listOf(Layer((k + e) * B * 1.6f, 1f))
            }
            Style.ECHO -> {
                val s = t
                val d = B / 4
                listOf(Layer(s - 3 * d, 0.22f * intensity, 0xFF00E5FF.toInt()), Layer(s - 2 * d, 0.3f * intensity, 0xFFFF2BD6.toInt()),
                    Layer(s - d, 0.4f * intensity, 0xFF00E5FF.toInt()), Layer(s, 1f))
            }
            Style.STROBE -> {
                val q = floor(u * 4).toInt()
                dark = if (q % 2 == 1) 0.55f * intensity else 0f
                flash = if (q == 0) 0.35f * intensity * exp(-u * 16f) else 0f
                listOf(Layer(t, 1f))
            }
            Style.MIX -> listOf(Layer(t, 1f))
        }
        return Frame(layers, u, k, punch, flash, split, dark, faceZoom, sparkle, shx, shy)
    }
}
