package app.venkat.offkit.properties.ocr

import app.venkat.offkit.engine.ocr.paddle.BoxSampler
import app.venkat.offkit.engine.ocr.paddle.DbPostProcessor
import app.venkat.offkit.engine.ocr.paddle.PaddlePipeline
import app.venkat.offkit.engine.ocr.paddle.PilResize
import app.venkat.offkit.engine.ocr.paddle.ReadingOrder
import app.venkat.offkit.engine.ocr.paddle.TextBox
import org.junit.Ignore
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

    @Ignore("counterexample: NC-2 (columns cut apart by a wider row gap than the gap under the full-width rows, see docs/bugs/ocr-jobflow.md)")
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
