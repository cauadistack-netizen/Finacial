package com.aurora.cam.beauty

import org.junit.Assert.assertTrue
import org.junit.Test

class LabRoundTripTest {
    @Test
    fun labRoundTrip() {
        val px = intArrayOf(0xFF8A5A40.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF336699.toInt(), 0xFFC08060.toInt())
        val L = FloatArray(px.size); val A = FloatArray(px.size); val B = FloatArray(px.size)
        BeautyEngine.toLab(px, L, A, B)
        val out = IntArray(px.size)
        BeautyEngine.fromLab(L, A, B, out)
        for (i in px.indices) {
            println("%08X -> L=%.1f a=%.1f b=%.1f -> %08X".format(px[i], L[i], A[i], B[i], out[i]))
            for (sh in intArrayOf(0, 8, 16)) assertTrue(kotlin.math.abs(((px[i] shr sh) and 255) - ((out[i] shr sh) and 255)) <= 1)
        }
    }
}
