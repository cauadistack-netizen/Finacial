package com.aurora.cam.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class BurstFrameMatcherTest {
    @Test fun acceptsBothArrivalOrdersButNotPreviousCapture() {
        val received = mutableListOf<Long>()
        val matcher = BurstFrameMatcher<Long>({ it }, { received += it })
        matcher.offer(8L)  // quadro atrasado da foto anterior, sem callback da captura atual
        matcher.expect(20L)
        matcher.offer(20L)
        matcher.offer(30L)
        matcher.expect(30L) // ImageReader chegou antes do callback
        assertEquals(listOf(20L, 30L), received)
        matcher.close()
        matcher.expect(40L)
        matcher.offer(40L)
        assertEquals(listOf(20L, 30L), received)
    }

    @Test fun oldUnmatchedFramesAreEvictedToBoundMemory() {
        val received = mutableListOf<Long>()
        val matcher = BurstFrameMatcher<Long>({ it }, { received += it })
        matcher.offer(1L); matcher.offer(2L); matcher.offer(3L)
        matcher.expect(1L)
        matcher.expect(2L)
        matcher.expect(3L)
        assertEquals(listOf(2L, 3L), received)
    }
}
