package com.aurora.cam.processing

import android.content.ContentResolver
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.ReceiveChannel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class FrameExposure(val iso: Int, val exposureNs: Long)

data class CaptureMeta(
    val exifOrientation: Int,
    val iso: Int,
    val exposureNs: Long,
    val focalLength: Float,
    val aperture: Float,
    val modeLabel: String,
    val frameExposures: Map<Long, FrameExposure> = emptyMap(),
) {
    fun forTimestamp(timestamp: Long): CaptureMeta = frameExposures[timestamp]?.let {
        copy(iso = it.iso, exposureNs = it.exposureNs, frameExposures = emptyMap())
    } ?: this
}

data class BurstJob(
    val frameCount: Int,
    val finish: FinishParams,
    val robustness: Float,
    val jpegQuality: Int,
    /** Metadados chegam quando o burst termina (o processamento começa antes). */
    val meta: CompletableDeferred<CaptureMeta>,
    val saveOriginal: Boolean,
    /** Quadros com nitidez abaixo desta fração da referência são descartados (0 = nunca). */
    val minSharpness: Float = 0f,
    /** Beleza/maquiagem (null = desligada). */
    val beauty: com.aurora.cam.beauty.BeautyOptions? = null,
    /** Modo Retrato: força do desfoque do fundo (null = desligado). */
    val portrait: Float? = null,
    /** Profundidade do Retrato 0..1. */
    val portraitDepth: Float = 0.5f,
    /** Em rajadas curtas, busca a referência mais nítida em TODOS os quadros capturados. */
    val selectWholeBurst: Boolean = false,
    val fuseFrames: Boolean = false,
    val creative: com.aurora.cam.studio.CreativeSelection = com.aurora.cam.studio.CreativeSelection(),
)

/**
 * Recebe os quadros do burst à medida que chegam (streaming), escolhe o mais nítido entre
 * os primeiros como referência, alinha e funde os demais, faz o acabamento e salva.
 * Só a referência + acumuladores ficam na memória, então dá para fundir 15+ quadros.
 */
