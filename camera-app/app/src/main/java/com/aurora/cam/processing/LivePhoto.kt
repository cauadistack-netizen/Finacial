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
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Quadro da Live guardado em memória NATIVA (ByteBuffer direto, I420): não consome o heap
 * Java que o HDR da foto precisa, então dá para gravar a Live em resolução alta.
 */
class LiveFrame(val width: Int, val height: Int) {
    val buf: ByteBuffer = ByteBuffer.allocateDirect(width * height * 3 / 2)
    var timestampNs = 0L
    internal var held = false

    fun copyFrom(img: Image) {
        val w = width
        val h = height
        val cw = w / 2
        val ch = h / 2
        val p0 = img.planes[0]
        val yb = p0.buffer
        if (p0.pixelStride == 1) {
            for (r in 0 until h) {
                yb.limit(minOf(yb.capacity(), r * p0.rowStride + w)); yb.position(r * p0.rowStride)
                buf.position(r * w); buf.put(yb)
                yb.limit(yb.capacity())
            }
        } else for (r in 0 until h) for (c in 0 until w) buf.put(r * w + c, yb.get(r * p0.rowStride + c * p0.pixelStride))
        for ((pi, base) in listOf(1 to w * h, 2 to w * h + cw * ch)) {
            val pl = img.planes[pi]
            val b = pl.buffer
            val rs = pl.rowStride
            val ps = pl.pixelStride
            val lim = b.limit()
            for (r in 0 until ch) {
                val o = base + r * cw
                val rowStart = r * rs
                for (c in 0 until cw) {
                    val idx = rowStart + c * ps
                    if (idx < lim) buf.put(o + c, b.get(idx))
                }
            }
        }
        timestampNs = img.timestamp
    }

    fun toYuv(): YuvFrame {
        val y = ByteArray(width * height)
        val u = ByteArray(width * height / 4)
        val v = ByteArray(width * height / 4)
        val d = buf.duplicate()
        d.position(0); d.get(y); d.get(u); d.get(v)
        return YuvFrame(width, height, y, u, v, timestampNs)
    }
}

/** Clipe de uma Live Photo: quadros e o instante da foto. Chame [LiveRing.release] ao terminar. */
class LiveClip(val frames: List<LiveFrame>, val keyTimestampNs: Long)

/**
 * Buffer circular com o último ~1,5 s do preview. Ao tirar a foto, congela o "antes" e
 * junta o "depois". Os buffers são reaproveitados (pool) para não gerar lixo a 24 fps.
 */
