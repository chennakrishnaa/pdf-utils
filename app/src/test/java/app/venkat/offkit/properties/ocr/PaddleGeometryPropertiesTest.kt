package app.venkat.offkit.properties.ocr

import app.venkat.offkit.engine.ocr.paddle.BoxSampler
import app.venkat.offkit.engine.ocr.paddle.DbPostProcessor
import app.venkat.offkit.engine.ocr.paddle.PaddlePipeline
import app.venkat.offkit.engine.ocr.paddle.PilResize
import app.venkat.offkit.engine.ocr.paddle.ReadingOrder
import app.venkat.offkit.engine.ocr.paddle.TextBox
import org.junit.Test
import java.util.SplittableRandom
import kotlin.math.max

/** Properties of reading order (PA3, PD-6, PD-7, F2) and of the detection/recognition geometry (PA1). */
class PaddleGeometryPropertiesTest {
    private fun rect(x0: Double, y0: Double, x1: Double, y1: Double) = TextBox(doubleArrayOf(x0, y0, x1, y0, x1, y1, x0, y1), 0.9)

    private fun show(bs: List<TextBox>) = bs.joinToString(prefix = "[", postfix = "]") { b -> b.quad.joinToString(",", "(", ")") { "%.1f".format(it) } }

    private fun randomBoxes(r: SplittableRandom): List<TextBox> {
        val out = ArrayList<TextBox>()
        repeat(r.between(0, 70)) {
            when {
                out.isNotEmpty() && r.chance(0.05) -> out += out[r.nextInt(out.size)] // duplicate
                r.chance(0.05) -> { val x = r.between(0.0, 1000.0); val y = r.between(0.0, 1000.0); out += rect(x, y, x, y) } // zero size
                r.chance(0.15) -> { // skewed
                    val x = r.between(0.0, 900.0); val y = r.between(0.0, 900.0); val w = r.between(5.0, 400.0); val h = r.between(5.0, 60.0); val s = r.between(-0.1, 0.1)
                    out += TextBox(doubleArrayOf(x, y, x + w, y + s * w, x + w, y + s * w + h, x, y + h), 0.9)
                }
                else -> { val x = r.between(0.0, 1000.0); val y = r.between(0.0, 1400.0); out += rect(x, y, x + r.between(1.0, 500.0), y + r.between(1.0, 80.0)) }
            }
        }
        return out
    }

    @Test
    fun orderIsADeterministicPermutation() = Prop.forAll(
        "ReadingOrder.order gives every box exactly once, the same way twice; paragraphStarts has one flag per row",
        gen = ::randomBoxes, shrink = { Prop.shrinkList(it) }, show = ::show,
    ) { boxes ->
        val blocks = ReadingOrder.order(boxes)
        val flat = blocks.flatten().flatten()
        ensure(flat.sorted() == boxes.indices.toList()) { "not a permutation: $flat" }
        ensure(ReadingOrder.order(boxes) == blocks) { "not deterministic" }
        val rows = blocks.flatten()
        if (rows.isNotEmpty()) ensure(ReadingOrder.paragraphStarts(boxes, rows).size == rows.size) { "paragraph flags" }
    }

    internal data class Columns(val header: Int, val left: Int, val right: Int, val boxes: List<TextBox>)

    @Test
    fun twoColumnsUnderAClearGapNeverInterleave() = Prop.forAll(
        "0..80 full-width rows, a 35 px gap, then two columns: header top-down, then the whole left column, then the right (PD-7)",
        cases = 300,
        gen = { r ->
            val header = r.between(0, 80)
            val left = r.between(3, 40)
            val right = r.between(3, 40)
            val boxes = ArrayList<TextBox>()
            var y = 50.0
            repeat(header) { boxes += rect(50.0, y + r.between(-2.0, 2.0), r.between(1000.0, 1150.0), y + 30); y += 45 }
            if (header > 0) y += 20 // the gap under the full-width rows is wider than any row gap in the columns
            val top = y
            repeat(left) { k -> val yy = top + 45 * k + r.between(-3.0, 3.0); boxes += rect(50.0, yy, r.between(330.0, 580.0), yy + 30) }
            repeat(right) { k -> val yy = top + 45 * k + r.between(-3.0, 3.0); boxes += rect(620.0, yy, r.between(900.0, 1150.0), yy + 30) }
            Columns(header, left, right, boxes)
        },
        show = { "header=${it.header} left=${it.left} right=${it.right} boxes=${show(it.boxes)}" },
    ) { c ->
        val flat = ReadingOrder.order(c.boxes).flatten().flatten()
        val want = (0 until c.header) + (c.header until c.header + c.left) + (c.header + c.left until c.boxes.size)
        ensure(flat == want) { "order $flat" }
    }

