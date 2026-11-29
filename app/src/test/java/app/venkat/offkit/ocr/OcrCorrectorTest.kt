package app.venkat.offkit.ocr

import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.ocr.OcrLine
import app.venkat.offkit.engine.ocr.OcrWord
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter
import app.venkat.offkit.feature.ocr.OcrCorrector
import app.venkat.offkit.feature.ocr.OcrResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The corrector by CTC rescoring (F1). Invented words and hand-built matrices only. */
class OcrCorrectorTest {
    private val d = OcrMarkKind.DOUBTFUL
    private val e = CtcTestEvidence

    private fun anchors(vararg a: String) = OcrCorrector.anchorSet(a.toList())

    private fun one(text: String, mark: OcrMark, anchors: Set<String>) = OcrCorrector.correctPage(text, listOf(mark), anchors)

    private fun assertUnchanged(text: String, mark: OcrMark, anchors: Set<String>) {
        val (t, m) = one(text, mark, anchors)
        assertSame(text, t)
        assertEquals(listOf(mark), m)
    }

    @Test
    fun constant() {
        assertEquals(5.0, OcrCorrector.MAX_CTC_GAP, 0.0)
    }

    @Test
    fun aGapOfThreeIsCorrectedAndOfSevenIsNot() {
        val text = "The quimdle ran"
        val near = e.mark(4, "quimdle", 3, 'n', gap = 3.0)
        val (t, m) = one(text, near, anchors("Quindle"))
        assertEquals("The quindle ran", t)
        assertEquals(listOf(OcrMark(4, 11, OcrMarkKind.CORRECTED, original = "quimdle")), m)
        assertUnchanged(text, e.mark(4, "quimdle", 3, 'n', gap = 7.0), anchors("Quindle"))
    }

    @Test
    fun theNewLetterTakesTheCaseOfTheLetterItReplaces() {
        assertEquals("Quimdle", one("Qximdle", e.mark(0, "Qximdle", 1, 'u', gap = 2.0), anchors("QUIMDLE")).first)
        assertEquals("Zorbel", one("Xorbel", e.mark(0, "Xorbel", 0, 'Z', gap = 2.0), anchors("zorbel")).first)
        assertEquals("ZORBEL", one("ZORXEL", e.mark(0, "ZORXEL", 3, 'B', gap = 2.0), anchors("zorbel")).first)
        assertEquals("zorbel", one("zorxel", e.mark(0, "zorxel", 3, 'b', gap = 2.0), anchors("ZORBEL")).first)
    }

    @Test
    fun twoQualifyingAnchorsMeanNoCorrection() {
        // Both 'n' and 'r' close to the reading: two anchors qualify.
        val m = OcrMark(0, 7, d, ctc = e.evidence(e.matrix("quimdle", mapOf(3 to (0.45 to listOf('n' to 0.1, 'r' to 0.1))))))
        assertUnchanged("quimdle", m, anchors("quindle", "quirdle"))
        // With only one of them an anchor: corrected.
        assertEquals("quindle", one("quimdle", m, anchors("quindle")).first)
        // A second anchor one letter away but far in the evidence does not block it.
        assertEquals("quindle", one("quimdle", m, anchors("quindle", "quimdla")).first)
    }

    @Test
    fun aReadingThatIsItselfAnAnchorIsLeft() {
        assertUnchanged("quimdle", e.mark(0, "quimdle", 3, 'n'), anchors("quimdle", "quindle"))
    }

    @Test
    fun anAnchorOfAnotherLengthIsNotUsed() {
        assertUnchanged("quimdle", e.mark(0, "quimdle", 3, 'n'), anchors("quindles", "quinle"))
    }

    @Test
    fun anAnchorTwoLettersAwayIsNotUsed() {
        assertUnchanged("quimdle", e.mark(0, "quimdle", 3, 'n'), anchors("quindla"))
    }

