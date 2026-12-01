package app.venkat.offkit.engine.ocr.paddle

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Samples an oriented [TextBox] from the full-resolution gray page straight to the recognition
 * height (48 px) with bilinear interpolation, as the prototype's `rec_prep`: when the box is at
 * least 144 px tall (factor `floor(h / 72)` >= 2) the page region is box-averaged by that integer
 * factor first (computed on the fly, nothing page-sized is allocated). Values are normalised to
 * `(v / 255 - 0.5) / 0.5`.
 *
 * Width: `ceil(48 * boxWidth / boxHeight)`, capped at [MAX_WIDTH]; a longer line (aspect above
 * about 66:1) is squeezed horizontally into [MAX_WIDTH] columns, which narrows its characters
 * and may cost accuracy on that line, but keeps every batch bounded.
 */
internal object BoxSampler {
    const val HEIGHT = 48
    const val MAX_WIDTH = 3200

    /** The crop width for [b] (before sampling, so batches can be planned cheaply). */
    fun width(b: TextBox): Int {
        val q = b.quad
        val bw = hypot(q[2] - q[0], q[3] - q[1])
        val bh = hypot(q[6] - q[0], q[7] - q[1])
        return min(MAX_WIDTH, max(1, ceil(HEIGHT * bw / max(bh, 1.0)).toInt()))
    }

