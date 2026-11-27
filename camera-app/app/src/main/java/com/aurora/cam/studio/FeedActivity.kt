package com.aurora.cam.studio

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import android.util.Size
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * "Meu feed": prévia fiel do seu perfil (modo escuro, cabeçalho, destaques, abas, grade 3:4
 * animada, publicações e Reels em tela cheia) para planejar o feed antes de postar.
 * Sem logotipo/marca de terceiros — só a estrutura e o estilo.
 */
/** Imagem cortada em círculo (funciona em qualquer modo de desenho). */
class RoundImage(ctx: android.content.Context) : ImageView(ctx) {
    private val clip = android.graphics.Path()
    init { scaleType = ScaleType.CENTER_CROP }
    override fun onDraw(c: android.graphics.Canvas) {
        clip.reset(); clip.addCircle(width / 2f, height / 2f, min(width, height) / 2f, android.graphics.Path.Direction.CW)
        c.save(); c.clipPath(clip); super.onDraw(c); c.restore()
    }
}

class FeedActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private var items: List<MediaItem> = emptyList()
    private val tiles = ArrayList<Pair<ImageView, List<Bitmap>>>()
    private val thumbCache = HashMap<String, List<Bitmap>>()
    private var tick = 0
    private var player: MediaPlayer? = null
    private var playingIn: FrameLayout? = null
    private var screen = 0           // 0 perfil, 1 publicações, 2 reels
    private var tab = 0              // 0 grade, 1 reels, 2 marcações
    private var reelIdx = 0
    private val prefs by lazy { getSharedPreferences("feedprofile", MODE_PRIVATE) }

    private val BG = Color.BLACK
    private val SEC = Color.rgb(168, 168, 168)
    private val BTN = Color.rgb(54, 54, 54)
    private val LINE = Color.rgb(38, 38, 38)

    private fun dp(v: Number) = (v.toFloat() * resources.displayMetrics.density).roundToInt()
    private fun txt(s: CharSequence, size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD; includeFontPadding = false
    }
    private fun icon(k: FeedIcon.Kind, size: Int = 26, color: Int = Color.WHITE, filled: Boolean = false, onClick: (() -> Unit)? = null) =
        FeedIcon(this, k, color, filled).apply { layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)); onClick?.let { c -> setOnClickListener { c() } } }

    // ---- perfil (editável)
    private val username get() = prefs.getString("user", "seu.perfil")!!
    private val fullName get() = prefs.getString("name", "Seu nome")!!
    private val bio get() = prefs.getString("bio", "✨ aesthetic · fotos & vibes\n📍 Brasil")!!
    private val followers get() = prefs.getString("followers", "1.204")!!
    private val following get() = prefs.getString("following", "318")!!
    private fun caption(u: Uri) = try { JSONObject(prefs.getString("captions", "{}")!!).optString(u.toString(), "") } catch (_: Exception) { "" }
    private fun setCaption(u: Uri, s: String) {
        val j = try { JSONObject(prefs.getString("captions", "{}")!!) } catch (_: Exception) { JSONObject() }
        prefs.edit().putString("captions", j.put(u.toString(), s).toString()).apply()
    }
    private fun likes(u: Uri) = 80 + (abs(u.toString().hashCode()) % 900)

    private val animator = object : Runnable {
        override fun run() {
            tick++
            for ((iv, fr) in tiles) if (fr.size > 1 && iv.isShown) iv.setImageBitmap(fr[tick % fr.size])
            ui.postDelayed(this, 120)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG; window.navigationBarColor = BG
        root = FrameLayout(this).apply { setBackgroundColor(BG) }
        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, ins -> @Suppress("DEPRECATION") v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom); ins }
        // modo demonstração (testes): lista de arquivos
        val demo = intent.getStringArrayListExtra("demo")
        if (demo != null) { items = demo.map { MediaItem(Uri.fromFile(java.io.File(it)), false, it, System.currentTimeMillis() / 1000 - 86400 * 2, 0) }; screen = intent.getIntExtra("screen", 0); render() }
        else scope.launch {
            items = withContext(Dispatchers.IO) { ordered(Media.list(this@FeedActivity)) }; render()
            // primeira vez: seu @, nome e bio de verdade (em vez dos textos de exemplo)
            if (!prefs.contains("user")) editProfile(first = true)
        }
    }

    override fun onResume() {
        super.onResume(); ui.post(animator)
        // o feed dança com a música que está tocando (se você deixou o app ver a música)
        if (NowPlayingAccess.dancing(this)) { com.aurora.cam.music.LiveBeat.start(this); com.aurora.cam.music.Dancer.start(root) }
    }
    override fun onPause() { ui.removeCallbacks(animator); stopPlayer(); com.aurora.cam.music.Dancer.stop(); com.aurora.cam.music.LiveBeat.stop(); super.onPause() }
    override fun onDestroy() { scope.cancel(); stopPlayer(); super.onDestroy() }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (screen != 0) { screen = 0; render() } else @Suppress("DEPRECATION") super.onBackPressed() }

    /** Ordem planejada (você reordena para ver como o feed vai ficar). */
    private fun ordered(list: List<MediaItem>): List<MediaItem> {
        val order = prefs.getString("order", "")!!.split("|").filter { it.isNotEmpty() }
        val byUri = list.associateBy { it.uri.toString() }
        val first = order.mapNotNull { byUri[it] }
        return first + list.filter { it.uri.toString() !in order }
    }
    private fun saveOrder() = prefs.edit().putString("order", items.joinToString("|") { it.uri.toString() }).apply()

    private fun frames(it: MediaItem, side: Int): List<Bitmap> = thumbCache.getOrPut("${it.uri}@$side") {
        if (it.uri.scheme == "file") listOfNotNull(android.graphics.BitmapFactory.decodeFile(it.uri.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }))
        else if (!it.isVideo && it.name.lowercase().endsWith(".gif")) {
            // GIF: quadros de verdade (até 24) para o post animar no feed
            val g = try { contentResolver.openInputStream(it.uri)?.use { s -> GifDecoder.decode(s.readBytes(), side, 120) } } catch (_: Exception) { null }
            g?.let { gg -> (0 until 24).map { k -> gg.frameAt(gg.totalMs / 1000f * k / 24) }.distinct() } ?: emptyList()
        }
        else if (!it.isVideo && Media.isLive(this, it.uri)) {
            // Live Photo: o vídeo de dentro dela anima o post
            val still = try { contentResolver.loadThumbnail(it.uri, Size(side, side * 4 / 3), null) } catch (_: Exception) { null }
            val f = try { Media.liveVideo(this, it.uri) } catch (_: Exception) { null }
            val fr = if (f == null) emptyList() else { val mr = MediaMetadataRetriever(); try { mr.setDataSource(f.absolutePath)
                val dur = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                (0 until 10).mapNotNull { k -> mr.getScaledFrameAtTime(dur * 1000L * k / 10, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side * 4 / 3) } } catch (_: Exception) { emptyList() } finally { mr.release() } }
            if (fr.isNotEmpty()) fr else listOfNotNull(still)
        }
        else if (!it.isVideo) listOfNotNull(try { contentResolver.loadThumbnail(it.uri, Size(side, side * 4 / 3), null) } catch (_: Exception) { null })
        else {
            val mr = MediaMetadataRetriever()
            try {
                mr.setDataSource(this, it.uri)
                val dur = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                (0 until 10).mapNotNull { k -> mr.getScaledFrameAtTime(min(dur, 4000L) * 1000L * k / 10, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side * 4 / 3) }
            } catch (_: Exception) { emptyList() } finally { mr.release() }
        }
    }

    private fun load(iv: ImageView, it: MediaItem, side: Int, animate: Boolean) {
        if (it.uri.scheme == "file") { frames(it, side).firstOrNull()?.let { b -> iv.setImageBitmap(b) }; return }
        scope.launch { val fr = withContext(Dispatchers.IO) { frames(it, side) }; if (fr.isNotEmpty()) { iv.setImageBitmap(fr[0]); if (animate) tiles += iv to fr } }
    }

    /** Avatar redondo com o anel colorido de "story". */
    private fun avatar(sizeDp: Int, ring: Boolean = true): FrameLayout {
        val f = FrameLayout(this)
        if (ring) f.background = GradientDrawable(GradientDrawable.Orientation.BL_TR,
            intArrayOf(Color.rgb(254, 218, 117), Color.rgb(250, 126, 30), Color.rgb(214, 41, 118), Color.rgb(150, 47, 191), Color.rgb(79, 91, 213))).apply { shape = GradientDrawable.OVAL }
        val gap = FrameLayout(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(BG) } }
        val iv = RoundImage(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.DKGRAY) } }
        val p = if (ring) dp(sizeDp * 0.04f + 1) else 0
        f.addView(gap, FrameLayout.LayoutParams(-1, -1).apply { setMargins(p, p, p, p) })
        f.addView(iv, FrameLayout.LayoutParams(-1, -1).apply { val q = p + if (ring) dp(sizeDp * 0.035f + 1) else 0; setMargins(q, q, q, q) })
        items.firstOrNull()?.let { load(iv, it, 200, false) }
        return f
    }

    private fun boldUser(caption: String) = SpannableStringBuilder(username).apply {
        setSpan(StyleSpan(Typeface.BOLD), 0, username.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); append(" "); append(caption)
    }

    private fun render() {
        stopPlayer(); tiles.clear(); root.removeAllViews()
        when (screen) { 0 -> profile(); 1 -> posts(); else -> reels() }
    }

    // ------------------------------------------------------------------ perfil

    private fun profile() {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // barra de cima
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10)) }
        top.addView(icon(FeedIcon.Kind.BACK, 22) { finish() })
        top.addView(txt("$username ⌄", 21f, bold = true).apply { setPadding(dp(12), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(icon(FeedIcon.Kind.ADD, 26) { startActivity(Intent(this, GalleryActivity::class.java)) })
        top.addView(View(this), LinearLayout.LayoutParams(dp(20), 1))
        top.addView(icon(FeedIcon.Kind.MENU, 26) { editProfile() })
        col.addView(top)

        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }; val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(body)
        // avatar + números
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(6), dp(14), dp(10)) }
        head.addView(avatar(88), LinearLayout.LayoutParams(dp(88), dp(88)).apply { marginEnd = dp(18) })
        for ((n, l) in listOf(items.size.toString() to "posts", followers to "seguidores", following to "seguindo")) {
            val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            c.addView(txt(n, 17f, bold = true)); c.addView(txt(l, 13.5f).apply { setPadding(0, dp(3), 0, 0) })
            head.addView(c, LinearLayout.LayoutParams(0, -2, 1f))
        }
        body.addView(head)
        body.addView(txt(fullName, 14f, bold = true).apply { setPadding(dp(14), 0, dp(14), dp(3)) })
        body.addView(txt(bio, 14f).apply { setPadding(dp(14), 0, dp(14), dp(12)); setLineSpacing(dp(2).toFloat(), 1f) })
        // botões
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(14), 0, dp(14), dp(14)) }
        for ((label, act) in listOf<Pair<String, () -> Unit>>("Editar perfil" to { editProfile() }, "Compartilhar perfil" to { startActivity(Intent(this, GalleryActivity::class.java)) })) {
            btns.addView(txt(label, 14f, bold = true).apply { gravity = Gravity.CENTER; background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(BTN) }; setOnClickListener { act() } },
                LinearLayout.LayoutParams(0, dp(34), 1f).apply { marginEnd = dp(6) })
        }
        btns.addView(FrameLayout(this).apply { background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(BTN) }
            addView(FeedIcon(this@FeedActivity, FeedIcon.Kind.ADD_PERSON), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER)) }, LinearLayout.LayoutParams(dp(34), dp(34)))
        body.addView(btns)
        // destaques
        val hl = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(10), 0, dp(10), dp(12)) }
        for ((i, it) in items.take(6).withIndex()) {
            val c = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
            val ring = FrameLayout(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(1), Color.rgb(90, 90, 90)) } }
            val iv = RoundImage(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.DKGRAY) } }
            ring.addView(iv, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            load(iv, it, 160, false)
            c.addView(ring, LinearLayout.LayoutParams(dp(66), dp(66)))
            c.addView(txt(listOf("✨ vibes", "dump", "rolês", "me", "mood", "🎶")[i], 12f).apply { setPadding(0, dp(5), 0, 0) })
            hl.addView(c, LinearLayout.LayoutParams(dp(80), -2))
        }
        val novo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        novo.addView(FrameLayout(this).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(1), Color.rgb(90, 90, 90)) }
            addView(txt("+", 30f).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1)) }, LinearLayout.LayoutParams(dp(66), dp(66)))
        novo.addView(txt("Novo", 12f).apply { setPadding(0, dp(5), 0, 0) })
        hl.addView(novo, LinearLayout.LayoutParams(dp(80), -2))
        body.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(hl) })
        // abas
        val tabsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(FeedIcon.Kind.GRID, FeedIcon.Kind.REELS, FeedIcon.Kind.TAGGED).forEachIndexed { i, k ->
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setOnClickListener { tab = i; render() } }
            cell.addView(icon(k, 24, if (i == tab) Color.WHITE else SEC).apply { (layoutParams as LinearLayout.LayoutParams).setMargins(0, dp(10), 0, dp(10)) })
            cell.addView(View(this).apply { setBackgroundColor(if (i == tab) Color.WHITE else Color.TRANSPARENT) }, LinearLayout.LayoutParams(-1, dp(1.5f)))
            tabsRow.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        body.addView(View(this).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(-1, 1))
        body.addView(tabsRow)
        // grade 3:4 (Reels = só vídeos em 9:16)
        val list = when (tab) { 1 -> items.filter { it.isVideo }; 2 -> emptyList(); else -> items }
        if (list.isEmpty()) body.addView(txt(if (tab == 2) "Fotos e vídeos em que você foi marcado\naparecerão aqui." else "Ainda não há posts.", 14f, SEC).apply { gravity = Gravity.CENTER; setPadding(dp(20), dp(40), dp(20), dp(40)) })
        val wpx = resources.displayMetrics.widthPixels
        val gap = dp(1.5f)
        val cell = (wpx - 2 * gap) / 3
        val tileH = if (tab == 1) (cell * 16f / 9f).toInt() else (cell * 4f / 3f).toInt()
        val grid = GridLayout(this).apply { columnCount = 3 }
        list.forEachIndexed { i, it ->
            val f = FrameLayout(this)
            val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.rgb(24, 24, 24)); tag = "dance-tile" }
            f.addView(iv, FrameLayout.LayoutParams(-1, -1))
            if (it.isVideo && tab == 0) f.addView(icon(FeedIcon.Kind.REELS, 18).apply { layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(6), dp(6), 0) } })
            if (tab == 1) f.addView(txt("▷ ${likes(it.uri) * 11}", 12.5f, bold = true).apply { setShadowLayer(4f, 0f, 0f, Color.BLACK) },
                FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(6), 0, 0, dp(6)) })
            load(iv, it, cell, true)
            f.setOnClickListener { _ -> if (tab == 1 || it.isVideo && tab == 1) { reelIdx = items.filter { x -> x.isVideo }.indexOf(it); screen = 2 } else { postStart = items.indexOf(it); screen = 1 }; render() }
            f.setOnLongClickListener { _ -> postMenu(it); true }
            grid.addView(f, GridLayout.LayoutParams().apply { width = cell; height = tileH; setMargins(if (i % 3 == 0) 0 else gap / 2, 0, if (i % 3 == 2) 0 else gap / 2, gap) })
        }
        body.addView(grid)
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(bottomNav())
        root.addView(col)
    }

    private fun bottomNav(): LinearLayout {
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, dp(10)); setBackgroundColor(BG) }
        val acts = listOf<Pair<FeedIcon.Kind, () -> Unit>>(FeedIcon.Kind.HOME to { screen = 1; postStart = 0; render() }, FeedIcon.Kind.SEARCH to { startActivity(Intent(this, GalleryActivity::class.java)) },
            FeedIcon.Kind.ADD to { startActivity(Intent(this, GalleryActivity::class.java)) }, FeedIcon.Kind.REELS to { if (items.any { it.isVideo }) { reelIdx = 0; screen = 2; render() } })
        for ((k, a) in acts) nav.addView(FrameLayout(this).apply { addView(icon(k, 26, filled = false, onClick = a), FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)) }, LinearLayout.LayoutParams(0, dp(30), 1f))
        nav.addView(FrameLayout(this).apply { addView(avatar(28, ring = false).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(dp(1.5f), Color.WHITE) } },
            FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER)); setOnClickListener { screen = 0; render() } }, LinearLayout.LayoutParams(0, dp(30), 1f))
        return LinearLayout(this).apply { orientation = LinearLayout.VERTICAL
            addView(View(this@FeedActivity).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(-1, 1)); addView(nav) }
    }

    private fun postMenu(it: MediaItem) {
        val i = items.indexOf(it)
        AlertDialog.Builder(this).setItems(arrayOf("◀ Mover para antes", "Mover para depois ▶", "✏ Legenda", "✨ Abrir no editor")) { _, w ->
            when (w) {
                0 -> if (i > 0) { items = items.toMutableList().apply { add(i - 1, removeAt(i)) }; saveOrder(); render() }
                1 -> if (i < items.size - 1) { items = items.toMutableList().apply { add(i + 1, removeAt(i)) }; saveOrder(); render() }
                2 -> { val et = EditText(this).apply { setText(caption(it.uri)) }
                    AlertDialog.Builder(this).setTitle("Legenda").setView(et).setPositiveButton("OK") { _, _ -> setCaption(it.uri, et.text.toString()); render() }.show() }
                else -> startActivity(Intent(this, StudioActivity::class.java).setData(it.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }.show()
    }

    private fun editProfile(first: Boolean = false) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), 0) }
        val fields = listOf("user" to username, "name" to fullName, "bio" to bio, "followers" to followers, "following" to following)
        val labels = listOf("Nome de usuário", "Nome", "Bio", "Seguidores", "Seguindo")
        val edits = fields.mapIndexed { i, (_, v) -> box.addView(txt(labels[i], 12f, Color.GRAY)); EditText(this).apply { setText(v) }.also { box.addView(it) } }
        if (first) edits.take(3).forEach { it.setText("") }
        edits[0].hint = "seu @ (sem o @)"; edits[1].hint = "Seu nome"; edits[2].hint = "Sua bio"
        AlertDialog.Builder(this).setTitle(if (first) "Seu perfil" else "Editar perfil").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Salvar") { _, _ -> prefs.edit().apply { fields.forEachIndexed { i, (k, d) ->
                putString(k, edits[i].text.toString().trim().removePrefix("@").ifEmpty { d }) } }.apply(); render() }.show()
    }

    // ------------------------------------------------------------------ publicações (feed)

    private var postStart = 0
    private val postViews = ArrayList<Pair<FrameLayout, MediaItem>>()

    private fun posts() {
        postViews.clear()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(10)) }
        top.addView(icon(FeedIcon.Kind.BACK, 24) { screen = 0; render() })
        val tt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        tt.addView(txt(username.uppercase(), 12f, SEC, bold = true)); tt.addView(txt("Publicações", 16f, bold = true))
        top.addView(tt, LinearLayout.LayoutParams(0, -2, 1f)); top.addView(View(this), LinearLayout.LayoutParams(dp(24), 1))
        col.addView(top)
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }; val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list)
        val wpx = resources.displayMetrics.widthPixels
        for (it in items) {
            val post = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val h = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)) }
            h.addView(avatar(34), LinearLayout.LayoutParams(dp(34), dp(34)))
            h.addView(txt(username, 14f, bold = true).apply { setPadding(dp(10), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            h.addView(icon(FeedIcon.Kind.MORE, 22) { postMenu(it) })
            post.addView(h)
            val media = FrameLayout(this)
            val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.rgb(16, 16, 16)) }
            media.addView(iv, FrameLayout.LayoutParams(-1, -1))
            val heart = FeedIcon(this, FeedIcon.Kind.HEART, Color.WHITE, filled = true).apply { alpha = 0f }
            media.addView(heart, FrameLayout.LayoutParams(dp(100), dp(100), Gravity.CENTER))
            load(iv, it, 720, true)
            post.addView(media, LinearLayout.LayoutParams(wpx, (wpx * 5f / 4f).toInt()))
            val likeIcon = icon(FeedIcon.Kind.HEART, 26)
            val a = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(6)) }
            a.addView(likeIcon); a.addView(View(this), LinearLayout.LayoutParams(dp(16), 1))
            a.addView(icon(FeedIcon.Kind.COMMENT, 25)); a.addView(View(this), LinearLayout.LayoutParams(dp(16), 1))
            a.addView(icon(FeedIcon.Kind.SEND, 25)); a.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            a.addView(icon(FeedIcon.Kind.BOOKMARK, 25))
            post.addView(a)
            // curtir com dois toques (coração grande aparecendo)
            val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true
                override fun onDoubleTap(e: MotionEvent): Boolean {
                    likeIcon.color = Color.rgb(255, 48, 64); likeIcon.filled = true; likeIcon.invalidate()
                    heart.alpha = 1f; heart.scaleX = 0.4f; heart.scaleY = 0.4f
                    heart.animate().scaleX(1.1f).scaleY(1.1f).setDuration(180).withEndAction { heart.animate().alpha(0f).setStartDelay(350).setDuration(250).start() }.start()
                    return true
                }
            })
            media.setOnTouchListener { _, e -> gd.onTouchEvent(e) }
            likeIcon.setOnClickListener { likeIcon.filled = !likeIcon.filled; likeIcon.color = if (likeIcon.filled) Color.rgb(255, 48, 64) else Color.WHITE; likeIcon.invalidate() }
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(14), dp(18)) }
            info.addView(txt("${likes(it.uri)} curtidas", 14f, bold = true))
            val cap = caption(it.uri)
            if (cap.isNotBlank()) info.addView(txt(boldUser(cap), 14f).apply { setPadding(0, dp(5), 0, 0) })
            info.addView(txt("Ver todos os ${likes(it.uri) / 9} comentários", 14f, SEC).apply { setPadding(0, dp(5), 0, 0) })
            val days = ((System.currentTimeMillis() / 1000 - it.date) / 86400).coerceAtLeast(0)
            info.addView(txt(if (days == 0L) "Hoje" else "Há $days dias", 12f, SEC).apply { setPadding(0, dp(5), 0, 0) })
            post.addView(info)
            list.addView(post)
            postViews += media to it
        }
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> pickVisible(scroll) }
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(bottomNav())
        root.addView(col)
        scroll.post { postViews.getOrNull(postStart)?.let { p -> scroll.scrollTo(0, (p.first.parent as View).top) }; pickVisible(scroll) }
    }

    private fun pickVisible(scroll: ScrollView) {
        val sy = scroll.scrollY; val vh = scroll.height
        var best: Pair<FrameLayout, MediaItem>? = null; var bv = 0
        for (p in postViews) {
            val top = (p.first.parent as View).top + p.first.top; val bottom = top + p.first.height
            val v = max(0, min(bottom, sy + vh) - max(top, sy)); if (v > bv) { bv = v; best = p }
        }
        val b = best ?: return
        if (!b.second.isVideo) { stopPlayer(); return }
        if (playingIn === b.first) return
        play(b.first, b.second.uri, muted = true)
    }

    // ------------------------------------------------------------------ reels em tela cheia

    private fun reels() {
        val vids = items.filter { it.isVideo }
        if (vids.isEmpty()) { screen = 0; render(); return }
        reelIdx = reelIdx.coerceIn(0, vids.size - 1)
        val it = vids[reelIdx]
        val f = FrameLayout(this)
        val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        f.addView(iv, FrameLayout.LayoutParams(-1, -1)); load(iv, it, 720, false)
        // degradê embaixo para o texto
        f.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(Color.argb(150, 0, 0, 0), Color.TRANSPARENT)) },
            FrameLayout.LayoutParams(-1, dp(260), Gravity.BOTTOM))
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(14), dp(12), dp(14), 0) }
        top.addView(icon(FeedIcon.Kind.BACK, 24) { screen = 0; render() })
        top.addView(txt("Reels", 22f, bold = true).apply { setPadding(dp(10), 0, 0, 0) })
        f.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        // ações à direita
        val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        for ((k, n) in listOf(FeedIcon.Kind.HEART to "${likes(it.uri)}", FeedIcon.Kind.COMMENT to "${likes(it.uri) / 9}", FeedIcon.Kind.SEND to "${likes(it.uri) / 20}", FeedIcon.Kind.MORE to "")) {
            side.addView(icon(k, 28)); if (n.isNotEmpty()) side.addView(txt(n, 12.5f).apply { setPadding(0, dp(4), 0, dp(16)) }) else side.addView(View(this), LinearLayout.LayoutParams(1, dp(16)))
        }
        side.addView(avatar(28, ring = false).apply { background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setStroke(dp(2), Color.WHITE) } }, LinearLayout.LayoutParams(dp(28), dp(28)))
        f.addView(side, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM).apply { setMargins(0, 0, dp(12), dp(40)) })
        // usuário, legenda e música
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val u = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        u.addView(avatar(32, ring = false), LinearLayout.LayoutParams(dp(32), dp(32)))
        u.addView(txt(username, 14f, bold = true).apply { setPadding(dp(10), 0, dp(10), 0) })
        u.addView(txt("Seguir", 13f, bold = true).apply { setPadding(dp(10), dp(4), dp(10), dp(4)); background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setStroke(dp(1), Color.WHITE) } })
        info.addView(u)
        val cap = caption(it.uri)
        if (cap.isNotBlank()) info.addView(txt(cap, 14f).apply { setPadding(0, dp(10), 0, 0); maxLines = 2 })
        val m = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(10), 0, 0) }
        m.addView(icon(FeedIcon.Kind.MUSIC, 14)); m.addView(txt("$username · Áudio original", 13f).apply { setPadding(dp(6), 0, 0, 0) })
        info.addView(m)
        f.addView(info, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(14), 0, dp(70), dp(28)) })
        // deslizar para cima/baixo = próximo/anterior
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (abs(vy) < abs(vx)) return false
                reelIdx = (reelIdx + if (vy < 0) 1 else -1).coerceIn(0, vids.size - 1); render(); return true
            }
        })
        f.setOnTouchListener { _, e -> gd.onTouchEvent(e) }
        root.addView(f, FrameLayout.LayoutParams(-1, -1))
        f.post { play(f, it.uri, muted = false, index = 1) }
    }

    // ------------------------------------------------------------------ vídeo

    private fun play(container: FrameLayout, uri: Uri, muted: Boolean, index: Int = -1) {
        stopPlayer()
        val tv = TextureView(this)
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                try {
                    player = MediaPlayer().apply {
                        setDataSource(this@FeedActivity, uri); setSurface(Surface(st)); isLooping = true; if (muted) setVolume(0f, 0f)
                        setOnVideoSizeChangedListener { _, vw, vh ->
                            if (vw > 0 && vh > 0 && tv.width > 0) { val s = max(tv.width.toFloat() / vw, tv.height.toFloat() / vh)
                                tv.setTransform(android.graphics.Matrix().apply { setScale(vw * s / tv.width, vh * s / tv.height, tv.width / 2f, tv.height / 2f) }) }
                        }
                        setOnPreparedListener { it.start() }; prepareAsync()
                    }
                } catch (_: Exception) {}
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        if (index >= 0) container.addView(tv, index, FrameLayout.LayoutParams(-1, -1)) else container.addView(tv, 1, FrameLayout.LayoutParams(-1, -1))
        playingIn = container
    }

    private fun stopPlayer() {
        player?.let { try { it.stop(); it.release() } catch (_: Exception) {} }; player = null
        playingIn?.let { f -> for (i in f.childCount - 1 downTo 0) if (f.getChildAt(i) is TextureView) f.removeViewAt(i) }; playingIn = null
    }
}

/** O feed dança se você deu acesso à música, deixou "dançar" ligado e algo está tocando. */
private object NowPlayingAccess {
    fun dancing(ctx: android.content.Context): Boolean = com.aurora.cam.music.NowPlaying.hasAccess(ctx) &&
        ctx.getSharedPreferences("music", android.content.Context.MODE_PRIVATE).getBoolean("dance", true) &&
        com.aurora.cam.music.NowPlaying.info(ctx)?.playing == true
}
