package com.aurora.cam.music

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.audiofx.Visualizer
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Só existe para o Android deixar o app ver "o que está tocando" (o mesmo acesso que relógios e
 * pulseiras usam). Não lê nem guarda as suas notificações.
 */
class MediaListener : NotificationListenerService()

/**
 * A música que está tocando no celular (Spotify, YouTube Music, Deezer, SoundCloud…), pela sessão de
 * mídia que esses apps publicam junto com a notificação: capa, nome, artista e os controles
 * (voltar, tocar/pausar, pular). O app não usa a conta do Spotify nem baixa a música.
 */
object NowPlaying {
    class Info(val title: String, val artist: String, val art: Bitmap?, val playing: Boolean, val app: String, val durationMs: Long, val positionMs: Long)

    fun hasAccess(ctx: Context): Boolean {
        val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
        return flat.split(":").any { ComponentName.unflattenFromString(it)?.packageName == ctx.packageName }
    }

    fun requestAccess(ctx: Context) {
        ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun controller(ctx: Context): MediaController? = try {
        val msm = ctx.getSystemService(MediaSessionManager::class.java)
        val list = msm?.getActiveSessions(ComponentName(ctx, MediaListener::class.java))
        list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
    } catch (_: SecurityException) { null } catch (_: Exception) { null }

    fun info(ctx: Context): Info? {
        val c = controller(ctx) ?: return null
        val m = c.metadata ?: return null
        val st = c.playbackState
        val app = try { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(c.packageName, 0)).toString() } catch (_: Exception) { c.packageName }
        val pos = st?.let { s -> if (s.state == PlaybackState.STATE_PLAYING) s.position + ((SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed).toLong() else s.position } ?: 0L
        return Info(
            m.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "", m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "",
            m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON),
            st?.state == PlaybackState.STATE_PLAYING, app, m.getLong(MediaMetadata.METADATA_KEY_DURATION), pos)
    }

    fun playPause(ctx: Context) { val c = controller(ctx) ?: return; if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause() else c.transportControls.play() }
    fun next(ctx: Context) { controller(ctx)?.transportControls?.skipToNext() }
    fun prev(ctx: Context) { controller(ctx)?.transportControls?.skipToPrevious() }
}

/**
 * Acompanha a batida em tempo real a partir da energia dos graves (amostras com hora).
 * BPM por autocorrelação dos ataques (preferência suave por ~120) e fase por pente — o mesmo
 * método do detector de arquivos, rodando de novo a cada segundo numa janela de ~8 s.
 */
class BeatTracker(private val rate: Float) {
    private val cap = (rate * 8).toInt()
    private val on = FloatArray(cap); private val tim = DoubleArray(cap)
    private var n = 0; private var head = 0
    private var prevE = 0f; private var lastCalc = 0.0
    @Volatile var bpm = 0f; private set
    @Volatile private var beat0 = 0.0
    @Volatile private var lastOnset = -10.0
    @Volatile var level = 0f; private set
    private var peak = 1e-6f

    fun push(energy: Float, t: Double) {
        val e = ln(1e-6f + energy)
        val o = max(0f, e - prevE); prevE = 0.6f * prevE + 0.4f * e
        on[head] = o; tim[head] = t; head = (head + 1) % cap; n = min(n + 1, cap)
        peak = max(peak * 0.995f, energy); level = (energy / peak).coerceIn(0f, 1f)
        if (o > 0.8f) lastOnset = t
        if (t - lastCalc > 1.0 && n > rate * 4) { lastCalc = t; estimate() }
    }

    private fun series(): FloatArray { val s = FloatArray(n); for (i in 0 until n) s[i] = on[(head - n + i + cap) % cap]; return s }

    private fun estimate() {
        val s = series(); val mean = s.average().toFloat()
        for (i in s.indices) s[i] = max(0f, s[i] - mean)
        val lagMin = max(2, (rate * 60f / 180f).toInt()); val lagMax = (rate * 60f / 70f).toInt() + 1
        if (lagMax >= s.size / 2) return
        val score = FloatArray(lagMax + 2); var best = -1f; var bl = lagMin
        for (lag in lagMin..lagMax) {
            var a = 0f; for (i in lag until s.size) a += s[i] * s[i - lag]
            val b = rate * 60f / lag
            score[lag] = a * exp(-0.5f * (ln(b / 120f) / 0.4f).let { it * it }); if (score[lag] > best) { best = score[lag]; bl = lag }
        }
        if (best <= 0f) return
        var lf = bl.toFloat()
        if (bl in lagMin + 1 until lagMax) { val a = score[bl - 1]; val b = score[bl]; val c = score[bl + 1]; val den = a - 2 * b + c; if (abs(den) > 1e-9f) lf += (0.5f * (a - c) / den).coerceIn(-0.5f, 0.5f) }
        val rough = rate * 60f / lf
        // refinamento por pente: BPM (±3, passo 0,1) e fase juntos — um erro pequeno no BPM
        // vira atraso grande depois de muitas batidas
        val tt = DoubleArray(s.size) { tim[(head - n + it + cap) % cap] }
        val tEnd = tt.last()
        var bestB = rough; var bestPh = 0.0; var bs = -1f
        var cand = rough - 3f
        while (cand <= rough + 3f) {
            val per = 60.0 / cand
            for (k in 0 until 32) {
                val ph = per * k / 32; var sc = 0f
                for (i in s.indices) { if (s[i] <= 0f) continue; val x = (tEnd - tt[i] - ph) / per; val f = x - Math.floor(x); val d = min(f, 1 - f); if (d < 0.07) sc += s[i] * (1f - (d / 0.07).toFloat()) }
                if (sc > bs) { bs = sc; bestB = cand; bestPh = ph }
            }
            cand += 0.1f
        }
        // dobro/metade do andamento (ex.: 198 em vez de 99): traz para a faixa comum de música
        var nb = bestB
        while (nb > 160f) nb /= 2f
        while (nb < 70f) nb *= 2f
        bpm = if (bpm > 0f && abs(nb - bpm) < 3f) 0.6f * bpm + 0.4f * nb else nb
        beat0 = tEnd - bestPh
    }

