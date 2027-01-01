package com.aurora.cam.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.File

/** A receita e independente do modo de exposicao, e nunca mistura disparos. */
data class CreativeSelection(val film: Int = -1, val filmStrength: Float = .85f,
                             val lookName: String = "Original", val lookStrength: Float = 1f) {
    val active get() = (film >= 0 && filmStrength > 0f) || (lookName != "Original" && lookStrength > 0f)
}

/** Mesmo render de uma unica imagem na previa e no JPEG. */
object CameraCreative {
    private const val STILL_TIME = 0.6f
    private fun rotate(src: Bitmap, degrees: Int): Bitmap =
        if (degrees % 360 == 0) src else Bitmap.createBitmap(src, 0, 0, src.width, src.height,
            Matrix().apply { postRotate(degrees.toFloat()) }, true)

    fun render(src: Bitmap, selection: CreativeSelection, rotation: Int = 0): Bitmap {
        if (!selection.active) return src
        var work = rotate(src, rotation)
        try {
            if (selection.film >= 0 && selection.filmStrength > 0f) {
                check(FilmLuts.data(selection.film) != null) { "Filme indisponivel" }
                val next = FilmLuts.apply(work, selection.film, selection.filmStrength.coerceIn(0f, 1f))
                if (next !== work) {
                    if (work !== src) work.recycle()
                    work = next
                }
            }
            val look = Looks.ALL.firstOrNull { it.name == selection.lookName && it.name != "Original" }
            if (look != null && selection.lookStrength > 0f) {
                val scaled = Looks.scaled(look, selection.lookStrength.coerceIn(0f, 1f))
                val out = Bitmap.createBitmap(work.width, work.height, Bitmap.Config.ARGB_8888)
                try {
                    Looks.draw(Canvas(out), scaled, work.width.toFloat(), work.height.toFloat(), STILL_TIME) { canvas ->
                        canvas.drawBitmap(work, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                    }
                    Looks.softwareGlow(out, scaled)
                } catch (t: Throwable) { out.recycle(); throw t }
                if (work !== src) work.recycle()
                work = out
            }
            val result = rotate(work, -rotation)
            if (result !== work && work !== src) work.recycle()
            return result
        } catch (t: Throwable) {
            if (work !== src && !work.isRecycled) work.recycle()
            throw t
        }
    }

    fun applyInto(bmp: Bitmap, selection: CreativeSelection, rotation: Int = 0) {
        val result = render(bmp, selection, rotation)
        if (result !== bmp) {
            try {
                Canvas(bmp).drawBitmap(result, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    blendMode = android.graphics.BlendMode.SRC
                })
            } finally { result.recycle() }
        }
    }

    /** Pro/JPEG original: so altera JPEG escolhido, nunca DNG. Sem reducao de resolucao silenciosa. */
    fun applyToSaved(ctx: Context, uri: Uri, selection: CreativeSelection, quality: Int): Boolean {
        if (!selection.active) return true
        var tmp: File? = null
        var src: Bitmap? = null
        var result: Bitmap? = null
        try {
            val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return false
            val exif = ExifInterface(java.io.ByteArrayInputStream(bytes))
            val original = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return false
            src = original
            val rotation = exif.rotationDegrees
            val rendered = render(original, selection, rotation)
            result = rendered
            if (rendered === src) return true
            val file = File(ctx.cacheDir, "creative_${System.nanoTime()}.jpg")
            tmp = file
            if (!file.outputStream().use { rendered.compress(Bitmap.CompressFormat.JPEG, quality, it) }) return false
            val tags = listOf("Orientation", "Make", "Model", "DateTime", "DateTimeOriginal", "ExposureTime", "FNumber", "PhotographicSensitivity", "FocalLength", "Software", "WhiteBalance")
            ExifInterface(file.absolutePath).apply { tags.forEach { k -> exif.getAttribute(k)?.let { setAttribute(k, it) } }; saveAttributes() }
            try {
                ctx.contentResolver.openOutputStream(uri, "wt")?.use { os -> file.inputStream().use { it.copyTo(os) } } ?: return false
            } catch (writeError: Exception) {
                // O JPEG anterior ja existe; restaurar bytes se o provedor falhar durante a substituicao.
                try { ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } } catch (_: Exception) {}
                throw writeError
            }
            return true
        } catch (t: Throwable) {
            android.util.Log.e("AuroraCam", "efeitos da camera", t)
            return false
        } finally {
            if (result !== src) result?.recycle()
            src?.recycle()
            tmp?.delete()
        }
    }
}
