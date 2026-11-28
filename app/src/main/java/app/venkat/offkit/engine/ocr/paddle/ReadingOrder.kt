package app.venkat.offkit.engine.ocr.paddle

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Reading order of detected boxes, the prototype's XY-cut (`eval_ocr.py: xycut, group_simple`):
 *
 * - Recursively take the widest gap between the boxes' axis-aligned extents. Horizontal gaps
 *   (between rows) count at any size; a vertical gap (between columns) must be at least the
 *   median line height. Horizontal wins a tie.
 * - A vertical cut is taken only when both sides hold line-like boxes (median box width at
 *   least 40% of that side's width); otherwise the region is cut into rows only, at every
 *   horizontal gap, so table cells stay in their rows.
 * - Inside a block (a leaf), a box joins the first row whose slope-corrected centre lies within
 *   half a line height (the smaller of the two) of its centre; rows top to bottom, boxes left
 *   to right.
 *
 * The result is blocks, each a list of rows, each a list of indices into the input.
 */
internal object ReadingOrder {
    private const val MAX_DEPTH = 40

    private class G(val xc: Double, val yc: Double, val h: Double, val slope: Double)

    private fun geom(b: TextBox): G {
        val q = b.quad
        val xc = (q[0] + q[2] + q[4] + q[6]) / 4
        val yc = (q[1] + q[3] + q[5] + q[7]) / 4
        val h = (hypot(q[6] - q[0], q[7] - q[1]) + hypot(q[4] - q[2], q[5] - q[3])) / 2
        val dx = q[2] - q[0]; val dy = q[3] - q[1]
        return G(xc, yc, h, if (abs(dx) > 1e-6) dy / dx else 0.0)
    }

    fun order(boxes: List<TextBox>, cancelled: () -> Boolean = { false }): List<List<List<Int>>> {
        if (boxes.isEmpty()) return emptyList()
        val g = boxes.map(::geom)
        val out = ArrayList<List<List<Int>>>()
        xycut(boxes, g, boxes.indices.toList(), 0, out, cancelled)
        return out
    }

    private fun lo(b: TextBox, axis: Int) = if (axis == 0) b.x0 else b.y0
    private fun hi(b: TextBox, axis: Int) = if (axis == 0) b.x1 else b.y1

    private fun median(v: DoubleArray): Double {
        v.sort()
        val n = v.size
        return if (n % 2 == 1) v[n / 2] else (v[n / 2 - 1] + v[n / 2]) / 2
    }

    private fun xycut(
        boxes: List<TextBox>, g: List<G>, items: List<Int>, depth: Int,
        out: MutableList<List<List<Int>>>, cancelled: () -> Boolean,
    ) {
        if (items.size <= 1 || depth > MAX_DEPTH || cancelled()) { out.add(rows(g, boxes, items)); return }
        val hs = median(DoubleArray(items.size) { g[items[it]].h })
        var bestGap = 0.0; var bestAxis = -1; var bestCut = 0.0
        for (axis in intArrayOf(1, 0)) {
            val iv = items.map { lo(boxes[it], axis) to hi(boxes[it], axis) }.sortedWith(compareBy({ it.first }, { it.second }))
            var end = iv[0].second
            for (k in 1 until iv.size) {
                val (a, b) = iv[k]
                val gap = a - end
                if (gap > 0 && (axis == 1 || gap >= hs) && (bestAxis < 0 || gap > bestGap)) {
                    bestGap = gap; bestAxis = axis; bestCut = (end + a) / 2
                }
                end = max(end, b)
            }
        }
        if (bestAxis < 0) { out.add(rows(g, boxes, items)); return }
        val axis = bestAxis
        val a = items.filter { (lo(boxes[it], axis) + hi(boxes[it], axis)) / 2 < bestCut }
        val b = items.filter { (lo(boxes[it], axis) + hi(boxes[it], axis)) / 2 >= bestCut }
        if (axis == 0 && !(lineLike(boxes, a) && lineLike(boxes, b))) {
            // Not columns: cut rows only.
            val iv = items.map { boxes[it].y0 to boxes[it].y1 }.sortedWith(compareBy({ it.first }, { it.second }))
            var end = iv[0].second
            val cuts = ArrayList<Double>()
            for (k in 1 until iv.size) {
                val (s, e) = iv[k]
                if (s > end) cuts.add((end + s) / 2)
                end = max(end, e)
            }
            if (cuts.isEmpty()) { out.add(rows(g, boxes, items)); return }
            val groups = List(cuts.size + 1) { ArrayList<Int>() }
            for (i in items) {
                val c = (boxes[i].y0 + boxes[i].y1) / 2
                groups[cuts.count { c > it }].add(i)
            }
            for (grp in groups) if (grp.isNotEmpty()) out.add(rows(g, boxes, grp))
            return
        }
        xycut(boxes, g, a, depth + 1, out, cancelled)
        xycut(boxes, g, b, depth + 1, out, cancelled)
    }

    private fun lineLike(boxes: List<TextBox>, items: List<Int>): Boolean {
        val w = items.maxOf { boxes[it].x1 } - items.minOf { boxes[it].x0 }
        return median(DoubleArray(items.size) { boxes[items[it]].x1 - boxes[items[it]].x0 }) >= 0.4 * w
    }

    /** Rows of one block (the prototype's `group_simple`). */
    private fun rows(g: List<G>, boxes: List<TextBox>, items: List<Int>): List<List<Int>> {
        class Row(val g: G, val items: MutableList<Int>)
        val rows = ArrayList<Row>()
        for (i in items.sortedBy { g[it].yc }) {
            val gi = g[i]
            val r = rows.firstOrNull { abs(gi.yc - (it.g.yc + it.g.slope * (gi.xc - it.g.xc))) < 0.5 * min(gi.h, it.g.h) }
            if (r != null) r.items.add(i) else rows.add(Row(gi, mutableListOf(i)))
        }
        return rows.sortedBy { it.g.yc }.map { r -> r.items.sortedBy { boxes[it].x0 } }
    }
}
