package com.aurora.cam.ui

import kotlin.math.abs

/** Gestos so na previa; nao captura pincas nem movimentacoes diagonais ambiguas. */
internal enum class CameraSwipe { UP, DOWN, LEFT, RIGHT, TAP, HOLD, NONE }
internal fun classifyCameraSwipe(dx: Float, dy: Float, elapsed: Long, multi: Boolean, slop: Float, threshold: Float): CameraSwipe {
    if (multi || !dx.isFinite() || !dy.isFinite()) return CameraSwipe.NONE
    val x = abs(dx); val y = abs(dy)
    if (x >= threshold && x >= y * 1.35f) return if (dx > 0) CameraSwipe.RIGHT else CameraSwipe.LEFT
    if (y >= threshold && y >= x * 1.35f) return if (dy > 0) CameraSwipe.DOWN else CameraSwipe.UP
    if (x <= slop && y <= slop) return if (elapsed >= 500) CameraSwipe.HOLD else if (elapsed < 300) CameraSwipe.TAP else CameraSwipe.NONE
    return CameraSwipe.NONE
}
