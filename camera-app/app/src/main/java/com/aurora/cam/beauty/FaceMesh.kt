package com.aurora.cam.beauty

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Malha 3D do rosto (478 pontos) com o MediaPipe Face Landmarker, 100% no aparelho.
 */
class FaceMesh(private val ctx: Context) {
    private var landmarker: FaceLandmarker? = null

    val tris: IntArray by lazy {
        ctx.assets.open("face_tris.txt").bufferedReader().readText().trim().split(" ").map { it.toInt() }.toIntArray()
    }

    @Synchronized
    private fun get(): FaceLandmarker {
        landmarker?.let { return it }
        val opts = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("face_landmarker.task").build())
            .setRunningMode(RunningMode.IMAGE)
            .setNumFaces(1)
            .setMinFaceDetectionConfidence(0.5f)
            .build()
        return FaceLandmarker.createFromOptions(ctx, opts).also { landmarker = it }
    }

    /**
     * Detecta o rosto em [bmp]. [rotationDeg] é quanto a imagem precisa girar (horário)
     * para ficar em pé (a orientação EXIF): o detector funciona com o rosto em pé.
     * Devolve os pontos já nas coordenadas (pixels) de [bmp].
     */
    /**
     * Duas passadas: acha o rosto na imagem reduzida e roda de novo num recorte quadrado só do
     * rosto (1,7× o tamanho) em 640 px — os pontos ficam ~2× mais precisos (boca e olhos).
     */
    fun detect(bmp: Bitmap, rotationDeg: Int): BeautyEngine.Face? {
        val first = detectOnce(bmp, rotationDeg) ?: return null
        return try {
            var mnx = Float.MAX_VALUE; var mxx = -Float.MAX_VALUE; var mny = Float.MAX_VALUE; var mxy = -Float.MAX_VALUE
            for (i in 0 until min(468, first.x.size)) { mnx = min(mnx, first.x[i]); mxx = max(mxx, first.x[i]); mny = min(mny, first.y[i]); mxy = max(mxy, first.y[i]) }
            val side = (max(mxx - mnx, mxy - mny) * 1.7f).toInt()
            val cx = (mnx + mxx) / 2f; val cy = (mny + mxy) / 2f
            val x0 = (cx - side / 2f).toInt().coerceIn(0, bmp.width - 1); val y0 = (cy - side / 2f).toInt().coerceIn(0, bmp.height - 1)
            val sw = min(side, bmp.width - x0); val sh = min(side, bmp.height - y0)
            if (sw < 64 || sh < 64 || side < 64) return first
            val crop = Bitmap.createBitmap(bmp, x0, y0, sw, sh)
            val second = detectOnce(crop, rotationDeg)
            if (crop !== bmp) crop.recycle()
            if (second == null) first
            else BeautyEngine.Face(FloatArray(second.x.size) { second.x[it] + x0 }, FloatArray(second.y.size) { second.y[it] + y0 },
                second.facing, second.up, second.normals)
        } catch (e: Throwable) { Log.w("AuroraBeauty", "2ª passada", e); first }
    }

    private fun detectOnce(bmp: Bitmap, rotationDeg: Int): BeautyEngine.Face? = try {
        val s = 640f / max(bmp.width, bmp.height)
        val m = Matrix().apply { postScale(s, s); postRotate(rotationDeg.toFloat()) }
        val small = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        val res = get().detect(BitmapImageBuilder(small).build())
        val sw = small.width.toFloat()
        val sh = small.height.toFloat()
        if (small !== bmp) small.recycle()
        val lms = res.faceLandmarks().firstOrNull()
        if (lms == null || lms.size < 468) null else {
            val n = lms.size
            // espaço "em pé" (pixels da imagem pequena)
            val ux = FloatArray(n) { lms[it].x() }
            val uy = FloatArray(n) { lms[it].y() }
            val px = FloatArray(n) { ux[it] * sw }
            val py = FloatArray(n) { uy[it] * sh }
            val pz = FloatArray(n) { lms[it].z() * sw }
            val (facing, up) = computeNormals(px, py, pz, tris)
            val vn = vertexNormals(px, py, pz, tris)
            // volta para as coordenadas do bitmap original
            val W = bmp.width.toFloat()
            val H = bmp.height.toFloat()
            val x = FloatArray(n)
            val y = FloatArray(n)
            for (i in 0 until n) {
                val u = ux[i]; val v = uy[i]
                val (nx, ny) = when (((rotationDeg % 360) + 360) % 360) {
                    90 -> v to (1f - u)
                    180 -> (1f - u) to (1f - v)
                    270 -> (1f - v) to u
                    else -> u to v
                }
                x[i] = nx * W; y[i] = ny * H
            }
            BeautyEngine.Face(x, y, facing, up, vn)
        }
    } catch (e: Throwable) {
        Log.e("AuroraBeauty", "detecção de rosto", e)
        null
    }

    private var segmenter: ImageSegmenter? = null

    @Synchronized
    private fun seg(): ImageSegmenter {
        segmenter?.let { return it }
        val opts = ImageSegmenter.ImageSegmenterOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("selfie_multiclass.tflite").build())
            .setRunningMode(RunningMode.IMAGE)
            .setOutputConfidenceMasks(true)
            .setOutputCategoryMask(false)
            .build()
        return ImageSegmenter.createFromOptions(ctx, opts).also { segmenter = it }
    }

    /**
     * IA de segmentação (MediaPipe Selfie Multiclass): probabilidade de "pele do rosto" por pixel.
     * Devolve um amostrador (x, y normalizados no [bmp] original) -> 0..1, ou null se falhar.
     */
    fun faceSkin(bmp: Bitmap, rotationDeg: Int): ((Float, Float) -> Float)? = try {
        val s = 512f / max(bmp.width, bmp.height)
        val m = Matrix().apply { postScale(s, s); postRotate(rotationDeg.toFloat()) }
        val small = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        val res = seg().segment(BitmapImageBuilder(small).build())
        if (small !== bmp) small.recycle()
        val masks = res.confidenceMasks().orElse(null)
        if (masks == null || masks.size < 4) null else {
            // 0 fundo, 1 cabelo, 2 pele do corpo, 3 pele do rosto, 4 roupa, 5 outros -> rosto + pescoço
            fun read(i: Int): FloatArray {
                val b = com.google.mediapipe.framework.image.ByteBufferExtractor.extract(masks[i]).order(ByteOrder.nativeOrder()).asFloatBuffer()
                return FloatArray(b.remaining()).also { b.get(it) }
            }
            val mw = masks[3].width; val mh = masks[3].height
            val face = read(3); val body = read(2)
            val arr = FloatArray(mw * mh) { (face[it] + body[it]).coerceIn(0f, 1f) }
            val rot = ((rotationDeg % 360) + 360) % 360
            val fn: (Float, Float) -> Float = { x, y ->
                // original -> "em pé" (mesma rotação aplicada na imagem)
                val (u, v) = when (rot) { 90 -> (1f - y) to x; 180 -> (1f - x) to (1f - y); 270 -> y to (1f - x); else -> x to y }
                val fx = (u * mw - 0.5f).coerceIn(0f, mw - 1f); val fy = (v * mh - 0.5f).coerceIn(0f, mh - 1f)
                val ix = fx.toInt(); val iy = fy.toInt(); val ax = fx - ix; val ay = fy - iy
                val ix1 = kotlin.math.min(ix + 1, mw - 1); val iy1 = kotlin.math.min(iy + 1, mh - 1)
                (arr[iy * mw + ix] * (1 - ax) + arr[iy * mw + ix1] * ax) * (1 - ay) + (arr[iy1 * mw + ix] * (1 - ax) + arr[iy1 * mw + ix1] * ax) * ay
            }
            fn
        }
    } catch (e: Throwable) {
        Log.e("AuroraBeauty", "segmentação", e)
        null
    }

    /** IA: probabilidade de "pessoa" (tudo que não é fundo: cabelo, rosto, corpo, roupa) por pixel. */
    fun person(bmp: Bitmap, rotationDeg: Int): ((Float, Float) -> Float)? = try {
        val s = 512f / max(bmp.width, bmp.height)
        val m = Matrix().apply { postScale(s, s); postRotate(rotationDeg.toFloat()) }
        val small = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        val res = seg().segment(BitmapImageBuilder(small).build())
        if (small !== bmp) small.recycle()
        val masks = res.confidenceMasks().orElse(null)
        if (masks == null || masks.isEmpty()) null else {
            val mw = masks[0].width; val mh = masks[0].height
            val b = com.google.mediapipe.framework.image.ByteBufferExtractor.extract(masks[0]).order(ByteOrder.nativeOrder()).asFloatBuffer()
            val bg = FloatArray(b.remaining()).also { b.get(it) }
            val rot = ((rotationDeg % 360) + 360) % 360
            val fn: (Float, Float) -> Float = { x, y ->
                val (u, v) = when (rot) { 90 -> (1f - y) to x; 180 -> (1f - x) to (1f - y); 270 -> y to (1f - x); else -> x to y }
                val ix = (u * mw).toInt().coerceIn(0, mw - 1); val iy = (v * mh).toInt().coerceIn(0, mh - 1)
                1f - bg[iy * mw + ix]
            }
            fn
        }
    } catch (e: Throwable) { Log.e("AuroraBeauty", "pessoa", e); null }

    fun close() {
        try { landmarker?.close() } catch (_: Exception) {}; landmarker = null
        try { segmenter?.close() } catch (_: Exception) {}; segmenter = null
    }

    companion object {
    /** Normais por vértice: quanto cada ponto encara a câmera e quanto aponta para cima. */
    fun computeNormals(x: FloatArray, y: FloatArray, z: FloatArray, t: IntArray): Pair<FloatArray, FloatArray> {
        val v = vertexNormals(x, y, z, t)
        val n = x.size
        val facing = FloatArray(n) { (-v[2][it]).coerceIn(0f, 1f) }
        val up = FloatArray(n) { (-v[1][it]).coerceIn(0f, 1f) }
        return facing to up
    }

    /** Normais unitárias por vértice [nx, ny, nz] (z negativo = encara a câmera). */
    fun vertexNormals(x: FloatArray, y: FloatArray, z: FloatArray, t: IntArray): Array<FloatArray> {
        val n = x.size
        val nx = FloatArray(n); val ny = FloatArray(n); val nz = FloatArray(n)
        var k = 0
        while (k + 2 < t.size) {
            val a = t[k]; val b = t[k + 1]; val c = t[k + 2]
            k += 3
            if (a >= n || b >= n || c >= n) continue
            val e1x = x[b] - x[a]; val e1y = y[b] - y[a]; val e1z = z[b] - z[a]
            val e2x = x[c] - x[a]; val e2y = y[c] - y[a]; val e2z = z[c] - z[a]
            var cx = e1y * e2z - e1z * e2y
            var cy = e1z * e2x - e1x * e2z
            var cz = e1x * e2y - e1y * e2x
            if (cz > 0) { cx = -cx; cy = -cy; cz = -cz }   // normal apontando para a câmera
            for (v in intArrayOf(a, b, c)) { nx[v] += cx; ny[v] += cy; nz[v] += cz }
        }
        for (i in 0 until n) {
            val len = sqrt(nx[i] * nx[i] + ny[i] * ny[i] + nz[i] * nz[i]) + 1e-6f
            nx[i] /= len; ny[i] /= len; nz[i] /= len
        }
        return arrayOf(nx, ny, nz)
    }
    }
}
