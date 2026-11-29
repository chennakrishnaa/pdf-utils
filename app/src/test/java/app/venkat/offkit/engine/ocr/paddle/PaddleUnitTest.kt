package app.venkat.offkit.engine.ocr.paddle

import app.venkat.offkit.engine.JobControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The pipeline's pieces on hand-made inputs (no model). */
class PaddleUnitTest {
    /** Fills the rectangle centred at ([cx], [cy]), [w] x [h], rotated [deg] degrees, with [p]. */
    private fun rect(map: FloatArray, mw: Int, cx: Double, cy: Double, w: Double, h: Double, deg: Double, p: Float) {
        val a = Math.toRadians(deg); val c = cos(a); val s = sin(a)
        for (i in map.indices) {
            val x = i % mw + 0.5 - cx; val y = i / mw + 0.5 - cy
            val u = x * c + y * s; val v = -x * s + y * c
            if (abs(u) <= w / 2 && abs(v) <= h / 2) map[i] = p
        }
    }

    private fun box(x0: Double, y0: Double, x1: Double, y1: Double, slopeDy: Double = 0.0) =
        TextBox(doubleArrayOf(x0, y0, x1, y0 + slopeDy, x1, y1 + slopeDy, x0, y1), 0.9)

    // ---- DbPostProcessor ----

    @Test
    fun twoRectanglesOneRotated() {
        val w = 400; val h = 200
        val map = FloatArray(w * h)
        rect(map, w, 120.0, 50.0, 160.0, 16.0, 0.0, 0.9f)
        rect(map, w, 200.0, 140.0, 240.0, 16.0, 3.0, 0.8f)
        val boxes = DbPostProcessor.boxes(map, w, h, w * 2, h * 2, 0.5, 0.5, 100)!!
        assertEquals(2, boxes.size)
        val (a, b) = boxes
        assertEquals(0.9, a.score, 1e-6)
        assertEquals(0.8, b.score, 1e-6)
        // Axis-aligned one: 160 x 16, unclipped by d = 160*16*1.5/(2*176) = 10.9, then x2 to page.
        val d = 160.0 * 16 * 1.5 / (2 * 176)
        assertEquals((120 - 80 - d) * 2, a.x0, 1.5)
        assertEquals((120 + 80 + d) * 2, a.x1, 1.5)
        assertEquals((50 - 8 - d) * 2, a.y0, 1.5)
        // Rotated one: the top edge follows the 3 degree slope.
        val q = b.quad
        val ang = Math.toDegrees(atan2(q[3] - q[1], q[2] - q[0]))
        assertEquals(3.0, ang, 0.3)
        // Height: about 16 (a pixelised rotated edge adds up to ~2) plus 2 x the unclip distance, x2 to page.
        val d2 = 240.0 * 16 * 1.5 / (2 * 256)
        assertEquals((17 + 2 * d2) * 2, hypot(q[6] - q[0], q[7] - q[1]), 4.0)
    }

    @Test
    fun touchingComponentsMergeDiagonally() {
        val w = 10; val h = 10
        val map = FloatArray(w * h)
        // Two blocks meeting only at a corner, plus a U shape whose arms meet late (needs union).
        for (y in 0..2) for (x in 0..2) map[y * w + x] = 1f
        for (y in 3..5) for (x in 3..5) map[y * w + x] = 1f
        for (y in 0..3) { map[y * w + 7] = 1f; map[y * w + 9] = 1f }
        map[3 * w + 8] = 1f
        val labels = IntArray(w * h)
        assertEquals(2, DbPostProcessor.label(map, w, h, labels))
        assertEquals(labels[0], labels[5 * w + 5])
        assertEquals(labels[7], labels[9])
        assertTrue(labels[7] != labels[0])
        // Raster order of first pixel: the corner pair is 1.
        assertEquals(1, labels[0])
    }

    @Test
    fun weakTinyAndThresholdComponentsAreDropped() {
        val w = 100; val h = 60
        val map = FloatArray(w * h)
        rect(map, w, 30.0, 15.0, 40.0, 10.0, 0.0, 0.55f)   // score below 0.6
        rect(map, w, 80.0, 15.0, 2.0, 30.0, 0.0, 0.95f)    // 2 px wide: min side < 3
        rect(map, w, 50.0, 45.0, 60.0, 10.0, 0.0, 0.3f)    // not above the 0.3 threshold
        assertEquals(0, DbPostProcessor.boxes(map, w, h, w, h, 1.0, 1.0, 100)!!.size)
    }

