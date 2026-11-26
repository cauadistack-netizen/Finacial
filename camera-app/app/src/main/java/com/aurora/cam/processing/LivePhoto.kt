package com.aurora.cam.processing

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/** Clipe de uma Live Photo: quadros em baixa resolução e o instante da foto. */
class LiveClip(val frames: List<YuvFrame>, val keyTimestampNs: Long)

/**
 * Buffer circular com o último ~1,5 s do preview (em baixa resolução).
 * Ao tirar a foto, congela o "antes" e junta o "depois".
 */
class LiveRing(
    private val preNs: Long = 1_500_000_000L,
    private val postFrames: Int = 36,
    fps: Int = 24,
) {
    private val minDt = (1e9 / fps * 0.75).toLong()
    private val pre = ArrayDeque<YuvFrame>()
    private var lastTs = 0L
    private var clip: ArrayList<YuvFrame>? = null
    private var post = 0
    private var key = 0L
    private var pending: CompletableDeferred<LiveClip>? = null

    @Synchronized
    fun push(f: YuvFrame) {
        if (f.timestampNs - lastTs < minDt) return
        lastTs = f.timestampNs
        clip?.let { c ->
            c += f
            post++
            if (post >= postFrames) {
                pending?.complete(LiveClip(c, key))
                clip = null
                pending = null
            }
        }
        pre.addLast(f)
        while (pre.isNotEmpty() && pre.first().timestampNs < f.timestampNs - preNs) pre.removeFirst()
    }

    /** Começa um clipe no instante atual. null se ainda não há quadros suficientes. */
    @Synchronized
    fun begin(): CompletableDeferred<LiveClip>? {
        if (pre.size < 6 || clip != null) return null
        key = pre.last().timestampNs
        clip = ArrayList(pre)
        post = 0
        return CompletableDeferred<LiveClip>().also { pending = it }
    }

    /** Últimos [n] quadros (para medir o tremor na própria imagem). */
    @Synchronized
    fun recent(n: Int): List<YuvFrame> = pre.toList().takeLast(n)

    @Synchronized
    fun clear() {
        pre.clear(); clip = null; pending?.cancel(); pending = null; lastTs = 0
    }
}

object LiveStabilizer {
    /** Movimento da imagem (px/s) medido nos quadros recentes — já inclui o efeito do OIS. */
    fun shakePxPerSec(frames: List<YuvFrame>): Float? {
        if (frames.size < 4) return null
        val speeds = ArrayList<Float>()
        for (i in 1 until frames.size) {
            val a = frames[i - 1]
            val b = frames[i]
            val dt = (b.timestampNs - a.timestampNs) / 1e9f
            if (dt <= 0f || dt > 0.2f) continue
            val g = Aligner.global(a, b, 6)
            speeds += hypot(g[0].toFloat(), g[1].toFloat()) / dt
        }
        if (speeds.isEmpty()) return null
        speeds.sort()
        return speeds[speeds.size / 2]
    }

    /**
     * Calcula a origem do recorte de cada quadro para estabilizar o clipe.
     * A trajetória da câmera é suavizada (gaussiana) e o recorte "anda" contra o tremor,
     * dentro da margem disponível. Retorna pares (x, y) pares (múltiplos de 2).
     */
    fun cropOrigins(frames: List<YuvFrame>, margin: Int, sigmaFrames: Float = 12f): List<IntArray> {
        val n = frames.size
        val px = FloatArray(n)
        val py = FloatArray(n)
        for (i in 1 until n) {
            val g = Aligner.global(frames[i - 1], frames[i], 6)
            px[i] = px[i - 1] + g[0]
            py[i] = py[i - 1] + g[1]
        }
        val sx = smooth(px, sigmaFrames)
        val sy = smooth(py, sigmaFrames)
        return List(n) { i ->
            val cx = (margin + (px[i] - sx[i])).roundToInt().coerceIn(0, 2 * margin)
            val cy = (margin + (py[i] - sy[i])).roundToInt().coerceIn(0, 2 * margin)
            intArrayOf(cx and 1.inv(), cy and 1.inv())
        }
    }

