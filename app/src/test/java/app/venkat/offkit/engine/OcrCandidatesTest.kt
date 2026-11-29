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
import app.venkat.offkit.engine.ocr.paddle.Decoded
import app.venkat.offkit.engine.ocr.paddle.PaddlePipeline
import app.venkat.offkit.ocr.CtcTestEvidence
import org.junit.Assert.assertNull

/** What the Enhanced rule sends for the corrector (A2): candidates of doubtful words, anchor words. */
class OcrCandidatesTest {
    /** A word whose characters are all read at [p] (0 to 1), confidence the lowest x 100, line score [line]. */
    private fun word(text: String, p: Float = 0.99f, line: Float = 95f, low: Map<Int, OcrChar> = emptyMap()): OcrWord {
        val chars = text.mapIndexed { i, c -> low[i] ?: OcrChar(c.toString(), p, listOf(OcrAlternative("x", 0.001f))) }
        return OcrWord(text, chars.minOf { it.probability } * 100f, line, chars)
    }

    @Test
    fun constants() {
        assertEquals(90f, PaddleConfidenceFilter.ANCHOR_WORD_CONFIDENCE)
        assertEquals(4, PaddleConfidenceFilter.MIN_ANCHOR_LENGTH)
        assertEquals(3000, OcrLimits.MAX_ANCHORS)
        assertEquals(64, OcrLimits.MAX_ANCHOR_UNITS)
        assertEquals(64, OcrLimits.MAX_EVIDENCE_UNITS)
    }

    /** The words of one decoded block of the hand-built matrix [m] (labels of [CtcTestEvidence]). */
    private fun decodeWords(m: FloatArray, line: Float? = null): List<OcrWord> {
        val e = CtcTestEvidence
        val d = app.venkat.offkit.engine.ocr.paddle.CtcDecoder.decode(m, 0, m.size / e.classes, e.classes, e.labels)
        val out = ArrayList<OcrWord>()
        PaddlePipeline.addWords(d, out)
        return if (line == null) out else out.map { it.copy(lineConfidence = line) }
    }

    /** Rows of [CtcTestEvidence.matrix] for [text] with a space step between words. */
    private fun line(vararg words: Pair<String, Map<Int, Pair<Double, List<Pair<Char, Double>>>>>): FloatArray {
        val e = CtcTestEvidence
        val parts = ArrayList<FloatArray>()
        for ((i, w) in words.withIndex()) {
            if (i > 0) parts += e.step(mapOf(' ' to 0.9, null to 0.09))
            parts += e.matrix(w.first, w.second)
        }
        return parts.fold(FloatArray(0)) { a, b -> a + b }
    }

    @Test
    fun aDoubtfulWordCarriesTheEvidenceOfItsTimeSpan() {
        val unsure = mapOf(3 to (0.45 to listOf('n' to 0.1)))
        val m = line("The" to emptyMap(), "quimdle" to unsure, "ran" to emptyMap())
        val words = decodeWords(m)
        assertEquals(listOf("The", "quimdle", "ran"), words.map { it.text })
        // Only the doubtful letters-only word of 4+ letters has evidence.
        assertEquals(listOf(false, true, false), words.map { it.ctc != null })
        // Its span: from its first letter's step (after "The" = 6 steps and the space) to the step
        // before the next space, its own 14 steps (letter, blank), blanks included.
        val ev = words[1].ctc!!
        assertEquals(14, ev.steps)
        assertEquals(CtcTestEvidence.evidence(CtcTestEvidence.matrix("quimdle", unsure)), ev)
        val lines = listOf(OcrLine(words.map { it.copy(lineConfidence = 95f) }))
        for (t in listOf(PaddleConfidenceFilter.filteredMarked(lines), PaddleConfidenceFilter.fullMarked(lines))) {
            val mark = t.marks.single()
            assertEquals("quimdle", t.text.substring(mark.start, mark.end))
            assertEquals(ev, mark.ctc)
        }
        // The line's last word spans to the end of the block.
        val last = decodeWords(line("ran" to emptyMap(), "quimdle" to unsure))[1].ctc!!
        assertEquals(14, last.steps)
    }

    @Test
    fun aDoubtfulWordOfADroppedLineIsMarkedInTheFullTextOnly() {
        val unsure = mapOf(1 to (0.45 to listOf('o' to 0.1)))
        val kept = OcrLine(decodeWords(line("Quindle" to emptyMap(), "again" to emptyMap()), 95f))
        val dropped = OcrLine(decodeWords(line("vlasker" to unsure, "zorp" to emptyMap()), 60f))
        val lines = listOf(kept, dropped)
        assertEquals("Quindle again", PaddleConfidenceFilter.filteredText(lines).trimEnd())
        assertEquals(emptyList<OcrMark>(), PaddleConfidenceFilter.filteredMarked(lines).marks)
        val full = PaddleConfidenceFilter.fullMarked(lines)
        val mark = full.marks.single()
        assertEquals("vlasker", full.text.substring(mark.start, mark.end))
        assertEquals(OcrMarkKind.DOUBTFUL, mark.kind)
        assertTrue(mark.ctc != null)
        // Anchors still come from kept lines only.
        assertEquals(listOf("Quindle", "again"), PaddleConfidenceFilter.anchorWords(lines))
    }

    @Test
    fun wordsTheCorrectorNeverLooksAtCarryNoEvidence() {
        val unsure = mapOf(1 to (0.45 to listOf('o' to 0.1)))
        // Short, confident, or with no character data (hand-built, Tesseract-style): none.
        assertNull(decodeWords(line("vla" to unsure)).single().ctc)
        assertNull(decodeWords(line("vlasker" to emptyMap())).single().ctc)
        assertNull(PaddleConfidenceFilter.evidenceOf(OcrWord("abcd", 30f)))
        // Characters that do not spell the word: none.
        val w = decodeWords(line("vlasker" to unsure)).single()
        assertTrue(PaddleConfidenceFilter.evidenceOf(w) != null)
        assertNull(PaddleConfidenceFilter.evidenceOf(w.copy(text = "vlaskex")))
        assertNull(PaddleConfidenceFilter.evidenceOf(w.copy(text = "vlasker,")))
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
        val mend = CtcTestEvidence.mark(0, "mend", 3, 't', gap = 0.1)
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
    fun evidenceIsCapped() {
        val unsure = mapOf(0 to (0.45 to listOf('x' to 0.1)))
        val text = (0 until OcrLimits.MAX_EVIDENCE_UNITS + 1).map { if (it % 2 == 0) 'q' else 'w' }.joinToString("")
        assertNull(decodeWords(line(text to unsure)).single().ctc)
        assertTrue(decodeWords(line(text.dropLast(1) to unsure)).single().ctc != null)
        // Tesseract sends no evidence and no anchors.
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
