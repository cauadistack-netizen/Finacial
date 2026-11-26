package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import com.aurora.cam.beauty.PortraitEngine
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Foto 3D (parallax): pessoa recortada pela IA, fundo reconstruído atrás dela e uma
 * pseudo-profundidade. Uma "câmera virtual" se mexe e cada ponto anda conforme a
 * profundidade (perto anda mais), deformando as camadas por malha (drawBitmapMesh).
 */
class Scene3D(val photo: Bitmap, person: ((Float, Float) -> Float)?) {
    val w = photo.width
    val h = photo.height
    /** Máscara da pessoa (0..1) numa grade de trabalho. */
    val mw: Int
    val mh: Int
    val mask: FloatArray
    val personLayer: Bitmap?
    val plate: Bitmap
    /** Centro e tamanho da pessoa (normalizados). */
    var pcx = 0.5f; var pcy = 0.55f; var pw = 0.4f; var ph = 0.6f

    init {
        val s = 360f / max(w, h)
        mw = max(8, (w * s).toInt()); mh = max(8, (h * s).toInt())
        val small = Bitmap.createScaledBitmap(photo, mw, mh, true)
        val px = IntArray(mw * mh); small.getPixels(px, 0, mw, 0, 0, mw, mh); small.recycle()
        if (person != null) {
            val g = FloatArray(mw * mh) { i -> val p = px[i]; (((p shr 16) and 255) * 0.299f + ((p shr 8) and 255) * 0.587f + (p and 255) * 0.114f) / 255f }
            val m0 = FloatArray(mw * mh) { i -> person((i % mw + 0.5f) / mw, (i / mw + 0.5f) / mh) }
            val mg = PortraitEngine.guided(g, m0, mw, mh, max(2, mw / 90), 1e-3f)
            mask = FloatArray(mw * mh) { ((mg[it].coerceIn(0f, 1f) - 0.5f) * 1.8f + 0.5f).coerceIn(0f, 1f) }
        } else mask = FloatArray(mw * mh)
        // caixa da pessoa
        var sx = 0f; var sy = 0f; var sm = 0f; var x0 = 1f; var x1 = 0f; var y0 = 1f; var y1 = 0f
        for (i in mask.indices) if (mask[i] > 0.5f) {
            val x = (i % mw + 0.5f) / mw; val y = (i / mw + 0.5f) / mh
            sx += x; sy += y; sm += 1f; x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
        }
        val hasPerson = sm > mask.size * 0.01f
        if (hasPerson) { pcx = sx / sm; pcy = sy / sm; pw = x1 - x0; ph = y1 - y0 }

        personLayer = if (!hasPerson) null else cutout()
        plate = if (!hasPerson) photo else inpaint()
    }

    fun maskAt(x: Float, y: Float): Float {
        val ix = (x * mw).toInt().coerceIn(0, mw - 1); val iy = (y * mh).toInt().coerceIn(0, mh - 1)
        return mask[iy * mw + ix]
    }

    /** Camada da pessoa: a foto com alfa = máscara (interpolada, borda suave). */
    private fun cutout(): Bitmap {
        val out = photo.copy(Bitmap.Config.ARGB_8888, true)
        val row = IntArray(w)
        for (y in 0 until h) {
            out.getPixels(row, 0, w, 0, y, w, 1)
            val fy = ((y + 0.5f) * mh / h - 0.5f).coerceIn(0f, mh - 1f); val iy = fy.toInt(); val iy1 = min(iy + 1, mh - 1); val ay = fy - iy
            for (x in 0 until w) {
                val fx = ((x + 0.5f) * mw / w - 0.5f).coerceIn(0f, mw - 1f); val ix = fx.toInt(); val ix1 = min(ix + 1, mw - 1); val ax = fx - ix
                val m = (mask[iy * mw + ix] * (1 - ax) + mask[iy * mw + ix1] * ax) * (1 - ay) + (mask[iy1 * mw + ix] * (1 - ax) + mask[iy1 * mw + ix1] * ax) * ay
                val e = ((m - 0.3f) / 0.4f).coerceIn(0f, 1f)
                val a = (e * e * (3 - 2 * e) * 255f).toInt().coerceIn(0, 255)
                row[x] = (a shl 24) or (row[x] and 0xFFFFFF)
            }
            out.setPixels(row, 0, w, 0, y, w, 1)
        }
        out.setHasAlpha(true)
        return out
    }

