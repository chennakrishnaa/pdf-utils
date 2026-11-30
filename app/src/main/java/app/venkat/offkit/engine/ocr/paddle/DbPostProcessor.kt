package app.venkat.offkit.engine.ocr.paddle

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * One detected text line: an oriented rectangle in page pixels. [quad] holds the corners
 * top-left, top-right, bottom-right, bottom-left as x0,y0,x1,y1,..; the axis-aligned extent is
 * [x0]..[x1], [y0]..[y1]. [score] is the mean detection probability of its pixels.
 */
internal class TextBox(val quad: DoubleArray, val score: Double) {
    val x0 = min(min(quad[0], quad[2]), min(quad[4], quad[6]))
    val x1 = max(max(quad[0], quad[2]), max(quad[4], quad[6]))
    val y0 = min(min(quad[1], quad[3]), min(quad[5], quad[7]))
    val y1 = max(max(quad[1], quad[3]), max(quad[5], quad[7]))
}

/**
 * DB post-processing of the detection probability map, as in the prototype: threshold, 8-connected
 * components (two-pass union-find, no recursion), mean-probability score, an oriented rectangle
 * from the second moments, the Paddle unclip, and corners mapped back to the page.
 *
 * Memory: one `IntArray` label map of the map's size, a union-find table and per-component
 * double arrays (at most one entry per 2 map pixels in a pathological checkerboard).
 */
internal object DbPostProcessor {
    const val DB_THRESH = 0.3f
    const val BOX_THRESH = 0.6
    const val UNCLIP = 1.5
    const val MIN_SIZE = 3.0
    const val MIN_PIXELS = 4

    /**
     * Components of `prob > DB_THRESH` (8-connected) labelled 1..n in raster order of their first
     * pixel; 0 is background. Returns the component count, or -1 when [cancelled].
     */
    fun label(prob: FloatArray, w: Int, h: Int, labels: IntArray, cancelled: () -> Boolean = { false }): Int =
        label(prob, w, h, labels, cancelled, null)

    /** Per-component pixel count, probability sum and coordinate sums, filled by [label]. */
    private class Sums {
        var count = IntArray(0); var sumP = DoubleArray(0); var mx = DoubleArray(0); var my = DoubleArray(0)
    }

