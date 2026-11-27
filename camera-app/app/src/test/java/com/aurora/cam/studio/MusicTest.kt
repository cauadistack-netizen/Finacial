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

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class LiveBeatTest {
    /** Graves de uma música a 124 BPM lidos 20x/s (como o Visualizer), com ruído: acha o BPM e a fase. */
    @org.junit.Test
    fun batidaAoVivo() {
        val tr = com.aurora.cam.music.BeatTracker(20f)
        val rnd = java.util.Random(3)
        val per = 60.0 / 124.0
        var t = 0.0
        while (t < 12.0) {
            val f = (t / per) - Math.floor(t / per)
            val kick = Math.exp(-f * 9.0)
            tr.push((0.05 + kick + 0.15 * rnd.nextDouble()).toFloat(), t)
            t += 0.05 + rnd.nextGaussian() * 0.004
        }
        val bt = tr.beatTime()!!
        val phaseErr = ((bt / per) - Math.round(bt / per)) * per
        println("ao vivo: ${"%.1f".format(tr.bpm)} BPM (real 124), fase ${"%.0f".format(phaseErr * 1000)} ms, pulso na batida ${"%.2f".format(tr.pulse(Math.round(t / per) * per))} / no meio ${"%.2f".format(tr.pulse((Math.round(t / per) + 0.5) * per))}")
        org.junit.Assert.assertTrue(kotlin.math.abs(tr.bpm - 124f) < 3f)
        org.junit.Assert.assertTrue(kotlin.math.abs(phaseErr) < 0.06)
    }
}