    @Test
    fun boxCapAndCancellation() {
        val w = 200; val h = 200
        val map = FloatArray(w * h)
        for (r in 0 until 10) rect(map, w, 100.0, 10.0 + r * 20, 150.0, 8.0, 0.0, 0.9f)
        assertEquals(10, DbPostProcessor.boxes(map, w, h, w, h, 1.0, 1.0, 100)!!.size)
        val capped = DbPostProcessor.boxes(map, w, h, w, h, 1.0, 1.0, 4)!!
        assertEquals(4, capped.size)
        assertTrue(capped.zipWithNext().all { (a, b) -> a.y0 < b.y0 })
        assertNull(DbPostProcessor.boxes(map, w, h, w, h, 1.0, 1.0, 100) { true })
    }

    // ---- PilResize ----

    @Test
    fun resizeMatchesPillowOnRecordedPage() {
        val page = PaddleFixtures.gray("page.gray.gz")
        val want = PaddleFixtures.gray("det_resized.gray.gz")
        assertEquals(want.w to want.h, PaddlePipeline.detSize(page.w, page.h))
        val got = PilResize.resize(page.px, page.w, page.h, want.w, want.h)!!
        var diff = 0
        for (i in got.indices) if (got[i] != want.px[i]) diff++
        assertEquals("pixels differing from Pillow", 0, diff)
    }

    @Test
    fun detSizeRoundsHalfToEvenAndNeverUpscales() {
        assertEquals(800 to 384, PaddlePipeline.detSize(800, 400))       // 12.5 -> 12, as Python round()
        assertEquals(1600 to 1216, PaddlePipeline.detSize(4000, 3000))
        assertEquals(32 to 32, PaddlePipeline.detSize(1, 1))
        assertEquals(1600 to 32, PaddlePipeline.detSize(30000, 10))
    }

    // ---- BoxSampler ----

    @Test
    fun samplerReadsUprightAndTallBoxes() {
        val pw = 400; val ph = 300
        val gray = ByteArray(pw * ph) { if (it % pw < 200) 0 else 255.toByte() }
        // Upright box over the left (black) half: every value -1.
        val b = box(10.0, 10.0, 150.0, 40.0)
        val w = BoxSampler.width(b)
        assertEquals(224, w)
        val dst = FloatArray(48 * w)
        BoxSampler.sample(gray, pw, ph, b, dst, 0, w)
        assertTrue(dst.all { abs(it + 1f) < 1e-5 })
        // Tall box (f = 2) straddling the edge: left columns black, right white, mid grey near 0.
        val t = box(100.0, 0.0, 300.0, 299.0)
        val tw = BoxSampler.width(t)
        val td = FloatArray(48 * tw)
        BoxSampler.sample(gray, pw, ph, t, td, 0, tw)
        assertEquals(-1f, td[24 * tw], 1e-5f)
        assertEquals(1f, td[24 * tw + tw - 1], 1e-5f)
        // A very long line is capped.
        assertEquals(BoxSampler.MAX_WIDTH, BoxSampler.width(box(0.0, 0.0, 30000.0, 10.0)))
    }

    // ---- CtcDecoder ----

    @Test
    fun ctcDropsBlanksAndRepeats() {
        val labels = CtcDecoder.labels(listOf("a", "b", "c"))   // 0 blank, 1 a, 2 b, 3 c, 4 space
        assertEquals(5, labels.size)
        val c = 6   // one class beyond the labels: ignored
        val seq = intArrayOf(1, 1, 0, 1, 2, 2, 4, 3, 5, 3, 0, 0)
        val p = floatArrayOf(.9f, .5f, .99f, .8f, .7f, .95f, .6f, .85f, .9f, .75f, 1f, 1f)
        val data = FloatArray(seq.size * c)
        for (t in seq.indices) {
            for (k in 0 until c) data[t * c + k] = (1 - p[t]) / (c - 1)
            data[t * c + seq[t]] = p[t]
        }
        val d = CtcDecoder.decode(data, 0, seq.size, c, labels)
        // a a | blank | a | b b | space | c | (5 ignored) | c again after 5 -> emitted
        assertEquals("aab cc", d.text)
        assertEquals(listOf(.9f, .8f, .7f, .6f, .85f, .75f), d.probs.toList())
        assertEquals((.9 + .8 + .7 + .6 + .85 + .75) / 6, d.score, 1e-6)
        assertEquals(0.0, CtcDecoder.decode(FloatArray(c) { if (it == 0) 1f else 0f }, 0, 1, c, labels).score, 0.0)
    }

