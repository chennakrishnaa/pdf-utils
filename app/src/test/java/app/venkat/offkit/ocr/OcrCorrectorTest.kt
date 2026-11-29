package app.venkat.offkit.ocr

import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.ocr.OcrAlternative
import app.venkat.offkit.engine.ocr.OcrChar
import app.venkat.offkit.feature.ocr.OcrCorrector
import app.venkat.offkit.feature.ocr.OcrResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** [OcrCorrector]: the happy case, each guard (a to f), offsets, idempotence. Invented words only. */
class OcrCorrectorTest {
    private val d = OcrMarkKind.DOUBTFUL

    /**
     * A doubtful mark over [word] at [start] of a text: every character read at 0.99 with no
     * alternatives, except those in [low]: position to (own probability, alternatives).
     */
    private fun doubt(start: Int, word: String, low: Map<Int, Pair<Float, List<Pair<String, Float>>>>): OcrMark {
        val chars = word.mapIndexed { i, c ->
            val l = low[i]
            if (l == null) OcrChar(c.toString(), 0.99f, emptyList())
            else OcrChar(c.toString(), l.first, l.second.map { OcrAlternative(it.first, it.second) })
        }
        return OcrMark(start, start + word.length, d, chars = chars)
    }

    private fun anchors(vararg a: String) = OcrCorrector.anchorSet(a.toList())

    private fun one(text: String, mark: OcrMark, anchors: Set<String>) = OcrCorrector.correctPage(text, listOf(mark), anchors)

    private fun assertUnchanged(text: String, mark: OcrMark, anchors: Set<String>) {
        val (t, m) = one(text, mark, anchors)
        assertEquals(text, t)
        assertEquals(listOf(mark), m)
    }

    @Test
    fun oneWrongLetterIsCorrectedFromAnAnchorOnAnotherPageKeepingTheReadingsCase() {
        // Page 1 has "quimdle" doubtful (its 'm' at 0.3, 'n' the alternative); page 2 read "QUINDLE" clearly.
        val page1 = "The quimdle ran."
        val mark = doubt(4, "quimdle", mapOf(3 to (0.3f to listOf("n" to 0.6f, "r" to 0.05f))))
        val result = OcrResult(listOf(page1, "QUINDLE again"), listOf(1, 2), 0, false, marks = listOf(listOf(mark)))
        val out = OcrCorrector.correct(result, anchors("QUINDLE", "again"))
        assertEquals("The quindle ran.", out.pages[0])
        assertEquals(listOf(OcrMark(4, 11, OcrMarkKind.CORRECTED, original = "quimdle")), out.marks[0])
        assertEquals("QUINDLE again", out.pages[1])
        assertSame(result.pages[1], out.pages[1])
        assertEquals(listOf(OcrCorrector.Correction("quimdle", "quindle")), out.filtered.corrections)
        // The text shared by both views stays one object, corrected once.
        assertSame(out.pages, out.fullPages)
    }

    @Test
    fun aWordWithADigitIsNeverTouched() { // a
        assertUnchanged("x qu1ndle", doubt(2, "qu1ndle", mapOf(2 to (0.3f to listOf("i" to 0.6f)))), anchors("quindle"))
    }

    @Test
    fun aThreeLetterWordIsNotCorrected() { // a
        assertUnchanged("a zop b", doubt(2, "zop", mapOf(1 to (0.3f to listOf("a" to 0.6f)))), anchors("zap"))
    }

    @Test
    fun aReadingThatIsItselfAnAnchorIsLeft() { // b
        assertUnchanged("quimdle", doubt(0, "quimdle", mapOf(3 to (0.3f to listOf("n" to 0.6f)))), anchors("Quimdle", "quindle"))
    }

    @Test
    fun twoSubstitutionsAreNotMade() { // c
        val m = doubt(0, "quimdlo", mapOf(3 to (0.3f to listOf("n" to 0.6f)), 6 to (0.3f to listOf("e" to 0.6f))))
        assertUnchanged("quimdlo", m, anchors("quindle"))
    }

    @Test
    fun anInsertionIsNotMade() { // c
        // "quidle" lacks a letter of "quindle": no same-length substitution reaches it.
        val m = doubt(0, "quidle", mapOf(3 to (0.3f to listOf("n" to 0.6f, "nd" to 0.3f))))
        assertUnchanged("quidle", m, anchors("quindle"))
    }

    @Test
    fun aConfidentLetterIsNotReplaced() { // d
        // 'm' was read at 0.9 (sure); the unsure letter is the 'e', whose alternative leads nowhere.
        val m = doubt(0, "quimdle", mapOf(3 to (0.9f to listOf("n" to 0.08f)), 6 to (0.3f to listOf("a" to 0.6f))))
        assertUnchanged("quimdle", m, anchors("quindle"))
    }

