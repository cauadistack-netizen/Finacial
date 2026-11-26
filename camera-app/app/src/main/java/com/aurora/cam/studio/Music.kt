package com.aurora.cam.studio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Música opcional: detecta o BPM (do arquivo ou ouvindo pelo microfone — ex.: a música
 * tocando no Spotify), "toque no ritmo", e prepara a faixa AAC para entrar no MP4.
 */
object Music {

    // ------------------------------------------------------------------ BPM
    /**
     * Detecta BPM e a fase (segundos até a 1ª batida) num áudio mono.
     * Envelope de ataques (energia em janelas de 10 ms) → autocorrelação entre 70 e 180 BPM,
     * com preferência suave por ~120 → pente para achar a fase.
     */
    fun detectBpm(pcm: FloatArray, sr: Int): MusicSync? {
        val hop = sr / 100
        val n = pcm.size / hop
        if (n < 400) return null
        val e = FloatArray(n) { i -> var s = 0f; val o = i * hop; for (j in 0 until hop) { val v = pcm[o + j]; s += v * v }; ln(1e-6f + s / hop) }
        val on = FloatArray(n) { i -> if (i == 0) 0f else max(0f, e[i] - e[i - 1]) }
        val mean = on.average().toFloat()
        for (i in on.indices) on[i] = max(0f, on[i] - mean)
        val lagMin = (100 * 60 / 180f).toInt(); val lagMax = (100 * 60 / 70f).toInt()
        var best = -1f; var bestLag = 50
        val score = FloatArray(lagMax + 2)
        for (lag in lagMin..lagMax) {
            var s = 0f
            for (i in lag until n) s += on[i] * on[i - lag]
            val bpm = 6000f / lag
            val pref = exp(-0.5f * (ln(bpm / 120f) / 0.35f).let { it * it })
            score[lag] = s * pref
            if (score[lag] > best) { best = score[lag]; bestLag = lag }
        }
        // refinamento sub-amostra (parábola)
        var lagF = bestLag.toFloat()
        if (bestLag in (lagMin + 1) until lagMax) {
            val a = score[bestLag - 1]; val b = score[bestLag]; val c = score[bestLag + 1]
            val den = a - 2 * b + c
            if (abs(den) > 1e-9f) lagF += (0.5f * (a - c) / den).coerceIn(-0.5f, 0.5f)
        }
        val bpm = 6000f / lagF
        // fase: deslocamento que mais acerta ataques a cada período
        // período fracionário (com o arredondado o erro se acumula ao longo da música)
        var bp = 0f; var bs = -1f
        var ph = 0f
        while (ph < lagF) {
            var s = 0f; var m = 0
            while (true) { val i = (ph + m * lagF).toInt(); if (i >= n) break; s += on[i] + 0.5f * (if (i + 1 < n) on[i + 1] else 0f); m++ }
            if (s > bs) { bs = s; bp = ph }
            ph += 0.5f
        }
        return MusicSync((bpm * 10).toInt() / 10f, bp / 100f)
    }

    /** Toque no ritmo: BPM pela mediana dos intervalos dos últimos toques. */
    class Tapper {
        private val taps = ArrayList<Long>()
        fun tap(nowMs: Long): Float? {
            if (taps.isNotEmpty() && nowMs - taps.last() > 2000) taps.clear()
            taps += nowMs; while (taps.size > 12) taps.removeAt(0)
            if (taps.size < 4) return null
            // média do miolo (descarta os toques mais tortos)
            val d = (1 until taps.size).map { (taps[it] - taps[it - 1]).toFloat() }.sorted()
            val cut = d.size / 4
            val mid = d.subList(cut, d.size - cut)
            return (60000f / mid.average().toFloat()).coerceIn(60f, 200f)
        }
    }

