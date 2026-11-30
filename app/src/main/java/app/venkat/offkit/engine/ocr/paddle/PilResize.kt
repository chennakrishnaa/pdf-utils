package app.venkat.offkit.engine.ocr.paddle

import kotlin.math.ceil

/**
 * 8-bit gray resize that reproduces Pillow's `Image.resize(size, BILINEAR)` (Resample.c): a
 * triangle filter whose support grows with the reduction factor (so downscaling averages), 22-bit
 * fixed-point coefficients, horizontal pass first into an 8-bit intermediate, then vertical.
 * The prototype scales the detection input this way; matching it keeps the probability map the
 * model sees the same as in the measurements.
 *
 * Memory: the intermediate is `srcHeight x dstWidth` bytes, the result `dstWidth x dstHeight`.
 */
internal object PilResize {
    private const val PRECISION_BITS = 32 - 8 - 2

    private class Coeffs(val bounds: IntArray, val k: IntArray, val ksize: Int)

    private fun coeffs(inSize: Int, outSize: Int): Coeffs {
        val scale = inSize.toDouble() / outSize
        val filterScale = if (scale < 1.0) 1.0 else scale
        val support = filterScale
        val ksize = ceil(support).toInt() * 2 + 1
        val kk = IntArray(outSize * ksize)
        val bounds = IntArray(outSize * 2)
        val tmp = DoubleArray(ksize)
        val ss = 1.0 / filterScale
        for (xx in 0 until outSize) {
            val center = (xx + 0.5) * scale
            var xmin = (center - support + 0.5).toInt()
            if (xmin < 0) xmin = 0
            var xmax = (center + support + 0.5).toInt()
            if (xmax > inSize) xmax = inSize
            xmax -= xmin
            var ww = 0.0
            for (x in 0 until xmax) {
                var t = (x + xmin - center + 0.5) * ss
                if (t < 0) t = -t
                val w = if (t < 1.0) 1.0 - t else 0.0
                tmp[x] = w
                ww += w
            }
            for (x in 0 until xmax) {
                val w = if (ww != 0.0) tmp[x] / ww else tmp[x]
                kk[xx * ksize + x] = if (w < 0) (-0.5 + w * (1 shl PRECISION_BITS)).toInt() else (0.5 + w * (1 shl PRECISION_BITS)).toInt()
            }
            bounds[xx * 2] = xmin
            bounds[xx * 2 + 1] = xmax
        }
        return Coeffs(bounds, kk, ksize)
    }

    private fun clip8(v: Int): Byte {
        val s = v shr PRECISION_BITS
        return (if (s < 0) 0 else if (s > 255) 255 else s).toByte()
    }

    /** [src] is `w x h` gray bytes; returns `nw x nh` bytes. [job] is polled every few rows. */
    fun resize(src: ByteArray, w: Int, h: Int, nw: Int, nh: Int, cancelled: () -> Boolean = { false }): ByteArray? {
        var cur = src
        var cw = w
        if (nw != w) {
            val c = coeffs(w, nw)
            val out = ByteArray(nw * h)
            val bounds = c.bounds; val k = c.k; val ksize = c.ksize
            for (y in 0 until h) {
                if (y and 63 == 0 && cancelled()) return null
                val row = y * w
                val orow = y * nw
                for (xx in 0 until nw) {
                    val start = row + bounds[xx * 2]
                    val xmax = bounds[xx * 2 + 1]
                    val ko = xx * ksize
                    var ss = 1 shl (PRECISION_BITS - 1)
                    for (x in 0 until xmax) ss += (src[start + x].toInt() and 0xFF) * k[ko + x]
                    out[orow + xx] = clip8(ss)
                }
            }
            cur = out
            cw = nw
        }
        if (nh != h) {
            val c = coeffs(h, nh)
            val out = ByteArray(cw * nh)
            // Rows outer: a whole output row accumulates in `acc`, tap by tap. Each column still
            // adds its taps in the same order (y ascending) from the same start value.
            val acc = IntArray(cw)
            for (yy in 0 until nh) {
                if (yy and 63 == 0 && cancelled()) return null
                val ymin = c.bounds[yy * 2]
                val ymax = c.bounds[yy * 2 + 1]
                val ko = yy * c.ksize
                acc.fill(1 shl (PRECISION_BITS - 1))
                for (y in 0 until ymax) {
                    val kv = c.k[ko + y]
                    val row = (y + ymin) * cw
                    for (xx in 0 until cw) acc[xx] += (cur[row + xx].toInt() and 0xFF) * kv
                }
                val orow = yy * cw
                for (xx in 0 until cw) out[orow + xx] = clip8(acc[xx])
            }
            cur = out
        }
        return if (cur === src) src.copyOf(w * h) else cur
    }
}
