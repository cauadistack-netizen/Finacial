package com.aurora.cam.processing

import android.graphics.Bitmap
import java.io.OutputStream
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Parâmetros do acabamento (tone mapping local, cor, nitidez). */
data class FinishParams(
    /** Ganho de exposição linear para desfazer a subexposição proposital da captura. */
    val exposureGain: Float = 1f,
    /** Quanto as sombras são levantadas localmente (0 = nada, 0.5 = forte). */
    val shadowLift: Float = 0.3f,
    val maxLocalGain: Float = 3f,
    /** Brilho mínimo da cena (log-média linear). Cenas mais escuras recebem ganho global. */
    val minKey: Float = 0.04f,
    val maxAutoGain: Float = 1.5f,
    val sharpen: Float = 0.45f,
    val chromaDenoise: Int = 1,
    val saturation: Float = 1.08f,
    val contrast: Float = 1.04f,
    /** Rosto (normalizado na imagem): cx, cy, rx, ry — para clarear rosto contra a luz. */
    val face: FloatArray? = null,
    /** Evita corrigir uma pele em função de outra ou de um valor fixo de claridade. */
    val naturalSkin: Boolean = false,
    /** Estimativa efêmera da própria foto após a fusão. Não usada no Pro/RAW/Original. */
    val skinMap: SkinTone.Map? = null,
    /** Desativa correção residual quando a luz é mista, colorida, ou manual. */
    val skinResidualBalance: Boolean = false,
)

/**
 * Transforma a imagem fundida (alta precisão) em JPEG:
 *  - tone mapping local (HDR): sombras sobem, altas luzes são comprimidas sem estourar;
 *  - redução de ruído de cor;
 *  - nitidez com limiar (não realça ruído);
 *  - conversão YUV -> RGB e compressão JPEG.
 */
object Finisher {
    private const val LUT = 4096
    private val toLin = FloatArray(LUT + 1) { (it / LUT.toFloat()).pow(2.2f) }
    private val toGamma = FloatArray(LUT + 1) { (it / LUT.toFloat()).pow(1f / 2.2f) }

    private fun lin(v: Float): Float = toLin[(v.coerceIn(0f, 1f) * LUT).toInt()]
    private fun gam(v: Float): Float = toGamma[(v.coerceIn(0f, 1f) * LUT).toInt()]

    fun finish(img: MergedImage, p: FinishParams, out: OutputStream, quality: Int, post: ((Bitmap) -> Unit)? = null) {
        val bmp = Bitmap.createBitmap(img.width, img.height, Bitmap.Config.ARGB_8888)
        render(img, p) { y0, rows, px -> synchronized(bmp) { bmp.setPixels(px, 0, img.width, 0, y0, img.width, rows) } }
        post?.let { try { it(bmp) } catch (e: Throwable) { android.util.Log.e("AuroraCam", "pós-processamento", e) } }
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
        bmp.recycle()
    }

    /** Renderiza em faixas de linhas ARGB; [sink] recebe (primeira linha, nº de linhas, pixels). */
    fun render(img: MergedImage, p: FinishParams, sink: (Int, Int, IntArray) -> Unit) =
        renderCore(img, p, sink, null)

    /**
     * Mesmo acabamento da foto, mas devolvendo YUV 4:2:0 (para os quadros de vídeo da Live).
     * [out] precisa ter o mesmo tamanho da imagem.
     */
    fun renderYuv(img: MergedImage, p: FinishParams, out: YuvFrame) = renderCore(img, p, null, out)

