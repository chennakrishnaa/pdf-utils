package app.venkat.offkit.engine.remote

import android.os.Bundle
import app.venkat.offkit.engine.CtcEvidence
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.PdfOcrText
import app.venkat.offkit.ocr.CtcTestEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * FR-1 / F1: an OCR reply, written to a Parcel as the oneway callback carries it, never exceeds
 * [OcrLimits.MAX_REPLY_BYTES]; advisory data is dropped in the order anchors, CTC evidence (the
 * largest entries first), the full text's marks, the filtered text's marks; the units always
 * arrive. Invented words and hand-built matrices only.
 */
@RunWith(RobolectricTestRunner::class)
class OcrReplyBudgetTest {
    private val d = OcrMarkKind.DOUBTFUL

    /** An invented letters-only word of [len] letters, number [i], no two equal neighbours. */
    private fun word(i: Int, len: Int): String {
        val sb = StringBuilder()
        var x = i
        repeat(len) { k ->
            var c = 'a' + (x % 25)
            if (sb.isNotEmpty() && sb.last() == c) c = 'z'
            sb.append(c)
            x = x / 25 + k
        }
        return sb.toString()
    }

    private val cache = HashMap<String, CtcEvidence>()

    private fun ev(w: String) = cache.getOrPut(w) { CtcTestEvidence.evidence(CtcTestEvidence.matrix(w, mapOf(1 to (0.4 to listOf('o' to 0.1, 'e' to 0.05))))) }

    /** [n] doubtful words of [len] letters, a word and a space apart, each with its own evidence (2 steps a letter). */
    private fun marks(n: Int, len: Int, withEvidence: Boolean = true, shift: Int = 0, original: String? = null): List<OcrMark> = List(n) { i ->
        val start = i * (len + 1)
        if (original != null) OcrMark(start, start + len, OcrMarkKind.CORRECTED, original = original) else OcrMark(start, start + len, d, ctc = if (withEvidence) ev(word(i + shift, len)) else null)
    }

    private fun anchors(n: Int, len: Int) = List(n) { i ->
        val sb = StringBuilder()
        var x = i
        repeat(len) { sb.append('a' + x % 26); x /= 26 }
        sb.toString()
    }

    private fun size(b: Bundle) = EngineWire.parcelSize(b)

