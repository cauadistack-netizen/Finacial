package com.aurora.cam.studio

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Um trecho do Reels: foto (com movimento de câmera) ou vídeo. */
class ReelClip(val uri: Uri, val photo: Bitmap?, val video: VideoSource?, val kb: Int) {
    /** Filme só desta foto (null = o do dump). Diferencia as fotos sem perder a unidade do feed. */
    var film: Int? = null
}

/**
 * Reels / photo dump: vários posts em sequência, mesmo filtro, transições e música no ritmo.
 * Formato 9:16 (1080x1920).
 */
class ReelRenderer {
    val clips = ArrayList<ReelClip>()
    enum class Trans(val label: String) {
        FADE("Dissolver"), CUT("Corte seco"), ZOOM_IN("Zoom entrando"), ZOOM_OUT("Zoom saindo"), SLIDE("Deslizar ←"), SLIDE_UP("Deslizar ↑"),
        WHIP("Chicote"), SPIN("Giro"), GLITCH("Glitch"), FLASH("Flash"), IRIS("Círculo"), HEART("Coração")
    }
    var trans = Trans.WHIP
    var clipLen = 2.5f
    var transDur = 0.4f
    var look: Look = Looks.ALL[0]
    var lookStrength = 0.7f
    var music: MusicSync? = null
    var beatsPerClip = 4
    var totalOverride: Float? = null
    /** Filme real em todos os posts (mesmo visual no dump inteiro). */
    var film = -1
    var filmStrength = 0.85f
    private val filmed = HashMap<Int, Pair<String, Bitmap>>()
    private fun withFilm(k: ReelClip, b: Bitmap, frameKey: String): Bitmap {
        val fm = k.film ?: film
        if (fm < 0) return b
        val key = "$fm/$filmStrength/$frameKey"
        val id = System.identityHashCode(k)
        filmed[id]?.let { if (it.first == key) return it.second }
        val f = FilmLuts.apply(b, fm, filmStrength); filmed[id] = key to f; return f
    }

    /** Qual post aparece no tempo t. */
    fun clipAt(t: Float): Int { val L = effectiveClipLen; val n = clips.size.coerceAtLeast(1); return floor((((t % (n * L)) + n * L) % (n * L)) / L).toInt().coerceIn(0, n - 1) }

    /**
     * Variar no mesmo estilo: cada foto ganha um filme diferente da MESMA família (ex.: Kodak cor),
     * então o feed continua unificado, mas as fotos não ficam iguais.
     */
    fun vary(seed: Int) {
        val base = FilmLuts.ALL.getOrNull(film) ?: FilmLuts.ALL.filter { FilmLuts.group(it).startsWith("Cor") }.let { it[(seed and 0x7fffffff) % it.size] }
        val fam = FilmLuts.ALL.filter { FilmLuts.group(it) == FilmLuts.group(base) }
        val rnd = java.util.Random(seed.toLong())
        val order = fam.shuffled(rnd)
        if (film < 0) film = base.i
        clips.forEachIndexed { i, c -> c.film = if (i == 0) null else order[i % order.size].i }
    }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    val effectiveClipLen get() = music?.let { 60f / it.bpm * beatsPerClip } ?: clipLen
    fun total(): Float = totalOverride ?: (clips.size * effectiveClipLen).coerceAtLeast(1f)

    private fun ease(p: Float) = p * p * (3 - 2 * p)

    private fun drawClip(c: Canvas, k: ReelClip, lt: Float, w: Float, h: Float) {
        val L = effectiveClipLen
        val p = (lt / L).coerceIn(0f, 1.3f)
        val b0 = k.photo ?: k.video?.frameAt(lt) ?: return
        val b = withFilm(k, b0, if (k.photo != null) "p" else "v${(lt * 30).toInt()}")
        // cobre a tela (center-crop) + movimento de câmera leve nas fotos (Ken Burns alternado)
        val s0 = max(w / b.width, h / b.height)
        var s = s0; var dx = 0f; var dy = 0f
        if (k.photo != null) {
            val z = 1.04f + 0.1f * p
            s = s0 * (if (k.kb % 2 == 0) z else 1.16f - 0.1f * p)
            val pan = (p - 0.5f) * 0.04f
            when (k.kb % 4) { 0 -> dx = pan * w; 1 -> dy = pan * h; 2 -> dx = -pan * w; else -> dy = -pan * h }
        }
        val dw = b.width * s; val dh = b.height * s
        c.drawBitmap(b, null, RectF((w - dw) / 2 + dx, (h - dh) / 2 + dy, (w + dw) / 2 + dx, (h + dh) / 2 + dy), paint)
    }

