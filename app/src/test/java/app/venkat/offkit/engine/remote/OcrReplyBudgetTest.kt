package app.venkat.offkit.engine.remote

import android.os.Bundle
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.PdfOcrText
import app.venkat.offkit.engine.ocr.OcrAlternative
import app.venkat.offkit.engine.ocr.OcrCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * FR-1: an OCR reply, written to a Parcel as the oneway callback carries it, never exceeds
 * [OcrLimits.MAX_REPLY_BYTES]; advisory data is dropped in the order anchors, candidates, the full
 * text's marks, the filtered text's marks; the units always arrive. Invented words only.
 */
@RunWith(RobolectricTestRunner::class)
class OcrReplyBudgetTest {
    private val d = OcrMarkKind.DOUBTFUL
    private val alts = listOf(OcrAlternative("o", 0.3f), OcrAlternative("e", 0.12f), OcrAlternative("c", 0.05f))

    /** [n] doubtful words of [len] letters, a word and a space apart, each with [uncertain] candidates of 3 alternatives. */
    private fun marks(n: Int, len: Int, uncertain: Int, shift: Int = 0, original: String? = null): List<OcrMark> = List(n) { i ->
        val start = i * (len + 1)
        val cands = List(uncertain) { k -> OcrCandidate((k * len / uncertain + shift) % len, "a", 0.41f, alts) }.distinctBy { it.at }.sortedBy { it.at }
        if (original != null) OcrMark(start, start + len, OcrMarkKind.CORRECTED, original = original) else OcrMark(start, start + len, d, candidates = cands)
    }

    /** [n] distinct invented letters-only anchors of [len] letters. */
    private fun anchors(n: Int, len: Int) = List(n) { i ->
        val sb = StringBuilder()
        var x = i
        repeat(len) { sb.append('a' + x % 26); x /= 26 }
        sb.toString()
    }

    private fun size(b: Bundle) = EngineWire.parcelSize(b)

    private fun check(name: String, v: PdfOcrText.Ok): Pair<Bundle, PdfOcrText.Ok> {
        val b = EngineWire.encodeOcr(v)
        val s = size(b)
        println("OcrReplyBudgetTest $name: ${s / 1024} KB (${s} bytes) of ${OcrLimits.MAX_REPLY_BYTES}")
        assertTrue("$name: $s bytes", s <= OcrLimits.MAX_REPLY_BYTES)
        val got = EngineWire.decodeOcr(b) as PdfOcrText.Ok
        assertEquals(v.units, got.units)
        assertEquals(v.fullUnits, got.fullUnits)
        assertEquals(v.truncated, got.truncated)
        return b to got
    }

    @Test
    fun theBudgetIsWellUnderTheOnewayLimit() {
        assertEquals(256 * 1024, OcrLimits.MAX_REPLY_BYTES)
    }

    @Test
    fun aPlausibleHardPageFitsWhole() {
        for (n in listOf(600, 1200)) {
            val units = n * 8
            val v = PdfOcrText.Ok(units, units, false, marks(n, 7, 4), marks(n, 7, 4), anchors(300, 8))
            val (_, got) = check("$n doubtful 7-letter words, both views, 300 anchors", v)
            if (n == 600) {
                // Within budget as it is: nothing dropped.
                assertEquals(v, got)
            } else {
                // Over the budget whole: anchors and candidates go, every mark stays.
                assertEquals(v.marks.map { it.copy(candidates = emptyList()) }, got.marks)
                assertEquals(v.fullMarks.map { it.copy(candidates = emptyList()) }, got.fullMarks)
            }
        }
    }

    @Test
    fun threeThousandLongAnchorsAreTruncatedNotFailed() {
        val v = PdfOcrText.Ok(100, 100, false, anchors = anchors(OcrLimits.MAX_ANCHORS, OcrLimits.MAX_ANCHOR_UNITS))
        val (_, got) = check("3000 anchors of 64 letters", v)
        assertTrue(got.anchors.size in 1 until OcrLimits.MAX_ANCHORS)
        // The anchors kept are the first ones, in order.
        assertEquals(v.anchors.subList(0, got.anchors.size), got.anchors)
    }