    private fun bare(ms: List<OcrMark>) = ms.map { it.copy(ctc = null) }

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
        val e = ev(word(1, 7))
        println("OcrReplyBudgetTest evidence of a 7-letter word: ${e.steps} steps, ${e.byteSize} bytes + ${e.labels.length} labels")
    }

    @Test
    fun aPlausibleHardPageFitsWhole() {
        for (n in listOf(300, 1200)) {
            val units = n * 8
            // The same words in both views (sent once), as when every doubtful word is in a kept line.
            val v = PdfOcrText.Ok(units, units, false, marks(n, 7), marks(n, 7), anchors(300, 8))
            val (_, got) = check("$n doubtful 7-letter words, both views, 300 anchors", v)
            if (n == 300) {
                assertEquals(v, got)
            } else {
                // Over the budget whole: anchors go, then the largest evidence entries; every mark stays.
                assertEquals(bare(v.marks), bare(got.marks))
                assertEquals(bare(v.fullMarks), bare(got.fullMarks))
                assertTrue(got.anchors.isEmpty())
                val kept = got.marks.count { it.ctc != null }
                println("OcrReplyBudgetTest 1200 words: evidence kept for $kept marks")
                assertTrue(kept in 1 until n)
            }
        }
    }

    @Test
    fun threeThousandLongAnchorsAreTruncatedNotFailed() {
        val v = PdfOcrText.Ok(100, 100, false, anchors = anchors(OcrLimits.MAX_ANCHORS, OcrLimits.MAX_ANCHOR_UNITS))
        val (_, got) = check("3000 anchors of 64 letters", v)
        assertTrue(got.anchors.size in 1 until OcrLimits.MAX_ANCHORS)
        assertEquals(v.anchors.subList(0, got.anchors.size), got.anchors)
    }

    @Test
    fun everythingAtTheCapsFitsAndKeepsTheText() {
        val n = OcrLimits.MAX_MARKS
        val len = OcrLimits.MAX_EVIDENCE_UNITS
        val units = n * (len + 1)
        // Different evidence in the two views, so nothing is shared.
        val v = PdfOcrText.Ok(units, units, true, marks(n, len), marks(n, len, shift = 7919), anchors(OcrLimits.MAX_ANCHORS, OcrLimits.MAX_ANCHOR_UNITS))
        val (_, got) = check("everything at the caps", v)
        assertEquals(emptyList<String>(), got.anchors)
        assertEquals(bare(v.marks), bare(got.marks))
        assertEquals(bare(v.fullMarks), bare(got.fullMarks))
        val o = "q".repeat(OcrLimits.MAX_MARK_ORIGINAL_UNITS)
        val heavy = PdfOcrText.Ok(units, units, false, marks(n, len, original = o), marks(n, len, original = o))
        val (_, h) = check("2000 corrected marks with 200-unit originals in both views", heavy)
        assertEquals(emptyList<OcrMark>(), h.fullMarks)
        assertTrue(h.marks.isEmpty() || h.marks == heavy.marks)
    }

    @Test
    fun aSmallPageLosesNothing() {
        val v = PdfOcrText.Ok(80, 90, false, marks(5, 7), marks(5, 7, shift = 1), anchors(40, 6))
        val b = EngineWire.encodeOcr(v)
        println("OcrReplyBudgetTest small page: ${size(b)} bytes")
        assertTrue(size(b) < 8 * 1024)
        assertEquals(v, EngineWire.decodeOcr(b))
    }

    @Test
    fun theDroppingOrderIsAnchorsThenEvidenceLongestFirstThenMarks() {
        // Words of 5 and of 12 letters alternate: the 12-letter words' evidence is the larger.
        val ms = List(1200) { i ->
            val len = if (i % 2 == 0) 5 else 12
            OcrMark(i * 13, i * 13 + len, d, ctc = ev(word(i, len)))
        }
        val v = PdfOcrText.Ok(15600, 15600, false, ms, ms, anchors(2000, 20))
        val whole = size(EngineWire.fitOcr(v, Int.MAX_VALUE))
        val noAnchors = size(EngineWire.fitOcr(v.copy(anchors = emptyList()), Int.MAX_VALUE))
        val noEvidence = size(EngineWire.fitOcr(v.copy(anchors = emptyList(), marks = bare(ms), fullMarks = bare(ms)), Int.MAX_VALUE))
        println("OcrReplyBudgetTest order: whole $whole, without anchors $noAnchors, without evidence $noEvidence bytes")
        fun at(budget: Int) = EngineWire.decodeOcr(EngineWire.fitOcr(v, budget).also { assertTrue(size(it) <= budget) }) as PdfOcrText.Ok
        val some = at((whole + noAnchors) / 2)
        assertTrue(some.anchors.isNotEmpty() && some.anchors.size < v.anchors.size)
        assertEquals(v.marks, some.marks)
        assertEquals(v.fullMarks, some.fullMarks)
        val noA = at(noAnchors)
        assertEquals(emptyList<String>(), noA.anchors)
        assertEquals(v.marks, noA.marks)
        // Room for part of the evidence: the 12-letter words lose theirs first, every 5-letter word keeps its own.
        val part = at((noAnchors + noEvidence) / 2)
        val longKept = part.marks.withIndex().count { (i, m) -> i % 2 == 1 && m.ctc != null }
        val shortKept = part.marks.withIndex().count { (i, m) -> i % 2 == 0 && m.ctc != null }
        println("OcrReplyBudgetTest order: half the evidence room keeps $shortKept of 600 short and $longKept of 600 long words' evidence")
        assertEquals(600, shortKept)
        assertTrue(longKept < 600)
        assertEquals(bare(v.marks), bare(part.marks))
        assertEquals(part.marks, part.fullMarks)
        val plain = at(noEvidence)
        assertEquals(bare(v.marks), plain.marks)
        assertEquals(bare(v.fullMarks), plain.fullMarks)
        val half = at(noEvidence - 1)
        assertEquals(emptyList<OcrMark>(), half.fullMarks)
        assertEquals(bare(v.marks), half.marks)
        assertEquals(PdfOcrText.Ok(15600, 15600, false), at(512))
    }
}
