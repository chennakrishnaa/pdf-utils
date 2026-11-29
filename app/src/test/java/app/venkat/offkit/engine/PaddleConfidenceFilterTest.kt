package app.venkat.offkit.engine

import app.venkat.offkit.engine.ocr.OcrConfidenceFilter
import app.venkat.offkit.engine.ocr.OcrLine
import app.venkat.offkit.engine.ocr.OcrWord
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter.MIN_LINE_CONFIDENCE
import app.venkat.offkit.engine.ocr.ocrTextRuleFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** The Paddle line filter, on hand-written lines whose words all carry the line's score x 100. */
class PaddleConfidenceFilterTest {
    /** A line of [text]'s space-separated words, each with confidence [score]. */
    private fun line(text: String, score: Float, para: Boolean = false) =
        OcrLine(text.split(' ').map { OcrWord(it, score) }, para)

    private fun filtered(vararg lines: OcrLine) = PaddleConfidenceFilter.filteredText(lines.toList())

    private fun full(vararg lines: OcrLine) = PaddleConfidenceFilter.fullText(lines.toList())

    @Test
    fun threshold() {
        assertEquals(80f, MIN_LINE_CONFIDENCE)
        val low = line("faded line", 79.9f)
        assertEquals("", filtered(low))
        assertEquals("faded line\n", full(low))
        assertEquals("clear line\n", filtered(line("clear line", 80f)))
        assertEquals("clear line\n", filtered(line("clear line", 99.5f)))
    }

    @Test
    fun lettersOrDigitsAreNeeded() {
        assertEquals("2026 11 28\n", filtered(line("2026 11 28", 95f)))
        val dashes = line("--- | ===", 99f)
        assertEquals("", filtered(dashes))
        assertEquals("--- | ===\n", full(dashes))
        assertEquals("é\n", filtered(line("é", 90f)))
    }

    @Test
    fun blankWordsAndLinesAreSkipped() {
        val l = OcrLine(listOf(OcrWord("a", 90f), OcrWord(" ", 90f), OcrWord("b", 90f)))
        assertEquals("a b\n", filtered(l))
        assertEquals("a b\n", full(l))
        val blank = OcrLine(listOf(OcrWord("  ", 99f)))
        assertEquals("", full(blank))
        assertEquals("", filtered(OcrLine(emptyList())))
    }

    @Test
    fun paragraphsAreLaidOutAsForTesseract() {
        val lines = listOf(
            line("Title", 95f),
            line("first para", 90f, para = true),
            line("noise", 50f, para = true), // dropped from filtered: its paragraph start carries over
            line("second para", 92f),
            line("tail", 88f, para = true),
        )
        assertEquals("Title\n\nfirst para\n\nsecond para\n\ntail\n", PaddleConfidenceFilter.filteredText(lines))
        assertEquals("Title\n\nfirst para\n\nnoise\nsecond para\n\ntail\n", PaddleConfidenceFilter.fullText(lines))
        // The same lines with every score high enough give Tesseract's layout exactly.
        val confident = lines.map { l -> OcrLine(l.words.map { it.copy(confidence = 95f, lineConfidence = 95f) }, l.newParagraph) }
        assertEquals(OcrConfidenceFilter.fullText(confident), PaddleConfidenceFilter.filteredText(confident))
        assertEquals(OcrConfidenceFilter.fullText(confident), PaddleConfidenceFilter.fullText(confident))
    }

    @Test
    fun ruleByKind() {
        assertSame(OcrConfidenceFilter, ocrTextRuleFor(OcrEngineKind.TESSERACT))
        assertSame(PaddleConfidenceFilter, ocrTextRuleFor(OcrEngineKind.PADDLE))
    }
}
