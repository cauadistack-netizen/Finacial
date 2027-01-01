package com.aurora.cam.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import com.aurora.cam.processing.BurstProcessor
import com.aurora.cam.processing.CaptureMeta
import com.aurora.cam.processing.MediaSaver
import com.aurora.cam.processing.YuvFrame
import com.aurora.cam.video.VideoParams
import com.aurora.cam.video.VideoPipeline
import android.media.MediaCodecList
import android.media.MediaFormat
import android.util.Range
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Valores do modo PRO. null = automático. */
class ProParams {
    var iso: Int? = null
    var exposureNs: Long? = null
    var focusDiopters: Float? = null
    var awbMode: Int = CameraMetadata.CONTROL_AWB_MODE_AUTO
    var evSteps: Int = 0
}

/** Plano de exposição calculado para um burst. */
data class BurstPlan(
    val frames: Int,
    val manual: Boolean,
    val exposureNs: Long,
    val iso: Int,
    val evSteps: Int,
    /** Ganho linear que o acabamento deve aplicar (desfaz a subexposição). */
    val exposureGain: Float,
    val flash: Boolean,
    val responsive: Boolean = false,
    val framePeriodNs: Long = 100_000_000L,
    val lightProfile: LightProfile = LightProfile.UNKNOWN,
    val fuseFrames: Boolean = false,
)

