package com.aurora.cam.studio

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

class MusicTest {
    /** Batida sintética (bumbo + chimbal no contratempo + baixo + ruído) a vários BPM. */
    @Test fun detectaBpm() {
        val sr = 11025; val rnd = Random(1)
        for (bpm in listOf(95f, 110f, 128f, 130f, 140f, 150f)) {
            val secs = 20; val pcm = FloatArray(sr * secs)
            val B = 60f / bpm; val phase = 0.137f
            for (i in pcm.indices) {
                val t = i / sr.toFloat()
                val tb = ((t - phase) % B + B) % B
                val kick = exp(-tb * 30f) * sin(2 * PI.toFloat() * 60f * tb) * 0.9f
                val th = ((t - phase - B / 2) % B + B) % B
                val hat = exp(-th * 80f) * (rnd.nextFloat() - 0.5f) * 0.5f
                pcm[i] = kick + hat + 0.15f * sin(2 * PI.toFloat() * 110f * t) + (rnd.nextFloat() - 0.5f) * 0.08f
            }
            val m = Music.detectBpm(pcm, sr)!!
            val ph = ((m.phase - phase) % B + B) % B
            println("BPM real $bpm -> detectado ${m.bpm}, erro de fase ${"%.0f".format(minOf(ph, B - ph) * 1000)} ms")
            assertTrue("bpm $bpm vs ${m.bpm}", abs(m.bpm - bpm) < 1.5f)
            assertTrue("fase", minOf(ph, B - ph) < 0.03f)
        }
    }

    @Test fun toqueNoRitmo() {
        val t = Music.Tapper(); var r: Float? = null
        for (i in 0 until 8) r = t.tap((i * 468.75).toLong() + if (i % 2 == 0) 6 else -5)
        println("toque: $r")
        assertTrue(abs(r!! - 128f) < 2f)
    }
}