    @Test
    fun twoColumnsNeverInterleaveWhateverIsAboveThem() = Prop.forAll(
        "full-width rows then two columns: header top-down, then the whole left column, then the right (PD-7)",
        cases = 300,
        gen = { r ->
            val header = r.between(0, 80)
            val left = r.between(3, 40)
            val right = r.between(3, 40)
            val boxes = ArrayList<TextBox>()
            var y = 50.0
            repeat(header) { boxes += rect(50.0, y + r.between(-2.0, 2.0), r.between(1000.0, 1150.0), y + 30); y += 45 }
            val top = y
            repeat(left) { k -> val yy = top + 45 * k + r.between(-3.0, 3.0); boxes += rect(50.0, yy, r.between(330.0, 580.0), yy + 30) }
            repeat(right) { k -> val yy = top + 45 * k + r.between(-3.0, 3.0); boxes += rect(620.0, yy, r.between(900.0, 1150.0), yy + 30) }
            Columns(header, left, right, boxes)
        },
        show = { "header=${it.header} left=${it.left} right=${it.right} boxes=${show(it.boxes)}" },
    ) { c ->
        val flat = ReadingOrder.order(c.boxes).flatten().flatten()
        val want = (0 until c.header) + (c.header until c.header + c.left) + (c.header + c.left until c.boxes.size)
        ensure(flat == want) { "order $flat" }
    }

    internal data class Dated(val kinds: String, val gaps: List<Double>, val boxes: List<TextBox>)

    /**
     * Oracle: rows top to bottom, boxes left to right within a row (the indices in generation
     * order). The layouts are those on which ef8e433 (before the NC-2 fix) gives exactly that: one
     * column at x0 = 50, rows 30 px high, of three kinds: long ('L', x1 1000..1150), short ('s',
     * x1 100..800) and dated ('d', a short line plus one date box at x0 880..980, x1 <= 1100). A
     * long row overlaps every date in x, so a region holding a long row has no vertical gap; the
     * first and last rows are long; short and dated rows are never neighbours except a dated row
     * with a short row under it, and the gap between those two is wider than one of the gaps
     * around them (ef8e433 cuts that gap before the pair can become a region of its own; an
     * isolated pair is cut at the date's gutter and reads the date last). Under those conditions
     * the only regions without a long row are one row or one row and its date, so every cut keeps
     * the plain order. The fix must not change it: a lone date is never a second column.
     */
    @Test
    fun aLoneRightAlignedBoxNeverMovesItsRowInASingleColumn() = Prop.forAll(
        "single column, any row may carry one right-aligned short box: rows top-down, left to right (F1 review of NC-2)",
        cases = 300,
        gen = { r ->
            val n = r.between(3, 40)
            val kinds = CharArray(n) { 'L' }
            for (k in 1 until n - 1) {
                val prev = kinds[k - 1]
                kinds[k] = when {
                    prev == 'd' -> if (r.chance(0.6)) 's' else 'L'
                    prev == 's' -> 'L'
                    r.chance(0.35) -> 'd'
                    r.chance(0.3) -> 's'
                    else -> 'L'
                }
            }
            if (kinds[n - 2] == 'd') kinds[n - 2] = 'L' // a dated row's short follower is never the last row
            val gaps = DoubleArray(n - 1) { r.between(5.0, 35.0) }
            for (k in 1 until n - 2) if (kinds[k] == 'd' && kinds[k + 1] == 's') {
                val lo = minOf(gaps[k - 1], gaps[k + 1])
                if (gaps[k] <= lo + 1) gaps[k] = lo + r.between(2.0, 30.0)
            }
            val boxes = ArrayList<TextBox>()
            var y = 50.0
            for (k in 0 until n) {
                when (kinds[k]) {
                    'L' -> boxes += rect(50.0, y, r.between(1000.0, 1150.0), y + 30)
                    's' -> boxes += rect(50.0, y, r.between(100.0, 800.0), y + 30)
                    else -> {
                        boxes += rect(50.0, y, r.between(100.0, 800.0), y + 30)
                        val x0 = r.between(880.0, 980.0)
                        boxes += rect(x0, y, x0 + r.between(40.0, 1100.0 - x0), y + 30)
                    }
                }
                if (k < n - 1) y += 30 + gaps[k]
            }
            Dated(String(kinds), gaps.toList(), boxes)
        },
        show = { "kinds=${it.kinds} gaps=${it.gaps.map { g -> "%.1f".format(g) }} boxes=${show(it.boxes)}" },
    ) { d ->
        val flat = ReadingOrder.order(d.boxes).flatten().flatten()
        ensure(flat == d.boxes.indices.toList()) { "order $flat" }
    }