class LiveRing(
    private val preNs: Long = 1_500_000_000L,
    private val postFrames: Int = 36,
    fps: Int = 24,
    private val maxBuffers: Int = 84,
) {
    private val minDt = (1e9 / fps * 0.75).toLong()
    private val pre = ArrayDeque<LiveFrame>()
    private val free = ArrayDeque<LiveFrame>()
    private var allocated = 0
    private var fw = 0
    private var fh = 0
    private var lastTs = 0L
    private var clip: ArrayList<LiveFrame>? = null
    private var post = 0
    private var key = 0L
    private var pending: CompletableDeferred<LiveClip>? = null

    private fun recycle(f: LiveFrame) { if (!f.held) free.addLast(f) }

    private fun obtain(): LiveFrame? {
        free.removeFirstOrNull()?.let { return it }
        if (allocated < maxBuffers) {
            return try { LiveFrame(fw, fh).also { allocated++ } } catch (_: OutOfMemoryError) { null }
        }
        // sem buffer livre: reaproveita o quadro mais antigo do "antes" (se não estiver num clipe)
        val old = pre.firstOrNull { !it.held } ?: return null
        pre.remove(old)
        return old
    }

    @Synchronized
    fun push(img: Image) {
        if (img.timestamp - lastTs < minDt) return
        val w = img.width and 3.inv()
        val h = img.height and 3.inv()
        if (w != fw || h != fh) { resetLocked(); fw = w; fh = h }
        val f = obtain() ?: return
        try { f.copyFrom(img) } catch (_: Exception) { recycle(f); return }
        lastTs = f.timestampNs
        clip?.let { c ->
            f.held = true
            c += f
            post++
            if (post >= postFrames) {
                pending?.complete(LiveClip(c, key))
                clip = null
                pending = null
            }
        }
        pre.addLast(f)
        while (pre.isNotEmpty() && pre.first().timestampNs < f.timestampNs - preNs) recycle(pre.removeFirst())
    }

    /** Começa um clipe no instante atual. null se não há quadros suficientes ou outro clipe está ocupando. */
    @Synchronized
    fun begin(): CompletableDeferred<LiveClip>? {
        if (pre.size < 6 || clip != null) return null
        key = pre.last().timestampNs
        clip = ArrayList(pre)
        pre.forEach { it.held = true }
        post = 0
        return CompletableDeferred<LiveClip>().also { pending = it }
    }

    /** Devolve os buffers de um clipe já processado ao pool. */
    @Synchronized
    fun release(c: LiveClip) {
        for (f in c.frames) {
            f.held = false
            if (f.width == fw && f.height == fh && f !in pre) free.addLast(f)
        }
    }

    /** Últimos [n] quadros como YuvFrame (para medir o tremor na própria imagem). */
    @Synchronized
    fun recent(n: Int): List<YuvFrame> = pre.toList().takeLast(n).map { it.toYuv() }

    @Synchronized
    fun clear() = resetLocked()

    private fun resetLocked() {
        pre.clear(); free.clear(); allocated = 0
        clip = null; pending?.cancel(); pending = null; lastTs = 0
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
        val dx = IntArray(n)
        val dy = IntArray(n)
        for (i in 1 until n) {
            val g = Aligner.global(frames[i - 1], frames[i], 6)
            dx[i] = g[0]; dy[i] = g[1]
        }
        return cropOriginsFromSteps(dx, dy, margin, sigmaFrames)
    }

    /** [dx], [dy]: deslocamento de cada quadro em relação ao anterior (Aligner.global). */
    fun cropOriginsFromSteps(dx: IntArray, dy: IntArray, margin: Int, sigmaFrames: Float = 12f): List<IntArray> {
        val n = dx.size
        val px = FloatArray(n)
        val py = FloatArray(n)
        for (i in 1 until n) {
            px[i] = px[i - 1] + dx[i]
            py[i] = py[i - 1] + dy[i]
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
    fun presentationTimesUs(frames: List<YuvFrame>, fps: Int = 24): LongArray =
        presentationTimesUs(LongArray(frames.size) { frames[it].timestampNs }, fps)

    fun presentationTimesUs(ts: LongArray, fps: Int = 24): LongArray {
        val frameUs = 1_000_000L / fps
        val out = LongArray(ts.size)
        for (i in 1 until ts.size) {
            var dt = (ts[i] - ts[i - 1]) / 1000
            if (dt <= 0 || dt > frameUs * 5 / 2) dt = frameUs
            out[i] = out[i - 1] + dt
        }
        return out
    }
}

/**
 * Revela o clipe da Live com o MESMO pipeline da foto, quadro a quadro:
 *  1) mede o movimento entre quadros (alinhamento global) e o brilho de cada um;
 *  2) estabiliza (recorte que anda contra o tremor);
 *  3) cada quadro é fundido com os vizinhos alinhados (redução de ruído temporal,
 *     anti-fantasma igual ao da foto);
 *  4) tone mapping local, cor e nitidez da foto; brilho uniformizado entre quadros;
 *  5) H.264 em alta taxa de bits.
 */
object LiveProcessor {
    private val lin = FloatArray(256) { (it / 255f).pow(2.2f) }

    private fun meanLinear(f: YuvFrame): Float {
        var s = 0f; var n = 0
        var i = 0
        val y = f.y
        while (i < y.size) { s += lin[y[i].toInt() and 0xFF]; n++; i += 37 }
        return s / max(n, 1)
    }

    /** Tudo o que se mede no clipe antes de revelar. */
    class Plan(
        val dx: IntArray, val dy: IntArray, val gain: FloatArray,
        val origins: List<IntArray>, val pts: LongArray, val keyIdx: Int, val cw: Int, val ch: Int,
    )

    fun plan(clip: LiveClip, stabilize: Boolean): Plan? {
        val frames = clip.frames
        val n = frames.size
        if (n < 6) return null
        val w = frames[0].width
        val h = frames[0].height

        // ---- 1) movimento + brilho
        val dx = IntArray(n)
        val dy = IntArray(n)
        val bright = FloatArray(n)
        var prev = frames[0].toYuv()
        bright[0] = meanLinear(prev)
        for (i in 1 until n) {
            val cur = frames[i].toYuv()
            val g = Aligner.global(prev, cur, 6)
            dx[i] = g[0]; dy[i] = g[1]
            bright[i] = meanLinear(cur)
            prev = cur
        }
        // brilho uniforme: corrige saltos (ex.: quando o AE trava para o HDR da foto)
        val target = bright.sorted()[n / 2]
        val rawGain = FloatArray(n) { (target / max(bright[it], 1e-4f)).coerceIn(0.6f, 4f) }
        val gain = FloatArray(n) { i ->
            val a = rawGain[max(i - 1, 0)]; val b = rawGain[i]; val c = rawGain[min(i + 1, n - 1)]
            maxOf(minOf(a, b), minOf(maxOf(a, b), c))   // mediana de 3
        }

        // ---- 2) recorte de estabilização
        val margin = if (stabilize) ((min(w, h) * 0.09f).toInt() and 1.inv()) else 0
        val cw = (w - 2 * margin) and 15.inv()
        val ch = (h - 2 * margin) and 15.inv()
        val origins = if (stabilize) LiveStabilizer.cropOriginsFromSteps(dx, dy, margin)
        else List(n) { intArrayOf(((w - cw) / 2) and 1.inv(), ((h - ch) / 2) and 1.inv()) }
        val pts = LiveStabilizer.presentationTimesUs(LongArray(n) { frames[it].timestampNs })
        val keyIdx = frames.indices.minByOrNull { abs(frames[it].timestampNs - clip.keyTimestampNs) } ?: 0
        return Plan(dx, dy, gain, origins, pts, keyIdx, cw, ch)
    }

    /**
     * Revelador quadro a quadro (janela deslizante de 3 quadros). Deve ser chamado com
     * índices crescentes 0, 1, 2…; o quadro devolvido é reaproveitado na chamada seguinte.
     */
    fun developer(clip: LiveClip, plan: Plan, base: FinishParams): (Int) -> YuvFrame {
        val frames = clip.frames
        val n = frames.size
        val w = frames[0].width
        val h = frames[0].height
        val out = YuvFrame(w, h, ByteArray(w * h), ByteArray(w * h / 4), ByteArray(w * h / 4), 0)
        var pPrev: YuvFrame? = null
        var pCur = frames[0].toYuv()
        var pNext: YuvFrame? = if (n > 1) frames[1].toYuv() else null
        var produced = 0
        return { i: Int ->
            while (produced < i) {
                pPrev = pCur; pCur = pNext!!; pNext = if (produced + 2 < n) frames[produced + 2].toYuv() else null
                produced++
            }
            val m = Merger(pCur, 1f)
            pPrev?.let { m.add(it, uniformAlignment(w, h, -plan.dx[i], -plan.dy[i])) }
            pNext?.let { m.add(it, uniformAlignment(w, h, plan.dx[i + 1], plan.dy[i + 1])) }
            val params = base.copy(
                exposureGain = plan.gain[i], minKey = 0f, maxAutoGain = 1f,
                sharpen = base.sharpen * 0.8f,   // um pouco menos: evita "cintilar" no vídeo
            )
            Finisher.renderYuv(m.result(), params, out)
            out
        }
    }

    fun process(
        clip: LiveClip, stabilize: Boolean, rotationDeg: Int, base: FinishParams,
        tmp: File, progress: (Int, Int) -> Unit,
    ): Pair<ByteArray, Long>? {
        val plan = plan(clip, stabilize) ?: return null
        val dev = developer(clip, plan, base)
        val n = clip.frames.size
        val provider = { i: Int -> dev(i).also { progress(i + 1, n) } }
        val bitrate = (plan.cw.toLong() * plan.ch * 24 * 0.55).toInt().coerceIn(8_000_000, 24_000_000)
        return try {
            LiveEncoder.encodeMp4(n, provider, plan.origins, plan.cw, plan.ch, plan.pts, rotationDeg, tmp, bitrate)
            tmp.readBytes() to plan.pts[plan.keyIdx]
        } catch (e: Exception) {
            Log.e("AuroraCam", "Live: falha ao revelar/codificar", e)
            null
        } finally { tmp.delete() }
    }
}

object LiveEncoder {
    fun encodeMp4(
        count: Int, frame: (Int) -> YuvFrame, origins: List<IntArray>, cw: Int, ch: Int,
        pts: LongArray, rotation: Int, out: File, bitrate: Int,
    ) {
        val mime = MediaFormat.MIMETYPE_VIDEO_AVC
        val codec = MediaCodec.createEncoderByType(mime)
        val fmt = MediaFormat.createVideoFormat(mime, cw, ch).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 24)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // perfil High quando o codificador suporta (mais qualidade pelo mesmo tamanho)
            try {
                val caps = codec.codecInfo.getCapabilitiesForType(mime)
                val high = caps.profileLevels.filter { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh }
                if (high.isNotEmpty()) {
                    setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
                    setInteger(MediaFormat.KEY_LEVEL, high.maxOf { it.level })
                }
            } catch (_: Exception) {}
        }
        try {
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            // alguns codificadores recusam perfil/nível explícito: tenta o padrão
            fmt.removeKey(MediaFormat.KEY_PROFILE); fmt.removeKey(MediaFormat.KEY_LEVEL)
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        codec.start()
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer.setOrientationHint(rotation)
        val info = MediaCodec.BufferInfo()
        var track = -1
        var started = false
        var next = 0
        var eosSent = false
        var done = false
        val deadline = System.currentTimeMillis() + 120_000
        try {
            while (!done && System.currentTimeMillis() < deadline) {
                if (!eosSent) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        if (next < count) {
                            val f = frame(next)
                            val img = codec.getInputImage(i)!!
                            fill(img, f, origins[next], cw, ch)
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
