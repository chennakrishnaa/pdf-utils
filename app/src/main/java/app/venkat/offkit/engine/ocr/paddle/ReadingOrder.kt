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
 *   median line height. Horizontal wins a tie. A horizontal gap that runs between the rows of
 *   two columns (a run of rows a gutter runs through, with at least two rows on each side of
 *   it) gives way to the widest horizontal gap outside such runs, if any
 *   ([rowCutOutsideColumns], NC-2), so a full-width row above two columns is cut off first and
 *   the columns are then read one after the other.
 * - A vertical cut is taken only when both sides hold line-like boxes (median box width at
 *   least 40% of that side's width); otherwise the region is cut into rows only, at every
 *   horizontal gap, so table cells stay in their rows.
 * - Inside a block (a leaf), a box joins the row whose reference box (its member of median
 *   height) it overlaps vertically by more than half of the smaller height, along the reference
 *   box's slope; rows top to bottom, boxes left to right ([rows]). The prototype's rule (centres
 *   within half the smaller height of the row's first box) put a handwritten word written above
 *   the printed baseline in a row of its own, before its own line's printed lead-in.
 *
 * The result is blocks, each a list of rows, each a list of indices into the input.
 *
 * - The cuts run on an explicit stack (no recursion), depth first, so the blocks come out in the
 *   same order as the recursive prototype's. A cut always leaves boxes on both sides, so the
 *   cutting ends; its cost is bounded by [MAX_CUT_WORK]. Once that is spent, every region not
 *   yet cut becomes one block as it stands (rows top to bottom, boxes left to right), in the
 *   order reached so far, so every box still appears exactly once.
 *
 * Paragraphs ([paragraphStarts]) are not the blocks: on loosely spaced text almost every row is
 * its own block (every row gap is a horizontal cut). A row starts a paragraph only after a real
 * gap, a column change or a clear change of line height; see there.
 */
internal object ReadingOrder {
    /**
     * Budget of the XY-cut, in boxes examined: each cut of a region of m boxes costs m (two sorts
     * of m extents). XY-cut takes the first of equally wide gaps, so evenly spaced rows are peeled
     * off one per cut and a column of r rows costs about r^2 / 2: 45,000 for 300 rows, while
     * 4,000 boxes split about evenly cost about 4,000 x 12 = 48,000. The budget is ten times
     * that; it is reached only by hostile layouts (a staircase of thousands of boxes), and then
     * costs well under a second on the host. It replaces a depth limit of 40 cuts, which a single
     * column of 41 evenly spaced rows already reached, merging any columns below it line by line.
     */
    const val MAX_CUT_WORK = 500_000L

    /** A box joins a row when it overlaps the row's reference box by more than this share of the smaller height ([rows])... */
    const val ROW_OVERLAP = 0.5

    /** ...and the larger height is at most this many times the smaller (or the centres are within half the smaller height). */
    const val ROW_HEIGHT_RATIO = 2.0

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
        // A box with a NaN or infinite corner lies on neither side of a cut (a NaN compares false
        // both ways), so it would be lost. Such boxes (never from DbPostProcessor, which clamps to
        // the page) are left out of the cut and come last, one row each in input order, so the
        // result is always a permutation of the input; with all corners finite nothing changes.
        val (finite, odd) = boxes.indices.partition { i -> boxes[i].quad.all { it.isFinite() } }
        if (finite.isNotEmpty()) xycut(boxes, g, finite, out, cancelled)
        if (odd.isNotEmpty()) out.add(odd.map { listOf(it) })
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
     * Two rows of one column whose line heights differ by this factor are a heading and body text
     * (in either order): the taller row must be at least this many times the shorter one and
     * also at least this many times the page's median row height (on a page of fewer than
     * [MIN_PITCHES] rows, the shorter row's height stands in for the median).
     *
     * Why both, and why 1.3: detected boxes vary in height on ordinary text, with ascenders,
     * descenders, punctuation and slight skew. On the synthetic pages in
     * src/test/resources/paddle/pages (Helvetica 9 and 11 pt, DejaVu Sans 8 to 12 pt mixed line by
     * line), same-paragraph rows measure 0.81 to 1.20 times the page median, and two neighbouring
     * rows differ by up to 1.34 times; a neighbour ratio alone would split those paragraphs. A row
     * 1.3 times the median is a clearly larger font: box height grows more slowly than the font
     * size (the 16 pt bold heading over 11 pt text on paras-300 measures 1.19 times the median and
     * is found by its gap instead), so this catches big headings, roughly 1.5 times the body size
     * and up. The median, not the neighbour, keeps an unusually short row (a line without
     * ascenders) from splitting its paragraph. A row's height is the median of its boxes' heights,
     * so one tall box does not count.
     */
    const val HEADING_HEIGHT_RATIO = 1.3

    /**
     * The height rule ([HEADING_HEIGHT_RATIO]) does not apply when the taller row is one box
     * narrower than this share of the other row's width and not centred on it
     * ([HEADING_CENTRE_TOLERANCE]): a lone tall word inside running text (a handwritten word
     * filled in on a form, a word with a superscript), not a heading.
     *
     * Why these: a heading is a line of its own, set wide (a title across the text) or centred
     * over it; a row's height is the median of its boxes' heights, so a tall row of several boxes
     * is a line set in a larger size throughout and stays a heading. A single box less than half
     * as wide as its neighbour and off its centre line is what a filled-in or handwritten word on
     * a row of its own looks like (on a real scanned form such a box measured 1.36 times its
     * neighbour's height and split a sentence). A short left-aligned heading (one word over body
     * text) loses the height break; it keeps the gap break, which a heading normally has.
     */
    const val LONE_BOX_WIDTH = 0.5

    /**
     * A row of one box is a heading by height only when it is at least this many times the other
     * row and the median row ([HEADING_HEIGHT_RATIO] for rows of several boxes). One box's height
     * is not a median: a superscript, descenders, brackets or a handwritten word inside it make the
     * whole box taller. Measured: a full-width printed line holding a superscript and a handwritten
     * word was 1.36 times its neighbour on a real scanned form, and REVIEW.md FR-7 estimates a
     * line with descenders at 1.36 times a caps-only line; a heading in a clearly larger type set
     * as one box measures 1.5 times and more (the 60 px over 40 px case of PD-6).
     */
    const val LONE_BOX_HEADING_RATIO = 1.5

    /** A lone box is centred when its centre is within this share of the other row's width of that row's centre. */
    const val HEADING_CENTRE_TOLERANCE = 0.1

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
     *   empty space is over [PARAGRAPH_GAP] times the taller row's height instead; or
     * - the two rows' heights differ clearly ([HEADING_HEIGHT_RATIO]): a heading and the body text
     *   below it, or body text and a heading after it, even with a small gap between them; but
     *   when the taller row is one box, only at [LONE_BOX_HEADING_RATIO], and never when it is one
     *   narrow box off the other row's centre ([LONE_BOX_WIDTH]).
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
        val short = DoubleArray(rows.size)
        val heights = DoubleArray(rows.size) { h(rows[it]) }
        val pitches = ArrayList<Double>()
        fun x0(r: List<Int>) = r.minOf { boxes[it].x0 }
        fun x1(r: List<Int>) = r.maxOf { boxes[it].x1 }
        // Whether the taller of rows k-1 and k is one narrow box off the other row's centre.
        fun loneNarrow(k: Int): Boolean {
            val (t, o) = if (heights[k - 1] >= heights[k]) rows[k - 1] to rows[k] else rows[k] to rows[k - 1]
            if (t.size != 1) return false
            val ow = x1(o) - x0(o)
            val centred = abs((x0(t) + x1(t)) / 2 - (x0(o) + x1(o)) / 2) <= HEADING_CENTRE_TOLERANCE * ow
            return x1(t) - x0(t) < LONE_BOX_WIDTH * ow && !centred
        }
        for (k in 1 until rows.size) {
            val prev = rows[k - 1]
            val cur = rows[k]
            val ph = heights[k - 1]
            val ch = heights[k]
            val overlap = min(prev.maxOf { boxes[it].x1 }, cur.maxOf { boxes[it].x1 }) -
                max(prev.minOf { boxes[it].x0 }, cur.minOf { boxes[it].x0 })
            // Compare centres at the same x along the previous row's widest box, so skew adds no gap.
            val slope = g[prev.maxBy { boxes[it].x1 - boxes[it].x0 }].slope
            pitch[k] = yc(cur) - (yc(prev) + slope * (xc(cur) - xc(prev)))
            gap[k] = pitch[k] - (ph + ch) / 2
            tall[k] = max(ph, ch)
            short[k] = min(ph, ch)
            if (pitch[k] < 0 || overlap <= 0) out[k] = true else pitches.add(pitch[k])
        }
        val median = if (pitches.isEmpty()) 0.0 else median(pitches.toDoubleArray())
        val medianHeight = if (rows.size >= MIN_PITCHES) median(heights.copyOf()) else 0.0
        for (k in 1 until rows.size) {
            if (out[k]) continue
            val byGap = if (pitches.size >= MIN_PITCHES) {
                pitch[k] > PARAGRAPH_PITCH * median && gap[k] >= PARAGRAPH_MIN_GAP * tall[k]
            } else {
                gap[k] > PARAGRAPH_GAP * tall[k]
            }
            val lone = rows[if (heights[k - 1] >= heights[k]) k - 1 else k].size == 1
            val ratio = if (lone) LONE_BOX_HEADING_RATIO else HEADING_HEIGHT_RATIO
            val byHeight = tall[k] >= ratio * short[k] &&
                tall[k] >= ratio * (if (rows.size >= MIN_PITCHES) medianHeight else short[k]) &&
                !loneNarrow(k)
            out[k] = byGap || byHeight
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
        boxes: List<TextBox>, g: List<G>, all: List<Int>,
        out: MutableList<List<List<Int>>>, cancelled: () -> Boolean,
    ) {
        // Regions still to cut, the next one last; a region is pushed after the ones below it.
        val stack = ArrayList<List<Int>>()
        stack.add(all)
        // The work done so far, shared with rowCutOutsideColumns, which charges its own as it goes.
        val work = LongArray(1)
        while (stack.isNotEmpty()) {
            val items = stack.removeAt(stack.size - 1)
            if (items.size <= 1 || work[0] >= MAX_CUT_WORK || cancelled()) { out.add(rows(g, boxes, items)); continue }
            work[0] += items.size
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
            if (bestAxis < 0) { out.add(rows(g, boxes, items)); continue }
            if (bestAxis == 1) bestCut = rowCutOutsideColumns(boxes, items, hs, bestCut, work)
            val axis = bestAxis
            val a = items.filter { (lo(boxes[it], axis) + hi(boxes[it], axis)) / 2 < bestCut }
            val b = items.filter { (lo(boxes[it], axis) + hi(boxes[it], axis)) / 2 >= bestCut }
            // Both sides hold boxes (the cut lies in a gap between them); kept as a guard.
            if (a.isEmpty() || b.isEmpty()) { out.add(rows(g, boxes, items)); continue }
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
                if (cuts.isEmpty()) { out.add(rows(g, boxes, items)); continue }
                val groups = List(cuts.size + 1) { ArrayList<Int>() }
                for (i in items) {
                    val c = (boxes[i].y0 + boxes[i].y1) / 2
                    groups[cuts.count { c > it }].add(i)
                }
                for (grp in groups) if (grp.isNotEmpty()) out.add(rows(g, boxes, grp))
                continue
            }
            stack.add(b)
            stack.add(a)
        }
    }

    /**
     * Where to make a horizontal cut of [items] instead of [cut] (the widest row gap, a cut
     * position as [xycut] computes it): [cut] itself, unless it lies inside a run of columns. Then
     * the widest row gap that does not (the first of equals), or [cut] after all when every row
     * gap does (NC-2, docs/bugs/ocr-jobflow.md).
     *
     * Bands are the boxes between neighbouring row gaps (by centre, as the rows-only cut groups
     * them). A run of columns starts at two neighbouring bands that together leave an empty
     * vertical strip at least [hs] wide with line-like boxes ([lineLike]) on both sides: a gutter.
     * It grows from them, up (not into the previous run) and then down, over every band that
     * leaves a part of the strip at least [hs] wide uncovered (the strip narrows to the widest such
     * part), so the rows of the longer column below the shorter one stay in the run, and a
     * full-width row ends it. It counts only when at least [MIN_COLUMN_BANDS] of its bands hold a
     * box left of the final strip and at least as many a box right of it: a column is at least
     * two lines. One short box beside the text (a right-aligned date or page number next to a
     * left-aligned line) is not a column, so it never moves a cut: with it, a single column of
     * text kept a short line after the date's line out of the date's row cut, and the date was
     * read after that line.
     *
     * Without this the widest gap of the region won even inside two columns whose rows line up:
     * a row gap wider than the gap under a full-width title cut both columns into rows before the
     * gutter was looked at, and the page read L1 R1 L2 R2. Only the choice between row gaps
     * changes, and row cuts keep the bands in top-to-bottom order, so a layout's order changes
     * only where a gutter of a real run now becomes a cut of its own (the columns are read one
     * after the other).
     *
     * Cost: the work (boxes examined, sorts included) is charged to [work] as it is done, and once
     * it reaches [MAX_CUT_WORK] the search stops and [cut] is returned unchanged. Each pair of
     * neighbouring bands is examined once and each band grown over at most twice (a run grows up
     * only to the previous run's last band), so a call costs O(m log m) for m boxes.
     */
    private fun rowCutOutsideColumns(boxes: List<TextBox>, items: List<Int>, hs: Double, cut: Double, work: LongArray): Double {
        fun spend(n: Int): Boolean { work[0] += n; return work[0] >= MAX_CUT_WORK }
        if (spend(items.size)) return cut
        val iv = items.map { boxes[it].y0 to boxes[it].y1 }.sortedWith(compareBy({ it.first }, { it.second }))
        val cuts = ArrayList<Double>()
        val widths = ArrayList<Double>()
        var end = iv[0].second
        for (k in 1 until iv.size) {
            val (s, e) = iv[k]
            if (s - end > 0) { cuts.add((end + s) / 2); widths.add(s - end) }
            end = max(end, e)
        }
        val at = cuts.indexOf(cut)
        if (at < 0) return cut
        if (spend(items.size)) return cut
        val bands = List(cuts.size + 1) { ArrayList<Int>() }
        for (i in items) {
            val c = (boxes[i].y0 + boxes[i].y1) / 2
            // Cuts ascend: the band is the number of cuts strictly below c (NaN: band 0, as in xycut).
            var lo = 0; var hi = cuts.size
            while (lo < hi) { val mid = (lo + hi) ushr 1; if (c > cuts[mid]) lo = mid + 1 else hi = mid }
            bands[lo].add(i)
        }
        // inRun[j]: row gap j lies inside a run of columns.
        val inRun = BooleanArray(cuts.size)
        var floor = 0 // a run grows up no further than the band where the previous one ended
        var j = 0
        while (j < cuts.size) {
            val pair = bands[j] + bands[j + 1]
            if (spend(pair.size)) return cut
            val found = gutter(boxes, pair, hs, work)
            if (work[0] >= MAX_CUT_WORK) return cut
            if (found == null) { j++; continue }
            var strip: Pair<Double, Double> = found
            var top = j
            while (top > floor) {
                if (spend(bands[top - 1].size)) return cut
                strip = uncovered(boxes, bands[top - 1], strip, hs) ?: break
                top--
            }
            var bottom = j + 1
            while (bottom < bands.size - 1) {
                if (spend(bands[bottom + 1].size)) return cut
                strip = uncovered(boxes, bands[bottom + 1], strip, hs) ?: break
                bottom++
            }
            var left = 0; var right = 0
            val m = (strip.first + strip.second) / 2
            for (k in top..bottom) {
                if (spend(bands[k].size)) return cut
                if (bands[k].any { (boxes[it].x0 + boxes[it].x1) / 2 < m }) left++
                if (bands[k].any { (boxes[it].x0 + boxes[it].x1) / 2 >= m }) right++
            }
            if (left >= MIN_COLUMN_BANDS && right >= MIN_COLUMN_BANDS) for (k in top until bottom) inRun[k] = true
            // Accepted or not, the next run starts at this one's last band (bounds the cost).
            floor = bottom
            j = bottom
        }
        if (!inRun[at]) return cut
        var best = -1
        for (k in cuts.indices) if (!inRun[k] && (best < 0 || widths[k] > widths[best])) best = k
        return if (best < 0) cut else cuts[best]
    }

    /** Bands a run of columns needs on each side of its gutter ([rowCutOutsideColumns]): a column is at least two lines. */
    const val MIN_COLUMN_BANDS = 2

    /**
     * An empty vertical strip of [items] at least [hs] wide with line-like boxes on both sides, as
     * (left, right) x; the first such strip from the left, or null. Charges its work to [work] and
     * gives up (null) once it reaches [MAX_CUT_WORK].
     */
    private fun gutter(boxes: List<TextBox>, items: List<Int>, hs: Double, work: LongArray): Pair<Double, Double>? {
        if (items.size < 2) return null
        work[0] += items.size // the sort
        val iv = items.map { boxes[it].x0 to boxes[it].x1 }.sortedWith(compareBy({ it.first }, { it.second }))
        var end = iv[0].second
        for (k in 1 until iv.size) {
            val (a, b) = iv[k]
            if (a - end > 0 && a - end >= hs) {
                work[0] += items.size
                if (work[0] >= MAX_CUT_WORK) return null
                val m = (end + a) / 2
                val left = items.filter { (boxes[it].x0 + boxes[it].x1) / 2 < m }
                val right = items.filter { (boxes[it].x0 + boxes[it].x1) / 2 >= m }
                if (left.isNotEmpty() && right.isNotEmpty() && lineLike(boxes, left) && lineLike(boxes, right)) return end to a
            }
            end = max(end, b)
        }
        return null
    }

    /** The widest part of [strip] that no box of [band] covers (the first of equals), if at least [hs] wide; else null. */
    private fun uncovered(boxes: List<TextBox>, band: List<Int>, strip: Pair<Double, Double>, hs: Double): Pair<Double, Double>? {
        val (s0, s1) = strip
        val iv = band.map { boxes[it].x0 to boxes[it].x1 }.filter { it.second > s0 && it.first < s1 }.sortedBy { it.first }
        var best: Pair<Double, Double>? = null
        var from = s0
        for ((a, b) in iv) {
            if (a > from && (best == null || a - from > best.second - best.first)) best = from to a
            from = max(from, b)
        }
        if (s1 > from && (best == null || s1 - from > best.second - best.first)) best = from to s1
        return best?.takeIf { it.second - it.first >= hs }
    }

    private fun lineLike(boxes: List<TextBox>, items: List<Int>): Boolean {
        val w = items.maxOf { boxes[it].x1 } - items.minOf { boxes[it].x0 }
        return median(DoubleArray(items.size) { boxes[items[it]].x1 - boxes[items[it]].x0 }) >= 0.4 * w
    }

    /**
     * Rows of one block. Boxes are taken top to bottom (by centre); a box joins the row whose
     * reference box it overlaps vertically by more than half of the smaller of the two heights
     * (when the larger is at most [ROW_HEIGHT_RATIO] times the smaller; for more different
     * heights, only when the centres are within half the smaller height, the prototype's rule),
     * the one it overlaps most (relative to that smaller height) when several do, the first of
     * equals; otherwise it starts a row. The overlap is measured at the box's centre, the reference
     * box moved there along the block's slope, so a skewed line stays one row. The block's slope is
     * the median slope of its line-like boxes (at least twice as wide as tall; of all its boxes when
     * it has none): the page's skew is common to its lines, while the angle of a short box (one
     * handwritten word, a stamp) is noise that, carried across the page, would move the line by
     * more than half a height. Two extents overlap by more than half
     * of the smaller height exactly when their centres are less than half of the LARGER height
     * apart (or one contains the other), so this is the prototype's centre rule (half the smaller
     * height) widened for boxes of different heights: a handwritten word written above the printed
     * baseline, and taller, joins the printed lead-in on its line. The height limit keeps a
     * small box (a logo's caption, a footnote mark) that lies within the middle of a much taller
     * one (a title in large type) out of its row: measured on a real scanned certificate, a caption
     * 63 px tall overlapped a 149 px title beside it by 51 px.
     *
     * The reference box of a row is its member of median height (the lower median, the earlier of
     * equal heights), not the first box and not the union of its boxes: the union grows with every
     * box (on a skewed page, or with one tall box, it would chain lines together), the first box
     * may be the odd one (a tall handwritten word, a stamp). A tall box that spans two lines (a
     * large initial, a stamp) is more than twice a line's height and its centre lies between the
     * lines, so it joins neither (it becomes a row of its own between them); if it joins one, the
     * median of that row is a line box again, so the next line does not join. Lines of body text overlap by little or
     * nothing, far below half a height, so consecutive lines never merge. Rows top to bottom by
     * their reference box's centre (moved along the block's slope to the block's mean centre x, so
     * skew does not reorder them), boxes left to right. Every box is in exactly one row; the result
     * depends only on the input order through ties, which are broken by index order.
     */
    private fun rows(g: List<G>, boxes: List<TextBox>, items: List<Int>): List<List<Int>> {
        class Row(val items: MutableList<Int>, val byHeight: MutableList<Int>) {
            /** The member of median height (lower median; equal heights keep their arrival order). */
            val ref get() = byHeight[(byHeight.size - 1) / 2]
        }
        val lines = items.filter { boxes[it].x1 - boxes[it].x0 >= 2 * g[it].h }.ifEmpty { items }
        val slope = median(DoubleArray(lines.size) { g[lines[it]].slope })
        val rows = ArrayList<Row>()
        for (i in items.sortedWith(compareBy({ g[it].yc }, { it }))) {
            val gi = g[i]
            var best: Row? = null
            var bestScore = 0.0
            for (r in rows) {
                val gr = g[r.ref]
                val c = gr.yc + slope * (gi.xc - gr.xc)
                val ov = min(c + gr.h / 2, gi.yc + gi.h / 2) - max(c - gr.h / 2, gi.yc - gi.h / 2)
                val m = min(gi.h, gr.h)
                val near = abs(gi.yc - c) < 0.5 * m
                if (!(near || ov > ROW_OVERLAP * m && max(gi.h, gr.h) <= ROW_HEIGHT_RATIO * m)) continue
                val score = ov / m
                if (best == null || score > bestScore) { best = r; bestScore = score }
            }
            if (best == null) {
                rows.add(Row(mutableListOf(i), mutableListOf(i)))
            } else {
                best.items.add(i)
                var at = best.byHeight.size
                while (at > 0 && g[best.byHeight[at - 1]].h > gi.h) at--
                best.byHeight.add(at, i)
            }
        }
        val xm = items.sumOf { g[it].xc } / items.size
        fun key(r: Row) = g[r.ref].let { it.yc + slope * (xm - it.xc) }
        return rows.sortedBy(::key).map { r -> r.items.sortedBy { boxes[it].x0 } }
    }
}
