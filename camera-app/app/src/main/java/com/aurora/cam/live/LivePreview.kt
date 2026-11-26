package com.aurora.cam.live

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.aurora.cam.beauty.BeautyEngine
import com.aurora.cam.beauty.BeautyOptions
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import kotlinx.coroutines.CompletableDeferred
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Preview com beleza/maquiagem AO VIVO (GPU + IA):
 *  - GPU (todo quadro): filtro de pele que preserva bordas, remoção de manchas, olheiras,
 *    luz automática, oleosidade, glow, lip tint, blush/rubor, iluminador — mesma matemática (Lab) da foto;
 *  - IA (~10–20 vezes/s, em outra thread): malha 3D do rosto (MediaPipe), segmentação pele/cabelo,
 *    medição de cor e da direção da luz.
 * A foto salva continua recebendo a versão completa (BeautyEngine).
 */
class LivePreview(
    private val ctx: Context,
    private val previewTexture: SurfaceTexture,
    inW: Int, inH: Int,
    @Volatile var options: BeautyOptions,
) {
    private val camW = max(inW, inH)
    private val camH = min(inW, inH)
    private val workW = camH           // retrato
    private val workH = camW
    private val halfW = workW / 2; private val halfH = workH / 2
    private val qW = workW / 4; private val qH = workH / 4
    private val fS = 384   // busca: quadrado girado cobrindo a imagem toda
    private val cS = 320   // recorte quadrado do rosto, girado junto com ele (mais preciso)

    private val glThread = HandlerThread("live-gl").apply { start() }
    private val gl = Handler(glThread.looper)
    private val aiThread = HandlerThread("live-ai").apply { start() }
    private val ai = Handler(aiThread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var screen: EGLSurface = EGL14.EGL_NO_SURFACE
    private var oesTex = 0
    private var inputST: SurfaceTexture? = null
    var inputSurface: Surface? = null
        private set

    private var pCopy = 0; private var pBil = 0; private var pMesh = 0; private var pFinal = 0
    private var texHalf = 0; private var fboHalf = 0
    private var texBilA = 0; private var fboBilA = 0
    private var texBilB = 0; private var fboBilB = 0
    private val texM = IntArray(3); private var fboMask = 0
    private var texAna = 0; private var fboAna = 0
    private var texCrop = 0; private var fboCrop = 0
    private var pCrop = 0
    /**
     * Recorte que a IA analisa, em pixels do preview: [centroX, centroY, lado, ângulo(rad)].
     * O ângulo acompanha a inclinação do rosto (linha dos olhos) — rosto sempre "em pé" para a IA.
     * null = procurar na imagem toda, tentando a posição do celular e depois as outras.
     */
    @Volatile private var cropT: FloatArray? = null
    /** Modo Retrato: força do desfoque do fundo (0 = desligado). */
    @Volatile var portrait = 0f
    /** Profundidade do Retrato 0..1: o fundo perto da pessoa desfoca menos. */
    @Volatile var portraitDepth = 0.5f
    private val pfW = 192
    private val pfH = (192f * workH / workW).roundToInt()
    private var texPF = 0; private var fboPF = 0
    private var texPerson = 0
    @Volatile private var personBusy = false
    @Volatile private var pendingPerson: FloatArray? = null
    @Volatile private var pendingPersonW = 1
    private var personOn = false
    private var frameNo = 0
    /** Orientação do celular (0, 90, 180, 270), vinda da Activity. */
    @Volatile var deviceDeg = 0
    private var searchIdx = 0
    private var lost = 0
    private val euro = OneEuro(LiveFaceModel.NV * 3)
    @Volatile private var pendingSegT = floatArrayOf(0f, 0f, 1f, 0f)
    private var segT = floatArrayOf(0f, 0f, 1f, 0f)
    private var segW = 1; private var segH = 1
    private var texSeg = 0
    private var vbo = 0; private var ibo = 0; private var nIdx = 0
    private lateinit var quad: FloatBuffer
    private val stM = FloatArray(16)
    // leitura assíncrona (PBO): o pedido sai num quadro e é lido no seguinte — a GPU não para
    private val pbo = IntArray(1)
    private var inflight: FloatArray? = null
    private var inflightN = 0

    // ---- rastreio do rosto a cada quadro (as máscaras da IA chegam atrasadas; aqui elas são
    // deslocadas para onde o rosto está AGORA — sem "sombra" atrasada quando você se mexe)
    private val TRK = 64
    private var texTrk = 0
    private var fboTrk = 0
    private val trkBuf by lazy { ByteBuffer.allocateDirect(TRK * TRK * 4).order(ByteOrder.nativeOrder()) }
    private var trkPrev: ByteArray? = null
    private var trkPrevC = floatArrayOf(0f, 0f)
    private var trkPrevS = 0f
    private val trkT = floatArrayOf(0f, 0f)                // deslocamento acumulado do rosto (px da tela)
    private val trkHist = HashMap<Long, FloatArray>()       // quadro -> deslocamento acumulado naquele quadro
    private var fIdx = 0L
    @Volatile private var pendingFrame = 0L
    @Volatile private var cropFrame = 0L
    private var maskFrame = 0L
    private var segFrame = 0L
    @Volatile private var pendingSegFrame = 0L
    private var faceC = floatArrayOf(0f, 0f)                // centro do rosto no quadro da última máscara
    @Volatile private var pendingFaceC = floatArrayOf(0f, 0f)
    private var speedFw = 0f
    private var inflightFrame = 0L

    private fun histT(k: Long): FloatArray = trkHist[k] ?: trkT

    /** Recorte 64x64 do rosto -> luminância (linhas de cima para baixo). */
    private fun trackPatch(cx: Float, cy: Float, side: Float): ByteArray {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboTrk)
        GLES30.glViewport(0, 0, TRK, TRK)
        GLES30.glUseProgram(pCrop); bindOes(pCrop, 0)
        GLES30.glUniform2f(u(pCrop, "uC"), cx, cy)
        GLES30.glUniform1f(u(pCrop, "uS"), side)
        GLES30.glUniform2f(u(pCrop, "uRot"), 1f, 0f)
        GLES30.glUniform2f(u(pCrop, "uScr"), workW.toFloat(), workH.toFloat())
        drawQuad()
        trkBuf.position(0)
        GLES30.glReadPixels(0, 0, TRK, TRK, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, trkBuf)
        val out = ByteArray(TRK * TRK)
        for (yy in 0 until TRK) {
            val src = (TRK - 1 - yy) * TRK * 4
            for (xx in 0 until TRK) {
                val i = src + xx * 4
                val l = ((trkBuf.get(i).toInt() and 255) * 77 + (trkBuf.get(i + 1).toInt() and 255) * 150 + (trkBuf.get(i + 2).toInt() and 255) * 29) shr 8
                out[yy * TRK + xx] = l.toByte()
            }
        }
        return out
    }

    /** Mede quanto o rosto andou desde o quadro anterior e acumula. */
    private fun track() {
        if (!meshReady || fw < 8f) { trkPrev = null; return }
        val off = floatArrayOf(trkT[0] - histT(maskFrame)[0], trkT[1] - histT(maskFrame)[1])
        val cx = faceC[0] + off[0]; val cy = faceC[1] + off[1]
        val side = fw * 1.15f
        val cur = trackPatch(cx, cy, side)
        val prev = trkPrev
        if (prev != null && trkPrevS > 0f) {
            val d = com.aurora.cam.video.VideoMotion.estimate(prev, cur, TRK, TRK)
            if (kotlin.math.abs(d[0]) < 14f && kotlin.math.abs(d[1]) < 14f) {
                val k = trkPrevS / TRK
                val mx = d[0] * k + (cx - trkPrevC[0]); val my = d[1] * k + (cy - trkPrevC[1])
                trkT[0] += mx; trkT[1] += my
                speedFw = speedFw * 0.7f + 0.3f * (kotlin.math.hypot(mx, my) / max(fw, 1f))
            }
        }
        trkPrev = cur; trkPrevC = floatArrayOf(cx, cy); trkPrevS = side
    }

    @Volatile private var aiBusy = false
    @Volatile private var pending: LiveFaceModel.Result? = null
    @Volatile private var pendingSeg: FloatArray? = null
    @Volatile private var faceSeen = 0L
    private val uni = LiveUniforms()
    private var uniInit = false
    private var faceAlpha = 0f
    private var fw = 0f
    private var segOn = false
    private var meshReady = false
    @Volatile private var released = false

    @Volatile private var landmarker: FaceLandmarker? = null
    @Volatile private var segmenter: ImageSegmenter? = null
    private var aiCount = 0
    private val tris by lazy { ctx.assets.open("face_tris.txt").bufferedReader().readText().trim().split(" ").map { it.toInt() }.toIntArray() }
    var onError: ((String) -> Unit)? = null

    fun start(): CompletableDeferred<Surface> {
        val d = CompletableDeferred<Surface>()
        gl.post {
            try { initEgl(); initGl(); d.complete(inputSurface!!) }
            catch (e: Throwable) { Log.e(TAG, "init", e); d.completeExceptionally(e) }
        }
        ai.post {
            try {
                landmarker = FaceLandmarker.createFromOptions(ctx, FaceLandmarker.FaceLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("face_landmarker.task").build())
                    .setRunningMode(RunningMode.IMAGE).setNumFaces(1).build())   // o rastreio é nosso (recorte do rosto)
                segmenter = ImageSegmenter.createFromOptions(ctx, ImageSegmenter.ImageSegmenterOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath("selfie_multiclass.tflite").build())
                    .setRunningMode(RunningMode.IMAGE).setOutputConfidenceMasks(true).setOutputCategoryMask(false).build())
            } catch (e: Throwable) { Log.e(TAG, "IA", e); onError?.invoke("IA do preview indisponível") }
        }
        return d
    }

    fun release() {
        if (released) return
        released = true
        val latch = CountDownLatch(1)
        gl.post {
            try {
                inputST?.setOnFrameAvailableListener(null)
                inputSurface?.release(); inputST?.release()
                if (display != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (screen != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, screen)
                    if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                    EGL14.eglReleaseThread()
                }
            } catch (e: Throwable) { Log.w(TAG, "release", e) }
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        glThread.quitSafely()
        ai.post { try { landmarker?.close(); segmenter?.close() } catch (_: Throwable) {} ; aiThread.quitSafely() }
    }

    // ------------------------------------------------------------------ EGL / GL

    private fun initEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1))
        val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        check(EGL14.eglChooseConfig(display, intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL14.EGL_NONE), 0, cfgs, 0, 1, n, 0) && n[0] > 0)
        config = cfgs[0]
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT)
        previewTexture.setDefaultBufferSize(workW, workH)
        screen = EGL14.eglCreateWindowSurface(display, config, previewTexture, intArrayOf(EGL14.EGL_NONE), 0)
        check(screen != EGL14.EGL_NO_SURFACE)
        check(EGL14.eglMakeCurrent(display, screen, screen, context))
    }

    private fun tex2d(w: Int, h: Int, internal: Int, format: Int, mip: Boolean): Int {
        val t = IntArray(1); GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, internal, w, h, 0, format, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, if (mip) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        if (mip) GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        return t[0]
    }

    private fun fbo(vararg texs: Int): Int {
        val f = IntArray(1); GLES30.glGenFramebuffers(1, f, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0])
        texs.forEachIndexed { i, t -> GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0 + i, GLES30.GL_TEXTURE_2D, t, 0) }
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "FBO" }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return f[0]
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type); GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
        val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("shader: " + GLES30.glGetShaderInfoLog(s))
        return s
    }

    private fun program(vs: String, fs: String, attrs: List<String>): Int {
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, vs)); GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fs))
        attrs.forEachIndexed { i, a -> GLES30.glBindAttribLocation(p, i, a) }
        GLES30.glLinkProgram(p)
        val ok = IntArray(1); GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("link: " + GLES30.glGetProgramInfoLog(p))
        return p
    }

    private fun initGl() {
        quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).also { it.position(0) }
        val t = IntArray(1); GLES30.glGenTextures(1, t, 0); oesTex = t[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val st = SurfaceTexture(oesTex)
        st.setDefaultBufferSize(camW, camH)
        st.setOnFrameAvailableListener({ onFrame() }, gl)
        inputST = st
        inputSurface = Surface(st)

        pCopy = program(VS, FS_COPY, listOf("aPos"))
        pCrop = program(VS, FS_CROP, listOf("aPos"))
        pBil = program(VS, FS_BIL, listOf("aPos"))
        pMesh = program(VS_MESH, FS_MESH, listOf("aPos", "aN", "aW0", "aW1"))
        pFinal = program(VS, FS_FINAL, listOf("aPos"))

        texHalf = tex2d(halfW, halfH, GLES30.GL_RGBA8, GLES30.GL_RGBA, true); fboHalf = fbo(texHalf)
        texBilA = tex2d(halfW, halfH, GLES30.GL_RGBA8, GLES30.GL_RGBA, false); fboBilA = fbo(texBilA)
        texBilB = tex2d(halfW, halfH, GLES30.GL_RGBA8, GLES30.GL_RGBA, false); fboBilB = fbo(texBilB)
        for (i in 0..2) texM[i] = tex2d(qW, qH, GLES30.GL_RGBA8, GLES30.GL_RGBA, true)
        fboMask = fbo(*texM)
        texAna = tex2d(fS, fS, GLES30.GL_RGBA8, GLES30.GL_RGBA, false); fboAna = fbo(texAna)
        GLES30.glGenBuffers(1, pbo, 0)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo[0])
        GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, fS * fS * 4, null, GLES30.GL_STREAM_READ)
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        texCrop = tex2d(cS, cS, GLES30.GL_RGBA8, GLES30.GL_RGBA, false); fboCrop = fbo(texCrop)
        texTrk = tex2d(TRK, TRK, GLES30.GL_RGBA8, GLES30.GL_RGBA, false); fboTrk = fbo(texTrk)
        texSeg = tex2d(1, 1, GLES30.GL_R8, GLES30.GL_RED, false)
        texPerson = tex2d(1, 1, GLES30.GL_R8, GLES30.GL_RED, false)
        texPF = tex2d(pfW, pfH, GLES30.GL_RGBA8, GLES30.GL_RGBA, false); fboPF = fbo(texPF)

        val b = IntArray(2); GLES30.glGenBuffers(2, b, 0); vbo = b[0]; ibo = b[1]
        val idx = tris.filter { it < LiveFaceModel.NV }
        nIdx = tris.size
        val sb = ByteBuffer.allocateDirect(tris.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (i in tris) sb.put(i.toShort()); sb.position(0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, tris.size * 2, sb, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, LiveFaceModel.NV * LiveFaceModel.STRIDE * 4, null, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        if (idx.size != tris.size) Log.w(TAG, "triângulos com índice inválido")
    }

    private fun drawQuad() {
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun u(p: Int, n: String) = GLES30.glGetUniformLocation(p, n)

    private fun bindOes(p: Int, unit: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES30.glUniform1i(u(p, "uOes"), unit)
        GLES30.glUniformMatrix4fv(u(p, "uTex"), 1, false, stM, 0)
    }

    private fun bindTex(p: Int, name: String, tex: Int, unit: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glUniform1i(u(p, name), unit)
    }

    // ------------------------------------------------------------------ por quadro

    private fun onFrame() {
        if (released) return
        try { frame() } catch (e: Throwable) { Log.e(TAG, "frame", e); onError?.invoke(e.message ?: "erro na GPU") }
    }

    private fun frame() {
        val st = inputST ?: return
        EGL14.eglMakeCurrent(display, screen, screen, context)
        st.updateTexImage()
        st.getTransformMatrix(stM)
        val o = options
        fIdx++
        try { track() } catch (e: Throwable) { trkPrev = null }
        trkHist[fIdx] = trkT.copyOf()
        trkHist.remove(fIdx - 90)

        // 1) cópia em meia resolução (+ mipmaps = desfoques baratos em várias escalas)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboHalf)
        GLES30.glViewport(0, 0, halfW, halfH)
        GLES30.glUseProgram(pCopy); bindOes(pCopy, 0); drawQuad()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texHalf); GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)

        // 2a) leitura pedida no quadro anterior: já está pronta, entrega para a IA
        inflight?.let { t ->
            val n = inflightN
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo[0])
            val mapped = GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER, 0, n * n * 4, GLES30.GL_MAP_READ_BIT) as? ByteBuffer
            if (mapped != null) {
                mapped.order(ByteOrder.nativeOrder())
                val px = IntArray(n * n)
                for (yy in 0 until n) {
                    val src = (n - 1 - yy) * n * 4   // GL lê de baixo para cima
                    for (xx in 0 until n) {
                        val i = src + xx * 4
                        val r = mapped.get(i).toInt() and 255; val g = mapped.get(i + 1).toInt() and 255; val b = mapped.get(i + 2).toInt() and 255
                        px[yy * n + xx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
                GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
                aiBusy = true
                val ts = System.nanoTime()
                val kA = inflightFrame
                ai.post { analyze(px, n, t, ts, o, kA) }
            }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            inflight = null
        }

        // 2b) novo pedido de imagem para a IA: recorte girado do rosto ou a imagem toda
        if (!aiBusy && inflight == null && landmarker != null) {
            val ct0 = cropT
            // o recorte da IA acompanha o rastreio (rosto já na posição de agora)
            val ct = ct0?.let { c0 -> val b = histT(cropFrame); floatArrayOf(c0[0] + trkT[0] - b[0], c0[1] + trkT[1] - b[1], c0[2], c0[3]) }
            val n = if (ct != null) cS else fS
            val t = ct ?: run {
                val cands = floatArrayOf(-deviceDeg.toFloat(), 0f, -90f, 90f, 180f)
                val ang = Math.toRadians(cands[searchIdx % cands.size].toDouble()).toFloat()
                floatArrayOf(workW / 2f, workH / 2f, max(workW, workH).toFloat(), ang)
            }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, if (ct != null) fboCrop else fboAna)
            GLES30.glViewport(0, 0, n, n)
            GLES30.glUseProgram(pCrop); bindOes(pCrop, 0)
            GLES30.glUniform2f(u(pCrop, "uC"), t[0], t[1])
            GLES30.glUniform1f(u(pCrop, "uS"), t[2])
            GLES30.glUniform2f(u(pCrop, "uRot"), kotlin.math.cos(t[3]), kotlin.math.sin(t[3]))
            GLES30.glUniform2f(u(pCrop, "uScr"), workW.toFloat(), workH.toFloat())
            drawQuad()
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, pbo[0])
            GLES30.glReadPixels(0, 0, n, n, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            inflight = t; inflightN = n; inflightFrame = fIdx
        }

        // 2c) Retrato: imagem pequena da cena inteira para a IA separar pessoa x fundo (a cada 4 quadros)
        frameNo++
        if (portrait > 0f && !personBusy && frameNo % 4 == 0 && segmenter != null) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboPF)
            GLES30.glViewport(0, 0, pfW, pfH)
            GLES30.glUseProgram(pCopy); bindOes(pCopy, 0); drawQuad()
            val bb = ByteBuffer.allocateDirect(pfW * pfH * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, pfW, pfH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, bb)
            val px = IntArray(pfW * pfH)
            for (yy in 0 until pfH) for (xx in 0 until pfW) {
                val i = ((pfH - 1 - yy) * pfW + xx) * 4
                px[yy * pfW + xx] = (0xFF shl 24) or ((bb.get(i).toInt() and 255) shl 16) or ((bb.get(i + 1).toInt() and 255) shl 8) or (bb.get(i + 2).toInt() and 255)
            }
            personBusy = true
            ai.post { segmentPerson(px) }
        }
        pendingPerson?.let { m ->
            pendingPerson = null
            val w = pendingPersonW; val h = m.size / max(1, w)
            val bb = ByteBuffer.allocateDirect(m.size).order(ByteOrder.nativeOrder())
            for (v in m) bb.put((((v - 0.5f) * 1.6f + 0.5f).coerceIn(0f, 1f) * 255f).toInt().toByte())
            bb.position(0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texPerson)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, w, h, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, bb)
            personOn = true
        }

        // 3) novos dados da IA -> máscaras da malha
        pending?.let { res ->
            pending = null
            maskFrame = pendingFrame; faceC = pendingFaceC
            fw = res.fw * pendingScale
            if (!uniInit) { uni.blendFrom(res.u, 1f); uniInit = true } else uni.blendFrom(res.u, 0.35f)
            val fb = ByteBuffer.allocateDirect(res.vbo.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(res.vbo).also { it.position(0) }
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, res.vbo.size * 4, fb)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboMask)
            GLES30.glDrawBuffers(3, intArrayOf(GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_COLOR_ATTACHMENT1, GLES30.GL_COLOR_ATTACHMENT2), 0)
            GLES30.glViewport(0, 0, qW, qH)
            GLES30.glClearColor(0f, 0f, 0f, 0f); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            GLES30.glUseProgram(pMesh)
            val s = LiveFaceModel.STRIDE * 4
            for (a in 0..3) GLES30.glEnableVertexAttribArray(a)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, s, 0)
            GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, s, 8)
            GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, s, 20)
            GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, s, 36)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, nIdx, GLES30.GL_UNSIGNED_SHORT, 0)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
            for (a in 1..3) GLES30.glDisableVertexAttribArray(a)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
            for (tx in texM) { GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tx); GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D) }
            meshReady = true
        }
        pendingSeg?.let { m ->
            pendingSeg = null
            val sw = pendingSegW; val sh = m.size / max(1, sw)
            val bb = ByteBuffer.allocateDirect(m.size).order(ByteOrder.nativeOrder())
            for (v in m) bb.put((v.coerceIn(0f, 1f) * 255f).toInt().toByte())
            bb.position(0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texSeg)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, sw, sh, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, bb)
            segT = pendingSegT; segOn = true; segFrame = pendingSegFrame
        }
        val faceNow = o.enabled && meshReady && SystemClock.uptimeMillis() - faceSeen < 400
        // em movimento muito rápido a máscara pode errar alguns px: suaviza o efeito um pouco
        val moveFade = 1f - 0.4f * ((speedFw - 0.04f) / 0.08f).coerceIn(0f, 1f)
        faceAlpha += ((if (faceNow) moveFade else 0f) - faceAlpha) * 0.3f

        // 4) filtro de pele bilateral separável (meia resolução)
        // mesma escala do filtro guiado da foto (raio ~1,6% do rosto, contraste ~0,45 sL)
        val sigmaS = max(1f, fw * 0.016f / 2f)
        val sigmaR = max(0.008f, 0.3f * uni.sL / 100f)
        for ((src, dst, dir) in listOf(Triple(texHalf, fboBilA, floatArrayOf(1f, 0f)), Triple(texBilA, fboBilB, floatArrayOf(0f, 1f)))) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, dst)
            GLES30.glViewport(0, 0, halfW, halfH)
            GLES30.glUseProgram(pBil)
            bindTex(pBil, "uSrc", src, 0)
            GLES30.glUniform2f(u(pBil, "uStep"), dir[0] * sigmaS / 3f / halfW, dir[1] * sigmaS / 3f / halfH)
            GLES30.glUniform1f(u(pBil, "uSigmaR"), sigmaR)
            drawQuad()
        }

        // 5) composição final -> tela
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, workW, workH)
        val p = pFinal
        GLES30.glUseProgram(p)
        bindOes(p, 0)
        bindTex(p, "uHalf", texHalf, 1); bindTex(p, "uBil", texBilB, 2)
        bindTex(p, "uM0", texM[0], 3); bindTex(p, "uM1", texM[1], 4); bindTex(p, "uM2", texM[2], 5)
        bindTex(p, "uSeg", texSeg, 6)
        bindTex(p, "uPerson", texPerson, 7)
        val pr = if (portrait > 0f && personOn) portrait else 0f
        GLES30.glUniform1f(u(p, "uPortrait"), pr)
        GLES30.glUniform1f(u(p, "uDepth"), portraitDepth)
        GLES30.glUniform1f(u(p, "uBlurLod"), max(1f, log2(max(2f, workW * 0.5f * 0.03f * (0.4f + pr)))))
        val halfFw = max(fw / 2f, 4f)
        GLES30.glUniform1f(u(p, "uLodMean"), max(0f, log2(halfFw * 0.024f)))
        GLES30.glUniform1f(u(p, "uLodWide"), max(0f, log2(halfFw * 0.06f)))
        GLES30.glUniform1f(u(p, "uLodMask"), max(0f, log2(max(fw / 4f, 4f) * 0.07f)))
        GLES30.glUniform2f(u(p, "uPx"), 1f / workW, 1f / workH)
        GLES30.glUniform1f(u(p, "uFace"), faceAlpha)
        GLES30.glUniform1f(u(p, "uSegOn"), if (segOn) 1f else 0f)
        val mb = histT(maskFrame); val sbT = histT(segFrame)
        GLES30.glUniform2f(u(p, "uMaskOff"), (trkT[0] - mb[0]) / workW, -(trkT[1] - mb[1]) / workH)
        GLES30.glUniform4f(u(p, "uSegT"), segT[0] + trkT[0] - sbT[0], segT[1] + trkT[1] - sbT[1], segT[2], 0f)
        GLES30.glUniform2f(u(p, "uSegRot"), kotlin.math.cos(segT[3]), kotlin.math.sin(segT[3]))
        GLES30.glUniform4f(u(p, "uSkinStats"), uni.mL, uni.sL, uni.muA, uni.muB)
        GLES30.glUniform1f(u(p, "uSat"), uni.sat)
        GLES30.glUniform3f(u(p, "uLipC"), uni.lipL, uni.lipA, uni.lipB)
        GLES30.glUniform1f(u(p, "uLightOn"), if (uni.lightOn && o.relight > 0f) 1f else 0f)
        GLES30.glUniform1f(u(p, "uLa"), uni.la)
        GLES30.glUniform3f(u(p, "uLb"), uni.lb[0], uni.lb[1], uni.lb[2])
        GLES30.glUniform2f(u(p, "uLam"), uni.lam, uni.meanRatio)
        GLES30.glUniform2f(u(p, "uP"), uni.p85, uni.p99)
        GLES30.glUniform4f(u(p, "uSkinOpt"), o.smooth, o.spots, o.texture, o.even)
        GLES30.glUniform4f(u(p, "uSkinOpt2"), o.underEye, o.shine, o.glow, 0f)
        val lipT = if (o.lipColor == BeautyOptions.FROM_PHOTO && o.custom?.lip != null) o.custom.lip
            else BeautyOptions.colorOf(o.lipColor, BeautyOptions.LIP_COLORS)
        GLES30.glUniform3f(u(p, "uLipT"), lipT.l, lipT.a, lipT.b)
        GLES30.glUniform2f(u(p, "uLipOpt"), o.lip, o.gloss)
        val delta = BeautyOptions.BLUSH_DELTAS[o.blushColor] ?: if (o.blushColor == BeautyOptions.FROM_PHOTO) o.custom?.blush else null
        val bt = BeautyOptions.colorOf(o.blushColor, BeautyOptions.BLUSH_COLORS)
        GLES30.glUniform3f(u(p, "uBlushT"), bt.l, bt.a, bt.b)
        GLES30.glUniform3f(u(p, "uBlushD"), delta?.l ?: 0f, delta?.a ?: 0f, delta?.b ?: 0f)
        GLES30.glUniform3f(u(p, "uBlushOpt"), o.blush, if (delta != null) 1f else 0f, if (o.blushStyle == BeautyOptions.CLASSIC) 1f else 0f)
        val ht = BeautyOptions.colorOf(o.highlightColor, BeautyOptions.HIGHLIGHT_COLORS)
        GLES30.glUniform4f(u(p, "uHl"), ht.l, ht.a, ht.b, o.highlight)
        val sh = if (o.shadowColor == BeautyOptions.FROM_PHOTO && o.custom?.shadow != null) o.custom.shadow
            else BeautyOptions.colorOf(o.shadowColor, BeautyOptions.SHADOW_COLORS)
        GLES30.glUniform4f(u(p, "uShadow"), sh.l, sh.a, sh.b, o.shadow)
        GLES30.glUniform1f(u(p, "uLidL"), uni.lidL)
        drawQuad()
        EGL14.eglSwapBuffers(display, screen)
    }

    // ------------------------------------------------------------------ IA (outra thread)

    @Volatile private var pendingScale = 1f
    @Volatile private var pendingSegW = 1

    private fun segmentPerson(px: IntArray) {
        try {
            val sg = segmenter ?: return
            val bmp = Bitmap.createBitmap(px, pfW, pfH, Bitmap.Config.ARGB_8888)
            val masks = sg.segment(BitmapImageBuilder(bmp).build()).confidenceMasks().orElse(null)
            bmp.recycle()
            if (masks != null && masks.isNotEmpty()) {
                val b = ByteBufferExtractor.extract(masks[0]).order(ByteOrder.nativeOrder()).asFloatBuffer()
                val bg = FloatArray(b.remaining()).also { b.get(it) }
                pendingPersonW = masks[0].width
                pendingPerson = FloatArray(bg.size) { 1f - bg[it] }
            }
        } catch (e: Throwable) { Log.w(TAG, "retrato", e) } finally { personBusy = false }
    }

    /** [t]: recorte analisado [cx, cy, lado, ângulo] em pixels do preview; a imagem é [n]×[n]. */
    private fun analyze(px: IntArray, n0: Int, t: FloatArray, ts: Long, o: BeautyOptions, kA: Long = 0L) {
        try {
            val lm = landmarker ?: return
            val w = n0; val h = n0
            val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            val mp = BitmapImageBuilder(bmp).build()
            val face = lm.detect(mp).faceLandmarks().firstOrNull()
            val n = LiveFaceModel.NV
            val c = kotlin.math.cos(t[3]); val sn = kotlin.math.sin(t[3]); val S = t[2]
            if (face != null && face.size >= n) {
                lost = 0
                // recorte (girado) -> pixels do preview -> filtro One Euro
                val raw = FloatArray(n * 3)
                for (i in 0 until n) {
                    val ax = (face[i].x() - 0.5f) * S; val ay = (face[i].y() - 0.5f) * S
                    raw[i * 3] = t[0] + c * ax - sn * ay
                    raw[i * 3 + 1] = t[1] + sn * ax + c * ay
                    raw[i * 3 + 2] = face[i].z() * S
                }
                val f = euro.filter(raw, ts)
                // próximo recorte: girado pela linha dos olhos, 1,7× o rosto medido nesse eixo
                val th = kotlin.math.atan2(f[263 * 3 + 1] - f[33 * 3 + 1], f[263 * 3] - f[33 * 3])
                val c2 = kotlin.math.cos(th); val s2 = kotlin.math.sin(th)
                var mnu = Float.MAX_VALUE; var mxu = -Float.MAX_VALUE; var mnv = Float.MAX_VALUE; var mxv = -Float.MAX_VALUE
                for (i in 0 until n) {
                    val uu = c2 * f[i * 3] + s2 * f[i * 3 + 1]; val vv = -s2 * f[i * 3] + c2 * f[i * 3 + 1]
                    mnu = min(mnu, uu); mxu = max(mxu, uu); mnv = min(mnv, vv); mxv = max(mxv, vv)
                }
                val side = max(max(mxu - mnu, mxv - mnv) * 1.7f, 64f)
                val cu = (mnu + mxu) / 2f; val cv = (mnv + mxv) / 2f
                cropT = floatArrayOf(c2 * cu - s2 * cv, s2 * cu + c2 * cv, side, th)
                cropFrame = kA
                // coordenadas no recorte atual (rosto em pé) para medir cor e montar os pesos
                val xs = FloatArray(n); val ys = FloatArray(n); val zs = FloatArray(n)
                for (i in 0 until n) {
                    val dx = f[i * 3] - t[0]; val dy = f[i * 3 + 1] - t[1]
                    xs[i] = ((c * dx + sn * dy) / S + 0.5f) * w
                    ys[i] = ((-sn * dx + c * dy) / S + 0.5f) * h
                    zs[i] = f[i * 3 + 2] / S * w
                }
                val L = FloatArray(px.size); val A = FloatArray(px.size); val B = FloatArray(px.size)
                BeautyEngine.toLab(px, L, A, B)
                LiveFaceModel.compute(xs, ys, zs, w, h, L, A, B, o, tris)?.let { r ->
                    for (i in 0 until n) {   // posições da malha na tela inteira
                        val k = i * LiveFaceModel.STRIDE
                        r.vbo[k] = f[i * 3] / workW * 2f - 1f
                        r.vbo[k + 1] = 1f - f[i * 3 + 1] / workH * 2f
                    }
                    pendingScale = S / w
                    var mx = 0f; var my = 0f
                    for (i in 0 until n) { mx += f[i * 3]; my += f[i * 3 + 1] }
                    pendingFaceC = floatArrayOf(mx / n, my / n)
                    pendingFrame = kA
                    pending = r
                    faceSeen = SystemClock.uptimeMillis()
                }
            } else {
                if (cropT == null) searchIdx++                       // tenta a próxima posição do celular
                if (++lost >= 2) { cropT = null; euro.reset() }      // perdeu o rosto: procura na imagem toda
            }
            // segmentação pele/cabelo: a cada 3 análises
            if (aiCount++ % 3 == 0) segmenter?.let { sg ->
                val r = sg.segment(mp)
                val masks = r.confidenceMasks().orElse(null)
                if (masks != null && masks.size >= 4) {
                    fun read(i: Int): FloatArray {
                        val b = ByteBufferExtractor.extract(masks[i]).order(ByteOrder.nativeOrder()).asFloatBuffer()
                        return FloatArray(b.remaining()).also { b.get(it) }
                    }
                    val fm = read(3); val b2 = read(2)
                    pendingSegW = masks[3].width
                    pendingSegT = t.copyOf()
                    pendingSegFrame = kA
                    pendingSeg = FloatArray(fm.size) { fm[it] + b2[it] }
                }
            }
            bmp.recycle()
        } catch (e: Throwable) {
            Log.w(TAG, "análise", e)
        } finally {
            aiBusy = false
        }
    }

    private var lastAiNs = 0L

    companion object {
        const val TAG = "AuroraLive"

        private const val VS = """#version 300 es
in vec2 aPos;
out vec2 vUv;
void main() { vUv = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }
"""

        private const val FS_COPY = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uOes;
uniform mat4 uTex;
in vec2 vUv;
out vec4 o;
void main() { o = vec4(texture(uOes, (uTex * vec4(vUv, 0.0, 1.0)).xy).rgb, 1.0); }
"""

        private const val FS_CROP = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES uOes;
uniform mat4 uTex;
uniform vec2 uC;
uniform float uS;
uniform vec2 uRot;
uniform vec2 uScr;
in vec2 vUv;
out vec4 o;
void main() {
    vec2 a = vec2(vUv.x - 0.5, 0.5 - vUv.y) * uS;
    vec2 p = uC + vec2(uRot.x * a.x - uRot.y * a.y, uRot.y * a.x + uRot.x * a.y);
    vec2 s = vec2(p.x / uScr.x, 1.0 - p.y / uScr.y);
    float inside = step(0.0, s.x) * step(s.x, 1.0) * step(0.0, s.y) * step(s.y, 1.0);
    o = vec4(texture(uOes, (uTex * vec4(s, 0.0, 1.0)).xy).rgb * inside, 1.0);
}
"""

        /** Bilateral separável: média ponderada pela distância e pela diferença de brilho (preserva bordas). */
        private const val FS_BIL = """#version 300 es
precision highp float;
uniform sampler2D uSrc;
uniform vec2 uStep;
uniform float uSigmaR;
in vec2 vUv;
out vec4 o;
void main() {
    vec3 c = textureLod(uSrc, vUv, 0.0).rgb;
    float lc = dot(c, vec3(0.299, 0.587, 0.114));
    vec3 acc = vec3(0.0); float ws = 0.0;
    for (int i = -6; i <= 6; i++) {
        vec3 s = textureLod(uSrc, vUv + uStep * float(i), 0.0).rgb;
        float d = dot(s, vec3(0.299, 0.587, 0.114)) - lc;
        float w = exp(-float(i * i) / 18.0) * exp(-(d * d) / (2.0 * uSigmaR * uSigmaR));
        acc += s * w; ws += w;
    }
    o = vec4(acc / ws, 1.0);
}
"""

        private const val VS_MESH = """#version 300 es
in vec2 aPos;
in vec3 aN;
in vec4 aW0;
in vec4 aW1;
out vec3 vN;
out vec4 vW0;
out vec4 vW1;
void main() { vN = aN; vW0 = aW0; vW1 = aW1; gl_Position = vec4(aPos, 0.0, 1.0); }
"""

        private const val FS_MESH = """#version 300 es
precision mediump float;
in vec3 vN;
in vec4 vW0;
in vec4 vW1;
layout(location = 0) out vec4 o0;
layout(location = 1) out vec4 o1;
layout(location = 2) out vec4 o2;
void main() {
    o0 = clamp(vW0, 0.0, 1.0);
    o1 = vec4(normalize(vN) * 0.5 + 0.5, 1.0);
    o2 = clamp(vW1, 0.0, 1.0);
}
"""

        /** Composição final em Lab — as mesmas fórmulas do BeautyEngine (versão por pixel). */
        private const val FS_FINAL = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uOes;
uniform mat4 uTex;
uniform sampler2D uHalf;
uniform sampler2D uBil;
uniform sampler2D uM0;
uniform sampler2D uM1;
uniform sampler2D uM2;
uniform vec2 uMaskOff;
uniform sampler2D uSeg;
uniform float uLodMean;
uniform float uLodWide;
uniform float uLodMask;
uniform vec2 uPx;
uniform float uFace;
uniform float uSegOn;
uniform vec4 uSegT;
uniform vec2 uSegRot;
uniform vec4 uSkinStats;
uniform float uSat;
uniform vec3 uLipC;
uniform float uLightOn;
uniform float uLa;
uniform vec3 uLb;
uniform vec2 uLam;
uniform vec2 uP;
uniform vec4 uSkinOpt;
uniform vec4 uSkinOpt2;
uniform vec3 uLipT;
uniform vec2 uLipOpt;
uniform vec3 uBlushT;
uniform vec3 uBlushD;
uniform vec3 uBlushOpt;
uniform vec4 uHl;
uniform vec4 uShadow;
uniform float uLidL;
uniform sampler2D uPerson;
uniform float uPortrait;
uniform float uBlurLod;
uniform float uDepth;
in vec2 vUv;
out vec4 o;

// Retrato: fundo desfocado (mipmaps da imagem em meia resolução), pessoa nítida
vec3 portraitMix(vec3 col) {
    if (uPortrait <= 0.0) return col;
    vec2 pu = vec2(vUv.x, 1.0 - vUv.y);
    float pm = texture(uPerson, pu).r;
    // pseudo-profundidade: quanto de pessoa há por perto (anel de 8 amostras)
    float near = 0.0;
    for (int k = 0; k < 8; k++) {
        float a = float(k) * 0.785398;
        near += texture(uPerson, pu + vec2(cos(a), sin(a)) * 0.11).r;
    }
    near = clamp(near / 8.0 * 2.2, 0.0, 1.0);
    float lod = max(0.5, uBlurLod - uDepth * 2.2 * near);
    vec3 bg = textureLod(uHalf, vUv, lod).rgb * 0.5
            + textureLod(uHalf, vUv, lod + 0.7).rgb * 0.5;
    return mix(bg, col, pm);
}

vec3 toLin(vec3 c) { return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c)); }
vec3 toSrgb(vec3 v) { v = clamp(v, 0.0, 1.0); return mix(v * 12.92, 1.055 * pow(v, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), v)); }
float fL(float t) { return t > 0.008856 ? pow(t, 1.0 / 3.0) : 7.787 * t + 16.0 / 116.0; }
float fI(float t) { float t3 = t * t * t; return t3 > 0.008856 ? t3 : (t - 16.0 / 116.0) / 7.787; }
vec3 lab(vec3 c) {
    vec3 l = toLin(c);
    float x = dot(l, vec3(0.412453, 0.357580, 0.180423)) / 0.950456;
    float y = dot(l, vec3(0.212671, 0.715160, 0.072169));
    float z = dot(l, vec3(0.019334, 0.119193, 0.950227)) / 1.088754;
    float fx = fL(x); float fy = fL(y); float fz = fL(z);
    return vec3(116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz));
}
vec3 rgb(vec3 c) {
    float fy = (clamp(c.x, 0.0, 100.0) + 16.0) / 116.0;
    float fx = fy + c.y / 500.0; float fz = fy - c.z / 200.0;
    float x = fI(fx) * 0.950456; float y = fI(fy); float z = fI(fz) * 1.088754;
    vec3 l = vec3(3.240479 * x - 1.537150 * y - 0.498535 * z,
                  -0.969256 * x + 1.875992 * y + 0.041556 * z,
                  0.055648 * x - 0.204043 * y + 1.057311 * z);
    return toSrgb(l);
}
vec3 cam(vec2 uv) { return texture(uOes, (uTex * vec4(uv, 0.0, 1.0)).xy).rgb; }