    fun smooth(v: FloatArray, sigma: Float): FloatArray {
        val r = (sigma * 3).toInt()
        val k = FloatArray(2 * r + 1) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }
        return FloatArray(v.size) { i ->
            var s = 0f; var ws = 0f
            for (j in -r..r) {
                val idx = (i + j).coerceIn(0, v.size - 1)
                s += v[idx] * k[j + r]; ws += k[j + r]
            }
            s / ws
        }
    }

    /** Tempos de apresentação (µs). Lacunas (ex.: durante o burst) são fechadas. */
    fun presentationTimesUs(frames: List<YuvFrame>, fps: Int = 24): LongArray {
        val frameUs = 1_000_000L / fps
        val out = LongArray(frames.size)
        for (i in 1 until frames.size) {
            var dt = (frames[i].timestampNs - frames[i - 1].timestampNs) / 1000
            if (dt <= 0 || dt > frameUs * 5 / 2) dt = frameUs
            out[i] = out[i - 1] + dt
        }
        return out
    }
}

object LiveEncoder {
    /**
     * Estabiliza (opcional), codifica em H.264 e devolve o MP4 + o instante da foto (µs).
     */
    fun encode(clip: LiveClip, stabilize: Boolean, rotationDeg: Int, tmp: File): Pair<ByteArray, Long>? {
        val frames = clip.frames
        if (frames.size < 6) return null
        val w = frames[0].width
        val h = frames[0].height
        val margin = if (stabilize) ((min(w, h) * 0.09f).toInt() and 1.inv()) else 0
        val cw = (w - 2 * margin) and 15.inv()
        val ch = (h - 2 * margin) and 15.inv()
        val origins = if (stabilize) LiveStabilizer.cropOrigins(frames, margin)
        else List(frames.size) { intArrayOf(((w - cw) / 2) and 1.inv(), ((h - ch) / 2) and 1.inv()) }
        val pts = LiveStabilizer.presentationTimesUs(frames)
        val keyIdx = frames.indices.minByOrNull { abs(frames[it].timestampNs - clip.keyTimestampNs) } ?: 0
        return try {
            encodeMp4(frames, origins, cw, ch, pts, rotationDeg, tmp)
            tmp.readBytes() to pts[keyIdx]
        } catch (e: Exception) {
            Log.e("AuroraCam", "Live: falha ao codificar", e)
            null
        } finally { tmp.delete() }
    }

    private fun encodeMp4(
        frames: List<YuvFrame>, origins: List<IntArray>, cw: Int, ch: Int,
        pts: LongArray, rotation: Int, out: File,
    ) {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, cw, ch).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 10_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 24)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer.setOrientationHint(rotation)
        val info = MediaCodec.BufferInfo()
        var track = -1
        var started = false
        var next = 0
        var eosSent = false
        var done = false
        val deadline = System.currentTimeMillis() + 15_000
        try {
            while (!done && System.currentTimeMillis() < deadline) {
                if (!eosSent) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        if (next < frames.size) {
                            val img = codec.getInputImage(i)!!
                            fill(img, frames[next], origins[next], cw, ch)
                            codec.queueInputBuffer(i, 0, cw * ch * 3 / 2, pts[next], 0)
                            next++
                        } else {
                            codec.queueInputBuffer(i, 0, 0, pts.last() + 41_000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosSent = true
                        }
                    }
                }
                while (true) {
                    val o = codec.dequeueOutputBuffer(info, if (eosSent) 10_000 else 0)
                    if (o == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start(); started = true
                        continue
                    }
                    if (o < 0) continue
                    val buf = codec.getOutputBuffer(o)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && started) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        muxer.writeSampleData(track, buf, info)
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { done = true; break }
                }
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            try { if (started) muxer.stop() } catch (_: Exception) {}
            muxer.release()
        }
        if (!done) throw IllegalStateException("codificador não terminou")
    }

    private fun fill(img: Image, f: YuvFrame, o: IntArray, cw: Int, ch: Int) {
        val w = f.width
        val ox = o[0]
        val oy = o[1]
        val yp = img.planes[0]
        val yb = yp.buffer
        val yrs = yp.rowStride
        val yps = yp.pixelStride
        for (r in 0 until ch) {
            val src = (oy + r) * w + ox
            if (yps == 1) {
                yb.position(r * yrs)
                yb.put(f.y, src, cw)
            } else for (c in 0 until cw) yb.put(r * yrs + c * yps, f.y[src + c])
        }
        val cwSrc = w / 2
        val up = img.planes[1]
        val vp = img.planes[2]
        val ub = up.buffer
        val vb = vp.buffer
        for (r in 0 until ch / 2) {
            val src = (oy / 2 + r) * cwSrc + ox / 2
            val ur = r * up.rowStride
            val vr = r * vp.rowStride
            for (c in 0 until cw / 2) {
                ub.put(ur + c * up.pixelStride, f.u[src + c])
                vb.put(vr + c * vp.pixelStride, f.v[src + c])
            }
        }
    }
}