    /**
     * The NC-2 search stays inside [ReadingOrder.MAX_CUT_WORK]: MAX_BOXES boxes in layouts that
     * make it work on every cut (many short runs of columns between full-width rows, with the
     * widest gaps inside the runs; one long column with a lone box beside each row; one-box rows
     * alternating between a left and a right column). Every box once, deterministic, well inside
     * the time limit of the staircase test.
     */
    @Test
    fun columnRunSearchOnMaxBoxesStaysWithinTheBudget() {
        val n = PaddlePipeline.MAX_BOXES
        val units = ArrayList<TextBox>()
        var y = 0.0
        while (units.size + 5 <= n) {
            units += rect(50.0, y, 1100.0, y + 20); y += 30
            repeat(2) { units += rect(50.0, y, 500.0, y + 20); units += rect(620.0, y, 1050.0, y + 20); y += 45 }
        }
        val lone = ArrayList<TextBox>()
        y = 0.0
        while (lone.size + 2 <= n) { lone += rect(50.0, y, 500.0, y + 20); lone += rect(900.0, y, 960.0, y + 20); y += 21.0 + (lone.size % 7) }
        val mixed = (0 until n).map { i ->
            val yy = i * 4.0
            if (i % 3 == 0) rect(50.0, yy, 400.0, yy + 3) else rect(600.0 + (i % 50), yy, 900.0, yy + 3)
        }
        for ((name, boxes) in listOf("runs" to units, "lone" to lone, "mixed" to mixed)) {
            val t0 = System.nanoTime()
            val got = ReadingOrder.order(boxes).flatten().flatten()
            val ms = (System.nanoTime() - t0) / 1e6
            println("PaddleGeometryPropertiesTest column-run search, $name of ${boxes.size} boxes: %.0f ms".format(ms))
            check(got.sorted() == boxes.indices.toList()) { "$name: not a permutation" }
            check(got == ReadingOrder.order(boxes).flatten().flatten()) { "$name: not deterministic" }
            check(ms < 10_000) { "$name took $ms ms" }
        }
    }

    internal data class FillIn(val leadH: Double, val lines: List<Pair<Double, Double>>, val boxes: List<TextBox>)

    @Test
    fun aRaisedHandwrittenWordStaysInItsLineAfterTheLeadIn() = Prop.forAll(
        "fill-in lines: a word written above the baseline (overlap > half, height <= 2x) is in its lead-in's row, after it (F2)",
        gen = { r ->
            val boxes = ArrayList<TextBox>()
            val spec = ArrayList<Pair<Double, Double>>()
            var y = 100.0
            repeat(r.between(1, 12)) {
                val hh = r.between(40.0, 78.0)
                val raise = r.between(0.0, hh - 21.0)
                val x1 = r.between(250.0, 450.0)
                boxes += rect(50.0, y, x1, y + 40)
                val gx = x1 + r.between(5.0, 25.0)
                boxes += rect(gx, y - raise, gx + r.between(60.0, 300.0), y - raise + hh)
                spec += hh to raise
                y += 140
            }
            FillIn(40.0, spec, boxes)
        },
        show = { "lines(height, raise)=${it.lines} boxes=${show(it.boxes)}" },
    ) { f ->
        val rows = ReadingOrder.order(f.boxes).flatten()
        val want = f.lines.indices.map { listOf(2 * it, 2 * it + 1) }
        ensure(rows == want) { "rows $rows" }
    }

    data class Img(val w: Int, val h: Int, val nw: Int, val nh: Int, val px: ByteArray) {
        override fun toString() = "Img(${w}x$h -> ${nw}x$nh, px=${px.map { it.toInt() and 0xFF }})"
    }

    @Test
    fun resizeKeepsSizeRangeConstantsAndIdentity() = Prop.forAll(
        "PilResize: nw*nh bytes, every value within the input's range, constant stays constant, same size is a copy (1xN included)",
        gen = { r ->
            val w = if (r.chance(0.2)) 1 else r.between(1, 40)
            val h = if (r.chance(0.2)) 1 else r.between(1, 40)
            val nw = if (r.chance(0.15)) w else r.between(1, 40)
            val nh = if (r.chance(0.15)) h else r.between(1, 40)
            val c = r.nextInt(256)
            val constant = r.chance(0.2)
            Img(w, h, nw, nh, ByteArray(w * h) { (if (constant) c else r.nextInt(256)).toByte() })
        },
    ) { img ->
        val out = PilResize.resize(img.px, img.w, img.h, img.nw, img.nh)!!
        ensure(out.size == img.nw * img.nh) { "size ${out.size}" }
        val vals = img.px.map { it.toInt() and 0xFF }
        val lo = vals.min(); val hi = vals.max()
        ensure(out.all { (it.toInt() and 0xFF) in lo..hi }) { "value outside $lo..$hi: ${out.map { it.toInt() and 0xFF }}" }
        if (img.nw == img.w && img.nh == img.h) ensure(out.contentEquals(img.px) && out !== img.px) { "not a copy" }
    }

