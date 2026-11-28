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
        val rx1 = min(pw, ceil(max(max(ax, bx), max(dx, q[4]))).toInt() + 1)
        val ry1 = min(ph, ceil(max(max(ay, by), max(dy, q[5]))).toInt() + 1)
        val regW = max(1, rx1 - rx0); val regH = max(1, ry1 - ry0)
        val f = max(1, min((bh / HEIGHT / 1.5).toInt(), min(regW, regH)))
        val rw = regW / f; val rh = regH / f
        val inv = 1.0f / (f * f)
        fun reg(xi: Int, yi: Int): Float {
            if (f == 1) return (gray[(ry0 + yi) * pw + rx0 + xi].toInt() and 0xFF).toFloat()
            var s = 0
            val bx0 = rx0 + xi * f; val by0 = ry0 + yi * f
            for (yy in by0 until by0 + f) { val r = yy * pw; for (xx in bx0 until bx0 + f) s += gray[r + xx].toInt() and 0xFF }
            return s * inv
        }
        val ux = bx - ax; val uy = by - ay; val vx = dx - ax; val vy = dy - ay
        val maxX = rw - 1.001; val maxY = rh - 1.001
        for (j in 0 until HEIGHT) {
            val gv = (j + 0.5) / HEIGHT
            val o = offset + j * stride
            for (i in 0 until nw) {
                val gu = (i + 0.5) / nw
                var x = ((ax + gu * ux + gv * vx) - rx0) / f - 0.5
                var y = ((ay + gu * uy + gv * vy) - ry0) / f - 0.5
                x = if (x > maxX) maxX else x; if (x < 0) x = 0.0
                y = if (y > maxY) maxY else y; if (y < 0) y = 0.0
                val xi = x.toInt(); val yi = y.toInt()
                val fx = (x - xi).toFloat(); val fy = (y - yi).toFloat()
                val xj = min(xi + 1, rw - 1); val yj = min(yi + 1, rh - 1)
                val v = reg(xi, yi) * (1 - fx) * (1 - fy) + reg(xj, yi) * fx * (1 - fy) +
                    reg(xi, yj) * (1 - fx) * fy + reg(xj, yj) * fx * fy
                dst[o + i] = (v / 255f - 0.5f) / 0.5f
            }
        }
    }
}
