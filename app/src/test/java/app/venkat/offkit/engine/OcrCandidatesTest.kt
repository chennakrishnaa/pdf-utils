package app.venkat.offkit.engine

import app.venkat.offkit.engine.ocr.OcrAlternative
import app.venkat.offkit.engine.ocr.OcrChar
import app.venkat.offkit.engine.ocr.OcrConfidenceFilter
import app.venkat.offkit.engine.ocr.OcrLine
import app.venkat.offkit.engine.ocr.OcrWord
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Enhanced rule sends for the corrector (A2): candidates of doubtful words, anchor words. */
class OcrCandidatesTest {
    /** A word whose characters are all read at [p] (0 to 1), confidence the lowest x 100, line score [line]. */
    private fun word(text: String, p: Float = 0.99f, line: Float = 95f, low: Map<Int, OcrChar> = emptyMap()): OcrWord {
        val chars = text.mapIndexed { i, c -> low[i] ?: OcrChar(c.toString(), p, listOf(OcrAlternative("x", 0.001f))) }
        return OcrWord(text, chars.minOf { it.probability } * 100f, line, chars)
    }

    @Test
    fun constants() {
        assertEquals(0.02f, PaddleConfidenceFilter.ALTERNATIVE_FLOOR)
        assertEquals(90f, PaddleConfidenceFilter.ANCHOR_WORD_CONFIDENCE)
        assertEquals(4, PaddleConfidenceFilter.MIN_ANCHOR_LENGTH)
        assertEquals(3000, OcrLimits.MAX_ANCHORS)
        assertEquals(64, OcrLimits.MAX_ANCHOR_UNITS)
        assertEquals(64, OcrLimits.MAX_CANDIDATE_CHARS)
    }

    @Test
    fun doubtfulMarksCarryTheirCharactersWithAlternativesAboveTheFloor() {
        val unsure = OcrChar("m", 0.3f, listOf(OcrAlternative("n", 0.6f), OcrAlternative("r", 0.02f), OcrAlternative("w", 0.019f)))
        val lines = listOf(OcrLine(listOf(word("The"), word("quimdle", low = mapOf(3 to unsure)), word("ran"))))
        for (m in listOf(PaddleConfidenceFilter.filteredMarked(lines), PaddleConfidenceFilter.fullMarked(lines))) {
            val mark = m.marks.single()
            assertEquals(OcrMarkKind.DOUBTFUL, mark.kind)
            assertEquals("quimdle", m.text.substring(mark.start, mark.end))
            assertEquals("quimdle", mark.chars.joinToString("") { it.text })
            assertEquals(listOf("n", "r"), mark.chars[3].alternatives.map { it.text })
            // The confident characters' tiny alternatives are not sent.
            assertTrue(mark.chars.filterIndexed { i, _ -> i != 3 }.all { it.alternatives.isEmpty() })
        }
    }

    @Test
    fun candidatesAreCapped() {
        val long = word("q".repeat(OcrLimits.MAX_CANDIDATE_CHARS + 1), p = 0.3f)
        assertEquals(emptyList<OcrChar>(), PaddleConfidenceFilter.candidatesOf(long))
        val ok = word("q".repeat(OcrLimits.MAX_CANDIDATE_CHARS), p = 0.3f)
        assertEquals(OcrLimits.MAX_CANDIDATE_CHARS, PaddleConfidenceFilter.candidatesOf(ok).size)
        // Characters that do not spell the word: none.
        assertEquals(emptyList<OcrChar>(), PaddleConfidenceFilter.candidatesOf(OcrWord("abcd", 30f, 95f, listOf(OcrChar("a", 0.3f, emptyList())))))
        // A word with no character data (Tesseract-style): none.
        assertEquals(emptyList<OcrChar>(), PaddleConfidenceFilter.candidatesOf(OcrWord("abcd", 30f)))
        // Tesseract sends no candidates and no anchors.
        val lines = listOf(OcrLine(listOf(word("quimdle", p = 0.3f))))
        assertEquals(emptyList<String>(), OcrConfidenceFilter.anchorWords(lines))
    }

    @Test
    fun anchorsAreConfidentLettersOnlyWordsOfKeptLines() {
        val lines = listOf(
            OcrLine(listOf(word("Quindle"), word("quindle"), word("zorb"), word("zap"), word("blo3k"), word("stop."), word("Ünder"))),
            OcrLine(listOf(word("faintish", p = 0.89f), word("wobbit", p = 0.3f), word("clearly", p = 0.9f))),
            // A dropped line (score below 80): none of its words, however sure.
            OcrLine(listOf(word("dropword", line = 70f))),
            OcrLine(listOf(word("x".repeat(OcrLimits.MAX_ANCHOR_UNITS + 1)), word("y".repeat(OcrLimits.MAX_ANCHOR_UNITS)))),
        )
        assertEquals(
            listOf("Quindle", "zorb", "Ünder", "clearly", "y".repeat(OcrLimits.MAX_ANCHOR_UNITS)),
            PaddleConfidenceFilter.anchorWords(lines),
        )
    }

    @Test
    fun anchorsAreCappedPerPage() {
        // Distinct letters-only words: base-26 spellings, 4 letters each.
        val words = (0 until OcrLimits.MAX_ANCHORS + 50).map { n ->
            var k = n
            String(CharArray(4) { ('a' + (k % 26)).also { k /= 26 } })
        }
        val lines = words.chunked(10).map { ws -> OcrLine(ws.map { word(it) }) }
        val anchors = PaddleConfidenceFilter.anchorWords(lines)
        assertEquals(OcrLimits.MAX_ANCHORS, anchors.size)
        assertEquals(words.take(OcrLimits.MAX_ANCHORS), anchors)
    }
}