/**
 * Monta um arquivo "Motion Photo" (padrão do Google, também lido pela galeria da Xiaomi
 * e pelo Google Fotos): JPEG normal + XMP descrevendo o vídeo + MP4 anexado no final.
 * Qualquer visualizador comum continua abrindo como uma foto normal.
 */
object MotionPhoto {
    fun xmp(mp4Length: Int, presentationUs: Long): String = """<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Aurora Cam">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description rdf:about=""
        xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
        xmlns:Container="http://ns.google.com/photos/1.0/container/"
        xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
      GCamera:MotionPhoto="1"
      GCamera:MotionPhotoVersion="1"
      GCamera:MotionPhotoPresentationTimestampUs="$presentationUs"
      GCamera:MicroVideo="1"
      GCamera:MicroVideoVersion="1"
      GCamera:MicroVideoOffset="$mp4Length"
      GCamera:MicroVideoPresentationTimestampUs="$presentationUs">
      <Container:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$mp4Length" Item:Padding="0"/>
          </rdf:li>
        </rdf:Seq>
      </Container:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>"""

    fun assemble(jpeg: ByteArray, mp4: ByteArray, presentationUs: Long): ByteArray {
        require(jpeg.size > 4 && (jpeg[0].toInt() and 0xFF) == 0xFF && (jpeg[1].toInt() and 0xFF) == 0xD8) { "não é JPEG" }
        val header = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)
        val body = xmp(mp4.size, presentationUs).toByteArray(Charsets.UTF_8)
        val segLen = 2 + header.size + body.size
        require(segLen <= 0xFFFF) { "XMP grande demais" }

        // insere depois dos segmentos APP0/APP1(Exif) que vêm logo após o SOI
        var pos = 2
        while (pos + 4 <= jpeg.size && (jpeg[pos].toInt() and 0xFF) == 0xFF) {
            val marker = jpeg[pos + 1].toInt() and 0xFF
            if (marker != 0xE0 && marker != 0xE1) break
            val len = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            val isXmp = marker == 0xE1 && pos + 4 + header.size <= jpeg.size &&
                String(jpeg, pos + 4, header.size, Charsets.ISO_8859_1) == String(header, Charsets.ISO_8859_1)
            if (isXmp) break
            pos += 2 + len
        }
        val out = ByteArrayOutputStream(jpeg.size + segLen + 2 + mp4.size)
        out.write(jpeg, 0, pos)
        out.write(0xFF); out.write(0xE1)
        out.write(segLen shr 8); out.write(segLen and 0xFF)
        out.write(header)
        out.write(body)
        out.write(jpeg, pos, jpeg.size - pos)
        out.write(mp4)
        return out.toByteArray()
    }
}
