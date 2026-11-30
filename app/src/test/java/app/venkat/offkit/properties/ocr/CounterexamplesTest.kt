package app.venkat.offkit.properties.ocr

import app.venkat.offkit.core.textexport.writeTxt
import app.venkat.offkit.engine.ocr.paddle.ReadingOrder
import app.venkat.offkit.engine.ocr.paddle.TextBox
import org.junit.Assert.assertEquals
import org.junit.Ignore
import org.junit.Test
import java.io.ByteArrayOutputStream

/** The minimal counterexamples the property tests found (docs/bugs/ocr-jobflow.md), as fixed examples. */
class CounterexamplesTest {
    private fun rect(x0: Double, y0: Double, x1: Double, y1: Double) = TextBox(doubleArrayOf(x0, y0, x1, y0, x1, y1, x0, y1), 0.9)

    /** NC-2: one full-width row, 15 px gap, two columns of two rows each with a 25 px row gap. */
    @Ignore("counterexample: NC-2")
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

    /** NC-1 probe: a lone high surrogate at the very end of the last page. */
    @Ignore("counterexample: NC-1")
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