    // ---- ReadingOrder ----

    @Test
    fun twoColumnsReadColumnByColumn() {
        val boxes = ArrayList<TextBox>()
        for (r in 0 until 4) boxes.add(box(50.0, 100.0 + r * 30, 450.0, 120.0 + r * 30))    // left column
        for (r in 0 until 4) boxes.add(box(490.0, 100.0 + r * 30, 890.0, 120.0 + r * 30))   // right column, 40 px gutter
        boxes.add(box(50.0, 20.0, 890.0, 40.0))                                               // title across, 60 px above
        // Title first (widest gap is horizontal), then the gutter (40 >= line height 20) beats the 10 px row gaps;
        // each separated row is its own block.
        val blocks = ReadingOrder.order(boxes)
        assertEquals(listOf(8, 0, 1, 2, 3, 4, 5, 6, 7).map { listOf(listOf(it)) }, blocks)
    }

    @Test
    fun tableCellsStayInRows() {
        val boxes = ArrayList<TextBox>()
        for (r in 0 until 3) for (c in 0 until 3) boxes.add(box(100.0 + c * 300, 100.0 + r * 40, 160.0 + c * 300, 120.0 + r * 40))
        val rows = ReadingOrder.order(boxes).flatten()
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4, 5), listOf(6, 7, 8)), rows)
    }

    @Test
    fun skewedRowJoinsBySlope() {
        // One long skewed box and a short box further right on the same skewed baseline: one row.
        val a = box(0.0, 100.0, 400.0, 120.0, slopeDy = 21.0)
        val b = box(380.0, 121.0, 420.0, 141.0)
        // overlapping vertically, so no cut; slope-corrected centre of b is within half a height
        assertEquals(listOf(listOf(listOf(0, 1))), ReadingOrder.order(listOf(a, b)))
        assertTrue(ReadingOrder.order(emptyList()).isEmpty())
    }

    // ---- ReadingOrder.paragraphStarts ----

    private fun starts(boxes: List<TextBox>) =
        ReadingOrder.paragraphStarts(boxes, ReadingOrder.order(boxes).flatten()).toList()

    @Test
    fun looselySpacedLinesAreOneParagraphThoughEachIsABlock() {
        // Line height 20, pitch 30: a 10 px gap between rows, so XY-cut makes every row a block.
        val boxes = (0 until 5).map { r -> box(50.0, 100.0 + r * 30, 450.0, 120.0 + r * 30) }
        assertEquals(5, ReadingOrder.order(boxes).size)
        assertEquals(listOf(false, false, false, false, false), starts(boxes))
    }

    @Test
    fun aPitchWellOverTheMedianStartsAParagraph() {
        // Line height 20, pitch 30; then a pitch of 50 (1.67x the median, gap 30 >= 10): a break.
        val ys = listOf(100.0, 130.0, 160.0, 210.0, 240.0, 270.0)
        assertEquals(listOf(false, false, false, true, false, false), starts(ys.map { y -> box(50.0, y, 450.0, y + 20) }))
        // A pitch of 39 (1.3x the median) is no break.
        val near = listOf(100.0, 130.0, 160.0, 199.0, 229.0)
        assertEquals(listOf(false, false, false, false, false), starts(near.map { y -> box(50.0, y, 450.0, y + 20) }))
        // Double-spaced text (pitch 60) with one empty line more (pitch 90): only that is a break.
        val dbl = listOf(100.0, 160.0, 220.0, 310.0, 370.0)
        assertEquals(listOf(false, false, false, true, false), starts(dbl.map { y -> box(50.0, y, 450.0, y + 20) }))
    }

    @Test
    fun withFewRowsOnlyALargeGapStartsAParagraph() {
        // Two rows: the only pitch is the median. A 30 px gap between 20 px rows is no break...
        val near = listOf(box(50.0, 100.0, 450.0, 120.0), box(50.0, 150.0, 450.0, 170.0))
        assertEquals(listOf(false, false), starts(near))
        // ...(a 40 px row over a 20 px one is a heading: a break by height, not by the gap)...
        val heading = listOf(box(50.0, 100.0, 450.0, 140.0), box(50.0, 170.0, 450.0, 190.0))
        assertEquals(listOf(false, true), starts(heading))
        // ...a gap of more than 1.5 line heights is.
        val far = listOf(box(50.0, 100.0, 450.0, 120.0), box(50.0, 151.0, 450.0, 171.0))
        assertEquals(listOf(false, true), starts(far))
    }

    @Test
    fun aColumnChangeStartsAParagraph() {
        val boxes = ArrayList<TextBox>()
        for (r in 0 until 3) boxes.add(box(50.0, 100.0 + r * 30, 450.0, 120.0 + r * 30))
        for (r in 0 until 3) boxes.add(box(490.0, 100.0 + r * 30, 890.0, 120.0 + r * 30))
        assertEquals(listOf(false, false, false, true, false, false), starts(boxes))
        // Rows that do not overlap horizontally, even going down, are a new column or block.
        val apart = listOf(box(50.0, 100.0, 200.0, 120.0), box(300.0, 130.0, 450.0, 150.0))
        assertEquals(listOf(false, true), ReadingOrder.paragraphStarts(apart, listOf(listOf(0), listOf(1))).toList())
    }

    @Test
    fun skewDoesNotAddAGap() {
        // A 2 degree page: long rows whose axis-aligned extents overlap; pitch 30 along the slope.
        val dy = 400 * Math.tan(Math.toRadians(2.0))
        val boxes = (0 until 4).map { r -> box(50.0, 100.0 + r * 30, 450.0, 120.0 + r * 30, slopeDy = dy) }
        val rows = boxes.indices.map { listOf(it) }
        assertEquals(listOf(false, false, false, false), ReadingOrder.paragraphStarts(boxes, rows).toList())
        assertTrue(ReadingOrder.paragraphStarts(emptyList(), emptyList()).isEmpty())
        assertEquals(listOf(false), ReadingOrder.paragraphStarts(boxes, listOf(listOf(0))).toList())
    }

    /** Rows of one column at [x0]..[x1]: each (height, empty space above it) in pixels, from y = 100. */
    private fun column(spec: List<Pair<Double, Double>>, x0: Double = 50.0, x1: Double = 450.0): List<TextBox> {
        var y = 100.0
        return spec.map { (h, above) -> y += above; box(x0, y, x1, y + h).also { y += h } }
    }

    @Test
    fun aHeadingAboveBodyTextStartsAParagraphThoughTheGapIsSmall() {
        // REVIEW.md PD-6: a 60 px heading 20 px above 40 px body lines with a pitch of 50. The
        // heading's pitch (70) is not over 1.4x the median and its gap (20) is under 0.5 x 60.
        val boxes = column(listOf(60.0 to 0.0) + List(5) { 40.0 to if (it == 0) 20.0 else 10.0 })
        assertEquals(listOf(false, true, false, false, false, false), starts(boxes))
    }

    @Test
    fun aHeadingAfterBodyTextStartsAParagraphAndSoDoesTheBodyBelowIt() {
        val boxes = column(List(4) { 40.0 to 10.0 } + listOf(60.0 to 20.0) + List(2) { 40.0 to if (it == 0) 20.0 else 10.0 })
        assertEquals(listOf(false, false, false, false, true, true, false), starts(boxes))
    }

    @Test
    fun aOneLineParagraphBetweenHeadings() {
        val boxes = column(listOf(60.0 to 0.0, 40.0 to 20.0, 60.0 to 20.0) + List(3) { 40.0 to if (it == 0) 20.0 else 10.0 })
        assertEquals(listOf(false, true, true, true, false, false), starts(boxes))
    }

    @Test
    fun bodyLinesWithTenPercentHeightNoiseStayOneParagraph() {
        // 40 px +-10 %, pitch about 50, including a first line smaller than the next (36 then 44)
        // and the largest neighbour ratio 44 / 36 = 1.22.
        val hs = listOf(36.0, 44.0, 38.0, 42.0, 40.0, 44.0, 36.0, 43.0, 37.0, 41.0)
        val boxes = column(hs.mapIndexed { k, h -> h to if (k == 0) 0.0 else 10.0 })
        assertEquals(List(hs.size) { false }, starts(boxes))
        // Same on a page of two such rows (no median: the rows are compared with each other).
        assertEquals(listOf(false, false), starts(column(listOf(36.0 to 0.0, 44.0 to 10.0))))
        // One tall box in a row of three does not make the row taller (median of its boxes): the
        // second row (y 146 to 190) gets a 64 px box and another 44 px one.
        val withTallBox = boxes + box(460.0, 136.0, 480.0, 200.0) + box(490.0, 146.0, 600.0, 190.0)
        val rows = ReadingOrder.order(withTallBox).flatten()
        assertEquals(hs.size, rows.size)
        assertEquals(List(hs.size) { false }, ReadingOrder.paragraphStarts(withTallBox, rows).toList())
    }

    @Test
    fun twoColumnsWithNoisyHeightsBreakOnlyAtTheColumnChange() {
        val hs = listOf(18.0, 22.0, 19.0, 21.0)
        val boxes = hs.mapIndexed { r, h -> box(50.0, 100.0 + r * 30, 450.0, 100.0 + r * 30 + h) } +
            hs.reversed().mapIndexed { r, h -> box(490.0, 100.0 + r * 30, 890.0, 100.0 + r * 30 + h) }
        assertEquals((0 until 8).toList(), ReadingOrder.order(boxes).flatten().flatten())
        assertEquals(listOf(false, false, false, false, true, false, false, false), starts(boxes))
        // A heading on top of each column: the column change, and the body after each heading.
        val headed = column(listOf(60.0 to 0.0) + List(3) { 40.0 to if (it == 0) 20.0 else 10.0 }) +
            column(listOf(60.0 to 0.0) + List(3) { 40.0 to if (it == 0) 20.0 else 10.0 }, 500.0, 900.0)
        assertEquals((0 until 8).toList(), ReadingOrder.order(headed).flatten().flatten())
        assertEquals(listOf(false, true, false, false, true, true, false, false), starts(headed))
    }

    // ---- ReadingOrder: rows by vertical overlap (F2) ----

    @Test
    fun aFillInLineIsOneRowWithTheLeadInFirst() {
        // A printed lead-in (40 px) and a handwritten word 60 px tall whose centre is 27 px higher:
        // centres more than half the smaller height apart, so the prototype's rule made the
        // handwritten word a row of its own, before the lead-in. They overlap by 23 px (> 20).
        val lead = box(50.0, 200.0, 400.0, 240.0)
        val word = box(430.0, 163.0, 700.0, 223.0)
        val of = box(730.0, 200.0, 780.0, 240.0)
        assertEquals(listOf(listOf(0, 1, 2)), ReadingOrder.order(listOf(lead, word, of)).flatten())
        // Several handwritten words written above the line, the first one the highest (its
        // centre 27.5 px above the lead-in's, against a tolerance of 18.5 px from its height):
        // measured against the row's box of median height, the lead-in joins.
        val line = listOf(
            box(88.0, 501.0, 395.0, 541.0),                                  // printed lead-in
            box(512.0, 475.0, 654.0, 512.0), box(668.0, 478.0, 761.0, 511.0), // handwritten, raised
            box(1023.0, 489.0, 1164.0, 537.0), box(1141.0, 484.0, 1282.0, 526.0), box(1272.0, 492.0, 1478.0, 541.0),
        )
        assertEquals(listOf(listOf(0, 1, 2, 3, 4, 5)), ReadingOrder.order(line).flatten())
        assertEquals(listOf(false), starts(line))
    }

    /** Lines of [n] boxes 150 px wide, 20 px apart, heights alternating 36 and 44 around [h] = 40, from y = 100. */
    private fun lines(rows: Int, n: Int, pitch: Double, skewDeg: Double = 0.0): List<TextBox> {
        val t = Math.tan(Math.toRadians(skewDeg))
        return (0 until rows).flatMap { r ->
            (0 until n).map { c ->
                val x = 50.0 + c * 170
                val hh = if ((r + c) % 2 == 0) 36.0 else 44.0
                val y = 100.0 + r * pitch + (40 - hh) / 2 + x * t
                box(x, y, x + 150, y + hh, slopeDy = 150 * t)
            }
        }
    }

    @Test
    fun consecutiveLinesNeverMerge() {
        for (leading in listOf(1.0, 1.2, 1.5)) {
            val boxes = lines(8, 6, 40 * leading)
            val rows = ReadingOrder.order(boxes).flatten()
            assertEquals("leading $leading", (0 until 8).map { r -> (0 until 6).map { r * 6 + it } }, rows)
            assertEquals("leading $leading", List(8) { false }, ReadingOrder.paragraphStarts(boxes, rows).toList())
        }
    }

    @Test
    fun aPageSkewedByTwoDegreesKeepsItsRows() {
        // 20 rows x 6 boxes, pitch 60: across the row the line drifts by 30 px, half a pitch, so
        // the axis-aligned extents of neighbouring rows overlap and XY-cut finds no gap.
        for (deg in listOf(2.0, -2.0)) {
            val boxes = lines(20, 6, 60.0, deg)
            assertEquals(1, ReadingOrder.order(boxes).size)
            assertEquals("$deg degrees", (0 until 20).map { r -> (0 until 6).map { r * 6 + it } }, ReadingOrder.order(boxes).flatten())
        }
    }

    @Test
    fun aTallBoxSpanningTwoLinesDoesNotMergeThem() {
        // Two lines of four boxes (40 px, pitch 50) beside a large initial covering both (90 px),
        // and beside a stamp whose top lies above the first line (its centre at that line's foot).
        val text = (0 until 2).flatMap { r -> (0 until 4).map { c -> box(160.0 + c * 170, 100.0 + r * 50, 310.0 + c * 170, 140.0 + r * 50) } }
        for (tall in listOf(box(50.0, 100.0, 140.0, 190.0), box(50.0, 70.0, 140.0, 210.0))) {
            val boxes = text + tall
            val rows = ReadingOrder.order(boxes).flatten()
            assertEquals(boxes.indices.toList(), rows.flatten().sorted())
            assertTrue(rows.toString(), rows.none { r -> r.any { it in 0..3 } && r.any { it in 4..7 } })
            assertTrue(rows.toString(), listOf(0, 1, 2, 3) in rows.map { r -> r.filter { it < 8 } })
            assertTrue(rows.toString(), listOf(4, 5, 6, 7) in rows.map { r -> r.filter { it < 8 } })
        }
    }

    @Test
    fun aSmallBoxBesideAMuchTallerOneKeepsItsOwnRow() {
        // A logo's caption 30 px tall beside a title 75 px tall, its centre 28 px above the title's:
        // it overlaps the title by 24 px (more than half its own height), but the title is over
        // twice as tall, so only the centre rule applies, and it fails.
        val boxes = listOf(box(50.0, 100.0, 300.0, 140.0), box(50.0, 145.0, 300.0, 175.0), box(800.0, 151.0, 1300.0, 226.0))
        assertEquals(listOf(listOf(0), listOf(1), listOf(2)), ReadingOrder.order(boxes).flatten())
    }

    @Test
    fun aLoneTallBoxInRunningTextIsNoHeading() {
        // Body rows 40 px, pitch 50, 400 px wide; the fourth row is one box 1.4 times as tall:
        // over HEADING_HEIGHT_RATIO, under LONE_BOX_HEADING_RATIO.
        fun page(fourth: TextBox) = (0 until 7).map { r -> if (r == 3) fourth else box(50.0, 100.0 + r * 50, 450.0, 140.0 + r * 50) }
        assertEquals(List(7) { false }, starts(page(box(50.0, 242.0, 450.0, 298.0))))
        // A handwritten word on a row of its own: one narrow box, off the centre, 1.6 times as tall.
        assertEquals(List(7) { false }, starts(page(box(50.0, 238.0, 150.0, 302.0))))
    }

    @Test
    fun aRealHeadingStillBreaks() {
        fun page(fourth: List<TextBox>) =
            (0 until 3).map { r -> box(50.0, 100.0 + r * 50, 450.0, 140.0 + r * 50) } + fourth +
                (4 until 7).map { r -> box(50.0, 100.0 + r * 50, 450.0, 140.0 + r * 50) }
        val brk = List(7) { it == 3 || it == 4 }
        // A wide heading of one box, 1.5 times the body.
        assertEquals(brk, starts(page(listOf(box(50.0, 240.0, 450.0, 300.0)))))
        // A heading of three boxes, each 1.4 times the body (the row's median).
        assertEquals(brk, starts(page(listOf(box(50.0, 242.0, 150.0, 298.0), box(170.0, 242.0, 300.0, 298.0), box(320.0, 242.0, 400.0, 298.0)))))
        // A short centred heading of one box, 1.6 times the body.
        assertEquals(brk, starts(page(listOf(box(200.0, 238.0, 300.0, 302.0)))))
    }

    @Test
    fun randomLayoutsComeOutExactlyOnceAndDeterministically() {
        val rnd = java.util.Random(11)
        repeat(2000) { n ->
            val boxes = (0 until 1 + rnd.nextInt(60)).map {
                val x = rnd.nextInt(1000).toDouble(); val y = rnd.nextInt(1000).toDouble()
                val w = if (rnd.nextInt(10) == 0) 0.0 else rnd.nextInt(400).toDouble()
                val h = if (rnd.nextInt(10) == 0) 0.0 else 5.0 + rnd.nextInt(if (rnd.nextInt(8) == 0) 300 else 60)
                box(x, y, x + w, y + h, slopeDy = (rnd.nextDouble() - 0.5) * w * 0.1)
            }
            val got = ReadingOrder.order(boxes)
            assertEquals("layout $n", boxes.indices.toList(), got.flatten().flatten().sorted())
            assertEquals("layout $n", got, ReadingOrder.order(boxes))
            val rows = got.flatten()
            assertEquals(rows.size, ReadingOrder.paragraphStarts(boxes, rows).size)
        }
    }

    // ---- ReadingOrder: deep layouts ----

    @Test
    fun columnsBelowManyEvenlySpacedRowsAreStillReadColumnByColumn() {
        // REVIEW.md PD-7: 50 full-width rows peel off one per cut; the two columns below them
        // (40 px gutter) used to fall into one leaf at the 40th cut and be merged line by line.
        val boxes = ArrayList<TextBox>()
        for (r in 0 until 50) boxes.add(box(50.0, 100.0 + r * 30, 890.0, 120.0 + r * 30))
        for (c in 0 until 2) for (r in 0 until 10) boxes.add(box(50.0 + c * 440, 1600.0 + r * 30, 450.0 + c * 440, 1620.0 + r * 30))
        val rows = ReadingOrder.order(boxes).flatten()
        assertEquals(boxes.indices.map { listOf(it) }, rows)
        assertEquals(List(70) { it == 60 }, ReadingOrder.paragraphStarts(boxes, rows).toList())
    }

    @Test
    fun aStaircaseOfMaxBoxesComesOutExactlyOnceInOrderAndFast() {
        val n = PaddlePipeline.MAX_BOXES
        // Each box 1 px below and right of the previous one: every cut peels off one box.
        val stair = (0 until n).map { i -> box(i * 3.0, i * 3.0, i * 3.0 + 2, i * 3.0 + 2) }
        // Two interleaved staircases going opposite ways across the page, and a shuffled input.
        val cross = (0 until n).map { i ->
            val x = if (i % 2 == 0) i * 3.0 else (n - i) * 3.0
            box(x, i * 3.0, x + 2, i * 3.0 + 2)
        }
        val shuffled = stair.shuffled(java.util.Random(7))
        for ((name, boxes) in listOf("stair" to stair, "cross" to cross, "shuffled" to shuffled)) {
            val t0 = System.nanoTime()
            val got = ReadingOrder.order(boxes).flatten().flatten()
            val ms = (System.nanoTime() - t0) / 1e6
            println("PaddleUnitTest reading order of a $name of $n boxes: %.0f ms".format(ms))
            assertEquals("$name: every box exactly once", boxes.indices.toList(), got.sorted())
            assertEquals("$name: deterministic", got, ReadingOrder.order(boxes).flatten().flatten())
            assertTrue("$name took $ms ms", ms < 10_000)
            // Top to bottom (the boxes do not overlap vertically).
            assertEquals(got.sortedBy { boxes[it].y0 }, got)
        }
    }

    // ---- PaddlePipeline ----

    private val dict = PaddleFixtures.dictionary()
    private val labels = CtcDecoder.labels(dict)
    private val zeroDet = PaddleInference { _, s -> PaddleTensor(FloatArray(s[2] * s[3]), intArrayOf(1, 1, s[2], s[3])) }

    @Test
    fun dictionaryHasTheEnglishModelsClasses() {
        assertEquals(436, dict.size)
        assertEquals(438, labels.size)
        assertFalse(dict.any { it.isEmpty() })
    }

    @Test
    fun whiteTinyAndWidePagesGiveNoLines() {
        val p = PaddlePipeline(zeroDet, { _, _ -> error("rec must not run") }, dict)
        assertTrue(p.recognize(ByteArray(300 * 200) { -1 }, 300, 200, JobControl.None).isEmpty())
        assertTrue(p.recognize(byteArrayOf(0), 1, 1, JobControl.None).isEmpty())
        assertTrue(p.recognize(ByteArray(30000 * 8) { -1 }, 30000, 8, JobControl.None).isEmpty())
        // A det map full of text-like probability on a 1x1 page still does not crash.
        val full = PaddleInference { _, s -> PaddleTensor(FloatArray(s[2] * s[3]) { 0.9f }, intArrayOf(1, 1, s[2], s[3])) }
        val q = PaddlePipeline(full, PaddleFixtures.recReading(labels, "x"), dict)
        assertEquals("x", q.recognize(byteArrayOf(0), 1, 1, JobControl.None).single().words.single().text)
        assertEquals(1, q.recognize(ByteArray(30000 * 8), 30000, 8, JobControl.None).size)
    }

    @Test
    fun wordsCarryTheLineScoreAndARealGapStartsAParagraph() {
        // Two lines close together, then one far below: one paragraph break.
        val det = PaddleInference { _, s ->
            val m = FloatArray(s[2] * s[3])
            rect(m, s[3], 160.0, 40.0, 240.0, 10.0, 0.0, 0.9f)
            rect(m, s[3], 160.0, 60.0, 240.0, 10.0, 0.0, 0.9f)
            rect(m, s[3], 160.0, 200.0, 240.0, 10.0, 0.0, 0.9f)
            PaddleTensor(m, intArrayOf(1, 1, s[2], s[3]))
        }
        val lines = PaddlePipeline(det, PaddleFixtures.recReading(labels, "ab  cd", 0.8f), dict)
            .recognize(ByteArray(320 * 256) { -1 }, 320, 256, JobControl.None)
        assertEquals(3, lines.size)
        assertEquals(listOf(false, false, true), lines.map { it.newParagraph })
        for (l in lines) {
            assertEquals(listOf("ab", "cd"), l.words.map { it.text })
            assertTrue(l.words.all { abs(it.confidence - 80f) < 1e-3 })
        }
    }

    @Test
    fun cancellationStopsEarly() {
        var detCalls = 0; var recCalls = 0
        val det = PaddleInference { _, s ->
            detCalls++
            val m = FloatArray(s[2] * s[3])
            for (r in 0 until 10) rect(m, s[3], 160.0, 15.0 + r * 30, 240.0, 10.0, 0.0, 0.9f)
            PaddleTensor(m, intArrayOf(1, 1, s[2], s[3]))
        }
        val rec = PaddleFixtures.recReading(labels, "a").let { r -> PaddleInference { i, s -> recCalls++; r.run(i, s) } }
        val p = PaddlePipeline(det, rec, dict)
        val page = ByteArray(320 * 320) { -1 }
        assertTrue(p.recognize(page, 320, 320, PaddleFixtures.CancelAfter(0)).isEmpty())
        assertEquals(0, detCalls)
        assertEquals(10, p.recognize(page, 320, 320, JobControl.None).size)
        assertEquals(2, recCalls)   // 10 boxes, batches of 6
        recCalls = 0
        // Cancelled once the first batch has run: the second batch is never sent.
        var cancel = false
        val job = object : JobControl {
            override fun progress(done: Int, total: Int) {}
            override fun isCancelled() = cancel
        }
        val rec2 = PaddleInference { i, s -> recCalls++; cancel = true; rec.run(i, s) }
        assertTrue(PaddlePipeline(det, rec2, dict).recognize(page, 320, 320, job).isEmpty())
        assertEquals(2, recCalls)   // rec2 counted once, the wrapped rec once
    }
}