void main() {
    vec3 c = cam(vUv);
    if (uFace < 0.01) { o = vec4(portraitMix(c), 1.0); return; }
    float mL = uSkinStats.x; float sL = uSkinStats.y; float muA = uSkinStats.z; float muB = uSkinStats.w;
    vec2 mUv = vUv - uMaskOff;   // máscaras seguem o rosto quadro a quadro
    vec4 m0 = textureLod(uM0, mUv, uLodMask);
    vec4 m1 = textureLod(uM1, mUv, uLodMask);
    vec4 m2 = textureLod(uM2, mUv, uLodMask);
    float cov = m1.a;
    // aberturas (olhos, boca aberta): buracos na malha. Dentro do rosto, a cobertura sem esfumar
    // zera os efeitos ali; na borda de fora do rosto a transição continua suave.
    float covSharp = textureLod(uM1, mUv, 0.0).a;
    // batom e sombra precisam de borda nítida (seguem o contorno do lábio/pálpebra)
    vec4 m0s = textureLod(uM0, mUv, 0.0);
    vec4 m2s = textureLod(uM2, mUv, 0.0);
    float hole = mix(1.0, smoothstep(0.35, 0.75, covSharp), smoothstep(0.55, 0.8, cov));
    vec3 lb = lab(c);
    float L = lb.x; float A = lb.y; float B = lb.z;
    vec2 dp = vec2(vUv.x, 1.0 - vUv.y) / uPx - uSegT.xy;
    vec2 su = vec2(uSegRot.x * dp.x + uSegRot.y * dp.y, -uSegRot.y * dp.x + uSegRot.x * dp.y) / uSegT.z + 0.5;
    float inS = step(0.0, su.x) * step(su.x, 1.0) * step(0.0, su.y) * step(su.y, 1.0);
    float seg = uSegOn > 0.5 ? clamp(texture(uSeg, su).r * 1.25, 0.0, 1.0) * inS : 1.0;
    vec3 meanLab = lab(textureLod(uHalf, vUv, uLodMean).rgb);
    vec3 wideLab = lab(textureLod(uHalf, vUv, uLodWide).rgb);

    // pelos: escuro e quase sem cor (a pele na sombra continua colorida)
    float sat = length(meanLab.yz) / (meanLab.x + 5.0);
    float hairness = clamp((0.8 * uSat - sat) / (0.35 * uSat), 0.0, 1.0);
    float very = clamp((mL - 4.0 * sL - meanLab.x) / (1.2 * sL), 0.0, 1.0);
    float mod2 = clamp((mL - 1.5 * sL - meanLab.x) / sL, 0.0, 1.0);
    float dark = max(very * hairness, m2.b * mod2);
    float skin = clamp(m0.r / max(cov, 0.3), 0.0, 1.0) * clamp(cov * 1.5, 0.0, 1.0) * seg * (1.0 - dark) * uFace * hole;

    // suavização com textura: base bilateral + poros de volta
    vec3 bl = lab(texture(uBil, vUv).rgb);
    vec3 nb = cam(vUv + vec2(uPx.x, 0.0)) + cam(vUv - vec2(uPx.x, 0.0)) + cam(vUv + vec2(0.0, uPx.y)) + cam(vUv - vec2(0.0, uPx.y));
    float fine = L - lab((c * 4.0 + nb) / 8.0).x;
    float oL = L + skin * uSkinOpt.x * (bl.x + fine * uSkinOpt.z - L);
    float ev = uSkinOpt.w * uSkinOpt.x * skin;
    float oA = A + ev * (wideLab.y - A);
    float oB = B + ev * (wideLab.z - B);

    // manchas: só o ponto mais escuro que a vizinhança sobe até a média (poros voltam)
    float d = meanLab.x - L;
    float spot = clamp((d - 0.15 * sL) / (0.4 * sL), 0.0, 1.0) * (1.0 - m2.b);
    float tgt = clamp(meanLab.x + clamp(fine, -0.2 * sL, 0.35 * sL) * uSkinOpt.z, oL, oL + 2.0 * sL);
    float kk = clamp(spot * skin * uSkinOpt.y * 1.2, 0.0, 1.0);
    oL += kk * (tgt - oL); oA += kk * (wideLab.y - oA); oB += kk * (wideLab.z - oB);

    // olheiras
    float ue = clamp(m2.r / max(cov, 0.3), 0.0, 1.0) * (1.0 - dark) * uSkinOpt2.x * uFace * hole;
    float lift = max(max(0.0, mL - meanLab.x), clamp(wideLab.x - meanLab.x, 0.0, 2.0 * sL));
    oL += ue * lift * 0.85; oA += ue * (muA - oA) * 0.5; oB += ue * (muB - oB) * 0.5;

    // luz automática (IA): atenua a parte direcional da luz, mantém volume e brilho médio
    vec3 nrm = normalize((m1.rgb / max(cov, 1e-3)) * 2.0 - 1.0);
    if (uLightOn > 0.5) {
        float S = uLa + dot(uLb, nrm);
        float T = uLa + uLam.x * (S - uLa);
        float r = clamp(T / max(S, uLa * 0.15), 0.8, 2.2) / uLam.y;
        float fac = 1.0 + skin * clamp(cov * 1.2, 0.0, 1.0) * (r - 1.0);
        float t0 = (clamp(oL, 0.0, 100.0) + 16.0) / 116.0;
        float yv = clamp(t0 * t0 * t0 * fac, 0.0, 1.0);
        oL = 116.0 * pow(yv, 1.0 / 3.0) - 16.0;
    }

    // oleosidade
    float spc = clamp((oL - uP.x) / max(uP.y - uP.x, 1.0), 0.0, 1.0);
    oL -= skin * uSkinOpt2.y * spc * (oL - uP.x) * 0.7;

    // onde a luz bate e para onde volta
    vec3 ld = uLightOn > 0.5 ? normalize(uLb) : vec3(0.0, 0.0, -1.0);
    vec3 h = normalize(ld + vec3(0.0, 0.0, -1.0));
    float cv = clamp(cov, 0.0, 1.0);
    float ndl = clamp(dot(nrm, ld), 0.0, 1.0) * cv;
    float spec = pow(clamp(dot(nrm, h), 0.0, 1.0), 12.0) * cv;
    float facing = clamp(-nrm.z, 0.0, 1.0) * cv;

    // glow
    if (uSkinOpt2.z > 0.0) {
        float where = 0.5 * facing + 0.5 * clamp(spec * 1.5, 0.0, 1.0);
        float gm = clamp(m2.g / max(cov, 0.3), 0.0, 1.0) * skin * (0.3 + 0.7 * where);
        oL += uSkinOpt2.z * gm * max(0.0, oL - meanLab.x + 0.25 * sL) * 0.9;
    }

    // sombra: cor sobre a pálpebra, mais forte perto dos cílios
    if (uShadow.w > 0.0) {
        float shw = clamp(m2s.a / max(covSharp, 0.5), 0.0, 1.0) * smoothstep(0.3, 0.7, covSharp);
        float k = clamp(shw * uShadow.w * 1.3, 0.0, 0.9) * (1.0 - dark * 0.7) * uFace * hole;
        oA += k * (uShadow.y - oA) * 0.8;
        oB += k * (uShadow.z - oB) * 0.8;
        oL += k * (uShadow.x - uLidL) * 0.8;
    }

    // lip tint + brilho labial
    if (uLipOpt.x > 0.0) {
        float lw = clamp(m0s.g / max(covSharp, 0.5), 0.0, 1.0) * smoothstep(0.3, 0.7, covSharp) * uFace;
        float k = clamp(lw * uLipOpt.x * 1.15, 0.0, 0.95);
        // tint de verdade: colore e pode escurecer, quase não clareia; multiplica (mantém textura)
        oA += k * (uLipT.y - uLipC.y) * 0.85;
        oB += k * (uLipT.z - uLipC.z) * 0.7;
        float rel = (uLipT.x - uLipC.x) / max(uLipC.x, 1.0);
        rel = clamp(rel > 0.0 ? rel * 0.15 : rel * 0.7, -0.5, 0.06);
        oL *= 1.0 + k * rel;
        if (uLipOpt.y > 0.0) oL += uLipOpt.y * lw * max(0.0, oL - meanLab.x) * 1.6;
    }

    // blush / rubor / sunburn
    if (uBlushOpt.x > 0.0) {
        float lit = clamp((meanLab.x - (mL - 2.0 * sL)) / (1.5 * sL), 0.25, 1.0);
        // máscara bem mais esfumada (mipmap mais alto): sem "bolachas" redondas
        float bw = clamp(textureLod(uM0, mUv, uLodMask + 1.0).b / max(textureLod(uM1, mUv, uLodMask + 1.0).a, 0.3), 0.0, 1.0);
        float base = uBlushOpt.z > 0.5 ? bw * skin : bw * seg * (1.0 - dark) * uFace * hole;
        float k = clamp(base * uBlushOpt.x * 1.1, 0.0, 0.45) * lit;
        if (uBlushOpt.y > 0.5) { oA += k * uBlushD.y / 0.7 * 0.8; oB += k * uBlushD.z / 0.7 * 0.4; oL *= 1.0 + k * min(0.0, uBlushD.x) / 70.0; }
        else { oA += k * (uBlushT.y - muA) * 0.6; oB += k * (uBlushT.z - muB) * 0.25; oL *= 1.0 - k * 0.04; }
    }

    // iluminador: onde a luz bate (n·l) e onde reflete para a câmera
    if (uHl.w > 0.0) {
        float sheen = uLightOn > 0.5 ? clamp(0.3 + 0.7 * (0.55 * ndl + 0.45 * clamp(spec * 1.5, 0.0, 1.0)), 0.0, 1.0)
                                     : clamp(0.3 + 0.7 * facing, 0.0, 1.0);
        float hw = clamp(m0.a / max(cov, 0.3), 0.0, 1.0);
        float k = clamp(hw * skin * uHl.w * sheen * 1.6, 0.0, 0.95);
        oL += k * clamp(oL, 0.0, 100.0) * 0.28 * (uHl.x / 88.0);
        oB += k * (uHl.z - oB) * 0.35;
        oA += k * (uHl.y - oA) * 0.2;
    }

    o = vec4(portraitMix(rgb(vec3(oL, oA, oB))), 1.0);
}
"""
    }
}