    /** Hora (no mesmo relógio de [push]) de uma batida qualquer; null sem BPM ainda. */
    fun beatTime(): Double? = if (bpm > 0f) beat0 else null

    /** 0..1: forte logo na batida e caindo até a próxima (um pouquinho adiantado: cobre o atraso da tela). */
    fun pulse(t: Double): Float {
        if (bpm > 0f) { val per = 60.0 / bpm; val f = ((t - beat0) / per + 0.08).let { it - Math.floor(it) }; return exp(-f.toFloat() * 5f) * (0.4f + 0.6f * level) }
        return exp(-((t - lastOnset).toFloat()) * 8f).coerceIn(0f, 1f)
    }
}

/**
 * Batida ao vivo da música que está tocando: lê os graves do som que sai do celular (Visualizer,
 * sessão global) e, se o aparelho não deixar (alguns silenciam essa leitura), escuta pelo microfone.
 */
object LiveBeat {
    @Volatile var tracker: BeatTracker? = null; private set
    private var vis: Visualizer? = null
    private var mic: Thread? = null
    @Volatile private var micOn = false
    private var silentSince = 0L
    private val ui = Handler(Looper.getMainLooper())
    var source = ""; private set

    fun now() = SystemClock.elapsedRealtime() / 1000.0

    /** A batida é lida numa thread própria (nunca na thread da tela). */
    private val beatThread by lazy { android.os.HandlerThread("aurora-beat").apply { start() } }
    private val beatHandler by lazy { Handler(beatThread.looper) }

    fun start(ctx: Context) {
        if (tracker != null || starting) return
        starting = true
        beatHandler.post { try { startOnBeatThread() } finally { starting = false } }
    }
    @Volatile private var starting = false

    private fun startOnBeatThread() {
        if (tracker != null) return
        try {
            val v = Visualizer(0)
            v.captureSize = min(1024, Visualizer.getCaptureSizeRange()[1])
            val rate = Visualizer.getMaxCaptureRate()
            val tr = BeatTracker(rate / 1000f)
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(v: Visualizer?, w: ByteArray?, r: Int) {}
                override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, r: Int) {
                    fft ?: return
                    var e = 0f; for (k in 1..6) { val re = fft[2 * k].toFloat(); val im = fft[2 * k + 1].toFloat(); e += re * re + im * im }
                    tr.push(e + 1e-3f, now())
                    if (e < 1f) { if (silentSince == 0L) silentSince = SystemClock.elapsedRealtime() } else silentSince = 0L
                }
            }, rate, false, true)
            v.enabled = true
            vis = v; tracker = tr; source = "som do celular"
            // som do celular em silêncio por 4 s (aparelho bloqueia): passa para o microfone
            ui.postDelayed(object : Runnable {
                override fun run() {
                    if (vis == null) return
                    if (silentSince != 0L && SystemClock.elapsedRealtime() - silentSince > 4000) { stopVis(); startMic() } else ui.postDelayed(this, 1000)
                }
            }, 1000)
        } catch (_: Throwable) { startMic() }
    }

    private fun stopVis() { try { vis?.enabled = false; vis?.release() } catch (_: Exception) {}; vis = null }

    private fun startMic() {
        val sr = 22050; val hop = sr / 50
        val tr = BeatTracker(50f); tracker = tr; source = "microfone"
        micOn = true
        mic = Thread {
            try {
                val min = android.media.AudioRecord.getMinBufferSize(sr, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
                @Suppress("MissingPermission")
                val rec = android.media.AudioRecord(android.media.MediaRecorder.AudioSource.MIC, sr, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, max(min, hop * 8))
                if (rec.state != android.media.AudioRecord.STATE_INITIALIZED) { rec.release(); return@Thread }
                rec.startRecording()
                val buf = ShortArray(hop); var lp = 0f
                while (micOn) {
                    val got = rec.read(buf, 0, hop); if (got <= 0) continue
                    var e = 0f
                    // passa-baixa simples (graves = bumbo)
                    for (i in 0 until got) { lp += 0.06f * (buf[i] / 32768f - lp); e += lp * lp }
                    tr.push(e / got * 1e4f + 1e-4f, now())
                }
                rec.stop(); rec.release()
            } catch (_: Throwable) {}
        }.apply { isDaemon = true; start() }
    }

    fun stop() {
        ui.removeCallbacksAndMessages(null)
        stopVis(); micOn = false; mic = null; tracker = null; source = ""
    }

    fun pulse(): Float = tracker?.pulse(now()) ?: 0f
    fun bpm(): Float = tracker?.bpm ?: 0f
}
