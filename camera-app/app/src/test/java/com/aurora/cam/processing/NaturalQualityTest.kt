package com.aurora.cam.processing

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Synthetic regressions independent of private photos or captured hardware. */
class NaturalQualityTest {
    private val W = 256
    private val H = 192
    private val cw = W / 2
    private val ch = H / 2

    @Test fun oppositeDetailWithSameAverageCannotGhost() {
        fun frame(swapped: Boolean): YuvFrame {
            val y = ByteArray(W * H) { i ->
                val x = i % W; val yy = i / W
                if (x in 64 until 192 && yy in 48 until 144) {
                    val light = (((x + yy) and 1) == 0) xor swapped
                    (if (light) 205 else 45).toByte()
                } else 120.toByte()
            }
            return YuvFrame(W, H, y, ByteArray(cw*ch){128.toByte()}, ByteArray(cw*ch){128.toByte()}, 0L)
        }
        val ref = frame(false)
        val m = Merger(ref, 1f)
        repeat(7) { m.add(frame(true), uniformAlignment(W, H, 0, 0)) }
        val out = m.result()
        var err = 0f; var n = 0
        for (yy in 64 until 128) for (x in 80 until 176) {
            val j = yy * W + x
            err += abs(out.y[j] * 255f - (ref.y[j].toInt() and 255)); n++
        }
        println("equal-mean texture deghost MAE = ${err / n}")
        assertTrue(err / n < 3f)
    }

    @Test fun coloredSubjectWithSameLumaDoesNotGhost() {
        fun frame(swapped:Boolean): YuvFrame {
            val y = ByteArray(W*H){115.toByte()}
            val u = ByteArray(cw*ch){ i -> if(i % cw in 32 until 96 && i/cw in 24 until 72) (if(swapped) 190 else 100).toByte() else 128.toByte() }
            val v = ByteArray(cw*ch){ i -> if(i % cw in 32 until 96 && i/cw in 24 until 72) (if(swapped) 85 else 175).toByte() else 128.toByte() }
            return YuvFrame(W,H,y,u,v,0L)
        }
        val ref = frame(false); val m=Merger(ref,1f)
        repeat(7){m.add(frame(true),uniformAlignment(W,H,0,0))}
        val out=m.result()
        val i = 46*cw+64
        val u=out.u[i]*255f+128f; val v=out.v[i]*255f+128f
        println("same-Y chroma after moving color: U=$u V=$v")
        assertEquals(100f,u,1f); assertEquals(175f,v,1f)
    }
    private fun render(y:FloatArray,u:FloatArray=FloatArray(cw*ch),v:FloatArray=FloatArray(cw*ch),p:FinishParams): IntArray {
        val out=IntArray(W*H)
        Finisher.render(MergedImage(W,H,y,u,v,8,0f),p) { row,n,px -> System.arraycopy(px,0,out,row*W,n*W) }
        return out
    }
    private fun red(x:Int)=(x shr 16) and 255
    private fun green(x:Int)=(x shr 8) and 255
    private fun blue(x:Int)=x and 255

    @Test fun contrastEdgesAvoidGlowAndKeepHighlights() {
        val y=FloatArray(W*H){ i-> if(i%W < W/2) .16f else .86f }
        val out=render(y,p=FinishParams(exposureGain=1.7f,shadowLift=.45f,maxAutoGain=1f,sharpen=.65f))
        val row = H/2*W
        val left=red(out[row+30]);val lr=red(out[row+W/2-2])
        val right=red(out[row+W-20]);val rl=red(out[row+W/2+1])
        println("step edge: shadow away=$left near=$lr, highlight away=$right near=$rl")
        assertTrue(abs(left-lr)<=8)
        assertTrue(abs(right-rl)<=6)
        assertTrue(left > 35 && right > left+80)
    }
    @Test fun highlightRampKeepsGradientsAndIsMonotone() {
        val y=FloatArray(W*H){ i -> .55f+.45f*(i%W)/(W-1f) }
        val p=FinishParams(exposureGain=2f,shadowLift=.35f,maxAutoGain=1f,sharpen=.6f,contrast=1.1f)
        val out=render(y,p=p)
        val r=(0 until W).map { red(out[H/2*W+it]) }
        assertTrue(r.windowed(2).all { it[1] >= it[0]-1 })
        assertTrue("highlights have only ${r.distinct().size} levels",r.distinct().size > 35)
        println("highlight ramp: ${r.distinct().size} levels, ${r.first()}..${r.last()}")
    }
    @Test fun colorEdgesKeepSkinAndNeonSeparated() {
        val y=FloatArray(W*H){.45f}
        val u=FloatArray(cw*ch){i -> if(i%cw < cw/2) -.11f else .27f}
        val v=FloatArray(cw*ch){i -> if(i%cw < cw/2) .18f else -.22f}
        val out=render(y,u,v,FinishParams(exposureGain=1.25f,shadowLift=.2f,sharpen=.3f,chromaDenoise=2,saturation=1.2f))
        val row=H/2*W
        val a=out[row+20];val ae=out[row+W/2-2]
        val b=out[row+W-20];val be=out[row+W/2+1]
        fun delta(x:Int,y:Int)=max(abs(red(x)-red(y)),max(abs(green(x)-green(y)),abs(blue(x)-blue(y))))
        println("equal-luma color edge left delta=${delta(a,ae)}, right delta=${delta(b,be)}")
        assertTrue(delta(a,ae)<8); assertTrue(delta(b,be)<8)
        assertTrue(red(a)>green(a)&&green(a)>blue(a)); assertTrue(blue(b)>red(b))
    }
}
