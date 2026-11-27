package com.aurora.cam.studio

import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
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
import java.io.File
import kotlin.math.roundToInt

/** Item da galeria interna (fotos/vídeos do app em DCIM/AuroraCam). */
class MediaItem(val uri: Uri, val isVideo: Boolean, val name: String, val date: Long, val size: Long)

object Media {
    /** Lista as fotos e vídeos do app (mais recentes primeiro). */
    fun list(ctx: Context): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        for ((coll, video) in listOf(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to false,
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to true)) {
            try {
                ctx.contentResolver.query(coll, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.SIZE),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("DCIM/AuroraCam%"), null)?.use { c ->
                    while (c.moveToNext()) out += MediaItem(ContentUris.withAppendedId(coll, c.getLong(0)), video, c.getString(1) ?: "", c.getLong(2), c.getLong(3))
                }
            } catch (_: Exception) {}
        }
        return out.sortedByDescending { it.date }
    }

    /**
     * Live Photo (Motion Photo): o vídeo fica no fim do JPEG; o tamanho está no XMP
     * (Item:Semantic="MotionPhoto" Item:Length / MicroVideoOffset). Devolve o MP4 extraído.
     */
    fun liveVideo(ctx: Context, uri: Uri): File? = try {
        val bytes = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: null
        if (bytes == null) null else {
            val head = String(bytes, 0, minOf(bytes.size, 256 * 1024), Charsets.ISO_8859_1)
            val len = Regex("""Semantic="MotionPhoto"\s+Item:Length="(\d+)"""").find(head)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""MicroVideoOffset="(\d+)"""").find(head)?.groupValues?.get(1)?.toIntOrNull()
            val start = if (len != null && len in 1 until bytes.size) bytes.size - len else {
                // reserva: procura a caixa "ftyp" do MP4 depois do JPEG
                var at = -1
                for (i in 1024 until bytes.size - 8) if (bytes[i] == 'f'.code.toByte() && bytes[i + 1] == 't'.code.toByte() && bytes[i + 2] == 'y'.code.toByte() && bytes[i + 3] == 'p'.code.toByte()) { at = i - 4; break }
                at
            }
            if (start <= 0 || bytes.size - start < 2048) null else File(ctx.cacheDir, "live_${System.nanoTime()}.mp4").also { f -> f.outputStream().use { it.write(bytes, start, bytes.size - start) } }
        }
    } catch (_: Exception) { null }

    fun isLive(ctx: Context, uri: Uri): Boolean = try {
        ctx.contentResolver.openInputStream(uri)?.use { s -> val b = ByteArray(128 * 1024); val n = s.read(b); String(b, 0, maxOf(0, n), Charsets.ISO_8859_1).let { it.contains("MotionPhoto") || it.contains("MicroVideo") } } ?: false
    } catch (_: Exception) { false }
}

/**
 * Galeria interna: suas fotos e vídeos do app. Toque = abrir no editor; segure = selecionar
 * vários (para Reels/feed/aplicar estilo).
 */
class GalleryActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var grid: GridLayout
    private lateinit var bar: LinearLayout
    private lateinit var title: TextView
    private var items: List<MediaItem> = emptyList()
    private val selected = LinkedHashSet<Uri>()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private fun btn(label: String, primary: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 14f; gravity = Gravity.CENTER
        setTextColor(Color.WHITE); if (primary) typeface = android.graphics.Typeface.DEFAULT_BOLD
        background = if (primary) com.aurora.cam.ui.Y2K.primary(context) else com.aurora.cam.ui.Y2K.chip(context, false)
        setPadding(dp(14), dp(8), dp(14), dp(8)); setOnClickListener { onClick() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Stickers3D.init(this)
        window.statusBarColor = Color.BLACK
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = com.aurora.cam.ui.Y2K.screen() }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), dp(6), dp(8), dp(6)) }
        top.addView(btn("←") { finish() }.also { com.aurora.cam.ui.PixelIcons.iconOnly(it, com.aurora.cam.ui.PixelIcons.Kind.BACK) })
        title = TextView(this).apply { text = "Galeria"; setTextColor(com.aurora.cam.ui.Y2K.PINK); textSize = 19f; typeface = com.aurora.cam.ui.Y2K.titleFont(context); setPadding(dp(10), 0, 0, 0) }
        top.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(btn("📱 Meu feed") { startActivity(Intent(this, FeedActivity::class.java)) }.also { com.aurora.cam.ui.PixelIcons.decorate(it) })
        col.addView(top)
        npBar = com.aurora.cam.music.NowPlayingBar(this)
        npBar.background = null
        col.addView(com.aurora.cam.ui.Y2K.window(this, "tocando_agora.mp3", npBar, com.aurora.cam.ui.PixelIcons.Kind.MUSIC), LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(8), 0, dp(8), dp(6)) })
        grid = GridLayout(this).apply { columnCount = 3 }
        col.addView(com.aurora.cam.ui.Y2K.window(this, "minhas_fotos", ScrollView(this).apply { addView(grid); layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) }, com.aurora.cam.ui.PixelIcons.Kind.FOLDER),
            LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(dp(6), 0, dp(6), dp(6)) })
        bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), dp(8)); visibility = View.GONE }
        col.addView(bar)
        setContentView(col)
        col.setOnApplyWindowInsetsListener { v, ins -> @Suppress("DEPRECATION") v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom); ins }
    }

    override fun onResume() { super.onResume(); reload(); npBar.start() }
    override fun onPause() { npBar.stop(); super.onPause() }
    private lateinit var npBar: com.aurora.cam.music.NowPlayingBar
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun reload() {
        scope.launch {
            items = withContext(Dispatchers.IO) { Media.list(this@GalleryActivity) }
            render()
        }
    }

    private fun render() {
        grid.removeAllViews()
        val cell = resources.displayMetrics.widthPixels / 3
        title.text = if (selected.isEmpty()) "Galeria · ${items.size}" else "${selected.size} selecionado(s)"
        for (it in items) {
            val f = FrameLayout(this)
            val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.rgb(25, 25, 28)) }
            f.addView(iv, FrameLayout.LayoutParams(-1, -1))
            val badge = TextView(this).apply { textSize = 11f; setTextColor(Color.WHITE); setShadowLayer(4f, 0f, 0f, Color.BLACK); setPadding(dp(5), dp(3), dp(5), dp(3)) }
            f.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
            if (it.uri in selected) f.foreground = GradientDrawable().apply { setColor(Color.argb(90, 255, 79, 184)); setStroke(dp(3), com.aurora.cam.ui.Y2K.PINK) }
            grid.addView(f, GridLayout.LayoutParams().apply { width = cell; height = (cell * 1.25f).toInt() })
            scope.launch {
                val (bmp, live) = withContext(Dispatchers.IO) {
                    val b = try { contentResolver.loadThumbnail(it.uri, Size(cell, cell), null) } catch (_: Exception) { null }
                    b to (!it.isVideo && it.size > 600_000 && Media.isLive(this@GalleryActivity, it.uri))
                }
                bmp?.let { b -> iv.setImageBitmap(b) }
                badge.text = when { it.isVideo -> "▶"; live -> "LIVE"; else -> "" }
            }
            f.setOnClickListener { _ ->
                if (selected.isNotEmpty()) { toggle(it.uri); return@setOnClickListener }
                startActivity(Intent(this, StudioActivity::class.java).setData(it.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
            f.setOnLongClickListener { _ -> toggle(it.uri); true }
        }
        bar.removeAllViews()
        bar.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
        if (selected.isNotEmpty()) {
            bar.addView(btn("🎬 Criar Reels", true) {
                startActivity(Intent(this, ReelActivity::class.java).putParcelableArrayListExtra("uris", ArrayList(selected)))
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8) })
            bar.addView(btn("✕ Limpar") { selected.clear(); render() })
        }
    }

    private fun toggle(u: Uri) { if (!selected.remove(u)) selected += u; render() }

    @Suppress("unused") private fun keep(b: Bitmap) = b
}
