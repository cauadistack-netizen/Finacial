package com.aurora.cam.studio

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.aurora.cam.beauty.BeautyEngine
import com.aurora.cam.beauty.BeautyOptions
import com.aurora.cam.beauty.FaceMesh
import com.aurora.cam.ui.Y2K
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Catálogo visual de verdade: o mesmo motor que edita/exporta gera cada amostra.
 * A tela só renderiza células à vista, uma por vez, fora da thread principal. Sem imagens
 * genéricas repetidas nem reciclagem de bitmaps que um ImageView ainda esteja usando.
 */
class EffectPreviewGrid(private val activity: Activity, private val scope: CoroutineScope) {
    data class Tile(
        val key: String,
        val label: String,
        val selected: Boolean = false,
        val unavailable: String = "Sem prévia",
        val render: () -> Bitmap?,
        val pick: () -> Unit
    )

    private val renderGate = Mutex()
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).roundToInt()

    fun add(parent: LinearLayout, tiles: List<Tile>, rows: Int = 2) {
        if (tiles.isEmpty()) return
        val scroller = HorizontalScrollView(activity).apply { isHorizontalScrollBarEnabled = true }
        val grid = GridLayout(activity).apply {
            rowCount = rows.coerceIn(1, 3)
            orientation = GridLayout.VERTICAL
        }
        data class Cell(val tile: Tile, val wrapper: LinearLayout, val image: ImageView, val status: TextView, var finished: Boolean = false)
        val cells = tiles.map { tile ->
            val frame = android.widget.FrameLayout(activity).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(9).toFloat()
                    setColor(Color.rgb(34, 29, 47))
                    setStroke(dp(if (tile.selected) 3 else 1), if (tile.selected) Y2K.PINK else Color.rgb(82, 72, 99))
                }
                clipToOutline = true
            }
            val iv = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setPadding(dp(3), dp(3), dp(3), dp(3))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            frame.addView(iv, android.widget.FrameLayout.LayoutParams(-1, -1))
            val st = TextView(activity).apply {
                text = "…"; gravity = Gravity.CENTER; textSize = 10f; setTextColor(Color.LTGRAY)
            }
            frame.addView(st, android.widget.FrameLayout.LayoutParams(-1, -1))
            val wrapper = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                contentDescription = tile.label + if (tile.selected) ", selecionado" else ""
                setOnClickListener { tile.pick() }
                isFocusable = true
            }
            wrapper.addView(frame, LinearLayout.LayoutParams(dp(76), dp(76)))
            wrapper.addView(TextView(activity).apply {
                text = tile.label; textSize = 10f; maxLines = 2; gravity = Gravity.CENTER
                setTextColor(if (tile.selected) Y2K.PINK else Color.WHITE)
            }, LinearLayout.LayoutParams(-1, dp(32)))
            grid.addView(wrapper, GridLayout.LayoutParams().apply {
                width = dp(84); height = dp(112); setMargins(0, 0, dp(5), dp(3))
            })
            Cell(tile, wrapper, iv, st)
        }
        fun present(cell: Cell, b: Bitmap?) {
            cell.finished = true
            if (b != null) { cell.image.setImageBitmap(b); cell.status.visibility = View.GONE }
            else { cell.status.text = cell.tile.unavailable }
        }
        var worker: Job? = null
        fun refresh() {
            if (!scroller.isAttachedToWindow) return
            val visible = Rect()
            // ImageViews fora da tela não retêm todas as miniaturas já visitadas.
            for (cell in cells) if (cell.finished && !cell.wrapper.getGlobalVisibleRect(visible)) {
                cell.image.setImageDrawable(null)
                cell.status.text = "…"
                cell.status.visibility = View.VISIBLE
                cell.finished = false
            }
            if (worker?.isActive == true) return
            worker = scope.launch {
                while (scroller.isAttachedToWindow) {
                    val c = cells.firstOrNull { !it.finished && it.wrapper.getGlobalVisibleRect(visible) } ?: break
                    val b = renderGate.withLock {
                        cache.get(c.tile.key) ?: withContext(Dispatchers.Default) {
                            try { c.tile.render() } catch (_: Exception) { null }
                        }?.also { cache.put(c.tile.key, it) }
                    }
                    if (scroller.isAttachedToWindow && c.wrapper.getGlobalVisibleRect(visible)) present(c, b)
                }
            }
        }
        scroller.setOnScrollChangeListener { _, _, _, _, _ -> refresh() }
        scroller.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.post { refresh() } }
            override fun onViewDetachedFromWindow(v: View) { worker?.cancel(); worker = null }
        })
        // Também reavalia quando um painel vertical rola e estas miniaturas aparecem.
        val listener = android.view.ViewTreeObserver.OnScrollChangedListener { refresh() }
        scroller.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.viewTreeObserver.addOnScrollChangedListener(listener) }
            override fun onViewDetachedFromWindow(v: View) {
                if (v.viewTreeObserver.isAlive) v.viewTreeObserver.removeOnScrollChangedListener(listener)
            }
        })
        scroller.addView(grid)
        parent.addView(scroller, LinearLayout.LayoutParams(-1, -2))
        scroller.post { refresh() }
    }

    fun filmDialog(title: String, group: List<FilmLuts.Entry>, selected: Int, sample: PreviewSample?, onPick: (FilmLuts.Entry) -> Unit) {
        val panel = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10)) }
        val dialog = android.app.AlertDialog.Builder(activity).setTitle(title).setView(panel).setNegativeButton("Voltar", null).create()
        add(panel, group.map { e ->
            Tile("film/${sample?.key}/${e.i}", e.name, e.i == selected,
                render = { sample?.film(e.i) }, pick = { dialog.dismiss(); onPick(e) })
        }, rows = 3)
        dialog.show()
    }
}

