package com.aurora.cam.video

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
import android.util.Log
import android.view.Surface
import kotlinx.coroutines.CompletableDeferred
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Ajustes do processamento de vídeo (lidos a cada quadro). */
class VideoParams {
    @Volatile var exposureGain = 1f      // desfaz a subexposição do "HDR de vídeo"
    @Volatile var shadowLift = 0.3f
    @Volatile var maxLocalGain = 3f
    @Volatile var sharpen = 0.4f
    @Volatile var saturation = 1.08f
    @Volatile var contrast = 1.04f
    @Volatile var denoise = 0.65f        // peso do histórico na redução de ruído temporal
    @Volatile var eis = true             // estabilizador digital
    @Volatile var iso = 400
    /** Estabilizador por giroscópio (null = só pela imagem). */
    @Volatile var gyro: GyroStab? = null
    @Volatile var rsSkewNs = 0L
    @Volatile var superSteady = false
    @Volatile var horizonLock = false
}

/**
 * Pipeline de vídeo na GPU (OpenGL ES 3), por quadro:
 *  L) miniatura de luminância -> CPU: movimento (estabilizador + alinhamento) e mapa de tons;
 *  D) redução de ruído temporal: mistura com o quadro anterior ALINHADO, rejeitando o que se
 *     moveu (mesma ideia anti-fantasma da fusão da foto);
 *  F) acabamento da foto: HDR local, "ombro" nas altas luzes, cor, contraste, nitidez com
 *     limiar e recorte estabilizado. Desenhado no preview e, gravando, no codificador.
 */