    fun draw(c: Canvas, w: Float, h: Float, t: Float) {
        if (clips.isEmpty()) return
        val L = effectiveClipLen
        val n = clips.size
        val tt = t - (music?.phase ?: 0f).coerceAtLeast(0f) * 0f
        val local = ((tt % (n * L)) + n * L) % (n * L)
        val i = floor(local / L).toInt().coerceIn(0, n - 1)
        val lt = local - i * L
        val td = min(transDur, L * 0.45f)
        val a = clips[i]; val b = clips[(i + 1) % n]
        Looks.draw(c, Looks.scaled(look, lookStrength), w, h, t) { cv ->
            if (n == 1 || lt < L - td) { drawClip(cv, a, lt, w, h); return@draw }
            val p = ease(((lt - (L - td)) / td).coerceIn(0f, 1f))
            val bt = lt - (L - td)
            fun A() = drawClip(cv, a, lt, w, h)
            fun B() = drawClip(cv, b, bt, w, h)
            when (trans) {
                Trans.CUT -> if (p < 0.5f) A() else B()
                Trans.FADE -> { A(); cv.saveLayerAlpha(0f, 0f, w, h, (255 * p).toInt()); B(); cv.restore() }
                Trans.ZOOM_IN -> { B(); cv.saveLayerAlpha(0f, 0f, w, h, (255 * (1 - p)).toInt()); cv.scale(1f + p * 0.8f, 1f + p * 0.8f, w / 2, h / 2); A(); cv.restore() }
                Trans.ZOOM_OUT -> { A(); cv.saveLayerAlpha(0f, 0f, w, h, (255 * p).toInt()); val s = 1.6f - 0.6f * p; cv.scale(s, s, w / 2, h / 2); B(); cv.restore() }
                Trans.SLIDE -> { cv.save(); cv.translate(-p * w, 0f); A(); cv.restore(); cv.save(); cv.translate((1 - p) * w, 0f); B(); cv.restore() }
                Trans.SLIDE_UP -> { cv.save(); cv.translate(0f, -p * h); A(); cv.restore(); cv.save(); cv.translate(0f, (1 - p) * h); B(); cv.restore() }
                Trans.WHIP -> {
                    // chicote: deslizar rápido com rastro (borrão de movimento)
                    for (k in 0 until 5) {
                        val q = (p - k * 0.04f).coerceIn(0f, 1f)
                        cv.saveLayerAlpha(0f, 0f, w, h, if (k == 0) 255 else 70)
                        cv.save(); cv.translate(-q * w, 0f); A(); cv.restore(); cv.save(); cv.translate((1 - q) * w, 0f); B(); cv.restore()
                        cv.restore()
                    }
                }
                Trans.SPIN -> {
                    if (p < 0.5f) { cv.save(); cv.rotate(p * 2 * 180f, w / 2, h / 2); val s = 1f + p * 1.2f; cv.scale(s, s, w / 2, h / 2); A(); cv.restore() }
                    else { cv.save(); cv.rotate(-(1 - p) * 2 * 180f, w / 2, h / 2); val s = 1f + (1 - p) * 1.2f; cv.scale(s, s, w / 2, h / 2); B(); cv.restore() }
                }
                Trans.GLITCH -> {
                    val rnd = kotlin.random.Random((t * 30).toInt())
                    val slices = 14
                    for (sI in 0 until slices) {
                        val y0 = h * sI / slices; val y1 = h * (sI + 1) / slices
                        val useB = rnd.nextFloat() < p
                        val off = (rnd.nextFloat() - 0.5f) * w * 0.15f * sin(p * Math.PI.toFloat())
                        cv.save(); cv.clipRect(0f, y0, w, y1); cv.translate(off, 0f); if (useB) B() else A(); cv.restore()
                    }
                }
                Trans.FLASH -> { if (p < 0.5f) A() else B(); val f = 1f - kotlin.math.abs(p - 0.5f) * 2f
                    cv.drawRect(0f, 0f, w, h, Paint().apply { color = Color.argb((255 * f).toInt(), 255, 255, 255) }) }
                Trans.IRIS, Trans.HEART -> {
                    A()
                    val r = max(w, h) * 0.9f * p
                    val path = if (trans == Trans.IRIS) Path().apply { addCircle(w / 2, h / 2, r, Path.Direction.CW) }
                        else Stickers.heart(r * 2.2f).apply { offset(w / 2, h / 2) }
                    cv.save(); cv.clipPath(path); B(); cv.restore()
                }
            }
        }
    }
}

