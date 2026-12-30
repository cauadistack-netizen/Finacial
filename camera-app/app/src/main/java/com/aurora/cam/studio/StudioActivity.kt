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
    private var pack = "Brilhos"
    private var lookCat = ""
    private var filmGroup = ""
    private val effectGrid by lazy { EffectPreviewGrid(this, scope) }
    private var makeupSampleKey = ""
    private var makeupSample: PreviewSample? = null
    private fun mediaSample() = PreviewSample.of(r.flat ?: r.video?.frameAt(0f))
    private fun beautySample(e: PhotoEdit): PreviewSample? {
        val key = "${e.uri}/${e.geomKey()}"
        if (makeupSampleKey != key) {
            val g = e.geometryPreview()
            makeupSample = try { PreviewSample.of(g) } finally { g.recycle() }
            makeupSampleKey = key
        }
        return makeupSample
    }
    private fun beautyTiles(sample: PreviewSample?, names: List<String>, selected: String?, options: (String) -> com.aurora.cam.beauty.BeautyOptions, select: (String) -> Unit) {
        effectGrid.add(panel, names.map { n ->
            val opt = options(n)
            EffectPreviewGrid.Tile("beauty/${sample?.key}/$n/${opt.hashCode()}", n, n == selected, "Sem rosto",
                render = { sample?.beauty(faceMesh, opt) }, pick = { select(n) })
        })
    }

    /** Filmes reais (312) com miniatura da sua foto em cada um. */
    private fun filmSection() {
        val groups = FilmLuts.groups
        if (groups.isEmpty()) return
        panel.addView(TextView(this).apply { text = "🎞 FILMES REAIS · ${FilmLuts.ALL.size} (Kodak, Fuji, Polaroid, Ilford…)"; setTextColor(com.aurora.cam.ui.Y2K.PINK); textSize = 11f; letterSpacing = 0.06f; setPadding(0, dp(12), 0, 0) })
        val curFilm = edit?.film ?: r.film
        if (filmGroup !in groups) filmGroup = FilmLuts.ALL.getOrNull(curFilm)?.let { FilmLuts.group(it) } ?: groups[0]
        chipRow(panel, groups, groups.indexOf(filmGroup)) { filmGroup = groups[it]; buildTabs() }
        val list = FilmLuts.ALL.filter { FilmLuts.group(it) == filmGroup }
        fun setFilm(i: Int) { edit?.let { it.film = i; recompute(0) } ?: run { r.film = i; view.invalidate() }; buildTabs() }
        val sample = mediaSample()
        effectGrid.add(panel, listOf(EffectPreviewGrid.Tile("film/${sample?.key}/-1", "Nenhum", curFilm < 0,
            render = { sample?.film(-1) }, pick = { setFilm(-1) })) + list.map { e ->
            EffectPreviewGrid.Tile("film/${sample?.key}/${e.i}", e.name, e.i == curFilm,
                render = { sample?.film(e.i) }, pick = { setFilm(e.i) })
        })
        if (curFilm >= 0) slider(panel, { "Força do filme $it%" }, 100, (((edit?.filmStrength ?: r.filmStrength)) * 100).roundToInt()) { v ->
            edit?.let { it.filmStrength = v / 100f; recompute() } ?: run { r.filmStrength = v / 100f; view.invalidate() } }
    }
    private var edit: PhotoEdit? = null
    private var videoUri: Uri? = null
    private var beautyCat = 0
    private var origAudio = true
    private val txt = Stickers3D.TextSpec("babe ♡", 0, 0, Color.WHITE)
    private lateinit var working: TextView
    private val faceMesh by lazy { FaceMesh(this) }
    private val PICK = 7

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Stickers3D.init(this)
        FilmLuts.init(this)
        window.statusBarColor = Color.BLACK
        val root = FrameLayout(this).apply { background = com.aurora.cam.ui.Y2K.screen() }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        // barra de cima
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(6)) }
        top.addView(btn("←") { finish() }.also { com.aurora.cam.ui.PixelIcons.iconOnly(it, com.aurora.cam.ui.PixelIcons.Kind.BACK) })
        top.addView(TextView(this).apply { text = "Editor"; setTextColor(com.aurora.cam.ui.Y2K.PINK); textSize = 20f; typeface = com.aurora.cam.ui.Y2K.titleFont(context); setPadding(dp(8), 0, 0, 0) })
        working = TextView(this).apply { text = "✨ aplicando…"; setTextColor(com.aurora.cam.ui.Y2K.PINK); textSize = 12f; setPadding(dp(8), 0, 0, 0); visibility = View.INVISIBLE }
        top.addView(working, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(btn("⚡ Auto") { autoAll() }.also { com.aurora.cam.ui.PixelIcons.iconOnly(it, com.aurora.cam.ui.PixelIcons.Kind.SPARKLE); it.contentDescription = "Auto" }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
        top.addView(btn("📂") { pick() }.also { com.aurora.cam.ui.PixelIcons.iconOnly(it, com.aurora.cam.ui.PixelIcons.Kind.FOLDER) })
        top.addView(btn("⬆ Exportar", primary = true) { export() }.also { com.aurora.cam.ui.PixelIcons.decorate(it) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        col.addView(top)
        // música tocando no celular: capa, controles e a batida ao vivo (o editor e a tela dançam)
        npBar = com.aurora.cam.music.NowPlayingBar(this).apply {
            onBeat = { bpm, beatTime ->
                if (musicUri == null) {
                    // alinha as batidas da prévia com a música que está tocando
                    val per = 60f / bpm
                    val previewAtBeat = view.currentTime() - (com.aurora.cam.music.LiveBeat.now() - beatTime).toFloat()
                    r.music = MusicSync(bpm, ((previewAtBeat % per) + per) % per); r.bpm = bpm
                }
            }
        }
        npBar.background = null
        col.addView(com.aurora.cam.ui.Y2K.window(this, "tocando_agora.mp3", npBar, com.aurora.cam.ui.PixelIcons.Kind.MUSIC), LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(8), 0, dp(8), dp(6)) })

        view = StudioView(this, r)
        col.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))

        stickerBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE; setPadding(dp(6), dp(4), dp(6), dp(4)) }
        col.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(stickerBar) })
        // ferramentas numa janela retrô ("editor.exe")
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(6), dp(5), dp(6), dp(4)) }
        body.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(tabs) })
        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(2), dp(10), dp(10)) }
        body.addView(android.widget.ScrollView(this).apply { addView(panel) }, LinearLayout.LayoutParams(-1, dp(220)))
        col.addView(com.aurora.cam.ui.Y2K.window(this, "editor.exe", body, com.aurora.cam.ui.PixelIcons.Kind.WAND), LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(6), 0, dp(6), dp(6)) })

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
        view.onMoved = { s -> track?.let { tr -> if (s.attach == Interact.Attach.FACE || s.attach == Interact.Attach.HAND) Interact.bind(tr, s, r.currentSrcT, r.aspect) } }
        val uri = intent?.data ?: if (intent?.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        } else null
        buildTabs()
        if (uri != null) load(uri) else pick()
    }

    override fun onDestroy() { r.scene?.cancelPendingSafety(); scope.cancel(); try { faceMesh.close() } catch (_: Exception) {}; ObjectFx.close(); super.onDestroy() }
    override fun onPause() { view.playing = false; stopMusic(); npBar.stop(); super.onPause() }
    override fun onResume() { super.onResume(); view.playing = true; view.invalidate(); npBar.start() }
    private lateinit var npBar: com.aurora.cam.music.NowPlayingBar

    // ------------------------------------------------------------------ UI helpers

    private fun btn(label: String, primary: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 14f; gravity = Gravity.CENTER
        setTextColor(Color.WHITE); if (primary) typeface = android.graphics.Typeface.DEFAULT_BOLD
        background = if (primary) com.aurora.cam.ui.Y2K.primary(context) else com.aurora.cam.ui.Y2K.chip(context, false)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        setOnClickListener { onClick() }
    }

    private fun chip(label: String, on: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 13f; gravity = Gravity.CENTER
        setTextColor(Color.WHITE); if (on) typeface = android.graphics.Typeface.DEFAULT_BOLD
        background = com.aurora.cam.ui.Y2K.chip(context, on)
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

    private fun tabNames() = if (r.isVideo) listOf("☀ Ajustes", "🎞 Filtros", "✦ Figurinhas", "Aa Texto", "⏱ Tempo", "✂ Partes", "✂ Trecho", "🎧 Festa")
        else listOf("✨ Beleza", "☀ Ajustes", "🎞 Filtros", "✦ Figurinhas", "🪄 Objetos", "✂ Partes", "Aa Texto", "⏱ Tempo", "▢ Corte", "🌀 3D", "🎧 Festa", "☀ Luz local")

    private var builtTab = -1
    private var liveAsked = false

    private fun hScrolls(v: View, out: MutableList<HorizontalScrollView> = ArrayList()): MutableList<HorizontalScrollView> {
        if (v is HorizontalScrollView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) hScrolls(v.getChildAt(i), out)
        return out
    }

    private fun buildTabs() {
        // guarda onde você estava rolando (vertical e cada fileira horizontal) para não voltar ao início
        val vs = panel.parent as? android.widget.ScrollView
        val keepY = if (builtTab == tab) vs?.scrollY ?: 0 else 0
        val keepX = if (builtTab == tab) hScrolls(panel).map { it.scrollX } else emptyList()
        val tabsX = (tabs.parent as? HorizontalScrollView)?.scrollX ?: 0
        buildTabsInner()
        builtTab = tab
        panel.post {
            vs?.scrollTo(0, keepY)
            hScrolls(panel).forEachIndexed { i, h -> if (i < keepX.size) h.scrollTo(keepX[i], 0) }
            (tabs.parent as? HorizontalScrollView)?.scrollTo(tabsX, 0)
        }
    }

    private fun buildTabsInner() {
        tabs.removeAllViews()
        val names = tabNames()
        if (tab >= names.size) tab = 0
        names.forEachIndexed { i, s -> tabs.addView(chip(s, i == tab) { tab = i; buildTabs() }.also { com.aurora.cam.ui.PixelIcons.decorate(it) }, LinearLayout.LayoutParams(-2, dp(36)).apply { marginEnd = dp(6) }) }
        panel.removeAllViews()
        // Leaving the light tool restores the normal preview and all original touch actions.
        view.lightTap = null
        view.lightMarkers = null
        if (names[tab] != "🪄 Objetos") view.markMode = false
        when (names[tab]) {
            "✨ Beleza" -> beautyPanel()
            "☀ Ajustes" -> adjustPanel()
            "☀ Luz local" -> localLightingPanel()
            "🎞 Filtros" -> filterPanel()
            "✦ Figurinhas" -> stickerPanel()
            "Aa Texto" -> textPanel()
            "▢ Corte" -> cropPanel()
            "🪄 Objetos" -> objectsPanel()
            "✂ Trecho" -> trimPanel()
            "🌀 3D" -> parallaxPanel()
            "✂ Partes" -> partsPanel()
            "⏱ Tempo" -> timelinePanel()
            else -> partyPanel()
        }
        view.invalidate()
    }

    // ------------------------------------------------------------------ recálculo da foto (beleza + ajustes + corte)

    private var renderJob: kotlinx.coroutines.Job? = null
    private var pending3D = false

    /** Refaz a prévia em segundo plano (com uma pequena espera para não travar os sliders). */
    private fun recompute(delayMs: Long = 180) {
        val e = edit ?: return
        renderJob?.cancel()
        renderJob = scope.launch {
            kotlinx.coroutines.delay(delayMs)
            working.visibility = View.VISIBLE
            val bmp = withContext(Dispatchers.Default) { try { e.renderPreview() } catch (t: Throwable) { android.util.Log.e("AuroraEditor", "prévia", t); null } }
            if (bmp != null) {
                r.flat = bmp
                if (r.use3D || r.partyPhoto) rebuild3D(bmp)
                if (protectSel.isNotEmpty() || popSel.isNotEmpty()) ensureParts { applyParts() }
                if (r.stickers.any { it.behind.isNotEmpty() }) ensureParts { refreshOccluders() }
            }
            working.visibility = View.INVISIBLE
            view.invalidate()
        }
    }

    /** Foto usada no 3D: até 1280 px (sobra para a tela e o vídeo 1080p, e cabe na memória). */
    private fun base3D(b: Bitmap): Bitmap {
        val s = 1280f / maxOf(b.width, b.height)
        return if (s >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
    }
    private val build3D = kotlinx.coroutines.sync.Mutex()
    private var build3DGen = 0

    private suspend fun rebuild3D(base0: Bitmap) {
        // O resultado da mídia anterior não pode substituir a cena nova nem sair no MP4.
        val gen = ++build3DGen
        val source = edit
        pending3D = true
        r.scene?.cancelPendingSafety()
        r.scene = null
        build3D.lock()
        try {
            if (gen != build3DGen || source !== edit || r.isVideo) return
            val hint = bgHint?.takeIf { bgHintKey == edit?.geomKey() }
            var err: Throwable? = null
            val sc = withContext(Dispatchers.Default) {
                try { val base = base3D(base0); Scene3D(base, synchronized(faceMesh) { faceMesh.person(base, 0) }, hint) }
                catch (t: Throwable) { err = t; android.util.Log.e("AuroraEditor", "3D", t); null }
            }
            if (gen != build3DGen || source !== edit || r.isVideo) return
            if (sc != null) {
                sc.onSafeReady = { view.postInvalidate() }
                r.scene = sc
            } else Toast.makeText(this, "O 3D falhou nesta foto (${err?.javaClass?.simpleName ?: "?"}). Tente de novo.", Toast.LENGTH_LONG).show()
        } finally {
            build3D.unlock()
            if (gen == build3DGen) {
                pending3D = false
                view.invalidate()
                if (tabNames().getOrNull(tab) == "🌀 3D" && r.use3D && !r.isVideo) buildTabs()
            }
        }
    }

    // ------------------------------------------------------------------ ✨ beleza / make (prévia na própria foto)

    private var beautySec = 0

    /**
     * Beleza em seções claras: Looks prontos · Pele · Boca · Olhos · Rosto · Artístico.
     * Cada seção mostra só o que é dela (antes era tudo numa tela só).
     */
    private fun beautyPanel() {
        val e = edit ?: return
        val BO = com.aurora.cam.beauty.BeautyOptions
        val MC = com.aurora.cam.beauty.MakeupCatalog
        fun set(nb: com.aurora.cam.beauty.BeautyOptions) { e.beauty = nb; recompute() }
        if (!e.hasFace) hint(panel, "Não achei um rosto nesta foto (ou ainda estou procurando). A beleza só funciona com rosto visível.")
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Switch(this).apply {
            text = "Beleza e make"; setTextColor(Color.WHITE); isChecked = e.beauty.enabled
            setOnCheckedChangeListener { _, v -> set(if (v && e.beauty == com.aurora.cam.beauty.BeautyOptions()) BO.PRESETS["Pele"]!! else e.beauty.copy(enabled = v)); buildTabs() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(chip("↺ Tirar tudo", false) { set(com.aurora.cam.beauty.BeautyOptions()); buildTabs() }, LinearLayout.LayoutParams(-2, dp(32)))
        panel.addView(top)
        // seções
        val secs = listOf("✨ Looks", "🧴 Pele", "👄 Boca", "👁 Olhos", "🌸 Rosto", "🎨 Artístico")
        val secCats: List<List<com.aurora.cam.beauty.MakeupCatalog.Cat>> = listOf(emptyList(), emptyList(), listOf(com.aurora.cam.beauty.MakeupCatalog.Cat.LIP, com.aurora.cam.beauty.MakeupCatalog.Cat.LIPLINER), listOf(com.aurora.cam.beauty.MakeupCatalog.Cat.SHADOW, com.aurora.cam.beauty.MakeupCatalog.Cat.LINER, com.aurora.cam.beauty.MakeupCatalog.Cat.MASCARA, com.aurora.cam.beauty.MakeupCatalog.Cat.BROW), listOf(com.aurora.cam.beauty.MakeupCatalog.Cat.BLUSH, com.aurora.cam.beauty.MakeupCatalog.Cat.HIGHLIGHT, com.aurora.cam.beauty.MakeupCatalog.Cat.CONTOUR), listOf(com.aurora.cam.beauty.MakeupCatalog.Cat.ART))
        val b = e.beauty
        fun used(k: Int) = when (k) { 0 -> false; 1 -> b.enabled && (b.smooth + b.spots + b.underEye + b.even + b.glow + b.relight) > 0f; else -> b.enabled && secCats[k].any { MC.amount(b, it) > 0f } }
        chipRow(panel, secs.mapIndexed { k, n -> n + if (used(k)) " •" else "" }, beautySec) { beautySec = it; beautyCat = 0; buildTabs() }
        when (beautySec) {
            0 -> {
                val cur = (BO.PRESETS + MC.ART_LOOKS).entries.firstOrNull { it.value.copy(custom = null) == b.copy(custom = null) }?.key
                sec("NATURAIS — PELE E MAKE LEVE")
                val nat = listOf("Pele") + BO.PRESETS.keys.filter { it != "Pele" }
                val sample = beautySample(e)
                beautyTiles(sample, nat, cur?.takeIf { b.enabled }, { BO.PRESETS[it]!!.copy(enabled = true) }) { n ->
                    set(BO.PRESETS[n]!!.copy(enabled = true)); buildTabs()
                }
                sec("ARTÍSTICOS — FESTA, NEON, BRILHO")
                val art = MC.ART_LOOKS.keys.toList()
                beautyTiles(sample, art, cur?.takeIf { b.enabled }, { MC.ART_LOOKS[it]!!.copy(enabled = true) }) { n ->
                    set(MC.ART_LOOKS[n]!!.copy(enabled = true)); buildTabs()
                }
                hint(panel, "Escolha um look e depois ajuste cada parte nas outras abas (Pele, Boca, Olhos, Rosto). Tudo aparece na sua foto na hora.")
            }
            1 -> {
                sec("PELE")
                fun bar(label: String, v: Float, f: (Float) -> com.aurora.cam.beauty.BeautyOptions) = slider(panel, { "$label $it%" }, 100, (v * 100).roundToInt()) { set(f(it / 100f).copy(enabled = true)) }
                bar("Suavizar", b.smooth) { e.beauty.copy(smooth = it) }
                bar("Manchas", b.spots) { e.beauty.copy(spots = it) }
                bar("Olheiras", b.underEye) { e.beauty.copy(underEye = it) }
                bar("Uniformizar", b.even) { e.beauty.copy(even = it) }
                bar("Glow", b.glow) { e.beauty.copy(glow = it) }
                bar("Luz no rosto", b.relight) { e.beauty.copy(relight = it) }
            }
            else -> {
                val cats = secCats[beautySec]
                if (beautyCat >= cats.size) beautyCat = 0
                if (cats.size > 1) chipRow(panel, cats.map { it.label + if (b.enabled && MC.amount(b, it) > 0f) " •" else "" }, beautyCat) { beautyCat = it; buildTabs() }
                val cat = cats[beautyCat]
                sec(cat.label.uppercase())
                val items = MC.items[cat].orEmpty()
                val sel = if (MC.amount(b, cat) > 0f) MC.selectedId(b, cat) else null
                val sample = beautySample(e)
                val none = MC.setAmount(b, cat, 0f)
                effectGrid.add(panel, listOf(EffectPreviewGrid.Tile("beauty/${sample?.key}/${none.hashCode()}/none", "Nenhum", sel == null, "Sem rosto",
                    render = { sample?.beauty(faceMesh, none) }, pick = { set(none); buildTabs() })) + items.map { item ->
                    val opt = MC.apply(b, item).copy(enabled = true)
                    EffectPreviewGrid.Tile("beauty/${sample?.key}/${item.id}/${opt.hashCode()}", item.name, item.id == sel, "Sem rosto",
                        render = { sample?.beauty(faceMesh, opt) }, pick = { set(MC.apply(e.beauty, item).copy(enabled = true)); buildTabs() })
                })
                if (MC.amount(b, cat) > 0f) slider(panel, { "Intensidade $it%" }, 100, (MC.amount(b, cat) * 100).roundToInt()) { set(MC.setAmount(e.beauty, cat, it / 100f)) }
                else hint(panel, "Toque numa cor para ver na sua foto.")
            }
        }
    }

    // ------------------------------------------------------------------ 🪄 objetos (IA) + ⚡ auto

    private suspend fun detectObjects(): Int {
        val e = edit ?: return 0
        val tags = withContext(Dispatchers.Default) {
            try {
                val g = e.geometryPreview()
                // detecta e recorta a silhueta real de cada objeto
                ObjectFx.detect(this@StudioActivity, g).also { list -> list.forEach { ObjectFx.refine(this@StudioActivity, g, it) }; g.recycle() }
            } catch (t: Throwable) { android.util.Log.e("AuroraEditor", "objetos", t); emptyList() }
        }
        r.objects.removeAll { it.label != "Marcado" }
        r.objects += tags.filter { it.effects.isNotEmpty() }
        return tags.size
    }

    private fun objectsPanel() {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(chip("🔍 Detectar objetos (IA)", false) {
            scope.launch { working.visibility = View.VISIBLE; val n = detectObjects(); working.visibility = View.INVISIBLE
                Toast.makeText(this@StudioActivity, if (n == 0) "Não achei objetos conhecidos — marque com o dedo" else "$n objeto(s) com interação", Toast.LENGTH_SHORT).show(); buildTabs() }
        }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        row.addView(chip("✋ Marcar objeto", view.markMode) {
            view.markMode = true
            view.onRect = { rect ->
                val tag = ObjectFx.Tag(rect, ObjectFx.Effect.VIBRATE, "Marcado")
                r.objects += tag
                // recorta a silhueta do objeto marcado (fica só a caixa se não der)
                edit?.let { e -> scope.launch { withContext(Dispatchers.Default) { val g = e.geometryPreview(); ObjectFx.refine(this@StudioActivity, g, tag); g.recycle() }; view.invalidate() } }
                runOnUiThread { buildTabs() }
            }
            Toast.makeText(this, "Arraste o dedo sobre o objeto na foto", Toast.LENGTH_SHORT).show(); buildTabs()
        }, LinearLayout.LayoutParams(-2, dp(34)))
        panel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) })
        val effs = ObjectFx.Effect.entries.filter { it != ObjectFx.Effect.NONE }
        val motions = ObjectFx.Motion.entries
        for (o in r.objects.toList()) {
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(TextView(this).apply { text = "• ${o.label}"; setTextColor(Color.WHITE); textSize = 13f }, LinearLayout.LayoutParams(0, -2, 1f))
            head.addView(chip("🗑", false) { r.objects.remove(o); buildTabs() }, LinearLayout.LayoutParams(-2, dp(30)))
            panel.addView(head, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            // efeitos: liga quantos quiser
            val sample = mediaSample()
            effectGrid.add(panel, effs.map { eff ->
                val enabled = eff in o.effects
                EffectPreviewGrid.Tile("object/${sample?.key}/${o.rect}/${eff.name}", eff.label, enabled,
                    render = { sample?.studio {
                        val previewTag = ObjectFx.Tag(android.graphics.RectF(o.rect), eff, o.label)
                        previewTag.mask = o.mask; previewTag.edge = o.edge
                        objects.add(previewTag)
                    } }, pick = { if (enabled) o.effects.remove(eff) else o.effects.add(eff); buildTabs() })
            })
            // o próprio objeto se mexendo (funciona sem 3D)
            fun selectMotion(i: Int) {
                o.motion = motions[i]
                val base = r.flat
                if (o.motion != ObjectFx.Motion.NONE && base != null && o.cutout == null) scope.launch {
                    working.visibility = View.VISIBLE
                    withContext(Dispatchers.Default) { try { ObjectFx.prepareMotion(base, o) } catch (t: Throwable) { android.util.Log.e("AuroraEditor", "objeto", t) } }
                    // "chover por trás de mim" precisa do recorte da pessoa
                    if (o.motion == ObjectFx.Motion.RAIN_BEHIND && r.scene == null) rebuild3D(base)
                    working.visibility = View.INVISIBLE; view.invalidate()
                }
                buildTabs()
            }
            val sourceScene = r.scene
            effectGrid.add(panel, motions.mapIndexed { i, motion ->
                EffectPreviewGrid.Tile("object-motion/${sample?.key}/${o.rect}/${motion.name}/${System.identityHashCode(sourceScene)}", motion.label, motion == o.motion,
                    "Requer recorte", render = {
                        if (motion == ObjectFx.Motion.RAIN_BEHIND && sourceScene?.personLayer == null) null
                        else sample?.let { p -> p.studio {
                            val previewTag = ObjectFx.Tag(android.graphics.RectF(o.rect), ObjectFx.Effect.NONE, o.label)
                            previewTag.mask = o.mask; previewTag.edge = o.edge
                            previewTag.motion = motion
                            if (motion != ObjectFx.Motion.NONE) ObjectFx.prepareMotion(p.source, previewTag)
                            if (motion == ObjectFx.Motion.RAIN_BEHIND) scene = p.scene(sourceScene)
                            objects.add(previewTag)
                        } }
                    }, pick = { selectMotion(i) })
            })
        }
        hint(panel, "A IA reconhece ~80 tipos de objeto (caneca, copo, forno, TV, notebook, celular, planta, bolo, carro, gato, cachorro…). Caixinha de som e airfryer: marque com o dedo e escolha \"Vibrar com som\" ou \"Fumaça\". Com música na aba Festa, vibra na batida.")
    }

    /** ⚡ Tudo automático: luz/cor medidas na foto + estilo do feed + pele natural + objetos. */
    private fun autoAll() {
        val e = edit
        if (e == null) { if (r.isVideo) { r.adjust = r.adjust; Toast.makeText(this, "Auto para vídeo: use os filtros/estilo", Toast.LENGTH_SHORT).show() }; return }
        val style = AutoEdit.load(this)
        scope.launch {
            working.visibility = View.VISIBLE
            val norm = withContext(Dispatchers.Default) { val g = e.geometryPreview(); AutoEdit.analyze(g).also { g.recycle() } }
            val adj = if (style != null) AutoEdit.combine(norm, style.creative) else norm
            e.adjust = adj; r.adjust = adj
            if (style != null) { Looks.ALL.firstOrNull { it.name == style.look }?.let { r.look = it }; r.lookStrength = style.strength }
            if (e.hasFace && !e.beauty.enabled) e.beauty = com.aurora.cam.beauty.BeautyOptions.PRESETS["Pele"]!!.copy(smooth = 0.15f, glow = 0.05f, relight = 0.2f)
            val n = detectObjects()
            working.visibility = View.INVISIBLE
            recompute(0); buildTabs()
            Toast.makeText(this@StudioActivity, "⚡ Auto: luz e cor${if (style != null) " + seu estilo do feed" else ""}${if (e.hasFace) " + pele natural" else ""}${if (n > 0) " + $n objeto(s)" else ""}", Toast.LENGTH_LONG).show()
        }
    }

    // ------------------------------------------------------------------ ☀ ajustes

    private var selectedLight = -1
    private var moveLight = false
    private var lightEditOwner: PhotoEdit? = null

    /** Optional radial exposure points. The flat preview isolates the photo for precise placement. */
    private fun localLightingPanel() {
        val e = edit ?: run { hint(panel, "Abra uma foto para ajustar a luz por região."); return }
        if (lightEditOwner !== e) { lightEditOwner = e; selectedLight = -1; moveLight = false }
        if (selectedLight !in e.localLights.indices) selectedLight = -1

        fun updateSelected(change: (LocalLight) -> LocalLight) {
            val i = selectedLight
            e.localLights = e.localLights.mapIndexed { j, p -> if (j == i) change(p) else p }
            recompute(); view.invalidate()
        }

        view.lightTap = { x, y ->
            if (moveLight && selectedLight in e.localLights.indices) {
                updateSelected { e.moveLocalLight(it, x, y) }
                moveLight = false
            } else if (e.localLights.size < LocalLighting.MAX_POINTS) {
                e.localLights = e.localLights + e.newLocalLight(x, y)
                selectedLight = e.localLights.lastIndex
                recompute(0)
            } else Toast.makeText(this, "Limite de ${LocalLighting.MAX_POINTS} pontos; mova ou exclua um ponto.", Toast.LENGTH_SHORT).show()
            buildTabs()
        }
        view.lightMarkers = { e.localLightMarkers() to selectedLight }
        hint(panel, "Toque na foto para iluminar ou escurecer uma região. Prévia em 2D para posicionamento; filtros, beleza, animação e camadas são preservados ao sair.")
        val rows = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in e.localLights.indices) rows.addView(chip("Luz ${i + 1}", i == selectedLight) {
            selectedLight = i; moveLight = false; buildTabs()
        }, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(6) })
        if (e.localLights.isNotEmpty()) panel.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = true; addView(rows)
        }, LinearLayout.LayoutParams(-1, -2))

        val p = e.localLights.getOrNull(selectedLight)
        if (p != null) {
            slider(panel, { "Exposição %+.1f EV".format((it - 30) / 10f) }, 60,
                ((p.exposure + 3f) * 10).roundToInt().coerceIn(0, 60)) { value ->
                updateSelected { it.copy(exposure = (value - 30) / 10f) }
            }
            slider(panel, { "Intensidade $it%" }, 100, (p.strength * 100).roundToInt().coerceIn(0, 100)) {
                updateSelected { point -> point.copy(strength = it / 100f) }
            }
            slider(panel, { "Raio $it%" }, 100, (e.localLightRadius(p) * 100).roundToInt().coerceIn(0, 100)) {
                updateSelected { point -> e.resizeLocalLight(point, (it / 100f).coerceAtLeast(.01f)) }
            }
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(chip(if (moveLight) "Escolha o novo local" else "Mover ponto", moveLight) {
                moveLight = !moveLight; buildTabs()
            }, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(6) })
            actions.addView(chip("Excluir ponto", false) {
                e.localLights = e.localLights.filterIndexed { i, _ -> i != selectedLight }
                selectedLight = e.localLights.lastIndex; moveLight = false
                recompute(0); buildTabs()
            }, LinearLayout.LayoutParams(-2, dp(48)).apply { marginEnd = dp(6) })
            actions.addView(chip("Remover todos", false) {
                e.localLights = emptyList(); selectedLight = -1; moveLight = false
                recompute(0); buildTabs()
            }, LinearLayout.LayoutParams(-2, dp(48)))
            panel.addView(HorizontalScrollView(this).apply { addView(actions) })
        } else hint(panel, "Nenhum ponto selecionado. Toque diretamente na região a corrigir.")
    }

    private fun adjustPanel() {
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        top.addView(chip("↺ Zerar", false) { setAdjust(Adjust()); buildTabs() }, LinearLayout.LayoutParams(-2, dp(32)).apply { marginEnd = dp(6) })
        top.addView(chip("📋 Colar receita (Snapseed/Lightroom)", false) { pasteRecipe() }, LinearLayout.LayoutParams(-2, dp(32)).apply { marginEnd = dp(6) })
        top.addView(chip("💾 Salvar receita", false) { saveRecipe() }, LinearLayout.LayoutParams(-2, dp(32)))
        panel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(top) }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        val saved = Recipes.saved(this)
        if (saved.isNotEmpty()) chipRow(panel, saved.map { "⭐ " + it.first }, -1) { setAdjust(saved[it].second); buildTabs() }
        Adjust.FIELDS.forEachIndexed { i, name ->
            val cur = currentAdjust().get(i)
            val pos = i == 11 || i == 13   // nitidez/grão: só para cima
            if (pos) slider(panel, { "$name $it" }, 100, cur) { setAdjust(currentAdjust().set(i, it)) }
            else slider(panel, { v -> "$name ${if (v - 100 > 0) "+" else ""}${v - 100}" }, 200, cur + 100) { setAdjust(currentAdjust().set(i, it - 100)) }
        }
    }
    private fun pasteRecipe() {
        val et = android.widget.EditText(this).apply {
            hint = "Ex.: Brilho +15, Ambiente +30, Contraste -10, Saturação +5, Calor +8, Realces -20, Sombras +12, Estrutura 10"
            minLines = 3
            (getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager)?.primaryClip?.getItemAt(0)?.coerceToText(this@StudioActivity)?.let { setText(it) }
        }
        android.app.AlertDialog.Builder(this).setTitle("Colar receita").setView(et).setPositiveButton("Aplicar") { _, _ ->
            val (a, n) = Recipes.parse(et.text.toString())
            if (n == 0) Toast.makeText(this, "Não reconheci nenhum ajuste nessa receita", Toast.LENGTH_LONG).show()
            else { setAdjust(a); buildTabs(); Toast.makeText(this, "$n ajuste(s) aplicado(s) — salve com 💾 se gostar", Toast.LENGTH_SHORT).show() }
        }.setNegativeButton("Cancelar", null).show()
    }

    private fun saveRecipe() {
        val et = android.widget.EditText(this).apply { hint = "Nome da receita" }
        android.app.AlertDialog.Builder(this).setTitle("Salvar receita").setView(et).setPositiveButton("Salvar") { _, _ ->
            val n = et.text.toString().trim().ifEmpty { "Receita ${Recipes.saved(this).size + 1}" }
            Recipes.save(this, n, currentAdjust()); buildTabs()
        }.show()
    }

    private fun currentAdjust() = edit?.adjust ?: r.adjust
    private fun setAdjust(a: Adjust) {
        r.adjust = a
        edit?.let { it.adjust = a; recompute(120) } ?: view.invalidate()
    }

    // ------------------------------------------------------------------ Aa texto

    private fun textPanel() {
        val et = android.widget.EditText(this).apply {
            setText(txt.text); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); hint = "Escreva aqui"; textSize = 16f
            setOnFocusChangeListener { _, _ -> }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) { txt.text = e?.toString() ?: "" }
            })
        }
        panel.addView(et)
        chipRow(panel, Stickers3D.FONTS.map { it.first }, txt.font) { txt.font = it; buildTabs() }
        chipRow(panel, Stickers3D.STYLES, txt.style) { txt.style = it; buildTabs() }
        chipRow(panel, Stickers3D.ANIMS, txt.anim) { txt.anim = it; buildTabs() }
        val cr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (c in Stickers3D.COLORS) cr.addView(View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c); setStroke(dp(if (c == txt.color) 3 else 1), if (c == txt.color) com.aurora.cam.ui.Y2K.PINK else Color.GRAY) }
            setOnClickListener { txt.color = c; buildTabs() }
        }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(8); topMargin = dp(6) })
        panel.addView(cr)
        panel.addView(chip("＋ Adicionar texto", true) {
            if (txt.text.isBlank()) return@chip
            val st = Stickers3D.text(Stickers3D.TextSpec(txt.text, txt.font, txt.style, txt.color, txt.anim))
            val p = Placed(st, 0.5f, 0.2f + 0.1f * (r.stickers.size % 5), size = 0.6f, mode = Placed.Mode.FRONT)
            r.stickers += p; r.selected = p; showStickerBar(p)
        }, LinearLayout.LayoutParams(-2, dp(36)).apply { topMargin = dp(8) })
        hint(panel, "Fontes: Great Vibes, Pacifico, Playfair, Cinzel, Dancing Script e Monoton (Google Fonts, licença livre). Arraste e pince o texto na foto. Animação das letras começa junto com o post; no vídeo, use \"🤏 Pegar e jogar\" para pegar o texto com a mão.")
    }

    // ------------------------------------------------------------------ ▢ corte (foto)

    private fun cropPanel() {
        val e = edit ?: return
        val opts = listOf("Original" to null, "4:5 (feed)" to 4f / 5f, "1:1" to 1f, "9:16 (stories)" to 9f / 16f, "3:4" to 3f / 4f, "16:9" to 16f / 9f)
        chipRow(panel, opts.map { it.first }, opts.indexOfFirst { it.second == e.aspect }) { e.aspect = opts[it].second; recompute(0); buildTabs() }
        if (e.aspect != null) {
            slider(panel, { "Enquadrar ↔ $it%" }, 100, (e.panX * 100).roundToInt()) { e.panX = it / 100f; recompute() }
            slider(panel, { "Enquadrar ↕ $it%" }, 100, (e.panY * 100).roundToInt()) { e.panY = it / 100f; recompute() }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(chip("⟳ Girar", false) { e.rotation = (e.rotation + 90) % 360; recompute(0) }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        row.addView(chip("⇋ Espelhar", e.mirror) { e.mirror = !e.mirror; recompute(0); buildTabs() }, LinearLayout.LayoutParams(-2, dp(34)))
        panel.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    // ------------------------------------------------------------------ ✂ trecho (vídeo)

    private fun trimPanel() {
        val v = r.video ?: return
        val d = v.duration
        val tenths = (d * 10).toInt()
        slider(panel, { "Início %.1fs".format(it / 10f) }, tenths, (r.trimA * 10).roundToInt()) { r.trimA = (it / 10f).coerceAtMost(min(r.trimB, d) - 0.3f).coerceAtLeast(0f); view.restart() }
        slider(panel, { "Fim %.1fs".format(it / 10f) }, tenths, (min(r.trimB, d) * 10).roundToInt()) { r.trimB = (it / 10f).coerceAtLeast(r.trimA + 0.3f); view.restart() }
        val sp = listOf(0.5f, 0.75f, 1f, 1.5f, 2f)
        chipRow(panel, sp.map { "${it}x" }, sp.indexOf(r.speed)) { r.speed = sp[it]; view.restart(); buildTabs() }
        panel.addView(Switch(this).apply {
            text = "Manter o som original (velocidade 1x, sem travadas)"; setTextColor(Color.WHITE); isChecked = origAudio
            setOnCheckedChangeListener { _, x -> origAudio = x }
        })
    }

    private fun parallaxPanel() {
        panel.addView(Switch(this).apply {
            text = "Foto 3D (parallax animado)"; setTextColor(Color.WHITE); isChecked = r.use3D
            setOnCheckedChangeListener { _, v -> r.use3D = v; if (v) { val b = r.flat; if (b != null) scope.launch { working.visibility = View.VISIBLE; rebuild3D(b); working.visibility = View.INVISIBLE } }; buildTabs() }
        })
        if (!r.use3D) { hint(panel, "Liga a câmera 3D: você se descola do fundo, e as figurinhas podem passar por trás de você. Exporta como vídeo."); return }
        val ms = Scene3D.Motion.entries
        val sample = mediaSample()
        val scene = r.scene
        val motions = ms.map { motion ->
            EffectPreviewGrid.Tile("3d/${sample?.key}/${System.identityHashCode(scene)}/${motion.name}", motion.label, motion == r.motion,
                "Preparando 3D", render = { if (scene == null) null else sample?.let { p -> p.studio {
                    this.scene = p.scene(scene); use3D = true; this.motion = motion; noHoles = false
                } } }, pick = { r.motion = motion; buildTabs() })
        }
        effectGrid.add(panel, motions)
        slider(panel, { "Profundidade ${it}%" }, 200, (r.amount * 100).roundToInt()) { r.amount = it / 100f }
        panel.addView(Switch(this).apply {
            text = "Sem buracos (você um pouco maior e o movimento volta antes de mostrar o fundo escondido)"; setTextColor(Color.WHITE); textSize = 12f; isChecked = r.noHoles
            setOnCheckedChangeListener { _, v -> r.noHoles = v; r.scene?.personScale = 1f }
        })
        slider(panel, { "Ciclo %.1f s".format(2f + it / 10f) }, 60, ((r.period - 2f) * 10).roundToInt()) { r.period = 2f + it / 10f }
        if (r.scene?.personLayer != null && edit != null) {
            val got = bgHint != null && bgHintKey == edit?.geomKey()
            panel.addView(chip(if (got) "🫨 Fundo de verdade: ${((r.scene?.realBg ?: 0f) * 100).roundToInt()}% do buraco (refazer)" else "🫨 Pegar o fundo de verdade (Live Photo ou vídeo do lugar)", got) { realBackground() },
                LinearLayout.LayoutParams(-2, dp(36)).apply { topMargin = dp(8) })
        }
        hint(panel, if (pending3D) "Preparando a foto e o fundo 3D… a prévia plana fica disponível."
        else if (r.scene == null) "A cena 3D ainda não está pronta. Desligue e ligue para tentar novamente."
        else if (r.scene?.personLayer == null) "Não achei uma pessoa na foto: o 3D usa só a profundidade do cenário."
        else "A IA separou você do fundo e reconstruiu o que fica atrás. Com 🫨, o movimento da sua mão numa Live Photo (ou num vídeo curto no mesmo lugar, mexendo o celular devagar) mostra o fundo de verdade atrás de você; a IA só completa o que nenhum quadro mostrou. Adesivos no modo \"Sai de trás\" ou \"Órbita\" passam por trás de você.")
    }

    private fun stickerPanel() {
        val packs = listOf("GIF", "👾 Pixel") + Stickers3D.PACKS + Stickers.PACKS.map { "✦ $it" }
        if (pack == "GIF") { gifPanel(packs); return }
        chipRow(panel, packs, packs.indexOf(pack).coerceAtLeast(0)) { pack = packs[it]; buildTabs() }
        val list = if (pack == "👾 Pixel") PixelArt.STICKERS else if (pack.startsWith("✦ ")) Stickers.ALL.filter { it.pack == pack.removePrefix("✦ ") } else Stickers3D.ALL.filter { it.pack == pack }
        val grid = android.widget.GridLayout(this).apply { rowCount = 2; orientation = android.widget.GridLayout.VERTICAL }
        for (s in list) {
            val iv = ImageView(this).apply {
                setImageBitmap(thumb(s)); setPadding(dp(4), dp(4), dp(4), dp(4))
                background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.argb(30, 255, 255, 255)) }
                contentDescription = s.name
                setOnClickListener { addSticker(s) }
            }
            grid.addView(iv, android.widget.GridLayout.LayoutParams().apply { width = dp(64); height = dp(64); setMargins(0, 0, dp(6), dp(6)) })
        }
        panel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(grid) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        hint(panel, "Toque para pôr. Arraste para mover, pince para tamanho e giro. Figurinhas 3D: Microsoft Fluent Emoji (licença MIT).")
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
        val p = if (sc != null && sc.personLayer != null && !r.isVideo && r.use3D)
            Placed(s, (sc.pcx + side * sc.pw * (0.55f + 0.1f * (n % 3))).coerceIn(0.1f, 0.9f), (sc.pcy - sc.ph * (0.25f - 0.12f * (n % 4))).coerceIn(0.1f, 0.9f))
        else Placed(s, 0.3f + 0.4f * ((n * 0.37f) % 1f), 0.25f + 0.5f * ((n * 0.61f) % 1f), mode = Placed.Mode.FRONT)
        r.stickers += p; r.selected = p; showStickerBar(p)
    }

    private fun showStickerBar(p: Placed?) {
        stickerBar.removeAllViews()
        if (p == null) { stickerBar.visibility = View.GONE; return }
        stickerBar.visibility = View.VISIBLE
        val modes = if (r.isVideo || !r.use3D) listOf(Placed.Mode.FRONT, Placed.Mode.RAIN) else Placed.Mode.entries
        for (m in modes) stickerBar.addView(chip(m.label, p.mode == m) { p.mode = m; showStickerBar(p) }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        // física: jogar com o dedo (solte com velocidade) — e no vídeo, presa ao rosto/mão ou pegar com a pinça
        stickerBar.addView(chip("🫳 Jogar com o dedo", p.thrown) {
            p.thrown = !p.thrown; if (p.thrown) { p.attach = Interact.Attach.NONE; Toast.makeText(this, "Arraste e solte com força: ela voa, cai e quica", Toast.LENGTH_SHORT).show() }
            showStickerBar(p)
        }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        if (r.isVideo) for (a in Interact.Attach.entries.drop(1)) stickerBar.addView(chip(a.label, p.attach == a) {
            val go = {
                val tr = track
                if (tr != null) {
                    p.attach = if (p.attach == a) Interact.Attach.NONE else a; p.thrown = false
                    Interact.bind(tr, p, r.currentSrcT, r.aspect)
                    if (p.attach == Interact.Attach.GRAB) Toast.makeText(this, "Junte polegar e indicador perto do texto para pegar; abra para jogar. Duas mãos em pinça: aumentar.", Toast.LENGTH_LONG).show()
                    showStickerBar(p)
                }
            }
            if (track == null) ensureTrack { go() } else go()
        }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        // camadas: quais partes (suas ou objetos) ficam NA FRENTE desta figurinha — dá até para passar entre os dedos
        if (!r.isVideo) stickerBar.addView(chip("🫥 Na frente dela" + if (p.behind.isNotEmpty()) " (${p.behind.size})" else "", p.behind.isNotEmpty()) { chooseFront(p) },
            LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        stickerBar.addView(chip("⧉ Duplicar", false) {
            val q = Placed(p.sticker, (p.x + 0.08f).coerceAtMost(1f), (p.y + 0.06f).coerceAtMost(1f), p.size, p.rot, p.mode)
            r.stickers += q; r.selected = q; showStickerBar(q)
        }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        stickerBar.addView(chip("🗑", false) { r.stickers.remove(p); r.selected = null; showStickerBar(null) }, LinearLayout.LayoutParams(-2, dp(34)))
    }

    private fun filterPanel() {
        val cats = Looks.CATEGORIES
        if (lookCat !in cats) lookCat = r.look.category.takeIf { it in cats } ?: cats[0]
        chipRow(panel, cats, cats.indexOf(lookCat)) { lookCat = cats[it]; buildTabs() }
        val list = listOf(Looks.ALL[0]) + Looks.ALL.filter { it.category == lookCat && it.name != "Original" }
        val sample = mediaSample()
        effectGrid.add(panel, list.map { look ->
            EffectPreviewGrid.Tile("look/${sample?.key}/${look.name}", look.name, look == r.look,
                render = { sample?.look(look) }, pick = { r.look = look; buildTabs() })
        })
        hint(panel, "Prévias quadradas da sua imagem, intensidade máxima; efeitos animados mostram um quadro representativo.")
        slider(panel, { "Intensidade ${it}%" }, 100, (r.lookStrength * 100).roundToInt()) { r.lookStrength = it / 100f }
        // ⭐ estilo do feed: a mesma receita em todas as fotos (cada uma normalizada antes)
        val st = AutoEdit.load(this)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(chip("⭐ Salvar como estilo do meu feed", false) {
            AutoEdit.save(this, AutoEdit.FeedStyle(r.look.name, r.lookStrength, AutoEdit.creativePart(currentAdjust())))
            Toast.makeText(this, "Estilo salvo: o ⚡ Auto aplica em todas as fotos", Toast.LENGTH_LONG).show(); buildTabs()
        }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        if (st != null) row.addView(chip("Aplicar meu estilo (${st.look})", true) { autoAll() }, LinearLayout.LayoutParams(-2, dp(34)))
        panel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        filmSection()
        hint(panel, "${Looks.ALL.size - 1} filtros em ${Looks.CATEGORIES.size} categorias, a maioria animada (poeira e cintilação de filme, REC de filmadora, VHS, bokeh, brilhos, holográfico, lasers). A animação aparece no vídeo exportado.")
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
            text = s; setTextColor(com.aurora.cam.ui.Y2K.PINK); textSize = 11f; typeface = com.aurora.cam.ui.Y2K.pixelFont(context); setPadding(0, dp(10), 0, 0)
        })
        fun on() { if (r.isVideo) r.partyOn = true else r.partyPhoto = true }
        label("TRAVADAS (TIPO JOGO) — ESCOLHA UMA")
        val ls = PartyFx.Lag.entries
        val sample = mediaSample()
        val scene = r.scene
        effectGrid.add(panel, ls.map { lag ->
            EffectPreviewGrid.Tile("party-lag/${sample?.key}/${lag.name}/${System.identityHashCode(scene)}", lag.label, lag == r.lag,
                render = { sample?.let { p -> p.studio(PreviewSample.partyTime(lag, PartyFx.Fx.HUD)) {
                    this.scene = p.scene(scene); use3D = true; partyPhoto = true; noHoles = false
                    this.lag = lag; effects.clear(); effects.add(PartyFx.Fx.HUD)
                } } }, pick = { r.lag = lag; on(); buildTabs() })
        })
        label("EFEITOS — LIGUE QUANTOS QUISER")
        effectGrid.add(panel, PartyFx.Fx.entries.filter { !r.isVideo || it != PartyFx.Fx.AURA }.map { fx ->
            val sel = fx in r.effects
            EffectPreviewGrid.Tile("party-fx/${sample?.key}/${fx.name}/${System.identityHashCode(scene)}", fx.label, sel,
                if (fx == PartyFx.Fx.AURA) "Requer recorte" else "Sem prévia",
                render = { if (fx == PartyFx.Fx.AURA && scene?.personLayer == null) null else sample?.let { p -> p.studio(PreviewSample.partyTime(PartyFx.Lag.GAME, fx)) {
                    this.scene = p.scene(scene); use3D = true; partyPhoto = true; noHoles = false
                    lag = PartyFx.Lag.GAME; effects.clear(); effects.add(fx)
                } } }, pick = { if (sel) r.effects.remove(fx) else r.effects.add(fx); on(); buildTabs() })
        })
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
        val durs = listOf<Float?>(null, 15f, 30f, 60f, 90f)
        chipRow(panel, listOf("Duração auto", "15s Stories", "30s", "60s", "90s Reels"), durs.indexOf(r.exportOverride)) { r.exportOverride = durs[it]; buildTabs() }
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
        if (requestCode == PICK_SCAN && resultCode == RESULT_OK) { data?.data?.let { runRecover(it) }; return }
        if (requestCode == PICK_GIF && resultCode == RESULT_OK) data?.data?.let { u ->
            scope.launch {
                working.visibility = View.VISIBLE
                val g = withContext(Dispatchers.IO) { contentResolver.openInputStream(u)?.use { it.readBytes() }?.let { GifDecoder.decode(it) } }
                working.visibility = View.INVISIBLE
                if (g == null) Toast.makeText(this@StudioActivity, "Esse arquivo não é um GIF", Toast.LENGTH_SHORT).show() else addGif(g)
            }
            return
        }
        if (requestCode == PICK && resultCode == RESULT_OK) data?.data?.let { load(it) }
        else if (requestCode == PICK && edit == null && r.flat == null && r.scene == null && r.video == null) finish()
    }

    private fun setBusy(s: String?) { busy.text = s ?: ""; busy.visibility = if (s == null) View.GONE else View.VISIBLE }

    private fun load(uri: Uri) {
        val mime0 = contentResolver.getType(uri) ?: ""
        // Live Photo: editar a foto ou o vídeo da Live
        if (mime0.startsWith("image") && !liveAsked && Media.isLive(this, uri)) {
            liveAsked = true
            android.app.AlertDialog.Builder(this).setTitle("Live Photo")
                .setItems(arrayOf("📷 Editar a foto", "🎬 Editar o vídeo da Live")) { _, w ->
                    if (w == 1) scope.launch {
                        val f = withContext(Dispatchers.IO) { Media.liveVideo(this@StudioActivity, uri) }
                        if (f == null) { Toast.makeText(this@StudioActivity, "Não achei o vídeo dentro dessa Live", Toast.LENGTH_LONG).show(); load(uri) }
                        else load(Uri.fromFile(f))
                    } else load(uri)
                }.setOnCancelListener { load(uri) }.show()
            return
        }
        val mime = if (uri.scheme == "file" && uri.path?.endsWith(".mp4") == true) "video/mp4" else mime0
        // Cancela a foto em edição antes de abrir outra mídia.
        renderJob?.cancel(); ++build3DGen; pending3D = false; r.scene?.cancelPendingSafety()
        bgHint = null; bgHintKey = null
        if (mime == "image/gif" || uri.path?.endsWith(".gif") == true) {
            // GIF vira vídeo editável (figurinhas, filtros, festa) e sai como MP4
            r.stickers.clear(); r.objects.clear(); r.selected = null; showStickerBar(null)
            protectSel.clear(); popSel.clear(); partsA = null; partsFor = null; track = null; r.track = null
            r.protectCut = null; r.popCut = null; r.popBox = null; r.videoMasks = null
            scope.launch {
                setBusy("Abrindo o GIF…")
                val v = withContext(Dispatchers.IO) { contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let { GifDecoder.decode(it, 720, 300) }?.let { VideoSource.fromGif(it) } }
                setBusy(null)
                if (v == null) { Toast.makeText(this@StudioActivity, "Não consegui ler esse GIF", Toast.LENGTH_LONG).show(); return@launch }
                r.video = v; r.scene = null; r.flat = null; edit = null; videoUri = null
                r.trimA = 0f; r.trimB = v.duration; r.speed = 1f; r.partyOn = false; tab = 0
                buildTabs(); view.requestLayout(); view.invalidate()
            }
            return
        }
        r.stickers.clear(); r.objects.clear(); r.selected = null; showStickerBar(null)
        // partes/rastreio são da mídia anterior
        protectSel.clear(); popSel.clear(); partsA = null; partsFor = null; track = null; r.track = null
        r.protectCut = null; r.popCut = null; r.popBox = null; r.videoMasks = null
        scope.launch {
            if (mime.startsWith("video")) {
                setBusy("Lendo o vídeo…")
                val v = withContext(Dispatchers.Default) { VideoSource.load(this@StudioActivity, uri, maxSec = 20f) { p -> runOnUiThread { setBusy("Lendo o vídeo… ${(p * 100).toInt()}%") } } }
                setBusy(null)
                if (v == null) { Toast.makeText(this@StudioActivity, "Não consegui ler esse vídeo", Toast.LENGTH_LONG).show(); return@launch }
                r.video = v; r.scene = null; r.flat = null; edit = null; videoUri = uri
                r.trimA = 0f; r.trimB = v.duration; r.speed = 1f; r.partyOn = false; tab = 0
            } else {
                setBusy("Abrindo a foto…")
                val e = withContext(Dispatchers.Default) {
                    try { PhotoEdit(this@StudioActivity, uri, faceMesh).also { it.warmFace() } } catch (t: Throwable) { android.util.Log.e("AuroraEditor", "foto", t); null }
                }
                setBusy(null)
                if (e == null) { Toast.makeText(this@StudioActivity, "Não consegui abrir essa foto", Toast.LENGTH_LONG).show(); return@launch }
                edit = e; r.video = null; r.scene = null; r.use3D = false; r.partyPhoto = false; videoUri = null; tab = 0; makeupSampleKey = ""; makeupSample = null
                r.adjust = Adjust()
                recompute(0)
            }
            buildTabs(); view.requestLayout(); view.invalidate()
        }
    }

    // ------------------------------------------------------------------ exportar

    private fun export() {
        if (edit == null && r.video == null) { pick(); return }
        if (r.isVideo) { exportVideo(); return }
        val anim = r.use3D || r.partyPhoto || r.popOn
        android.app.AlertDialog.Builder(this).setTitle("Salvar como")
            .setItems(arrayOf("📷 Foto (JPEG, resolução máxima)" + if (anim) " — sem animação" else "", "🎬 Vídeo animado (MP4)")) { _, w ->
                if (w == 0) exportPhoto() else exportVideo()
            }.show()
    }

    private fun share(uri: Uri, mime: String) {
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "Postar em…"))
    }

    /** Foto final em resolução cheia: beleza + ajustes + corte + figurinhas/texto + filtro. */
    private fun exportPhoto() {
        val e = edit ?: return
        val sel = r.selected; r.selected = null
        view.playing = false
        setBusy("Salvando a foto em resolução máxima…")
        scope.launch {
            val uri = withContext(Dispatchers.Default) {
                try {
                    val full = e.renderFull()
                    val out = Bitmap.createBitmap(full.width, full.height, Bitmap.Config.ARGB_8888)
                    val keepFlat = r.flat; val k3 = r.use3D; val kp = r.partyPhoto
                    val keepProt = r.protectCut; val keepPop = r.popCut
                    // partes em resolução cheia (recortes nítidos)
                    partsA?.let { a ->
                        Parts.union(popSel.mapNotNull { partMask(it) })?.let { m -> r.popCut = Matte.cut(full, connected(m, a), a.w, a.h) }
                        Parts.union(protectSel.mapNotNull { partMask(it) })?.let { m -> val raw = e.renderFull(color = false); r.protectCut = Matte.cut(raw, m, a.w, a.h); raw.recycle() }
                    }
                    r.flat = full; r.use3D = false; r.partyPhoto = false
                    try { r.draw(Canvas(out), full.width.toFloat(), full.height.toFloat(), 0.6f) }
                    finally { r.flat = keepFlat; r.use3D = k3; r.partyPhoto = kp; r.protectCut = keepProt; r.popCut = keepPop }
                    Looks.softwareGlow(out, Looks.scaled(r.look, r.lookStrength))
                    full.recycle()
                    val f = java.io.File(cacheDir, "edit_${System.nanoTime()}.jpg")
                    f.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 96, it) }
                    out.recycle()
                    Mp4Writer.saveToGallery(contentResolver, f, "image/jpeg", "AUR_EDIT_${System.currentTimeMillis()}.jpg")
                } catch (t: Throwable) { android.util.Log.e("AuroraEditor", "salvar foto", t); null }
            }
            setBusy(null); r.selected = sel; view.playing = true; view.invalidate()
            if (uri == null) { Toast.makeText(this@StudioActivity, "Falha ao salvar a foto", Toast.LENGTH_LONG).show(); return@launch }
            Toast.makeText(this@StudioActivity, "Foto salva na galeria ✓", Toast.LENGTH_SHORT).show()
            share(uri, "image/jpeg")
        }
    }

    private fun exportVideo() {
        if (!r.isVideo && (r.use3D || r.partyPhoto) && (pending3D || r.scene == null)) {
            Toast.makeText(this, if (pending3D) "Aguarde a cena 3D terminar antes de exportar." else "A cena 3D não está pronta. Tente ativá-la de novo.", Toast.LENGTH_LONG).show()
            return
        }
        val a = r.aspect
        var w: Int; var h: Int
        if (a <= 1f) { w = 1080; h = (1080 / a).roundToInt(); if (h > 1920) { h = 1920; w = (1920 * a).roundToInt() } }
        else { h = 1080; w = (1080 * a).roundToInt(); if (w > 1920) { w = 1920; h = (1920 / a).roundToInt() } }
        val fps = 30
        val secs = r.exportSeconds()
        val frames = (secs * fps).roundToInt()
        val sel = r.selected; r.selected = null
        view.playing = false
        stopMusic()
        val mUri = if (r.music != null && musicInVideo) musicUri else null
        // som original do vídeo: só sem travadas e em 1x (senão ficaria fora de sincronia)
        val keepOrig = r.isVideo && origAudio && !r.partyOn && r.speed == 1f && mUri == null
        setBusy("Criando o vídeo… 0%")
        scope.launch {
            val uri = withContext(Dispatchers.Default) {
                try {
                    val aac = when {
                        mUri != null -> Music.decode(this@StudioActivity, mUri, musicStart, secs + 0.5f)?.let { Music.encodeAac(it, secs) }
                        keepOrig -> videoUri?.let { Music.decode(this@StudioActivity, it, r.trimA, secs + 0.3f)?.let { d -> Music.encodeAac(d, secs) } }
                        else -> null
                    }
                    r.blockingSafe = true
                    Mp4Writer.export(contentResolver, cacheDir, w, h, fps, frames, { p -> runOnUiThread { setBusy("Criando o vídeo… ${(p * 100).toInt()}%") } }, aac) { c, _, t ->
                        c.drawColor(Color.BLACK)
                        c.scale((w / 16 * 16).toFloat() / w, (h / 16 * 16).toFloat() / h)
                        r.draw(c, w.toFloat(), h.toFloat(), t)
                    }
                } catch (e: Throwable) { android.util.Log.e("AuroraStudio", "export", e); null }
            }
            r.blockingSafe = false
            setBusy(null); r.selected = sel; view.playing = true; restartPreview(); view.invalidate()
            if (uri == null) { Toast.makeText(this@StudioActivity, "Falha ao criar o vídeo", Toast.LENGTH_LONG).show(); return@launch }
            Toast.makeText(this@StudioActivity, "Vídeo salvo na galeria ✓", Toast.LENGTH_SHORT).show()
            share(uri, "video/mp4")
        }
    }

    // ------------------------------------------------------------------ ✂ partes (IA): sem filtro / sai do quadro

    private var partsA: Parts.Analysis? = null
    private var partsMasks: Map<Parts.Kind, FloatArray> = emptyMap()
    private var partsFor: String? = null
    private val protectSel = LinkedHashSet<String>()
    private val popSel = LinkedHashSet<String>()
    private var partsBusy = false

    private fun objMask(o: ObjectFx.Tag, w: Int, h: Int): FloatArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        val dst = android.graphics.RectF(o.rect.left * w, o.rect.top * h, o.rect.right * w, o.rect.bottom * h)
        o.mask?.let { c.drawBitmap(it, null, dst, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)) } ?: c.drawRect(dst, android.graphics.Paint().apply { color = Color.WHITE })
        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h); b.recycle()
        return FloatArray(w * h) { (px[it] ushr 24) / 255f }
    }

    private fun partMask(key: String): FloatArray? {
        val a = partsA ?: return null
        if (key.startsWith("obj:")) return r.objects.getOrNull(key.removePrefix("obj:").toInt())?.let { objMask(it, a.w, a.h) }
        return partsMasks[Parts.Kind.valueOf(key)]
    }
    private fun partLabel(key: String) = if (key.startsWith("obj:")) "📦 " + (r.objects.getOrNull(key.removePrefix("obj:").toInt())?.label ?: "Objeto") else Parts.Kind.valueOf(key).label

    /** Roda a IA de partes na foto (uma vez por corte). */
    private fun ensureParts(then: () -> Unit) {
        if (r.isVideo) { ensureTrack(then); return }
        val e = edit ?: return
        if (partsA != null && partsFor == e.geomKey()) { then(); return }
        if (partsBusy) return
        partsBusy = true
        scope.launch {
            working.visibility = View.VISIBLE
            val key = e.geomKey()
            val (a, m) = withContext(Dispatchers.Default) {
                val g = e.geometryPreview()
                val a = Parts.analyze(this@StudioActivity, g); g.recycle()
                a to (a?.let { Parts.split(it) } ?: emptyMap())
            }
            partsA = a; partsMasks = m; partsFor = key; partsBusy = false; working.visibility = View.INVISIBLE
            if (a == null) Toast.makeText(this@StudioActivity, "A IA de partes não rodou neste celular", Toast.LENGTH_LONG).show()
            then()
        }
    }

    /** Refaz os recortes "sem filtro" e "sai do quadro" com a escolha atual. */
    private fun applyParts() {
        if (r.isVideo) { applyVideoParts(); return }
        val a = partsA; val flat = r.flat; val e = edit
        if (a == null || flat == null || e == null) return
        val prot = Parts.union(protectSel.mapNotNull { partMask(it) })
        val pop = Parts.union(popSel.mapNotNull { partMask(it) })
        scope.launch {
            val (pc, cc) = withContext(Dispatchers.Default) {
                val pcut = prot?.let { m -> val raw = e.renderPreview(color = false); Matte.cut(raw, m, a.w, a.h).also { raw.recycle() } }
                val ccut = pop?.let { m -> Matte.cut(flat, connected(m, a), a.w, a.h) }
                pcut to ccut
            }
            r.protectCut = pc; r.popCut = cc; r.popBox = pop?.let { Parts.bounds(it, a.w, a.h) }
            view.invalidate()
        }
    }

    /** A parte que sai + o resto do corpo fora da moldura ligado a ela (braço, manga). */
    private fun connected(m: FloatArray, a: Parts.Analysis): FloatArray {
        val pb = Parts.bounds(m, a.w, a.h) ?: return m
        val keep = r.popBox; r.popBox = pb
        val card = r.cardRect(1f, 1f); r.popBox = keep
        return Parts.connectOutside(m, partsMasks[Parts.Kind.PERSON], a.w, a.h, card, r.usedSide)
    }

    /** Escolher o que fica na frente da figurinha (ela passa por trás). */
    private fun chooseFront(p: Placed) {
        ensureParts {
            val order = listOf(Parts.Kind.THUMB, Parts.Kind.INDEX, Parts.Kind.MIDDLE, Parts.Kind.RING, Parts.Kind.PINKY, Parts.Kind.PALM, Parts.Kind.HANDS,
                Parts.Kind.ARMS, Parts.Kind.FACE, Parts.Kind.HAIR, Parts.Kind.NECK, Parts.Kind.CLOTHES, Parts.Kind.ACCESSORIES, Parts.Kind.LEGS, Parts.Kind.PERSON)
            val keys = order.filter { it in partsMasks.keys }.map { it.name } + r.objects.indices.map { "obj:$it" }
            if (keys.isEmpty()) { Toast.makeText(this, "Não achei partes nesta foto", Toast.LENGTH_SHORT).show(); return@ensureParts }
            val checked = BooleanArray(keys.size) { keys[it] in p.behind }
            android.app.AlertDialog.Builder(this).setTitle("O que fica na frente dela?")
                .setMultiChoiceItems(keys.map { partLabel(it) }.toTypedArray(), checked) { _, i, v -> checked[i] = v }
                .setPositiveButton("Pronto") { _, _ ->
                    p.behind.clear(); keys.forEachIndexed { i, k -> if (checked[i]) p.behind += k }
                    refreshOccluders(); showStickerBar(p)
                }
                .setNeutralButton("Na frente de tudo") { _, _ -> p.behind.clear(); view.invalidate(); showStickerBar(p) }
                .setNegativeButton("Cancelar", null).show()
        }
    }

    /** Recortes finos das partes que ficam na frente de cada figurinha. */
    private fun refreshOccluders() {
        val a = partsA ?: return; val flat = r.flat ?: return
        val need = r.stickers.filter { it.behind.isNotEmpty() }.associate { it.behindKey to it.behind.toList() }
        scope.launch {
            val made = withContext(Dispatchers.Default) {
                need.mapValues { (_, ks) -> Parts.union(ks.mapNotNull { partMask(it) })?.let { m -> Matte.cut(flat, m, a.w, a.h) } }
            }
            r.occluders.clear(); for ((k, b) in made) if (b != null) r.occluders[k] = b
            view.invalidate()
        }
    }

    private fun sec(s: String) = panel.addView(TextView(this).apply {
        text = s; setTextColor(com.aurora.cam.ui.Y2K.PINK); textSize = 11f; typeface = com.aurora.cam.ui.Y2K.pixelFont(context); setPadding(0, dp(10), 0, 0)
    })

    private fun multiRow(keys: List<String>, sel: MutableSet<String>) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (k in keys) row.addView(chip((if (k in sel) "✓ " else "") + partLabel(k), k in sel) {
            if (!sel.remove(k)) sel.add(k); applyParts(); buildTabs()
        }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        panel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }

    private fun partsPanel() {
        val ready = if (r.isVideo) track != null else partsA != null && partsFor == edit?.geomKey()
        if (!ready) {
            hint(panel, if (r.isVideo) "A IA vai seguir suas mãos, rosto, cabelo e roupa em cada quadro do vídeo." else "A IA está separando mãos, braços, rosto, cabelo, roupa e objetos…")
            if (r.isVideo) panel.addView(chip("🔍 Analisar o vídeo (mãos, rosto e partes)", true) { ensureTrack { buildTabs() } }, LinearLayout.LayoutParams(-2, dp(36)).apply { topMargin = dp(8) })
            else ensureParts { buildTabs() }
            return
        }
        val keys = (if (r.isVideo) trackKinds() else partsMasks.keys.toList()).map { it.name } +
            (if (r.isVideo) emptyList() else r.objects.indices.map { "obj:$it" })
        sec("🚫 SEM FILTRO — ESSAS PARTES FICAM COM A COR ORIGINAL")
        multiRow(keys, protectSel)
        sec("🖼 SAI DO QUADRO — A PARTE ESCAPA DA MOLDURA")
        multiRow(keys, popSel)
        if (popSel.isNotEmpty()) {
            val an = StudioRenderer.PopAnim.entries
            chipRow(panel, an.map { it.label }, an.indexOf(r.popAnim)) { r.popAnim = an[it]; buildTabs() }
            chipRow(panel, listOf("Sai: auto", "por cima", "por baixo", "pela esquerda", "pela direita"), r.popSide + 1) { r.popSide = it - 1; buildTabs() }
            chipRow(panel, listOf("Polaroid", "Borda fina", "Sem borda"), r.frameStyle) { r.frameStyle = it; buildTabs() }
        }
        hint(panel, "IA de partes (MediaPipe): pele do rosto, cabelo, roupa e acessórios por pixel; mãos, braços e pernas pelo esqueleto (21 pontos por mão). Objetos marcados em 🪄 Objetos também aparecem aqui.")
    }

    // ------------------------------------------------------------------ ⏱ linha do tempo

    private fun timelinePanel() {
        val L = r.exportSeconds()
        fun now() = view.currentTime() % L
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun add(label: String, on: Boolean = false, f: () -> Unit) = row.addView(chip(label, on) { f(); buildTabs() }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        add(if (view.paused) "▶ Tocar" else "⏸ Pausar", true) { if (view.paused) view.resume() else view.pauseAt(now()) }
        val p = r.selected
        if (p != null) {
            add("⇤ Entra aqui") { p.tIn = now().coerceAtMost(if (p.tOut < Float.MAX_VALUE) p.tOut - 0.2f else L) }
            add("Sai aqui ⇥") { p.tOut = now().coerceAtLeast(p.tIn + 0.2f) }
            add("✂ Dividir aqui") {
                val t = now()
                if (t > p.tIn + 0.2f && t < p.tOut - 0.2f) {
                    val q = Placed(p.sticker, p.x, p.y, p.size, p.rot, p.mode).apply { tIn = t; tOut = p.tOut; attach = p.attach; relX = p.relX; relY = p.relY; relSize = p.relSize; thrown = p.thrown }
                    p.tOut = t; r.stickers.add(r.stickers.indexOf(p) + 1, q); r.selected = q; showStickerBar(q)
                }
            }
            add("↔ O post todo") { p.tIn = 0f; p.tOut = Float.MAX_VALUE }
        }
        panel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        val tl = TimelineView(this, r, view).apply {
            musicLabel = if (r.music != null) musicName.ifEmpty { "Música" } else null
            onSelect = { showStickerBar(it) }
            onChange = { view.invalidate() }
        }
        panel.addView(tl, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        hint(panel, if (r.stickers.isEmpty()) "Ponha figurinhas ou textos para eles aparecerem aqui como faixas." else
            "Toque na régua para ir a um momento (a prévia pausa ali). Arraste as pontas de uma faixa para quando ela entra e sai; o meio para mover." +
                if (r.isVideo) " Na tira de cima, as alças rosa cortam o trecho do vídeo." else "")
    }

    // ---- 🫨 fundo de verdade (tremedeira da Live Photo ou vídeo curto do mesmo lugar)
    private var bgHint: BgRecover.Result? = null
    private var bgHintKey: String? = null
    private val PICK_SCAN = 10

    private fun realBackground() {
        val e = edit ?: return
        scope.launch {
            val live = withContext(Dispatchers.IO) { try { if (Media.isLive(this@StudioActivity, e.uri)) Media.liveVideo(this@StudioActivity, e.uri) else null } catch (_: Exception) { null } }
            if (live != null) runRecover(Uri.fromFile(live))
            else {
                Toast.makeText(this@StudioActivity, "Essa foto não é Live. Escolha um vídeo curto no mesmo lugar (mexa o celular devagar de um lado pro outro)", Toast.LENGTH_LONG).show()
                @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("video/*"), PICK_SCAN)
            }
        }
    }

    /** Quadros espalhados pelo vídeo, já girados e com o mesmo corte da foto. */
    private fun scanFrames(uri: Uri, n: Int, e: PhotoEdit): List<Bitmap> {
        val mr = android.media.MediaMetadataRetriever()
        return try {
            mr.setDataSource(this, uri)
            val dur = mr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return emptyList()
            val rot = mr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            (0 until n).mapNotNull { k ->
                val f = mr.getScaledFrameAtTime(dur * 1000L * k / n, android.media.MediaMetadataRetriever.OPTION_CLOSEST, 1280, 1280) ?: return@mapNotNull null
                val g = if (rot != 0) Bitmap.createBitmap(f, 0, 0, f.width, f.height, android.graphics.Matrix().apply { postRotate(rot.toFloat()) }, true) else f
                e.orient(g)
            }
        } catch (_: Exception) { emptyList() } finally { mr.release() }
    }

    private fun runRecover(uri: Uri) {
        val e = edit ?: return; val base = r.flat?.let { base3D(it) } ?: return
        scope.launch {
            setBusy("Procurando o fundo atrás de você nos quadros…")
            val res = withContext(Dispatchers.Default) {
                try {
                    val frames = scanFrames(uri, 14, e)
                    val pf = synchronized(faceMesh) { faceMesh.person(base, 0) } ?: return@withContext null
                    val s = 360f / maxOf(base.width, base.height); val mw = (base.width * s).toInt(); val mh = (base.height * s).toInt()
                    val km = FloatArray(mw * mh) { i -> pf((i % mw + 0.5f) / mw, (i / mw + 0.5f) / mh) }
                    BgRecover.recover(base, km, mw, mh, frames, { b, w, h ->
                        synchronized(faceMesh) { faceMesh.person(b, 0) }?.let { fn -> FloatArray(w * h) { i -> fn((i % w + 0.5f) / w, (i / w + 0.5f) / h) } }
                    }) { p -> runOnUiThread { setBusy("Procurando o fundo atrás de você… ${(p * 100).toInt()}%") } }
                } catch (t: Throwable) { android.util.Log.e("AuroraEditor", "fundo real", t); null }
            }
            setBusy(null)
            if (res == null || res.used == 0) { Toast.makeText(this@StudioActivity, "Não consegui alinhar os quadros com a foto (precisa ser no mesmo lugar e enquadramento parecido)", Toast.LENGTH_LONG).show(); return@launch }
            bgHint = res; bgHintKey = e.geomKey()
            working.visibility = View.VISIBLE; rebuild3D(base); working.visibility = View.INVISIBLE
            Toast.makeText(this@StudioActivity, "${res.used} quadros: ${((r.scene?.realBg ?: 0f) * 100).roundToInt()}% do fundo atrás de você é de verdade", Toast.LENGTH_LONG).show()
            buildTabs()
        }
    }

    // ---- vídeo: rastreio de mãos, rosto e partes
    private var track: Track? = null
    private var trackBusy = false

    private fun ensureTrack(then: () -> Unit) {
        val v = r.video ?: return
        track?.let { then(); return }
        if (trackBusy) return
        trackBusy = true
        setBusy("IA seguindo mãos e rosto… 0%")
        scope.launch {
            val tr = withContext(Dispatchers.Default) {
                try { Track.analyze(this@StudioActivity, v) { p -> runOnUiThread { setBusy("IA seguindo mãos e rosto… ${(p * 100).toInt()}%") } } }
                catch (t: Throwable) { android.util.Log.e("AuroraEditor", "rastreio", t); null }
            }
            setBusy(null); trackBusy = false
            if (tr == null) { Toast.makeText(this@StudioActivity, "Não consegui analisar o vídeo", Toast.LENGTH_LONG).show(); return@launch }
            track = tr; r.track = tr
            val hands = tr.frames.count { (it?.hands?.size ?: 0) > 0 }
            Toast.makeText(this@StudioActivity, "Mãos em $hands de ${tr.n} quadros", Toast.LENGTH_SHORT).show()
            then()
        }
    }

    private fun trackKinds(): List<Parts.Kind> = track?.kinds ?: emptyList()

    private fun applyVideoParts() {
        val tr = track ?: return
        val prot = protectSel.mapNotNull { k -> Parts.Kind.entries.firstOrNull { it.name == k } }.toSet()
        val pop = popSel.mapNotNull { k -> Parts.Kind.entries.firstOrNull { it.name == k } }.toSet()
        r.popBox = if (pop.isEmpty()) null else tr.boxOver(pop)
        val card = if (pop.isEmpty()) null else r.cardRect(1f, 1f)
        val side = r.usedSide
        r.videoMasks = if (prot.isEmpty() && pop.isEmpty()) null else ({ t -> tr.mask(t, prot) to tr.mask(t, pop, card, side) })
        view.invalidate()
    }

    // ------------------------------------------------------------------ GIFs (arquivo, link, GIPHY, Tenor)

    private val PICK_GIF = 9
    private val myGifs = ArrayList<Pair<Gif, Bitmap>>()

    private fun addGif(g: Gif, name: String = "GIF") {
        if (myGifs.none { it.first === g }) myGifs.add(0, g to Gifs.thumb(g, dp(60)))
        addSticker(Gifs.sticker(g, name))
        if (pack == "GIF" && tabNames().getOrNull(tab) == "✦ Figurinhas") buildTabs()
    }

    private fun gifPanel(packs: List<String>) {
        chipRow(panel, packs, 0) { pack = packs[it]; buildTabs() }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun add(label: String, f: () -> Unit) = row.addView(chip(label, false) { f() }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) })
        add("🔍 GIPHY") { gifSearch("giphy") }
        add("🔍 Tenor") { gifSearch("tenor") }
        add("🔗 Colar link") { gifLink() }
        add("📂 Do celular") { @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/gif"), PICK_GIF) }
        add("🔑 Chaves") { gifKeys(null) }
        panel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        if (myGifs.isNotEmpty()) {
            val g = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((gif, th) in myGifs) g.addView(ImageView(this).apply { setImageBitmap(th); setOnClickListener { addSticker(Gifs.sticker(gif)) }
                background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.argb(30, 255, 255, 255)) } }, LinearLayout.LayoutParams(dp(64), dp(64)).apply { marginEnd = dp(6) })
            panel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(g) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        hint(panel, "GIFs viram figurinhas animadas (no vídeo exportado também). Busca: GIPHY e Tenor pedem uma chave grátis de desenvolvedor — cole a sua em 🔑. Sem chave: cole o link do GIF (GIPHY, Tenor, Pinterest…) ou escolha um GIF salvo no celular. Um GIF aberto pelo 📂 do editor vira vídeo editável.")
    }

    private fun gifLink() {
        val et = android.widget.EditText(this).apply { hint = "https://giphy.com/gifs/…  ou  link .gif"; setSingleLine() }
        val clip = (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString()
        if (clip != null && clip.startsWith("http")) et.setText(clip)
        android.app.AlertDialog.Builder(this).setTitle("GIF por link").setView(et).setPositiveButton("Pegar") { _, _ ->
            val link = et.text.toString()
            scope.launch {
                setBusy("Baixando o GIF…")
                val g = withContext(Dispatchers.IO) { try { Gifs.fromLink(link) } catch (_: Exception) { null } }
                setBusy(null)
                if (g == null) Toast.makeText(this@StudioActivity, "Não achei um GIF nesse link", Toast.LENGTH_LONG).show() else addGif(g)
            }
        }.setNegativeButton("Cancelar", null).show()
    }

    private fun gifKeys(then: (() -> Unit)?) {
        val p = Gifs.keys(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val g = android.widget.EditText(this).apply { hint = "Chave do GIPHY (developers.giphy.com)"; setText(p.getString("giphy", "")); setSingleLine() }
        val t = android.widget.EditText(this).apply { hint = "Chave do Tenor (Google Cloud → Tenor API)"; setText(p.getString("tenor", "")); setSingleLine() }
        col.addView(g); col.addView(t)
        android.app.AlertDialog.Builder(this).setTitle("Chaves de busca de GIF").setMessage("As duas são grátis e ficam só neste celular.").setView(col)
            .setPositiveButton("Salvar") { _, _ -> p.edit().putString("giphy", g.text.toString().trim()).putString("tenor", t.text.toString().trim()).apply(); then?.invoke() }
            .setNegativeButton("Cancelar", null).show()
    }

    private fun gifSearch(service: String) {
        val key = Gifs.keys(this).getString(service, "") ?: ""
        if (key.isBlank()) { gifKeys { gifSearch(service) }; return }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val q = android.widget.EditText(this).apply { hint = "y2k, sparkle, cute…"; setSingleLine() }
        val st = Switch(this).apply { text = "Só figurinhas (fundo transparente)"; isChecked = true }
        col.addView(q); col.addView(st)
        android.app.AlertDialog.Builder(this).setTitle(if (service == "giphy") "Buscar no GIPHY" else "Buscar no Tenor").setView(col).setPositiveButton("Buscar") { _, _ ->
            scope.launch {
                setBusy("Buscando GIFs…")
                val hits = withContext(Dispatchers.IO) { try { if (service == "giphy") Gifs.giphy(key, q.text.toString(), st.isChecked) else Gifs.tenor(key, q.text.toString(), st.isChecked) } catch (_: Exception) { emptyList() } }
                setBusy(null)
                if (hits.isEmpty()) { Toast.makeText(this@StudioActivity, "Nada encontrado (confira a chave em 🔑)", Toast.LENGTH_LONG).show(); return@launch }
                showGifHits(hits)
            }
        }.setNegativeButton("Cancelar", null).show()
    }

    private fun showGifHits(hits: List<Gifs.Hit>) {
        val grid = android.widget.GridLayout(this).apply { columnCount = 4; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        val dlg = android.app.AlertDialog.Builder(this).setTitle("Toque para pôr").setView(android.widget.ScrollView(this).apply { addView(grid) }).setNegativeButton("Fechar", null).create()
        for (h in hits) {
            val iv = ImageView(this).apply { setBackgroundColor(Color.argb(40, 255, 255, 255)); scaleType = ImageView.ScaleType.FIT_CENTER }
            grid.addView(iv, android.widget.GridLayout.LayoutParams().apply { width = dp(72); height = dp(72); setMargins(dp(3), dp(3), dp(3), dp(3)) })
            scope.launch {
                val g = withContext(Dispatchers.IO) { try { Gifs.download(h.preview)?.first?.let { GifDecoder.decode(it, 160, 40) } } catch (_: Exception) { null } }
                if (g != null) iv.setImageBitmap(Gifs.thumb(g, dp(72)))
            }
            iv.setOnClickListener {
                dlg.dismiss()
                scope.launch {
                    setBusy("Baixando o GIF…")
                    val g = withContext(Dispatchers.IO) { try { Gifs.download(h.full)?.first?.let { GifDecoder.decode(it) } } catch (_: Exception) { null } }
                    setBusy(null)
                    if (g != null) addGif(g, h.title.ifBlank { "GIF" }) else Toast.makeText(this@StudioActivity, "Falha ao baixar", Toast.LENGTH_SHORT).show()
                }
            }
        }
        dlg.show()
    }

    @Suppress("unused") private val keep = R.drawable.chip
    @Suppress("unused") private fun lp() = ViewGroup.LayoutParams(-1, -1)
}
