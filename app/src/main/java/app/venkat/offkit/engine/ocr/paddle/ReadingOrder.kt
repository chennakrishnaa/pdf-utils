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
 *
 * Paragraphs ([paragraphStarts]) are not the blocks: on loosely spaced text almost every row is
 * its own block (every row gap is a horizontal cut). A row starts a paragraph only after a real
 * gap or a column change; see there.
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

    /** A row pitch over this many times the page's median pitch is a paragraph gap... */
    const val PARAGRAPH_PITCH = 1.4

    /** ...when the empty space is also at least this many line heights. */
    const val PARAGRAPH_MIN_GAP = 0.5

    /** With fewer than [MIN_PITCHES] pitches, empty space over this many line heights is a gap. */
    const val PARAGRAPH_GAP = 1.5

    /** Pitches needed for a median worth comparing with. */
    const val MIN_PITCHES = 3

    /**
     * For [rows] in reading order (each a list of indices into [boxes]), whether each row starts
     * a new paragraph. The first row never does. A later row does when
     *
     * - it starts a new column: its centre lies above the previous row's centre, or the two
     *   rows do not overlap horizontally; or
     * - its pitch (centre distance to the previous row, measured along the previous row's
     *   slope, so a skewed page measures the same) is over [PARAGRAPH_PITCH] times the median
     *   pitch of the page's rows (column changes left out) and the empty space between the two
     *   rows (pitch minus half of each row's height) is at least [PARAGRAPH_MIN_GAP] times the
     *   taller row's height; on a page with fewer than [MIN_PITCHES] such pitches, when that
     *   empty space is over [PARAGRAPH_GAP] times the taller row's height instead.
     *
     * Pitch rather than box gaps alone: detected boxes are about as tall as the line pitch of
     * ordinary text, so an empty line between paragraphs leaves a gap of less than one box height,
     * while mixed font sizes leave gaps of half a box height inside a paragraph (measured on the
     * synthetic pages in src/test/resources/paddle/pages). A row's centre is the mean of its
     * boxes' centres and its height the median of their heights.
     */
    fun paragraphStarts(boxes: List<TextBox>, rows: List<List<Int>>): BooleanArray {
        val out = BooleanArray(rows.size)
        if (rows.size < 2) return out
        val g = boxes.map(::geom)
        fun xc(r: List<Int>) = r.sumOf { g[it].xc } / r.size
        fun yc(r: List<Int>) = r.sumOf { g[it].yc } / r.size
        fun h(r: List<Int>) = median(DoubleArray(r.size) { g[r[it]].h })
        val pitch = DoubleArray(rows.size)
        val gap = DoubleArray(rows.size)
        val tall = DoubleArray(rows.size)
        val pitches = ArrayList<Double>()
        for (k in 1 until rows.size) {
            val prev = rows[k - 1]
            val cur = rows[k]
            val ph = h(prev)
            val ch = h(cur)
            val overlap = min(prev.maxOf { boxes[it].x1 }, cur.maxOf { boxes[it].x1 }) -
                max(prev.minOf { boxes[it].x0 }, cur.minOf { boxes[it].x0 })
            // Compare centres at the same x along the previous row's widest box, so skew adds no gap.
            val slope = g[prev.maxBy { boxes[it].x1 - boxes[it].x0 }].slope
            pitch[k] = yc(cur) - (yc(prev) + slope * (xc(cur) - xc(prev)))
            gap[k] = pitch[k] - (ph + ch) / 2
            tall[k] = max(ph, ch)
            if (pitch[k] < 0 || overlap <= 0) out[k] = true else pitches.add(pitch[k])
        }
        val median = if (pitches.isEmpty()) 0.0 else median(pitches.toDoubleArray())
        for (k in 1 until rows.size) {
            if (out[k]) continue
            out[k] = if (pitches.size >= MIN_PITCHES) {
                pitch[k] > PARAGRAPH_PITCH * median && gap[k] >= PARAGRAPH_MIN_GAP * tall[k]
            } else {
                gap[k] > PARAGRAPH_GAP * tall[k]
            }
        }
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
