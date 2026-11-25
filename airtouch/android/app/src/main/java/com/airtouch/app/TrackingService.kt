package com.airtouch.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Display
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Fica ligado com a câmera da frente e entrega o que vê para o GestureEngine. */
class TrackingService : LifecycleService() {

    companion object {
        private const val TAG = "AirTouch"
        private const val CHANNEL = "airtouch_tracking"
        const val ACTION_STOP = "com.airtouch.app.STOP"
        const val ACTION_CALIBRATE = "com.airtouch.app.CALIBRATE"
        const val ACTION_PAUSE = "com.airtouch.app.PAUSE"
        const val ACTION_SETTINGS = "com.airtouch.app.SETTINGS"

        @Volatile
        var running = false

        @Volatile
        var paused = false

        fun start(c: Context) {
            ContextCompat.startForegroundService(c, Intent(c, TrackingService::class.java))
        }

        fun stop(c: Context) = send(c, ACTION_STOP)
        fun calibrate(c: Context) = send(c, ACTION_CALIBRATE)
        fun togglePause(c: Context) = send(c, ACTION_PAUSE)
        fun settingsChanged(c: Context) = send(c, ACTION_SETTINGS)

        private fun send(c: Context, action: String) {
            if (running) c.startService(Intent(c, TrackingService::class.java).setAction(action))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var executor: ExecutorService
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var hand: HandLandmarker? = null
    private var face: FaceLandmarker? = null
    private var engine: GestureEngine? = null
    private var output: Output? = null
    private var display: Display? = null
    private var started = false

    @Volatile
    private var aspect = 0.75f
    private var handTs = 0L
    private var faceTs = 0L
    private var frame = 0L

    // Só manda um quadro novo para a IA quando ela terminou o anterior.
    // Antes todo quadro era convertido e enfileirado, o que deixava tudo travado.
    @Volatile private var handBusySince = 0L
    @Volatile private var faceBusySince = 0L

    override fun onCreate() {
        super.onCreate()
        executor = Executors.newSingleThreadExecutor()
        display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CALIBRATE -> {
                engine?.recalibrate()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                paused = !paused
                engine?.paused = paused
                goForeground()
                return START_NOT_STICKY
            }
            ACTION_SETTINGS -> {
                applySettings()
                return START_NOT_STICKY
            }
        }
        goForeground()
        if (!started) {
            started = true
            try {
                setup()
                running = true
            } catch (e: Throwable) {
                Log.e(TAG, "Falha ao iniciar", e)
                Toast.makeText(this, "Não consegui ligar: ${e.message}", Toast.LENGTH_LONG).show()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "AirTouch", NotificationManager.IMPORTANCE_LOW)
        )
        fun pi(action: String, code: Int) = PendingIntent.getService(
            this, code,
            Intent(this, TrackingService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val open = PendingIntent.getActivity(
            this, 10, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val target = if (Prefs.target(this) == Target.PC) "o computador" else "o celular"
        @Suppress("DEPRECATION")
        val b = Notification.Builder(this, CHANNEL)
            .setContentTitle(if (paused) "AirTouch pausado" else "AirTouch ligado")
            .setContentText("Controlando $target com a câmera da frente")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(open)
            .addAction(0, if (paused) "Continuar" else "Pausar", pi(ACTION_PAUSE, 1))
            .addAction(0, "Desligar", pi(ACTION_STOP, 0))
            .setOngoing(true)
        if (Prefs.mode(this) != Mode.HAND) b.addAction(0, "Recalibrar olhos", pi(ACTION_CALIBRATE, 2))
        val n = b.build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(1, n)
        }
    }

    private fun setup() {
        paused = false
        val target = Prefs.target(this)
        val out: Output = if (target == Target.PC) {
            val host = Prefs.pcHost(this)
            require(host.isNotEmpty()) { "Coloque o endereço do computador no app" }
            PcOutput(host, Prefs.pcCode(this)).also { it.hello() }
        } else {
            requireNotNull(AirAccessibilityService.instance) {
                "Ligue o \"Controle do celular\" (acessibilidade) primeiro"
            }
            PhoneOutput()
        }
        output = out
        val cfg = EngineConfig()
        engine = GestureEngine(out, cfg) { AirAccessibilityService.instance?.showHud(it) }
        applySettings()

        val mode = cfg.mode
        val gpu = Prefs.gpu(this)
        if (mode != Mode.EYES) hand = createHand(gpu)
        if (mode != Mode.HAND) face = createFace(gpu)
        bindCamera()
    }

    private fun applySettings() {
        val cfg = engine?.cfg ?: return
        cfg.mode = Prefs.mode(this)
        cfg.handGain = Prefs.handGain(this)
        cfg.eyeGain = Prefs.eyeGain(this)
        cfg.dwell = Prefs.dwell(this)
        cfg.edgeScroll = Prefs.edgeScroll(this)
        updateScreenShape()
    }

    private fun updateScreenShape() {
        val cfg = engine?.cfg ?: return
        if (output?.isPc == true) {
            cfg.screenHW = 9f / 16f
        } else {
            val s = AirAccessibilityService.instance?.screenPx()
            if (s != null && s[0] > 0) cfg.screenHW = s[1].toFloat() / s[0]
        }
    }

    private fun mapFile(f: File): ByteBuffer =
        FileInputStream(f).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length()) }

    private fun base(f: File, gpu: Boolean): BaseOptions {
        val b = BaseOptions.builder().setModelAssetBuffer(mapFile(f))
        if (gpu) b.setDelegate(Delegate.GPU)
        return b.build()
    }

    private fun createHand(gpu: Boolean): HandLandmarker {
        fun make(useGpu: Boolean): HandLandmarker {
            val opts = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(base(ModelStore.handFile(this), useGpu))
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumHands(1)
                .setMinHandDetectionConfidence(0.6f)
                .setMinTrackingConfidence(0.5f)
                .setResultListener { res, _ -> handBusySince = 0L; onHandResult(res) }
                .setErrorListener { e -> handBusySince = 0L; Log.e(TAG, "mão", e) }
                .build()
            return HandLandmarker.createFromOptions(this, opts)
        }
        return if (gpu) runCatching { make(true) }.getOrElse { make(false) } else make(false)
    }

    private fun createFace(gpu: Boolean): FaceLandmarker {
        fun make(useGpu: Boolean): FaceLandmarker {
            val opts = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(base(ModelStore.faceFile(this), useGpu))
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumFaces(1)
                .setOutputFaceBlendshapes(true)
                .setResultListener { res, _ -> faceBusySince = 0L; onFaceResult(res) }
                .setErrorListener { e -> faceBusySince = 0L; Log.e(TAG, "rosto", e) }
                .build()
            return FaceLandmarker.createFromOptions(this, opts)
        }
        return if (gpu) runCatching { make(true) }.getOrElse { make(false) } else make(false)
    }

    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val a = ImageAnalysis.Builder()
                    .setTargetResolution(Size(480, 640))
                    .setTargetRotation(display?.rotation ?: 0)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                a.setAnalyzer(executor) { analyze(it) }
                analysis = a
                p.unbindAll()
                p.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, a)
            } catch (e: Exception) {
                Log.e(TAG, "Câmera", e)
                Toast.makeText(this, "Erro na câmera: ${e.message}", Toast.LENGTH_LONG).show()
                stopSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyze(image: ImageProxy) {
        try {
            frame++
            // Se você virou o celular, a imagem gira junto (antes o cursor ficava torto deitado)
            val rot = display?.rotation ?: 0
            analysis?.let { if (it.targetRotation != rot) main.post { it.targetRotation = rot } }
            if (frame % 30 == 0L) updateScreenShape()

            val t = SystemClock.uptimeMillis()
            if (handBusySince != 0L && t - handBusySince > 1000) handBusySince = 0L
            if (faceBusySince != 0L && t - faceBusySince > 1000) faceBusySince = 0L
            val runHand = hand != null && handBusySince == 0L
            val runFace = face != null && faceBusySince == 0L && (hand == null || frame % 2 == 0L || !runHand)
            if (!runHand && !runFace) return

            val src = image.toBitmap()
            val m = Matrix()
            m.postRotate(image.imageInfo.rotationDegrees.toFloat())
            // espelho (como selfie) e imagem menor: a IA fica bem mais rápida
            val scale = minOf(1f, 480f / maxOf(src.width, src.height))
            m.postScale(-scale, scale)
            val bmp = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
            if (bmp != src) src.recycle()
            aspect = bmp.width.toFloat() / bmp.height.toFloat()
            val mp = BitmapImageBuilder(bmp).build()
            val now = SystemClock.uptimeMillis()
            if (runHand) hand?.let {
                handTs = if (now <= handTs) handTs + 1 else now
                handBusySince = now
                it.detectAsync(mp, handTs)
            }
            // Com mão e olhos juntos, o rosto roda um quadro sim, outro não (fica mais leve)
            if (runFace) face?.let {
                faceTs = if (now <= faceTs) faceTs + 1 else now
                faceBusySince = now
                it.detectAsync(mp, faceTs)
            }
        } catch (e: Exception) {
            Log.e(TAG, "quadro", e)
        } finally {
            image.close()
        }
    }

    private fun onHandResult(res: HandLandmarkerResult) {
        val e = engine ?: return
        val lm = res.landmarks().firstOrNull()
        val now = SystemClock.uptimeMillis()
        if (lm == null || lm.size < 21) {
            e.onHand(null, aspect, now)
            return
        }
        val a = FloatArray(42)
        for (i in 0 until 21) {
            a[i * 2] = lm[i].x()
            a[i * 2 + 1] = lm[i].y()
        }
        e.onHand(a, aspect, now)
    }

    private fun onFaceResult(res: FaceLandmarkerResult) {
        val e = engine ?: return
        val lm = res.faceLandmarks().firstOrNull()
        val now = SystemClock.uptimeMillis()
        if (lm == null || lm.size < 478) {
            e.onFace(null, 0f, 0f, now)
            return
        }
        val a = FloatArray(478 * 2)
        for (i in 0 until 478) {
            a[i * 2] = lm[i].x()
            a[i * 2 + 1] = lm[i].y()
        }
        var l = 0f
        var r = 0f
        val shapes = res.faceBlendshapes().orElse(null)?.firstOrNull()
        shapes?.forEach {
            when (it.categoryName()) {
                "eyeBlinkLeft" -> l = it.score()
                "eyeBlinkRight" -> r = it.score()
            }
        }
        e.onFace(a, l, r, now)
    }

    override fun onDestroy() {
        running = false
        paused = false
        runCatching { provider?.unbindAll() }
        runCatching { executor.shutdownNow() }
        runCatching { hand?.close() }
        runCatching { face?.close() }
        engine?.shutdown()
        output?.close()
        super.onDestroy()
    }
}
