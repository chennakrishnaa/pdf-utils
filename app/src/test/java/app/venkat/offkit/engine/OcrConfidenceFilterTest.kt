package app.venkat.offkit.engine

import app.venkat.offkit.engine.ocr.OcrConfidenceFilter
import app.venkat.offkit.engine.ocr.OcrConfidenceFilter.MIN_LINE_CONTEXT
import app.venkat.offkit.engine.ocr.OcrConfidenceFilter.MIN_RESCUED_CONFIDENCE
import app.venkat.offkit.engine.ocr.OcrConfidenceFilter.MIN_WORD_CONFIDENCE
import app.venkat.offkit.engine.ocr.OcrLine
import app.venkat.offkit.engine.ocr.OcrWord
import org.junit.Assert.assertEquals
import org.junit.Test

/** The pure word filter, on hand-written word / confidence tables (no Tesseract). */
class OcrConfidenceFilterTest {
    private fun line(vararg words: Pair<String, Float>, para: Boolean = false) =
        OcrLine(words.map { OcrWord(it.first, it.second) }, para)

    private fun kept(l: OcrLine) = OcrConfidenceFilter.keptWords(l).joinToString(" ") { it.text }

    @Test
    fun constantsAreOrdered() {
        assertEquals(40f, MIN_WORD_CONFIDENCE)
        assertEquals(20f, MIN_RESCUED_CONFIDENCE)
        assertEquals(80f, MIN_LINE_CONTEXT)
    }

    @Test
    fun wordThresholdIsInclusive() {
        // A single word has no line context: only the word threshold applies.
        assertEquals("seal", kept(line("seal" to MIN_WORD_CONFIDENCE)))
        assertEquals("", kept(line("seal" to MIN_WORD_CONFIDENCE - 0.01f)))
        // Next to weak words there is no rescue either.
        assertEquals("ok", kept(line("vlx" to 39.9f, "ok" to 40f, "qj" to 30f)))
    }

    @Test
    fun aWeakWordInAConfidentLineIsKeptAtTheBoundaries() {
        // Mean of the other words exactly MIN_LINE_CONTEXT, the word exactly MIN_RESCUED_CONFIDENCE.
        assertEquals("While a runs", kept(line("While" to 70f, "a" to MIN_RESCUED_CONFIDENCE, "runs" to 90f)))
        assertEquals("While runs", kept(line("While" to 70f, "a" to MIN_RESCUED_CONFIDENCE - 0.01f, "runs" to 90f)))
        assertEquals("While runs", kept(line("While" to 69.9f, "a" to 30f, "runs" to 90f)))
        // Digits get no special treatment: rescued by the line like any word.
        assertEquals("from 8 May", kept(line("from" to 96f, "8" to 28f, "May" to 96f)))
        assertEquals("from May", kept(line("from" to 96f, "8" to 12f, "May" to 96f)))
        // Blank words are ignored, also in the context mean.
        assertEquals("a job", kept(line(" " to 0f, "a" to 28f, "job" to 95f)))
    }

    @Test
    fun linesWithoutLettersOrDigitsAreLeftOut() {
        assertEquals("", kept(line("=" to 45f)))
        assertEquals("", kept(line("———" to 95f, "|" to 96f)))
        assertEquals("", kept(line("—" to 61f, "P" to 12f)))
        assertEquals("A+", kept(line("A+" to 95f)))
        assertEquals("2", kept(line("2" to 91f))) // a page number stays
    }

    @Test
    fun noBlankLinesPileUpAndParagraphBreaksSurvive() {
        val lines = listOf(
            line("QUARTERLY" to 95f, "SALES" to 94f, "REPORT" to 94f),
            line("zq" to 39f, para = true),
            line("vlx" to 13f, "of" to 63f, "Note" to 93f),
            line("xxv" to 24f, "wvw" to 0f, para = true),
            line("=" to 45f),
            line("Summary" to 93f, para = true),
            line(" " to 95f, para = true),
        )
        assertEquals(
            "QUARTERLY SALES REPORT\n\nzq\nvlx of Note\n\nxxv wvw\n=\n\nSummary\n",
            OcrConfidenceFilter.fullText(lines),
        )
        // The paragraph of "zq" loses its first line but keeps its break.
        assertEquals("QUARTERLY SALES REPORT\n\nof Note\n\nSummary\n", OcrConfidenceFilter.filteredText(lines))
    }

    @Test
    fun allLowGivesEmptyFilteredAndAllHighGivesEqualTexts() {
        val low = listOf(line("qj" to 10f, "k" to 3f), line("rr" to 35f, para = true), line("ZZT" to 2f))
        assertEquals("", OcrConfidenceFilter.filteredText(low))
        assertEquals("qj k\n\nrr\nZZT\n", OcrConfidenceFilter.fullText(low))
        val high = listOf(line("The" to 96f, "quick" to 95f), line("fox" to 90f, para = true), line("12" to 88f))
        assertEquals(OcrConfidenceFilter.fullText(high), OcrConfidenceFilter.filteredText(high))
        assertEquals("The quick\n\nfox\n12\n", OcrConfidenceFilter.fullText(high))
        assertEquals("", OcrConfidenceFilter.fullText(emptyList()))
        assertEquals("", OcrConfidenceFilter.filteredText(listOf(OcrLine(emptyList()))))
    }
}
