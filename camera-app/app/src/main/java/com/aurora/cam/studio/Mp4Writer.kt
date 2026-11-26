package com.aurora.cam.studio

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * Exporta uma animação desenhada em Canvas para MP4 H.264 (formato aceito por Instagram,
 * TikTok, WhatsApp, galeria…). Cada quadro é desenhado direto na superfície do codificador
 * com aceleração de hardware.
 */
object Mp4Writer {

    /** [draw] recebe (canvas, índice do quadro, tempo em segundos). [progress] 0..1. */
    fun export(
        cr: ContentResolver, cacheDir: File, width: Int, height: Int, fps: Int, frames: Int,
        progress: (Float) -> Unit, audio: Music.AacTrack? = null, draw: (Canvas, Int, Float) -> Unit,
    ): Uri? {
        val w = width / 16 * 16; val h = height / 16 * 16
        val tmp = File(cacheDir, "studio_${System.nanoTime()}.mp4")
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, (w * h * fps * 0.2f).toInt().coerceIn(4_000_000, 20_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = codec.createInputSurface()
        codec.start()
        val muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var aTrack = -1
        val info = MediaCodec.BufferInfo()
        fun drain(end: Boolean) {
            if (end) codec.signalEndOfInputStream()
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        if (audio != null) aTrack = muxer.addTrack(audio.format)
                        muxer.start()
                    }
                    idx >= 0 -> {
                        val buf = codec.getOutputBuffer(idx)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && track >= 0) {
                            buf.position(info.offset); buf.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }
        try {
            for (i in 0 until frames) {
                val c = surface.lockHardwareCanvas()
                try { draw(c, i, i / fps.toFloat()) } finally { surface.unlockCanvasAndPost(c) }
                drain(false)
                progress((i + 1f) / frames)
            }
            drain(true)
            // música (opcional): só até o fim do vídeo
            if (aTrack >= 0 && audio != null) {
                val endUs = frames * 1_000_000L / fps
                for ((b, inf) in audio.samples) { if (inf.presentationTimeUs > endUs) break; b.position(0); muxer.writeSampleData(aTrack, b, inf) }
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release(); surface.release()
            try { if (track >= 0) muxer.stop() } catch (_: Exception) {}
            muxer.release()
        }
        if (track < 0) { tmp.delete(); return null }
        return saveToGallery(cr, tmp, "video/mp4", "AUR_STUDIO_${System.currentTimeMillis()}.mp4")
    }

    fun saveToGallery(cr: ContentResolver, f: File, mime: String, name: String): Uri? {
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/AuroraCam")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val coll = if (mime.startsWith("video")) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = cr.insert(coll, v) ?: return null
        try {
            cr.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) { cr.delete(uri, null, null); return null } finally { f.delete() }
        return uri
    }
}
