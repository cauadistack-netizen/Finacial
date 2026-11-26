package com.aurora.cam.studio

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * "Meu feed": prévia do seu perfil com os posts animados — grade (miniaturas se mexendo) e
 * feed rolável onde o vídeo visível toca sozinho, em loop, sem som.
 */
class FeedActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private var items: List<MediaItem> = emptyList()
    private var feedMode = false
    private val tiles = ArrayList<Pair<ImageView, List<Bitmap>>>()
    private var tick = 0
    private var player: MediaPlayer? = null
    private var playing: FrameLayout? = null
    private val feedItems = ArrayList<Pair<FrameLayout, MediaItem>>()
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private val animator = object : Runnable {
        override fun run() {
            tick++
            for ((iv, frames) in tiles) if (frames.size > 1) iv.setImageBitmap(frames[tick % frames.size])
            ui.postDelayed(this, 140)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8)) }
        top.addView(TextView(this).apply { text = "←"; textSize = 20f; setTextColor(Color.WHITE); setPadding(dp(6), 0, dp(14), 0); setOnClickListener { if (feedMode) { feedMode = false; render() } else finish() } })
        top.addView(TextView(this).apply { text = "Meu feed (prévia)"; textSize = 17f; setTextColor(Color.WHITE) }, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(top)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll = ScrollView(this).apply { addView(content) }
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> if (feedMode) pickVisible() }
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(col)
        col.setOnApplyWindowInsetsListener { v, ins -> @Suppress("DEPRECATION") v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom); ins }
        scope.launch { items = withContext(Dispatchers.IO) { Media.list(this@FeedActivity) }; render() }
    }

    override fun onResume() { super.onResume(); ui.post(animator) }
    override fun onPause() { ui.removeCallbacks(animator); stopPlayer(); super.onPause() }
    override fun onDestroy() { scope.cancel(); stopPlayer(); super.onDestroy() }

    private fun frames(it: MediaItem, side: Int): List<Bitmap> {
        if (!it.isVideo) return listOfNotNull(try { contentResolver.loadThumbnail(it.uri, Size(side, side), null) } catch (_: Exception) { null })
        val mr = MediaMetadataRetriever()
        return try {
            mr.setDataSource(this, it.uri)
            val dur = mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val n = 8
            (0 until n).mapNotNull { k -> mr.getScaledFrameAtTime(min(dur, 4000L) * 1000L * k / n, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side) }
        } catch (_: Exception) { emptyList() } finally { mr.release() }
    }

    private fun render() {
        stopPlayer(); tiles.clear(); feedItems.clear(); content.removeAllViews()
        if (items.isEmpty()) { content.addView(TextView(this).apply { text = "Ainda não há posts. Crie no editor ou no Reels."; setTextColor(Color.GRAY); setPadding(dp(16), dp(30), dp(16), 0) }); return }
        // cabeçalho do perfil
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(14)) }
        val av = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true; background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.DKGRAY) } }
        head.addView(av, LinearLayout.LayoutParams(dp(76), dp(76)))
        head.addView(TextView(this).apply { text = "${items.size}\nposts"; gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 14f }, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(head)
        scope.launch { withContext(Dispatchers.IO) { frames(items.first(), 200).firstOrNull() }?.let { av.setImageBitmap(it) } }
        if (!feedMode) {
            val cell = resources.displayMetrics.widthPixels / 3
            val grid = GridLayout(this).apply { columnCount = 3 }
            items.forEachIndexed { idx, it ->
                val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.rgb(25, 25, 28)); setPadding(1, 1, 1, 1)
                    setOnClickListener { _ -> feedMode = true; render(); scroll.post { feedItems.getOrNull(idx)?.let { p -> scroll.scrollTo(0, (p.first.parent as View).top) }; pickVisible() } } }
                grid.addView(iv, GridLayout.LayoutParams().apply { width = cell; height = (cell * 4f / 3f).toInt() })
                scope.launch { val fr = withContext(Dispatchers.IO) { frames(it, cell) }; if (fr.isNotEmpty()) { iv.setImageBitmap(fr[0]); tiles += iv to fr } }
            }
            content.addView(grid)
        } else {
            val wpx = resources.displayMetrics.widthPixels
            for (it in items) {
                val post = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                post.addView(TextView(this).apply { text = "●  você"; setTextColor(Color.WHITE); textSize = 14f; setPadding(dp(12), dp(10), dp(12), dp(8)) })
                val media = FrameLayout(this)
                val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.rgb(20, 20, 22)) }
                media.addView(iv, FrameLayout.LayoutParams(-1, -1))
                post.addView(media, LinearLayout.LayoutParams(wpx, (wpx * 5f / 4f).toInt()))
                post.addView(TextView(this).apply { text = "♡   💬   ➤"; setTextColor(Color.WHITE); textSize = 20f; setPadding(dp(12), dp(8), dp(12), dp(18)) })
                content.addView(post)
                feedItems += media to it
                scope.launch { val fr = withContext(Dispatchers.IO) { frames(it, 720) }; if (fr.isNotEmpty()) { iv.setImageBitmap(fr[0]); if (it.isVideo) tiles += iv to fr } }
            }
        }
    }

    /** Toca o vídeo mais visível (um por vez, como no app de fotos). */
    private fun pickVisible() {
        val sy = scroll.scrollY; val vh = scroll.height
        var best: Pair<FrameLayout, MediaItem>? = null; var bestVis = 0
        for (p in feedItems) {
            val post = p.first.parent as View
            val top = post.top + p.first.top; val bottom = top + p.first.height
            val vis = max(0, min(bottom, sy + vh) - max(top, sy))
            if (vis > bestVis) { bestVis = vis; best = p }
        }
        val b = best ?: return
        if (!b.second.isVideo) { stopPlayer(); return }
        if (playing === b.first) return
        stopPlayer()
        val tv = TextureView(this)
        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                try {
                    player = MediaPlayer().apply {
                        setDataSource(this@FeedActivity, b.second.uri); setSurface(Surface(st)); isLooping = true; setVolume(0f, 0f)
                        setOnPreparedListener { it.start() }
                        // preenche o quadro 4:5 sem distorcer (center-crop)
                        setOnVideoSizeChangedListener { _, vw, vh ->
                            if (vw > 0 && vh > 0) { val sx = tv.width.toFloat() / vw; val sy = tv.height.toFloat() / vh; val s = max(sx, sy)
                                tv.setTransform(android.graphics.Matrix().apply { setScale(vw * s / tv.width, vh * s / tv.height, tv.width / 2f, tv.height / 2f) }) }
                        }
                        prepareAsync()
                    }
                } catch (_: Exception) {}
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
        b.first.addView(tv, FrameLayout.LayoutParams(-1, -1))
        playing = b.first
    }

    private fun stopPlayer() {
        player?.let { try { it.stop(); it.release() } catch (_: Exception) {} }; player = null
        playing?.let { f -> for (i in f.childCount - 1 downTo 1) f.removeViewAt(i) }; playing = null
    }
}
