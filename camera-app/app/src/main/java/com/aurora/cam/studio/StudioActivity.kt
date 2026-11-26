package com.aurora.cam.studio

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.exifinterface.media.ExifInterface
import com.aurora.cam.R
import com.aurora.cam.beauty.FaceMesh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Aurora Studio: foto 3D (parallax) com adesivos que passam por trás de você, filtros aesthetic,
 * edição de festa para vídeos e exportação em MP4 para postar em qualquer app.
 */
class StudioActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val r = StudioRenderer()
    private lateinit var view: StudioView
    private lateinit var panel: LinearLayout
    private lateinit var tabs: LinearLayout
    private lateinit var stickerBar: LinearLayout
    private lateinit var busy: TextView
    private var tab = 0
    private var pack = Stickers.PACKS[0]
    private val faceMesh by lazy { FaceMesh(this) }
    private val PICK = 7

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        // barra de cima
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(6)) }
        top.addView(btn("←") { finish() })
        top.addView(TextView(this).apply { text = "Aurora Studio"; setTextColor(Color.WHITE); textSize = 17f; setPadding(dp(8), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(btn("📂 Abrir") { pick() })
        top.addView(btn("⬆ Exportar", primary = true) { export() }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        col.addView(top)

        view = StudioView(this, r)
        col.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))

        stickerBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; setPadding(dp(6), dp(4), dp(6), dp(4)) }
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(stickerBar) })
        tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(6), dp(4), dp(6), dp(4)) }
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabs) })
        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(2), dp(10), dp(10)) }
        col.addView(android.widget.ScrollView(this).apply { addView(panel) }, LinearLayout.LayoutParams(-1, dp(230)))

        busy = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER; setBackgroundColor(Color.argb(190, 0, 0, 0)); visibility = View.GONE
            isClickable = true
        }
        root.addView(busy, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, ins ->
            @Suppress("DEPRECATION") v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom); ins
        }

        view.onSelect = { showStickerBar(it) }
        val uri = intent?.data ?: if (intent?.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        } else null
        buildTabs()
        if (uri != null) load(uri) else pick()
    }

    override fun onDestroy() { scope.cancel(); try { faceMesh.close() } catch (_: Exception) {}; super.onDestroy() }
    override fun onPause() { view.playing = false; stopMusic(); super.onPause() }
    override fun onResume() { super.onResume(); view.playing = true; view.invalidate() }

    // ------------------------------------------------------------------ UI helpers

    private fun btn(label: String, primary: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 14f; gravity = Gravity.CENTER
        setTextColor(if (primary) Color.BLACK else Color.WHITE)
        background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(if (primary) Color.rgb(255, 213, 79) else Color.argb(60, 255, 255, 255)) }
        setPadding(dp(14), dp(8), dp(14), dp(8))
        setOnClickListener { onClick() }
    }

    private fun chip(label: String, on: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 13f; gravity = Gravity.CENTER
        setTextColor(if (on) Color.BLACK else Color.WHITE)
        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(if (on) Color.rgb(255, 213, 79) else Color.argb(45, 255, 255, 255)) }
        setPadding(dp(12), dp(6), dp(12), dp(6))
        setOnClickListener { onClick() }
    }

    private fun chipRow(parent: LinearLayout, items: List<String>, sel: Int, onPick: (Int) -> Unit) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        items.forEachIndexed { i, s -> row.addView(chip(s, i == sel) { onPick(i) }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) }) }
        parent.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }

    private fun slider(parent: LinearLayout, label: (Int) -> String, max: Int, value: Int, onChange: (Int) -> Unit) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val t = TextView(this).apply { text = label(value); setTextColor(Color.WHITE); textSize = 13f }
        row.addView(t, LinearLayout.LayoutParams(dp(130), -2))
        row.addView(SeekBar(this).apply {
            this.max = max; progress = value
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, f: Boolean) { if (f) { t.text = label(p); onChange(p) } }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }, LinearLayout.LayoutParams(0, dp(40), 1f))
        parent.addView(row)
    }

    private fun hint(parent: LinearLayout, s: String) = parent.addView(TextView(this).apply {
        text = s; setTextColor(Color.rgb(170, 170, 170)); textSize = 11.5f; setPadding(0, dp(6), 0, 0)
    })

    // ------------------------------------------------------------------ abas

    private fun tabNames() = if (r.isVideo) listOf("🎧 Festa", "✦ Adesivos", "🎞 Filtros") else listOf("🌀 3D", "✦ Adesivos", "🎞 Filtros", "🎧 Festa")

    private fun buildTabs() {
        tabs.removeAllViews()
        tabNames().forEachIndexed { i, s -> tabs.addView(chip(s, i == tab) { tab = i; buildTabs() }, LinearLayout.LayoutParams(-2, dp(36)).apply { marginEnd = dp(6) }) }
        panel.removeAllViews()
        when (tab) {
            0 -> if (r.isVideo) partyPanel() else parallaxPanel()
            1 -> stickerPanel()
            2 -> filterPanel()
            else -> partyPanel()
        }
    }

    private fun parallaxPanel() {
        val ms = Scene3D.Motion.entries
        chipRow(panel, ms.map { it.label }, ms.indexOf(r.motion)) { r.motion = ms[it]; buildTabs() }
        slider(panel, { "Profundidade ${it}%" }, 200, (r.amount * 100).roundToInt()) { r.amount = it / 100f }
        slider(panel, { "Ciclo %.1f s".format(2f + it / 10f) }, 60, ((r.period - 2f) * 10).roundToInt()) { r.period = 2f + it / 10f }
        hint(panel, if (r.scene?.personLayer == null) "Não achei uma pessoa na foto: o 3D usa só a profundidade do cenário."
        else "A IA separou você do fundo e reconstruiu o que fica atrás. Adesivos no modo \"Sai de trás\" ou \"Órbita\" passam por trás de você.")
    }

    private fun stickerPanel() {
        chipRow(panel, Stickers.PACKS, Stickers.PACKS.indexOf(pack)) { pack = Stickers.PACKS[it]; buildTabs() }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (s in Stickers.ALL.filter { it.pack == pack }) {
            val iv = ImageView(this).apply {
                setImageBitmap(thumb(s)); setPadding(dp(4), dp(4), dp(4), dp(4))
                background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.argb(40, 255, 255, 255)) }
                contentDescription = s.name
                setOnClickListener { addSticker(s) }
            }
            row.addView(iv, LinearLayout.LayoutParams(dp(68), dp(68)).apply { marginEnd = dp(6) })
        }
        panel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        hint(panel, "Toque para adicionar. Arraste para mover, pinça com 2 dedos para tamanho e giro. Toque num adesivo para escolher como ele se mexe.")
    }

    private val thumbs = HashMap<String, Bitmap>()
    private fun thumb(s: Sticker): Bitmap = thumbs.getOrPut(s.id) {
        val n = dp(60)
        Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b); c.translate(n / 2f, n / 2f); c.scale(n * 0.92f, n * 0.92f)
            try { s.draw(c, 0.35f) } catch (_: Exception) {}
        }
    }

    private fun addSticker(s: Sticker) {
        val sc = r.scene
        val n = r.stickers.size
        val side = if (n % 2 == 0) -1f else 1f
        val p = if (sc != null && sc.personLayer != null && !r.isVideo)
            Placed(s, (sc.pcx + side * sc.pw * (0.55f + 0.1f * (n % 3))).coerceIn(0.1f, 0.9f), (sc.pcy - sc.ph * (0.25f - 0.12f * (n % 4))).coerceIn(0.1f, 0.9f))
        else Placed(s, 0.3f + 0.4f * ((n * 0.37f) % 1f), 0.25f + 0.5f * ((n * 0.61f) % 1f), mode = Placed.Mode.FRONT)
        r.stickers += p; r.selected = p; showStickerBar(p)
    }

    private fun showStickerBar(p: Placed?) {
        stickerBar.removeAllViews()
        if (p == null) { stickerBar.visibility = View.GONE; return }
        stickerBar.visibility = View.VISIBLE
        val modes = if (r.isVideo) listOf(Placed.Mode.FRONT, Placed.Mode.RAIN) else Placed.Mode.entries
        for (m in modes) stickerBar.addView(chip(m.label, p.mode == m) { p.mode = m; showStickerBar(p) }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        stickerBar.addView(chip("⧉ Duplicar", false) {
            val q = Placed(p.sticker, (p.x + 0.08f).coerceAtMost(1f), (p.y + 0.06f).coerceAtMost(1f), p.size, p.rot, p.mode)
            r.stickers += q; r.selected = q; showStickerBar(q)
        }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        stickerBar.addView(chip("🗑", false) { r.stickers.remove(p); r.selected = null; showStickerBar(null) }, LinearLayout.LayoutParams(-2, dp(34)))
    }

    private fun filterPanel() {
        chipRow(panel, Looks.ALL.map { it.name }, Looks.ALL.indexOf(r.look)) { r.look = Looks.ALL[it]; buildTabs() }
        slider(panel, { "Intensidade ${it}%" }, 100, (r.lookStrength * 100).roundToInt()) { r.lookStrength = it / 100f }
        hint(panel, "Filtros com grão de filme, brilho difuso, luz vazando, vinheta, data de câmera digital, VHS e RGB.")
    }

    // ---- música (opcional)
    private var musicUri: Uri? = null
    private var musicName = ""
    private var musicStart = 0f
    private var musicInVideo = true
    private var player: android.media.MediaPlayer? = null
    private val tapper = Music.Tapper()
    private val PICK_MUSIC = 8

    private fun partyPanel() {
        panel.addView(Switch(this).apply {
            text = if (r.isVideo) "Travadas e efeitos" else "Travadas e efeitos no 3D"
            setTextColor(Color.WHITE); isChecked = if (r.isVideo) r.partyOn else r.partyPhoto
            setOnCheckedChangeListener { _, v -> if (r.isVideo) r.partyOn = v else r.partyPhoto = v }
        })
        fun label(s: String) = panel.addView(TextView(this).apply {
            text = s; setTextColor(Color.rgb(255, 213, 79)); textSize = 11f; letterSpacing = 0.08f; setPadding(0, dp(10), 0, 0)
        })
        fun on() { if (r.isVideo) r.partyOn = true else r.partyPhoto = true }
        label("TRAVADAS (TIPO JOGO) — ESCOLHA UMA")
        val ls = PartyFx.Lag.entries
        chipRow(panel, ls.map { it.label }, ls.indexOf(r.lag)) { r.lag = ls[it]; on(); buildTabs() }
        label("EFEITOS — LIGUE QUANTOS QUISER")
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (f in PartyFx.Fx.entries) {
            if (r.isVideo && f == PartyFx.Fx.AURA) continue   // a aura precisa do recorte da pessoa (foto 3D)
            val sel = f in r.effects
            row.addView(chip((if (sel) "✓ " else "") + f.label, sel) {
                if (sel) r.effects.remove(f) else r.effects.add(f); on(); buildTabs()
            }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        }
        panel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        slider(panel, { "Intensidade ${it}%" }, 150, (r.partyIntensity * 100).roundToInt()) { r.partyIntensity = it / 100f }

        label("MÚSICA (OPCIONAL)")
        panel.addView(Switch(this).apply {
            text = "Sincronizar com a batida de uma música"; setTextColor(Color.WHITE); isChecked = r.music != null
            setOnCheckedChangeListener { _, v ->
                r.music = if (v) MusicSync(r.bpm, r.music?.phase ?: 0f) else null
                if (!v) stopMusic() else restartPreview()
                buildTabs()
            }
        })
        if (r.music == null) {
            hint(panel, "Sem música, as travadas acontecem no tempo delas, irregulares, como um jogo travando de verdade.")
            return
        }
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btns.addView(chip("🎵 Música do celular", musicUri != null) { pickMusic() }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        btns.addView(chip("👂 Ouvir (Spotify…)", false) { listenBpm() }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        val tapChip = chip("👆 Toque no ritmo", false) {}
        tapChip.setOnClickListener {
            tapper.tap(android.os.SystemClock.uptimeMillis())?.let { b ->
                r.bpm = b; r.music = MusicSync(b, 0f); tapChip.text = "👆 %.0f BPM".format(b)
            } ?: run { tapChip.text = "👆 continue…" }
        }
        btns.addView(tapChip, LinearLayout.LayoutParams(-2, dp(34)))
        panel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(btns) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        slider(panel, { "BPM ${80 + it}" }, 100, ((r.music?.bpm ?: r.bpm) - 80).roundToInt()) { r.bpm = 80f + it; r.music = MusicSync(r.bpm, r.music?.phase ?: 0f) }
        if (musicUri != null) {
            hint(panel, "🎵 $musicName")
            slider(panel, { "Começa em ${it}s" }, 240, musicStart.roundToInt()) { musicStart = it.toFloat() }
            panel.addView(chip("↻ Aplicar início e detectar batida", false) { analyzeMusic() }, LinearLayout.LayoutParams(-2, dp(34)).apply { topMargin = dp(4) })
            panel.addView(Switch(this).apply {
                text = "Colocar a música no vídeo exportado"; setTextColor(Color.WHITE); isChecked = musicInVideo
                setOnCheckedChangeListener { _, v -> musicInVideo = v }
            })
        }
        hint(panel, "Spotify não libera o áudio das músicas para outros apps — dá para usar \"Ouvir\" (toque a música no Spotify perto do celular) ou \"Toque no ritmo\" para pegar o BPM e pôr a música depois no Instagram/TikTok. Com uma música do celular, ela vai junto no vídeo.")
    }

    private fun pickMusic() {
        @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("audio/*"), PICK_MUSIC)
    }

    private fun analyzeMusic() {
        val uri = musicUri ?: return
        setBusy("Ouvindo a batida da música…")
        scope.launch {
            val ms = withContext(Dispatchers.Default) { Music.decode(this@StudioActivity, uri, musicStart, 30f)?.let { Music.detectBpm(it.mono, it.monoSr) } }
            setBusy(null)
            if (ms == null) { Toast.makeText(this@StudioActivity, "Não consegui ler essa música", Toast.LENGTH_LONG).show(); return@launch }
            r.bpm = ms.bpm; r.music = ms
            Toast.makeText(this@StudioActivity, "%.0f BPM".format(ms.bpm), Toast.LENGTH_SHORT).show()
            restartPreview(); buildTabs()
        }
    }

    private fun listenBpm() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 3); return
        }
        stopMusic()
        setBusy("Ouvindo… toque a música (ex.: no Spotify) perto do celular")
        scope.launch {
            val ms = withContext(Dispatchers.Default) { Music.listen(8f) { p -> runOnUiThread { setBusy("Ouvindo… ${(8 * (1 - p)).toInt() + 1}s") } } }
            setBusy(null)
            if (ms == null) { Toast.makeText(this@StudioActivity, "Não deu para ouvir a batida — tente mais alto ou use \"Toque no ritmo\"", Toast.LENGTH_LONG).show(); return@launch }
            r.bpm = ms.bpm; r.music = MusicSync(ms.bpm, 0f)
            Toast.makeText(this@StudioActivity, "%.0f BPM".format(ms.bpm), Toast.LENGTH_SHORT).show()
            buildTabs()
        }
    }

    /** Reinicia a prévia do zero (e a música, se houver) para as batidas casarem. */
    private fun restartPreview() {
        view.restart()
        stopMusic()
        val uri = musicUri ?: return
        if (r.music == null) return
        try {
            player = android.media.MediaPlayer().apply {
                setDataSource(this@StudioActivity, uri); prepare(); seekTo((musicStart * 1000).toInt()); isLooping = false; start()
                setOnCompletionListener { restartPreview() }
            }
        } catch (_: Exception) { player = null }
        // a prévia e a música recomeçam juntas a cada exportSeconds
        view.loopSeconds = r.exportSeconds()
        view.onLoop = { runOnUiThread { player?.let { p -> try { p.seekTo((musicStart * 1000).toInt()) } catch (_: Exception) {} } } }
    }

    private fun stopMusic() { player?.let { try { it.stop(); it.release() } catch (_: Exception) {} }; player = null; view.onLoop = null; view.loopSeconds = 0f }

    // ------------------------------------------------------------------ abrir

    private fun pick() {
        val i = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES)
        else Intent(Intent.ACTION_GET_CONTENT).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
        @Suppress("DEPRECATION") try { startActivityForResult(i, PICK) } catch (_: Exception) {
            @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*"), PICK)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PICK_MUSIC && resultCode == RESULT_OK) data?.data?.let { u ->
            musicUri = u; musicStart = 0f
            musicName = try { contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } } catch (_: Exception) { null } ?: "música"
            analyzeMusic(); return
        }
        if (requestCode == PICK && resultCode == RESULT_OK) data?.data?.let { load(it) }
        else if (requestCode == PICK && r.scene == null && r.video == null) finish()
    }

    private fun setBusy(s: String?) { busy.text = s ?: ""; busy.visibility = if (s == null) View.GONE else View.VISIBLE }

    private fun load(uri: Uri) {
        val mime = contentResolver.getType(uri) ?: ""
        r.stickers.clear(); r.selected = null; showStickerBar(null)
        scope.launch {
            if (mime.startsWith("video")) {
                setBusy("Lendo o vídeo…")
                val v = withContext(Dispatchers.Default) { VideoSource.load(this@StudioActivity, uri) { p -> runOnUiThread { setBusy("Lendo o vídeo… ${(p * 100).toInt()}%") } } }
                setBusy(null)
                if (v == null) { Toast.makeText(this@StudioActivity, "Não consegui ler esse vídeo", Toast.LENGTH_LONG).show(); return@launch }
                r.video = v; r.scene = null; tab = 0
            } else {
                setBusy("IA separando você do fundo…")
                val sc = withContext(Dispatchers.Default) {
                    try {
                        val bmp = decode(uri) ?: return@withContext null
                        Scene3D(bmp, faceMesh.person(bmp, 0))
                    } catch (e: Throwable) { android.util.Log.e("AuroraStudio", "foto", e); null }
                }
                setBusy(null)
                if (sc == null) { Toast.makeText(this@StudioActivity, "Não consegui abrir essa foto", Toast.LENGTH_LONG).show(); return@launch }
                r.scene = sc; r.video = null; tab = 0
            }
            buildTabs(); view.requestLayout(); view.invalidate()
        }
    }

    private fun decode(uri: Uri): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= 1600) sample *= 2
        val b = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })
        } ?: return null
        val rot = try { contentResolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0 } catch (_: Exception) { 0 }
        val s = min(1f, 1600f / max(b.width, b.height))
        if (rot == 0 && s >= 1f) return b
        val m = Matrix().apply { postScale(s, s); postRotate(rot.toFloat()) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true).also { if (it !== b) b.recycle() }
    }

    // ------------------------------------------------------------------ exportar

    private fun export() {
        if (r.scene == null && r.video == null) { pick(); return }
        val a = r.aspect
        var w: Int; var h: Int
        if (a <= 1f) { w = 1080; h = (1080 / a).roundToInt(); if (h > 1920) { h = 1920; w = (1920 * a).roundToInt() } }
        else { h = 1080; w = (1080 * a).roundToInt(); if (w > 1920) { w = 1920; h = (1920 / a).roundToInt() } }
        val fps = 30
        val frames = (r.exportSeconds() * fps).roundToInt()
        val sel = r.selected; r.selected = null
        view.playing = false
        stopMusic()
        val mUri = if (r.music != null && musicInVideo) musicUri else null
        val secs = r.exportSeconds()
        setBusy("Criando o vídeo… 0%")
        scope.launch {
            val uri = withContext(Dispatchers.Default) {
                try {
                    val aac = mUri?.let { u -> Music.decode(this@StudioActivity, u, musicStart, secs + 0.5f)?.let { Music.encodeAac(it, secs) } }
                    Mp4Writer.export(contentResolver, cacheDir, w, h, fps, frames, { p -> runOnUiThread { setBusy("Criando o vídeo… ${(p * 100).toInt()}%") } }, aac) { c, _, t ->
                        c.drawColor(Color.BLACK)
                        c.scale((w / 16 * 16).toFloat() / w, (h / 16 * 16).toFloat() / h)
                        r.draw(c, w.toFloat(), h.toFloat(), t)
                    }
                } catch (e: Throwable) { android.util.Log.e("AuroraStudio", "export", e); null }
            }
            setBusy(null); r.selected = sel; view.playing = true; restartPreview(); view.invalidate()
            if (uri == null) { Toast.makeText(this@StudioActivity, "Falha ao criar o vídeo", Toast.LENGTH_LONG).show(); return@launch }
            Toast.makeText(this@StudioActivity, "Salvo na galeria (DCIM/AuroraCam)", Toast.LENGTH_SHORT).show()
            val send = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, "Postar em…"))
        }
    }

    @Suppress("unused") private val keep = R.drawable.chip
    @Suppress("unused") private fun lp() = ViewGroup.LayoutParams(-1, -1)
}
