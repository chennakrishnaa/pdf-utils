package app.venkat.offkit.properties.ocr

import app.venkat.offkit.core.textexport.writeTxt
import app.venkat.offkit.engine.ocr.paddle.ReadingOrder
import app.venkat.offkit.engine.ocr.paddle.TextBox
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

/** The minimal counterexamples the property tests found (docs/bugs/ocr-jobflow.md), as fixed examples. */
class CounterexamplesTest {
    private fun rect(x0: Double, y0: Double, x1: Double, y1: Double) = TextBox(doubleArrayOf(x0, y0, x1, y0, x1, y1, x0, y1), 0.9)

    /** NC-2: one full-width row, 15 px gap, two columns of two rows each with a 25 px row gap. */
    @Test
    fun nc2ColumnsUnderAFullWidthRowWithAWiderRowGap() {
        val boxes = listOf(
            rect(50.0, 50.0, 1100.0, 80.0), // 0 header
            rect(50.0, 95.0, 500.0, 125.0), // 1 left, row 1
            rect(620.0, 95.0, 1050.0, 125.0), // 2 right, row 1
            rect(50.0, 150.0, 500.0, 180.0), // 3 left, row 2
            rect(620.0, 150.0, 1050.0, 180.0), // 4 right, row 2
        )
        assertEquals(listOf(0, 1, 3, 2, 4), ReadingOrder.order(boxes).flatten().flatten())
    }

    /**
     * F1 review: the NC-2 fix must not take a right-aligned date beside a line of a single column
     * for a second column. A full width, then B (left part and a date at the right), then a short
     * line C, then D full width; ef8e433 read every case top to bottom ([0, 1, 2, 3, 4]); the first
     * NC-2 fix read the date after C ([0, 1, 3, 2, 4], "Memo to staff / Re: budget / 12 March").
     */
    @Test
    fun aRightAlignedDateBesideASingleColumnIsNotASecondColumn() {
        for (ab in listOf(10.0, 15.0)) for (bc in listOf(20.0, 40.0, 80.0)) {
            val yb = 80.0 + ab
            val yc = yb + 30 + bc
            val yd = yc + 30 + 12
            val boxes = listOf(
                rect(50.0, 50.0, 1100.0, 80.0), // 0 A, full width
                rect(50.0, yb, 300.0, yb + 30), // 1 B, left part
                rect(950.0, yb, 1100.0, yb + 30), // 2 B, the date
                rect(50.0, yc, 400.0, yc + 30), // 3 C, a short line
                rect(50.0, yd, 1100.0, yd + 30), // 4 D, full width
            )
            assertEquals("A-B $ab, B-C $bc", listOf(0, 1, 2, 3, 4), ReadingOrder.order(boxes).flatten().flatten())
        }
    }

    /** NC-1 (fixed): a lone high surrogate at the very end of the last page is written as `?`. */
    @Test
    fun nc1TrailingLoneHighSurrogateOfTheLastPage() {
        val out = ByteArrayOutputStream().also { writeTxt(listOf("a\uD83D"), it) }.toByteArray()
        assertEquals("a?", String(out, Charsets.UTF_8))
    }

    /** NC-1 probe: the same surrogate at the end of a page that is followed by another page. */
    @Test
    fun nc1LoneHighSurrogateBeforeThePageSeparator() {
        val out = ByteArrayOutputStream().also { writeTxt(listOf("a\uD83D", "b"), it) }.toByteArray()
        assertEquals("a?\n\nb", String(out, Charsets.UTF_8))
    }
}
