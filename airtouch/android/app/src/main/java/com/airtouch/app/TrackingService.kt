package com.airtouch.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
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
    private var engine: GestureEngine? = null
    private var output: Output? = null
    private var display: Display? = null
    private var started = false

    @Volatile
    private var aspect = 0.75f
    private var handTs = 0L
    private var frame = 0L

    // Só manda um quadro novo para a IA quando ela terminou o anterior.
    // Antes todo quadro era convertido e enfileirado, o que deixava tudo travado.
    @Volatile private var handBusySince = 0L

    // Bateria: sem mão na frente da câmera por 3 s, a IA olha só ~4 vezes por segundo.
    // Tela apagada ou pausado: a câmera desliga de vez.
    @Volatile private var lastHandAt = 0L
    @Volatile private var lastRunAt = 0L
    private var cameraOn = false
    private val screenRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = updateCamera()
    }

    override fun onCreate() {
        super.onCreate()
        executor = Executors.newSingleThreadExecutor()
        display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        registerReceiver(screenRx, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
        })
    }

    /** Liga a câmera só quando serve para algo (tela acesa e não pausado). */
    private fun updateCamera() {
        if (!started || hand == null) return
        val interactive = getSystemService(PowerManager::class.java).isInteractive
        val want = interactive && !paused
        if (want && !cameraOn) {
            lastHandAt = SystemClock.uptimeMillis()
            bindCamera()
        } else if (!want && cameraOn) {
            cameraOn = false
            runCatching { provider?.unbindAll() }
            engine?.onHands(emptyList(), aspect, SystemClock.uptimeMillis())  // mostra "pausado" / solta toques
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                paused = !paused
                engine?.paused = paused
                goForeground()
                updateCamera()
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
            .setContentText("Controlando $target com o dedo indicador")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(open)
            .addAction(0, if (paused) "Continuar" else "Pausar", pi(ACTION_PAUSE, 1))
            .addAction(0, "Desligar", pi(ACTION_STOP, 0))
            .setOngoing(true)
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

        hand = createHand(Prefs.gpu(this))
        bindCamera()
    }

    private fun applySettings() {
        val cfg = engine?.cfg ?: return
        cfg.reach = Prefs.reach(this)
        cfg.height = Prefs.height(this)
        cfg.pinchMode = Prefs.pinchMode(this)
        cfg.pushMode = Prefs.pushMode(this)
        cfg.remoteMode = Prefs.remoteMode(this)
        cfg.tremor = Prefs.tremor(this)
        updateScreenShape()
    }

    private fun updateScreenShape() {
        val cfg = engine?.cfg ?: return
        if (output?.isPc == true) {
            cfg.screenHW = 9f / 16f
            cfg.dock = GestureEngine.pcDock()
            cfg.rightEdgeBack = false
            cfg.menu = GestureEngine.pcMenu()
        } else {
            val s = AirAccessibilityService.instance?.screenPx()
            if (s != null && s[0] > 0) {
                cfg.screenHW = s[1].toFloat() / s[0]
                // no celular a navegação é pelos gestos de borda (sem botões)
                cfg.dock = emptyList()
                cfg.rightEdgeBack = true
                cfg.menu = GestureEngine.phoneMenu()
            }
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
                .setNumHands(2)
                .setMinHandDetectionConfidence(0.6f)
                .setMinHandPresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .setResultListener { res, _ -> handBusySince = 0L; onHandResult(res) }
                .setErrorListener { e -> handBusySince = 0L; Log.e(TAG, "mão", e) }
                .build()
            return HandLandmarker.createFromOptions(this, opts)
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
                cameraOn = true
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
            if (hand == null || handBusySince != 0L) return
            if (t - lastHandAt > 3000 && t - lastRunAt < 250) return  // ninguém na frente: economiza
            lastRunAt = t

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
            hand?.let {
                handTs = if (now <= handTs) handTs + 1 else now
                handBusySince = now
                it.detectAsync(mp, handTs)
            }
        } catch (e: Exception) {
            Log.e(TAG, "quadro", e)
        } finally {
            image.close()
        }
    }

    private fun onHandResult(res: HandLandmarkerResult) {
        val e = engine ?: return
        val now = SystemClock.uptimeMillis()
        if (res.landmarks().isNotEmpty()) lastHandAt = now
        val hands = res.landmarks().filter { it.size >= 21 }.map { lm ->
            FloatArray(42).also { a ->
                for (i in 0 until 21) {
                    a[i * 2] = lm[i].x()
                    a[i * 2 + 1] = lm[i].y()
                }
            }
        }
        // os mesmos pontos em 3D (metros): medem a dobra real do dedo, sem depender de como a mão está virada
        val worlds = res.worldLandmarks().map { wl ->
            FloatArray(63).also { w ->
                for (i in 0 until minOf(21, wl.size)) {
                    w[i * 3] = wl[i].x()
                    w[i * 3 + 1] = wl[i].y()
                    w[i * 3 + 2] = wl[i].z()
                }
            }
        }
        e.onHands(hands, aspect, now, worlds)
    }

    override fun onDestroy() {
        running = false
        paused = false
        runCatching { unregisterReceiver(screenRx) }
        runCatching { provider?.unbindAll() }
        runCatching { executor.shutdownNow() }
        runCatching { hand?.close() }
        engine?.shutdown()
        output?.close()
        super.onDestroy()
    }
}