class CameraController(
    private val ctx: Context,
    val info: CameraInfo,
    private val settings: Settings,
) {
    private val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val camThread = HandlerThread("cam").apply { start() }
    private val handler = Handler(camThread.looper)
    private val imgThread = HandlerThread("img").apply { start() }
    private val imgHandler = Handler(imgThread.looper)
    private val liveThread = HandlerThread("live").apply { start() }
    private val liveHandler = Handler(liveThread.looper)
    private val executor = Executor { handler.post(it) }

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var yuvReader: ImageReader? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var liveReader: ImageReader? = null
    /** Recebe os quadros do fluxo da Live Photo (baixa resolução, contínuo). */
    @Volatile var liveSink: ((Image) -> Unit)? = null
    var liveActive = false
        private set
    var liveSize: Size? = null
        private set
    private var videoSurface: Surface? = null
    private var recorder: MediaRecorder? = null
    private var videoUri: Uri? = null
    var recording = false
        private set

    // ---- vídeo processado na GPU (mesmo acabamento da foto)
    private var pipeline: VideoPipeline? = null
    val videoParams = VideoParams()
    /** true quando o modo VÍDEO está passando pelo pipeline da GPU. */
    var glVideo = false
        private set

    var mode: Mode = Mode.PHOTO
        private set
    var burstSupported = false
        private set
    var previewSize: Size = Size(1440, 1080)
        private set
    var burstSize: Size? = null
        private set
    var stillSize: Size? = null
        private set
    var rawActive = false
        private set

    var zoom = 1f
    var flash = FlashMode.OFF
    val pro = ProParams()
    private var regions: Array<MeteringRectangle>? = null
    /** Rosto achado pelo próprio sensor: mede a luz/foco nele quando você não tocou na tela. */
    private var faceRegions: Array<MeteringRectangle>? = null
    @Volatile private var lastFace: android.graphics.Rect? = null
    @Volatile private var lastFaceMs = 0L
    private var faceRegionMs = 0L
    private val faceMode: Int by lazy {
        val m = info.chars.get(android.hardware.camera2.CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES) ?: intArrayOf()
        // modo SIMPLES: o "completo" (pontos do rosto) derruba os quadros por segundo em alguns aparelhos
        if (CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE in m) CameraMetadata.STATISTICS_FACE_DETECT_MODE_SIMPLE
        else CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF
    }
    /** O próprio sensor mede luz/foco no rosto (sem reconfigurar o preview a toda hora). */
    private val facePriority: Boolean by lazy {
        val sm = info.chars.get(android.hardware.camera2.CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES) ?: intArrayOf()
        CameraMetadata.CONTROL_SCENE_MODE_FACE_PRIORITY in sm
    }

    /** Rosto normalizado na imagem do sensor (cx, cy, rx, ry), se visto há pouco e sem zoom. */
    fun faceNorm(): FloatArray? {
        val f = lastFace ?: return null
        if (android.os.SystemClock.uptimeMillis() - lastFaceMs > 1500 || zoom > 1.05f) return null
        val a = info.activeArray
        return floatArrayOf((f.exactCenterX() - a.left) / a.width(), (f.exactCenterY() - a.top) / a.height(),
            f.width() / 2f / a.width(), f.height() / 2f / a.height())
    }

    private fun onFaces(result: TotalCaptureResult) {
        if (faceMode == CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF) return
        val faces = result.get(CaptureResult.STATISTICS_FACES) ?: return
        val f = faces.maxByOrNull { it.bounds.width() * it.bounds.height() } ?: return
        lastFace = f.bounds; lastFaceMs = android.os.SystemClock.uptimeMillis()
        if (regions != null || mode == Mode.VIDEO || frameSink != null) return   // não mexe durante a rajada
        if (facePriority) return                       // o sensor já cuida (modo prioridade de rosto)
        val now = lastFaceMs
        if (now - faceRegionMs < 2500) return          // reconfigurar o preview toda hora fazia ele engasgar
        val a = info.activeArray
        val b = f.bounds
        val r = android.graphics.Rect(max(a.left, b.left - b.width() / 8), max(a.top, b.top - b.height() / 8),
            min(a.right, b.right + b.width() / 8), min(a.bottom, b.bottom + b.height() / 8))
        val old = faceRegions?.firstOrNull()?.rect
        if (old != null && kotlin.math.abs(old.centerX() - r.centerX()) < a.width() / 5 && kotlin.math.abs(old.centerY() - r.centerY()) < a.height() / 5) return
        faceRegions = arrayOf(MeteringRectangle(r, MeteringRectangle.METERING_WEIGHT_MAX - 1))
        faceRegionMs = now
        handler.post { try { refresh() } catch (_: Exception) {} }
    }
    private var tapAfActive = false

    @Volatile var lastResult: TotalCaptureResult? = null
    @Volatile private var lastAeExposure = 20_000_000L
    @Volatile private var lastAeIso = 200
    private val lightTracker = LightProfileTracker()
    private var lightSampleMs = -1L

    fun resetAutoLight() { lightTracker.reset(); lightSampleMs = -1L }
    fun updateAutoLight(sample: LightSample) {
        if (!settings.autoLight || !mode.burst || frameSink != null || lastResult == null) return
        val profile = AutoLight.classify(sample, lastAeExposure, lastAeIso,
            info.apertures.firstOrNull() ?: 1.8f)
        if (profile == LightProfile.UNKNOWN) return
        lightTracker.update(profile)
        lightSampleMs = android.os.SystemClock.uptimeMillis()
    }
    fun currentLightProfile(): LightProfile {
        val age = if (lightSampleMs < 0) Long.MAX_VALUE else android.os.SystemClock.uptimeMillis() - lightSampleMs
        return if (!settings.autoLight || !mode.burst || age !in 0..3000L ||
            flash == FlashMode.ON) LightProfile.UNKNOWN else lightTracker.current
    }
    private fun autoBiasEv(profile: LightProfile): Float =
        AutoLight.bias(profile, settings.autoLight && mode.burst && flash != FlashMode.ON,
            userEvSteps * info.evStep)
    private fun autoBiasSteps(profile: LightProfile): Int =
        if (info.evStep > 0f) (autoBiasEv(profile) / info.evStep).roundToInt() else 0
    var onResult: ((TotalCaptureResult) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    private val waiters = CopyOnWriteArrayList<Pair<(TotalCaptureResult) -> Boolean, CompletableDeferred<TotalCaptureResult>>>()

    private class BurstReceiver(val sink: SendChannel<YuvFrame>, val expected: Int) {
        private var delivered = 0
        val imagesDone = CompletableDeferred<Unit>()
        private val matcher = BurstFrameMatcher<YuvFrame>({ it.timestampNs }, { frame ->
            if (sink.trySend(frame).isSuccess && ++delivered >= expected) imagesDone.complete(Unit)
        })
        fun expect(timestamp: Long) = matcher.expect(timestamp)
        fun offer(frame: YuvFrame) = matcher.offer(frame)
        fun close() { matcher.close(); sink.close(); imagesDone.complete(Unit) }
    }
    @Volatile private var frameSink: BurstReceiver? = null

    private val repeatingCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
            lastResult = result
            onFaces(result)
            if (glVideo) {
                result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { videoParams.iso = it }
                result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW)?.let { videoParams.rsSkewNs = it }
            }
            if (result.get(CaptureResult.CONTROL_AE_MODE) != CameraMetadata.CONTROL_AE_MODE_OFF) {
                result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { lastAeExposure = it }
                result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { lastAeIso = it }
            }
            for (w in waiters) if (w.first(result)) {
                waiters.remove(w)
                w.second.complete(result)
            }
            onResult?.invoke(result)
        }
    }

    // ------------------------------------------------------------------ abrir / fechar

    @SuppressLint("MissingPermission")
    @Volatile private var closed = false
    /** Abertura em andamento: o fechamento espera ela responder para não deixar a câmera "órfã". */
    private val openSettled = java.util.concurrent.CountDownLatch(1)

    suspend fun open() {
        device = suspendCancellableCoroutine { cont ->
            cm.openCamera(info.id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    openSettled.countDown()
                    if (cont.isActive && !closed) cont.resume(d) else d.close()
                }
                override fun onDisconnected(d: CameraDevice) {
                    openSettled.countDown()
                    d.close()
                    if (cont.isActive) cont.resumeWithException(RuntimeException("Câmera desconectada"))
                    else onError?.invoke("Câmera desconectada")
                }
                override fun onError(d: CameraDevice, error: Int) {
                    openSettled.countDown()
                    d.close()
                    if (cont.isActive) cont.resumeWithException(RuntimeException("Erro ao abrir câmera ($error)"))
                    else onError?.invoke("Erro da câmera ($error)")
                }
            }, handler)
        }
    }

    /**
     * Fecha tudo. NÃO chamar na thread principal: o preview da GPU precisa da thread principal
     * livre para entregar o último quadro ao TextureView (senão os dois esperam um pelo outro e,
     * ao voltar para o app, o preview fica preso à superfície antiga = app travado).
     */
    fun close() {
        closed = true
        try { if (recording) stopRecording() } catch (_: Exception) {}
        try { session?.stopRepeating(); session?.abortCaptures() } catch (_: Exception) {}
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { device?.close() } catch (_: Exception) {}
        device = null
        releasePipeline()
        releaseOutputs()
        // se a abertura ainda não respondeu, espera (a callback fecha o aparelho) antes de matar a thread
        if (device == null) openSettled.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
        camThread.quitSafely()
        imgThread.quitSafely()
        liveThread.quitSafely()
    }

    /** Preview com beleza ao vivo (GPU + IA), nos modos FOTO e NOITE. */
    var livePreview: com.aurora.cam.live.LivePreview? = null
        private set

    private fun releasePipeline() {
        livePreview?.let { previewSurface = null; it.release() }
        livePreview = null
        pipeline?.release()
        pipeline = null
        videoParams.gyro?.stop(); videoParams.gyro = null
        glVideo = false
    }

    private fun releaseOutputs() {
        frameSink?.close(); frameSink = null
        yuvReader?.close(); yuvReader = null
        jpegReader?.close(); jpegReader = null
        rawReader?.close(); rawReader = null
        liveReader?.close(); liveReader = null
        liveActive = false
        videoSurface?.release(); videoSurface = null
    }

    // ------------------------------------------------------------------ sessão

    private suspend fun createSession(outputs: List<Surface>): CameraCaptureSession? {
        val dev = device ?: return null
        return suspendCancellableCoroutine { cont ->
            val cb = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) { if (cont.isActive) cont.resume(s) }
                override fun onConfigureFailed(s: CameraCaptureSession) { if (cont.isActive) cont.resume(null) }
            }
            try {
                val cfg = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    outputs.map { OutputConfiguration(it) }, executor, cb,
                )
                dev.createCaptureSession(cfg)
            } catch (e: Exception) {
                Log.w(TAG, "createSession", e)
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    /**
     * Configura a sessão para o modo. Tenta a configuração ideal e vai degradando
     * (resolução, RAW) até o aparelho aceitar.
     */
    suspend fun configure(newMode: Mode, texture: SurfaceTexture, onPreviewSize: (Size) -> Unit) {
        mode = newMode
        resetAutoLight()
        try { session?.close() } catch (_: Exception) {}
        session = null
        releaseOutputs()

        releasePipeline()   // solta a TextureView antes que a câmera volte a usá-la

        val r169 = newMode == Mode.VIDEO || settings.ratio169
        previewSize = info.previewSize(r169)
        onPreviewSize(previewSize)
        previewSurface?.release()
        previewSurface = null

        if (newMode == Mode.VIDEO && settings.videoProcessing && configureGlVideo(texture)) {
            startPreview()
            return
        }

        // captura limpa: a beleza agora é só no editor; ao vivo fica apenas o desfoque do Retrato
        val beautyNow = settings.beauty.copy(enabled = false)
        if (newMode == Mode.PORTRAIT) {
            val lp = com.aurora.cam.live.LivePreview(ctx, texture, previewSize.width, previewSize.height, beautyNow)
            if (newMode == Mode.PORTRAIT) { lp.portrait = settings.portraitBlur / 100f; lp.portraitDepth = settings.portraitDepth / 100f }
            lp.onError = { msg -> onError?.invoke("Beleza ao vivo: $msg") }
            val input = try { withTimeoutOrNull(4000) { lp.start().await() } } catch (e: Exception) { Log.e(TAG, "live", e); null }
            if (input != null) { livePreview = lp; previewSurface = input } else lp.release()
        }
        if (previewSurface == null) {
            texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            previewSurface = Surface(texture)
        }
        val prev = previewSurface!!

        when (newMode) {
            Mode.PHOTO, Mode.NIGHT, Mode.PORTRAIT -> {
                burstSupported = false
                val wantLive = newMode == Mode.PHOTO && settings.livePhoto
                // tenta Live em alta resolução, depois menor, depois sem Live (3 fluxos nem sempre cabem)
                val liveOptions: List<Size?> = (if (wantLive) info.liveSizes(r169) else emptyList()) + listOf(null)
                outer@ for (liveSz in liveOptions) {
                    for (size in info.yuvFallbackSizes(r169).take(4).ifEmpty { listOf(info.yuvBurstSize(r169)) }) {
                        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 5)
                        reader.setOnImageAvailableListener({ onYuv(it) }, imgHandler)
                        val lr = if (liveSz != null) ImageReader.newInstance(liveSz.width, liveSz.height, ImageFormat.YUV_420_888, 4) else null
                        lr?.setOnImageAvailableListener({ onLive(it) }, liveHandler)
                        val s = createSession(listOfNotNull(prev, reader.surface, lr?.surface))
                        if (s != null) {
                            session = s; yuvReader = reader; burstSize = size; burstSupported = true
                            liveReader = lr; liveActive = lr != null; liveSize = if (lr != null) liveSz else null
                            break@outer
                        }
                        reader.close(); lr?.close()
                    }
                }
                if (session == null) {
                    // último recurso: JPEG do ISP
                    configureJpeg(prev, r169, false)
                }
            }
            Mode.PRO -> configureJpeg(prev, r169, settings.saveRaw)
            Mode.VIDEO -> {
                val vs = videoSize()
                val surf = MediaCodec.createPersistentInputSurface()
                // Um MediaRecorder "de mentira" define o tamanho da superfície persistente.
                try {
                    buildRecorder(surf, File(ctx.cacheDir, "probe.mp4").absolutePath, null, vs, false).apply {
                        prepare(); release()
                    }
                } catch (e: Exception) { Log.w(TAG, "probe recorder", e) }
                videoSurface = surf
                session = createSession(listOf(prev, surf)) ?: createSession(listOf(prev))
            }
        }
        if (session == null) throw RuntimeException("Não foi possível configurar a câmera")
        startPreview()
    }

    /**
     * Vídeo pela GPU: câmera -> textura -> redução de ruído temporal + HDR local + cor +
     * nitidez + estabilizador -> preview e gravador. Se algo falhar, volta ao modo direto.
     */
    private suspend fun configureGlVideo(texture: SurfaceTexture): Boolean {
        val vs = videoSize()
        val stSizes = info.map.getOutputSizes(SurfaceTexture::class.java)?.toList() ?: emptyList()
        val inSize = if (vs in stSizes) vs else stSizes
            .filter { kotlin.math.abs(it.width.toFloat() / it.height - vs.width.toFloat() / vs.height) < 0.02f && it.width <= vs.width }
            .maxByOrNull { it.width.toLong() * it.height } ?: return false
        applyVideoParams()
        videoParams.gyro?.stop()
        videoParams.gyro = if (settings.stabilizer) try {
            val realtime = info.chars.get(android.hardware.camera2.CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
            com.aurora.cam.video.GyroStab(ctx, "cam${info.id}_${inSize.width}x${inSize.height}", realtime).start()
        } catch (e: Exception) { Log.w(TAG, "giroscópio", e); null } else null
        val p = VideoPipeline(texture, inSize.width, inSize.height, videoParams)
        p.onError = { msg -> onError?.invoke("Vídeo (GPU): $msg") }
        val input = try {
            withTimeoutOrNull(4000) { p.start().await() }
        } catch (e: Exception) { Log.e(TAG, "GPU", e); null }
        if (input == null) { p.release(); return false }
        val s = createSession(listOf(input))
        if (s == null) { p.release(); return false }
        pipeline = p
        session = s
        glVideo = true
        glInSize = inSize
        return true
    }

    private var glInSize: Size? = null

    /** Copia as preferências para o processamento de vídeo (chamado também ao mudar ajustes). */
    fun applyVideoParams() {
        videoParams.shadowLift = settings.shadowLift / 100f * 0.85f
        videoParams.sharpen = settings.sharpen / 100f * 0.8f
        videoParams.saturation = settings.saturation / 100f
        videoParams.denoise = settings.videoDenoise / 100f
        videoParams.eis = settings.stabilizer
        videoParams.superSteady = settings.superSteady
        videoParams.horizonLock = settings.horizonLock
        videoParams.exposureGain = if (settings.videoHdr) 2f.pow(videoHdrSteps() * info.evStep) else 1f
    }

    /** Passos de subexposição do HDR de vídeo (protege as altas luzes; a GPU recupera as sombras). */
    private fun videoHdrSteps(): Int =
        if (!settings.videoHdr) 0 else CameraInfo.clampInt((0.7f / info.evStep).roundToInt(), Range(0, -info.evRange.lower))

    private fun encoderSupports(w: Int, h: Int): Boolean {
        val mime = if (settings.videoHevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        return try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { ci ->
                ci.isEncoder && ci.supportedTypes.any { it.equals(mime, true) } &&
                    ci.getCapabilitiesForType(mime).videoCapabilities?.isSizeSupported(w, h) == true
            }
        } catch (_: Exception) { false }
    }

    private suspend fun configureJpeg(prev: Surface, r169: Boolean, wantRaw: Boolean) {
        val attempts = ArrayList<Pair<Size, Boolean>>()
        val hi = info.jpegSize(r169, settings.proHighRes && mode == Mode.PRO)
        val normal = info.jpegSize(r169, false)
        if (wantRaw && info.rawSize != null) { attempts += hi to true; if (normal != hi) attempts += normal to true }
        attempts += hi to false
        if (normal != hi) attempts += normal to false
        for ((size, raw) in attempts) {
            val jr = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
            val rr = if (raw) info.rawSize?.let { ImageReader.newInstance(it.width, it.height, ImageFormat.RAW_SENSOR, 2) } else null
            val outs = listOfNotNull(prev, jr.surface, rr?.surface)
            val s = createSession(outs)
            if (s != null) {
                session = s; jpegReader = jr; rawReader = rr; stillSize = size; rawActive = rr != null
                return
            }
            jr.close(); rr?.close()
        }
    }

    private fun onLive(reader: ImageReader) {
        val img = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try { liveSink?.invoke(img) } catch (_: Exception) {} finally { img.close() }
    }

    /** Converte o tremor medido na imagem da Live (px/s) para rad/s. */
    fun liveShakeToRad(pxPerSec: Float): Float {
        val ls = liveSize ?: return Float.NaN
        val bs = burstSize ?: return Float.NaN
        val scale = max(bs.width, bs.height).toFloat() / max(ls.width, ls.height)
        return (pxPerSec * scale / focalPx()).toFloat()
    }

    private fun onYuv(reader: ImageReader) {
        val img = try { reader.acquireNextImage() } catch (_: Exception) { null } ?: return
        val sink = frameSink
        if (sink == null) { img.close(); return }
        val frame = try { YuvFrame.fromImage(img) } catch (e: Exception) { Log.e(TAG, "copy", e); null } finally { img.close() }
        if (frame != null) sink.offer(frame)
    }

    // ------------------------------------------------------------------ requests

    private fun cropRegion(): Rect {
        val a = info.activeArray
        val z = zoom.coerceIn(1f, info.maxDigitalZoom)
        val w = (a.width() / z).toInt()
        val h = (a.height() / z).toInt()
        val l = a.left + (a.width() - w) / 2
        val t = a.top + (a.height() - h) / 2
        return Rect(l, t, l + w, t + h)
    }

    private fun applyCommon(b: CaptureRequest.Builder, still: Boolean) {
        if (info.supportsZoomRatio) b.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom.coerceIn(info.zoomRange.lower, info.zoomRange.upper))
        else b.set(CaptureRequest.SCALER_CROP_REGION, cropRegion())
        if (CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON in info.oisModes)
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        if (faceMode != CameraMetadata.STATISTICS_FACE_DETECT_MODE_OFF) b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, faceMode)
        if (facePriority && regions == null && mode.burst && mode != Mode.PRO && !still) {   // só no preview (a rajada manual fica intacta)
            b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_USE_SCENE_MODE)
            b.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_FACE_PRIORITY)
        }
        (regions ?: faceRegions)?.let {
            if (info.maxAeRegions > 0) b.set(CaptureRequest.CONTROL_AE_REGIONS, it)
            if (regions != null || info.maxAfRegions > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, it)
        }

        // ---- foco
        val manualFocus = mode == Mode.PRO && pro.focusDiopters != null && info.minFocusDist > 0f
        when {
            manualFocus -> {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                b.set(CaptureRequest.LENS_FOCUS_DISTANCE, pro.focusDiopters!!)
            }
            tapAfActive && CameraMetadata.CONTROL_AF_MODE_AUTO in info.afModes ->
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            mode == Mode.VIDEO && CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO in info.afModes ->
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in info.afModes ->
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }

        // ---- exposição / balanço de branco
        if (mode == Mode.PRO) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, pro.awbMode)
            val manualExp = info.manualSensor && (pro.iso != null || pro.exposureNs != null)
            if (manualExp) {
                var exp = pro.exposureNs ?: lastAeExposure
                var iso = pro.iso ?: lastAeIso
                if (!still && exp > PREVIEW_MAX_EXP) {
                    // preview fluido: simula a mesma exposição com ISO maior
                    iso = (iso.toDouble() * exp / PREVIEW_MAX_EXP).toInt()
                    exp = PREVIEW_MAX_EXP
                }
                b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, CameraInfo.clampLong(exp, info.expRange))
                b.set(CaptureRequest.SENSOR_SENSITIVITY, CameraInfo.clampInt(iso, info.isoRange))
                b.set(CaptureRequest.SENSOR_FRAME_DURATION, max(exp, 33_333_333L))
                if (flash == FlashMode.TORCH) b.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
                return
            }
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, CameraInfo.clampInt(pro.evSteps, info.evRange))
        } else {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
            val hdrSteps = if (mode == Mode.VIDEO && glVideo) videoHdrSteps() else 0
            if (mode != Mode.VIDEO || userEvSteps != 0 || hdrSteps != 0)
                b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, CameraInfo.clampInt(
                    userEvSteps - hdrSteps + if (still && mode.burst && !burstSupported) autoBiasSteps(currentLightProfile()) else 0,
                    info.evRange))
        }
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        if (flash == FlashMode.TORCH) b.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_TORCH)
        else b.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
    }

    private fun previewRequest(): CaptureRequest.Builder? {
        val dev = device ?: return null
        val tmpl = if (mode == Mode.VIDEO) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
        val b = dev.createCaptureRequest(tmpl)
        previewSurface?.let { b.addTarget(it) }
        liveReader?.let { b.addTarget(it.surface) }
        if (glVideo) pipeline?.inputSurface?.let { b.addTarget(it) }
        if (mode == Mode.VIDEO) {
            if (recording && !glVideo) videoSurface?.let { b.addTarget(it) }
            info.bestFpsRange(effectiveFps(), true)?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            // com o estabilizador próprio da GPU ativo, o do fabricante fica desligado (OIS continua)
            val ownEis = glVideo && settings.stabilizer
            if (settings.videoStab && !ownEis) {
                // PREVIEW_STABILIZATION (Android 13+) é o modo mais forte que o fabricante expõe
                val strong = Build.VERSION.SDK_INT >= 33 &&
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION in info.videoStabModes
                when {
                    strong -> b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION)
                    CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON in info.videoStabModes ->
                        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON)
                }
            }
        } else if (mode == Mode.NIGHT) {
            // preview mais claro no escuro (permite quadros mais longos)
            info.fpsRanges.filter { it.upper == 30 }.minByOrNull { it.lower }?.let {
                b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
            }
        }
        applyCommon(b, false)
        return b
    }

    fun startPreview() {
        val s = session ?: return
        val b = previewRequest() ?: return
        try { s.setRepeatingRequest(b.build(), repeatingCallback, handler) } catch (e: Exception) { Log.w(TAG, "repeat", e) }
    }

    /** Reaplica configurações (zoom, PRO, flash…) ao preview. */
    fun refresh() = startPreview()

    private suspend fun awaitResult(timeoutMs: Long, pred: (TotalCaptureResult) -> Boolean): TotalCaptureResult? {
        val d = CompletableDeferred<TotalCaptureResult>()
        val entry = pred to d
        waiters += entry
        val r = withTimeoutOrNull(timeoutMs) { d.await() }
        waiters.remove(entry)
        return r
    }

    // ------------------------------------------------------------------ toque para focar

    /** nx, ny: posição normalizada do toque no preview (retrato). */
    fun tapToFocus(nx: Float, ny: Float) {
        val (sx, sy) = when (info.sensorOrientation) {
            90 -> if (info.isFront) (1 - ny) to (1 - nx) else ny to (1 - nx)
            270 -> if (info.isFront) (1 - ny) to (1 - nx) else (1 - ny) to nx
            180 -> (1 - nx) to (1 - ny)
            else -> nx to ny
        }
        val a = info.activeArray
        val base = if (info.supportsZoomRatio) a else cropRegion()
        val half = (min(base.width(), base.height()) * 0.08f).toInt()
        val cx = (base.left + sx * base.width()).toInt()
        val cy = (base.top + sy * base.height()).toInt()
        val rect = Rect(
            max(base.left, cx - half), max(base.top, cy - half),
            min(base.right - 1, cx + half), min(base.bottom - 1, cy + half),
        )
        regions = arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 1))
        val s = session ?: return
        val manualFocus = mode == Mode.PRO && pro.focusDiopters != null
        tapAfActive = !manualFocus && CameraMetadata.CONTROL_AF_MODE_AUTO in info.afModes
        try {
            s.stopRepeating()
            val b = previewRequest() ?: return
            if (tapAfActive) {
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                s.capture(b.build(), null, handler)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            }
            s.capture(b.build(), repeatingCallback, handler)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            s.setRepeatingRequest(b.build(), repeatingCallback, handler)
        } catch (e: Exception) { Log.w(TAG, "tap", e) }
        handler.removeCallbacks(resetFocus)
        handler.postDelayed(resetFocus, 8000)
    }

    private val resetFocus = Runnable {
        regions = null
        tapAfActive = false
        startPreview()
    }

    fun resetTapFocus() { handler.removeCallbacks(resetFocus); handler.post(resetFocus) }

    // ------------------------------------------------------------------ orientação

    fun jpegOrientation(deviceDeg: Int): Int {
        if (deviceDeg == android.view.OrientationEventListener.ORIENTATION_UNKNOWN) return info.sensorOrientation
        var d = (deviceDeg + 45) / 90 * 90
        if (info.isFront) d = -d
        return (info.sensorOrientation + d + 360) % 360
    }

    fun exifOrientation(deg: Int) = when (deg) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    // ------------------------------------------------------------------ burst (FOTO / NOITE)

    /** Compensação de brilho escolhida pelo usuário nos modos FOTO/NOITE (em passos do AE). */
    var userEvSteps = 0

    /** Distância focal em pixels do quadro do burst (para converter tremor em borrão). */
    private fun focalPx(): Double {
        val f = info.focalLengths.firstOrNull()?.toDouble() ?: return 3000.0
        val ps = info.physicalSize ?: return 3000.0
        val wPx = burstSize?.let { max(it.width, it.height) } ?: 4000
        val wMm = max(ps.width, ps.height).toDouble()
        return if (f > 0 && wMm > 0) f * wPx / wMm else 3000.0
    }

    /**
     * Tempo máximo por quadro para que o tremor medido pelo giroscópio cause no máximo
     * ~1.5 px de borrão. Com tremor forte isso dá exposições bem curtas, compensadas com
     * ISO maior + mais quadros na fusão (que limpa o ruído extra).
     */
    fun maxSharpExposureNs(shakeRadS: Float): Long {
        return PhotoStabilization.sharpExposureNs(shakeRadS, focalPx() * max(1.0, zoom.toDouble()))
    }

    /**
     * Calcula a exposição do burst.
     * FOTO (HDR): subexpõe para proteger as altas luzes; a fusão limpa o ruído das sombras
     *             e o tone mapping levanta as sombras depois.
     * NOITE: quadros mais longos e ISO mais baixo (menos ruído de leitura); se o celular
     *        estiver apoiado/tripé (giroscópio parado), usa exposições ainda mais longas.
     * Estabilizador: limita exposição e seleciona os quadros mais nítidos de uma rajada responsiva.
     */
    fun planBurst(stable: Boolean, shakeRadS: Float, stabilize: Boolean): BurstPlan {
        val fuse = settings.photoFusion
        val lightProfile = currentLightProfile()
        val bias = autoBiasEv(lightProfile)
        // AE da prévia já contém o EV escolhido no slider; só soma a pequena correção de ambiente.
        val aeExp = lastAeExposure
        val aeIso = lastAeIso
        val targetExp = (aeExp * 2.0.pow(bias.toDouble())).toLong().coerceAtLeast(1L)
        val targetProduct = targetExp.toDouble() * aeIso
        val bytesPerFrame = (burstSize?.let { it.width.toLong() * it.height * 3 / 2 } ?: 18_000_000L)
        val liveReserve = if (liveActive) 60_000_000L else 0L   // revelação da Live (buffers ficam em memória nativa)
        val budget = (Runtime.getRuntime().maxMemory() * 0.45).toLong() - bytesPerFrame * 6 - liveReserve
        val maxFramesMem = max(1L, budget / bytesPerFrame).toInt()
        val sharpCap = if (stabilize && !stable) maxSharpExposureNs(shakeRadS) else Long.MAX_VALUE
        // Noite no tripé mantém a longa exposição original; tremor e Foto usam rajada curta.
        val responsive = stabilize && (mode != Mode.NIGHT || !stable)
        val sensorPeriod = burstSize?.let {
            try { info.map.getOutputMinFrameDuration(ImageFormat.YUV_420_888, it) } catch (_: Exception) { 0L }
        } ?: 0L
        fun formatPlan(n: Int, manual: Boolean, exp: Long, iso: Int, ev: Int, gain: Float): BurstPlan {
            val period = max(max(exp, 33_333_333L), if (sensorPeriod > 0L) sensorPeriod else 50_000_000L)
            val count = if (responsive) PhotoStabilization.fastFrames(n, maxFramesMem, period) else min(n, maxFramesMem)
            return BurstPlan(count, manual, exp, iso, ev, gain, false, responsive, period, lightProfile, fuse)
        }

        if (flash == FlashMode.ON && info.flash) {
            return BurstPlan(1, false, aeExp, aeIso, 0, 1f, true)
        }

        /** Encurta a exposição até [cap] trocando por ISO; devolve (exp, iso, fator de redução). */
        fun limit(exp0: Long, iso0: Int, cap: Long): Triple<Long, Int, Double> {
            if (!responsive) {
                if (exp0 <= cap) return Triple(exp0, iso0, 1.0)
                val product = exp0.toDouble() * iso0
                val isoMax = info.isoRange.upper
                var exp = max(cap, info.expRange.lower)
                var iso = (product / exp).roundToInt()
                if (iso > isoMax) { iso = isoMax; exp = (product / isoMax).toLong() }
                exp = CameraInfo.clampLong(exp, info.expRange)
                return Triple(exp, CameraInfo.clampInt(iso, info.isoRange), exp0.toDouble() / exp)
            }
            val limited = PhotoStabilization.limitExposure(exp0, iso0, cap,
                info.expRange.lower, info.expRange.upper, info.isoRange.lower, info.isoRange.upper)
            return Triple(limited.ns, limited.iso, exp0.toDouble() / limited.ns)
        }

        if (!fuse) {
            val n = PhotoStabilization.selectionFrames(stabilize, stable, mode == Mode.NIGHT)
            val under = AutoLight.singleUnder(settings.hdrUnderTenths / 10f, lightProfile, settings.autoLight)
            if (info.manualSensor) {
                val wanted = (targetExp / 2.0.pow(under.toDouble())).toLong().coerceAtLeast(1L)
                if (mode == Mode.NIGHT && stable) {
                    val exposure = CameraInfo.clampLong(min(1_000_000_000.0, targetProduct / max(info.isoRange.lower, 50)).toLong().coerceAtLeast(1L), info.expRange)
                    val iso = CameraInfo.clampInt((targetProduct / exposure).roundToInt(), info.isoRange)
                    val gain = (targetProduct / (exposure.toDouble() * iso)).toFloat().coerceIn(0.5f, 3f)
                    return formatPlan(1, true, exposure, iso, 0, gain)
                }
                val cap = if (mode == Mode.NIGHT && stable) 1_000_000_000L else min(50_000_000L, sharpCap)
                val (exp, iso, _) = limit(wanted, aeIso, cap)
                val actualGain = (targetProduct / (exp.toDouble() * iso)).toFloat().coerceIn(0.5f, 3f)
                return formatPlan(n, true, exp, iso, 0, actualGain)
            }
            val steps = CameraInfo.clampInt(userEvSteps + autoBiasSteps(lightProfile), info.evRange)
            return formatPlan(n, false, aeExp, aeIso, steps, 1f)
        }

        if (mode == Mode.NIGHT) {
            var n = settings.nightFrames
            if (info.manualSensor) {
                val handheldMax = if (responsive) min(50_000_000L, sharpCap) else 166_000_000L
                val maxExp = if (stable) 1_000_000_000L else handheldMax
                val product = targetProduct
                var exp = min(maxExp.toDouble(), product / max(info.isoRange.lower, 50)).toLong()
                exp = CameraInfo.clampLong(max(exp, min(targetExp, maxExp)), info.expRange)
                val iso = CameraInfo.clampInt((product / exp).roundToInt(), info.isoRange)
                val reduction = targetExp.toDouble() / exp
                if (reduction > 1.2) n = (n * min(reduction, 2.0)).roundToInt()
                val gain = if (responsive) (product / (exp.toDouble() * iso)).toFloat().coerceIn(1f, 8f) else 1f
                return formatPlan(min(n, 30), true, exp, iso, 0, gain)
            }
            return formatPlan(n, false, aeExp, aeIso, CameraInfo.clampInt(userEvSteps + autoBiasSteps(lightProfile), info.evRange), 1f)
        }
        var n = settings.hdrFrames
        val under = AutoLight.hdrUnder(settings.hdrUnderTenths / 10f, lightProfile, settings.autoLight)
        if (info.manualSensor) {
            var exp = (targetExp / 2.0.pow(under.toDouble())).toLong().coerceAtLeast(1L)
            var iso = aeIso
            if (exp < info.expRange.lower) {
                iso = CameraInfo.clampInt((iso * exp.toDouble() / info.expRange.lower).toInt(), info.isoRange)
                exp = info.expRange.lower
            }
            // limita o tempo por quadro para não tremer: troca tempo por ISO
            val (e2, i2, red) = limit(exp, iso, min(50_000_000L, sharpCap))
            exp = e2; iso = i2
            if (red > 1.2) n = (n * min(red, 2.0)).roundToInt()
            if (responsive && shakeRadS > 0.12f) n = max(n, 4)
            val realGain = (targetProduct / (exp.toDouble() * iso)).toFloat().coerceIn(1f, 8f)
            return formatPlan(min(n, 15), true, exp, iso, 0, realGain)
        }
        val underSteps = if (info.evStep > 0f) (under / info.evStep).roundToInt() else 0
        val desiredSteps = CameraInfo.clampInt(userEvSteps + autoBiasSteps(lightProfile), info.evRange)
        val steps = CameraInfo.clampInt(desiredSteps - underSteps, info.evRange)
        val gain = 2f.pow((desiredSteps - steps) * info.evStep).coerceAtLeast(1f)
        return formatPlan(n, false, aeExp, aeIso, steps, gain)
    }

    /**
     * Executa o burst. Os quadros vão para [sink] conforme chegam.
     * Retorna quando todos os quadros foram capturados (o processamento continua em paralelo).
     */
    suspend fun captureBurst(plan: BurstPlan, sink: SendChannel<YuvFrame>, deviceDeg: Int,
                             onFirstExposure: () -> Unit = {}): CaptureMeta {
        val s = session ?: throw IllegalStateException("sem sessão")
        val dev = device ?: throw IllegalStateException("sem câmera")
        val reader = yuvReader ?: throw IllegalStateException("sem leitor YUV")
        val receiver = BurstReceiver(sink, plan.frames)
        frameSink = receiver
        try {
            lockFocus(if (plan.responsive) PhotoStabilization.FOCUS_WAIT_MS else 600L)
            if (plan.flash) precapture()
            else if (!plan.manual && !plan.responsive) lockExposure(plan.evSteps)
            // Na captura rápida sem sensor manual, usa AE corrente e pede a compensação sem
            // aguardar convergência/lock; a câmera mantém sua própria estabilização óptica.

            val reqs = ArrayList<CaptureRequest>()
            for (i in 0 until plan.frames) {
                val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                b.addTarget(reader.surface)
                previewSurface?.let { b.addTarget(it) }
                applyCommon(b, true)
                if (plan.flash) {
                    b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                } else if (plan.manual) {
                    b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                    b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, plan.exposureNs)
                    b.set(CaptureRequest.SENSOR_SENSITIVITY, plan.iso)
                    b.set(CaptureRequest.SENSOR_FRAME_DURATION, max(plan.exposureNs, plan.framePeriodNs).coerceAtMost(info.maxFrameDuration))
                } else {
                    b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, plan.evSteps)
                    if (info.hasAeLock && !plan.responsive) b.set(CaptureRequest.CONTROL_AE_LOCK, true)
                    if (plan.responsive) info.bestFpsRange(30, true)?.takeIf { it.lower >= 24 }?.let {
                        // Em lentes sem sensor manual, pede ao AE o menor tempo compatível com 24–30 FPS.
                        b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
                    }
                }
                if (plan.fuseFrames && plan.frames > 1 && !settings.ispNoiseReduction) {
                    // Deixa a redução de ruído para a fusão multi-frame: preserva textura fina.
                    when {
                        CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL in info.nrModes ->
                            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL)
                        CameraMetadata.NOISE_REDUCTION_MODE_FAST in info.nrModes ->
                            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_FAST)
                    }
                    if (CameraMetadata.EDGE_MODE_OFF in info.edgeModes && settings.sharpen > 0)
                        b.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                } else {
                    if (CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY in info.nrModes)
                        b.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                }
                reqs += b.build()
            }

            val done = CompletableDeferred<TotalCaptureResult?>()
            var firstResult: TotalCaptureResult? = null
            val exposureByTimestamp = java.util.concurrent.ConcurrentHashMap<Long, com.aurora.cam.processing.FrameExposure>()
            var firstExposure = true
            s.captureBurst(reqs, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(ss: CameraCaptureSession, r: CaptureRequest, timestamp: Long, frameNumber: Long) {
                    receiver.expect(timestamp)
                    if (firstExposure) { firstExposure = false; onFirstExposure() }
                }
                override fun onCaptureCompleted(ss: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                    if (firstResult == null) firstResult = result
                    result.get(CaptureResult.SENSOR_TIMESTAMP)?.let { ts ->
                        exposureByTimestamp[ts] = com.aurora.cam.processing.FrameExposure(
                            result.get(CaptureResult.SENSOR_SENSITIVITY) ?: plan.iso,
                            result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: plan.exposureNs)
                    }
                }
                override fun onCaptureFailed(ss: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) {
                    Log.w(TAG, "frame falhou: ${f.reason}")
                    // Não encerra a rajada por um quadro perdido; os demais ainda podem ser nítidos.
                }
                override fun onCaptureSequenceCompleted(ss: CameraCaptureSession, id: Int, frame: Long) { done.complete(firstResult) }
                override fun onCaptureSequenceAborted(ss: CameraCaptureSession, id: Int) { done.complete(firstResult) }
            }, handler)

            val perFrame = if (plan.manual) plan.exposureNs / 1_000_000 else 100
            val timeout = if (plan.responsive) PhotoStabilization.fastSequenceTimeoutMs(plan.frames, plan.framePeriodNs)
                else 5000 + plan.frames * (perFrame + 150)
            val res = withTimeoutOrNull(timeout) { done.await() }
            if (!done.isCompleted) {
                // Se o driver travar, libere a câmera; os quadros já recebidos continuam válidos.
                try { s.abortCaptures() } catch (_: Exception) {}
            }
            withTimeoutOrNull(if (plan.responsive) PhotoStabilization.IMAGE_DRAIN_MS else 1500L) { receiver.imagesDone.await() }
            val deg = jpegOrientation(deviceDeg)
            return CaptureMeta(
                exifOrientation(deg),
                res?.get(CaptureResult.SENSOR_SENSITIVITY) ?: plan.iso,
                res?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: plan.exposureNs,
                info.focalLengths.firstOrNull() ?: 0f,
                info.apertures.firstOrNull() ?: 0f,
                when (mode) { Mode.NIGHT -> "Noite"; Mode.PORTRAIT -> "Retrato"; else -> if (plan.fuseFrames) "HDR+" else "Foto unica" },
                exposureByTimestamp.toMap(),
            )
        } finally {
            if (frameSink === receiver) frameSink = null
            receiver.close()
            if (session === s) unlock3A()
        }
    }

    private suspend fun lockFocus(timeoutMs: Long = 600L) {
        if (mode == Mode.PRO && pro.focusDiopters != null) return
        if (info.minFocusDist <= 0f) return   // foco fixo
        val s = session ?: return
        // já em foco (foco contínuo): não precisa travar de novo
        val cur = lastResult?.get(CaptureResult.CONTROL_AF_STATE)
        if (cur == CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED || cur == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED) return
        val b = previewRequest() ?: return
        b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
        try { s.capture(b.build(), repeatingCallback, handler) } catch (_: Exception) { return }
        awaitResult(timeoutMs) {
            val st = it.get(CaptureResult.CONTROL_AF_STATE)
            st == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                st == CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED ||
                st == CameraMetadata.CONTROL_AF_STATE_PASSIVE_FOCUSED
        }
    }

    private suspend fun lockExposure(evSteps: Int) {
        val s = session ?: return
        val b = previewRequest() ?: return
        b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evSteps)
        try { s.setRepeatingRequest(b.build(), repeatingCallback, handler) } catch (_: Exception) { return }
        if (evSteps != userEvSteps) {
            // deixa o AE reagir à compensação (2 quadros), sem espera fixa
            var n = 0
            awaitResult(250) { ++n >= 2 }
        }
        awaitResult(400) {
            val st = it.get(CaptureResult.CONTROL_AE_STATE)
            st == CameraMetadata.CONTROL_AE_STATE_CONVERGED || st == CameraMetadata.CONTROL_AE_STATE_FLASH_REQUIRED
        }
        if (info.hasAeLock) {
            b.set(CaptureRequest.CONTROL_AE_LOCK, true)
            try { s.setRepeatingRequest(b.build(), repeatingCallback, handler) } catch (_: Exception) { return }
            awaitResult(300) { it.get(CaptureResult.CONTROL_AE_STATE) == CameraMetadata.CONTROL_AE_STATE_LOCKED }
        }
    }

    private suspend fun precapture() {
        val s = session ?: return
        val b = previewRequest() ?: return
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
        try { s.setRepeatingRequest(b.build(), repeatingCallback, handler) } catch (_: Exception) { return }
        b.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START)
        try { s.capture(b.build(), repeatingCallback, handler) } catch (_: Exception) { return }
        awaitResult(600) { it.get(CaptureResult.CONTROL_AE_STATE) == CameraMetadata.CONTROL_AE_STATE_PRECAPTURE }
        awaitResult(2000) { it.get(CaptureResult.CONTROL_AE_STATE) != CameraMetadata.CONTROL_AE_STATE_PRECAPTURE }
    }

    private fun unlock3A() {
        val s = session ?: return
        val b = previewRequest() ?: return
        try {
            if (!tapAfActive) {
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
                s.capture(b.build(), null, handler)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            }
            s.setRepeatingRequest(b.build(), repeatingCallback, handler)
        } catch (e: Exception) { Log.w(TAG, "unlock", e) }
    }

    // ------------------------------------------------------------------ PRO (JPEG + RAW)

    /** Captura um JPEG do ISP (resolução máxima) e, se ativado, o DNG RAW. Retorna a Uri do JPEG. */
    suspend fun captureStill(deviceDeg: Int): Uri? {
        val s = session ?: return null
        val dev = device ?: return null
        val jr = jpegReader ?: return null
        val rr = if (settings.saveRaw) rawReader else null

        lockFocus(if (settings.stabilizer && mode != Mode.PRO) PhotoStabilization.FOCUS_WAIT_MS else 600L)
        val manualExp = mode == Mode.PRO && info.manualSensor && (pro.iso != null || pro.exposureNs != null)
        val useFlash = flash == FlashMode.ON && info.flash
        if (useFlash && !manualExp) precapture()

        val jpegD = CompletableDeferred<ByteArray>()
        val rawD = CompletableDeferred<Image>()
        val resD = CompletableDeferred<TotalCaptureResult>()
        jr.setOnImageAvailableListener({ r ->
            r.acquireNextImage()?.use { img ->
                val buf = img.planes[0].buffer
                val bytes = ByteArray(buf.remaining()); buf.get(bytes)
                jpegD.complete(bytes)
            }
        }, imgHandler)
        rr?.setOnImageAvailableListener({ r -> r.acquireNextImage()?.let { rawD.complete(it) } }, imgHandler)

        val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        b.addTarget(jr.surface)
        rr?.let { b.addTarget(it.surface) }
        previewSurface?.let { b.addTarget(it) }
        applyCommon(b, true)
        if (!useFlash && mode != Mode.PRO && settings.stabilizer) {
            info.bestFpsRange(30, true)?.takeIf { it.lower >= 24 }?.let {
                b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
            }
        }
        if (useFlash) {
            if (manualExp) b.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_SINGLE)
            else b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
        }
        val deg = jpegOrientation(deviceDeg)
        b.set(CaptureRequest.JPEG_ORIENTATION, deg)
        b.set(CaptureRequest.JPEG_QUALITY, settings.jpegQuality.toByte())
        if (CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY in info.nrModes)
            b.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
        if (CameraMetadata.EDGE_MODE_HIGH_QUALITY in info.edgeModes)
            b.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_HIGH_QUALITY)
        if (Build.VERSION.SDK_INT >= 28 && rr != null) {
            b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON)
        }

        s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(ss: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) { resD.complete(result) }
            override fun onCaptureFailed(ss: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) {
                jpegD.completeExceptionally(RuntimeException("captura falhou"))
            }
        }, handler)

        val expNs = if (manualExp) (pro.exposureNs ?: lastAeExposure) else 0L
        val timeout = 6000 + expNs / 1_000_000 * 2
        val jpeg = withTimeoutOrNull(timeout) { try { jpegD.await() } catch (_: Exception) { null } }
        val result = withTimeoutOrNull(2000) { resD.await() }
        unlock3A()
        if (jpeg == null) return null

        val cr = ctx.contentResolver
        val base = MediaSaver.newName("AUR_PRO_")
        val uri = MediaSaver.createImage(cr, "$base.jpg", "image/jpeg") ?: return null
        MediaSaver.write(cr, uri) { it.write(jpeg) }
        try {
            cr.openFileDescriptor(uri, "rw")?.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Aurora Cam · PRO")
                exif.saveAttributes()
            }
        } catch (_: Exception) {}
        MediaSaver.publish(cr, uri)

        if (rr != null && result != null) {
            val raw = withTimeoutOrNull(3000) { rawD.await() }
            if (raw != null) {
                try {
                    val dUri = MediaSaver.createImage(cr, "$base.dng", "image/x-adobe-dng")
                    if (dUri != null) {
                        MediaSaver.write(cr, dUri) { out ->
                            DngCreator(info.chars, result).use { dng ->
                                dng.setOrientation(exifOrientation(deg))
                                dng.writeImage(out, raw)
                            }
                        }
                        MediaSaver.publish(cr, dUri)
                    }
                } catch (e: Exception) { Log.e(TAG, "DNG", e) } finally { raw.close() }
            }
        }
        return uri
    }

    // ------------------------------------------------------------------ vídeo

    private fun effectiveFps(): Int {
        val size = videoSize()
        return if (settings.videoFps == 60 && info.supportsFps(size, 60) && info.bestFpsRange(60, true) != null) 60 else 30
    }

    fun videoSize(): Size {
        val sizes = info.videoSizes()
        return sizes.firstOrNull { it.height <= settings.videoRes } ?: sizes.lastOrNull() ?: Size(1920, 1080)
    }

    private fun buildRecorder(surface: Surface?, path: String?, fd: java.io.FileDescriptor?, size: Size, audio: Boolean): MediaRecorder {
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()
        val fps = effectiveFps()
        if (audio) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        if (fd != null) r.setOutputFile(fd) else r.setOutputFile(path)
        val pixels = size.width.toLong() * size.height
        val hevc = settings.videoHevc
        val baseRate = when {
            pixels >= 8_000_000 -> if (hevc) 60_000_000 else 85_000_000
            pixels >= 3_500_000 -> if (hevc) 30_000_000 else 42_000_000
            else -> if (hevc) 18_000_000 else 26_000_000
        }
        r.setVideoEncodingBitRate(if (fps == 60) (baseRate * 1.5).toInt() else baseRate)
        r.setVideoFrameRate(fps)
        r.setVideoSize(size.width, size.height)
        r.setVideoEncoder(if (hevc) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
        if (audio) {
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(256_000)
            r.setAudioSamplingRate(48_000)
            r.setAudioChannels(2)
        }
        if (surface != null) r.setInputSurface(surface)
        return r
    }

    fun startRecording(deviceDeg: Int, audio: Boolean): Boolean {
        if (glVideo) return startGlRecording(deviceDeg, audio)
        val surf = videoSurface ?: return false
        val cr = ctx.contentResolver
        val uri = MediaSaver.createVideo(cr, MediaSaver.newName("AUR_VID_", ".mp4")) ?: return false
        return try {
            val pfd = cr.openFileDescriptor(uri, "rw")!!
            val r = buildRecorder(surf, null, pfd.fileDescriptor, videoSize(), audio)
            r.setOrientationHint(jpegOrientation(deviceDeg))
            r.prepare()
            pfd.close()
            recorder = r
            videoUri = uri
            recording = true
            startPreview()   // agora com a superfície do gravador como alvo
            r.start()
            true
        } catch (e: Exception) {
            Log.e(TAG, "gravar", e)
            recording = false
            recorder?.release(); recorder = null
            MediaSaver.discard(cr, uri)
            startPreview()
            false
        }
    }

    /** Gravação com o vídeo processado pela GPU (o gravador recebe os quadros já revelados). */
    private fun startGlRecording(deviceDeg: Int, audio: Boolean): Boolean {
        val p = pipeline ?: return false
        val inS = glInSize ?: return false
        val cr = ctx.contentResolver
        val uri = MediaSaver.createVideo(cr, MediaSaver.newName("AUR_VID_", ".mp4")) ?: return false
        // quadros saem "em pé"; se o codificador não aceitar retrato, gira para paisagem
        val upW = min(inS.width, inS.height)
        val upH = max(inS.width, inS.height)
        val portraitOk = encoderSupports(upW, upH)
        val encSize = if (portraitOk) Size(upW, upH) else Size(upH, upW)
        val base = (jpegOrientation(deviceDeg) - jpegOrientation(0) + 360) % 360
        val hint = if (portraitOk) base else (base + 270) % 360
        return try {
            val pfd = cr.openFileDescriptor(uri, "rw")!!
            val r = buildRecorder(null, null, pfd.fileDescriptor, encSize, audio)
            r.setOrientationHint(hint)
            r.prepare()
            pfd.close()
            p.setEncoder(r.surface, encSize.width, encSize.height, !portraitOk)
            if (!p.encoderAttached) throw IllegalStateException("GPU não conectou ao gravador")
            r.start()
            recorder = r
            videoUri = uri
            recording = true
            true
        } catch (e: Exception) {
            Log.e(TAG, "gravar (GPU)", e)
            p.setEncoder(null, 0, 0, false)
            recording = false
            recorder?.release(); recorder = null
            MediaSaver.discard(cr, uri)
            false
        }
    }

    fun stopRecording(): Uri? {
        val r = recorder ?: return null
        val uri = videoUri
        recording = false
        if (glVideo) {
            pipeline?.setEncoder(null, 0, 0, false)
            var ok = true
            try { r.stop() } catch (e: Exception) { ok = false }
            r.release()
            recorder = null
            videoUri = null
            if (uri != null) {
                if (ok) MediaSaver.publish(ctx.contentResolver, uri) else MediaSaver.discard(ctx.contentResolver, uri)
            }
            return if (ok) uri else null
        }
        try { session?.stopRepeating() } catch (_: Exception) {}
        var ok = true
        try { r.stop() } catch (e: Exception) { ok = false }
        r.release()
        recorder = null
        videoUri = null
        startPreview()
        if (uri != null) {
            if (ok) MediaSaver.publish(ctx.contentResolver, uri) else MediaSaver.discard(ctx.contentResolver, uri)
        }
        return if (ok) uri else null
    }

    fun videoLabel(): String {
        val s = videoSize()
        val p = when { s.height >= 2160 -> "4K"; s.height >= 1440 -> "1440p"; s.height >= 1080 -> "1080p"; else -> "${s.height}p" }
        val extra = if (glVideo) " · Aurora" + (if (settings.videoHdr) " HDR" else "") + (if (settings.stabilizer) " · EIS" else "") else ""
        return "$p ${effectiveFps()} · ${if (settings.videoHevc) "HEVC" else "H.264"}$extra"
    }

    companion object {
        const val TAG = "AuroraCam"
        const val PREVIEW_MAX_EXP = 66_000_000L
    }
}
