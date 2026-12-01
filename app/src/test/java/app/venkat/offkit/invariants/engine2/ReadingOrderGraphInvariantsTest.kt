package app.venkat.offkit.invariants.engine2

import app.venkat.offkit.engine.HostilePdf
import app.venkat.offkit.engine.ObjectGraph
import app.venkat.offkit.engine.PdfInputException
import app.venkat.offkit.engine.ocr.paddle.ReadingOrder
import app.venkat.offkit.engine.ocr.paddle.TextBox
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/** docs/invariants/engine-core-2.md: ReadingOrder (I3-16..I3-18) and ObjectGraph walks (I3-14). */
class ReadingOrderGraphInvariantsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun rect(x0: Double, y0: Double, x1: Double, y1: Double) = TextBox(doubleArrayOf(x0, y0, x1, y0, x1, y1, x0, y1), 0.9)

    /** Adversarial finite layouts: a coarse grid (many exact ties and touching extents), duplicates, zero-size and skewed boxes, columns, staircases. */
    private fun layout(r: Random): List<TextBox> {
        val n = r.nextInt(1, 120)
        val grid = if (r.nextBoolean()) 4.0 else 0.5
        fun c(max: Int) = (r.nextInt(max) * grid)
        val out = ArrayList<TextBox>()
        repeat(n) { k ->
            when (r.nextInt(6)) {
                0 -> out.add(rect(c(50), c(80), c(50) + c(40), c(80) + c(6))) // may be inverted: x1 < x0 is fine for min/max
                1 -> if (out.isNotEmpty()) out.add(out[r.nextInt(out.size)]) else out.add(rect(0.0, 0.0, 0.0, 0.0))
                2 -> { val x = c(40); val y = c(80); out.add(rect(x, y, x, y)) } // zero size
                3 -> { val y = k * 3.0; out.add(rect(k * 2.0, y, k * 2.0 + 30, y + 2.5)) } // staircase
                4 -> { // skewed quad
                    val x = c(40); val y = c(80); val d = r.nextDouble(-3.0, 3.0)
                    out.add(TextBox(doubleArrayOf(x, y, x + 40, y + d, x + 40, y + d + 8, x, y + 8), 0.8))
                }
                else -> { val col = r.nextInt(3) * 70.0; val y = c(60); out.add(rect(col, y, col + 60, y + 4)) }
            }
        }
        return out
    }

    /**
     * I3-16 and I3-18 (randomized backing of the argument): every index exactly once, no empty
     * block or row, and paragraphStarts runs on every block's rows (it would throw on an empty row).
     * Includes a run with the cut budget exhausted at once (cancelled), the other leaf path.
     */
    @Test
    fun i3_16_18_orderIsAPartitionWithNoEmptyRowsForFiniteBoxes() {
        val r = Random(1616)
        repeat(4000) { case ->
            val boxes = layout(r)
            for (cancel in listOf(false, true)) {
                val blocks = ReadingOrder.order(boxes) { cancel }
                val flat = blocks.flatten().flatten()
                assertEquals("case $case", boxes.indices.toList(), flat.sorted())
                assertTrue("case $case", blocks.all { b -> b.isNotEmpty() && b.all { it.isNotEmpty() } })
                for (b in blocks) assertEquals(b.size, ReadingOrder.paragraphStarts(boxes, b).size)
            }
        }
    }

    /**
     * I3-17 (was COUNTEREXAMPLE, fixed in G3): the order is a partition of the input for any
     * TextBox, NaN and infinite corners included. Such a box used to lie on neither side of a cut
     * and was dropped; now it is placed in a last block, one row each, in input order.
     */
    @Test
    fun i3_17_orderIsAPartitionForAnyTextBox() {
        val boxes = listOf(rect(0.0, 0.0, 10.0, 10.0), rect(0.0, 20.0, 10.0, 30.0), rect(0.0, Double.NaN, 10.0, 40.0))
        assertEquals(listOf(listOf(listOf(0)), listOf(listOf(1)), listOf(listOf(2))), ReadingOrder.order(boxes))
        val extremes = doubleArrayOf(
            Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.MAX_VALUE, -Double.MAX_VALUE, 1e300, -0.0,
        )
        val r = Random(1717)
        repeat(3000) { case ->
            val boxes = layout(r).map { b ->
                if (r.nextInt(4) != 0) b
                else TextBox(DoubleArray(8) { k -> if (r.nextInt(3) == 0) extremes[r.nextInt(extremes.size)] else b.quad[k] }, b.score)
            }
            for (cancel in listOf(false, true)) {
                val blocks = ReadingOrder.order(boxes) { cancel }
                assertEquals("case $case", boxes.indices.toList(), blocks.flatten().flatten().sorted())
                assertTrue("case $case", blocks.all { b -> b.isNotEmpty() && b.all { it.isNotEmpty() } })
                for (b in blocks) assertEquals(b.size, ReadingOrder.paragraphStarts(boxes, b).size)
            }
        }
    }

    // ------------------------------------------------------------------ I3-14

    private fun open(pdf: HostilePdf): PDFDocument {
        val f = File(tmp.root, "g-${System.nanoTime()}.pdf").apply { writeBytes(pdf.bytes()) }
        return Document.openDocument(f.absolutePath) as PDFDocument
    }

    /**
     * I3-14 (randomized backing of the argument): random object graphs full of cycles, self
     * references and shared children hung off one page's /Resources. checkPages ends, and since
     * it enters every object number at most once, it spends at most
     * 9 keys + 1 per indirect hop (<= objects) + 1 per entry of every entered container (each
     * container entered once) + the page's direct values. checkObjects ends with spent = objects +
     * all direct entries.
     */
    @Test
    fun i3_14_graphWalksEndAndEnterEachObjectOnce() {
        val r = Random(1414)
        repeat(150) { case ->
            val n = r.nextInt(1, 60)
            val first = 10
            val pdf = HostilePdf()
            pdf.add(1, "<</Type/Catalog/Pages 2 0 R>>")
            pdf.add(2, "<</Type/Pages/Kids[3 0 R]/Count 1>>")
            pdf.add(3, "<</Type/Page/Parent 2 0 R/MediaBox[0 0 100 100]/Resources $first 0 R>>")
            var entries = 0
            for (k in 0 until n) {
                val refs = List(r.nextInt(0, 6)) { "${first + r.nextInt(n)} 0 R" }
                entries += refs.size
                if (r.nextBoolean()) pdf.add(first + k, "[${refs.joinToString(" ")}]")
                else pdf.add(first + k, "<<${refs.mapIndexed { i, s -> "/K$i $s" }.joinToString("")}>>")
            }
            val doc = open(pdf)
            try {
                val b = ObjectGraph.Budget()
                ObjectGraph.checkPages(doc, b)
                // MediaBox is a direct 4-entry array: + 4. One hop per object number entered (<= n).
                assertTrue("case $case spent=${b.spent} n=$n entries=$entries", b.spent <= 9 + 4 + n + entries)
                val b2 = ObjectGraph.Budget()
                ObjectGraph.checkObjects(doc, b2)
                assertTrue("case $case", b2.spent <= doc.countObjects() + entries + 64)
            } catch (e: PdfInputException) {
                throw AssertionError("case $case refused", e)
            } finally {
                doc.destroy()
            }
        }
    }
}