    @Test
    fun digitsPunctuationAndShortWordsAreNeverTouched() {
        assertUnchanged("qu1mdle", OcrMark(0, 7, d, ctc = e.evidence(e.matrix("qumdle"))), anchors("quimdle"))
        assertUnchanged("quimdl,", OcrMark(0, 7, d, ctc = e.evidence(e.matrix("quimdl"))), anchors("quimdle"))
        assertUnchanged("zor", OcrMark(0, 3, d, ctc = e.evidence(e.matrix("zor"))), anchors("zob"))
    }

    @Test
    fun noEvidenceOrNoAnchorsMeansNoCorrection() {
        assertUnchanged("quimdle", OcrMark(0, 7, d), anchors("quindle"))
        assertUnchanged("quimdle", e.mark(0, "quimdle", 3, 'n'), emptySet())
        // A corrected mark is not looked at again.
        assertUnchanged("quindle", OcrMark(0, 7, OcrMarkKind.CORRECTED, original = "quimdle"), anchors("quindle"))
    }

    @Test
    fun aWordReadOnlyDoubtfullyElsewhereIsNoAnchor() { // f
        val doubtful = OcrWord("quindle", 30f, 95f)
        val lines = listOf(OcrLine(listOf(OcrWord("plenty", 99f, 95f), doubtful)))
        assertEquals(listOf("plenty"), PaddleConfidenceFilter.anchorWords(lines))
    }

    @Test
    fun severalCorrectionsOnOnePageKeepEveryOffset() {
        val text = "quimdle and zorxel then 12 blorp"
        val a = e.mark(0, "quimdle", 3, 'n')
        val b = e.mark(12, "zorxel", 3, 'b')
        val c = OcrMark(24, 26, d) // "12": no evidence, stays doubtful
        val f = e.plain(27, "blorp")
        val (t, m) = OcrCorrector.correctPage(text, listOf(a, b, c, f), anchors("quindle", "zorbel", "plorp"))
        assertEquals("quindle and zorbel then 12 blorp", t)
        assertEquals(listOf(0 to 7, 12 to 18, 24 to 26, 27 to 32), m.map { it.start to it.end })
        assertEquals(listOf(OcrMarkKind.CORRECTED, OcrMarkKind.CORRECTED, d, d), m.map { it.kind })
        assertEquals(listOf("quimdle", "zorxel", null, null), m.map { it.original })
    }

    @Test
    fun aWordOfADroppedLineIsCorrectedInTheFullViewOnlyAndTheResultIsIdempotent() {
        // The filtered view lacks the uncertain line; the full view holds it, marked doubtful.
        val filtered = "Quindle again"
        val full = "Quindle again\nquimdle"
        val r = OcrResult(listOf(filtered), listOf(1), 0, false, listOf(full), true, listOf(emptyList()), listOf(listOf(e.mark(14, "quimdle", 3, 'n'))))
        val got = OcrCorrector.correct(r, anchors("Quindle"))
        assertSame(filtered, got.pages[0])
        assertEquals("Quindle again\nquindle", got.fullPages[0])
        assertEquals(emptyList<OcrCorrector.Correction>(), got.filtered.corrections)
        assertEquals(listOf(OcrCorrector.Correction("quimdle", "quindle")), got.full.corrections)
        assertSame(got, OcrCorrector.correct(got, anchors("Quindle")))
        // The result screen's hint: corrections only in uncertain text.
        assertEquals(true, got.correctionsOnlyInUncertain)
        assertEquals(false, r.correctionsOnlyInUncertain)
    }

    @Test
    fun gapsAreReportedForDiagnostics() {
        val g = OcrCorrector.gaps("quimdle", e.mark(0, "quimdle", 3, 'n', gap = 3.0), anchors("quindle", "quimdla", "zzzzzzz"))
        assertEquals(setOf("quindle", "quimdla"), g.keys)
        assertEquals(3.0, g.getValue("quindle"), 0.1)
        assertNull(g["zzzzzzz"])
    }
}
