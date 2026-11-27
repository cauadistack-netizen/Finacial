package com.aurora.cam.studio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Partes do corpo com a IA rodada fora (Python, mesmos modelos) e a lógica do app aqui. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PartsTest {
    companion object {
        /** Lê a categoria/pose/mãos salvas e monta a análise no tamanho do app (lado maior 768). */
        fun analysis(dir: File, id: String, photo: Bitmap): Parts.Analysis? {
            val pd = File(dir, "../../parts"); val cf = File(pd, "$id.cat.png")
            if (!cf.exists()) return null
            val full = BitmapFactory.decodeFile(cf.absolutePath)
            val w = 576; val h = 768
            val catB = Bitmap.createScaledBitmap(full, w, h, false)
            val px = IntArray(w * h); catB.getPixels(px, 0, w, 0, 0, w, h)
            val cat = ByteArray(w * h) { (px[it] and 255).toByte() }
            val pose = File(pd, "$id.pose.txt").readLines().filter { it.isNotBlank() }.flatMap { it.trim().split(" ").map(String::toFloat) }.toFloatArray().takeIf { it.isNotEmpty() }
            val hands = File(pd, "$id.hands.txt").readLines().filter { it.isNotBlank() }.map { l -> l.trim().split(" ").map(String::toFloat).toFloatArray() }
            val zf = File(pd, "$id.handsz.txt")
            val hz = if (zf.exists()) zf.readLines().filter { it.isNotBlank() }.map { l -> l.trim().split(" ").map(String::toFloat).toFloatArray() } else emptyList()
            return Parts.Analysis(w, h, cat, pose, hands, Parts.lumaOf(Bitmap.createScaledBitmap(photo, w, h, true)), hz)
        }
    }

    private val COLORS = mapOf(Parts.Kind.HANDS to Color.rgb(255, 60, 160), Parts.Kind.ARMS to Color.rgb(255, 170, 0), Parts.Kind.NECK to Color.rgb(0, 200, 255),
        Parts.Kind.FACE to Color.rgb(120, 255, 120), Parts.Kind.HAIR to Color.rgb(160, 90, 255), Parts.Kind.CLOTHES to Color.rgb(255, 255, 80), Parts.Kind.ACCESSORIES to Color.rgb(255, 90, 60))

    @Test
    fun partesEMolduras() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory && File(dir, "../../parts").isDirectory)
        Stickers3D.init(RuntimeEnvironment.getApplication())
        val sheet = ArrayList<Bitmap>()
        for (id in listOf("b552abcb", "13aeeaa8", "f0f65866")) {
            val photo = Bitmap.createScaledBitmap(BitmapFactory.decodeFile(File(dir, "$id.in.png").absolutePath), 810, 1080, true)
            val a = analysis(dir, id, photo) ?: continue
            val t0 = System.currentTimeMillis()
            val parts = Parts.split(a)
            println("$id: partes ${parts.keys.map { it.name }} em ${System.currentTimeMillis() - t0} ms; mãos IA=${a.hands.size}")
            assertTrue("$id achou as mãos", Parts.Kind.HANDS in parts)
            // 1) mapa de partes colorido por cima da foto
            val vis = photo.copy(Bitmap.Config.ARGB_8888, true); val c = Canvas(vis)
            for ((k, m) in parts) { val col = COLORS[k] ?: continue
                val mb = Parts.maskBitmap(m, a.w, a.h)
                c.drawBitmap(Parts.cutout(Bitmap.createBitmap(a.w, a.h, Bitmap.Config.ARGB_8888).apply { eraseColor(col) }, mb), null, android.graphics.Rect(0, 0, 810, 1080), android.graphics.Paint().apply { alpha = 150; isFilterBitmap = true })
            }
            sheet += vis
            // 2) a mão saindo da moldura + filme no resto (mas o rosto sem filtro nenhum)
            val film = Adjust(contrast = 15, warmth = -25, saturation = -40, fade = 25).apply(photo)
            val hm = Parts.maskBitmap(parts[Parts.Kind.HANDS]!!, a.w, a.h)
            val r = StudioRenderer().apply {
                flat = film; look = Looks.ALL.first { it.name.contains("VHS") }; lookStrength = 0.6f
                popBox = Parts.bounds(parts[Parts.Kind.HANDS]!!, a.w, a.h)
                val card = cardRect(1f, 1f)
                popCut = Parts.cutout(film, Parts.maskBitmap(Parts.connectOutside(parts[Parts.Kind.HANDS]!!, parts[Parts.Kind.PERSON], a.w, a.h, card, usedSide), a.w, a.h))
                stickers += Placed(Stickers3D.text(Stickers3D.TextSpec("out of frame", 2, 2, Color.rgb(255, 79, 184))), 0.4f, 0.93f, size = 0.6f, mode = Placed.Mode.FRONT)
            }
            for (t in listOf(0.2f, 2.0f)) {
                val b = Bitmap.createBitmap(810, 1080, Bitmap.Config.ARGB_8888)
                r.draw(Canvas(b), 810f, 1080f, t); sheet += b
            }
        }
        val out = Bitmap.createBitmap(810 * 3, 1080 * 3, Bitmap.Config.ARGB_8888)
        val oc = Canvas(out)
        sheet.forEachIndexed { i, b -> oc.drawBitmap(b, (i % 3) * 810f, (i / 3) * 1080f, null) }
        File(dir, "parts_sheet.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun saiDoQuadroNo3D() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory && File(dir, "../../parts").isDirectory)
        val id = "f0f65866"
        val photo = Bitmap.createScaledBitmap(BitmapFactory.decodeFile(File(dir, "$id.in.png").absolutePath), 810, 1080, true)
        val a = analysis(dir, id, photo)!!
        val parts = Parts.split(a)
        val pm = parts[Parts.Kind.PERSON]!!
        val r = StudioRenderer().apply {
            flat = photo; use3D = true; motion = Scene3D.Motion.ORBIT; amount = 1.2f; period = 4f; blockingSafe = true
            scene = Scene3D(photo, { x, y -> pm[(y * a.h).toInt().coerceIn(0, a.h - 1) * a.w + (x * a.w).toInt().coerceIn(0, a.w - 1)] })
            popBox = Parts.bounds(parts[Parts.Kind.HANDS]!!, a.w, a.h)
            popCut = Matte.cut(photo, Parts.connectOutside(parts[Parts.Kind.HANDS]!!, pm, a.w, a.h, cardRect(1f, 1f), usedSide), a.w, a.h)
        }
        val out = Bitmap.createBitmap(810 * 3, 1080, Bitmap.Config.ARGB_8888); val c = Canvas(out)
        for ((k, t) in listOf(0.3f, 1.3f, 2.6f).withIndex()) { c.save(); c.translate(k * 810f, 0f); c.clipRect(0f, 0f, 810f, 1080f); r.draw(c, 810f, 1080f, t); c.restore() }
        File(dir, "pop3d.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun textoEntreOsDedos() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory && File(dir, "../../parts").isDirectory)
        Stickers3D.init(RuntimeEnvironment.getApplication())
        val id = "b552abcb"
        val photo = Bitmap.createScaledBitmap(BitmapFactory.decodeFile(File(dir, "$id.in.png").absolutePath), 810, 1080, true)
        val a = analysis(dir, id, photo)!!
        val parts = Parts.split(a)
        println("dedos: ${parts.keys.filter { it.ordinal >= Parts.Kind.THUMB.ordinal }}")
        assertTrue(Parts.Kind.MIDDLE in parts && Parts.Kind.THUMB in parts)
        // mapa dos dedos
        val vis = photo.copy(Bitmap.Config.ARGB_8888, true); val vc = Canvas(vis)
        val cols = mapOf(Parts.Kind.THUMB to Color.RED, Parts.Kind.INDEX to Color.rgb(255, 160, 0), Parts.Kind.MIDDLE to Color.YELLOW, Parts.Kind.RING to Color.GREEN, Parts.Kind.PINKY to Color.CYAN, Parts.Kind.PALM to Color.MAGENTA)
        for ((k, col) in cols) parts[k]?.let { m -> vc.drawBitmap(Parts.cutout(Bitmap.createBitmap(a.w, a.h, Bitmap.Config.ARGB_8888).apply { eraseColor(col) }, Parts.maskBitmap(m, a.w, a.h)), null, android.graphics.Rect(0, 0, 810, 1080), Paint().apply { alpha = 170; isFilterBitmap = true }) }
        // texto passando atrás do indicador e do médio
        val st = Placed(Stickers3D.text(Stickers3D.TextSpec("THE NEW ERA", 2, 4, Color.WHITE)), 0.78f, 0.24f, size = 0.55f, rot = -12f, mode = Placed.Mode.FRONT)
        st.behind += listOf("INDEX", "MIDDLE", "RING", "PINKY")
        val r = StudioRenderer().apply { flat = photo; stickers += st }
        r.occluders[st.behindKey] = Matte.cut(photo, Parts.union(st.behind.mapNotNull { parts[Parts.Kind.valueOf(it)] })!!, a.w, a.h)
        val out = Bitmap.createBitmap(1620, 1080, Bitmap.Config.ARGB_8888); val c = Canvas(out)
        c.drawBitmap(vis, 0f, 0f, null)
        c.save(); c.translate(810f, 0f); r.draw(c, 810f, 1080f, 0.5f); c.restore()
        File(dir, "dedos.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Pinta o buraco de magenta e mede quanto dele aparece em todos os movimentos 3D (com e sem "sem buracos"). */
    @Test
    fun parallaxSemBuracos() {
        val dir = File(System.getProperty("aurora.beauty") ?: "")
        assumeTrue(dir.isDirectory && File(dir, "../../parts").isDirectory)
        val id = "13aeeaa8"
        val photo = Bitmap.createScaledBitmap(BitmapFactory.decodeFile(File(dir, "$id.in.png").absolutePath), 540, 720, true)
        val a = analysis(dir, id, photo)!!
        val pm = Parts.split(a)[Parts.Kind.PERSON]!!
        Scene3D.debugHoleColor = Color.MAGENTA
        val sc = Scene3D(photo, { x, y -> pm[(y * a.h).toInt().coerceIn(0, a.h - 1) * a.w + (x * a.w).toInt().coerceIn(0, a.w - 1)] })
        Scene3D.debugHoleColor = null
        val t0 = System.currentTimeMillis()
        val kept = Scene3D.Motion.entries.map { m -> sc.safe(m, 1.0f)[1] }
        println("3D cálculo sem buracos: ${(System.currentTimeMillis() - t0) / Scene3D.Motion.entries.size} ms por movimento; força mantida: ${kept.map { "%.2f".format(it) }}")
        // o 3D TEM que continuar se mexendo (antes o cálculo zerava o movimento e a foto ficava parada)
        assertTrue(kept.filterIndexed { i, _ -> Scene3D.Motion.entries[i] != Scene3D.Motion.VERTIGO }.all { it >= 0.6f } && kept.count { it >= 0.8f } >= Scene3D.Motion.entries.size / 2)
        val W = 270; val H = 360
        val frames = ArrayList<Bitmap>(); var safeWorst = 0
        for (safe in listOf(false, true)) {
            var worst = 0; var worstM = ""
            for (m in Scene3D.Motion.entries) {
                val r = StudioRenderer().apply { flat = photo; scene = sc; use3D = true; motion = m; amount = 1.5f; period = 4f; noHoles = safe; blockingSafe = true }
                for (k in 0 until 16) {
                    val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888); r.draw(Canvas(b), W.toFloat(), H.toFloat(), k * 0.25f)
                    val px = IntArray(W * H); b.getPixels(px, 0, W, 0, 0, W, H)
                    val n = px.count { val rr = (it shr 16) and 255; val g = (it shr 8) and 255; val bb = it and 255; rr > 200 && bb > 200 && g < 80 }
                    if (n > worst) { worst = n; worstM = m.label }
                    if (m == Scene3D.Motion.VERTIGO && k % 4 == 1) frames += b
                }
            }
            println("3D ${if (safe) "SEM BURACOS" else "antes"}: pior caso ${"%.2f".format(100f * worst / (W * H))}% da tela mostra o buraco ($worstM) — pessoa x${"%.2f".format(sc.personScale)}")
            if (safe) safeWorst = worst
        }
        val out = Bitmap.createBitmap(W * 4, H * 2, Bitmap.Config.ARGB_8888); val c = Canvas(out)
        frames.forEachIndexed { i, b -> c.drawBitmap(b, (i % 4) * W.toFloat(), (i / 4) * H.toFloat(), null) }
        File(dir, "parallax_buracos.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(safeWorst < W * H * 0.008f)
        val f1 = IntArray(W * H); frames[4].getPixels(f1, 0, W, 0, 0, W, H); val f2 = IntArray(W * H); frames[6].getPixels(f2, 0, W, 0, 0, W, H)
        val moved = f1.indices.count { f1[it] != f2[it] }
        println("3D se mexe: ${100 * moved / (W * H)}% dos pixels mudam entre dois quadros")
        assertTrue(moved > W * H / 10)
    }
}
