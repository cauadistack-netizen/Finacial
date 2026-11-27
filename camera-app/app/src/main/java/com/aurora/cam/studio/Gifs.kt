package com.aurora.cam.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** GIF animado decodificado: quadros completos (já com transparência e descarte) e duração de cada um. */
class Gif(val frames: List<Bitmap>, val delaysMs: IntArray) {
    val totalMs = delaysMs.sum().coerceAtLeast(1)
    val width get() = frames[0].width
    val height get() = frames[0].height
    fun frameAt(t: Float): Bitmap {
        var ms = ((t * 1000).toLong() % totalMs).toInt()
        for (i in frames.indices) { ms -= delaysMs[i]; if (ms < 0) return frames[i] }
        return frames.last()
    }
}

/**
 * Leitor de GIF (GIF87a/89a) feito aqui: tabela de cores global/local, LZW, entrelaçado,
 * transparência e os modos de descarte (manter, limpar, voltar ao anterior).
 */
object GifDecoder {
    fun decode(data: ByteArray, maxSide: Int = 480, maxFrames: Int = 150): Gif? = try { decodeInner(data, maxSide, maxFrames) } catch (_: Exception) { null }

    private fun decodeInner(d: ByteArray, maxSide: Int, maxFrames: Int): Gif? {
        if (d.size < 13 || String(d, 0, 3, Charsets.US_ASCII) != "GIF") return null
        var p = 6
        fun u8() = d[p++].toInt() and 255
        fun u16(): Int { val v = (d[p].toInt() and 255) or ((d[p + 1].toInt() and 255) shl 8); p += 2; return v }
        val W = u16(); val H = u16()
        val flags = u8(); u8(); u8()
        if (W <= 0 || H <= 0 || W > 4096 || H > 4096) return null
        fun table(n: Int): IntArray { val t = IntArray(n); for (i in 0 until n) { t[i] = (0xFF shl 24) or (u8() shl 16) or (u8() shl 8) or u8() }; return t }
        val global = if (flags and 0x80 != 0) table(1 shl ((flags and 7) + 1)) else null
        val canvas = IntArray(W * H)
        var prev: IntArray? = null
        var delay = 100; var transp = -1; var disposal = 0
        val s = min(1f, maxSide.toFloat() / max(W, H))
        val ow = max(1, (W * s).roundToInt()); val oh = max(1, (H * s).roundToInt())
        val frames = ArrayList<Bitmap>(); val delays = ArrayList<Int>()
        loop@ while (p < d.size) {
            when (u8()) {
                0x21 -> {
                    val label = u8()
                    if (label == 0xF9) {
                        val size = u8(); val f = u8(); delay = u16() * 10; val ti = u8(); p += size - 4
                        disposal = (f shr 2) and 7; transp = if (f and 1 != 0) ti else -1
                        while (p < d.size) { val n = u8(); if (n == 0) break; p += n }
                    } else while (p < d.size) { val n = u8(); if (n == 0) break; p += n }
                }
                0x2C -> {
                    val ix = u16(); val iy = u16(); val iw = u16(); val ih = u16(); val f = u8()
                    val local = if (f and 0x80 != 0) table(1 shl ((f and 7) + 1)) else null
                    val interlaced = f and 0x40 != 0
                    val colors = local ?: global ?: IntArray(256) { (0xFF shl 24) or (it * 0x010101) }
                    val minCode = u8()
                    // junta os sub-blocos de dados
                    val bos = ByteArrayOutputStream()
                    while (p < d.size) { val n = u8(); if (n == 0) break; bos.write(d, p, min(n, d.size - p)); p += n }
                    val idx = lzw(bos.toByteArray(), minCode, iw * ih)
                    if (disposal == 3) prev = canvas.copyOf()
                    // linhas na ordem certa (entrelaçado: 0,8,..; 4,12,..; 2,6,..; 1,3,..)
                    val rows = if (!interlaced) IntArray(ih) { it } else {
                        val r = ArrayList<Int>(); for ((start, step) in listOf(0 to 8, 4 to 8, 2 to 4, 1 to 2)) { var y = start; while (y < ih) { r += y; y += step } }; r.toIntArray()
                    }
                    for (k in 0 until ih) {
                        val y = iy + rows[k]; if (y >= H) continue
                        for (x in 0 until iw) {
                            val xx = ix + x; if (xx >= W) continue
                            val ci = idx[k * iw + x].toInt() and 255
                            if (ci == transp || ci >= colors.size) continue
                            canvas[y * W + xx] = colors[ci]
                        }
                    }
                    val full = Bitmap.createBitmap(canvas, W, H, Bitmap.Config.ARGB_8888)
                    frames += if (ow != W || oh != H) Bitmap.createScaledBitmap(full, ow, oh, true).also { full.recycle() } else full
                    delays += if (delay < 20) 100 else delay      // navegadores tratam atraso 0/1 como 100 ms
                    if (frames.size >= maxFrames) break@loop
                    // descarte para o próximo quadro
                    when (disposal) {
                        2 -> for (y in iy until min(H, iy + ih)) for (x in ix until min(W, ix + iw)) canvas[y * W + x] = 0
                        3 -> prev?.let { System.arraycopy(it, 0, canvas, 0, canvas.size) }
                    }
                    transp = -1; disposal = 0; delay = 100
                }
                0x3B -> break@loop
                else -> break@loop
            }
        }
        return if (frames.isEmpty()) null else Gif(frames, delays.toIntArray())
    }

