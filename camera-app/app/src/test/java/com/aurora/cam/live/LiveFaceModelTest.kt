package com.aurora.cam.live

import com.aurora.cam.beauty.BeautyEngine
import com.aurora.cam.beauty.BeautyOptions
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Gera as máscaras/medidas do preview ao vivo para as fotos de teste (emuladas depois em Python). */
class LiveFaceModelTest {
    @Test
    fun dump() {
        val dir = File(System.getProperty("aurora.live") ?: "")
        assumeTrue(dir.isDirectory)
        val tris = File(dir, "tris.txt").readText().trim().split(" ").map { it.toInt() }.toIntArray()
        for (f in dir.listFiles { x -> x.name.endsWith(".ana.bin") }!!) {
            val base = f.name.removeSuffix(".ana.bin")
            val bb = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            val w = bb.int; val h = bb.int
            val px = IntArray(w * h) { bb.int }
            val lm = File(dir, "$base.lm.txt").readText().trim().split(" ").map { it.toFloat() }
            val n = lm.size / 3
            val x = FloatArray(n) { lm[it * 3] * w }; val y = FloatArray(n) { lm[it * 3 + 1] * h }; val z = FloatArray(n) { lm[it * 3 + 2] * w }
            val L = FloatArray(px.size); val A = FloatArray(px.size); val B = FloatArray(px.size)
            BeautyEngine.toLab(px, L, A, B)
            for ((name, opt) in BeautyOptions.PRESETS) {
                val r = LiveFaceModel.compute(x, y, z, w, h, L, A, B, opt, tris) ?: error("sem resultado")
                val u = r.u
                val out = ByteBuffer.allocate(4 * (r.vbo.size + 32)).order(ByteOrder.LITTLE_ENDIAN)
                for (v in r.vbo) out.putFloat(v)
                for (v in floatArrayOf(u.mL, u.sL, u.muA, u.muB, u.sat, u.lipL, u.lipA, u.lipB, if (u.lightOn) 1f else 0f, u.la,
                        u.lb[0], u.lb[1], u.lb[2], u.lam, u.meanRatio, u.p85, u.p99, r.fw, u.lidL)) out.putFloat(v)
                File(dir, "$base.$name.live.bin").writeBytes(out.array().copyOf(out.position()))
                if (name == "Pele") println("$base fw=${r.fw} mL=${u.mL} sL=${u.sL} sat=${u.sat} luz=${u.lightOn} lam=${u.lam} lip=(${u.lipL},${u.lipA},${u.lipB})")
            }
        }
    }
}