    @Test
    fun detectionSizeIsAMultipleOf32NeverUpscaledAndWithinTheLongSide() = Prop.forAll(
        "detSize: multiples of 32, at least 32, long side <= 1600 (+16 rounding), never above the page (+16 rounding)",
        gen = { r -> (if (r.chance(0.2)) 1 else r.between(1, 30_000)) to (if (r.chance(0.2)) 1 else r.between(1, 30_000)) },
    ) { (w, h) ->
        val (nw, nh) = PaddlePipeline.detSize(w, h)
        ensure(nw % 32 == 0 && nh % 32 == 0 && nw >= 32 && nh >= 32) { "$nw x $nh" }
        ensure(max(nw, nh) <= PaddlePipeline.DET_LONG_SIDE + 16) { "$nw x $nh over the long side" }
        ensure(nw <= max(32, w + 16) && nh <= max(32, h + 16)) { "$nw x $nh upscales $w x $h" }
    }

    data class Crop(val pw: Int, val ph: Int, val quad: DoubleArray, val seed: Long) {
        override fun toString() = "Crop(page=${pw}x$ph, quad=${quad.toList()}, seed=$seed)"
    }

    @Test
    fun sampledCropsStayInRangeForAnyBoxInsideThePage() = Prop.forAll(
        "BoxSampler: any quad inside the page (degenerate, rotated, 1xN pages) samples without error into [-1, 1], width 1..3200",
        gen = { r ->
            val pw = if (r.chance(0.2)) 1 else r.between(1, 300)
            val ph = if (r.chance(0.2)) 1 else r.between(1, 300)
            fun x() = if (r.chance(0.1)) r.pick(listOf(0.0, pw.toDouble())) else r.between(0.0, pw.toDouble())
            fun y() = if (r.chance(0.1)) r.pick(listOf(0.0, ph.toDouble())) else r.between(0.0, ph.toDouble())
            Crop(pw, ph, DoubleArray(8) { if (it % 2 == 0) x() else y() }, r.nextLong())
        },
    ) { c ->
        val r = SplittableRandom(c.seed)
        val gray = ByteArray(c.pw * c.ph) { r.nextInt(256).toByte() }
        val box = TextBox(c.quad, 0.9)
        val w = BoxSampler.width(box)
        ensure(w in 1..BoxSampler.MAX_WIDTH) { "width $w" }
        val dst = FloatArray(BoxSampler.HEIGHT * w) { Float.NaN }
        BoxSampler.sample(gray, c.pw, c.ph, box, dst, 0, w)
        ensure(dst.all { it in -1f..1f }) { "values outside [-1, 1] or unwritten" }
    }

    data class Map2(val w: Int, val h: Int, val pageW: Int, val pageH: Int, val maxBoxes: Int, val prob: FloatArray) {
        override fun toString() = "Map2(${w}x$h, page=${pageW}x$pageH, maxBoxes=$maxBoxes, prob=${prob.toList()})"
    }

    @Test
    fun detectedBoxesLieInsideThePageAndRespectTheCap() = Prop.forAll(
        "DbPostProcessor.boxes: any map (1xN included) gives at most maxBoxes boxes, corners inside the page, scores >= BOX_THRESH",
        gen = { r ->
            val w = if (r.chance(0.2)) 1 else r.between(1, 48)
            val h = if (r.chance(0.2)) 1 else r.between(1, 48)
            val prob = FloatArray(w * h)
            repeat(r.between(0, 8)) {
                val x0 = r.nextInt(w); val y0 = r.nextInt(h); val x1 = minOf(w, x0 + r.between(1, 20)); val y1 = minOf(h, y0 + r.between(1, 8))
                val v = r.between(0.2, 1.0).toFloat()
                for (y in y0 until y1) for (x in x0 until x1) prob[y * w + x] = v
            }
            if (r.chance(0.2)) for (i in prob.indices) prob[i] = r.nextDouble().toFloat()
            Map2(w, h, r.between(1, 3000), r.between(1, 3000), r.between(0, 6), prob)
        },
    ) { m ->
        val out = DbPostProcessor.boxes(m.prob, m.w, m.h, m.pageW, m.pageH, m.w.toDouble() / m.pageW, m.h.toDouble() / m.pageH, m.maxBoxes)!!
        ensure(out.size <= m.maxBoxes) { "${out.size} boxes" }
        for (b in out) {
            ensure((0 until 4).all { b.quad[2 * it] in 0.0..m.pageW.toDouble() && b.quad[2 * it + 1] in 0.0..m.pageH.toDouble() }) { "outside: ${b.quad.toList()}" }
            ensure(b.score >= DbPostProcessor.BOX_THRESH && b.score <= 1.0) { "score ${b.score}" }
        }
    }
}
