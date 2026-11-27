package com.aurora.cam.studio

import android.graphics.Bitmap
import com.aurora.cam.beauty.PortraitEngine
import kotlin.math.max
import kotlin.math.min

/**
 * Recorte fino (matting) na resolução da própria foto:
 *  1) a máscara da IA (pequena) é ampliada e refeita por FILTRO GUIADO pela foto em resolução
 *     cheia — a borda passa a seguir o contorno real (queixo, fios de cabelo, dedos), sem degraus;
 *  2) DESCONTAMINAÇÃO de cor: nos pixels de borda (meio pessoa, meio fundo) a cor do fundo que
 *     "vazou" (o contorno claro/branco em volta do rosto) é trocada pela cor da pessoa ali perto.
 */
object Matte {
    /** Alfa (0..1) do tamanho de [photo] a partir de uma máscara [m] de [mw]×[mh]. */
    fun refine(photo: Bitmap, m: FloatArray, mw: Int, mh: Int): FloatArray {
        val w = photo.width; val h = photo.height; val n = w * h
        val px = IntArray(n); photo.getPixels(px, 0, w, 0, 0, w, h)
        val I = FloatArray(n) { val c = px[it]; (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)) / 255f }
        // ampliação bilinear da máscara
        val up = FloatArray(n)
        for (y in 0 until h) {
            val fy = ((y + 0.5f) * mh / h - 0.5f).coerceIn(0f, mh - 1f); val iy = fy.toInt(); val iy1 = min(iy + 1, mh - 1); val ay = fy - iy
            for (x in 0 until w) {
                val fx = ((x + 0.5f) * mw / w - 0.5f).coerceIn(0f, mw - 1f); val ix = fx.toInt(); val ix1 = min(ix + 1, mw - 1); val ax = fx - ix
                up[y * w + x] = (m[iy * mw + ix] * (1 - ax) + m[iy * mw + ix1] * ax) * (1 - ay) + (m[iy1 * mw + ix] * (1 - ax) + m[iy1 * mw + ix1] * ax) * ay
            }
        }
        // filtro guiado em duas escalas: grande (corrige a posição da borda pela imagem) e pequena (detalhe)
        val big = PortraitEngine.guided(I, up, w, h, max(4, w / 120), 4e-3f)
        for (i in 0 until n) big[i] = ((big[i] - 0.5f) * 1.6f + 0.5f).coerceIn(0f, 1f)
        val fine = PortraitEngine.guided(I, big, w, h, max(2, w / 400), 1e-3f)
        // o refino só vale na BORDA: dentro do corpo é sempre sólido (antes as linhas da mão/dobras da
        // roupa ficavam meio transparentes e o fundo aparecia através) e longe dele, sempre vazio
        for (i in 0 until n) {
            val c = up[i]
            fine[i] = if (c >= 0.85f) 1f else if (c <= 0.06f) 0f else ((fine[i] - 0.5f) * 1.3f + 0.5f).coerceIn(0f, 1f)
        }
        return fine
    }

    /** Recorte com alfa [a] (tamanho da foto) e cor da borda limpa (sem halo do fundo). */
    fun cutout(photo: Bitmap, a: FloatArray): Bitmap {
        val w = photo.width; val h = photo.height; val n = w * h
        val px = IntArray(n); photo.getPixels(px, 0, w, 0, 0, w, h)
        // cor "só da pessoa" perto de cada ponto: média das cores com alfa alto (pré-multiplicada)
        val core = FloatArray(n) { if (a[it] > 0.9f) 1f else 0f }
        val r = max(3, w / 160)
        val wr = FloatArray(n); val wg = FloatArray(n); val wb = FloatArray(n)
        for (i in 0 until n) if (core[i] > 0f) { val c = px[i]; wr[i] = ((c shr 16) and 255).toFloat(); wg[i] = ((c shr 8) and 255).toFloat(); wb[i] = (c and 255).toFloat() }
        val br = PortraitEngine.box(wr, w, h, r); val bg = PortraitEngine.box(wg, w, h, r); val bb = PortraitEngine.box(wb, w, h, r); val bc = PortraitEngine.box(core, w, h, r)
        val out = IntArray(n)
        for (i in 0 until n) {
            val al = a[i]
            if (al <= 0.004f) { out[i] = 0; continue }
            var c = px[i]
            if (al < 0.95f && bc[i] > 0.02f) {
                // borda: puxa a cor para a da pessoa (quanto mais transparente, mais troca)
                val k = (1f - al).coerceIn(0f, 1f)
                val fr = br[i] / bc[i]; val fg = bg[i] / bc[i]; val fb = bb[i] / bc[i]
                val cr = ((c shr 16) and 255) * (1 - k) + fr * k; val cg = ((c shr 8) and 255) * (1 - k) + fg * k; val cb = (c and 255) * (1 - k) + fb * k
                c = (cr.toInt().coerceIn(0, 255) shl 16) or (cg.toInt().coerceIn(0, 255) shl 8) or cb.toInt().coerceIn(0, 255)
            }
            out[i] = ((al * 255f).toInt().coerceIn(0, 255) shl 24) or (c and 0xFFFFFF)
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888).also { it.setHasAlpha(true) }
    }

    /** Atalho: recorte fino direto da máscara pequena. */
    fun cut(photo: Bitmap, m: FloatArray, mw: Int, mh: Int): Bitmap {
        // pouca memória: refino e cores da borda numa cópia de até 900 px; a foto inteira é montada
        // linha por linha (antes eram ~10 mapas do tamanho da foto ao mesmo tempo -> o app fechava)
        val W = photo.width; val H = photo.height
        val s = min(1f, 900f / max(W, H))
        val small = if (s < 1f) Bitmap.createScaledBitmap(photo, max(1, (W * s).toInt()), max(1, (H * s).toInt()), true) else photo
        val sw = small.width; val sh = small.height; val n = sw * sh
        val a = refine(small, m, mw, mh)
        val px = IntArray(n); small.getPixels(px, 0, sw, 0, 0, sw, sh)
        if (small !== photo) small.recycle()
        // cor "só da pessoa" perto de cada ponto (média pré-multiplicada das cores com alfa alto)
        val core = FloatArray(n) { if (a[it] > 0.9f) 1f else 0f }
        val r = max(2, sw / 160)
        val br = PortraitEngine.box(FloatArray(n) { if (core[it] > 0f) ((px[it] shr 16) and 255).toFloat() else 0f }, sw, sh, r)
        val bg = PortraitEngine.box(FloatArray(n) { if (core[it] > 0f) ((px[it] shr 8) and 255).toFloat() else 0f }, sw, sh, r)
        val bb = PortraitEngine.box(FloatArray(n) { if (core[it] > 0f) (px[it] and 255).toFloat() else 0f }, sw, sh, r)
        val bc = PortraitEngine.box(core, sw, sh, r)
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val row = IntArray(W)
        fun samp(f: FloatArray, fx: Float, fy: Float): Float {
            val ix = fx.toInt(); val iy = fy.toInt(); val ix1 = min(ix + 1, sw - 1); val iy1 = min(iy + 1, sh - 1); val ax = fx - ix; val ay = fy - iy
            return (f[iy * sw + ix] * (1 - ax) + f[iy * sw + ix1] * ax) * (1 - ay) + (f[iy1 * sw + ix] * (1 - ax) + f[iy1 * sw + ix1] * ax) * ay
        }
        for (y in 0 until H) {
            photo.getPixels(row, 0, W, 0, y, W, 1)
            val fy = ((y + 0.5f) * sh / H - 0.5f).coerceIn(0f, sh - 1f)
            for (x in 0 until W) {
                val fx = ((x + 0.5f) * sw / W - 0.5f).coerceIn(0f, sw - 1f)
                val al = samp(a, fx, fy)
                if (al <= 0.004f) { row[x] = 0; continue }
                var c = row[x]
                if (al < 0.95f) {
                    val cv = samp(bc, fx, fy)
                    if (cv > 0.02f) {
                        val k = (1f - al).coerceIn(0f, 1f)
                        val fr = samp(br, fx, fy) / cv; val fg = samp(bg, fx, fy) / cv; val fb = samp(bb, fx, fy) / cv
                        c = ((((c shr 16) and 255) * (1 - k) + fr * k).toInt().coerceIn(0, 255) shl 16) or
                            ((((c shr 8) and 255) * (1 - k) + fg * k).toInt().coerceIn(0, 255) shl 8) or ((c and 255) * (1 - k) + fb * k).toInt().coerceIn(0, 255)
                    }
                }
                row[x] = ((al * 255f).toInt().coerceIn(0, 255) shl 24) or (c and 0xFFFFFF)
            }
            out.setPixels(row, 0, W, 0, y, W, 1)
        }
        out.setHasAlpha(true)
        return out
    }
}