    /** LZW de tamanho variável do GIF. */
    private fun lzw(data: ByteArray, minCode: Int, npix: Int): ByteArray {
        val out = ByteArray(npix)
        val clear = 1 shl minCode; val end = clear + 1
        val prefix = IntArray(4096); val suffix = ByteArray(4096); val stack = ByteArray(4097)
        for (i in 0 until clear) suffix[i] = i.toByte()
        var size = minCode + 1; var mask = (1 shl size) - 1; var avail = clear + 2
        var old = -1; var first = 0
        var bits = 0; var datum = 0; var bi = 0; var op = 0
        while (op < npix) {
            while (bits < size) { if (bi >= data.size) return out; datum = datum or ((data[bi++].toInt() and 255) shl bits); bits += 8 }
            var code = datum and mask; datum = datum ushr size; bits -= size
            if (code == clear) { size = minCode + 1; mask = (1 shl size) - 1; avail = clear + 2; old = -1; continue }
            if (code == end) break
            if (old == -1) { out[op++] = suffix[code]; old = code; first = code; continue }
            val inCode = code; var sp = 0
            if (code >= avail) { stack[sp++] = first.toByte(); code = old }
            while (code >= clear) { stack[sp++] = suffix[code]; code = prefix[code] }
            first = suffix[code].toInt() and 255
            stack[sp++] = first.toByte()
            if (avail < 4096) { prefix[avail] = old; suffix[avail] = first.toByte(); avail++; if ((avail and mask) == 0 && avail < 4096) { size++; mask = (1 shl size) - 1 } }
            old = inCode
            while (sp > 0 && op < npix) out[op++] = stack[--sp]
        }
        return out
    }
}

/** GIFs como figurinhas, por arquivo, link ou busca (GIPHY / Tenor com a sua chave grátis). */
object Gifs {
    /** Figurinha animada: o GIF cabe na largura 1 (altura proporcional), centrado. */
    fun sticker(g: Gif, name: String = "GIF"): Sticker = Sticker("gif:${System.nanoTime()}", "GIF", name) { c, t ->
        val b = g.frameAt(t)
        val hh = b.height.toFloat() / b.width
        c.drawBitmap(b, null, RectF(-0.5f, -hh / 2, 0.5f, hh / 2), Paint(Paint.FILTER_BITMAP_FLAG))
    }

    fun download(url: String, maxBytes: Int = 15_000_000): Pair<ByteArray, String>? {
        var u = url
        repeat(4) {
            val con = (URL(u).openConnection() as HttpURLConnection).apply { connectTimeout = 10000; readTimeout = 20000; instanceFollowRedirects = true; setRequestProperty("User-Agent", "AuroraCam/1.0") }
            try {
                if (con.responseCode in 300..399) { u = con.getHeaderField("Location") ?: return null; return@repeat }
                if (con.responseCode != 200) return null
                val type = con.contentType ?: ""
                val bytes = con.inputStream.use { ins -> val bos = ByteArrayOutputStream(); val buf = ByteArray(16384); var n: Int
                    while (ins.read(buf).also { n = it } > 0) { bos.write(buf, 0, n); if (bos.size() > maxBytes) return null }; bos.toByteArray() }
                return bytes to type
            } finally { con.disconnect() }
        }
        return null
    }