    private fun renderCore(img: MergedImage, p: FinishParams, sink: ((Int, Int, IntArray) -> Unit)?, out: YuvFrame?) {
        val w = img.width
        val h = img.height
        val cw = img.cw
        val ch = img.ch
        val y = img.y
        val u = img.u
        val v = img.v

        // ---------- mapa de luminância em baixa resolução (1/16) ----------
        val bs = 16
        val lw = (w + bs - 1) / bs
        val lh = (h + bs - 1) / bs
        val low = FloatArray(lw * lh)
        IntStream.range(0, lh).parallel().forEach { ly ->
            for (lx in 0 until lw) {
                var s = 0f
                var n = 0
                val y0 = ly * bs
                val x0 = lx * bs
                var yy = y0
                while (yy < min(y0 + bs, h)) {
                    var xx = x0
                    val row = yy * w
                    while (xx < min(x0 + bs, w)) {
                        s += lin(y[row + xx]); n++
                        xx += 2
                    }
                    yy += 2
                }
                low[ly * lw + lx] = if (n > 0) s / n else 0f
            }
        }

        // brilho global da cena (log-média)
        var logSum = 0.0
        for (l in low) logSum += ln((l + 1e-4f).toDouble())
        val key = exp(logSum / low.size).toFloat()
        var e = p.exposureGain
        if (key * e < p.minKey) e = min(p.minKey / max(key, 1e-4f), e * p.maxAutoGain)

        // Base de iluminação preservando bordas fortes: difusão bilateral separável
        // na grade 1/16. Uma janela luminosa deixa de contaminar a sombra adjacente.
        if (p.shadowLift > 0f || p.face != null) edgeAwareBase(low, lw, lh, 6)

        // ---------- luz no rosto: se o rosto está escuro (contra a luz), clareia só a região dele ----------
        var faceGain = 1f
        val fc = if (p.naturalSkin) null else p.face
        if (fc != null) {
            var s = 0f; var n = 0
            for (ly in 0 until lh) for (lx in 0 until lw) {
                val dx = ((lx + 0.5f) * bs / w - fc[0]) / fc[2]; val dy = ((ly + 0.5f) * bs / h - fc[1]) / fc[3]
                if (dx * dx + dy * dy <= 0.6f) { s += low[ly * lw + lx]; n++ }
            }
            if (n > 0) {
                val fm = s / n * e
                // alvo de pele em luz linear (~meio-tom); no máx. +2 EV, suave
                // mais contido: no máx. ~+1,2 EV (antes +2 EV clareava demais)
                // rosto bem exposto: alvo ~ sRGB 140 na pele (antes só agia abaixo de ~92, e as fotos saíam com o rosto escuro);
                // no máx. ~+0,8 EV e só na pele
                faceGain = (0.26f / max(fm, 1e-4f)).coerceIn(1f, 1.9f).pow(0.85f)
            }
        }
        val fcx = fc?.get(0) ?: 0f; val fcy = fc?.get(1) ?: 0f
        val frx = (fc?.get(2) ?: 1f) * 1.25f; val fry = (fc?.get(3) ?: 1f) * 1.45f

        val skinMap = if (p.naturalSkin) p.skinMap else null
        val target = 0.18f
        val alpha = p.shadowLift
        val maxG = p.maxLocalGain
        val knee = 0.7f
        val xmax = max(e, 1.0001f)
        val contrast = p.contrast

        // ---------- tone mapping, processado por blocos 2x2 (mantém cor coerente) ----------
        IntStream.range(0, ch).parallel().forEach { by ->
            for (bx in 0 until cw) {
                val px = bx * 2
                val py = by * 2
                // posição contínua no mapa baixa-res (interpolação bilinear)
                val fx = (px + 1f) / bs - 0.5f
                val fy = (py + 1f) / bs - 0.5f
                val ix = fx.toInt().coerceIn(0, lw - 1)
                val iy = fy.toInt().coerceIn(0, lh - 1)
                val ix1 = min(ix + 1, lw - 1)
                val iy1 = min(iy + 1, lh - 1)
                val ax = (fx - ix).coerceIn(0f, 1f)
                val ay = (fy - iy).coerceIn(0f, 1f)
                val baseLb = (low[iy * lw + ix] * (1 - ax) + low[iy * lw + ix1] * ax) * (1 - ay) +
                    (low[iy1 * lw + ix] * (1 - ax) + low[iy1 * lw + ix1] * ax) * ay
                // Ancoragem local só em discrepâncias grandes (fronteira dentro de um tile).
                // Textura fina continua dependendo da base suave e não de cada pixel isolado.
                val ii = py * w + px
                val blockL = (lin(y[ii]) + lin(y[ii + 1]) + lin(y[ii + w]) + lin(y[ii + w + 1])) * 0.25f
                val ratioEdge = (max(baseLb, blockL) + 0.004f) / (min(baseLb, blockL) + 0.004f)
                val edgeBlend = ((ratioEdge - 1.7f) / 2.3f).coerceIn(0f, 1f)
                val lb = baseLb * (1f - edgeBlend) + blockL * edgeBlend
                val skin = skinMap?.at((px + 1f) / w, (py + 1f) / h) ?: 0f
                var gl = if (alpha > 0f) (target / (lb * e + 1e-3f)).pow(alpha) else 1f
                gl = gl.coerceIn(1f, maxG)
                if (faceGain > 1.01f) {
                    // elipse grande (rosto + pescoço), borda bem esfumada
                    val dx = (px.toFloat() / w - fcx) / frx; val dy = (py.toFloat() / h - fcy + 0.25f * fry * 0.3f) / fry
                    val d = kotlin.math.sqrt(dx * dx + dy * dy)
                    val m = (1f - ((d - 0.45f) / 0.55f).coerceIn(0f, 1f)).let { it * it * (3 - 2 * it) }
                    // só o que está escuro (o rosto contra a luz), nunca a janela/céu ao lado
                    val dk = 1f - ((lb * e - 0.2f) / 0.3f).coerceIn(0f, 1f)
                    // e só PELE (tom quente): parede/teto/cabelo em volta não ganham "auréola" clara
                    val ci0 = by * cw + bx
                    // "quentura" relativa ao brilho (medido nas fotos: pele 0,18–0,41; teto/parede ~0; cabelo ~0,02)
                    val warm = (v[ci0] - 0.6f * u[ci0]) / max(y[py * w + px], 0.03f)
                    val skinW = ((warm - 0.06f) / 0.08f).coerceIn(0f, 1f)
                    if (m > 0f) gl *= 1f + (faceGain - 1f) * m * dk * skinW
                }
                // A exposição global continua; o brilho intrínseco não é tratado como sombra.
                // Máscara incerta tem efeito graduado e nunca iguala a luminância entre pessoas.
                gl = 1f + (gl - 1f) * (1f - skin)
                var before = 0f
                var after = 0f
                for (j in 0 until 4) {
                    val idx = (py + (j shr 1)) * w + px + (j and 1)
                    val yi = y[idx]
                    // A recuperação local é para sombras/médios tons, não para o céu/janela.
                    val vlin = lin(yi)
                    val high = ((vlin * e - 0.18f) / 0.55f).coerceIn(0f, 1f)
                    val shoulderMask = 1f - high * high * (3f - 2f * high)
                    val gain = 1f + (gl - 1f) * shoulderMask
                    var x = vlin * e * gain
                    val top = xmax * gain
                    x = if (x <= knee) x else if (x >= top) 1f else {
                        // "ombro" suave: inclinação contínua no joelho, chega a 1.0 no máximo
                        val t = ((x - knee) / (top - knee)).coerceIn(0f, 1f)
                        val kk = (top - knee) / (1f - knee)
                        knee + (1f - knee) * (1f - (1f - t).pow(kk))
                    }
                    var yo = gam(x)
                    // Curva S de contraste ancorada em 0 e 1, evitando clip de altas luzes.
                    yo = (yo + (yo - 0.5f) * (contrast - 1f) * 4f * yo * (1f - yo)).coerceIn(0f, 1f)
                    y[idx] = yo
                    before += yi
                    after += yo
                }
                val ci = by * cw + bx
                val ratio = ((after + 1e-3f) / (before + 1e-3f)).coerceIn(0.5f, 3f)
                val usual = ratio.pow(0.7f) * p.saturation
                // Para pele, manter a própria cromaticidade do quadro: nada de paleta ideal.
                // A compressão de gamut abaixo mantém a direção de cor sem recortar canais.
                val cs = usual * (1f - skin) + ratio * skin
                val originalY = before * 0.25f
                val ub = if (skinMap != null && p.skinResidualBalance) skinMap.correctedU(originalY, u[ci]) else u[ci]
                val vb = if (skinMap != null && p.skinResidualBalance) skinMap.correctedV(originalY, v[ci]) else v[ci]
                u[ci] = ub * cs
                v[ci] = vb * cs
            }
        }

        // ---------- ruído de cor ----------
        if (p.chromaDenoise > 0) {
            // Guia compacta compartilhada por U e V, sem refazer médias a cada vizinho.
            val cg = ByteArray(cw * ch)
            IntStream.range(0, ch).parallel().forEach { yy ->
                for (x in 0 until cw) {
                    val i = yy * 2 * w + x * 2
                    cg[yy * cw + x] = ((y[i] + y[i + 1] + y[i + w] + y[i + w + 1]) * 63.75f + 0.5f).toInt().coerceIn(0, 255).toByte()
                }
            }
            chromaEdges(u, cg, cw, ch, p.chromaDenoise.coerceIn(1, 3))
            chromaEdges(v, cg, cw, ch, p.chromaDenoise.coerceIn(1, 3))
        }

        // ---------- nitidez + RGB, em faixas para economizar memória ----------
        val strip = 64
        val amount = p.sharpen
        val thr = max(img.noise / 255f * 1.5f, 0.004f) / sqrt(img.frames.toFloat())
        val strips = (h + strip - 1) / strip
        IntStream.range(0, strips).parallel().forEach { s ->
            val y0 = s * strip
            val y1 = min(y0 + strip, h)
            val px = if (out == null) IntArray(w * (y1 - y0)) else null
            val oy = out?.y
            val ou = out?.u
            val ov = out?.v
            for (yy in y0 until y1) {
                val up = max(yy - 1, 0) * w
                val row = yy * w
                val dn = min(yy + 1, h - 1) * w
                val crow = (min(yy shr 1, ch - 1)) * cw
                for (xx in 0 until w) {
                    val l = max(xx - 1, 0)
                    val r = min(xx + 1, w - 1)
                    val c = y[row + xx]
                    var lum = c
                    if (amount > 0f) {
                        val blur = (y[up + l] + y[up + xx] * 2 + y[up + r] +
                            y[row + l] * 2 + c * 4 + y[row + r] * 2 +
                            y[dn + l] + y[dn + xx] * 2 + y[dn + r]) / 16f
                        var d = c - blur
                        // limiar suave: detalhes menores que o ruído não são realçados
                        d = if (d > thr) d - thr else if (d < -thr) d + thr else 0f
                        // Não produz um pixel mais claro/escuro que os vizinhos: sem
                        // halos de nitidez artificiais em cabelo, janela, pele e texto.
                        val lo = minOf(c, y[row + l], y[row + r], y[up + xx], y[dn + xx])
                        val hi = maxOf(c, y[row + l], y[row + r], y[up + xx], y[dn + xx])
                        lum = (c + d * amount * 2f).coerceIn(lo, hi)
                    }
                    val ci = crow + min(xx shr 1, cw - 1)
                    val su = u[ci]
                    val sv = v[ci]
                    // Comprime crominância mantendo a direção de cor (matiz) em vez
                    // de recortar canais RGB individualmente. Protege peles e neon.
                    val scale = gamutScale(lum, su, sv)
                    val cu = su * scale
                    val cv = sv * scale
                    if (oy != null) {
                        oy[row + xx] = (lum * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
                        if ((yy and 1) == 0 && (xx and 1) == 0 && (yy shr 1) < ch && (xx shr 1) < cw) {
                            val bb = minOf(scale, gamutScale(y[row + min(xx + 1, w - 1)], su, sv),
                                gamutScale(y[min(yy + 1, h - 1) * w + xx], su, sv),
                                gamutScale(y[min(yy + 1, h - 1) * w + min(xx + 1, w - 1)], su, sv))
                            ou!![ci] = (su * bb * 255f + 128.5f).toInt().coerceIn(0, 255).toByte()
                            ov!![ci] = (sv * bb * 255f + 128.5f).toInt().coerceIn(0, 255).toByte()
                        }
                        continue
                    }
                    val rr = lum + 1.402f * cv
                    val gg = lum - 0.344136f * cu - 0.714136f * cv
                    val bb = lum + 1.772f * cu
                    val ri = (rr * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val gi = (gg * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val bi = (bb * 255f + 0.5f).toInt().coerceIn(0, 255)
                    px!![(yy - y0) * w + xx] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                }
            }
            if (px != null) sink!!(y0, y1 - y0, px)
        }
    }

    private fun gamutScale(luma: Float, u: Float, v: Float): Float {
        val r = 1.402f * v
        val g = -0.344136f * u - 0.714136f * v
        val b = 1.772f * u
        val hi = maxOf(r, g, b, 0f)
        val lo = minOf(r, g, b, 0f)
        var k = 1f
        if (hi > 0f) k = min(k, (1f - luma).coerceAtLeast(0f) / hi)
        if (lo < 0f) k = min(k, luma.coerceAtLeast(0f) / -lo)
        return k.coerceIn(0f, 1f)
    }

    // Aproximação bilateral separável. Guia logarítmica mantém bordas inclusive em sombras.
    private fun edgeAwareBase(a: FloatArray, w: Int, h: Int, r: Int) {
        val guide = FloatArray(a.size) { ln(a[it] + 0.004f) }
        val tmp = FloatArray(a.size)
        fun weight(i: Int, j: Int, dist: Int): Float {
            val delta = (guide[i] - guide[j]) * 1.6f
            val d2 = delta * delta
            return (r + 1f - abs(dist)) / (1f + d2 * d2)
        }
        IntStream.range(0, h).parallel().forEach { yy ->
            for (x in 0 until w) {
                val i = yy * w + x
                var sum = 0f; var ws = 0f
                for (k in -r..r) { val j = yy * w + (x + k).coerceIn(0, w - 1); val wt = weight(i, j, k); sum += a[j] * wt; ws += wt }
                tmp[i] = sum / ws
            }
        }
        IntStream.range(0, w).parallel().forEach { x ->
            for (yy in 0 until h) {
                val i = yy * w + x
                var sum = 0f; var ws = 0f
                for (k in -r..r) { val j = (yy + k).coerceIn(0, h - 1) * w + x; val wt = weight(i, j, k); sum += tmp[j] * wt; ws += wt }
                a[i] = sum / ws
            }
        }
    }

    // Suaviza ruído UV sem arrastar a cor para a pele ou para o outro lado de uma borda.
    private fun chromaEdges(a: FloatArray, guide: ByteArray, w: Int, h: Int, r: Int) {
        val tmp = FloatArray(a.size)
        fun guideAt(i: Int): Float = (guide[i].toInt() and 255) / 255f
        fun weight(dl: Float, dc: Float, k: Int): Float {
            val rl = dl * 12f; val rc = dc * 9f
            val q = rl * rl + rc * rc
            return (r + 1f - abs(k)) / (1f + q * q)
        }
        IntStream.range(0, h).parallel().forEach { yy ->
            for (x in 0 until w) {
                val i = yy * w + x; val l = guideAt(i)
                var sum = 0f; var ws = 0f
                for (k in -r..r) {
                    val xx = (x + k).coerceIn(0, w - 1); val j = yy * w + xx
                    val wt = weight(guideAt(j) - l, a[j] - a[i], k); sum += a[j] * wt; ws += wt
                }
                tmp[i] = sum / ws
            }
        }
        IntStream.range(0, w).parallel().forEach { x ->
            for (yy in 0 until h) {
                val i = yy * w + x; val l = guideAt(i)
                var sum = 0f; var ws = 0f
                for (k in -r..r) {
                    val y2 = (yy + k).coerceIn(0, h - 1); val j = y2 * w + x
                    val wt = weight(guideAt(j) - l, tmp[j] - tmp[i], k); sum += tmp[j] * wt; ws += wt
                }
                a[i] = sum / ws
            }
        }
    }

    /** Desfoque de caixa separável, in-place. */
    fun boxBlur(a: FloatArray, w: Int, h: Int, r: Int) {
        if (r <= 0) return
        val tmp = FloatArray(a.size)
        val norm = 1f / (2 * r + 1)
        IntStream.range(0, h).parallel().forEach { y ->
            val row = y * w
            var s = 0f
            for (i in -r..r) s += a[row + i.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = s * norm
                s += a[row + min(x + r + 1, w - 1)] - a[row + max(x - r, 0)]
            }
        }
        IntStream.range(0, w).parallel().forEach { x ->
            var s = 0f
            for (i in -r..r) s += tmp[i.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                a[y * w + x] = s * norm
                s += tmp[min(y + r + 1, h - 1) * w + x] - tmp[max(y - r, 0) * w + x]
            }
        }
    }
}