    /** Ouve pelo microfone por [secs] s (ex.: Spotify tocando no alto-falante) e detecta o BPM. */
    @SuppressLint("MissingPermission")
    fun listen(secs: Float, progress: (Float) -> Unit): MusicSync? {
        val sr = 22050
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 8192))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
        val total = (sr * secs).toInt()
        val pcm = FloatArray(total); val buf = ShortArray(2048)
        var got = 0
        try {
            rec.startRecording()
            while (got < total) {
                val r = rec.read(buf, 0, min(buf.size, total - got))
                if (r <= 0) break
                for (i in 0 until r) pcm[got + i] = buf[i] / 32768f
                got += r
                progress(got.toFloat() / total)
            }
        } finally { try { rec.stop() } catch (_: Exception) {}; rec.release() }
        return detectBpm(pcm.copyOf(got), sr)
    }

    // ------------------------------------------------------------------ arquivo de música

    class Decoded(val mono: FloatArray, val monoSr: Int, val pcm: ShortArray, val sr: Int, val ch: Int)

    /** Decodifica [fromSec, fromSec+secs) do arquivo em PCM 16 bits (e um mono reduzido para o BPM). */
    fun decode(ctx: Context, uri: Uri, fromSec: Float, secs: Float): Decoded? {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            val ti = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            ex.selectTrack(ti)
            val fmt = ex.getTrackFormat(ti)
            val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            dec.configure(fmt, null, null, 0); dec.start()
            ex.seekTo((fromSec * 1e6).toLong(), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val out = ArrayList<ShortArray>(); var total = 0
            val info = MediaCodec.BufferInfo(); var inDone = false
            val startUs = (fromSec * 1e6).toLong(); val endUs = ((fromSec + secs) * 1e6).toLong()
            loop@ while (true) {
                if (!inDone) {
                    val ii = dec.dequeueInputBuffer(5000)
                    if (ii >= 0) {
                        val b = dec.getInputBuffer(ii)!!
                        val sz = ex.readSampleData(b, 0)
                        if (sz < 0 || ex.sampleTime > endUs + 200_000) { dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { dec.queueInputBuffer(ii, 0, sz, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val oi = dec.dequeueOutputBuffer(info, 5000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { sr = dec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = dec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                else if (oi >= 0) {
                    val b = dec.getOutputBuffer(oi)!!.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    if (info.size > 0 && info.presentationTimeUs >= startUs && info.presentationTimeUs < endUs) {
                        val s = ShortArray(info.size / 2); b.get(s); out += s; total += s.size
                    }
                    dec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break@loop
                }
            }
            dec.stop(); dec.release()
            val pcm = ShortArray(total); var o = 0
            for (s in out) { System.arraycopy(s, 0, pcm, o, s.size); o += s.size }
            // mono reduzido (~11 kHz) só para o BPM
            val step = max(1, sr / 11025)
            val frames = pcm.size / ch
            val mono = FloatArray(frames / step) { i -> var v = 0f; val f = i * step; for (c in 0 until ch) v += pcm[f * ch + c]; v / (32768f * ch) }
            return Decoded(mono, sr / step, pcm, sr, ch)
        } catch (e: Exception) {
            android.util.Log.e("AuroraStudio", "música", e); return null
        } finally { ex.release() }
    }

    /** Amostras AAC prontas para o MP4 (formato + buffers com tempo). */
    class AacTrack(val format: MediaFormat, val samples: List<Pair<ByteBuffer, MediaCodec.BufferInfo>>)

    /** Codifica o PCM em AAC, com fade-in/out curtos. */
    fun encodeAac(d: Decoded, seconds: Float): AacTrack? {
        val ch = min(2, d.ch)
        val frames = min(d.pcm.size / d.ch, (seconds * d.sr).toInt())
        val pcm = ShortArray(frames * ch)
        val fade = (d.sr * 0.4f).toInt()
        for (f in 0 until frames) {
            val g = min(1f, min(f.toFloat() / (d.sr * 0.05f), (frames - f).toFloat() / fade))
            for (c in 0 until ch) pcm[f * ch + c] = (d.pcm[f * d.ch + c] * g).toInt().toShort()
        }
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, d.sr, ch).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); enc.start()
        val out = ArrayList<Pair<ByteBuffer, MediaCodec.BufferInfo>>()
        var outFmt: MediaFormat? = null
        val info = MediaCodec.BufferInfo()
        var pos = 0; var inDone = false
        try {
            while (true) {
                if (!inDone) {
                    val ii = enc.dequeueInputBuffer(5000)
                    if (ii >= 0) {
                        val b = enc.getInputBuffer(ii)!!.order(ByteOrder.LITTLE_ENDIAN)
                        val n = min(b.capacity() / 2, pcm.size - pos) / ch * ch
                        val pts = (pos / ch).toLong() * 1_000_000L / d.sr
                        if (n <= 0) { enc.queueInputBuffer(ii, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                        else { b.asShortBuffer().put(pcm, pos, n); enc.queueInputBuffer(ii, 0, n * 2, pts, 0); pos += n }
                    }
                }
                val oi = enc.dequeueOutputBuffer(info, 5000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) outFmt = enc.outputFormat
                else if (oi >= 0) {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val src = enc.getOutputBuffer(oi)!!; src.position(info.offset); src.limit(info.offset + info.size)
                        val copy = ByteBuffer.allocateDirect(info.size); copy.put(src); copy.flip()
                        out += copy to MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }
                    }
                    enc.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally { try { enc.stop() } catch (_: Exception) {}; enc.release() }
        return outFmt?.let { AacTrack(it, out) }
    }
}
