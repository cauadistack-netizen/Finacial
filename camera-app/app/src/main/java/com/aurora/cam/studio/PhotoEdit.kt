package com.aurora.cam.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.aurora.cam.beauty.BeautyEngine
import com.aurora.cam.beauty.BeautyOptions
import com.aurora.cam.beauty.FaceMesh
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Edição não destrutiva da foto: original -> girar/espelhar -> corte -> beleza/make -> ajustes.
 * A prévia roda numa cópia reduzida (rápida); a exportação refaz tudo em resolução cheia.
 */
class PhotoEdit(private val ctx: Context, val uri: Uri, private val faceMesh: FaceMesh) {
    /** Proporção do corte (largura/altura) ou null = original. */
    var aspect: Float? = null
    var panX = 0.5f
    var panY = 0.5f
    var rotation = 0
    var mirror = false
    var beauty: BeautyOptions = BeautyOptions()
    var adjust = Adjust()
    /** Filme real (índice em FilmLuts) e intensidade. */
    var film = -1
    var filmStrength = 1f
    /** Replaced atomically; rendering can safely snapshot points while sliders are edited. */
    @Volatile var localLights: List<LocalLight> = emptyList()

    private val preview: Bitmap = decode(1600) ?: throw IllegalStateException("foto")
    private var faceKey = ""
    private var face: BeautyEngine.Face? = null
    private var skin: ((Float, Float) -> Float)? = null

    fun decode(maxSide: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val b = ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })
        } ?: return null
        val rot = try { ctx.contentResolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0 } catch (_: Exception) { 0 }
        val s = min(1f, maxSide.toFloat() / max(b.width, b.height))
        if (rot == 0 && s >= 1f) return b.copy(Bitmap.Config.ARGB_8888, true).also { if (it !== b) b.recycle() }
        val m = Matrix().apply { postScale(s, s); postRotate(rot.toFloat()) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true).also { if (it !== b) b.recycle() }
    }

    /** Girar/espelhar + corte. */
    private fun geometry(src: Bitmap): Bitmap {
        var b = src
        if (rotation != 0 || mirror) {
            val m = Matrix().apply { if (mirror) postScale(-1f, 1f); postRotate(rotation.toFloat()) }
            b = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        }
        val a = aspect ?: return if (b === src) b.copy(Bitmap.Config.ARGB_8888, true) else b
        var cw = b.width; var ch = (b.width / a).roundToInt()
        if (ch > b.height) { ch = b.height; cw = (b.height * a).roundToInt() }
        val x = ((b.width - cw) * panX).roundToInt().coerceIn(0, b.width - cw)
        val y = ((b.height - ch) * panY).roundToInt().coerceIn(0, b.height - ch)
        return Bitmap.createBitmap(b, x, y, cw, ch).copy(Bitmap.Config.ARGB_8888, true)
    }

    fun geomKey() = "$aspect/$panX/$panY/$rotation/$mirror"

    private fun lightGeometry(w: Int, h: Int) = LocalLightGeometry(w, h, rotation, mirror, aspect, panX, panY)
    private fun previewLightGeometry() = lightGeometry(preview.width, preview.height)
    fun newLocalLight(x: Float, y: Float, radius: Float = .25f) = previewLightGeometry().newLight(x, y, radius)
    fun moveLocalLight(l: LocalLight, x: Float, y: Float): LocalLight {
        val (px, py) = previewLightGeometry().sourcePoint(x, y)
        return l.copy(x = px, y = py)
    }
    fun localLightRadius(l: LocalLight) = previewLightGeometry().visibleRadius(l)
    fun resizeLocalLight(l: LocalLight, radius: Float) = previewLightGeometry().withVisibleRadius(l, radius)
    fun localLightMarkers() = localLights.map { previewLightGeometry().marker(it) }

    /** true se achou um rosto (para a aba Beleza avisar). */
    var hasFace = false
        private set

    /** Prévia: rápida (cópia reduzida). */
    fun renderPreview(color: Boolean = true): Bitmap = render(preview, true, color)

    /** Resolução cheia (até ~4000 px) para salvar. */
    fun renderFull(color: Boolean = true): Bitmap {
        val full = decode(4096) ?: preview
        return render(full, false, color)
    }

    /** [color] = false: só corte + beleza (as partes "sem filtro" usam esses pixels). */
    private fun render(src: Bitmap, cacheFace: Boolean, color: Boolean = true): Bitmap {
        val g = geometry(src)
        if (beauty.enabled) {
            val f: BeautyEngine.Face?; val sk: ((Float, Float) -> Float)?
            synchronized(faceMesh) {
                if (cacheFace && faceKey == geomKey()) { f = face; sk = skin }
                else {
                    f = faceMesh.detect(g, 0); sk = if (f != null) faceMesh.faceSkin(g, 0) else null
                    if (cacheFace) { face = f; skin = sk; faceKey = geomKey(); hasFace = f != null }
                }
            }
            if (f != null) try { BeautyEngine.apply(g, f, faceMesh.tris, beauty, sk) } catch (e: Throwable) { android.util.Log.e("AuroraEditor", "beleza", e) }
        }
        if (!color) return g
        var out = adjust.apply(g)
        if (out !== g) g.recycle()
        val lit = LocalLighting.apply(out, lightGeometry(src.width, src.height), localLights)
        if (lit !== out) { out.recycle(); out = lit }
        if (film >= 0) { val f = FilmLuts.apply(out, film, filmStrength); if (f !== out) out.recycle(); out = f }
        return out
    }

    /** Só girar/espelhar (o enquadramento diferente do vídeo é achado pelo alinhamento). */
    fun orient(src: Bitmap): Bitmap {
        if (rotation == 0 && !mirror) return src
        val m = Matrix().apply { if (mirror) postScale(-1f, 1f); postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    /** O mesmo girar/espelhar/corte aplicado a outra imagem do mesmo lugar (quadros da Live/vídeo). */
    fun applyGeometry(b: Bitmap): Bitmap = geometry(b)

    /** Foto só com girar/corte (sem beleza/ajustes): base para o modo Auto e a IA de objetos. */
    fun geometryPreview(): Bitmap = geometry(preview)

    /** Detecta o rosto já (para saber se a aba Beleza vai funcionar). */
    fun warmFace() {
        val g = geometry(preview)
        synchronized(faceMesh) {
            face = faceMesh.detect(g, 0); skin = face?.let { faceMesh.faceSkin(g, 0) }; faceKey = geomKey(); hasFace = face != null
        }
        g.recycle()
    }

    @Suppress("unused") private fun noop() = BeautyEngine
}