    /**
     * Fundo sem a pessoa: buraco (máscara dilatada) preenchido por "push-pull" (média das bordas
     * numa pirâmide), depois suavizado. Só aparece nas frestas que o parallax abre.
     */
    private fun inpaint(): Bitmap {
        val s = 720f / max(w, h)
        val pw0 = max(16, (w * s).toInt()); val ph0 = max(16, (h * s).toInt())
        val small = Bitmap.createScaledBitmap(photo, pw0, ph0, true)
        val px = IntArray(pw0 * ph0); small.getPixels(px, 0, pw0, 0, 0, pw0, ph0); small.recycle()
        // buraco = pessoa dilatada (~2,5% da largura)
        val hole = FloatArray(pw0 * ph0) { i -> maskAt((i % pw0 + 0.5f) / pw0, (i / pw0 + 0.5f) / ph0) }
        // buraco = pessoa bem dilatada: a beirada do cabelo/sombra do corpo não pode ficar no fundo
        // (virava um "fantasma" escuro quando a câmera 3D se mexia)
        val dil = (pw0 * 0.045f).toInt().coerceAtLeast(3)
        val hd = PortraitEngine.box(hole, pw0, ph0, dil)
        val known = FloatArray(pw0 * ph0) { if (hd[it] > 0.04f) 0f else 1f }
        // pirâmide push-pull (canais pré-multiplicados pelo peso)
        var lw = pw0; var lh = ph0
        val levels = ArrayList<Array<FloatArray>>()
        var r = FloatArray(lw * lh) { ((px[it] shr 16) and 255) * known[it] }
        var g = FloatArray(lw * lh) { ((px[it] shr 8) and 255) * known[it] }
        var b = FloatArray(lw * lh) { (px[it] and 255) * known[it] }
        var wgt = known.copyOf()
        val dims = ArrayList<IntArray>()
        while (true) {
            levels += arrayOf(r, g, b, wgt); dims += intArrayOf(lw, lh)
            if (lw <= 4 || lh <= 4) break
            val nw = (lw + 1) / 2; val nh = (lh + 1) / 2
            val nr = FloatArray(nw * nh); val ng = FloatArray(nw * nh); val nb = FloatArray(nw * nh); val nwg = FloatArray(nw * nh)
            for (y in 0 until lh) for (x in 0 until lw) {
                val j = (y / 2) * nw + x / 2; val i = y * lw + x
                nr[j] += r[i]; ng[j] += g[i]; nb[j] += b[i]; nwg[j] += wgt[i]
            }
            for (j in 0 until nw * nh) if (nwg[j] > 1f) { val k = 1f / nwg[j]; nr[j] *= k; ng[j] *= k; nb[j] *= k; nwg[j] = 1f }
            r = nr; g = ng; b = nb; wgt = nwg; lw = nw; lh = nh
        }
        // pull: de cima para baixo, preenche onde o peso é baixo
        for (li in levels.size - 2 downTo 0) {
            val (cw, ch) = dims[li].let { it[0] to it[1] }; val (uw, _) = dims[li + 1].let { it[0] to it[1] }
            val cur = levels[li]; val up = levels[li + 1]
            for (y in 0 until ch) for (x in 0 until cw) {
                val i = y * cw + x; val j = (y / 2) * uw + x / 2
                val wv = cur[3][i].coerceIn(0f, 1f)
                val norm = if (cur[3][i] > 1e-3f) 1f / cur[3][i] else 0f
                for (k in 0..2) {
                    val own = cur[k][i] * norm
                    val upv = up[k][j] / max(up[3][j], 1e-3f)
                    cur[k][i] = own * wv + upv * (1 - wv)
                }
                cur[3][i] = 1f
            }
        }
        val fr = levels[0][0]; val fg = levels[0][1]; val fb = levels[0][2]
        // Extensão da textura: cada ponto do buraco copia o fundo conhecido logo além da borda,
        // na direção que se afasta da pessoa (nada de borrão claro). O push-pull fica de reserva.
        val cxp = pcx * pw0; val cyp = pcy * ph0
        val maxStep = (max(pw0, ph0) * 0.6f).toInt()
        for (y in 0 until ph0) for (x in 0 until pw0) {
            val i = y * pw0 + x
            if (known[i] > 0.5f) continue
            var dx = x - cxp; var dy = y - cyp
            val len = kotlin.math.sqrt(dx * dx + dy * dy)
            if (len < 1f) { dx = 1f; dy = 0f } else { dx /= len; dy /= len }
            // prefere o lado (pessoas costumam ter fundo dos lados, não embaixo)
            if (abs(dy) > 0.7f) { dy *= 0.5f; val l2 = kotlin.math.sqrt(dx * dx + dy * dy); dx /= l2; dy /= l2 }
            var fx = x.toFloat(); var fy = y.toFloat(); var found = -1
            for (st in 0 until maxStep) {
                fx += dx; fy += dy
                val ix = fx.toInt(); val iy = fy.toInt()
                if (ix < 0 || iy < 0 || ix >= pw0 || iy >= ph0) break
                if (known[iy * pw0 + ix] > 0.5f) { found = st; break }
            }
            if (found < 0) continue
            // média de 3 amostras logo além da borda (2, 5 e 9 px) = textura sem ruído de borda
            var rr = 0f; var gg = 0f; var bbv = 0f; var nn = 0
            for (o in intArrayOf(6, 12, 20)) {
                val ix = (fx + dx * o).toInt(); val iy = (fy + dy * o).toInt()
                if (ix < 0 || iy < 0 || ix >= pw0 || iy >= ph0 || known[iy * pw0 + ix] < 0.5f) continue
                val p = px[iy * pw0 + ix]; rr += (p shr 16) and 255; gg += (p shr 8) and 255; bbv += p and 255; nn++
            }
            if (nn == 0) continue
            // mistura com o push-pull conforme a distância (longe da borda, mais suave)
            val k = (found / (pw0 * 0.08f)).coerceIn(0f, 0.6f)
            fr[i] = rr / nn * (1 - k) + fr[i] * k; fg[i] = gg / nn * (1 - k) + fg[i] * k; fb[i] = bbv / nn * (1 - k) + fb[i] * k
        }
        // suaviza só dentro do buraco (evita "manchas" da pirâmide)
        val sr = PortraitEngine.box(fr, pw0, ph0, 1); val sg = PortraitEngine.box(fg, pw0, ph0, 1); val sb = PortraitEngine.box(fb, pw0, ph0, 1)
        val outPx = IntArray(pw0 * ph0) { i ->
            val k = 1f - known[i]
            val rr = fr[i] * (1 - k) + sr[i] * k; val gg = fg[i] * (1 - k) + sg[i] * k; val bb = fb[i] * (1 - k) + sb[i] * k
            (0xFF shl 24) or (rr.toInt().coerceIn(0, 255) shl 16) or (gg.toInt().coerceIn(0, 255) shl 8) or bb.toInt().coerceIn(0, 255)
        }
        val fill = Bitmap.createBitmap(outPx, pw0, ph0, Bitmap.Config.ARGB_8888)
        // compõe: foto original onde é conhecido, preenchimento onde era a pessoa
        val big = Bitmap.createScaledBitmap(fill, w, h, true); fill.recycle()
        val out = photo.copy(Bitmap.Config.ARGB_8888, true)
        val ro = IntArray(w); val rb = IntArray(w)
        for (y in 0 until h) {
            out.getPixels(ro, 0, w, 0, y, w, 1); big.getPixels(rb, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val hv = hd[((y + 0.5f) * ph0 / h).toInt().coerceIn(0, ph0 - 1) * pw0 + ((x + 0.5f) * pw0 / w).toInt().coerceIn(0, pw0 - 1)]
                val k = ((hv - 0.02f) / 0.1f).coerceIn(0f, 1f)
                if (k <= 0f) continue
                val a = ro[x]; val c = rb[x]
                fun mix(sh: Int) = (((a shr sh) and 255) * (1 - k) + ((c shr sh) and 255) * k).toInt()
                ro[x] = (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
            }
            out.setPixels(ro, 0, w, 0, y, w, 1)
        }
        big.recycle()
        return out
    }

    // ------------------------------------------------------------------ profundidade e câmera

    /** Profundidade 0 (perto) .. 1 (longe) num ponto normalizado. */
    fun depthBg(x: Float, y: Float): Float {
        // fundo: chão (embaixo) mais perto, topo mais longe; perto da pessoa um pouco mais perto
        val base = 0.95f - 0.35f * y.coerceIn(0f, 1f)
        val dx = (x - pcx) / max(pw, 0.1f); val dy = (y - pcy) / max(ph, 0.1f)
        val near = exp(-(dx * dx + dy * dy) * 1.2f)
        return (base - 0.15f * near).coerceIn(0.45f, 1f)
    }

    fun depthPerson(x: Float, y: Float): Float {
        // "domo": centro do corpo/rosto mais perto que as bordas
        val dx = (x - pcx) / max(pw * 0.6f, 0.05f); val dy = (y - (pcy - ph * 0.15f)) / max(ph * 0.7f, 0.05f)
        return (0.18f + 0.12f * min(1f, dx * dx + dy * dy)).coerceIn(0.1f, 0.35f)
    }

    /** Câmera virtual no tempo t (0..1 do ciclo): deslocamento (fração da largura) e zoom. */
    class Cam(val dx: Float, val dy: Float, val zoom: Float, val dolly: Float)

    enum class Motion(val label: String) {
        ORBIT("Órbita"), ZOOM("Zoom 3D"), SWING("Vai e vem"), ZIGZAG("Zigue-zague"), FIGURE8("Oito"), SPIRAL("Espiral"),
        PENDULUM("Pêndulo"), BOUNCE("Quicar"), WAVE("Onda"), KENBURNS("Cinema (Ken Burns)"), DOLLYOUT("Afastar"), POP("Pulso"),
        SHAKE("Câmera na mão"), TILT("Sobe e desce"), DRIFT("Deriva"), BREATHE("Respirar"), VERTIGO("Vertigo"), RISE("Subida")
    }

    fun cam(motion: Motion, u: Float, amount: Float): Cam {
        val a = 2 * PI.toFloat() * u
        val k = 0.03f * amount
        return when (motion) {
            Motion.ORBIT -> Cam(k * cos(a), k * 0.6f * sin(a), 0.04f * amount, 0f)
            Motion.ZOOM -> { val e = 0.5f - 0.5f * cos(a); Cam(k * 0.3f * sin(a), -k * 0.2f * e, 0.12f * amount * e, 0f) }
            Motion.SWING -> Cam(k * 1.3f * sin(a), 0f, 0.03f * amount, 0f)
            Motion.BREATHE -> Cam(k * 0.4f * sin(a), k * 0.3f * sin(2 * a), 0.05f * amount * (0.5f - 0.5f * cos(a)), 0f)
            Motion.VERTIGO -> { val e = 0.5f - 0.5f * cos(a); Cam(0f, 0f, 0f, 0.35f * amount * e) }
            Motion.RISE -> { val e = 0.5f - 0.5f * cos(a); Cam(0f, k * 1.2f * (e - 0.5f), 0.06f * amount * e, 0f) }
            Motion.ZIGZAG -> {
                // zigue-zague: diagonais retas com viradas suaves
                fun tri(x: Float) = 1f - 4f * kotlin.math.abs(((x % 1f) + 1f) % 1f - 0.5f)
                val zx = tri(u * 3f); val zy = tri(u * 1.5f + 0.25f)
                Cam(k * 1.2f * zx, k * 0.8f * zy, 0.04f * amount, 0f)
            }
            Motion.FIGURE8 -> Cam(k * 1.1f * sin(a), k * 0.7f * sin(2 * a), 0.04f * amount, 0f)
            Motion.SPIRAL -> { val rr = 0.5f - 0.5f * cos(a); Cam(k * 1.2f * rr * cos(3 * a), k * 0.9f * rr * sin(3 * a), 0.1f * amount * rr, 0f) }
            Motion.PENDULUM -> { val sw = sin(a); Cam(k * 1.3f * sw, k * 0.4f * (sw * sw), 0.03f * amount, 0f) }
            Motion.BOUNCE -> { val b = kotlin.math.abs(sin(a * 2f)); Cam(0f, -k * 1.1f * b + k * 0.5f, 0.03f * amount + 0.03f * amount * (1f - b), 0f) }
            Motion.WAVE -> Cam(k * 1.2f * sin(a), k * 0.5f * sin(a * 3f), 0.04f * amount, 0f)
            Motion.KENBURNS -> { val e = u; Cam(k * (1.4f * e - 0.7f), k * (0.4f - 0.8f * e), 0.04f * amount + 0.12f * amount * e, 0f) }
            Motion.DOLLYOUT -> { val e = 0.5f - 0.5f * cos(a); Cam(0f, 0f, 0.14f * amount * (1f - e), 0f) }
            Motion.POP -> { val ph = (u * 4f) % 1f; val p = kotlin.math.exp(-ph * 6f); Cam(k * 0.3f * sin(a), 0f, 0.03f * amount + 0.1f * amount * p, 0f) }
            Motion.SHAKE -> Cam(k * 0.5f * (sin(a * 7f) * 0.6f + sin(a * 13f) * 0.4f), k * 0.4f * (sin(a * 9f + 1f) * 0.6f + sin(a * 17f) * 0.4f), 0.05f * amount, 0f)
            Motion.TILT -> Cam(0f, k * 1.2f * sin(a), 0.04f * amount, 0f)
            Motion.DRIFT -> { val e = 0.5f - 0.5f * cos(a); Cam(k * (e - 0.5f) * 1.6f, k * (e - 0.5f) * 1.0f, 0.06f * amount, 0f) }
        }
    }

    /** Projeta um ponto (normalizado) de profundidade d para a tela (normalizado). */
    fun project(x: Float, y: Float, d: Float, c: Cam): FloatArray {
        val m = 1f - d                               // perto anda mais
        val sc = 1f + c.zoom * m - c.dolly * (d - 0.2f).coerceAtLeast(0f) * -1f   // vertigo: fundo cresce
        val ox = 0.5f; val oy = 0.5f
        return floatArrayOf(ox + (x - ox) * sc + c.dx * m, oy + (y - oy) * sc + c.dy * m)
    }

    private val GX = 32
    private val GY = 40
    private val verts = FloatArray((GX + 1) * (GY + 1) * 2)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    /** Desenha uma camada com a malha deformada pela profundidade. Saída em [ow, oh] com sobra [over]. */
    private fun drawLayer(cv: Canvas, bmp: Bitmap, ow: Float, oh: Float, over: Float, c: Cam, depth: (Float, Float) -> Float, p: Paint = paint) {
        var k = 0
        val bw = bmp.width.toFloat(); val bh = bmp.height.toFloat()
        for (j in 0..GY) for (i in 0..GX) {
            val x = i.toFloat() / GX; val y = j.toFloat() / GY
            val p = project(x, y, depth(x, y), c)
            // escala para a saída com uma pequena sobra (zoom) para não aparecer borda
            verts[k++] = ((p[0] - 0.5f) * over + 0.5f) * ow
            verts[k++] = ((p[1] - 0.5f) * over + 0.5f) * oh
        }
        cv.save()
        cv.scale(1f, 1f)
        cv.drawBitmapMesh(bmp, GX, GY, verts, 0, null, 0, p)
        cv.restore()
    }

    /** Sobra de zoom para que as bordas nunca apareçam com o movimento. */
    fun overscan(amount: Float) = 1.06f + 0.07f * amount

    fun drawBg(cv: Canvas, ow: Float, oh: Float, c: Cam, amount: Float) = drawLayer(cv, plate, ow, oh, overscan(amount), c, ::depthBg)
    fun drawPerson(cv: Canvas, ow: Float, oh: Float, c: Cam, amount: Float, p: Paint? = null) {
        personLayer?.let { drawLayer(cv, it, ow, oh, overscan(amount), c, ::depthPerson, p ?: paint) }
    }
    fun toScreen(x: Float, y: Float, d: Float, c: Cam, amount: Float, ow: Float, oh: Float): FloatArray {
        val p = project(x, y, d, c); val o = overscan(amount)
        return floatArrayOf(((p[0] - 0.5f) * o + 0.5f) * ow, ((p[1] - 0.5f) * o + 0.5f) * oh)
    }

    @Suppress("unused") private fun dist(a: Float, b: Float) = sqrt(a * a + b * b) + abs(0f)
}