class VideoPipeline(
    private val previewTexture: SurfaceTexture,
    inW: Int, inH: Int,
    private val params: VideoParams,
) {
    // tamanho de trabalho "em pé" (retrato), igual ao que aparece no preview
    private val workW = min(inW, inH)
    private val workH = max(inW, inH)
    private val camW = max(inW, inH)
    private val camH = min(inW, inH)
    // miniatura para movimento/tons: 180 px de largura (precisão ~0,1% da largura)
    private val lw = 180
    private val lh = ((180f * workH / workW).roundToInt() / 4) * 4

    private val thread = HandlerThread("gl-video").apply { start() }
    private val handler = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var previewSurf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encSurf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encW = 0
    private var encH = 0
    private var encRotate = false
    private var prevW = 1080
    private var prevH = 1920

    private var oesTex = 0
    private var inputST: SurfaceTexture? = null
    var inputSurface: Surface? = null
        private set

    private var progLum = 0
    private var progDen = 0
    private var progFin = 0
    private var lumTex = 0
    private var lumFbo = 0
    private val denTex = IntArray(2)
    private val denFbo = IntArray(2)
    private var toneTex = 0
    private var cur = 0
    private var historyValid = false

    private val texM = FloatArray(16)
    private lateinit var quad: FloatBuffer
    private val readBuf by lazy { ByteBuffer.allocateDirect(lw * lh * 4).order(ByteOrder.nativeOrder()) }
    private var lum = ByteArray(0)
    private var prevLum: ByteArray? = null
    private var toneBytes = ByteArray(0)
    private val toneBuf by lazy { ByteBuffer.allocateDirect(lw * lh).order(ByteOrder.nativeOrder()) }
    private val margin get() = if (params.superSteady) 0.12f else 0.07f
    private val eisSmoother = EisSmoother(0.06f, 0.07f * lw, 0.07f * lh)
    private val halfW = 88
    private var prevL: ByteArray? = null
    private var prevR: ByteArray? = null
    private var warpRot = 0f
    private var warpRS = floatArrayOf(0f, 0f)
    /** Giro máximo corrigível (rad): ~2,5° normal, ~8° com horizonte travado. */
    private val maxRot get() = if (params.horizonLock) 0.14f else if (params.superSteady) 0.06f else 0.044f
    private fun half(src: ByteArray, x0: Int) = ByteArray(halfW * lh).also { o -> for (y in 0 until lh) System.arraycopy(src, y * lw + x0, o, y * halfW, halfW) }
    @Volatile private var released = false
    var onError: ((String) -> Unit)? = null

    /** Inicializa a GPU; devolve a Surface onde a câmera deve entregar os quadros. */
    fun start(): CompletableDeferred<Surface> {
        val d = CompletableDeferred<Surface>()
        handler.post {
            try {
                initEgl()
                initGl()
                d.complete(inputSurface!!)
            } catch (e: Throwable) {
                Log.e(TAG, "init", e)
                d.completeExceptionally(e)
            }
        }
        return d
    }

    // ------------------------------------------------------------------ EGL

    private fun initEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1)) { "eglInitialize" }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL_RECORDABLE_ANDROID, 1,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, n, 0) && n[0] > 0) { "eglChooseConfig" }
        config = configs[0]
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
        prevH = (prevW.toFloat() * workH / workW).roundToInt()
        previewTexture.setDefaultBufferSize(prevW, prevH)
        previewSurf = EGL14.eglCreateWindowSurface(display, config, previewTexture, intArrayOf(EGL14.EGL_NONE), 0)
        check(previewSurf != EGL14.EGL_NO_SURFACE) { "preview surface" }
        check(EGL14.eglMakeCurrent(display, previewSurf, previewSurf, context)) { "makeCurrent" }
    }

    /** Liga/desliga a saída para o codificador. Bloqueia até a GPU aplicar. */
    fun setEncoder(surface: Surface?, width: Int, height: Int, rotate: Boolean) {
        val latch = CountDownLatch(1)
        handler.post {
            try {
                if (encSurf != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglMakeCurrent(display, previewSurf, previewSurf, context)
                    EGL14.eglDestroySurface(display, encSurf)
                    encSurf = EGL14.EGL_NO_SURFACE
                }
                if (surface != null) {
                    encSurf = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
                    encW = width; encH = height; encRotate = rotate
                }
            } catch (e: Throwable) { Log.e(TAG, "encoder", e) }
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
    }

    val encoderAttached get() = encSurf != EGL14.EGL_NO_SURFACE

    fun release() {
        if (released) return
        released = true
        val latch = CountDownLatch(1)
        handler.post {
            try {
                inputST?.setOnFrameAvailableListener(null)
                inputSurface?.release()
                inputST?.release()
                if (display != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (encSurf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, encSurf)
                    if (previewSurf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, previewSurf)
                    if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                    EGL14.eglReleaseThread()
                }
            } catch (e: Throwable) { Log.w(TAG, "release", e) }
            latch.countDown()
        }
        latch.await(2, TimeUnit.SECONDS)
        thread.quitSafely()
    }

    // ------------------------------------------------------------------ GL

    private fun initGl() {
        quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).also { it.position(0) }

        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        oesTex = t[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val st = SurfaceTexture(oesTex)
        st.setDefaultBufferSize(camW, camH)
        st.setOnFrameAvailableListener({ onFrame() }, handler)
        inputST = st
        inputSurface = Surface(st)

        progLum = program(VS, FS_LUM)
        progDen = program(VS, FS_DEN)
        progFin = program(VS, FS_FIN)

        lumTex = texture(lw, lh, GLES30.GL_RGBA8, GLES30.GL_RGBA, GLES30.GL_NEAREST)
        lumFbo = fbo(lumTex)
        for (i in 0..1) {
            denTex[i] = texture(workW, workH, GLES30.GL_RGBA8, GLES30.GL_RGBA, GLES30.GL_LINEAR)
            denFbo[i] = fbo(denTex[i])
        }
        toneTex = texture(lw, lh, GLES30.GL_R8, GLES30.GL_RED, GLES30.GL_LINEAR)
        lum = ByteArray(lw * lh)
        toneBytes = ByteArray(lw * lh)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
    }

    private fun texture(w: Int, h: Int, internal: Int, format: Int, filter: Int): Int {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, internal, w, h, 0, format, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return t[0]
    }

    private fun fbo(tex: Int): Int {
        val f = IntArray(1)
        GLES30.glGenFramebuffers(1, f, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "FBO incompleto" }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return f[0]
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("shader: " + GLES30.glGetShaderInfoLog(s))
        return s
    }

    private fun program(vs: String, fs: String): Int {
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, shader(GLES30.GL_VERTEX_SHADER, vs))
        GLES30.glAttachShader(p, shader(GLES30.GL_FRAGMENT_SHADER, fs))
        GLES30.glBindAttribLocation(p, 0, "aPos")
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("link: " + GLES30.glGetProgramInfoLog(p))
        return p
    }

    private fun drawQuad() {
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun u(p: Int, name: String) = GLES30.glGetUniformLocation(p, name)

    // ------------------------------------------------------------------ por quadro

    private fun onFrame() {
        if (released) return
        try { process() } catch (e: Throwable) {
            Log.e(TAG, "frame", e)
            onError?.invoke(e.message ?: "erro na GPU")
        }
    }

    private fun process() {
        val st = inputST ?: return
        EGL14.eglMakeCurrent(display, previewSurf, previewSurf, context)
        st.updateTexImage()
        st.getTransformMatrix(texM)

        // ---- L: miniatura de luminância
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, lumFbo)
        GLES30.glViewport(0, 0, lw, lh)
        GLES30.glUseProgram(progLum)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES30.glUniform1i(u(progLum, "uOes"), 0)
        GLES30.glUniformMatrix4fv(u(progLum, "uTex"), 1, false, texM, 0)
        GLES30.glUniform2f(u(progLum, "uStep"), 1f / lw / 4f, 1f / lh / 4f)
        drawQuad()
        readBuf.position(0)
        GLES30.glReadPixels(0, 0, lw, lh, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, readBuf)
        for (i in 0 until lw * lh) lum[i] = readBuf.get(i * 4)

        // ---- CPU: movimento, estabilizador, mapa de tons
        val pl = prevLum
        var d = floatArrayOf(0f, 0f)
        var valid = historyValid
        if (pl != null) {
            d = VideoMotion.estimate(pl, lum, lw, lh)
            if (abs(d[0]) > 13f || abs(d[1]) > 13f) valid = false   // corte de cena / movimento enorme
        } else valid = false
        // ---- estabilizador: giroscópio (auto-calibrado pela imagem) ou, enquanto calibra, só pela imagem
        val curL = half(lum, 0); val curR = half(lum, lw - halfW)
        val dL = if (pl != null && valid) prevL?.let { VideoMotion.estimate(it, curL, halfW, lh) } else null
        val dR = if (pl != null && valid) prevR?.let { VideoMotion.estimate(it, curR, halfW, lh) } else null
        prevL = curL; prevR = curR
        val g = params.gyro
        val w = if (params.eis && g != null) g.frame(st.timestamp, params.rsSkewNs, if (pl != null && valid) d else null, dL, dR,
            (lw - halfW).toFloat(), margin * lw, maxRot, params.horizonLock) else null
        val corr: FloatArray
        if (w != null) {
            corr = floatArrayOf(w.sx.coerceIn(-margin * lw, margin * lw), w.sy.coerceIn(-margin * lh, margin * lh))
            warpRot = w.rot; warpRS = floatArrayOf(w.rsx, w.rsy)
            eisSmoother.reset()
        } else {
            corr = if (params.eis) eisSmoother.update(d[0], d[1]) else { eisSmoother.reset(); floatArrayOf(0f, 0f) }
            warpRot = 0f; warpRS = floatArrayOf(0f, 0f)
        }
        VideoMotion.toneMap(lum, lw, lh, toneBytes)
        toneBuf.position(0); toneBuf.put(toneBytes); toneBuf.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, toneTex)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, lw, lh, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, toneBuf)
        prevLum = lum.copyOf()

        // ---- D: redução de ruído temporal com o quadro anterior alinhado
        val next = 1 - cur
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, denFbo[next])
        GLES30.glViewport(0, 0, workW, workH)
        GLES30.glUseProgram(progDen)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES30.glUniform1i(u(progDen, "uOes"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, denTex[cur])
        GLES30.glUniform1i(u(progDen, "uPrev"), 1)
        GLES30.glUniformMatrix4fv(u(progDen, "uTex"), 1, false, texM, 0)
        GLES30.glUniform2f(u(progDen, "uShift"), d[0] / lw, d[1] / lh)
        val sigma = 0.004f + 0.0025f * sqrt(params.iso / 100f)
        GLES30.glUniform2f(u(progDen, "uT"), 2f * sigma, 5f * sigma)
        GLES30.glUniform1f(u(progDen, "uW"), if (valid) params.denoise else 0f)
        drawQuad()
        cur = next
        historyValid = true

        // ---- F: acabamento -> preview
        // recorte: margem para o deslocamento + o necessário para o giro máximo não mostrar borda
        val rotK = kotlin.math.cos(maxRot) + (workH.toFloat() / workW) * kotlin.math.sin(maxRot)
        val zoom = if (params.eis) rotK / (1f - 2f * margin) else 1f
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, prevW, prevH)
        finish(corr, zoom, false, sigma)
        EGL14.eglSwapBuffers(display, previewSurf)

        // ---- F: acabamento -> codificador (gravando)
        if (encSurf != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, encSurf, encSurf, context)
            GLES30.glViewport(0, 0, encW, encH)
            finish(corr, zoom, encRotate, sigma)
            EGLExt.eglPresentationTimeANDROID(display, encSurf, System.nanoTime())
            EGL14.eglSwapBuffers(display, encSurf)
            EGL14.eglMakeCurrent(display, previewSurf, previewSurf, context)
        }
    }

    private fun finish(corr: FloatArray, zoom: Float, rotate: Boolean, sigma: Float) {
        val p = progFin
        GLES30.glUseProgram(p)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, denTex[cur])
        GLES30.glUniform1i(u(p, "uSrc"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, toneTex)
        GLES30.glUniform1i(u(p, "uTone"), 1)
        GLES30.glUniform2f(u(p, "uTexel"), 1f / workW, 1f / workH)
        GLES30.glUniform2f(u(p, "uShift"), corr[0] / lw, corr[1] / lh)
        GLES30.glUniform1f(u(p, "uZoom"), zoom)
        GLES30.glUniform1f(u(p, "uRotA"), warpRot)
        GLES30.glUniform1f(u(p, "uAspect"), workW.toFloat() / workH)
        GLES30.glUniform2f(u(p, "uRS"), warpRS[0] / lw, warpRS[1] / lh)
        GLES30.glUniform1f(u(p, "uRot"), if (rotate) 1f else 0f)
        GLES30.glUniform1f(u(p, "uExp"), params.exposureGain)
        GLES30.glUniform1f(u(p, "uAlpha"), params.shadowLift)
        GLES30.glUniform1f(u(p, "uMaxG"), params.maxLocalGain)
        GLES30.glUniform1f(u(p, "uSharp"), params.sharpen)
        GLES30.glUniform1f(u(p, "uSat"), params.saturation)
        GLES30.glUniform1f(u(p, "uContrast"), params.contrast)
        GLES30.glUniform1f(u(p, "uThr"), sigma * 0.8f)
        drawQuad()
    }

    companion object {
        const val TAG = "AuroraVideo"
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private const val VS = """#version 300 es
in vec2 aPos;
out vec2 vUv;
void main() { vUv = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }
"""

        private const val FS_LUM = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uOes;
uniform mat4 uTex;
uniform vec2 uStep;
in vec2 vUv;
out vec4 o;
void main() {
    float s = 0.0;
    for (int j = 0; j < 4; j++) for (int i = 0; i < 4; i++) {
        vec2 q = vUv + (vec2(float(i), float(j)) - 1.5) * uStep;
        s += dot(texture(uOes, (uTex * vec4(q, 0.0, 1.0)).xy).rgb, vec3(0.299, 0.587, 0.114));
    }
    o = vec4(s / 16.0, 0.0, 0.0, 1.0);
}
"""

        private const val FS_DEN = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uOes;
uniform sampler2D uPrev;
uniform mat4 uTex;
uniform vec2 uShift;
uniform vec2 uT;
uniform float uW;
in vec2 vUv;
out vec4 o;
void main() {
    vec3 c = texture(uOes, (uTex * vec4(vUv, 0.0, 1.0)).xy).rgb;
    vec2 pu = vUv - uShift;
    vec3 p = texture(uPrev, pu).rgb;
    float inb = step(0.0, pu.x) * step(pu.x, 1.0) * step(0.0, pu.y) * step(pu.y, 1.0);
    vec3 dc = c - p;
    float dl = abs(dot(dc, vec3(0.299, 0.587, 0.114)));
    float dch = length(dc - vec3(dot(dc, vec3(0.3333))));
    float d = dl + 0.5 * dch;
    float w = uW * inb * (1.0 - smoothstep(uT.x, uT.y, d));
    o = vec4(mix(c, p, w), 1.0);
}
"""

        private const val FS_FIN = """#version 300 es
precision highp float;
uniform sampler2D uSrc;
uniform sampler2D uTone;
uniform vec2 uTexel;
uniform vec2 uShift;
uniform float uZoom;
uniform float uRot;
uniform float uRotA;
uniform float uAspect;
uniform vec2 uRS;
uniform float uExp;
uniform float uAlpha;
uniform float uMaxG;
uniform float uSharp;
uniform float uSat;
uniform float uContrast;
uniform float uThr;
in vec2 vUv;
out vec4 o;
void main() {
    vec2 uv = uRot > 0.5 ? vec2(1.0 - vUv.y, vUv.x) : vUv;
    // recorte estabilizado: zoom, giro (em espaço com proporção correta), deslocamento e
    // correção da "gelatina" (cada coluna do sensor é lida num instante diferente)
    vec2 q = (uv - 0.5) / uZoom * vec2(uAspect, 1.0);
    float cr = cos(uRotA), sr = sin(uRotA);
    q = vec2(cr * q.x - sr * q.y, sr * q.x + cr * q.y) / vec2(uAspect, 1.0);
    vec2 s = vec2(0.5) + q + uShift + uRS * (uv.x - 0.5);
    vec3 c = texture(uSrc, s).rgb;
    vec3 n = texture(uSrc, s + vec2(uTexel.x, 0.0)).rgb + texture(uSrc, s - vec2(uTexel.x, 0.0)).rgb
           + texture(uSrc, s + vec2(0.0, uTexel.y)).rgb + texture(uSrc, s - vec2(0.0, uTexel.y)).rgb;
    float dl = dot(c - n * 0.25, vec3(0.299, 0.587, 0.114));
    dl = sign(dl) * max(abs(dl) - uThr, 0.0);
    c = c + vec3(dl * uSharp * 2.0);

    vec3 lin = pow(clamp(c, 0.0, 1.0), vec3(2.2));
    float Y = dot(lin, vec3(0.2126, 0.7152, 0.0722));
    float lb = texture(uTone, s).r;
    lb = lb * lb;
    float g = clamp(pow(0.18 / (lb * uExp + 0.001), uAlpha), 1.0, uMaxG);
    float top = max(uExp, 1.0001) * g;
    float x = Y * uExp * g;
    float knee = 0.7;
    float y2 = x <= knee ? x : (x >= top ? 1.0 :
        knee + (1.0 - knee) * (1.0 - pow(1.0 - (x - knee) / (top - knee), (top - knee) / (1.0 - knee))));
    vec3 outLin = lin * (y2 / max(Y, 1e-5));
    vec3 r = pow(clamp(outLin, 0.0, 1.0), vec3(1.0 / 2.2));
    float L = dot(r, vec3(0.299, 0.587, 0.114));
    r = mix(vec3(L), r, uSat);
    r = (r - 0.5) * uContrast + 0.5;
    o = vec4(clamp(r, 0.0, 1.0), 1.0);
}
"""
    }
}
