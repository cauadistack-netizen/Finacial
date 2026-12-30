package com.aurora.cam.camera

/**
 * Une início de exposição e quadro, que podem chegar em threads e ordens diferentes.
 * Timestamps pertencem à captura atual; um quadro atrasado de outra foto nunca é aceito.
 */
internal class BurstFrameMatcher<T>(
    private val timestampOf: (T) -> Long,
    private val onMatch: (T) -> Unit,
    private val maxEarly: Int = 2,
) {
    private val expectedTimestamps = HashSet<Long>()
    private val earlyFrames = LinkedHashMap<Long, T>()
    private var closed = false

    @Synchronized fun expect(timestamp: Long) {
        if (closed) return
        val early = earlyFrames.remove(timestamp)
        if (early == null) expectedTimestamps.add(timestamp) else onMatch(early)
    }

    @Synchronized fun offer(frame: T) {
        if (closed) return
        val timestamp = timestampOf(frame)
        if (expectedTimestamps.remove(timestamp)) onMatch(frame)
        else {
            // No máximo dois quadros aguardando o callback; memória continua limitada.
            if (earlyFrames.size >= maxEarly) earlyFrames.remove(earlyFrames.keys.first())
            earlyFrames[timestamp] = frame
        }
    }

    @Synchronized fun close() {
        closed = true
        earlyFrames.clear()
        expectedTimestamps.clear()
    }
}