class ReelView(ctx: Context, val r: ReelRenderer) : View(ctx) {
    private var t0 = SystemClock.uptimeMillis()
    var playing = true
    var onLoop: (() -> Unit)? = null
    fun restart() { t0 = SystemClock.uptimeMillis() }
    fun time() = (SystemClock.uptimeMillis() - t0) / 1000f
    init { setBackgroundColor(Color.TRANSPARENT) }
    override fun onDraw(canvas: Canvas) {
        val a = 9f / 16f
        val cw = min(width.toFloat(), height * a); val ch = cw / a
        var t = (SystemClock.uptimeMillis() - t0) / 1000f
        if (t >= r.total()) { restart(); t = 0f; onLoop?.invoke() }
        canvas.save(); canvas.translate((width - cw) / 2, (height - ch) / 2); canvas.clipRect(0f, 0f, cw, ch)
        r.draw(canvas, cw, ch, t)
        canvas.restore()
        if (playing) postInvalidateOnAnimation()
    }
}

class ReelActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val r = ReelRenderer()
    private val effectGrid by lazy { EffectPreviewGrid(this, scope) }
    private fun clipSample(k: Int): PreviewSample? = r.clips.getOrNull(k)?.let { PreviewSample.of(it.photo ?: it.video?.frameAt(0f)) }
    private lateinit var view: ReelView
    private lateinit var panel: LinearLayout
    private lateinit var busy: TextView
    private var musicUri: Uri? = null
    private var musicStart = 0f
    private var player: android.media.MediaPlayer? = null
    private val PICK_MUSIC = 9
    private var lookCat = Looks.CATEGORIES[0]
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun chip(label: String, on: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 13f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); if (on) typeface = android.graphics.Typeface.DEFAULT_BOLD
        background = com.aurora.cam.ui.Y2K.chip(context, on)
        setPadding(dp(12), dp(6), dp(12), dp(6)); setOnClickListener { onClick() }
    }
    private fun row(items: List<String>, sel: Int, onPick: (Int) -> Unit) {
        val rw = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        items.forEachIndexed { i, s -> rw.addView(chip(s, i == sel) { onPick(i) }, LinearLayout.LayoutParams(-2, dp(34)).apply { marginEnd = dp(6) }) }
        panel.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(rw) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
    }
    private fun label(s: String) = panel.addView(TextView(this).apply { text = "✦ " + s; setTextColor(com.aurora.cam.ui.Y2K.LILAC); textSize = 11f; typeface = com.aurora.cam.ui.Y2K.pixelFont(context); setPadding(0, dp(10), 0, 0) })
    private fun slider(label: (Int) -> String, max: Int, v: Int, on: (Int) -> Unit) {
        val rw = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val t = TextView(this).apply { text = label(v); setTextColor(Color.WHITE); textSize = 13f }
        rw.addView(t, LinearLayout.LayoutParams(dp(130), -2))
        rw.addView(SeekBar(this).apply { this.max = max; progress = v
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, f: Boolean) { if (f) { t.text = label(p); on(p) } }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            }) }, LinearLayout.LayoutParams(0, dp(40), 1f))
        panel.addView(rw)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Stickers3D.init(this)
        FilmLuts.init(this)
        window.statusBarColor = Color.BLACK
        val root = FrameLayout(this).apply { background = com.aurora.cam.ui.Y2K.screen() }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(6)) }
        top.addView(chip("←", false) { finish() }.also { com.aurora.cam.ui.PixelIcons.iconOnly(it, com.aurora.cam.ui.PixelIcons.Kind.BACK) })
        top.addView(TextView(this).apply { text = "Reels ✦ dump"; setTextColor(com.aurora.cam.ui.Y2K.PINK); textSize = 20f; typeface = com.aurora.cam.ui.Y2K.titleFont(context); setPadding(dp(10), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(chip("⬆ Exportar", true) { export() }.also { com.aurora.cam.ui.PixelIcons.decorate(it) })
        col.addView(top)
        npBar = com.aurora.cam.music.NowPlayingBar(this).apply { onBeat = { bpm, _ -> liveBpm(bpm) } }
        npBar.background = null
        col.addView(com.aurora.cam.ui.Y2K.window(this, "tocando_agora.mp3", npBar, com.aurora.cam.ui.PixelIcons.Kind.MUSIC), LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(8), 0, dp(8), dp(6)) })
        view = ReelView(this, r)
        col.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(4), dp(10), dp(10)) }
        col.addView(com.aurora.cam.ui.Y2K.window(this, "reels_dump.exe", android.widget.ScrollView(this).apply { addView(panel); layoutParams = LinearLayout.LayoutParams(-1, dp(236)) }, com.aurora.cam.ui.PixelIcons.Kind.VIDEO),
            LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(6), 0, dp(6), dp(6)) })
        busy = TextView(this).apply { setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER; setBackgroundColor(Color.argb(190, 0, 0, 0)); visibility = View.GONE; isClickable = true }
        root.addView(busy, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, ins -> @Suppress("DEPRECATION") v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom); ins }
        AutoEdit.load(this)?.let { st -> Looks.ALL.firstOrNull { it.name == st.look }?.let { r.look = it; lookCat = it.category }; r.lookStrength = st.strength }
        @Suppress("DEPRECATION") val uris = intent.getParcelableArrayListExtra<Uri>("uris") ?: arrayListOf()
        load(uris)
    }

    override fun onPause() { view.playing = false; stopMusic(); npBar.stop(); super.onPause() }
    override fun onResume() { super.onResume(); view.playing = true; view.invalidate(); npBar.start() }
    private lateinit var npBar: com.aurora.cam.music.NowPlayingBar
    /** Música tocando no celular: as trocas caem na batida dela (se você não escolheu um arquivo). */
    private fun liveBpm(bpm: Float) { if (musicUri == null) { r.music = MusicSync(bpm); } }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun setBusy(s: String?) { busy.text = s ?: ""; busy.visibility = if (s == null) View.GONE else View.VISIBLE }

    private fun decodePhoto(u: Uri): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
        var sample = 1; while (max(o.outWidth, o.outHeight) / (sample * 2) >= 1440) sample *= 2
        val b = contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        val rot = try { contentResolver.openInputStream(u)?.use { ExifInterface(it).rotationDegrees } ?: 0 } catch (_: Exception) { 0 }
        return if (rot == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
    }

    private fun load(uris: List<Uri>) {
        setBusy("Preparando ${uris.size} post(s)…")
        scope.launch {
            val clips = withContext(Dispatchers.Default) {
                uris.mapIndexedNotNull { i, u ->
                    val video = (contentResolver.getType(u) ?: "").startsWith("video")
                    try {
                        if (video) VideoSource.load(this@ReelActivity, u, maxSec = 8f, maxSide = 1080) {}?.let { ReelClip(u, null, it, i) }
                        else decodePhoto(u)?.let { ReelClip(u, it, null, i) }
                    } catch (_: Throwable) { null }
                }
            }
            r.clips.clear(); r.clips += clips
            setBusy(null)
            if (clips.isEmpty()) { Toast.makeText(this@ReelActivity, "Escolha fotos ou vídeos na galeria (segure para selecionar)", Toast.LENGTH_LONG).show(); finish(); return@launch }
            build(); view.restart(); view.invalidate()
        }
    }

    private fun build() {
        panel.removeAllViews()
        label("TRANSIÇÃO")
        val ts = ReelRenderer.Trans.entries
        val first = clipSample(0)
        val second = clipSample(1)
        effectGrid.add(panel, ts.map { trans ->
            EffectPreviewGrid.Tile("reel-transition/${first?.key}/${second?.key}/${trans.name}", trans.label, trans == r.trans, "Requer 2 mídias",
                render = {
                    if (first == null || second == null) null else {
                        val preview = ReelRenderer().apply {
                            this.trans = trans
                            clips.add(ReelClip(r.clips[0].uri, first.source, null, 0))
                            clips.add(ReelClip(r.clips[1].uri, second.source, null, 1))
                        }
                        Bitmap.createBitmap(PreviewSample.SIDE, PreviewSample.SIDE, Bitmap.Config.ARGB_8888).also { b ->
                            val n = PreviewSample.SIDE.toFloat()
                            preview.draw(Canvas(b), n, n, preview.clipLen - preview.transDur * 0.55f)
                        }
                    }
                }, pick = { r.trans = trans; build() })
        })
        slider({ "Transição %.2fs".format(0.1f + it / 100f) }, 80, ((r.transDur - 0.1f) * 100).roundToInt()) { r.transDur = 0.1f + it / 100f }
        label("FILTRO DO DUMP (BASE DO FEED)")
        row(Looks.CATEGORIES, Looks.CATEGORIES.indexOf(lookCat)) { lookCat = Looks.CATEGORIES[it]; build() }
        val ls = listOf(Looks.ALL[0]) + Looks.ALL.filter { it.category == lookCat && it.name != "Original" }
        effectGrid.add(panel, ls.map { look ->
            EffectPreviewGrid.Tile("look/${first?.key}/${look.name}", look.name, look == r.look,
                render = { first?.look(look) }, pick = { r.look = look; build() })
        })
        slider({ "Intensidade $it%" }, 100, (r.lookStrength * 100).roundToInt()) { r.lookStrength = it / 100f }
        label("FILME REAL (${FilmLuts.ALL.size})")
        row(listOf("🎞 " + (FilmLuts.ALL.getOrNull(r.film)?.name ?: "Nenhum")), 0) {
            val groups = FilmLuts.groups
            android.app.AlertDialog.Builder(this).setTitle("Filme real").setItems((listOf("Nenhum") + groups).toTypedArray()) { _, g ->
                if (g == 0) { r.film = -1; build(); return@setItems }
                val list = FilmLuts.ALL.filter { FilmLuts.group(it) == groups[g - 1] }
                effectGrid.filmDialog(groups[g - 1], list, r.film, first) { entry -> r.film = entry.i; build() }
            }.show()
        }
        // diferenciação entre as fotos sem perder o estilo do feed
        val k = r.clipAt(view.time())
        val varied = r.clips.count { it.film != null }
        row(listOf("🎲 Variar no mesmo estilo", "↺ Igual em todas", "🎞 Só na foto ${k + 1}: " + (r.clips.getOrNull(k)?.film?.let { FilmLuts.ALL[it].name } ?: "a do dump")), if (varied > 0) 0 else 1) { w ->
            when (w) {
                0 -> { r.vary((System.nanoTime() % 100000).toInt()); build() }
                1 -> { r.clips.forEach { it.film = null }; build() }
                else -> {
                    val groups = FilmLuts.groups
                    android.app.AlertDialog.Builder(this).setTitle("Filme da foto ${k + 1}").setItems((listOf("O mesmo do dump") + groups).toTypedArray()) { _, g ->
                        if (g == 0) { r.clips.getOrNull(k)?.film = null; build(); return@setItems }
                        val list = FilmLuts.ALL.filter { FilmLuts.group(it) == groups[g - 1] }
                        effectGrid.filmDialog(groups[g - 1], list, r.clips.getOrNull(k)?.film ?: r.film, clipSample(k)) { entry -> r.clips.getOrNull(k)?.film = entry.i; build() }
                    }.show()
                }
            }
        }
        label("RITMO")
        if (r.music == null) slider({ "Cada post %.1fs".format(1f + it / 10f) }, 50, ((r.clipLen - 1f) * 10).roundToInt()) { r.clipLen = 1f + it / 10f }
        else row(listOf("1 batida", "2 batidas", "4 batidas", "8 batidas"), listOf(1, 2, 4, 8).indexOf(r.beatsPerClip)) { r.beatsPerClip = listOf(1, 2, 4, 8)[it]; build() }
        label("MÚSICA (OPCIONAL) E DURAÇÃO")
        row(listOf(if (musicUri == null) "🎵 Escolher música" else "🎵 Trocar música", "Sem música"), if (musicUri == null) 1 else 0) { i ->
            if (i == 0) { @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("audio/*"), PICK_MUSIC) }
            else { musicUri = null; r.music = null; stopMusic(); build() }
        }
        if (musicUri != null) slider({ "Música começa em ${it}s" }, 240, musicStart.roundToInt()) { musicStart = it.toFloat() }
        val durs = listOf<Float?>(null, 15f, 30f, 60f, 90f)
        row(listOf("1 volta (%.0fs)".format(r.clips.size * r.effectiveClipLen), "15s Stories", "30s", "60s", "90s Reels"), durs.indexOf(r.totalOverride)) { r.totalOverride = durs[it]; build() }
        panel.addView(TextView(this).apply {
            text = "Reels aceitam até ~3 min, mas a música da biblioteca do Instagram costuma ir até 90 s; Stories ~15 s por tela. Se pôr a música no próprio Instagram, exporte sem música e no mesmo BPM."
            setTextColor(Color.rgb(170, 170, 170)); textSize = 11.5f; setPadding(0, dp(8), 0, 0) })
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_MUSIC || resultCode != RESULT_OK) return
        val u = data?.data ?: return
        musicUri = u; musicStart = 0f
        setBusy("Ouvindo a batida da música…")
        scope.launch {
            val ms = withContext(Dispatchers.Default) { Music.decode(this@ReelActivity, u, 0f, 30f)?.let { Music.detectBpm(it.mono, it.monoSr) } }
            setBusy(null)
            r.music = ms ?: MusicSync(120f)
            Toast.makeText(this@ReelActivity, "%.0f BPM — as trocas caem na batida".format(r.music!!.bpm), Toast.LENGTH_SHORT).show()
            build(); playMusic()
        }
    }

    private fun playMusic() {
        stopMusic(); val u = musicUri ?: return
        try { player = android.media.MediaPlayer().apply { setDataSource(this@ReelActivity, u); prepare(); seekTo((musicStart * 1000).toInt()); start() } } catch (_: Exception) {}
        view.restart(); view.onLoop = { player?.let { try { it.seekTo((musicStart * 1000).toInt()) } catch (_: Exception) {} } }
    }
    private fun stopMusic() { player?.let { try { it.stop(); it.release() } catch (_: Exception) {} }; player = null }

    private fun export() {
        val w = 1080; val h = 1920; val fps = 30
        val secs = r.total(); val frames = (secs * fps).roundToInt()
        view.playing = false; stopMusic()
        setBusy("Criando o Reels… 0%")
        val mUri = musicUri
        scope.launch {
            val uri = withContext(Dispatchers.Default) {
                try {
                    val aac = mUri?.let { u -> Music.decode(this@ReelActivity, u, musicStart, secs + 0.5f)?.let { Music.encodeAac(it, secs) } }
                    Mp4Writer.export(contentResolver, cacheDir, w, h, fps, frames, { p -> runOnUiThread { setBusy("Criando o Reels… ${(p * 100).toInt()}%") } }, aac) { c, _, t ->
                        c.drawColor(Color.BLACK); r.draw(c, w.toFloat(), h.toFloat(), t)
                    }
                } catch (e: Throwable) { android.util.Log.e("AuroraReel", "export", e); null }
            }
            setBusy(null); view.playing = true; view.invalidate()
            if (uri == null) { Toast.makeText(this@ReelActivity, "Falha ao criar o vídeo", Toast.LENGTH_LONG).show(); return@launch }
            Toast.makeText(this@ReelActivity, "Reels salvo na galeria ✓", Toast.LENGTH_SHORT).show()
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Postar em…"))
        }
    }
}
