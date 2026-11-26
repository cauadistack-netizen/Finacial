package com.aurora.cam.processing

import android.media.Image

/**
 * Quadro YUV 4:2:0 em memória contígua.
 * y: w*h bytes; u, v: (w/2)*(h/2) bytes cada.
 */
class YuvFrame(
    val width: Int,
    val height: Int,
    val y: ByteArray,
    val u: ByteArray,
    val v: ByteArray,
    val timestampNs: Long,
) {
    val cw get() = width / 2
    val ch get() = height / 2

    /** Luma reduzida 4x (média de blocos 4x4), usada para alinhamento e nitidez. */
    val lum4: IntArray by lazy { downsample4(y, width, height) }
    val w4 get() = width / 4
    val h4 get() = height / 4

    /** Energia de gradiente — quanto maior, mais nítido (menos tremido). */
    fun sharpness(): Long {
        val l = lum4
        val w = w4
        val h = h4
        var e = 0L
        var yy = 1
        while (yy < h - 1) {
            var x = 1
            val row = yy * w
            while (x < w - 1) {
                val gx = l[row + x + 1] - l[row + x - 1]
                val gy = l[row + w + x] - l[row - w + x]
                e += (gx * gx + gy * gy).toLong()
                x += 2
            }
            yy += 2
        }
        return e
    }

    companion object {
        /** Copia um Image YUV_420_888 (com strides arbitrários) para um YuvFrame contíguo. */
        fun fromImage(image: Image): YuvFrame {
            val w = image.width and 3.inv()   // múltiplo de 4 simplifica o resto do pipeline
            val h = image.height and 3.inv()
            val planes = image.planes
            val y = ByteArray(w * h)
            val cw = w / 2
            val ch = h / 2
            val u = ByteArray(cw * ch)
            val v = ByteArray(cw * ch)

            val yPlane = planes[0]
            val yBuf = yPlane.buffer
            val yRs = yPlane.rowStride
            val yPs = yPlane.pixelStride
            if (yPs == 1) {
                for (r in 0 until h) {
                    yBuf.position(r * yRs)
                    yBuf.get(y, r * w, w)
                }
            } else {
                for (r in 0 until h) for (c in 0 until w) y[r * w + c] = yBuf.get(r * yRs + c * yPs)
            }

            copyChroma(planes[1], u, cw, ch)
            copyChroma(planes[2], v, cw, ch)
            return YuvFrame(w, h, y, u, v, image.timestamp)
        }

        private fun copyChroma(plane: Image.Plane, out: ByteArray, cw: Int, ch: Int) {
            val buf = plane.buffer
            val rs = plane.rowStride
            val ps = plane.pixelStride
            val limit = buf.limit()
            if (ps == 1) {
                for (r in 0 until ch) {
                    buf.position(r * rs)
                    buf.get(out, r * cw, minOf(cw, limit - r * rs))
                }
            } else {
                val row = ByteArray(rs)
                for (r in 0 until ch) {
                    val start = r * rs
                    val len = minOf(rs, limit - start)
                    buf.position(start)
                    buf.get(row, 0, len)
                    var i = 0
                    var c = 0
                    val o = r * cw
                    while (c < cw && i < len) {
                        out[o + c] = row[i]
                        i += ps
                        c++
                    }
                }
            }
        }

        fun downsample4(src: ByteArray, w: Int, h: Int): IntArray {
            val w4 = w / 4
            val h4 = h / 4
            val out = IntArray(w4 * h4)
            for (by in 0 until h4) {
                val o = by * w4
                for (dy in 0 until 4) {
                    val row = (by * 4 + dy) * w
                    var bx = 0
                    var p = row
                    while (bx < w4) {
                        out[o + bx] += (src[p].toInt() and 0xFF) + (src[p + 1].toInt() and 0xFF) +
                            (src[p + 2].toInt() and 0xFF) + (src[p + 3].toInt() and 0xFF)
                        p += 4
                        bx++
                    }
                }
            }
            for (i in out.indices) out[i] = out[i] shr 4
            return out
        }

        fun downsample4(src: IntArray, w: Int, h: Int): IntArray {
            val w4 = w / 4
            val h4 = h / 4
            val out = IntArray(w4 * h4)
            for (by in 0 until h4) for (bx in 0 until w4) {
                var s = 0
                for (dy in 0 until 4) {
                    val row = (by * 4 + dy) * w + bx * 4
                    s += src[row] + src[row + 1] + src[row + 2] + src[row + 3]
                }
                out[by * w4 + bx] = s shr 4
            }
            return out
        }
    }
}