    @Test
    fun anAlternativeNotSentIsNotUsed() { // c
        val m = doubt(0, "quimdle", mapOf(3 to (0.3f to listOf("r" to 0.6f))))
        assertUnchanged("quimdle", m, anchors("quindle"))
    }

    @Test
    fun twoReachableAnchorsMeanNoCorrection() { // e
        val samePlace = doubt(0, "quimdle", mapOf(3 to (0.3f to listOf("n" to 0.4f, "x" to 0.3f))))
        assertUnchanged("quimdle", samePlace, anchors("quindle", "quixdle"))
        val twoPlaces = doubt(0, "quimdle", mapOf(3 to (0.3f to listOf("n" to 0.4f)), 0 to (0.3f to listOf("g" to 0.4f))))
        assertUnchanged("quimdle", twoPlaces, anchors("quindle", "guimdle"))
        // The same anchor in two letter cases is one anchor.
        val cases = doubt(0, "quimdle", mapOf(3 to (0.3f to listOf("n" to 0.4f, "N" to 0.3f))))
        assertEquals("quindle", one("quimdle", cases, anchors("quindle")).first)
    }

    @Test
    fun aWordReadOnlyDoubtfullyElsewhereIsNoAnchor() { // f
        // Page 2 holds "quindle" only as a doubtful word: the engine sends no anchor for it.
        val m1 = doubt(0, "quimdle", mapOf(3 to (0.3f to listOf("n" to 0.6f))))
        val m2 = doubt(0, "quindle", mapOf(1 to (0.3f to listOf("a" to 0.6f))))
        val result = OcrResult(listOf("quimdle", "quindle"), listOf(1, 2), 0, false, marks = listOf(listOf(m1), listOf(m2)))
        assertSame(result, OcrCorrector.correct(result, anchors()))
        assertSame(result, OcrCorrector.correct(result, anchors("other")))
    }

    @Test
    fun severalCorrectionsOnOnePageKeepEveryOffset() {
        val text = "zorbel and quimdle near 12 wobbit end"
        val a = doubt(0, "zorbel", mapOf(1 to (0.2f to listOf("u" to 0.7f))))
        val b = doubt(11, "quimdle", mapOf(3 to (0.3f to listOf("n" to 0.6f))))
        val c = OcrMark(24, 26, d) // "12": no candidates, stays doubtful
        val e = doubt(27, "wobbit", mapOf(0 to (0.4f to listOf("h" to 0.5f))))
        val (t, marks) = OcrCorrector.correctPage(text, listOf(a, b, c, e), anchors("zurbel", "quindle", "hobbitz"))
        assertEquals("zurbel and quindle near 12 wobbit end", t)
        assertEquals(text.length, t.length)
        assertEquals(listOf(0 to 6, 11 to 18, 24 to 26, 27 to 33), marks.map { it.start to it.end })
        assertEquals(listOf(OcrMarkKind.CORRECTED, OcrMarkKind.CORRECTED, d, d), marks.map { it.kind })
        assertEquals(listOf("zurbel", "quindle", "12", "wobbit"), marks.map { t.substring(it.start, it.end) })
        assertEquals(listOf("zorbel", "quimdle", null, null), marks.map { it.original })
        // Idempotent: its own output changes nothing.
        val (t2, marks2) = OcrCorrector.correctPage(t, marks, anchors("zurbel", "quindle", "hobbitz"))
        assertEquals(t, t2)
        assertEquals(marks, marks2)
    }

    @Test
    fun bothViewsAreCorrectedAndTheResultIsIdempotent() {
        val m = doubt(0, "quimdle", mapOf(3 to (0.3f to listOf("n" to 0.6f))))
        val mFull = doubt(5, "quimdle", mapOf(3 to (0.3f to listOf("n" to 0.6f))))
        val result = OcrResult(
            listOf("quimdle x", "Quindle"), listOf(1, 2), 0, false,
            fullPages = listOf("zq ~ quimdle x", "Quindle"),
            marks = listOf(listOf(m), emptyList()),
            fullMarks = listOf(listOf(mFull), emptyList()),
        )
        val out = OcrCorrector.correct(result, anchors("Quindle"))
        assertEquals(listOf("quindle x", "Quindle"), out.pages)
        assertEquals(listOf("zq ~ quindle x", "Quindle"), out.fullPages)
        assertEquals(out.filtered.corrections, out.full.corrections)
        assertSame(out, OcrCorrector.correct(out, anchors("Quindle")))
    }
}
