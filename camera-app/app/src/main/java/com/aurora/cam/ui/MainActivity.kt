package com.aurora.cam.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.MediaActionSound
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.aurora.cam.R
import com.aurora.cam.camera.AutoLight
import com.aurora.cam.camera.LightProfile
import com.aurora.cam.camera.CameraController
import com.aurora.cam.camera.CameraInfo
import com.aurora.cam.camera.FlashMode
import com.aurora.cam.camera.Mode
import com.aurora.cam.camera.Settings
import com.aurora.cam.processing.BurstJob
import com.aurora.cam.processing.BurstProcessor
import com.aurora.cam.processing.CaptureMeta
import com.aurora.cam.processing.FinishParams
import com.aurora.cam.processing.LiveClip
import com.aurora.cam.processing.LiveProcessor
import com.aurora.cam.processing.LiveRing
import com.aurora.cam.processing.MediaSaver
import com.aurora.cam.processing.MotionPhoto
import com.aurora.cam.processing.YuvFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

class MainActivity : Activity(), SensorEventListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var settings: Settings
    private lateinit var cameras: List<CameraInfo>
    private var controller: CameraController? = null
    private var currentId: String? = null
    private var mode = Mode.PHOTO
    private var openJob: Job? = null

    private lateinit var preview: AutoFitTextureView
    private lateinit var overlay: OverlayView
    private lateinit var histogram: HistogramView
    private lateinit var infoText: TextView
    private lateinit var statusText: TextView
    private lateinit var shutter: ImageButton
    private lateinit var thumb: ImageView
    private lateinit var zoomRow: LinearLayout
    private lateinit var modeRow: LinearLayout
    private lateinit var proPanel: LinearLayout
    private lateinit var proParams: LinearLayout
    private lateinit var proSeek: SeekBar
    private lateinit var proValue: TextView
    private lateinit var proAuto: TextView
    private lateinit var settingsPanel: LinearLayout
    private lateinit var settingsScroll: ScrollView
    private lateinit var settingsTabs: LinearLayout
    private val settingsCategoryButtons = mutableListOf<TextView>()
    private val settingsCategoryHeadings = mutableListOf<TextView>()
    private lateinit var settingsContent: LinearLayout
    private lateinit var btnFlash: TextView
    private lateinit var btnTimer: TextView
    private lateinit var btnGrid: TextView
    private lateinit var btnRatio: TextView
    private lateinit var btnSwitch: TextView
    private lateinit var btnLive: TextView
    private lateinit var btnBeauty: TextView
    private lateinit var beautyPanel: ScrollView
    private lateinit var beautyContent: LinearLayout
    private val faceMesh by lazy { com.aurora.cam.beauty.FaceMesh(applicationContext) }
    private val liveRing = LiveRing()
    private lateinit var evRow: LinearLayout
    private lateinit var evSeek: SeekBar
    private lateinit var evValue: TextView

    private var deviceDeg = 0
    private var timerSec = 0
    private var capturing = false
    /** Fotos ainda sendo reveladas em segundo plano (dá para tirar a próxima enquanto isso). */
    private var pendingJobs = 0
    private val bgPool by lazy {
        java.util.concurrent.ForkJoinPool(max(1, Runtime.getRuntime().availableProcessors() - 2), { pool ->
            object : java.util.concurrent.ForkJoinWorkerThread(pool) {
                override fun onStart() { super.onStart(); android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            }
        }, null, false)
    }
    private val processing get() = pendingJobs > 0
    private var lastUri: Uri? = null
    private val sound = MediaActionSound()
    private val main = Handler(Looper.getMainLooper())
    private var recStart = 0L

    // giroscópio: detecta celular apoiado (permite exposições longas no modo Noite)
    private lateinit var sensorManager: SensorManager
    private var gyroEnergy = 1f
    /** Pico recente de tremor para antecipar movimento durante a foto. */
    private var gyroPeak = 1f
    private var lastGyroMs = -1L
    private var lastInfoUpdate = 0L
    private var lastLightAnalysis = 0L
    private lateinit var creativeOverlay: ImageView
    private lateinit var creativeRow: LinearLayout
    private var creativePreviewRunning = false
    private var creativePreviewBusy = false
    private var creativeGroup = 0 // 0 filmes, 1 filtros Studio
    private var creativeGeneration = 0L
    private val creativeSelection get() = com.aurora.cam.studio.CreativeSelection(
        settings.proFilm, settings.proFilmStrength / 100f, settings.studioLook, settings.studioLookStrength / 100f)
    private fun invalidateCreativePreview() {
        creativeGeneration++
        if (::creativeOverlay.isInitialized) {
            creativeOverlay.setImageDrawable(null)
            creativeOverlay.visibility = View.GONE
        }
    }
    private val creativeLoop = object : Runnable {
        override fun run() {
            if (!creativePreviewRunning) return
            main.postDelayed(this, 140)
            if (!::creativeOverlay.isInitialized) return
            val recipe = creativeSelection
            if (!recipe.active || mode == Mode.VIDEO || controller == null || capturing ||
                settingsPanel.visibility == View.VISIBLE || !preview.isAvailable) {
                if (creativeOverlay.visibility == View.VISIBLE) invalidateCreativePreview()
                return
            }
            if (creativePreviewBusy || processing || preview.width < 1 || preview.height < 1) return
            val factor = minOf(1f, 400f / max(preview.width, preview.height))
            val raw = try { preview.getBitmap(max(1, (preview.width * factor).roundToInt()),
                max(1, (preview.height * factor).roundToInt())) } catch (_: Exception) { null } ?: return
            val generation = creativeGeneration
            val camera = controller
            creativePreviewBusy = true
            scope.launch {
                var rendered: Bitmap? = null
                var rawWasShown = false
                try {
                    rendered = withContext(Dispatchers.Default) {
                        com.aurora.cam.studio.CameraCreative.render(raw, recipe)
                    }
                    if (generation == creativeGeneration && controller === camera && creativePreviewRunning &&
                        !capturing && recipe == creativeSelection && mode != Mode.VIDEO &&
                        settingsPanel.visibility != View.VISIBLE) {
                        creativeOverlay.setImageBitmap(rendered)
                        creativeOverlay.visibility = View.VISIBLE
                        // A vista agora possui a imagem; liberar pelas referencias normais do Android.
                        rawWasShown = rendered === raw
                        rendered = null
                    }
                } catch (_: Throwable) { invalidateCreativePreview() }
                finally {
                    rendered?.let { if (it !== raw) it.recycle() }
                    if (!rawWasShown && !raw.isRecycled) raw.recycle()
                    creativePreviewBusy = false
                }
            }
        }
    }

    // ------------------------------------------------------------------ ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        applySystemInsets()
        settings = Settings(this)
        proPresetName = settings.scenePreset
        bindViews()
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager
        sound.load(MediaActionSound.SHUTTER_CLICK)
        sound.load(MediaActionSound.START_VIDEO_RECORDING)
        sound.load(MediaActionSound.STOP_VIDEO_RECORDING)

        val cm = getSystemService(CAMERA_SERVICE) as CameraManager
        cameras = CameraInfo.enumerate(cm)
        currentId = settings.lastCameraId?.takeIf { id -> cameras.any { it.id == id } }
            ?: cameras.firstOrNull { !it.isFront }?.id ?: cameras.firstOrNull()?.id
        if (intent?.action == android.provider.MediaStore.INTENT_ACTION_VIDEO_CAMERA) mode = Mode.VIDEO

        buildModeRow()
        setupControls()
        setupCreativeControls()
        orientationListener.enable()
    }

    override fun onResume() {
        super.onResume()
        sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        if (!hasPermissions()) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        if (preview.isAvailable) openCamera() else preview.surfaceTextureListener = textureListener
        main.post(analysisLoop)
        creativePreviewRunning = true
        main.removeCallbacks(creativeLoop)
        main.post(creativeLoop)
    }

    override fun onPause() {
        sensorManager.unregisterListener(this)
        main.removeCallbacks(analysisLoop)
        creativePreviewRunning = false
        main.removeCallbacks(creativeLoop)
        invalidateCreativePreview()
        closeCamera()
        super.onPause()
    }

    override fun onDestroy() {
        orientationListener.disable()
        sound.release()
        scope.cancel()
        closer.shutdown()
        super.onDestroy()
    }

    private fun hasPermissions() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (hasPermissions()) {
            if (preview.isAvailable) openCamera() else preview.surfaceTextureListener = textureListener
        } else {
            Toast.makeText(this, "O app precisa da permissão de câmera.", Toast.LENGTH_LONG).show()
        }
    }

    private val textureListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { if (hasPermissions()) openCamera() }
        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
        override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
    }

    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o == ORIENTATION_UNKNOWN) return
                deviceDeg = o
                val snapped = ((o + 45) / 90 * 90) % 360
                controller?.livePreview?.deviceDeg = snapped   // IA ao vivo procura o rosto na posição do celular
                val rot = -snapped.toFloat()
                for (v in listOf(btnFlash, btnLive, btnBeauty, btnTimer, btnGrid, btnRatio, btnSwitch, thumb)) {
                    if (v.rotation != rot) v.animate().rotation(if (rot < -180) rot + 360 else rot).setDuration(200).start()
                }
            }
        }
    }

    // ------------------------------------------------------------------ câmera

    private fun openCamera() {
        val id = currentId ?: run { status("Nenhuma câmera encontrada", 4000); return }
        val info = cameras.firstOrNull { it.id == id } ?: return
        if (controller != null) return
        val c = CameraController(this, info, settings)
        controller = c
        c.onError = { msg -> main.post { if (controller === c) lensFailed(id, msg) } }
        c.onResult = { r -> onCaptureResult(r) }
        c.liveSink = { f -> liveRing.push(f) }
        liveRing.clear()
        openJob = scope.launch {
            try {
                // espera o fechamento anterior (sair e voltar rápido) antes de abrir de novo
                closing?.let { f -> withContext(Dispatchers.IO) { try { f.get(6, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {} } }
                if (controller !== c) return@launch
                c.open()
                c.configure(mode, preview.surfaceTexture!!) { size -> main.post { applyPreviewSize(size) } }
                onCameraReady()
                // vigia: lente que abre mas não entrega imagem (comum em IDs escondidos)
                main.postDelayed({
                    if (controller === c && c.lastResult == null) lensFailed(id, "sem imagem")
                }, 3500)
            } catch (e: Exception) {
                if (controller === c) lensFailed(id, e.message ?: "erro")
            }
        }
    }

    private fun defaultBackId() = cameras.firstOrNull { !it.isFront }?.id ?: cameras.firstOrNull()?.id

    /**
     * Uma lente falhou: se não for a principal, esconde ela da barra (a Xiaomi bloqueia
     * algumas para apps de terceiros) e volta para a câmera principal.
     */
    private fun lensFailed(id: String, why: String) {
        val main0 = defaultBackId()
        val front0 = cameras.firstOrNull { it.isFront }?.id
        if (id != main0 && id != front0) {
            settings.brokenIds = settings.brokenIds + id
            status("Essa lente não é liberada para apps ($why). Ocultei ela.", 3500)
            currentId = main0
            settings.lastCameraId = main0
            reopen()
        } else {
            status("Erro na câmera: $why", 4000)
        }
    }

    /** Fechamentos rodam fora da thread principal, um de cada vez. */
    private val closer = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var closing: java.util.concurrent.Future<*>? = null

    private fun closeCamera() {
        openJob?.cancel()
        val c = controller ?: return
        controller = null
        if (c.recording) { c.stopRecording(); onRecordingStopped() }
        closing = closer.submit { try { c.close() } catch (e: Throwable) { android.util.Log.w("AuroraCam", "close", e) } }
    }

    private fun reopen() {
        invalidateCreativePreview()
        closeCamera()
        if (preview.isAvailable) openCamera()
    }

    private fun reconfigure() {
        val c = controller ?: return
        invalidateCreativePreview()
        liveRing.clear()
        scope.launch {
            try {
                c.configure(mode, preview.surfaceTexture!!) { size -> main.post { applyPreviewSize(size) } }
                onCameraReady()
            } catch (e: Exception) { status("Erro: ${e.message}", 4000) }
        }
    }

    private fun applyPreviewSize(s: Size) {
        // buffers vêm em paisagem; em retrato a altura do view = largura * (w/h)
        preview.setAspect(max(s.width, s.height).toFloat() / min(s.width, s.height))
    }

    private fun onCameraReady() {
        val c = controller ?: return
        if (mode == Mode.PRO && presetAppliedController !== c && proPresetName.isNotEmpty()) {
            applyRememberedScene(c)
        }
        buildZoomRow()
        refreshCreativeControls()
        proPanel.visibility = if (mode == Mode.PRO) View.VISIBLE else View.GONE
        if (mode == Mode.PRO) buildProParams()
        histogram.visibility = if (settings.showHistogram && mode == Mode.PRO) View.VISIBLE else View.GONE
        btnFlash.visibility = if (c.info.flash) View.VISIBLE else View.GONE
        btnFlash.contentDescription = "Flash: ${c.flash.label}"
        btnRatio.text = if (settings.ratio169) "16:9" else "4:3"
        btnRatio.contentDescription = "Proporção da foto: ${btnRatio.text}"
        btnRatio.visibility = if (mode == Mode.VIDEO) View.GONE else View.VISIBLE
        btnTimer.visibility = if (mode == Mode.VIDEO) View.GONE else View.VISIBLE
        updateShutterIcon()
        setupEvRow()
        setupBlurRow()
        btnLive.visibility = if (mode == Mode.PHOTO) View.VISIBLE else View.GONE
        updateLiveButton()
        val note = when {
            mode == Mode.VIDEO -> c.videoLabel()
            mode.burst && !c.burstSupported -> "Captura direta JPEG nesta lente"
            mode == Mode.PRO && settings.saveRaw && !c.rawActive -> "RAW não liberado nesta câmera"
            else -> null
        }
        note?.let { status(it, 2500) }
    }

    private fun onCaptureResult(r: TotalCaptureResult) {
        val now = SystemClock.uptimeMillis()
        if (now - lastInfoUpdate < 250) return
        lastInfoUpdate = now
        val iso = r.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
        val exp = r.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
        val fd = r.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
        main.post {
            val c = controller ?: return@post
            val z = "%.1fx".format(c.zoom)
            val focus = if (fd > 0.01f) "%.2fm".format(1f / fd) else "∞"
            val rec = if (c.recording) {
                val s = (SystemClock.elapsedRealtime() - recStart) / 1000
                "● %02d:%02d  ".format(s / 60, s % 60)
            } else ""
            val light = c.currentLightProfile()
            val autoLabel = if (settings.autoLight && mode.burst && light != LightProfile.UNKNOWN) " · ${light.label}" else ""
            infoText.text = "${rec}ISO $iso  ${CameraInfo.fmtExposure(max(exp, 1L))}  $focus  $z$autoLabel"
            infoText.setTextColor(if (c.recording) Color.rgb(255, 120, 120) else Color.WHITE)
        }
    }

    // ------------------------------------------------------------------ captura

    private fun onShutter() {
        val c = controller ?: return
        if (mode == Mode.VIDEO) { toggleRecording(); return }
        if (capturing || pendingJobs >= 2) return   // até 2 revelando ao mesmo tempo (memória)
        if (timerSec > 0) {
            capturing = true
            shutter.isEnabled = false
            scope.launch {
                for (i in timerSec downTo 1) { statusText.text = "$i"; statusText.visibility = View.VISIBLE; delay(1000) }
                statusText.visibility = View.GONE
                capturing = false
                doCapture(c)
            }
        } else doCapture(c)
    }

    private fun doCapture(c: CameraController) {
        when {
            mode == Mode.PRO || !c.burstSupported -> shootStill(c)
            else -> shootBurst(c)
        }
    }

    private fun shootStill(c: CameraController) {
        capturing = true
        shutter.isEnabled = false
        flashScreen()
        if (settings.shutterSound) sound.play(MediaActionSound.SHUTTER_CLICK)
        val recipe = creativeSelection
        val longExp = (c.pro.exposureNs ?: 0L) > 500_000_000L
        if (longExp) status("Expondo ${CameraInfo.fmtExposure(c.pro.exposureNs!!)}…", 0)
        scope.launch {
            var uri = try { c.captureStill(deviceDeg) } catch (e: Exception) { null }
            if (uri != null && recipe.active) {
                val u = uri
                status("Aplicando efeitos…", 0)
                val ok = withContext(Dispatchers.Default) {
                    com.aurora.cam.studio.CameraCreative.applyToSaved(this@MainActivity, u, recipe, settings.jpegQuality)
                }
                if (!ok) Toast.makeText(this@MainActivity, "Foto salva; efeito indisponivel.", Toast.LENGTH_SHORT).show()
            }
            capturing = false
            shutter.isEnabled = true
            statusText.visibility = View.GONE
            if (uri != null) onSaved(uri) else status("Falha na captura", 2000)
        }
    }

    private fun shootBurst(c: CameraController) {
        // O botão inicia a captura mesmo sob tremor contínuo: não espere "mãos firmes".
        if (controller === c) startBurst(c) else shutter.isEnabled = true
    }

    private fun startBurst(c: CameraController) {
        val age = if (lastGyroMs < 0) Long.MAX_VALUE else SystemClock.uptimeMillis() - lastGyroMs
        val stable = com.aurora.cam.camera.PhotoStabilization.isStable(gyroEnergy, gyroPeak, age)
        val wantLive = mode == Mode.PHOTO && settings.livePhoto && c.liveActive
        val live = if (wantLive && !liveBusy) liveRing.begin() else null
        if (wantLive && liveBusy) status("Live anterior ainda revelando: esta sai como foto", 2000)
        // Leitura já disponível: nenhuma análise de imagens antes de disparar.
        val shake = if (age in 0..250) max(sqrt(gyroEnergy), sqrt(gyroPeak) * 0.6f) else 0.04f
        val plan = c.planBurst(stable, shake, settings.stabilizer)
        val frames = Channel<YuvFrame>(plan.frames)
        val metaD = CompletableDeferred<CaptureMeta>()
        val nightish = mode == Mode.NIGHT
        val naturalSkin = settings.naturalSkinTone
        val fp = finishParams(plan.exposureGain, if (plan.fuseFrames) plan.frames else 1, nightish, plan.flash, currentEvTenths() / 10f,
            plan.lightProfile).copy(
                face = if (naturalSkin) null else c.faceNorm(), naturalSkin = naturalSkin,
                // No flash ou luz mista, manter a intenção cromática do ambiente/ISP.
                skinResidualBalance = naturalSkin && settings.autoLight && !plan.flash && plan.lightProfile != LightProfile.MIXED,
            )
        val job = BurstJob(
            plan.frames, fp, settings.ghostRobustness / 100f, settings.jpegQuality, metaD, settings.saveOriginal,
            minSharpness = if (!settings.stabilizer || stable) 0f else if (shake > 0.12f) 0.72f else 0.62f,
            selectWholeBurst = plan.responsive,
            fuseFrames = plan.fuseFrames,
            creative = creativeSelection,
            beauty = null,   // captura limpa: beleza/make só no editor, com prévia
            portrait = if (mode == Mode.PORTRAIT) settings.portraitBlur / 100f else null,
            portraitDepth = settings.portraitDepth / 100f,
        )

        capturing = true
        pendingJobs++
        shutter.isEnabled = false
        if (plan.frames > 1) {
            val secs = if (plan.manual) plan.exposureNs * plan.frames / 1e9 else 0.0
            status(if (plan.responsive) "Capturando…" else if (secs > 1.0) "Expondo… %.1fs".format(secs) else "Capturando…", 0)
        }

        val processor = BurstProcessor(contentResolver, cacheDir, if (naturalSkin || settings.beauty.enabled || mode == Mode.PORTRAIT) faceMesh else null)
        val work = scope.launch(Dispatchers.Default) {
            val uri = try {
                // revelação em baixa prioridade e sem tomar todos os núcleos: o preview continua fluido
                bgPool.submit<android.net.Uri?> { kotlinx.coroutines.runBlocking { processor.run(frames, job) { msg -> main.post { if (!capturing) status(msg, 0) } } } }.get()
            } catch (e: OutOfMemoryError) {
                main.post { status("Memória insuficiente: reduza os quadros nas configurações", 4000) }
                null
            } catch (e: Exception) {
                null
            }
            withContext(Dispatchers.Main) {
                pendingJobs--
                shutter.isEnabled = !capturing && pendingJobs < 2
                if (uri != null) { statusText.visibility = View.GONE; onSaved(uri) }
                else status("Falha ao processar", 2500)
                if (live != null) {
                    if (uri != null) developLive(uri, live, metaD, fp)
                    else scope.launch(Dispatchers.Default) { awaitClip(live)?.let { liveRing.release(it) } }
                }
            }
        }
        scope.launch {
            try {
                val meta = c.captureBurst(plan, frames, deviceDeg) {
                    // Som e flash correspondem ao início real da exposição, não ao fim do processamento.
                    main.post {
                        if (controller === c) {
                            if (settings.shutterSound) sound.play(MediaActionSound.SHUTTER_CLICK)
                            flashScreen()
                        }
                    }
                }
                metaD.complete(meta)
            } catch (e: Exception) {
                frames.close()
                metaD.complete(CaptureMeta(1, plan.iso, plan.exposureNs, 0f, 0f, "HDR+"))
                status("Falha na captura: ${e.message}", 2500)
            }
            capturing = false
            // a rajada acabou: libera o botão já (a revelação continua em segundo plano)
            if (processing) status("Salvando em segundo plano…", 1200)
            shutter.isEnabled = pendingJobs < 2
        }
    }

    private var liveBusy = false

    private suspend fun awaitClip(d: CompletableDeferred<LiveClip>): LiveClip? =
        try { withTimeoutOrNull(8000) { d.await() } } catch (_: Exception) { null } ?: run { d.cancel(); null }

    /**
     * Revela o vídeo da Live com o mesmo pipeline da foto (em segundo plano, a foto já foi
     * salva) e depois anexa o vídeo ao mesmo arquivo, transformando-o em Motion Photo.
     */
    private fun developLive(uri: Uri, live: CompletableDeferred<LiveClip>, metaD: CompletableDeferred<CaptureMeta>, fp: FinishParams) {
        liveBusy = true
        scope.launch(Dispatchers.Default) {
            val clip = awaitClip(live)
            var ok = false
            if (clip != null) {
                try {
                    val meta = metaD.await()
                    val rot = when (meta.exifOrientation) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270
                        else -> 0
                    }
                    var lastPct = -1
                    val res = LiveProcessor.process(
                        clip, settings.stabilizer, rot, fp.copy(exposureGain = 1f),
                        File(cacheDir, "live_${System.nanoTime()}.mp4"),
                    ) { i, n ->
                        val pct = i * 100 / n
                        if (pct / 10 != lastPct / 10) {
                            lastPct = pct
                            main.post { if (!capturing && !processing) status("Revelando Live $pct%", 0) }
                        }
                    }
                    if (res != null) {
                        val jpeg = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                        val motion = MotionPhoto.assemble(jpeg, res.first, res.second)
                        val name = try {
                            contentResolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                        } catch (_: Exception) { null }
                        MediaSaver.overwrite(contentResolver, uri, motion, name?.replace(Regex("\\.jpg$"), ".MP.jpg"))
                        ok = true
                    }
                } catch (e: Throwable) {
                    android.util.Log.e("AuroraCam", "Live", e)
                } finally {
                    liveRing.release(clip)
                }
            }
            withContext(Dispatchers.Main) {
                liveBusy = false
                if (!capturing && !processing) status(if (ok) "Live Photo salva ✓" else "Live não pôde ser salva", 1500)
            }
        }
    }

    private fun finishParams(gain: Float, frames: Int, night: Boolean, flash: Boolean, userEv: Float,
                             light: LightProfile = LightProfile.UNKNOWN): FinishParams {
        // brilho escolhido pelo usuário: escurecer desliga o clareamento automático
        val darker = userEv < 0f
        val evScale = 2f.pow(userEv.coerceAtMost(0f))
        val lift = settings.shadowLift / 100f * evScale
        val sharp = settings.sharpen / 100f * if (frames == 1) 0.75f else 1f
        val sat = settings.saturation / 100f
        // com menos quadros sobra mais ruído: levanta menos as sombras
        val noiseFactor = min(1f, sqrt(frames / 8f))
        val base = when {
            flash -> FinishParams(1f, lift * 0.4f, 1.8f, 0.03f, 1.2f, sharp * 0.7f, 1, sat, 1.03f)
            // Noite natural: preserva o clima escuro, só limpa o ruído e recupera um pouco as sombras
            night -> FinishParams(
                gain, (lift * 1.1f).coerceAtMost(0.5f), 4f,
                if (darker) 0f else 0.06f * 2f.pow(userEv), if (darker) 1f else 2.5f,
                sharp * 0.75f, 2, sat * 1.04f, 1.06f,
            )
            else -> FinishParams(
                gain, lift * (0.6f + 0.4f * noiseFactor), 3.2f,
                if (darker) 0f else 0.05f, if (darker) 1f else 1.6f, sharp, 1, sat, 1.04f,
            )
        }
        if (flash || !settings.autoLight || light == LightProfile.UNKNOWN) return base
        val singleScale = if (frames == 1) 0.55f else 1f
        return base.copy(
            // Se o usuário escolheu sombras escuras, não ignorar a escolha manual.
            shadowLift = (base.shadowLift + light.shadowBoost * singleScale * evScale * (settings.shadowLift / 35f).coerceIn(0f, 1f)).coerceIn(0f, 1f),
            maxLocalGain = (base.maxLocalGain + light.localGainBoost * singleScale * evScale).coerceAtMost(5f),
            chromaDenoise = (base.chromaDenoise + light.extraChromaDenoise).coerceAtMost(3),
            saturation = base.saturation * light.saturationScale,
            sharpen = base.sharpen * light.sharpnessScale,
        )
    }

    private fun toggleRecording() {
        val c = controller ?: return
        if (c.recording) {
            val uri = c.stopRecording()
            if (settings.shutterSound) sound.play(MediaActionSound.STOP_VIDEO_RECORDING)
            onRecordingStopped()
            if (uri != null) onSaved(uri) else status("Vídeo não salvo", 2000)
        } else {
            val audio = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (settings.shutterSound) sound.play(MediaActionSound.START_VIDEO_RECORDING)
            if (c.startRecording(deviceDeg, audio)) {
                recStart = SystemClock.elapsedRealtime()
                modeRow.visibility = View.INVISIBLE
                btnSwitch.visibility = View.INVISIBLE
                updateShutterIcon()
            } else status("Não foi possível gravar", 2500)
        }
    }

    private fun onRecordingStopped() {
        modeRow.visibility = View.VISIBLE
        btnSwitch.visibility = View.VISIBLE
        updateShutterIcon()
    }

    private fun updateShutterIcon() {
        val c = controller
        shutter.setBackgroundResource(
            when {
                mode != Mode.VIDEO -> R.drawable.shutter
                c?.recording == true -> R.drawable.shutter_stop
                else -> R.drawable.shutter_rec
            }
        )
    }

    private fun onSaved(uri: Uri) {
        lastUri = uri
        scope.launch {
            val bmp = withContext(Dispatchers.IO) {
                try { contentResolver.loadThumbnail(uri, Size(200, 200), null) } catch (_: Exception) { null }
            }
            bmp?.let { thumb.setImageBitmap(it) }
        }
    }

    private fun flashScreen() {
        preview.animate().alpha(0.3f).setDuration(60).withEndAction {
            preview.animate().alpha(1f).setDuration(140).start()
        }.start()
    }

    private fun status(msg: String, ms: Long) {
        main.post {
            statusText.text = msg
            statusText.visibility = View.VISIBLE
            if (ms > 0) {
                statusText.tag = msg
                main.postDelayed({ if (statusText.tag == msg) statusText.visibility = View.GONE }, ms)
            } else statusText.tag = null
        }
    }

    // ------------------------------------------------------------------ análise do preview (histograma / peaking)

    private val analysisLoop = object : Runnable {
        override fun run() {
            main.postDelayed(this, 200)
            val showHisto = settings.showHistogram && mode == Mode.PRO
            val showPeak = settings.focusPeaking && mode == Mode.PRO && controller?.pro?.focusDiopters != null
            val now = SystemClock.uptimeMillis()
            // Amostra minúscula durante a prévia: nunca antes do disparo ou enquanto salva foto.
            val c = controller
            if (settings.autoLight && mode.burst && !capturing && !processing && c?.lastResult != null &&
                preview.isAvailable && preview.width > 0 && preview.height > 0 && now - lastLightAnalysis >= 900) {
                lastLightAnalysis = now
                val w = 48
                val h = (w * preview.height / max(preview.width, 1)).coerceIn(32, 72)
                val bmp = try { preview.getBitmap(w, h) } catch (_: Exception) { null }
                if (bmp != null) {
                    try {
                        val px = IntArray(bmp.width * bmp.height)
                        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                        AutoLight.sample(px, bmp.width, bmp.height)?.let { c.updateAutoLight(it) }
                    } catch (_: Exception) { /* A foto continua utilizável sem prévia analisada. */ }
                    finally { bmp.recycle() }
                }
            }
            if (!showHisto && !showPeak) { overlay.setPeaking(null); return }
            if (!preview.isAvailable) return
            val bmp = preview.getBitmap(180, (180 * preview.height / max(preview.width, 1))) ?: return
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            bmp.recycle()
            val lum = IntArray(w * h)
            val bins = IntArray(64)
            for (i in px.indices) {
                val p = px[i]
                val l = (((p shr 16) and 255) * 77 + ((p shr 8) and 255) * 150 + (p and 255) * 29) shr 8
                lum[i] = l
                bins[l shr 2]++
            }
            if (showHisto) histogram.update(bins)
            if (showPeak) {
                val out = IntArray(w * h)
                for (y in 1 until h - 1) for (x in 1 until w - 1) {
                    val i = y * w + x
                    val gx = lum[i + 1] - lum[i - 1]
                    val gy = lum[i + w] - lum[i - w]
                    if (gx * gx + gy * gy > 1600) out[i] = Color.argb(220, 255, 40, 200)
                }
                overlay.setPeaking(Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888))
            } else overlay.setPeaking(null)
        }
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                val m = e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]
                val now = SystemClock.uptimeMillis()
                val reset = lastGyroMs < 0 || now - lastGyroMs > 250
                gyroEnergy = if (reset) m else gyroEnergy * 0.95f + m * 0.05f
                gyroPeak = if (reset) m else max(m, gyroPeak * 0.985f)
                lastGyroMs = now
            }
            Sensor.TYPE_ACCELEROMETER -> {
                // nível: ângulo de rolagem em relação à orientação atual
                val ax = e.values[0]
                val ay = e.values[1]
                val roll = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat()
                val snapped = ((deviceDeg + 45) / 90 * 90) % 360
                var t = roll + if (snapped == 90) -90f else if (snapped == 270) 90f else if (snapped == 180) 180f else 0f
                while (t > 180) t -= 360f
                while (t < -180) t += 360f
                overlay.tilt = if (abs(t) < 20f) t else Float.NaN
            }
        }
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    // ------------------------------------------------------------------ UI: controles

    private fun bindViews() {
        preview = requireViewById(R.id.preview)
        overlay = requireViewById(R.id.overlay)
        histogram = requireViewById(R.id.histogram)
        infoText = requireViewById(R.id.infoText)
        statusText = requireViewById(R.id.statusText)
        shutter = requireViewById(R.id.shutter)
        thumb = requireViewById(R.id.thumb)
        zoomRow = requireViewById(R.id.zoomRow)
        modeRow = requireViewById(R.id.modeRow)
        proPanel = requireViewById(R.id.proPanel)
        proParams = requireViewById(R.id.proParams)
        proSeek = requireViewById(R.id.proSeek)
        proValue = requireViewById(R.id.proValue)
        proAuto = requireViewById(R.id.proAuto)
        settingsPanel = requireViewById(R.id.settingsPanel)
        settingsScroll = requireViewById(R.id.settingsScroll)
        settingsTabs = requireViewById(R.id.settingsTabs)
        settingsContent = requireViewById(R.id.settingsContent)
        btnFlash = requireViewById(R.id.btnFlash)
        btnTimer = requireViewById(R.id.btnTimer)
        btnGrid = requireViewById(R.id.btnGrid)
        btnRatio = requireViewById(R.id.btnRatio)
        btnSwitch = requireViewById(R.id.btnSwitch)
        btnLive = requireViewById(R.id.btnLive)
        btnBeauty = requireViewById(R.id.btnBeauty)
        beautyPanel = requireViewById(R.id.beautyPanel)
        beautyContent = requireViewById(R.id.beautyContent)
        evRow = requireViewById(R.id.evRow)
        evSeek = requireViewById(R.id.evSeek)
        evValue = requireViewById(R.id.evValue)
    }

    private fun setupControls() {
        shutter.setOnClickListener { onShutter() }
        // miniatura = galeria interna (abrir, editar, Live, Reels, meu feed)
        thumb.setOnClickListener { startActivity(Intent(this, com.aurora.cam.studio.GalleryActivity::class.java)) }
        thumb.setOnLongClickListener {
            startActivity(Intent(this, com.aurora.cam.studio.StudioActivity::class.java).apply { lastUri?.let { data = it; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) } })
            true
        }
        requireViewById<View>(R.id.btnStudio).setOnClickListener {
            startActivity(Intent(this, com.aurora.cam.studio.StudioActivity::class.java))
        }
        btnSwitch.setOnClickListener {
            val cur = cameras.firstOrNull { it.id == currentId } ?: return@setOnClickListener
            val target = cameras.firstOrNull { it.isFront != cur.isFront } ?: return@setOnClickListener
            switchTo(target.id)
        }
        btnFlash.setOnClickListener {
            val c = controller ?: return@setOnClickListener
            c.flash = FlashMode.entries[(c.flash.ordinal + 1) % FlashMode.entries.size]
            btnFlash.text = c.flash.label
            btnFlash.contentDescription = "Flash: ${c.flash.label}"
            c.refresh()
        }
        // ✨ = editor (beleza, make, filtros, figurinhas…) com a última foto
        btnBeauty.setOnClickListener {
            startActivity(Intent(this, com.aurora.cam.studio.StudioActivity::class.java).apply { lastUri?.let { data = it; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) } })
        }
        updateBeautyButton()
        btnLive.setOnClickListener {
            if (capturing) return@setOnClickListener
            settings.livePhoto = !settings.livePhoto
            reconfigure()
        }
        btnTimer.setOnClickListener {
            timerSec = when (timerSec) { 0 -> 3; 3 -> 10; else -> 0 }
            btnTimer.text = if (timerSec == 0) "⏱ Off" else "⏱ ${timerSec}s"
            btnTimer.contentDescription = if (timerSec == 0) "Temporizador desligado" else "Temporizador de ${timerSec} segundos"
        }
        overlay.gridMode = settings.grid
        btnGrid.text = gridLabel()
        btnGrid.contentDescription = "Grade: ${gridLabel()}"
        btnTimer.contentDescription = "Temporizador desligado"
        btnGrid.setOnClickListener {
            settings.grid = (settings.grid + 1) % 3
            overlay.gridMode = settings.grid
            btnGrid.text = gridLabel()
            btnGrid.contentDescription = "Grade: ${gridLabel()}"
        }
        btnRatio.setOnClickListener {
            settings.ratio169 = !settings.ratio169
            reconfigure()
        }
        requireViewById<TextView>(R.id.btnSettings).setOnClickListener { showSettings() }
        requireViewById<View>(R.id.settingsClose).setOnClickListener {
            settingsPanel.visibility = View.GONE
            controller?.applyVideoParams()
        }
        settingsScroll.setOnScrollChangeListener { _, _, y, _, _ ->
            val active = when {
                !settingsScroll.canScrollVertically(1) && y > 0 -> settingsCategoryHeadings.lastIndex
                else -> settingsCategoryHeadings.indexOfLast { it.top <= y + dp(24) }.coerceAtLeast(0)
            }
            settingsCategoryButtons.forEachIndexed { i, button -> button.isSelected = i == active }
        }

        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val c = controller ?: return false
                c.zoom = (c.zoom * d.scaleFactor).coerceIn(c.info.zoomRange.lower, min(c.info.zoomRange.upper, 10f))
                c.refresh()
                highlightZoom()
                return true
            }
        })
        var downX = 0f; var downY = 0f; var hadMulti = false
        preview.setOnTouchListener { v, ev ->
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                downX = ev.x; downY = ev.y; hadMulti = false
            }
            if (ev.pointerCount > 1 || ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN || scale.isInProgress) hadMulti = true
            scale.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP) {
                val gesture = classifyCameraSwipe(ev.x - downX, ev.y - downY, ev.eventTime - ev.downTime,
                    hadMulti || scale.isInProgress, android.view.ViewConfiguration.get(this).scaledTouchSlop.toFloat(), dp(56).toFloat())
                when (gesture) {
                    CameraSwipe.TAP -> {
                        overlay.showFocus(ev.x, ev.y)
                        controller?.tapToFocus(ev.x / v.width, ev.y / v.height)
                    }
                    CameraSwipe.HOLD -> controller?.resetTapFocus()
                    CameraSwipe.UP, CameraSwipe.DOWN -> if (!capturing && mode != Mode.VIDEO) cycleCreative(gesture == CameraSwipe.UP)
                    CameraSwipe.LEFT -> if (!capturing && mode != Mode.VIDEO) showScenePresets()
                    CameraSwipe.RIGHT -> if (!capturing && controller?.recording != true) showLensPicker()
                    CameraSwipe.NONE -> Unit
                }
            }
            true
        }
        preview.setOnLongClickListener { controller?.resetTapFocus(); true }
    }

    private fun setupCreativeControls() {
        com.aurora.cam.studio.FilmLuts.init(this)
        val container = requireViewById<FrameLayout>(R.id.previewContainer)
        creativeOverlay = ImageView(this).apply {
            tag = "cameraCreativePreview"
            scaleType = ImageView.ScaleType.FIT_XY
            isClickable = false; isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.GONE
        }
        container.addView(creativeOverlay, container.indexOfChild(preview) + 1,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        creativeRow = LinearLayout(this).apply { tag = "cameraCreativeControls"; orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        val bottom = requireViewById<LinearLayout>(R.id.bottomArea)
        bottom.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; isFillViewport = true
            addView(creativeRow)
        }, 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        refreshCreativeControls()
    }

    private fun refreshCreativeControls() {
        if (!::creativeRow.isInitialized) return
        (creativeRow.parent as? View)?.visibility = if (mode == Mode.VIDEO) View.GONE else View.VISIBLE
        creativeRow.visibility = if (mode == Mode.VIDEO) View.GONE else View.VISIBLE
        creativeRow.removeAllViews()
        val film = com.aurora.cam.studio.FilmLuts.ALL.getOrNull(settings.proFilm)?.name ?: "Nenhum"
        creativeRow.addView(chip("Filme · $film", settings.proFilm >= 0) {
            creativeGroup = 0; showFilmPicker()
        }, LinearLayout.LayoutParams(-2, dp(48)))
        creativeRow.addView(chip("Studio · ${settings.studioLook}", settings.studioLook != "Original") {
            creativeGroup = 1; showStudioPicker()
        }, LinearLayout.LayoutParams(-2, dp(48)).apply { marginStart = dp(4) })
        creativeRow.addView(chip("Cena · ${proPresetName.ifEmpty { "Auto" }}", mode == Mode.PRO && proPresetName.isNotEmpty()) {
            showScenePresets()
        }, LinearLayout.LayoutParams(-2, dp(48)).apply { marginStart = dp(4) })
    }

    private fun creativeChanged() {
        invalidateCreativePreview()
        refreshCreativeControls()
        refreshProPresetRow()
    }

    private fun cycleCreative(forward: Boolean) {
        val delta = if (forward) 1 else -1
        if (creativeGroup == 0) {
            val count = com.aurora.cam.studio.FilmLuts.ALL.size
            if (count == 0) return
            val at = (settings.proFilm + 1).coerceIn(0, count)
            settings.proFilm = Math.floorMod(at + delta, count + 1) - 1
            val label = com.aurora.cam.studio.FilmLuts.ALL.getOrNull(settings.proFilm)?.name ?: "Original"
            status("Filme: $label", 1200)
        } else {
            val all = com.aurora.cam.studio.Looks.ALL
            val at = all.indexOfFirst { it.name == settings.studioLook }.coerceAtLeast(0)
            settings.studioLook = all[Math.floorMod(at + delta, all.size)].name
            status("Studio: ${settings.studioLook}", 1200)
        }
        creativeChanged()
    }

    private fun showLensPicker() {
        val lenses = cameras.filter { it.id !in settings.brokenIds }
        val names = lenses.map { (if (it.isFront) "Frontal" else "Traseira") + " · Lente " + it.id }
        android.app.AlertDialog.Builder(this).setTitle("Câmeras disponíveis")
            .setSingleChoiceItems(names.toTypedArray(), lenses.indexOfFirst { it.id == currentId }) { dialog, idx ->
                dialog.dismiss()
                if (!capturing && controller?.recording != true) switchTo(lenses[idx].id)
            }.setNegativeButton("Fechar", null).show()
    }

    private fun creativeIntensity(label: String, value: Int, changed: (Int) -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val text = TextView(this@MainActivity).apply { setTextColor(Color.WHITE); this.text = "$label $value%" }
            addView(text)
            addView(SeekBar(this@MainActivity).apply {
                max = 100; progress = value
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                        text.text = "$label $progress%"; if (fromUser) { changed(progress); creativeChanged() }
                    }
                    override fun onStartTrackingTouch(sb: SeekBar) {}
                    override fun onStopTrackingTouch(sb: SeekBar) {}
                })
            })
        }

    private fun showStudioPicker() {
        val sample = cameraGridSample()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)) }
        val list = com.aurora.cam.studio.Looks.ALL
        var dialog: android.app.AlertDialog? = null
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(creativeIntensity("Intensidade Studio", settings.studioLookStrength) { settings.studioLookStrength = it })
        val cats = listOf("Original") + com.aurora.cam.studio.Looks.CATEGORIES
        val catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun fill(category: String) {
            grid.removeAllViews()
            val items = list.filter { if (category == "Original") it.name == "Original" else it.category == category && it.name != "Original" }
            effectGrid.add(grid, items.map { look ->
                com.aurora.cam.studio.EffectPreviewGrid.Tile("cameraLook/${sample?.key}/${look.name}", look.name, look.name == settings.studioLook,
                    render = { sample?.look(look) }, pick = { settings.studioLook = look.name; creativeChanged(); dialog?.dismiss() })
            }, rows = 3)
        }
        for (cat in cats) catRow.addView(chip(cat, false) { fill(cat) }, LinearLayout.LayoutParams(-2, dp(48)))
        box.addView(HorizontalScrollView(this).apply { isFillViewport = false; addView(catRow) })
        box.addView(grid)
        fill(list.firstOrNull { it.name == settings.studioLook }?.category ?: "Original")
        dialog = android.app.AlertDialog.Builder(this).setTitle("Filtros Studio · ${list.size - 1}")
            .setView(box).setNeutralButton("Original") { _, _ -> settings.studioLook = "Original"; creativeChanged() }
            .setNegativeButton("Fechar", null).show()
    }

    private fun updateLiveButton() {
        val on = settings.livePhoto && controller?.liveActive == true
        btnLive.text = if (on) "◉ Live" else "○ Live"
        btnLive.contentDescription = if (on) "Live Photo ativa" else "Live Photo desativada"
        btnLive.setTextColor(if (on) com.aurora.cam.ui.Y2K.PINK else Color.WHITE)
        if (settings.livePhoto && mode == Mode.PHOTO && controller?.liveActive == false)
            status("Live Photo não suportada nesta lente", 2500)
    }

    private fun gridLabel() = when (settings.grid) { 0 -> "▦ Off"; 1 -> "▦ 3x3"; else -> "▦ 4x4" }

    private fun switchTo(id: String) {
        if (id == currentId) return
        currentId = id
        settings.lastCameraId = id
        reopen()
    }

    private fun buildModeRow() {
        modeRow.removeAllViews()
        for (m in Mode.entries) {
            val tv = TextView(this).apply {
                text = m.label
                setTextColor(if (m == mode) com.aurora.cam.ui.Y2K.PINK else Color.WHITE)
                textSize = 14f
                setTypeface(typeface, if (m == mode) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                setPadding(dp(16), 0, dp(16), 0)
                minWidth = dp(72)
                gravity = Gravity.CENTER
                isSelected = m == mode
                background = getDrawable(R.drawable.menu_control)
                contentDescription = "Modo ${m.label}"
                setOnClickListener { selectMode(m) }
            }
            modeRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginEnd = dp(4) })
            if (m == mode) tv.post {
                val scroll = requireViewById<HorizontalScrollView>(R.id.modeScroll)
                scroll.smoothScrollTo((tv.left + tv.width / 2 - scroll.width / 2).coerceAtLeast(0), 0)
            }
        }
    }

    private fun selectMode(m: Mode) {
        if (m == mode || capturing || controller?.recording == true) return
        mode = m
        invalidateCreativePreview()
        refreshCreativeControls()
        buildModeRow()
        overlay.setPeaking(null)
        reconfigure()
    }

    private fun chip(label: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 12f
        setTextColor(Color.WHITE); if (selected) typeface = android.graphics.Typeface.DEFAULT_BOLD
        background = getDrawable(R.drawable.chip)
        isSelected = selected
        gravity = Gravity.CENTER
        setPadding(dp(12), 0, dp(12), 0)
        minWidth = dp(48)
        setOnClickListener { onClick() }
    }

    private val zoomStops = ArrayList<Pair<Float, TextView>>()

    /** Botões de zoom (0.6x/1x/2x…) + lentes extras que o fabricante expõe com ID próprio. */
    private fun buildZoomRow() {
        val c = controller ?: return
        zoomRow.removeAllViews()
        zoomStops.clear()
        val r = c.info.zoomRange
        val stops = ArrayList<Float>()
        if (r.lower < 0.95f) stops += r.lower
        stops += 1f
        if (r.upper >= 2f) stops += 2f
        if (r.upper >= 5f) stops += 5f
        if (r.upper >= 10f) stops += 10f
        for (z in stops) {
            val label = if (z < 1f) "%.1f".format(z) else "${z.toInt()}x"
            val tv = chip(label, abs(c.zoom - z) < 0.05f) {
                c.zoom = z; c.refresh(); highlightZoom()
            }
            zoomRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginEnd = dp(6) })
            zoomStops += z to tv
        }
        // lentes físicas separadas (ultra-wide, macro…) com o mesmo lado
        val cur = c.info
        val broken = settings.brokenIds
        val others = cameras.filter { it.isFront == cur.isFront && it.id !in broken }
        if (others.size > 1) {
            val mainFov = others.first().fovDeg
            for (o in others) {
                val name = when {
                    o === others.first() -> "Principal"
                    o.fovDeg > mainFov + 15 -> "UW"
                    o.fovDeg in 1f..(mainFov - 10) -> "Tele"
                    o.minFocusDist > 15f -> "Macro"
                    else -> "Lente ${o.id}"
                }
                val tv = chip(name, o.id == cur.id) { switchTo(o.id) }
                zoomRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginEnd = dp(6) })
            }
        }
    }

    private fun highlightZoom() {
        val c = controller ?: return
        for ((z, tv) in zoomStops) {
            val sel = abs(c.zoom - z) < 0.05f
            tv.isSelected = sel
            tv.setTextColor(Color.WHITE)
        }
    }

    // ------------------------------------------------------------------ brilho (FOTO / NOITE)

    private fun currentEvTenths() = when (mode) {
        Mode.NIGHT -> settings.nightEvTenths
        Mode.PHOTO, Mode.PORTRAIT -> settings.photoEvTenths
        else -> 0
    }

    // ------------------------------------------------------------------ barras do sistema

    /**
     * No Android 15 o app desenha atrás da barra de status/navegação: empurra os controles
     * para baixo da barra de notificação (e do recorte da câmera) e para cima da navegação.
     */
    private fun applySystemInsets() {
        val root = requireViewById<View>(R.id.root)
        val top = requireViewById<View>(R.id.topBar)
        val pc = requireViewById<View>(R.id.previewContainer)
        val bottom = requireViewById<View>(R.id.bottomArea)
        val beautyP = requireViewById<View>(R.id.beautyPanel)
        val settingsPage = requireViewById<View>(R.id.settingsPanel)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val b = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            (top.layoutParams as FrameLayout.LayoutParams).topMargin = b.top
            top.setPadding(dp(8) + b.left, 0, dp(8) + b.right, 0)
            (pc.layoutParams as FrameLayout.LayoutParams).topMargin = dp(64) + b.top
            bottom.setPadding(b.left, 0, b.right, dp(12) + b.bottom)
            (beautyP.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(150) + b.bottom
            settingsPage.setPadding(b.left, b.top, b.right, b.bottom)
            top.requestLayout(); pc.requestLayout(); beautyP.requestLayout()
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(root)
    }

    // ------------------------------------------------------------------ desfoque (RETRATO)

    private var blurRow: LinearLayout? = null
    private var depthRow: LinearLayout? = null
    /** Categoria aberta no catálogo de maquiagem. */
    private var beautyCat = 0
    private val effectGrid by lazy { com.aurora.cam.studio.EffectPreviewGrid(this, scope) }
    private var beautyGridSample: com.aurora.cam.studio.PreviewSample? = null
    private fun cameraGridSample(): com.aurora.cam.studio.PreviewSample? {
        if (!preview.isAvailable || preview.width < 1 || preview.height < 1) return null
        val scale = minOf(1f, 256f / maxOf(preview.width, preview.height))
        val raw = preview.getBitmap((preview.width * scale).toInt().coerceAtLeast(1), (preview.height * scale).toInt().coerceAtLeast(1)) ?: return null
        return try { com.aurora.cam.studio.PreviewSample.of(raw) } finally { raw.recycle() }
    }

    private fun setupBlurRow() {
        val visible = mode == Mode.PORTRAIT
        if (blurRow == null) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = getDrawable(R.drawable.panel); setPadding(dp(12), 0, dp(12), 0)
            }
            val icon = TextView(this).apply { text = "◐"; textSize = 18f; setTextColor(com.aurora.cam.ui.Y2K.PINK) }
            val value = TextView(this).apply { textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.END; typeface = android.graphics.Typeface.MONOSPACE }
            val sb = SeekBar(this).apply {
                max = 100; progress = settings.portraitBlur
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, f: Boolean) {
                        value.text = "f/" + "%.1f".format(16f - 14.6f * p / 100f)   // como abertura de lente
                        if (f) { settings.portraitBlur = p; controller?.livePreview?.portrait = p / 100f }
                    }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }
            value.text = "f/" + "%.1f".format(16f - 14.6f * settings.portraitBlur / 100f)
            row.addView(icon)
            row.addView(sb, LinearLayout.LayoutParams(0, dp(40), 1f))
            row.addView(value, LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT))
            val parent = evRow.parent as LinearLayout
            parent.addView(row, parent.indexOfChild(evRow) + 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply {
                marginStart = dp(24); marginEnd = dp(24); bottomMargin = dp(4)
            })
            blurRow = row
            // Profundidade: 0 = fundo todo igual; 100 = desfoque cresce com a distância da pessoa
            val drow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = getDrawable(R.drawable.panel); setPadding(dp(12), 0, dp(12), 0)
            }
            val dIcon = TextView(this).apply { text = "⛰"; textSize = 16f; setTextColor(com.aurora.cam.ui.Y2K.PINK) }
            val dVal = TextView(this).apply { textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.END }
            fun dText(p: Int) = "Prof. $p%"
            dVal.text = dText(settings.portraitDepth)
            val dsb = SeekBar(this).apply {
                max = 100; progress = settings.portraitDepth
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, f: Boolean) {
                        dVal.text = dText(p)
                        if (f) { settings.portraitDepth = p; controller?.livePreview?.portraitDepth = p / 100f }
                    }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }
            drow.addView(dIcon)
            drow.addView(dsb, LinearLayout.LayoutParams(0, dp(40), 1f))
            drow.addView(dVal, LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT))
            parent.addView(drow, parent.indexOfChild(row) + 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply {
                marginStart = dp(24); marginEnd = dp(24); bottomMargin = dp(4)
            })
            depthRow = drow
        }
        depthRow?.visibility = if (visible) View.VISIBLE else View.GONE
        blurRow?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun setupEvRow() {
        val c = controller ?: return
        val visible = mode.burst && c.info.evRange.upper > c.info.evRange.lower
        evRow.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) { c.userEvSteps = 0; return }
        // faixa -2..+2 EV em décimos
        evSeek.setOnSeekBarChangeListener(null)
        evSeek.max = 40
        evSeek.progress = currentEvTenths() + 20
        applyEv(currentEvTenths(), refresh = true)
        evSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, v: Int, fromUser: Boolean) {
                if (fromUser) applyEv(v - 20, refresh = true)
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        val reset = View.OnClickListener {
            val def = if (mode == Mode.NIGHT) -3 else 0
            evSeek.progress = def + 20
            applyEv(def, refresh = true)
        }
        evValue.setOnClickListener(reset)
        requireViewById<TextView>(R.id.evIcon).setOnClickListener(reset)
    }

    private fun applyEv(tenths: Int, refresh: Boolean) {
        val c = controller ?: return
        if (mode == Mode.NIGHT) settings.nightEvTenths = tenths else if (mode == Mode.PHOTO || mode == Mode.PORTRAIT) settings.photoEvTenths = tenths
        c.userEvSteps = (tenths / 10f / c.info.evStep).roundToInt()
        evValue.text = if (tenths == 0) "0 EV" else "%+.1f".format(tenths / 10f)
        if (refresh) c.refresh()
    }

    // ------------------------------------------------------------------ PRO

    private enum class ProParam(val label: String) { ISO("ISO"), SHUTTER("S"), FOCUS("F"), WB("WB"), EV("EV") }
    private var proSel = ProParam.ISO
    private val shutterStops = listOf(
        1_000_000_000L / 8000, 1_000_000_000L / 4000, 1_000_000_000L / 2000, 1_000_000_000L / 1000,
        1_000_000_000L / 500, 1_000_000_000L / 250, 1_000_000_000L / 125, 1_000_000_000L / 60,
        1_000_000_000L / 30, 1_000_000_000L / 15, 1_000_000_000L / 8, 1_000_000_000L / 4,
        500_000_000L, 1_000_000_000L, 2_000_000_000L, 4_000_000_000L, 8_000_000_000L,
        15_000_000_000L, 30_000_000_000L,
    )
    private val wbModes = listOf(
        CameraMetadata.CONTROL_AWB_MODE_AUTO to "Auto",
        CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT to "Sol",
        CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT to "Nublado",
        CameraMetadata.CONTROL_AWB_MODE_SHADE to "Sombra",
        CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT to "Fluoresc.",
        CameraMetadata.CONTROL_AWB_MODE_WARM_FLUORESCENT to "Fluor. quente",
        CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT to "Incand.",
        CameraMetadata.CONTROL_AWB_MODE_TWILIGHT to "Crepúsculo",
    )

    private var proPresetRow: LinearLayout? = null
    private var proPresetName = ""
    private var presetAppliedController: CameraController? = null

    /** Fileira "✦ Presets de cena" + "🎞 Filme" no topo do painel Pro. */
    private fun ensureProPresetRow() {
        if (proPresetRow != null) { refreshProPresetRow(); return }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(4)) }
        proPanel.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            addView(row)
        }, 0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        proPresetRow = row
        refreshProPresetRow()
    }

    private fun refreshProPresetRow() {
        val row = proPresetRow ?: return
        row.removeAllViews()
        com.aurora.cam.studio.FilmLuts.init(this)
        val filmName = com.aurora.cam.studio.FilmLuts.ALL.getOrNull(settings.proFilm)?.name ?: "Nenhum"
        row.addView(chip("✦ " + (proPresetName.ifEmpty { "Presets de cena" }), proPresetName.isNotEmpty()) { showScenePresets() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginEnd = dp(6) })
        row.addView(chip("🎞 $filmName", settings.proFilm >= 0) { showFilmPicker() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)))
    }

    private fun applyRememberedScene(c: CameraController) {
        val scene = com.aurora.cam.camera.ProPresets.SCENES.firstOrNull { it.name == proPresetName } ?: return
        val r = com.aurora.cam.camera.ProPresets.compute(scene, c.info)
        if (c.info.manualSensor) { c.pro.iso = r.iso; c.pro.exposureNs = r.exposureNs } else c.pro.evSteps = r.evSteps
        if (r.awb in c.info.awbModes) c.pro.awbMode = r.awb
        presetAppliedController = c
        c.refresh()
    }

    private fun showScenePresets() {
        val c = controller ?: return
        val cats = com.aurora.cam.camera.ProPresets.CATEGORIES
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(6), dp(14), dp(6)) }
        var dlg: android.app.AlertDialog? = null
        for (cat in cats) {
            box.addView(TextView(this).apply { text = cat.uppercase(); textSize = 11f; setTextColor(Color.rgb(255, 79, 184)); letterSpacing = 0.08f; setPadding(0, dp(10), 0, dp(4)) })
            for (s in com.aurora.cam.camera.ProPresets.SCENES.filter { it.cat == cat }) {
                val r = com.aurora.cam.camera.ProPresets.compute(s, c.info)
                box.addView(TextView(this).apply {
                    text = "${s.name}\nISO ${r.iso} · ${CameraInfo.fmtExposure(r.exposureNs)}${if (r.note.isNotEmpty()) " · " + r.note else ""}"
                    textSize = 13f; setTextColor(Color.WHITE); setPadding(dp(4), dp(8), dp(4), dp(8))
                    setOnClickListener {
                        if (c.info.manualSensor) { c.pro.iso = r.iso; c.pro.exposureNs = r.exposureNs } else c.pro.evSteps = r.evSteps
                        if (r.awb in c.info.awbModes) c.pro.awbMode = r.awb
                        proPresetName = s.name
                        settings.scenePreset = s.name
                        presetAppliedController = c
                        if (mode != Mode.PRO) selectMode(Mode.PRO) else { c.refresh(); buildProParams(); refreshProPresetRow() }
                        refreshCreativeControls()
                        status("${s.name}: ISO ${r.iso} · ${CameraInfo.fmtExposure(r.exposureNs)}", 2500)
                        dlg?.dismiss()
                    }
                })
            }
        }
        box.addView(TextView(this).apply { text = "Valores de brilho de cada cena: tabela de exposição (EV a ISO 100) usada em fotometria. ISO e velocidade calculados para a lente deste aparelho."
            textSize = 11f; setTextColor(Color.GRAY); setPadding(0, dp(10), 0, 0) })
        dlg = android.app.AlertDialog.Builder(this).setTitle("Presets de cena (Pro)").setView(android.widget.ScrollView(this).apply { addView(box) })
            .setNeutralButton("Voltar ao automático") { _, _ -> c.pro.iso = null; c.pro.exposureNs = null; c.pro.awbMode = CameraMetadata.CONTROL_AWB_MODE_AUTO; c.pro.evSteps = 0; c.refresh(); proPresetName = ""; settings.scenePreset = ""; presetAppliedController = null; if (mode == Mode.PRO) buildProParams(); refreshProPresetRow(); refreshCreativeControls() }
            .show()
    }

    private fun showFilmPicker() {
        creativeGroup = 0
        val sample = cameraGridSample()
        val all = com.aurora.cam.studio.FilmLuts.ALL
        val groups = com.aurora.cam.studio.FilmLuts.groups
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)) }
        box.addView(creativeIntensity("Intensidade filme", settings.proFilmStrength) { settings.proFilmStrength = it })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var dialog: android.app.AlertDialog? = null
        for (group in groups) list.addView(chip(group, false) {
            dialog?.dismiss()
            effectGrid.filmDialog(group, all.filter { com.aurora.cam.studio.FilmLuts.group(it) == group }, settings.proFilm, sample) { entry ->
                settings.proFilm = entry.i; creativeChanged(); status("Filme: ${entry.name}", 1500)
            }
        }, LinearLayout.LayoutParams(-1, dp(48)))
        box.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, dp(320)))
        dialog = android.app.AlertDialog.Builder(this).setTitle("Filmes reais (${all.size})").setView(box)
            .setNeutralButton("Nenhum") { _, _ -> settings.proFilm = -1; creativeChanged() }
            .setNegativeButton("Fechar", null).show()
    }

    private fun buildProParams() {
        val c = controller ?: return
        ensureProPresetRow()
        proParams.removeAllViews()
        for (p in ProParam.entries) {
            val enabled = when (p) {
                ProParam.ISO, ProParam.SHUTTER -> c.info.manualSensor
                ProParam.FOCUS -> c.info.minFocusDist > 0f
                ProParam.EV -> c.info.evRange.upper > c.info.evRange.lower
                ProParam.WB -> true
            }
            val tv = TextView(this).apply {
                text = "${p.label}\n${proValueLabel(p)}"
                gravity = Gravity.CENTER
                textSize = 11f
                setTextColor(if (!enabled) Color.GRAY else if (p == proSel) com.aurora.cam.ui.Y2K.PINK else Color.WHITE)
                setOnClickListener { if (enabled) { proSel = p; buildProParams() } }
            }
            proParams.addView(tv, LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        val selEnabled = when (proSel) {
            ProParam.ISO, ProParam.SHUTTER -> c.info.manualSensor
            else -> true
        }
        proSeek.isEnabled = selEnabled
        proSeek.setOnSeekBarChangeListener(null)
        when (proSel) {
            ProParam.ISO -> {
                proSeek.max = 100
                val iso = c.pro.iso
                proSeek.progress = if (iso == null) 0 else
                    (100 * ln(iso.toFloat() / c.info.isoRange.lower) / ln(c.info.isoRange.upper.toFloat() / c.info.isoRange.lower)).roundToInt()
            }
            ProParam.SHUTTER -> {
                val stops = validShutterStops(c)
                proSeek.max = max(0, stops.size - 1)
                val e = c.pro.exposureNs
                proSeek.progress = if (e == null) stops.size / 2 else stops.indexOfFirst { it >= e }.coerceAtLeast(0)
            }
            ProParam.FOCUS -> {
                proSeek.max = 100
                proSeek.progress = c.pro.focusDiopters?.let { (100 * it / c.info.minFocusDist).roundToInt() } ?: 0
            }
            ProParam.WB -> {
                val avail = wbModes.filter { it.first in c.info.awbModes }
                proSeek.max = max(0, avail.size - 1)
                proSeek.progress = avail.indexOfFirst { it.first == c.pro.awbMode }.coerceAtLeast(0)
            }
            ProParam.EV -> {
                proSeek.max = c.info.evRange.upper - c.info.evRange.lower
                proSeek.progress = c.pro.evSteps - c.info.evRange.lower
            }
        }
        proValue.text = proValueLabel(proSel)
        proAuto.isSelected = isAuto(proSel)
        proAuto.setTextColor(Color.WHITE)
        proAuto.setOnClickListener {
            when (proSel) {
                ProParam.ISO -> c.pro.iso = null
                ProParam.SHUTTER -> c.pro.exposureNs = null
                ProParam.FOCUS -> c.pro.focusDiopters = null
                ProParam.WB -> c.pro.awbMode = CameraMetadata.CONTROL_AWB_MODE_AUTO
                ProParam.EV -> c.pro.evSteps = 0
            }
            c.refresh()
            buildProParams()
        }
        proSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, v: Int, fromUser: Boolean) {
                if (!fromUser) return
                when (proSel) {
                    ProParam.ISO -> {
                        val r = c.info.isoRange
                        c.pro.iso = (r.lower * (r.upper.toFloat() / r.lower).pow(v / 100f)).roundToInt()
                    }
                    ProParam.SHUTTER -> c.pro.exposureNs = validShutterStops(c).getOrNull(v)
                    ProParam.FOCUS -> c.pro.focusDiopters = c.info.minFocusDist * v / 100f
                    ProParam.WB -> wbModes.filter { it.first in c.info.awbModes }.getOrNull(v)?.let { c.pro.awbMode = it.first }
                    ProParam.EV -> c.pro.evSteps = v + c.info.evRange.lower
                }
                c.refresh()
                proValue.text = proValueLabel(proSel)
                proAuto.isSelected = false
                proAuto.setTextColor(Color.WHITE)
                (proParams.getChildAt(proSel.ordinal) as? TextView)?.text = "${proSel.label}\n${proValueLabel(proSel)}"
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
    }

    private fun validShutterStops(c: CameraController): List<Long> {
        val r = c.info.expRange
        val list = shutterStops.filter { it >= r.lower && it <= r.upper }.toMutableList()
        if (list.isEmpty() || list.last() < r.upper * 0.9) list += r.upper
        return list
    }

    private fun isAuto(p: ProParam): Boolean {
        val c = controller ?: return true
        return when (p) {
            ProParam.ISO -> c.pro.iso == null
            ProParam.SHUTTER -> c.pro.exposureNs == null
            ProParam.FOCUS -> c.pro.focusDiopters == null
            ProParam.WB -> c.pro.awbMode == CameraMetadata.CONTROL_AWB_MODE_AUTO
            ProParam.EV -> c.pro.evSteps == 0
        }
    }

    private fun proValueLabel(p: ProParam): String {
        val c = controller ?: return ""
        return when (p) {
            ProParam.ISO -> c.pro.iso?.toString() ?: "Auto"
            ProParam.SHUTTER -> c.pro.exposureNs?.let { CameraInfo.fmtExposure(it) } ?: "Auto"
            ProParam.FOCUS -> c.pro.focusDiopters?.let { if (it < 0.01f) "∞" else "%.2fm".format(1f / it) } ?: "AF"
            ProParam.WB -> wbModes.firstOrNull { it.first == c.pro.awbMode }?.second ?: "Auto"
            ProParam.EV -> "%+.1f".format(c.pro.evSteps * c.info.evStep)
        }
    }

    // ------------------------------------------------------------------ configurações

    private fun showSettings() {
        settingsContent.removeAllViews()
        settingsTabs.removeAllViews()
        settingsCategoryButtons.clear()
        settingsCategoryHeadings.clear()
        section("Foto (luz e qualidade)")
        toggle("Fusao HDR+ de varios disparos (opcional)", settings.photoFusion) { settings.photoFusion = it }
        note("Desligada por padrao: a foto usa somente um quadro. O estabilizador pode selecionar o melhor de uma rajada curta, sem misturar imagens. Ligue a fusao apenas se quiser HDR+ multi-frame.")
        toggle("Luz automática por ambiente", settings.autoLight) {
            settings.autoLight = it
            controller?.resetAutoLight()
        }
        note("A luz da prévia orienta a exposição: luz forte, interna, mista, contraluz ou pouca luz. A estimativa é local; o controle de EV continua manual e a luz automática pode ser desligada. Pro/RAW não são alterados.")
        toggle("Tons naturais de pele", settings.naturalSkinTone) { settings.naturalSkinTone = it }
        note("Preserva cada cor de pele sem clarear, uniformizar ou identificar pessoas. A câmera corrige um pequeno desvio de luz só quando o cenário dá evidência consistente; mantém luz colorida/mista. Funciona offline na foto, sem analise antes do disparo; não altera Pro/RAW.")
        slider("Quadros do HDR+ (quando ligado)", 2, 15, settings.hdrFrames, { "$it" }) { settings.hdrFrames = it }
        slider("Proteção de altas luzes", 0, 20, settings.hdrUnderTenths, { "-%.1f EV".format(it / 10f) }) { settings.hdrUnderTenths = it }
        slider("Levantar sombras", 0, 100, settings.shadowLift, { "$it%" }) { settings.shadowLift = it }
        slider("Nitidez", 0, 100, settings.sharpen, { "$it%" }) { settings.sharpen = it }
        slider("Saturação", 80, 140, settings.saturation, { "$it%" }) { settings.saturation = it }
        slider("Fusão HDR+ (anti-fantasma ↔ menos ruído)", 50, 200, settings.ghostRobustness, { "$it%" }) { settings.ghostRobustness = it }
        toggle("Usar redução de ruído do ISP também", settings.ispNoiseReduction) { settings.ispNoiseReduction = it }
        toggle("Salvar também a foto original (comparação)", settings.saveOriginal) { settings.saveOriginal = it }

        note("Gestos na previa: cima/baixo alternam filtros do catalogo escolhido; esquerda abre presets de cena; direita abre lentes. Filme e Studio possuem intensidades independentes. Os efeitos aparecem numa previa ao vivo de baixa resolucao e sao aplicados na foto; RAW e video continuam originais.")
        section("Live Photo")
        toggle("Live Photo (1,5 s antes + 1,5 s depois)", settings.livePhoto) { settings.livePhoto = it; reconfigure() }
        note("Vídeo em ~1080p revelado com o mesmo processamento da foto: redução de ruído juntando quadros vizinhos, HDR local, cor e nitidez da foto, brilho uniforme. A foto aparece na hora; o vídeo é anexado alguns segundos depois (formato Motion Photo). Com o estabilizador ligado, o vídeo também é estabilizado (corte de ~9% nas bordas).")

        section("Estabilizador")
        toggle("Estabilizador forte (para mãos que tremem)", settings.stabilizer) { settings.stabilizer = it }
        note("Tire a foto sem precisar manter a mão imóvel. O botão dispara imediatamente, usa exposições curtas e estabilização óptica quando disponível, escolhe o quadro mais nítido da rajada curta e descarta os borrados. Na pouca luz, pode haver mais ruído para evitar borrão. O modo Noite apoiado continua permitindo exposições longas.")

        section("Noite")
        slider("Quadros no modo Noite (HDR+)", 4, 30, settings.nightFrames, { "$it" }) { settings.nightFrames = it }
        note("Com o celular apoiado ou em tripé, o app detecta pelo giroscópio e usa exposições de até 1 s por quadro.")

        section("PRO")
        toggle("Salvar RAW (DNG) junto", settings.saveRaw) { settings.saveRaw = it; reconfigure() }
        toggle("Resolução máxima do sensor (ex.: 50 MP)", settings.proHighRes) { settings.proHighRes = it; reconfigure() }
        toggle("Histograma", settings.showHistogram) { settings.showHistogram = it }
        toggle("Focus peaking (foco manual)", settings.focusPeaking) { settings.focusPeaking = it }

        section("Vídeo")
        val c = controller
        val sizes = c?.info?.videoSizes()?.map { it.height } ?: listOf(2160, 1080)
        choice("Resolução", sizes.map { "${it}p" }, sizes.indexOf(settings.videoRes).coerceAtLeast(0)) {
            settings.videoRes = sizes[it]; if (mode == Mode.VIDEO) reconfigure()
        }
        choice("Quadros por segundo", listOf("30", "60"), if (settings.videoFps == 60) 1 else 0) {
            settings.videoFps = if (it == 1) 60 else 30; if (mode == Mode.VIDEO) reconfigure()
        }
        toggle("Processamento Aurora (GPU): qualidade de foto no vídeo", settings.videoProcessing) {
            settings.videoProcessing = it; if (mode == Mode.VIDEO) reconfigure()
        }
        note("Cada quadro passa por redução de ruído temporal (quadros anteriores alinhados, sem fantasma), HDR local, cor, contraste e nitidez iguais aos da foto, e pelo estabilizador digital (se o Estabilizador forte estiver ligado; corte de ~16%). Se a GPU não aguentar no seu aparelho, desligue para gravar no modo direto.")
        toggle("HDR de vídeo (protege céu e luzes)", settings.videoHdr) {
            settings.videoHdr = it; controller?.applyVideoParams(); if (mode == Mode.VIDEO) controller?.refresh()
        }
        slider("Redução de ruído do vídeo", 0, 90, settings.videoDenoise, { "$it%" }) {
            settings.videoDenoise = it; controller?.applyVideoParams()
        }
        toggle("HEVC (H.265) — arquivos menores", settings.videoHevc) { settings.videoHevc = it }
        toggle("Estabilização eletrônica", settings.videoStab) { settings.videoStab = it; if (mode == Mode.VIDEO) reconfigure() }
        toggle("Super estável (recorte maior, para andar/correr)", settings.superSteady) { settings.superSteady = it; controller?.applyVideoParams() }
        toggle("Horizonte travado (vídeo sempre reto)", settings.horizonLock) { settings.horizonLock = it; controller?.applyVideoParams() }
        note("Estabilizador por giroscópio: compensa os 3 giros da mão e a \"gelatina\". Ele se calibra sozinho no primeiro segundo de cada câmera (fica salvo).")

        section("Geral")
        slider("Qualidade JPEG", 80, 100, settings.jpegQuality, { "$it" }) { settings.jpegQuality = it }
        toggle("Som do obturador", settings.shutterSound) { settings.shutterSound = it }
        note("Botões de volume também disparam a foto. Toque longo no preview remove o foco por toque.")

        section("Lentes")
        val hidden = settings.brokenIds
        note(if (hidden.isEmpty()) "Nenhuma lente oculta." else "Lentes ocultas por falharem: ${hidden.joinToString()}")
        if (hidden.isNotEmpty()) choice("Mostrar de novo as lentes ocultas?", listOf("Restaurar"), -1) {
            settings.brokenIds = emptySet(); buildZoomRow(); status("Lentes restauradas", 1500)
        }

        section("Câmeras deste aparelho")
        for (ci in cameras) note(ci.describe())
        note("Memória disponível para o app: ${Runtime.getRuntime().maxMemory() / 1_048_576} MB")

        settingsPanel.visibility = View.VISIBLE
        settingsScroll.post { settingsScroll.scrollTo(0, 0) }
        requireViewById<HorizontalScrollView>(R.id.settingsTabsScroll).scrollTo(0, 0)
    }

    private fun section(t: String) {
        val heading = TextView(this).apply {
            text = t; textSize = 18f
            setTextColor(Y2K.PINK)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(0, dp(22), 0, dp(10))
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        settingsContent.addView(heading)
        settingsCategoryHeadings += heading
        val shortcut = TextView(this).apply {
            text = t.substringBefore(" (")
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = getDrawable(R.drawable.menu_control)
            setPadding(dp(12), 0, dp(12), 0)
            minWidth = dp(64)
            contentDescription = "Ir para: $t"
            setOnClickListener {
                settingsCategoryButtons.forEach { it.isSelected = it === this }
                settingsScroll.smoothScrollTo(0, heading.top.coerceAtLeast(0))
            }
        }
        shortcut.isSelected = settingsCategoryButtons.isEmpty()
        settingsCategoryButtons += shortcut
        settingsTabs.addView(shortcut, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginEnd = dp(8) })
    }

    private fun note(t: String) = settingsContent.addView(TextView(this).apply {
        text = t; textSize = 13f; setTextColor(Color.rgb(208, 196, 225)); setPadding(0, dp(6), 0, dp(6))
    })

    private fun toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
        val sw = Switch(this).apply {
            text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            isChecked = value
            minHeight = dp(48)
            setPadding(0, dp(10), 0, dp(10))
            setOnCheckedChangeListener { _, b -> onChange(b) }
        }
        settingsContent.addView(sw)
    }

    private fun slider(label: String, minV: Int, maxV: Int, value: Int, fmt: (Int) -> String, onChange: (Int) -> Unit) {
        val title = TextView(this).apply {
            text = "$label: ${fmt(value)}"; textSize = 15f; setTextColor(Color.WHITE); setPadding(0, dp(10), 0, 0)
        }
        val sb = SeekBar(this).apply {
            max = maxV - minV
            progress = value - minV
            minHeight = dp(48)
            contentDescription = label
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, f: Boolean) {
                    title.text = "$label: ${fmt(p + minV)}"
                    if (f) onChange(p + minV)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        settingsContent.addView(title)
        settingsContent.addView(sb)
    }

    private fun choice(label: String, options: List<String>, selected: Int, onChange: (Int) -> Unit) {
        settingsContent.addView(TextView(this).apply {
            text = label; textSize = 15f; setTextColor(Color.WHITE); setPadding(0, dp(10), 0, dp(6))
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = ArrayList<TextView>()
        options.forEachIndexed { i, o ->
            val tv = chip(o, i == selected) {
                chips.forEachIndexed { j, t -> t.isSelected = j == i; t.setTextColor(Color.WHITE) }
                onChange(i)
            }
            chips += tv
            row.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginEnd = dp(8) })
        }
        settingsContent.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = true
            addView(row)
        })
    }

    // ------------------------------------------------------------------ beleza / maquiagem

    private fun updateBeautyButton() {
        val on = settings.beauty.enabled
        btnBeauty.setTextColor(if (on) com.aurora.cam.ui.Y2K.PINK else Color.WHITE)
        btnBeauty.alpha = 1f
        btnBeauty.isSelected = on
    }

    private fun labToColor(c: com.aurora.cam.beauty.LabColor): Int {
        val out = IntArray(1)
        com.aurora.cam.beauty.BeautyEngine.fromLab(floatArrayOf(c.l), floatArrayOf(c.a), floatArrayOf(c.b), out)
        return out[0]
    }

    private fun showBeauty() {
        if (beautyPanel.visibility != View.VISIBLE || beautyGridSample == null) beautyGridSample = cameraGridSample()
        val sample = beautyGridSample
        settingsPanel.visibility = View.GONE
        beautyPanel.visibility = View.VISIBLE
        beautyContent.removeAllViews()
        val b = settings.beauty
        val BO = com.aurora.cam.beauty.BeautyOptions
        fun save(nb: com.aurora.cam.beauty.BeautyOptions) {
            val wasOn = settings.beauty.enabled
            settings.beauty = nb; updateBeautyButton()
            controller?.livePreview?.options = nb      // preview ao vivo acompanha os sliders
            if (wasOn != nb.enabled && settings.beautyLive && mode.burst) reconfigure()
        }
        fun title(t: String) = beautyContent.addView(TextView(this).apply {
            text = t.uppercase(); textSize = 11f; setTextColor(com.aurora.cam.ui.Y2K.PINK); letterSpacing = 0.08f
            setPadding(0, dp(12), 0, dp(4))
        })
        fun hint(t: String) = beautyContent.addView(TextView(this).apply {
            text = t; textSize = 11f; setTextColor(Color.rgb(160, 160, 160)); setPadding(0, dp(4), 0, dp(2))
        })
        fun chipRow(items: List<Pair<String, Int?>>, selected: String?, onPick: (String) -> Unit) {
            val sv = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((name, color) in items) {
                val label = when (name) {
                    BO.FROM_PHOTO -> "📷 da foto"
                    "classico" -> "Clássico"
                    "sunburn" -> "Sunburn (W)"
                    "rubor" -> "Rubor (de quem bebeu)"
                    else -> name
                }
                val tv = chip(label, name == selected) { onPick(name) }
                if (color != null) {
                    val dot = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(color); setSize(dp(14), dp(14))
                    }
                    tv.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
                    tv.compoundDrawablePadding = dp(6)
                }
                row.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
            }
            sv.addView(row)
            beautyContent.addView(sv)
        }
        fun bar(label: String, value: Float, onChange: (Float) -> Unit) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val t = TextView(this).apply { text = "$label ${(value * 100).roundToInt()}%"; textSize = 13f; setTextColor(Color.WHITE) }
            val sb = SeekBar(this).apply {
                max = 100; progress = (value * 100).roundToInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar, p: Int, f: Boolean) { if (f) { t.text = "$label $p%"; onChange(p / 100f) } }
                    override fun onStartTrackingTouch(s: SeekBar) {}
                    override fun onStopTrackingTouch(s: SeekBar) {}
                })
            }
            row.addView(t, LinearLayout.LayoutParams(dp(140), ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(sb, LinearLayout.LayoutParams(0, dp(40), 1f))
            beautyContent.addView(row)
        }
        fun colors(map: Map<String, com.aurora.cam.beauty.LabColor>, photo: com.aurora.cam.beauty.LabColor?): List<Pair<String, Int?>> {
            val list = map.map { it.key to labToColor(it.value) as Int? }.toMutableList()
            if (photo != null) list.add(0, BO.FROM_PHOTO to labToColor(photo))
            return list
        }
        fun cur() = settings.beauty

        // ---- look + copiar de foto
        title("Look")
        val presetNames = listOf("Desligado") + BO.PRESETS.keys
        val current = if (!b.enabled) "Desligado" else BO.PRESETS.entries.firstOrNull { it.value == b }?.key
        effectGrid.add(beautyContent, presetNames.map { name ->
            val opt = if (name == "Desligado") b.copy(enabled = false) else BO.PRESETS[name]!!.copy(custom = b.custom)
            com.aurora.cam.studio.EffectPreviewGrid.Tile("beauty/${sample?.key}/$name/${opt.hashCode()}", name, name == current, "Sem rosto",
                render = { sample?.beauty(faceMesh, opt) }, pick = { save(opt); showBeauty() })
        })
        val liveSw = Switch(this).apply {
            text = "Ver ao vivo no preview (IA + GPU)"
            textSize = 14f; setTextColor(Color.WHITE); isChecked = settings.beautyLive
            setOnCheckedChangeListener { _, v -> settings.beautyLive = v; if (mode.burst) reconfigure() }
        }
        beautyContent.addView(liveSw)
        beautyContent.addView(TextView(this).apply {
            text = "📷  Copiar make de uma foto"
            textSize = 14f; setTextColor(Color.BLACK); gravity = Gravity.CENTER
            background = getDrawable(R.drawable.chip); isSelected = true
            setOnClickListener { pickMakeupPhoto() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply { topMargin = dp(8) })
        // ---- looks artísticos
        title("Looks artísticos")
        val MC = com.aurora.cam.beauty.MakeupCatalog
        val curArt = MC.ART_LOOKS.entries.firstOrNull { it.value.copy(custom = null) == b.copy(custom = null) }?.key
        effectGrid.add(beautyContent, MC.ART_LOOKS.keys.map { name ->
            val opt = MC.ART_LOOKS[name]!!.copy(enabled = true, custom = b.custom)
            com.aurora.cam.studio.EffectPreviewGrid.Tile("beauty/${sample?.key}/$name/${opt.hashCode()}", name, name == curArt, "Sem rosto",
                render = { sample?.beauty(faceMesh, opt) }, pick = { save(opt); showBeauty() })
        })

        // ---- catálogo: 10 categorias x 100 opções
        title("Catálogo · 10 categorias × 100")
        val cats = com.aurora.cam.beauty.MakeupCatalog.Cat.values()
        val catSv = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val catRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        cats.forEachIndexed { i, c ->
            val on = MC.amount(b, c) > 0f
            catRow.addView(chip(c.label + if (on && b.enabled) " •" else "", i == beautyCat) { beautyCat = i; showBeauty() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
        }
        catSv.addView(catRow)
        beautyContent.addView(catSv)
        val cat = cats[beautyCat]
        val items = MC.items[cat].orEmpty()
        val selId = if (b.enabled && MC.amount(b, cat) > 0f) MC.selectedId(b, cat) else null
        val selItem = MC.byId(selId)
        val base = if (cur().enabled) cur() else BO.PRESETS["Pele"]!!.copy(custom = cur().custom)
        val none = MC.setAmount(cur(), cat, 0f)
        effectGrid.add(beautyContent, listOf(com.aurora.cam.studio.EffectPreviewGrid.Tile("beauty/${sample?.key}/${none.hashCode()}/none", "Nenhum", selItem == null, "Sem rosto",
            render = { sample?.beauty(faceMesh, none) }, pick = { save(MC.setAmount(cur(), cat, 0f)); showBeauty() })) + items.map { item ->
            val isSel = selItem != null && (item.id == selItem.id ||
                (cat == com.aurora.cam.beauty.MakeupCatalog.Cat.MASCARA && item.color == selItem.color && item.style == cur().mascaraLevel))
            val opt = MC.apply(base, item).copy(enabled = true)
            com.aurora.cam.studio.EffectPreviewGrid.Tile("beauty/${sample?.key}/${item.id}/${opt.hashCode()}", item.name, isSel, "Sem rosto",
                render = { sample?.beauty(faceMesh, opt) }, pick = {
                    val now = if (cur().enabled) cur() else BO.PRESETS["Pele"]!!.copy(custom = cur().custom)
                    save(MC.apply(now, item).copy(enabled = true)); status(item.name, 1200); showBeauty()
                })
        }, rows = 2)
        if (b.enabled && MC.amount(b, cat) > 0f) bar("Intensidade · ${cat.label}", MC.amount(b, cat)) { save(MC.setAmount(cur(), cat, it)) }
        hint("${items.size} opções em ${cat.label} (arraste para o lado). Combine à vontade: cada categoria guarda a sua escolha.")

        if (!b.enabled) {
            hint("Escolha um look ou copie a make de uma foto (print, foto de maquiadora, etc.). Cores calibradas para o seu tom. Barba e bigode são preservados.")
            return
        }
        val cust = b.custom

        title("Pele")
        bar("Suavização", b.smooth) { save(cur().copy(smooth = it)) }
        bar("Manchas/espinhas", b.spots) { save(cur().copy(spots = it)) }
        bar("Textura (poros)", b.texture) { save(cur().copy(texture = it)) }
        bar("Olheiras", b.underEye) { save(cur().copy(underEye = it)) }
        bar("Oleosidade", b.shine) { save(cur().copy(shine = it)) }
        bar("Luz automática (IA)", b.relight) { save(cur().copy(relight = it)) }
        bar("Luz suave 3D", b.softLight) { save(cur().copy(softLight = it)) }
        bar("Glow", b.glow) { save(cur().copy(glow = it)) }
        bar("Aegyo-sal", b.aegyo) { save(cur().copy(aegyo = it)) }

        title("Lip tint")
        chipRow(colors(BO.LIP_COLORS, cust?.lip), b.lipColor) {
            save(cur().copy(lipColor = it, lip = if (cur().lip == 0f) 0.6f else cur().lip)); showBeauty()
        }
        bar("Intensidade", b.lip) { save(cur().copy(lip = it)) }
        bar("Degradê (coreano)", b.lipGradient) { save(cur().copy(lipGradient = it)) }
        bar("Brilho labial", b.gloss) { save(cur().copy(gloss = it)) }

        title("Blush")
        chipRow(colors(BO.BLUSH_COLORS, null) + (if (cust?.blush != null) listOf(BO.FROM_PHOTO to null) else emptyList()), b.blushColor) {
            save(cur().copy(blushColor = it, blush = if (cur().blush == 0f) 0.5f else cur().blush)); showBeauty()
        }
        chipRow(listOf("rubor" to null, "classico" to null, "sunburn" to null), b.blushStyle) {
            save(cur().copy(blushStyle = it, blush = if (cur().blush == 0f) 0.6f else cur().blush)); showBeauty()
        }
        bar("Intensidade", b.blush) { save(cur().copy(blush = it)) }
        if (b.blushStyle == BO.CLASSIC) bar("Mais alto (coreano)", b.blushLift) { save(cur().copy(blushLift = it)) }

        title("Iluminador")
        chipRow(colors(BO.HIGHLIGHT_COLORS, null), b.highlightColor) {
            save(cur().copy(highlightColor = it, highlight = if (cur().highlight == 0f) 0.8f else cur().highlight)); showBeauty()
        }
        bar("Intensidade", b.highlight) { save(cur().copy(highlight = it)) }

        title("Sombra")
        chipRow(colors(BO.SHADOW_COLORS, cust?.shadow), b.shadowColor) {
            save(cur().copy(shadowColor = it, shadow = if (cur().shadow == 0f) 0.5f else cur().shadow)); showBeauty()
        }
        bar("Intensidade", b.shadow) { save(cur().copy(shadow = it)) }

        hint("Dicas para o seu tom (morena média, subtom quente): blush pêssego, coral, terracota ou vinho; iluminador pêssego/dourado (champagne tende a ficar artificial); batom vermelho fechado, tijolo, caramelo ou vinho. Berry e rosa frio podem acinzentar.")
        hint("Ao vivo: versão rápida no preview dos modos FOTO e NOITE. A foto salva recebe a versão completa. Tudo roda no celular, sem internet. Se esquentar ou travar, desligue \"Ver ao vivo\".")
    }

    // ---- copiar make de uma foto
    private val PICK_MAKEUP = 42

    private fun pickMakeupPhoto() {
        val i = if (android.os.Build.VERSION.SDK_INT >= 33) Intent(android.provider.MediaStore.ACTION_PICK_IMAGES)
        else Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
        @Suppress("DEPRECATION")
        try { startActivityForResult(i, PICK_MAKEUP) } catch (_: Exception) {
            @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), PICK_MAKEUP)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_MAKEUP || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        status("Lendo a make da foto…", 0)
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                try {
                    // decodifica com no máximo ~2000 px e respeita a orientação EXIF
                    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
                    var sample = 1
                    while (max(o.outWidth, o.outHeight) / sample > 2000) sample *= 2
                    val bmp = contentResolver.openInputStream(uri)?.use {
                        android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply {
                            inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888; inMutable = true
                        })
                    } ?: return@withContext null
                    val rot = try {
                        contentResolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0
                    } catch (_: Exception) { 0 }
                    val face = faceMesh.detect(bmp, rot) ?: return@withContext "sem rosto" to null
                    val (opts, found) = com.aurora.cam.beauty.BeautyEngine.extract(bmp, face, settings.beauty)
                    bmp.recycle()
                    found to opts
                } catch (e: Throwable) {
                    android.util.Log.e("AuroraBeauty", "copiar make", e)
                    "erro" to null
                }
            }
            when {
                result == null -> status("Não consegui abrir a foto", 2500)
                result.second == null -> status(if (result.first == "sem rosto") "Não encontrei um rosto nessa foto" else "Falha ao ler a make", 2500)
                else -> {
                    settings.beauty = result.second!!; controller?.livePreview?.options = settings.beauty
                    updateBeautyButton()
                    status("Make copiada: ${result.first}", 3000)
                    showBeauty()
                }
            }
        }
    }

    // ------------------------------------------------------------------ teclas / voltar

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if ((keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_CAMERA)
            && settingsPanel.visibility != View.VISIBLE
        ) {
            if (event?.repeatCount == 0) onShutter()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (settingsPanel.visibility == View.VISIBLE) { settingsPanel.visibility = View.GONE; return }
        if (beautyPanel.visibility == View.VISIBLE) { beautyPanel.visibility = View.GONE; return }
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

}
