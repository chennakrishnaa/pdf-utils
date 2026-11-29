package app.venkat.offkit.engine

import app.venkat.offkit.engine.ocr.OcrAlternative
import app.venkat.offkit.engine.ocr.OcrCandidate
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
            // Only the uncertain character travels, at its offset, with its usable alternatives
            // (over the floor and over MIN_ALTERNATIVE_RATIO x 0.3 = 0.045: "r" at 0.02 is not).
            assertEquals(listOf(OcrCandidate(3, "m", 0.3f, listOf(OcrAlternative("n", 0.6f)))), mark.candidates)
        }
    }

    @Test
    fun onlyCharactersTheCorrectorMayReplaceAreSent() {
        val a = OcrChar("a", 0.45f, listOf(OcrAlternative("o", 0.3f)))
        val sure = OcrChar("k", 0.6f, listOf(OcrAlternative("h", 0.3f))) // over the doubtful threshold
        val bare = OcrChar("e", 0.3f, listOf(OcrAlternative("e", 0.5f), OcrAlternative("ee", 0.4f))) // nothing usable
        val w = word("vlasker", low = mapOf(2 to a, 4 to sure, 5 to bare))
        assertEquals(listOf(OcrCandidate(2, "a", 0.45f, listOf(OcrAlternative("o", 0.3f)))), PaddleConfidenceFilter.candidatesOf(w))
        // A word the corrector never looks at (punctuation, digits, short): none.
        assertEquals(emptyList<OcrCandidate>(), PaddleConfidenceFilter.candidatesOf(word("vlasker,", low = mapOf(2 to a))))
        assertEquals(emptyList<OcrCandidate>(), PaddleConfidenceFilter.candidatesOf(word("vla", low = mapOf(2 to a))))
    }

    @Test
    fun aWordAfterAHyphenatedLineEndIsNoAnchor() { // FR-3
        val lines = listOf(
            OcrLine(listOf(word("Their"), word("docu-"))),
            OcrLine(listOf(word("ment"), word("grobble"), word("trent‐"))),
            OcrLine(listOf(word("zimble"), word("plonk­")), newParagraph = true),
            OcrLine(listOf(word("frump"), word("mend"))),
        )
        val a = PaddleConfidenceFilter.anchorWords(lines)
        // "ment", "zimble" and "frump" start a line after a hyphen; the hyphen-ended words are not letters only.
        assertEquals(listOf("Their", "grobble", "mend"), a)
        assertTrue(!PaddleConfidenceFilter.isLettersOnly("docu-"))
        // The reviewer's case: with "ment" no anchor, "mend" read unsure is not turned into "ment".
        val mend = app.venkat.offkit.engine.OcrMark(0, 4, OcrMarkKind.DOUBTFUL, candidates = listOf(OcrCandidate(3, "d", 0.45f, listOf(OcrAlternative("t", 0.4f)))))
        val set = app.venkat.offkit.feature.ocr.OcrCorrector.anchorSet(PaddleConfidenceFilter.anchorWords(lines.take(2)))
        assertEquals("mend", app.venkat.offkit.feature.ocr.OcrCorrector.correctPage("mend", listOf(mend), set).first)
    }

    @Test
    fun punctuationDoesNotMakeAWordDoubtful() { // FR-8
        val d = app.venkat.offkit.engine.ocr.paddle.Decoded("quindle, 7", FloatArray(10) { 0.95f }, listOf(
            "q", "u", "i", "n", "d", "l", "e", ",", " ", "7",
        ).map { OcrChar(it, if (it == ",") 0.2f else 0.97f, emptyList()) })
        val out = ArrayList<OcrWord>()
        app.venkat.offkit.engine.ocr.paddle.PaddlePipeline.addWords(d, out)
        assertEquals(97f, out[0].confidence, 0.01f)
        assertTrue(!PaddleConfidenceFilter.isDoubtful(out[0]))
    }

    @Test
    fun candidatesAreCapped() {
        val unsure = { _: Int -> OcrChar("q", 0.3f, listOf(OcrAlternative("x", 0.2f))) }
        val longText = "q".repeat(OcrLimits.MAX_CANDIDATE_CHARS + 1)
        val long = OcrWord(longText, 30f, 95f, longText.indices.map(unsure))
        assertEquals(emptyList<OcrCandidate>(), PaddleConfidenceFilter.candidatesOf(long))
        val okText = "q".repeat(OcrLimits.MAX_CANDIDATE_CHARS)
        val ok = OcrWord(okText, 30f, 95f, okText.indices.map(unsure))
        assertEquals(OcrLimits.MAX_CANDIDATE_CHARS, PaddleConfidenceFilter.candidatesOf(ok).size)
        // Characters that do not spell the word: none.
        assertEquals(emptyList<OcrCandidate>(), PaddleConfidenceFilter.candidatesOf(OcrWord("abcd", 30f, 95f, listOf(OcrChar("a", 0.3f, emptyList())))))
        // A word with no character data (Tesseract-style): none.
        assertEquals(emptyList<OcrCandidate>(), PaddleConfidenceFilter.candidatesOf(OcrWord("abcd", 30f)))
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