class BurstProcessor(
    private val cr: ContentResolver,
    private val cacheDir: File,
    private val faceMesh: com.aurora.cam.beauty.FaceMesh? = null,
) {

    suspend fun run(
        frames: ReceiveChannel<YuvFrame>,
        job: BurstJob,
        progress: (String) -> Unit,
    ): Uri? {
        val t0 = System.currentTimeMillis()
        val ref: YuvFrame
        val merged: MergedImage
        if (!job.fuseFrames) {
            // Seleciona um quadro integral, nao mistura Y, U ou V de disparos diferentes.
            val picker = BestFrame<YuvFrame> { it.sharpness() }
            for (i in 0 until job.frameCount) {
                val f = frames.receiveCatching().getOrNull() ?: break
                picker.offer(f)
                progress("Selecionando foto ${i + 1}/${job.frameCount}")
            }
            ref = picker.best ?: return null
            merged = singleFrameImage(ref)
        } else {
            val first = ArrayList<YuvFrame>()
            val nFirst = if (job.selectWholeBurst) job.frameCount else minOf(if (job.minSharpness >= 0.7f) 6 else 4, job.frameCount)
            for (i in 0 until nFirst) first += frames.receiveCatching().getOrNull() ?: break
            val scored = first.map { it to it.sharpness() }
            val (reference, refSharp) = scored.maxByOrNull { it.second } ?: return null
            ref = reference
            val merger = Merger(ref, job.robustness)
            var done = 1
            var rejected = 0
            val minSharp = (refSharp * job.minSharpness).toLong()
            fun consider(f: YuvFrame, sharp: Long) {
                done++
                if (sharp < minSharp) rejected++ else merger.add(f)
                progress("Fundindo $done/${job.frameCount}" + if (rejected > 0) " · $rejected descartado(s)" else "")
            }
            for ((f, sh) in scored) if (f !== ref) consider(f, sh)
            first.clear()
            for (i in nFirst until job.frameCount) {
                val f = frames.receiveCatching().getOrNull() ?: break
                consider(f, f.sharpness())
            }
            merged = merger.result()
        }
        progress("Revelando…")
        val tMerge = System.currentTimeMillis() - t0

        val meta = job.meta.await().forTimestamp(ref.timestampNs)
        // JPEG + EXIF num arquivo temporário (assim dá para anexar o vídeo da Live depois)
        val tmpJpg = File(cacheDir, "aur_${System.nanoTime()}.jpg")
        try {
            val beauty = job.beauty?.takeIf { it.enabled && faceMesh != null }
            val rotDeg = when (meta.exifOrientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
            val portrait = job.portrait?.takeIf { faceMesh != null }
            val post: ((android.graphics.Bitmap) -> Unit)? = if (beauty == null && portrait == null && !job.creative.active) null else { bmp ->
                // a IA do rosto não é thread-safe: duas fotos revelando juntas usam uma de cada vez
                if (faceMesh != null && (beauty != null || portrait != null)) synchronized(faceMesh) {
                if (beauty != null) {
                    progress("Beleza…")
                    val face = faceMesh!!.detect(bmp, rotDeg)
                    if (face != null) com.aurora.cam.beauty.BeautyEngine.apply(bmp, face, faceMesh.tris, beauty, faceMesh.faceSkin(bmp, rotDeg))
                }
                if (portrait != null) {
                    progress("Retrato…")
                    faceMesh!!.person(bmp, rotDeg)?.let { com.aurora.cam.beauty.PortraitEngine.apply(bmp, it, portrait, job.portraitDepth) }
                }
                }
                if (job.creative.active) {
                    progress("Aplicando efeitos…")
                    com.aurora.cam.studio.CameraCreative.applyInto(bmp, job.creative, rotDeg)
                }
            }
            // A análise acontece só depois da rajada, na revelação em background.
            // O segmentador já existente fornece pele do rosto + corpo, sem reconhecer quem é.
            // Um erro da IA não impede salvar a foto nem inventa um tom.
            val finalFinish = if (job.finish.naturalSkin && faceMesh != null) {
                val mask = try {
                    progress("Preservando tons naturais…")
                    val sample = SkinTone.sample(merged)
                    val small = android.graphics.Bitmap.createBitmap(sample.segmentationPixels(job.finish.exposureGain),
                        sample.w, sample.h, android.graphics.Bitmap.Config.ARGB_8888)
                    try {
                        val skin = synchronized(faceMesh) { faceMesh.faceSkin(small, rotDeg) }
                        skin?.let { SkinTone.analyze(sample, it, job.finish.skinResidualBalance) }
                    } finally { if (!small.isRecycled) small.recycle() }
                } catch (e: Exception) {
                    Log.w("AuroraCam", "Máscara de pele indisponível; mantendo a cor da captura", e)
                    null
                }
                job.finish.copy(skinMap = mask)
            } else job.finish
            tmpJpg.outputStream().buffered().use { Finisher.finish(merged, finalFinish, it, job.jpegQuality, post) }
            ExifInterface(tmpJpg.absolutePath).apply { writeExifTags(this, meta, merged.frames); saveAttributes() }
        } catch (e: Exception) {
            Log.e("AuroraCam", "Falha ao gerar JPEG", e)
            tmpJpg.delete()
            return null
        }
        val bytes = tmpJpg.readBytes()
        tmpJpg.delete()

        val name = MediaSaver.newName("AUR_", ".jpg")
        val uri = MediaSaver.createImage(cr, name, "image/jpeg") ?: return null
        try {
            MediaSaver.write(cr, uri) { it.write(bytes) }
            MediaSaver.publish(cr, uri)
        } catch (e: Exception) {
            Log.e("AuroraCam", "Falha ao salvar", e)
            MediaSaver.discard(cr, uri)
            return null
        }
        Log.i("AuroraCam", "Foto de ${merged.frames} quadro(s), fusao=${job.fuseFrames}, selecao/revelacao ${tMerge}ms, total ${System.currentTimeMillis() - t0}ms")

        if (job.saveOriginal) {
            // Versão "sem processamento" (só o quadro de referência) para comparação.
            val single = singleFrameImage(ref)
            val neutral = FinishParams(1f, 0f, 1f, 0f, 1f, 0f, 0, 1f, 1f)
            val n2 = MediaSaver.newName("AUR_", "_ORIG.jpg")
            MediaSaver.createImage(cr, n2, "image/jpeg")?.let { u2 ->
                try {
                    MediaSaver.write(cr, u2) { Finisher.finish(single, neutral, it, job.jpegQuality) }
                    writeExif(u2, meta, 1)
                    MediaSaver.publish(cr, u2)
                } catch (_: Exception) { MediaSaver.discard(cr, u2) }
            }
        }
        return uri
    }

    private fun writeExif(uri: Uri, m: CaptureMeta, frames: Int) {
        cr.openFileDescriptor(uri, "rw")?.use { pfd ->
            val exif = ExifInterface(pfd.fileDescriptor)
            writeExifTags(exif, m, frames)
            exif.saveAttributes()
        }
    }

    companion object {
        fun writeExifTags(exif: ExifInterface, m: CaptureMeta, frames: Int) {
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, m.exifOrientation.toString())
            exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
            exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Aurora Cam · ${m.modeLabel} · $frames quadros")
            val dt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date())
            exif.setAttribute(ExifInterface.TAG_DATETIME, dt)
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dt)
            if (m.iso > 0) exif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, m.iso.toString())
            if (m.exposureNs > 0) exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (m.exposureNs / 1e9).toString())
            if (m.focalLength > 0) exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(m.focalLength * 100).toInt()}/100")
            if (m.aperture > 0) exif.setAttribute(ExifInterface.TAG_F_NUMBER, m.aperture.toString())
        }
    }
}
