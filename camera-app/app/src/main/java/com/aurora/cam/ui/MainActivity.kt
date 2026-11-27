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
import com.aurora.cam.processing.LiveStabilizer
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
    private lateinit var settingsPanel: ScrollView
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
    private var gyroFast = 1f
    /** Pico recente (~1 s) do tremor: o disparo espera o instante calmo, mas a mão volta a tremer durante o burst. */
    private var gyroPeak = 1f
    private var lastInfoUpdate = 0L

    // ------------------------------------------------------------------ ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)
        applySystemInsets()
        settings = Settings(this)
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
    }

    override fun onPause() {
        sensorManager.unregisterListener(this)
        main.removeCallbacks(analysisLoop)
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
        closeCamera()
        if (preview.isAvailable) openCamera()
    }

    private fun reconfigure() {
        val c = controller ?: return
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
        buildZoomRow()
        proPanel.visibility = if (mode == Mode.PRO) View.VISIBLE else View.GONE
        if (mode == Mode.PRO) buildProParams()
        histogram.visibility = if (settings.showHistogram && mode == Mode.PRO) View.VISIBLE else View.GONE
        btnFlash.visibility = if (c.info.flash) View.VISIBLE else View.INVISIBLE
        btnRatio.text = if (settings.ratio169) "16:9" else "4:3"
        btnRatio.visibility = if (mode == Mode.VIDEO) View.INVISIBLE else View.VISIBLE
        btnTimer.visibility = if (mode == Mode.VIDEO) View.INVISIBLE else View.VISIBLE
        updateShutterIcon()
        setupEvRow()
        setupBlurRow()
        btnLive.visibility = if (mode == Mode.PHOTO) View.VISIBLE else View.INVISIBLE
        updateLiveButton()
        val note = when {
            mode == Mode.VIDEO -> c.videoLabel()
            mode.burst && !c.burstSupported -> "Multi-frame indisponível: usando JPEG"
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
            infoText.text = "${rec}ISO $iso  ${CameraInfo.fmtExposure(max(exp, 1L))}  $focus  $z"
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
        val longExp = (c.pro.exposureNs ?: 0L) > 500_000_000L
        if (longExp) status("Expondo ${CameraInfo.fmtExposure(c.pro.exposureNs!!)}…", 0)
        scope.launch {
            var uri = try { c.captureStill(deviceDeg) } catch (e: Exception) { null }
            // filme real escolhido no modo Pro
            val film = settings.proFilm
            if (uri != null && mode == Mode.PRO && film >= 0) {
                status("Aplicando o filme…", 0)
                val u = uri
                withContext(Dispatchers.Default) { com.aurora.cam.studio.FilmLuts.init(this@MainActivity); com.aurora.cam.studio.FilmLuts.applyToSaved(this@MainActivity, u, film, settings.proFilmStrength / 100f) }
            }
            capturing = false
            shutter.isEnabled = true
            statusText.visibility = View.GONE
            if (uri != null) onSaved(uri) else status("Falha na captura", 2000)
        }
    }

    private fun shootBurst(c: CameraController) {
        capturing = true
        shutter.isEnabled = false
        scope.launch {
            if (settings.stabilizer) waitSteady()
            capturing = false
            if (controller === c) startBurst(c) else shutter.isEnabled = true
        }
    }

    /**
     * Tremor real em rad/s. Com a Live ativa mede o movimento na própria imagem (já
     * descontando o OIS); senão usa o giroscópio.
     */
    private suspend fun measureShake(c: CameraController): Float {
        val gyro = max(sqrt(gyroEnergy), sqrt(gyroPeak) * 0.6f)
        if (!c.liveActive) return gyro
        val px = withContext(Dispatchers.Default) { LiveStabilizer.shakePxPerSec(liveRing.recent(8)) } ?: return gyro
        val rad = c.liveShakeToRad(px)
        return if (rad.isNaN()) gyro else max(rad, gyro * 0.35f)
    }

    /**
     * Estabilizador: em vez de disparar na hora do toque (quando a mão ainda balança),
     * observa o giroscópio e dispara no momento mais firme (máx. ~1,2 s).
     */
    private suspend fun waitSteady() {
        val t0 = SystemClock.uptimeMillis()
        var minSeen = Float.MAX_VALUE
        status("Estabilizando…", 0)
        while (true) {
            val g = gyroFast
            val dt = SystemClock.uptimeMillis() - t0
            if (g < 0.0006f) break                         // já está firme
            if (dt > 150 && g <= minSeen * 1.15f) break     // momento mais calmo até agora
            if (dt > 450) break                              // nunca segura o disparo por muito tempo
            minSeen = min(minSeen, g)
            delay(15)
        }
    }

    private suspend fun startBurst(c: CameraController) {
        val stable = gyroEnergy < 0.0004f
        val wantLive = mode == Mode.PHOTO && settings.livePhoto && c.liveActive
        val live = if (wantLive && !liveBusy) liveRing.begin() else null
        if (wantLive && liveBusy) status("Live anterior ainda revelando: esta sai como foto", 2000)
        val shake = measureShake(c)
        val plan = c.planBurst(stable, shake, settings.stabilizer)
        val frames = Channel<YuvFrame>(Channel.UNLIMITED)
        val metaD = CompletableDeferred<CaptureMeta>()
        val nightish = mode == Mode.NIGHT
        val fp = finishParams(plan.exposureGain, plan.frames, nightish, plan.flash, currentEvTenths() / 10f).copy(face = c.faceNorm())
        val job = BurstJob(
            plan.frames, fp, settings.ghostRobustness / 100f, settings.jpegQuality, metaD, settings.saveOriginal,
            minSharpness = if (!settings.stabilizer || stable) 0f else if (shake > 0.12f) 0.72f else 0.62f,
            beauty = null,   // captura limpa: beleza/make só no editor, com prévia
            portrait = if (mode == Mode.PORTRAIT) settings.portraitBlur / 100f else null,
            portraitDepth = settings.portraitDepth / 100f,
        )

        capturing = true
        pendingJobs++
        shutter.isEnabled = false
        if (settings.shutterSound) sound.play(MediaActionSound.SHUTTER_CLICK)
        flashScreen()
        if (plan.frames > 1) {
            val secs = if (plan.manual) plan.exposureNs * plan.frames / 1e9 else 0.0
            status(if (secs > 1.0) "Segure firme… %.1fs".format(secs) else "Segure firme…", 0)
        }

        val processor = BurstProcessor(contentResolver, cacheDir, if (settings.beauty.enabled || mode == Mode.PORTRAIT) faceMesh else null)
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
                val meta = c.captureBurst(plan, frames, deviceDeg)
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

    private fun finishParams(gain: Float, frames: Int, night: Boolean, flash: Boolean, userEv: Float): FinishParams {
        // brilho escolhido pelo usuário: escurecer desliga o clareamento automático
        val darker = userEv < 0f
        val evScale = 2f.pow(userEv.coerceAtMost(0f))
        val lift = settings.shadowLift / 100f * evScale
        val sharp = settings.sharpen / 100f
        val sat = settings.saturation / 100f
        // com menos quadros sobra mais ruído: levanta menos as sombras
        val noiseFactor = min(1f, sqrt(frames / 8f))
        return when {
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
                gyroEnergy = gyroEnergy * 0.95f + m * 0.05f
                gyroFast = gyroFast * 0.6f + m * 0.4f
                gyroPeak = max(m, gyroPeak * 0.985f)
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
        preview = findViewById(R.id.preview)
        overlay = findViewById(R.id.overlay)
        histogram = findViewById(R.id.histogram)
        infoText = findViewById(R.id.infoText)
        statusText = findViewById(R.id.statusText)
        shutter = findViewById(R.id.shutter)
        thumb = findViewById(R.id.thumb)
        zoomRow = findViewById(R.id.zoomRow)
        modeRow = findViewById(R.id.modeRow)
        proPanel = findViewById(R.id.proPanel)
        proParams = findViewById(R.id.proParams)
        proSeek = findViewById(R.id.proSeek)
        proValue = findViewById(R.id.proValue)
        proAuto = findViewById(R.id.proAuto)
        settingsPanel = findViewById(R.id.settingsPanel)
        settingsContent = findViewById(R.id.settingsContent)
        btnFlash = findViewById(R.id.btnFlash)
        btnTimer = findViewById(R.id.btnTimer)
        btnGrid = findViewById(R.id.btnGrid)
        btnRatio = findViewById(R.id.btnRatio)
        btnSwitch = findViewById(R.id.btnSwitch)
        btnLive = findViewById(R.id.btnLive)
        btnBeauty = findViewById(R.id.btnBeauty)
        beautyPanel = findViewById(R.id.beautyPanel)
        beautyContent = findViewById(R.id.beautyContent)
        evRow = findViewById(R.id.evRow)
        evSeek = findViewById(R.id.evSeek)
        evValue = findViewById(R.id.evValue)
    }

    private fun setupControls() {
        shutter.setOnClickListener { onShutter() }
        // miniatura = galeria interna (abrir, editar, Live, Reels, meu feed)
        thumb.setOnClickListener { startActivity(Intent(this, com.aurora.cam.studio.GalleryActivity::class.java)) }
        thumb.setOnLongClickListener {
            startActivity(Intent(this, com.aurora.cam.studio.StudioActivity::class.java).apply { lastUri?.let { data = it; addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) } })
            true
        }
        findViewById<View>(R.id.btnStudio).setOnClickListener {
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
        }
        overlay.gridMode = settings.grid
        btnGrid.text = gridLabel()
        btnGrid.setOnClickListener {
            settings.grid = (settings.grid + 1) % 3
            overlay.gridMode = settings.grid
            btnGrid.text = gridLabel()
        }
        btnRatio.setOnClickListener {
            settings.ratio169 = !settings.ratio169
            reconfigure()
        }
        findViewById<TextView>(R.id.btnSettings).setOnClickListener { showSettings() }

        val scale = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val c = controller ?: return false
                c.zoom = (c.zoom * d.scaleFactor).coerceIn(c.info.zoomRange.lower, min(c.info.zoomRange.upper, 10f))
                c.refresh()
                highlightZoom()
                return true
            }
        })
        preview.setOnTouchListener { v, ev ->
            scale.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP && !scale.isInProgress && ev.eventTime - ev.downTime < 300) {
                overlay.showFocus(ev.x, ev.y)
                controller?.tapToFocus(ev.x / v.width, ev.y / v.height)
            }
            true
        }
        preview.setOnLongClickListener { controller?.resetTapFocus(); true }
    }

    private fun updateLiveButton() {
        val on = settings.livePhoto && controller?.liveActive == true
        btnLive.text = if (on) "◉ Live" else "○ Live"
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
                gravity = Gravity.CENTER
                setOnClickListener { selectMode(m) }
            }
            modeRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun selectMode(m: Mode) {
        if (m == mode || capturing || controller?.recording == true) return
        mode = m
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
        minWidth = dp(44)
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
            zoomRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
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
                zoomRow.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(6) })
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
        val root = findViewById<View>(R.id.root)
        val top = findViewById<View>(R.id.topBar)
        val pc = findViewById<View>(R.id.previewContainer)
        val bottom = findViewById<View>(R.id.bottomArea)
        val beautyP = findViewById<View>(R.id.beautyPanel)
        val settingsC = findViewById<View>(R.id.settingsContent)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val b = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            (top.layoutParams as FrameLayout.LayoutParams).topMargin = b.top
            top.setPadding(dp(8) + b.left, 0, dp(8) + b.right, 0)
            (pc.layoutParams as FrameLayout.LayoutParams).topMargin = dp(64) + b.top
            bottom.setPadding(b.left, 0, b.right, dp(18) + b.bottom)
            (beautyP.layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(150) + b.bottom
            settingsC.setPadding(dp(20), dp(20) + b.top, dp(20), dp(20) + b.bottom)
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
        findViewById<TextView>(R.id.evIcon).setOnClickListener(reset)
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

    /** Fileira "✦ Presets de cena" + "🎞 Filme" no topo do painel Pro. */
    private fun ensureProPresetRow() {
        if (proPresetRow != null) { refreshProPresetRow(); return }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(4)) }
        proPanel.addView(row, 0, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        proPresetRow = row
        refreshProPresetRow()
    }

    private fun refreshProPresetRow() {
        val row = proPresetRow ?: return
        row.removeAllViews()
        com.aurora.cam.studio.FilmLuts.init(this)
        val filmName = com.aurora.cam.studio.FilmLuts.ALL.getOrNull(settings.proFilm)?.name ?: "Nenhum"
        row.addView(chip("✦ " + (proPresetName.ifEmpty { "Presets de cena" }), proPresetName.isNotEmpty()) { showScenePresets() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)).apply { marginEnd = dp(6) })
        row.addView(chip("🎞 $filmName", settings.proFilm >= 0) { showFilmPicker() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32)))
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
                        c.refresh(); proPresetName = s.name; buildProParams(); refreshProPresetRow()
                        status("${s.name}: ISO ${r.iso} · ${CameraInfo.fmtExposure(r.exposureNs)}", 2500)
                        dlg?.dismiss()
                    }
                })
            }
        }
        box.addView(TextView(this).apply { text = "Valores de brilho de cada cena: tabela de exposição (EV a ISO 100) usada em fotometria. ISO e velocidade calculados para a lente deste aparelho."
            textSize = 11f; setTextColor(Color.GRAY); setPadding(0, dp(10), 0, 0) })
        dlg = android.app.AlertDialog.Builder(this).setTitle("Presets de cena (Pro)").setView(android.widget.ScrollView(this).apply { addView(box) })
            .setNeutralButton("Voltar ao automático") { _, _ -> c.pro.iso = null; c.pro.exposureNs = null; c.pro.awbMode = CameraMetadata.CONTROL_AWB_MODE_AUTO; c.pro.evSteps = 0; c.refresh(); proPresetName = ""; buildProParams(); refreshProPresetRow() }
            .show()
    }

    private fun showFilmPicker() {
        val all = com.aurora.cam.studio.FilmLuts.ALL
        val groups = com.aurora.cam.studio.FilmLuts.groups
        android.app.AlertDialog.Builder(this).setTitle("Filme real (${all.size})").setItems((listOf("Nenhum") + groups).toTypedArray()) { _, g ->
            if (g == 0) { settings.proFilm = -1; refreshProPresetRow(); return@setItems }
            val list = all.filter { com.aurora.cam.studio.FilmLuts.group(it) == groups[g - 1] }
            android.app.AlertDialog.Builder(this).setTitle(groups[g - 1]).setItems(list.map { it.name }.toTypedArray()) { _, i ->
                settings.proFilm = list[i].i; refreshProPresetRow()
                status("Filme: ${list[i].name} (aplicado nas fotos Pro)", 2500)
            }.show()
        }.show()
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
        header("Configurações")
        section("Foto (HDR+ multi-frame)")
        slider("Quadros por foto", 2, 15, settings.hdrFrames, { "$it" }) { settings.hdrFrames = it }
        slider("Proteção de altas luzes", 0, 20, settings.hdrUnderTenths, { "-%.1f EV".format(it / 10f) }) { settings.hdrUnderTenths = it }
        slider("Levantar sombras", 0, 100, settings.shadowLift, { "$it%" }) { settings.shadowLift = it }
        slider("Nitidez", 0, 100, settings.sharpen, { "$it%" }) { settings.sharpen = it }
        slider("Saturação", 80, 140, settings.saturation, { "$it%" }) { settings.saturation = it }
        slider("Fusão (anti-fantasma ↔ menos ruído)", 50, 200, settings.ghostRobustness, { "$it%" }) { settings.ghostRobustness = it }
        toggle("Usar redução de ruído do ISP também", settings.ispNoiseReduction) { settings.ispNoiseReduction = it }
        toggle("Salvar também a foto original (comparação)", settings.saveOriginal) { settings.saveOriginal = it }

        section("Live Photo")
        toggle("Live Photo (1,5 s antes + 1,5 s depois)", settings.livePhoto) { settings.livePhoto = it; reconfigure() }
        note("Vídeo em ~1080p revelado com o mesmo processamento da foto: redução de ruído juntando quadros vizinhos, HDR local, cor e nitidez da foto, brilho uniforme. A foto aparece na hora; o vídeo é anexado alguns segundos depois (formato Motion Photo). Com o estabilizador ligado, o vídeo também é estabilizado (corte de ~9% nas bordas).")

        section("Estabilizador")
        toggle("Estabilizador forte (para mãos que tremem)", settings.stabilizer) { settings.stabilizer = it }
        note("Dispara no momento em que o celular está mais firme, encurta o tempo de cada quadro conforme o tremor medido pelo giroscópio (compensando com mais quadros) e descarta os quadros tremidos antes da fusão. No vídeo, usa a estabilização mais forte que o aparelho oferece.")

        section("Noite")
        slider("Quadros no modo Noite", 4, 30, settings.nightFrames, { "$it" }) { settings.nightFrames = it }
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

        val close = TextView(this).apply {
            text = "Fechar"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            background = getDrawable(R.drawable.chip)
            isSelected = true
            setOnClickListener { settingsPanel.visibility = View.GONE; controller?.applyVideoParams() }
        }
        settingsContent.addView(close, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(24) })
        settingsPanel.visibility = View.VISIBLE
    }

    private fun header(t: String) = settingsContent.addView(TextView(this).apply {
        text = t; textSize = 24f; setTextColor(Color.WHITE); setPadding(0, dp(12), 0, dp(8))
    })

    private fun section(t: String) = settingsContent.addView(TextView(this).apply {
        text = t.uppercase(); textSize = 12f; setTextColor(com.aurora.cam.ui.Y2K.PINK)
        setPadding(0, dp(22), 0, dp(6))
        letterSpacing = 0.08f
    })

    private fun note(t: String) = settingsContent.addView(TextView(this).apply {
        text = t; textSize = 12f; setTextColor(Color.rgb(170, 170, 170)); setPadding(0, dp(6), 0, dp(6))
    })

    private fun toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
        val sw = Switch(this).apply {
            text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            isChecked = value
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
            row.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(8) })
        }
        settingsContent.addView(row)
    }

    // ------------------------------------------------------------------ beleza / maquiagem

    private fun updateBeautyButton() {
        val on = settings.beauty.enabled
        btnBeauty.setTextColor(if (on) com.aurora.cam.ui.Y2K.PINK else Color.WHITE)
        btnBeauty.alpha = if (on) 1f else 0.7f
    }

    private fun labToColor(c: com.aurora.cam.beauty.LabColor): Int {
        val out = IntArray(1)
        com.aurora.cam.beauty.BeautyEngine.fromLab(floatArrayOf(c.l), floatArrayOf(c.a), floatArrayOf(c.b), out)
        return out[0]
    }

    private fun showBeauty() {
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
        chipRow(presetNames.map { it to null }, current) { name ->
            save(if (name == "Desligado") b.copy(enabled = false) else BO.PRESETS[name]!!.copy(custom = b.custom))
            showBeauty()
        }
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
        chipRow(MC.ART_LOOKS.keys.map { it to null }, curArt) { name ->
            save(MC.ART_LOOKS[name]!!.copy(enabled = true, custom = b.custom)); showBeauty()
        }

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
        val gridSv = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = true }
        val grid = android.widget.GridLayout(this).apply { rowCount = 4; orientation = android.widget.GridLayout.VERTICAL }
        fun cell(label: String, color: Int?, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
            text = label; textSize = 9f; maxLines = 2; gravity = Gravity.CENTER_HORIZONTAL
            setTextColor(if (selected) com.aurora.cam.ui.Y2K.PINK else Color.rgb(220, 220, 220))
            val dot = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(color ?: Color.TRANSPARENT); setSize(dp(30), dp(30))
                setStroke(dp(if (selected) 3 else 1), if (selected) com.aurora.cam.ui.Y2K.PINK else Color.argb(90, 255, 255, 255))
            }
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, dot, null, null)
            compoundDrawablePadding = dp(2)
            setOnClickListener { onClick() }
        }
        grid.addView(cell("Nenhum", null, selItem == null) {
            save(MC.setAmount(cur(), cat, 0f)); showBeauty()
        }, android.widget.GridLayout.LayoutParams().apply { width = dp(66); height = dp(62) })
        for (it in items) {
            val isSel = selItem != null && (it.id == selItem.id ||
                (cat == com.aurora.cam.beauty.MakeupCatalog.Cat.MASCARA && it.color == selItem.color && it.style == cur().mascaraLevel))
            grid.addView(cell(it.name, it.rgb or (0xFF shl 24), isSel) {
                val base = if (cur().enabled) cur() else BO.PRESETS["Pele"]!!.copy(custom = cur().custom)
                save(MC.apply(base, it).copy(enabled = true))
                status(it.name, 1200)
                showBeauty()
            }, android.widget.GridLayout.LayoutParams().apply { width = dp(66); height = dp(62) })
        }
        gridSv.addView(grid)
        beautyContent.addView(gridSv)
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
