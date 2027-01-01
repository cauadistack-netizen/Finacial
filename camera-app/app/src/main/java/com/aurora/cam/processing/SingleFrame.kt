package com.aurora.cam.processing

/** Mantem apenas o candidato mais nitido; empate preserva o primeiro e nao agrega pixels. */
internal class BestFrame<T>(private val score: (T) -> Long) {
    var best: T? = null
        private set
    private var bestScore = Long.MIN_VALUE
    fun offer(value: T) {
        val s = score(value)
        if (best == null || s > bestScore) { best = value; bestScore = s }
    }
}

/** Conversao exata de um unico YUV; nenhum alinhamento, peso ou acumulador temporal. */
internal fun singleFrameImage(frame: YuvFrame): MergedImage {
    fun channel(bytes: ByteArray, offset: Float = 0f) =
        FloatArray(bytes.size) { (bytes[it].toInt() and 255) / 255f - offset }
    return MergedImage(frame.width, frame.height, channel(frame.y), channel(frame.u, 128f / 255f),
        channel(frame.v, 128f / 255f), 1, 0f)
}
