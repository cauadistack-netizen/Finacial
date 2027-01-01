package com.aurora.cam.processing

import org.junit.Assert.*
import org.junit.Test

class SingleFrameTest {
    @Test fun keepsOneOriginalCandidateAndFirstTie() {
        val s = BestFrame<Int> { it.toLong() }
        assertNull(s.best)
        listOf(4, 12, 8, 12, 1).forEach { s.offer(it) }
        assertEquals(12, s.best)
        val refs = BestFrame<Pair<Int, String>> { it.first.toLong() }
        refs.offer(10 to "first")
        refs.offer(10 to "second")
        assertEquals("first", refs.best?.second)
    }
    @Test fun samplesAreNeverAveraged() {
        val a = YuvFrame(4, 4, ByteArray(16) { 11 }, ByteArray(4) { 20 }, ByteArray(4) { 35 }, 1)
        val b = YuvFrame(4, 4, ByteArray(16) { (210 + it).toByte() }, ByteArray(4) { 100.toByte() }, ByteArray(4) { 240.toByte() }, 2)
        val selector = BestFrame<YuvFrame> { it.timestampNs }
        selector.offer(a); selector.offer(b)
        val image = singleFrameImage(selector.best!!)
        assertEquals(1, image.frames)
        for (i in b.y.indices) assertEquals((b.y[i].toInt() and 255) / 255f, image.y[i], 1e-6f)
        for (i in b.u.indices) {
            assertEquals((b.u[i].toInt() and 255) / 255f - 128f / 255f, image.u[i], 1e-6f)
            assertEquals((b.v[i].toInt() and 255) / 255f - 128f / 255f, image.v[i], 1e-6f)
        }
    }
    @Test fun metadataUsesSelectedTimestamp() {
        val meta = CaptureMeta(1, 100, 1L, 1f, 1f, "Foto", mapOf(8L to FrameExposure(400, 5L)))
        assertEquals(400, meta.forTimestamp(8L).iso)
        assertEquals(5L, meta.forTimestamp(8L).exposureNs)
        assertEquals(100, meta.forTimestamp(9L).iso)
        assertEquals(1L, meta.forTimestamp(9L).exposureNs)
        assertTrue(meta.forTimestamp(8L).frameExposures.isEmpty())
    }
}