    @Test
    fun everythingAtTheCapsFitsAndKeepsTheText() {
        val n = OcrLimits.MAX_MARKS
        val len = OcrLimits.MAX_CANDIDATE_CHARS
        val units = n * (len + 1)
        // Different candidates in the two views, so neither is derived from the other.
        val v = PdfOcrText.Ok(units, units, true, marks(n, len, len), marks(n, len, len, shift = 1), anchors(OcrLimits.MAX_ANCHORS, OcrLimits.MAX_ANCHOR_UNITS))
        val (_, got) = check("everything at the caps", v)
        // Anchors and candidates went; the marks (without candidates) stayed.
        assertEquals(emptyList<String>(), got.anchors)
        assertEquals(v.marks.map { it.copy(candidates = emptyList()) }, got.marks)
        assertEquals(v.fullMarks.map { it.copy(candidates = emptyList()) }, got.fullMarks)
        // Marks with the longest originals in both views: the full view's marks go, then all.
        val o = "q".repeat(OcrLimits.MAX_MARK_ORIGINAL_UNITS)
        val heavy = PdfOcrText.Ok(units, units, false, marks(n, len, 0, original = o), marks(n, len, 0, original = o))
        val (_, h) = check("2000 corrected marks with 200-unit originals in both views", heavy)
        assertEquals(emptyList<OcrMark>(), h.fullMarks)
        assertTrue(h.marks.isEmpty() || h.marks == heavy.marks)
    }

    @Test
    fun aSmallPageLosesNothing() {
        val v = PdfOcrText.Ok(80, 90, false, marks(5, 7, 2), marks(5, 7, 2, shift = 1), anchors(40, 6))
        val b = EngineWire.encodeOcr(v)
        assertTrue(size(b) < 8 * 1024)
        assertEquals(v, EngineWire.decodeOcr(b))
    }

    @Test
    fun theDroppingOrderIsAnchorsThenCandidatesThenMarks() {
        val v = PdfOcrText.Ok(9600, 9600, false, marks(1200, 7, 4), marks(1200, 7, 4, shift = 1), anchors(2000, 20))
        val whole = size(EngineWire.fitOcr(v, Int.MAX_VALUE))
        val noAnchors = size(EngineWire.fitOcr(v.copy(anchors = emptyList()), Int.MAX_VALUE))
        val noCands = size(EngineWire.fitOcr(v.copy(anchors = emptyList(), marks = v.marks.map { it.copy(candidates = emptyList()) }, fullMarks = v.fullMarks.map { it.copy(candidates = emptyList()) }), Int.MAX_VALUE))
        fun at(budget: Int) = EngineWire.decodeOcr(EngineWire.fitOcr(v, budget).also { assertTrue(size(it) <= budget) }) as PdfOcrText.Ok
        // Room for some anchors: anchors are cut, candidates and marks all stay.
        val some = at((whole + noAnchors) / 2)
        assertTrue(some.anchors.isNotEmpty() && some.anchors.size < v.anchors.size)
        assertEquals(v.marks, some.marks)
        assertEquals(v.fullMarks, some.fullMarks)
        // No room for anchors at all, but for candidates: no anchors, everything else.
        val bare = at(noAnchors)
        assertEquals(emptyList<String>(), bare.anchors)
        assertEquals(v.marks, bare.marks)
        assertEquals(v.fullMarks, bare.fullMarks)
        // Room for marks only: no candidates anywhere.
        val plain = at(noCands)
        assertEquals(v.marks.map { it.copy(candidates = emptyList()) }, plain.marks)
        assertEquals(v.fullMarks.map { it.copy(candidates = emptyList()) }, plain.fullMarks)
        // Room for the filtered marks only, then none: the full view's marks go first.
        val half = at(noCands - 1)
        assertEquals(emptyList<OcrMark>(), half.fullMarks)
        assertEquals(v.marks.map { it.copy(candidates = emptyList()) }, half.marks)
        val none = at(512)
        assertEquals(PdfOcrText.Ok(9600, 9600, false), none)
    }
}