    /**
     * Writes the crop of [b] into [dst] at [offset] as a `48 x stride` plane, columns
     * `0 until width(b)` (the rest is left as is). [gray] is the `pw x ph` page.
     */
    fun sample(gray: ByteArray, pw: Int, ph: Int, b: TextBox, dst: FloatArray, offset: Int, stride: Int) {
        val q = b.quad
        val ax = q[0]; val ay = q[1]; val bx = q[2]; val by = q[3]; val dx = q[6]; val dy = q[7]
        val bh = hypot(dx - ax, dy - ay)
        val nw = width(b)
        val rx0 = floor(min(min(ax, bx), min(dx, q[4]))).toInt().coerceIn(0, pw - 1)
        val ry0 = floor(min(min(ay, by), min(dy, q[5]))).toInt().coerceIn(0, ph - 1)
        // The end is clamped to the page in Double before `toInt`, so a corner at +Inf or
        // >= 2^31 cannot wrap `+ 1` to Int.MIN_VALUE (NaN gives 0). Same value as
        // `min(pw, ceil(..).toInt() + 1)` for every corner in Int range.
        val rx1 = min(pw.toDouble(), ceil(max(max(ax, bx), max(dx, q[4]))) + 1).toInt()
        val ry1 = min(ph.toDouble(), ceil(max(max(ay, by), max(dy, q[5]))) + 1).toInt()
        val regW = max(1, rx1 - rx0); val regH = max(1, ry1 - ry0)
        val f = max(1, min((bh / HEIGHT / 1.5).toInt(), min(regW, regH)))
        val rw = regW / f; val rh = regH / f
        val inv = 1.0f / (f * f)
        // Box averages (f >= 2) are cached per region cell: each output reads 4 cells and
        // neighbouring outputs share them. Same value as recomputing (`s * inv`). The cache is
        // used only when it has no more cells than the samples read.
        val cache = if (f > 1 && rw.toLong() * rh <= 4L * HEIGHT * nw) FloatArray(rw * rh).also { it.fill(-1f) } else null
        // Box average of region cell (xi, yi); called only when f >= 2 (f == 1 reads gray directly below).
        fun reg(xi: Int, yi: Int): Float {
            val ci = yi * rw + xi
            if (cache != null) { val c = cache[ci]; if (c >= 0f) return c }
            var s = 0
            val bx0 = rx0 + xi * f; val by0 = ry0 + yi * f
            for (yy in by0 until by0 + f) { val r = yy * pw; for (xx in bx0 until bx0 + f) s += gray[r + xx].toInt() and 0xFF }
            val a = s * inv
            if (cache != null) cache[ci] = a
            return a
        }
        val ux = bx - ax; val uy = by - ay; val vx = dx - ax; val vy = dy - ay
        val maxX = rw - 1.001; val maxY = rh - 1.001
        // Per column: `ax + gu * ux` and `ay + gu * uy` (the first two terms of the sums below,
        // which associate left to right, so the values are the same as computed in the loop).
        val colX = DoubleArray(nw); val colY = DoubleArray(nw)
        for (i in 0 until nw) {
            val gu = (i + 0.5) / nw
            colX[i] = ax + gu * ux; colY[i] = ay + gu * uy
        }
        val fd = f.toDouble()
        // Region coordinate of a sample, clamped to [0, max]. A NaN coordinate (non-finite box
        // corners) passes through both comparisons and comes back NaN; its `toInt()` is 0, so the
        // cell index is 0 (inside the page) and the weight `x - xi` is NaN (a NaN sample).
        // `v / 1.0 == v` exactly (NaN included), so f == 1 skips the division.
        fun regX(i: Int, gvx: Double): Double {
            val x = if (f == 1) (colX[i] + gvx) - rx0 - 0.5 else ((colX[i] + gvx) - rx0) / fd - 0.5
            val c = if (x > maxX) maxX else x
            return if (c < 0) 0.0 else c
        }
        fun regY(i: Int, gvy: Double): Double {
            val y = if (f == 1) (colY[i] + gvy) - ry0 - 0.5 else ((colY[i] + gvy) - ry0) / fd - 0.5
            val c = if (y > maxY) maxY else y
            return if (c < 0) 0.0 else c
        }
        // An axis-aligned box (the usual case): when vx is +-0, gv * vx is the same signed zero in
        // every row, so a column's x (and xi, fx, xj) is the same in every row; when uy is +-0,
        // likewise a row's y is the same in every column. Those are computed once.
        val colFixed = vx == 0.0; val rowFixed = uy == 0.0
        val cxi = IntArray(if (colFixed) nw else 0); val cfx = FloatArray(cxi.size); val cxj = IntArray(cxi.size)
        if (colFixed) {
            val gvx = 0.5 / HEIGHT * vx
            for (i in 0 until nw) {
                val x = regX(i, gvx); val xi = x.toInt()
                cxi[i] = xi; cfx[i] = (x - xi).toFloat(); cxj[i] = min(xi + 1, rw - 1)
            }
        }
        for (j in 0 until HEIGHT) {
            val gv = (j + 0.5) / HEIGHT
            val gvx = gv * vx; val gvy = gv * vy
            val o = offset + j * stride
            var ryi = 0; var rfy = 0f; var ryj = 0
            if (rowFixed) { val y = regY(0, gvy); ryi = y.toInt(); rfy = (y - ryi).toFloat(); ryj = min(ryi + 1, rh - 1) }
            for (i in 0 until nw) {
                val xi: Int; val fx: Float; val xj: Int
                if (colFixed) { xi = cxi[i]; fx = cfx[i]; xj = cxj[i] } else {
                    val x = regX(i, gvx); xi = x.toInt(); fx = (x - xi).toFloat(); xj = min(xi + 1, rw - 1)
                }
                val yi: Int; val fy: Float; val yj: Int
                if (rowFixed) { yi = ryi; fy = rfy; yj = ryj } else {
                    val y = regY(i, gvy); yi = y.toInt(); fy = (y - yi).toFloat(); yj = min(yi + 1, rh - 1)
                }
                val v: Float
                if (f == 1) {
                    val r0 = (ry0 + yi) * pw + rx0; val r1 = (ry0 + yj) * pw + rx0
                    v = (gray[r0 + xi].toInt() and 0xFF).toFloat() * (1 - fx) * (1 - fy) +
                        (gray[r0 + xj].toInt() and 0xFF).toFloat() * fx * (1 - fy) +
                        (gray[r1 + xi].toInt() and 0xFF).toFloat() * (1 - fx) * fy +
                        (gray[r1 + xj].toInt() and 0xFF).toFloat() * fx * fy
                } else {
                    v = reg(xi, yi) * (1 - fx) * (1 - fy) + reg(xj, yi) * fx * (1 - fy) +
                        reg(xi, yj) * (1 - fx) * fy + reg(xj, yj) * fx * fy
                }
                // Dividing by 0.5f is exactly multiplying by 2f (a power of two).
                dst[o + i] = (v / 255f - 0.5f) * 2f
            }
        }
    }
}
