package app.venkat.offkit.engine

import app.venkat.offkit.engine.ocr.MarkedText
import app.venkat.offkit.engine.ocr.OcrConfidenceFilter
import app.venkat.offkit.engine.ocr.OcrLine
import app.venkat.offkit.engine.ocr.OcrWord
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter.DOUBTFUL_WORD_CONFIDENCE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Doubtful-word marks of the Enhanced rule, and how [OcrLimits.cleanMarked] moves them. */
class OcrMarksTest {
    /** A word with its own [conf] and its line's [line] score. */
    private fun w(text: String, conf: Float, line: Float) = OcrWord(text, conf, line)

    private fun words(t: MarkedText) = t.marks.map { t.text.substring(it.start, it.end) }

    private val lines = listOf(
        OcrLine(listOf(w("faint", 20f, 70f), w("wrd", 10f, 70f))),                  // dropped line
        OcrLine(listOf(w("Alpha", 90f, 95f), w("brvo", 30f, 95f), w("--", 5f, 95f))), // "--": never marked
        OcrLine(listOf(w("Charlie", 95f, 95f), w("delta", 49.9f, 95f)), newParagraph = true),
        OcrLine(listOf(w("echo", 50f, 92f), w("f0xtrot", 12f, 92f), w("(?)", 1f, 92f))),
    )

    @Test
    fun marksSitOnTheDoubtfulWordsOfKeptLinesInBothTexts() {
        assertEquals(50f, DOUBTFUL_WORD_CONFIDENCE)
        val filtered = PaddleConfidenceFilter.filteredMarked(lines)
        assertEquals("Alpha brvo --\n\nCharlie delta\necho f0xtrot (?)\n", filtered.text)
        assertEquals(PaddleConfidenceFilter.filteredText(lines), filtered.text)
        assertEquals(listOf("brvo", "delta", "f0xtrot"), words(filtered))
        assertEquals(listOf(6, 23, 34), filtered.marks.map { it.start })
        assertTrue(filtered.marks.all { it.kind == OcrMarkKind.DOUBTFUL && it.original == null })

        val full = PaddleConfidenceFilter.fullMarked(lines)
        assertEquals("faint wrd\n" + filtered.text, full.text)
        assertEquals(PaddleConfidenceFilter.fullText(lines), full.text)
        // F1: the dropped line's doubtful words are marked too (full text only); the others moved by its length.
        assertEquals(listOf("faint", "wrd", "brvo", "delta", "f0xtrot"), words(full))
        assertEquals(listOf(0, 6) + filtered.marks.map { it.start + 10 }, full.marks.map { it.start })
    }

    @Test
    fun linesAreStillKeptOrDroppedOnTheirLineScore() {
        // A very unsure word does not drop its confident line, and a sure word does not keep a weak one.
        val kept = OcrLine(listOf(w("Ok", 99f, 80f), w("zulu", 1f, 80f)))
        val dropped = OcrLine(listOf(w("sure", 99f, 79.9f)))
        assertEquals("Ok zulu\n", PaddleConfidenceFilter.filteredText(listOf(kept, dropped)))
        assertEquals(listOf("zulu"), words(PaddleConfidenceFilter.filteredMarked(listOf(kept, dropped))))
        // A row joining two boxes: the better box keeps the row, as before.
        val row = OcrLine(listOf(w("left", 70f, 60f), w("right", 95f, 90f)))
        assertEquals("left right\n", PaddleConfidenceFilter.filteredText(listOf(row)))
    }

    @Test
    fun wordsWithoutLetterOrDigitAreNeverDoubtful() {
        for (t in listOf("--", "(?)", ".", "—", "|")) assertFalse(t, PaddleConfidenceFilter.isDoubtful(w(t, 0f, 99f)))
        assertTrue(PaddleConfidenceFilter.isDoubtful(w("é", 0f, 99f)))
        assertTrue(PaddleConfidenceFilter.isDoubtful(w("7.", 49f, 99f)))
        assertFalse(PaddleConfidenceFilter.isDoubtful(w("7.", 50f, 99f)))
    }

    @Test
    fun tesseractHasNoMarks() {
        val t = listOf(OcrLine(listOf(OcrWord("low", 1f), OcrWord("high", 99f))))
        assertTrue(OcrConfidenceFilter.filteredMarked(t).marks.isEmpty())
        assertTrue(OcrConfidenceFilter.fullMarked(t).marks.isEmpty())
        assertEquals(OcrConfidenceFilter.fullText(t), OcrConfidenceFilter.fullMarked(t).text)
    }

    @Test
    fun cleaningMovesMarksAndDropsTheOnesItCuts() {
        val raw = "a\u0000bc dé\r\nfg"   // a NUL b c space d é CR LF f g
        val bc = OcrMark(2, 4, OcrMarkKind.DOUBTFUL)
        val de = OcrMark(5, 7, OcrMarkKind.DOUBTFUL)
        val fg = OcrMark(9, 11, OcrMarkKind.DOUBTFUL)
        val (text, cut, marks) = OcrLimits.cleanMarked(raw, listOf(bc, de, fg))
        assertEquals("abc dé\nfg", text)
        assertFalse(cut)
        assertEquals(listOf("bc", "dé", "fg"), marks.map { text.substring(it.start, it.end) })
        // Cut after "dé": the mark ending at the cut stays, the one past it goes.
        val (t6, cut6, m6) = OcrLimits.cleanMarked(raw, listOf(bc, de, fg), maxUnits = 6)
        assertEquals("abc dé", t6)
        assertTrue(cut6)
        assertEquals(listOf("bc", "dé"), m6.map { t6.substring(it.start, it.end) })
        // A mark that only covers dropped characters, a bad one and an overlapping one are dropped.
        val (_, _, m) = OcrLimits.cleanMarked(raw, listOf(OcrMark(1, 2, OcrMarkKind.DOUBTFUL), OcrMark(3, 99, OcrMarkKind.DOUBTFUL), bc, OcrMark(3, 5, OcrMarkKind.DOUBTFUL)))
        assertEquals(listOf(OcrMark(1, 3, OcrMarkKind.DOUBTFUL)), m)
        // Never more than MAX_MARKS.
        val many = "x ".repeat(OcrLimits.MAX_MARKS + 5)
        val all = List(OcrLimits.MAX_MARKS + 5) { OcrMark(2 * it, 2 * it + 1, OcrMarkKind.DOUBTFUL) }
        assertEquals(OcrLimits.MAX_MARKS, OcrLimits.cleanMarked(many, all).third.size)
        assertEquals(OcrLimits.clean(raw), OcrLimits.cleanMarked(raw, emptyList()).let { it.first to it.second })
    }
}