    /**
     * [label]; with [sums], the second pass also accumulates each component's [Sums] in raster
     * order (the order [boxes] summed them in a separate pass, so the sums are the same).
     */
    private fun label(prob: FloatArray, w: Int, h: Int, labels: IntArray, cancelled: () -> Boolean, sums: Sums?): Int {
        var parent = IntArray(1024)
        var next = 1
        fun find(a: Int): Int {
            var r = a
            while (parent[r] != r) r = parent[r]
            var x = a
            while (parent[x] != r) { val n = parent[x]; parent[x] = r; x = n }
            return r
        }
        fun union(a: Int, b: Int): Int {
            val ra = find(a); val rb = find(b)
            if (ra == rb) return ra
            return if (ra < rb) { parent[rb] = ra; ra } else { parent[ra] = rb; rb }
        }
        for (y in 0 until h) {
            if (y and 31 == 0 && cancelled()) return -1
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                if (!(prob[i] > DB_THRESH)) { labels[i] = 0; continue }
                var l = 0
                if (x > 0 && labels[i - 1] != 0) l = labels[i - 1]
                if (y > 0) {
                    val up = i - w
                    if (x > 0 && labels[up - 1] != 0) l = if (l == 0) labels[up - 1] else union(l, labels[up - 1])
                    if (labels[up] != 0) l = if (l == 0) labels[up] else union(l, labels[up])
                    if (x + 1 < w && labels[up + 1] != 0) l = if (l == 0) labels[up + 1] else union(l, labels[up + 1])
                }
                if (l == 0) {
                    if (next == parent.size) parent = parent.copyOf(parent.size * 2)
                    parent[next] = next
                    l = next++
                }
                labels[i] = l
            }
        }
        // Second pass: roots to compact ids in raster order of first appearance.
        val compact = IntArray(next)
        var n = 0
        if (sums != null) {
            val count = IntArray(next); val sumP = DoubleArray(next); val mx = DoubleArray(next); val my = DoubleArray(next)
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    val i = row + x
                    val l = labels[i]
                    if (l == 0) continue
                    val r = find(l)
                    if (compact[r] == 0) compact[r] = ++n
                    val c = compact[r]
                    labels[i] = c
                    count[c]++; sumP[c] += prob[i].toDouble(); mx[c] += x + 0.5; my[c] += y + 0.5
                }
            }
            sums.count = count; sums.sumP = sumP; sums.mx = mx; sums.my = my
            return n
        }
        for (i in 0 until w * h) {
            val l = labels[i]
            if (l == 0) continue
            val r = find(l)
            if (compact[r] == 0) compact[r] = ++n
            labels[i] = compact[r]
        }
        return n
    }

    /**
     * Boxes from the probability map [prob] (`w x h`, detection scale) for a page of
     * [pageW] x [pageH] pixels; [rx], [ry] = detection size / page size. At most [maxBoxes]
     * boxes, the first ones in raster order of their top-left pixel. Null when [cancelled].
     */
    fun boxes(
        prob: FloatArray, w: Int, h: Int, pageW: Int, pageH: Int, rx: Double, ry: Double,
        maxBoxes: Int, cancelled: () -> Boolean = { false },
    ): List<TextBox>? {
        val labels = IntArray(w * h)
        // Labelling also sums count, probability and coordinates per component (one pass less).
        val sums = Sums()
        val n = label(prob, w, h, labels, cancelled, sums)
        if (n < 0) return null
        if (n == 0) return emptyList()
        val count = sums.count; val sumP = sums.sumP; val mx = sums.mx; val my = sums.my
        if (cancelled()) return null
        for (l in 1..n) if (count[l] > 0) { mx[l] /= count[l]; my[l] /= count[l] }
        val sxx = DoubleArray(n + 1); val syy = DoubleArray(n + 1); val sxy = DoubleArray(n + 1)
        for (y in 0 until h) for (x in 0 until w) {
            val l = labels[y * w + x]
            if (l == 0) continue
            val dx = x + 0.5 - mx[l]; val dy = y + 0.5 - my[l]
            sxx[l] += dx * dx; syy[l] += dy * dy; sxy[l] += dx * dy
        }
        if (cancelled()) return null
        val cs = DoubleArray(n + 1); val sn = DoubleArray(n + 1)
        val keep = BooleanArray(n + 1)
        for (l in 1..n) {
            if (count[l] < MIN_PIXELS || sumP[l] / count[l] < BOX_THRESH) continue
            keep[l] = true
            val ang = 0.5 * atan2(2 * sxy[l] / count[l], sxx[l] / count[l] - syy[l] / count[l])
            cs[l] = cos(ang); sn[l] = sin(ang)
        }
        val u0 = DoubleArray(n + 1) { Double.MAX_VALUE }; val u1 = DoubleArray(n + 1) { -Double.MAX_VALUE }
        val v0 = DoubleArray(n + 1) { Double.MAX_VALUE }; val v1 = DoubleArray(n + 1) { -Double.MAX_VALUE }
        for (y in 0 until h) for (x in 0 until w) {
            val l = labels[y * w + x]
            if (l == 0 || !keep[l]) continue
            val px = x + 0.5; val py = y + 0.5
            val u = px * cs[l] + py * sn[l]; val v = -px * sn[l] + py * cs[l]
            if (u < u0[l]) u0[l] = u
            if (u > u1[l]) u1[l] = u
            if (v < v0[l]) v0[l] = v
            if (v > v1[l]) v1[l] = v
        }
        if (cancelled()) return null
        val out = ArrayList<TextBox>()
        for (l in 1..n) {
            if (!keep[l]) continue
            if (out.size >= maxBoxes) break
            var a0 = u0[l] - 0.5; var a1 = u1[l] + 0.5; var b0 = v0[l] - 0.5; var b1 = v1[l] + 0.5
            val bw = a1 - a0; val bh = b1 - b0
            if (min(bw, bh) < MIN_SIZE) continue
            val d = bw * bh * UNCLIP / (2.0 * (bw + bh))
            a0 -= d; a1 += d; b0 -= d; b1 += d
            if (min(a1 - a0, b1 - b0) < MIN_SIZE + 2) continue
            val c = cs[l]; val s = sn[l]
            val q = DoubleArray(8)
            val us = doubleArrayOf(a0, a1, a1, a0); val vs = doubleArrayOf(b0, b0, b1, b1)
            for (k in 0 until 4) {
                val px = (us[k] * c - vs[k] * s) / rx
                val py = (us[k] * s + vs[k] * c) / ry
                q[2 * k] = px.coerceIn(0.0, pageW.toDouble())
                q[2 * k + 1] = py.coerceIn(0.0, pageH.toDouble())
            }
            out.add(TextBox(q, sumP[l] / count[l]))
        }
        return out
    }
}
