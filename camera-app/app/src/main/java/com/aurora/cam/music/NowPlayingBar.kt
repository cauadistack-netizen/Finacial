package com.aurora.cam.music

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.aurora.cam.ui.PixelIcons
import com.aurora.cam.ui.Y2K
import kotlin.math.roundToInt

/**
 * Barra "tocando agora": capa, música e artista, voltar/tocar/pular e o botão de dançar.
 * Quando "dançar" está ligado, a batida ao vivo faz a tela inteira se mexer (e o editor usa o BPM).
 */
class NowPlayingBar(ctx: Context) : LinearLayout(ctx) {
    private fun dp(v: Number) = (v.toFloat() * resources.displayMetrics.density).roundToInt()
    private val prefs = ctx.getSharedPreferences("music", Context.MODE_PRIVATE)
    var dancing: Boolean
        get() = prefs.getBoolean("dance", true)
        set(v) { prefs.edit().putBoolean("dance", v).apply(); refresh() }
    /** BPM ao vivo (chamado a cada segundo quando muda). */
    var onBeat: ((bpm: Float, beatTime: Double) -> Unit)? = null

    private val art = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(10).toFloat()) } }
        clipToOutline = true
    }
    private val title = TextView(ctx).apply { setTextColor(Color.WHITE); textSize = 13f; typeface = Typeface.DEFAULT_BOLD; isSingleLine = true; ellipsize = TextUtils.TruncateAt.MARQUEE; marqueeRepeatLimit = -1 }
    private val sub = TextView(ctx).apply { setTextColor(Y2K.BABY); textSize = 11f; isSingleLine = true; ellipsize = TextUtils.TruncateAt.END }
    private val bpmTxt = TextView(ctx).apply { setTextColor(Y2K.PINK); textSize = 10f; typeface = Typeface.MONOSPACE }
    private fun iconBtn(kind: PixelIcons.Kind, f: () -> Unit) = ImageView(context).apply {
        setImageDrawable(PixelIcons.drawable(context, kind)); setPadding(dp(6), dp(6), dp(6), dp(6)); setOnClickListener { f(); postDelayed({ refresh() }, 300) }
    }
    private val playBtn = iconBtn(PixelIcons.Kind.PLAY) { NowPlaying.playPause(context) }
    private val prevBtn = iconBtn(PixelIcons.Kind.PREV) { NowPlaying.prev(context) }
    private val nextBtn = iconBtn(PixelIcons.Kind.NEXT) { NowPlaying.next(context) }
    private val danceBtn = TextView(ctx).apply { textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding(dp(10), dp(5), dp(10), dp(5)); setOnClickListener { dancing = !dancing } }

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = Y2K.panel(ctx); setPadding(dp(8), dp(6), dp(8), dp(6))
        addView(art, LayoutParams(dp(42), dp(42)))
        addView(LinearLayout(ctx).apply { orientation = VERTICAL; setPadding(dp(8), 0, dp(4), 0); addView(title); addView(sub); addView(bpmTxt) }, LayoutParams(0, -2, 1f))
        addView(prevBtn, LayoutParams(dp(36), dp(36)))
        addView(playBtn, LayoutParams(dp(36), dp(36)))
        addView(nextBtn, LayoutParams(dp(36), dp(36)))
        addView(danceBtn, LayoutParams(-2, dp(32)).apply { marginStart = dp(4) })
        setOnClickListener { if (!NowPlaying.hasAccess(context)) NowPlaying.requestAccess(context) }
    }

    private var lastBpm = 0f
    private val tick = object : Runnable { override fun run() { refresh(); postDelayed(this, 1000) } }

    fun start() { refresh(); post(tick); postDelayed({ title.isSelected = true }, 1500) }   // nome rolando (marquee)
    fun stop() { removeCallbacks(tick); LiveBeat.stop(); Dancer.stop() }

    fun refresh() {
        danceBtn.text = if (dancing) "💃 dançando" else "💃 dançar"
        danceBtn.background = Y2K.chip(context, dancing)
        if (!NowPlaying.hasAccess(context)) {
            art.setImageDrawable(PixelIcons.drawable(context, PixelIcons.Kind.MUSIC)); title.text = "Conectar à música que está tocando"
            sub.text = "Toque aqui e permita o Aurora Cam (só capa, nome e controles)"; bpmTxt.text = ""
            playBtn.visibility = GONE; prevBtn.visibility = GONE; nextBtn.visibility = GONE; LiveBeat.stop(); Dancer.stop(); return
        }
        playBtn.visibility = VISIBLE; prevBtn.visibility = VISIBLE; nextBtn.visibility = VISIBLE
        val i = NowPlaying.info(context)
        if (i == null) { art.setImageDrawable(PixelIcons.drawable(context, PixelIcons.Kind.MUSIC)); title.text = "Nada tocando"; sub.text = "Dê play no Spotify ou outro app de música"; bpmTxt.text = "" }
        else {
            if (i.art != null) art.setImageBitmap(i.art) else art.setImageDrawable(PixelIcons.drawable(context, PixelIcons.Kind.MUSIC))
            if (title.text != i.title) title.text = i.title
            sub.text = listOf(i.artist, i.app).filter { it.isNotBlank() }.joinToString(" · ")
            playBtn.setImageDrawable(PixelIcons.drawable(context, if (i.playing) PixelIcons.Kind.PAUSE else PixelIcons.Kind.PLAY))
        }
        val playing = i?.playing == true
        if (dancing && playing) {
            LiveBeat.start(context); Dancer.start(rootView)
            val b = LiveBeat.bpm()
            bpmTxt.text = if (b > 0f) "♥ ${b.roundToInt()} BPM · ${LiveBeat.source}" else "♥ ouvindo a batida…"
            val bt = LiveBeat.tracker?.beatTime()
            if (b > 0f && bt != null && kotlin.math.abs(b - lastBpm) > 0.5f) { lastBpm = b; onBeat?.invoke(b, bt) }
        } else { LiveBeat.stop(); Dancer.stop(); bpmTxt.text = "" }
    }
}

/**
 * Faz a tela dançar: botões e chips pulsam na batida, miniaturas do feed balançam.
 * Marque uma view com tag "dance" (pulsa) ou "dance-tile" (balança) para incluir; botões com fundo entram sozinhos.
 */
object Dancer {
    private var root: View? = null
    private val views = ArrayList<Pair<View, Int>>()
    private var frame = 0
    private val cb = object : Choreographer.FrameCallback {
        override fun doFrame(n: Long) {
            val r = root ?: return
            if (frame++ % 90 == 0) { views.clear(); collect(r) }
            val p = LiveBeat.pulse()
            for ((k, pr) in views.withIndex()) {
                val (v, kind) = pr
                if (kind == 1) { val s = 1f + 0.035f * p; v.scaleX = s; v.scaleY = s; v.rotation = (if (k % 2 == 0) 1.6f else -1.6f) * p }
                else { val s = 1f + 0.07f * p; v.scaleX = s; v.scaleY = s }
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun collect(v: View) {
        when {
            v.tag == "dance" -> views += v to 0
            v.tag == "dance-tile" -> views += v to 1
            v is TextView && v !is android.widget.EditText && v.isClickable && v.background != null && v.width < 900 -> views += v to 0
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i))
    }

    fun start(r: View) {
        if (root === r) return
        stop(); root = r; frame = 0
        Choreographer.getInstance().postFrameCallback(cb)
    }

    fun stop() {
        Choreographer.getInstance().removeFrameCallback(cb)
        for ((v, _) in views) { v.scaleX = 1f; v.scaleY = 1f; v.rotation = 0f }
        views.clear(); root = null
    }
}
