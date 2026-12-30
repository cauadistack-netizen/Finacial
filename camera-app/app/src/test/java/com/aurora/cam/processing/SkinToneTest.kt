package com.aurora.cam.processing

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class SkinToneTest {
    private val w = 160
    private val h = 120
    private val cw = w / 2
    private val ch = h / 2
    private fun person(x: Int, y: Int): Int {
        if (y !in 30 until 90) return -1
        return when (x) {
            in 16 until 44 -> 0
            in 66 until 94 -> 1
            in 116 until 144 -> 2
            else -> -1
        }
    }
    private fun mask(x: Float, y: Float) = if (person((x * w).toInt(), (y * h).toInt()) >= 0) 1f else 0f

    // Three illustrative reflectances, NOT classes of people or a lookup palette.
    private val ys = floatArrayOf(.19f, .42f, .70f)
    private val us = floatArrayOf(-.043f, .015f, -.09f)
    private val vs = floatArrayOf(.064f, .085f, .042f)
    private fun sample(castU: Float = 0f, castV: Float = 0f, mixed: Boolean = false, neon: Boolean = false, flatWall: Boolean = false): SkinTone.Sample {
        val y = FloatArray(w*h) { i -> val p = person(i%w, i/w)
            if (p >= 0) ys[p] else if (flatWall) .48f else when (i / w) { in 0 until 40 -> .27f; in 40 until 80 -> .50f; else -> .70f } }
        val u = FloatArray(w*h) { i ->
            val p = person(i%w, i/w)
            (if (p >= 0) us[p] else 0f) + y[i] * if (neon) .42f else if (mixed && i % w >= w / 2) -castU else castU
        }
        val v = FloatArray(w*h) { i ->
            val p = person(i%w, i/w)
            (if (p >= 0) vs[p] else 0f) + y[i] * if (neon) -.40f else if (mixed && i % w >= w / 2) -castV else castV
        }
        return SkinTone.Sample(w,h,y,u,v)
    }
    private fun image(s: SkinTone.Sample): MergedImage {
        val u = FloatArray(cw*ch) { i -> s.u[(i/cw*2)*w + (i%cw)*2] }
        val v = FloatArray(cw*ch) { i -> s.v[(i/cw*2)*w + (i%cw)*2] }
        return MergedImage(w,h,s.y.copyOf(),u,v,8,0f)
    }
    private fun render(s: SkinTone.Sample, p: FinishParams): IntArray {
        val pix = IntArray(w*h)
        Finisher.render(image(s),p) { y,_,rgb -> System.arraycopy(rgb,0,pix,y*w,rgb.size) }
        return pix
    }
    private fun rgb(p: Int): FloatArray = floatArrayOf(((p shr 16) and 255)/255f, ((p shr 8) and 255)/255f, (p and 255)/255f)
    private fun luma(c: FloatArray) = c[0]*.299f+c[1]*.587f+c[2]*.114f
    private fun uv(c: FloatArray) = floatArrayOf(-.168736f*c[0]-.331264f*c[1]+.5f*c[2], .5f*c[0]-.418688f*c[1]-.081312f*c[2])

    @Test fun threePeopleKeepIndependentBrightnessAndChromaticity() {
        val s = sample()
        val map = SkinTone.analyze(s, ::mask, true)!!
        assertFalse(map.hasResidualBalance)
        val p = FinishParams(exposureGain=1f, shadowLift=0f, minKey=0f, maxAutoGain=1f, sharpen=0f, chromaDenoise=0, saturation=1f, contrast=1f)
        val baseline = render(s,p)
        val modern = render(s,p.copy(shadowLift=.6f,maxLocalGain=4f,saturation=1.35f,
            naturalSkin=true,skinMap=map,face=floatArrayOf(.19f,.5f,.2f,.4f)))
        val actual = ArrayList<Float>()
        for (x in listOf(30,80,130)) {
            val i = 60*w+x
            assertTrue(map.at((x+.5f)/w,60.5f/h) > .99f)
            val a = rgb(baseline[i]); val b = rgb(modern[i])
            val aa = uv(a); val bb = uv(b)
            actual += luma(b)
            assertEquals(luma(a),luma(b),.012f)
            assertEquals(aa[0],bb[0],.012f); assertEquals(aa[1],bb[1],.012f)
        }
        println("independent captured tones (output luma order): $actual")
        assertTrue(actual[1]-actual[0]>.19f && actual[2]-actual[1]>.24f)
    }
    @Test fun neutralEnvironmentalEvidenceAllowsBoundedResidualCorrection() {
        val s=sample(-.05f,.04f)
        val map=SkinTone.analyze(s,::mask,true)!!
        assertTrue(map.hasResidualBalance)
        assertEquals(-.020f,map.neutralU,.001f)
        assertEquals(.016f,map.neutralV,.001f)
        for (p in 0..2) {
            val cy=ys[p]
            val correctedU=map.correctedU(cy,us[p]-.05f*cy)
            val correctedV=map.correctedV(cy,vs[p]+.04f*cy)
            assertTrue(abs(correctedU-us[p]) < .05f*cy)
            assertTrue(abs(correctedV-vs[p]) < .04f*cy)
            assertTrue(abs(correctedU)+abs(correctedV)>.04f)
        }
        println("bounded ambient residual compensation: U=${map.neutralU}, V=${map.neutralV}")
    }
    @Test fun mixedLightsAndNeonAreNotNeutralized() {
        for (s in listOf(sample(-.06f,.055f,mixed=true),sample(neon=true))) {
            val map=SkinTone.analyze(s,::mask,true)!!
            assertFalse(map.hasResidualBalance)
            val p=FinishParams(minKey=0f,maxAutoGain=1f,shadowLift=.3f,sharpen=0f,chromaDenoise=0,naturalSkin=true,skinMap=map)
            assertArrayEquals(render(s,p),render(s,p.copy(skinResidualBalance=true)))
        }
        val manual=SkinTone.analyze(sample(-.05f,.04f),::mask,false)!!
        assertFalse(manual.hasResidualBalance)
    }
    @Test fun noSkinOrBiasedWallDoNotInferWhiteBalance() {
        assertNull(SkinTone.analyze(sample(-.05f,.04f),{_,_->0f},true))
        assertNull(SkinTone.analyze(sample(-.05f,.04f),{_,_->Float.NaN},true))
        assertFalse(SkinTone.analyze(sample(-.05f,.04f,flatWall=true),::mask,true)!!.hasResidualBalance)
    }
    @Test fun featureOffAndNoFaceLeaveExistingPipelineIntact() {
        val s=sample()
        val p=FinishParams()
        val map=SkinTone.analyze(s,::mask,true)!!
        assertArrayEquals(render(s,p),render(s,p.copy(skinMap=map,skinResidualBalance=true)))
        assertArrayEquals(render(s,p),render(s,p.copy(naturalSkin=true))) // no mask; no legacy face
        // With opt-in but uncertain segmentation, never use legacy single-face target.
        assertArrayEquals(render(s,p),render(s,p.copy(naturalSkin=true,face=floatArrayOf(.2f,.5f,.2f,.35f))))
    }
    @Test fun segmentationThumbnailDoesNotAlterSourceYuv() {
        val s=sample()
        val im=image(s)
        val before=im.y.copyOf()
        val sm=SkinTone.sample(im,96)
        assertEquals(96,sm.w);assertEquals(72,sm.h)
        val pix=sm.segmentationPixels(2f)
        assertEquals(96*72,pix.size)
        assertTrue(pix.all{ (it ushr 24)==255 })
        assertArrayEquals(before,im.y,0f)
    }
}
