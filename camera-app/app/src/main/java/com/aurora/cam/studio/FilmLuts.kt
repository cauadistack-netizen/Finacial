package com.aurora.cam.studio

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import java.util.stream.IntStream

/**
 * 312 perfis REAIS de filme (RawTherapee Film Simulation Collection + PictureFX, CC BY-SA 4.0 —
 * medidos de filmes de verdade: Kodak, Fuji, Polaroid, Ilford, Agfa, Rollei, Lomography…).
 * Guardados como cubos 25×25×25 (erro médio 0,77/255 contra a tabela original), aplicados por
 * interpolação trilinear.
 */
object FilmLuts {
    const val N = 25
    class Entry(val i: Int, val file: String, val name: String, val cat: String, val brand: String)

    private lateinit var appCtx: Context
    lateinit var ALL: List<Entry>; private set
    private val cache = LinkedHashMap<Int, ByteArray>(16, 0.75f, true)

    fun init(ctx: Context) {
        if (::ALL.isInitialized) return
        appCtx = ctx.applicationContext
        ALL = try {
            val a = JSONArray(appCtx.assets.open("luts/index.json").bufferedReader().readText())
            (0 until a.length()).map { k -> val o = a.getJSONObject(k); Entry(k, o.getString("f"), o.getString("name"), o.getString("cat"), o.getString("brand")) }
        } catch (_: Exception) { emptyList() }
    }

    /** Grupos para a tela: "Cor · Kodak", "P&B · Ilford", "Criativos · PictureFX GoldFX"… */
    val groups: List<String> get() = ALL.map { group(it) }.distinct()
    fun group(e: Entry) = (if (e.cat == "Preto e branco") "P&B" else if (e.cat == "Criativos") "Criativos" else "Cor") + " · " + e.brand

    @Synchronized fun data(i: Int): ByteArray? = cache[i] ?: try {
        appCtx.assets.open("luts/" + ALL[i].file).use { it.readBytes() }.also { cache[i] = it; while (cache.size > 12) cache.remove(cache.keys.first()) }
    } catch (_: Exception) { null }

    /** Aplica o filme num JPEG salvo (foto do modo Pro), preservando os dados EXIF. */
    fun applyToSaved(ctx: Context, uri: android.net.Uri, i: Int, s: Float): Boolean = try {
        val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1; while (o.outWidth.toLong() * o.outHeight / (sample * sample) > 26_000_000L) sample *= 2
        val src = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
        val out = apply(src, i, s); src.recycle()
        val old = androidx.exifinterface.media.ExifInterface(java.io.ByteArrayInputStream(bytes))
        val tags = listOf("Orientation", "Make", "Model", "DateTime", "DateTimeOriginal", "ExposureTime", "FNumber", "PhotographicSensitivity", "FocalLength", "Software", "WhiteBalance")
        val keep = tags.associateWith { old.getAttribute(it) }
        val tmp = java.io.File(ctx.cacheDir, "film_${System.nanoTime()}.jpg")
        tmp.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 96, it) }; out.recycle()
        androidx.exifinterface.media.ExifInterface(tmp.absolutePath).apply { keep.forEach { (k, v) -> if (v != null) setAttribute(k, v) }; saveAttributes() }
        ctx.contentResolver.openOutputStream(uri, "wt")!!.use { os -> tmp.inputStream().use { it.copyTo(os) } }
        tmp.delete(); true
    } catch (e: Exception) { android.util.Log.e("AuroraCam", "filme no Pro", e); false }

    /** Aplica o filme [i] com intensidade [s] (0..1); devolve um novo bitmap. */
    fun apply(src: Bitmap, i: Int, s: Float): Bitmap {
        val lut = data(i) ?: return src
        val w = src.width; val h = src.height
        val px = IntArray(w * h); src.getPixels(px, 0, w, 0, 0, w, h)
        val out = IntArray(w * h)
        val k = (N - 1) / 255f
        IntStream.range(0, h).parallel().forEach { y ->
            for (x in 0 until w) {
                val p = px[y * w + x]
                val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
                val fr = r * k; val fg = g * k; val fb = b * k
                val r0 = minOf(fr.toInt(), N - 2); val g0 = minOf(fg.toInt(), N - 2); val b0 = minOf(fb.toInt(), N - 2)
                val tr = fr - r0; val tg = fg - g0; val tb = fb - b0
                var or = 0f; var og = 0f; var ob = 0f
                for (db in 0..1) for (dg in 0..1) for (dr in 0..1) {
                    val wgt = (if (dr == 1) tr else 1 - tr) * (if (dg == 1) tg else 1 - tg) * (if (db == 1) tb else 1 - tb)
                    if (wgt == 0f) continue
                    val o = (((b0 + db) * N + (g0 + dg)) * N + (r0 + dr)) * 3
                    or += wgt * (lut[o].toInt() and 255); og += wgt * (lut[o + 1].toInt() and 255); ob += wgt * (lut[o + 2].toInt() and 255)
                }
                val rr = r + (or - r) * s; val gg = g + (og - g) * s; val bb = b + (ob - b) * s
                out[y * w + x] = (p and -0x1000000) or (rr.toInt().coerceIn(0, 255) shl 16) or (gg.toInt().coerceIn(0, 255) shl 8) or bb.toInt().coerceIn(0, 255)
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }
}