/** Cópia pequena e privada da imagem de origem; o hash dos pixels invalida amostras de outras fotos. */
class PreviewSample private constructor(val source: Bitmap) {
    val key: String by lazy {
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        "${source.width}x${source.height}/${pixels.contentHashCode()}"
    }

    companion object {
        const val SIDE = 192
        /** Mostra um quadro onde o efeito de festa realmente está ativo. */
        fun partyTime(lag: PartyFx.Lag, fx: PartyFx.Fx): Float {
            fun strength(f: PartyFx.Frame): Float = when (fx) {
                PartyFx.Fx.GLITCH -> f.glitch
                PartyFx.Fx.HUD -> f.ping.toFloat()
                PartyFx.Fx.ZOOM -> f.punch
                PartyFx.Fx.FLASH -> f.flash
                PartyFx.Fx.RGB -> f.split
                PartyFx.Fx.SHAKE -> kotlin.math.abs(f.shakeX) + kotlin.math.abs(f.shakeY)
                PartyFx.Fx.ECHO -> f.layers.size.toFloat()
                PartyFx.Fx.STROBE -> f.dark
                PartyFx.Fx.FACE_ZOOM -> f.faceZoom
                PartyFx.Fx.AURA -> f.aura
                PartyFx.Fx.SPARKLE -> f.sparkle
            }
            return (0..179).map { 0.12f + it / 30f }.maxByOrNull {
                strength(PartyFx.frame(lag, setOf(fx), it, null, 1f))
            } ?: 1.37f
        }
        fun of(bitmap: Bitmap?): PreviewSample? {
            if (bitmap == null || bitmap.isRecycled || bitmap.width < 1 || bitmap.height < 1) return null
            val scale = min(1f, SIDE.toFloat() / max(bitmap.width, bitmap.height))
            val sized = Bitmap.createScaledBitmap(bitmap, max(1, (bitmap.width * scale).roundToInt()), max(1, (bitmap.height * scale).roundToInt()), true)
            return PreviewSample(if (sized === bitmap || sized.config != Bitmap.Config.ARGB_8888) sized.copy(Bitmap.Config.ARGB_8888, false) else sized)
        }
    }

    fun film(index: Int): Bitmap? {
        if (index < 0) return source
        if (FilmLuts.data(index) == null) return null
        return FilmLuts.apply(source, index, 1f)
    }

    fun look(look: Look): Bitmap {
        val out = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        val n = SIDE.toFloat()
        Looks.draw(Canvas(out), look, n, n, 1.37f) { c ->
            val s = max(n / source.width, n / source.height)
            val w = source.width * s; val h = source.height * s
            c.drawBitmap(source, null, RectF((n-w)/2, (n-h)/2, (n+w)/2, (n+h)/2), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        // Looks.draw usa a trilha de software do próprio motor no cartão.
        Looks.softwareGlow(out, look)
        return out
    }

    private var faceReady = false
    private var face: BeautyEngine.Face? = null
    private var skin: ((Float, Float) -> Float)? = null

    /** As opções sem rosto recebem aviso explícito, nunca a mesma foto como efeito falso. */
    @Synchronized fun beauty(mesh: FaceMesh, options: BeautyOptions): Bitmap? {
        if (!options.enabled) return source
        synchronized(mesh) {
            if (!faceReady) {
                face = mesh.detect(source, 0)
                skin = face?.let { mesh.faceSkin(source, 0) }
                faceReady = true
            }
            val found = face ?: return null
            val out = source.copy(Bitmap.Config.ARGB_8888, true)
            try { BeautyEngine.apply(out, found, mesh.tris, options, skin) }
            catch (e: Exception) { out.recycle(); throw e }
            return out
        }
    }

    /** Usa a implementação real da cena; não modifica a cena aberta no editor. */
    @Synchronized fun scene(sourceScene: Scene3D?): Scene3D {
        val cached = sceneCache
        if (cached != null && sceneOriginal === sourceScene) return cached
        val small = Scene3D(source, sourceScene?.let { sc -> { x: Float, y: Float -> sc.maskAt(x, y) } })
        sceneOriginal = sourceScene
        sceneCache = small
        return small
    }
    private var sceneOriginal: Scene3D? = null
    private var sceneCache: Scene3D? = null

    fun studio(time: Float = 1.37f, configure: StudioRenderer.() -> Unit): Bitmap {
        val renderer = StudioRenderer().apply { flat = source; configure() }
        return Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888).also {
            renderer.draw(Canvas(it), SIDE.toFloat(), SIDE.toFloat(), time)
        }
    }
}