    /**
     * GIF de um link: link direto (.gif), página do GIPHY (vira o link do arquivo) ou qualquer página
     * que mostre um GIF (procura o .gif dentro dela, como o og:image).
     */
    fun fromLink(link: String): Gif? {
        var url = link.trim()
        Regex("giphy\\.com/(?:gifs|stickers)/(?:[\\w-]*-)?(\\w+)").find(url)?.let { url = "https://media.giphy.com/media/${it.groupValues[1]}/giphy.gif" }
        val (bytes, type) = download(url) ?: return null
        if (bytes.size > 6 && String(bytes, 0, 3, Charsets.US_ASCII) == "GIF") return GifDecoder.decode(bytes)
        if (type.contains("html") || type.isEmpty()) {
            val html = String(bytes)
            val gif = Regex("https?://[^\"'\\s>]+?\\.gif(?:\\?[^\"'\\s>]*)?").findAll(html).map { it.value.replace("&amp;", "&") }.firstOrNull() ?: return null
            val (b2, _) = download(gif) ?: return null
            return GifDecoder.decode(b2)
        }
        return null
    }

    class Hit(val preview: String, val full: String, val title: String)

    fun keys(ctx: Context) = ctx.getSharedPreferences("gifs", Context.MODE_PRIVATE)

    /** Busca no GIPHY (figurinhas transparentes ou GIFs) com a chave do usuário. */
    fun giphy(key: String, q: String, stickers: Boolean): List<Hit> {
        val url = "https://api.giphy.com/v1/${if (stickers) "stickers" else "gifs"}/search?api_key=${URLEncoder.encode(key, "UTF-8")}&q=${URLEncoder.encode(q, "UTF-8")}&limit=24&rating=pg-13"
        val (b, _) = download(url) ?: return emptyList()
        val arr = JSONObject(String(b)).getJSONArray("data")
        return (0 until arr.length()).mapNotNull { i ->
            val im = arr.getJSONObject(i).getJSONObject("images")
            val pv = im.optJSONObject("fixed_width_small")?.optString("url") ?: return@mapNotNull null
            val fu = im.optJSONObject("fixed_width")?.optString("url") ?: pv
            Hit(pv, fu, arr.getJSONObject(i).optString("title"))
        }
    }

    /** Busca no Tenor (API v2) com a chave do usuário. */
    fun tenor(key: String, q: String, stickers: Boolean): List<Hit> {
        val f = if (stickers) "&searchfilter=sticker&media_filter=gif_transparent,tinygif_transparent" else "&media_filter=gif,tinygif"
        val url = "https://tenor.googleapis.com/v2/search?q=${URLEncoder.encode(q, "UTF-8")}&key=${URLEncoder.encode(key, "UTF-8")}&client_key=aurora_cam&limit=24$f"
        val (b, _) = download(url) ?: return emptyList()
        val arr = JSONObject(String(b)).getJSONArray("results")
        return (0 until arr.length()).mapNotNull { i ->
            val m = arr.getJSONObject(i).getJSONObject("media_formats")
            val pv = (m.optJSONObject(if (stickers) "tinygif_transparent" else "tinygif") ?: m.optJSONObject("tinygif"))?.optString("url") ?: return@mapNotNull null
            val fu = (m.optJSONObject(if (stickers) "gif_transparent" else "gif") ?: m.optJSONObject("gif"))?.optString("url") ?: pv
            Hit(pv, fu, arr.getJSONObject(i).optString("content_description"))
        }
    }

    /** Primeiro quadro em miniatura (para a grade de resultados). */
    fun thumb(g: Gif, side: Int): Bitmap {
        val b = g.frames[min(g.frames.size - 1, g.frames.size / 3)]
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val s = min(side.toFloat() / b.width, side.toFloat() / b.height)
        val w = b.width * s; val h = b.height * s
        Canvas(out).drawBitmap(b, null, RectF((side - w) / 2, (side - h) / 2, (side + w) / 2, (side + h) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }
}
