package app.venkat.offkit.invariants.ui

import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.ocr.OcrConfidenceFilter
import app.venkat.offkit.engine.ocr.OcrLine
import app.venkat.offkit.engine.ocr.OcrWord
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Random

/**
 * I2-28 (was assumption A8): every OCR page reaches OcrViewModel with filtered.length <= full.length.
 * Producers: the two text rules (engine) and the client's reply check `OcrLimits.readTexts`.
 */
class OcrTextInvariantsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val pieces = listOf("a", "B", "word", " ", "  x ", "", "=", "———", "|", "é", "𐐀", "1", "-", "ok-")

    private fun randomLines(r: Random): List<OcrLine> = List(r.nextInt(8)) {
        OcrLine(
            List(r.nextInt(6)) {
                val c = listOf(0f, 15f, 20f, 39f, 40f, 50f, 79f, 80f, 90f, 100f)[r.nextInt(10)]
                val lc = listOf(0f, 50f, 79.9f, 80f, 95f)[r.nextInt(5)]
                OcrWord(List(1 + r.nextInt(2)) { pieces[r.nextInt(pieces.size)] }.joinToString(""), c, lc)
            },
            newParagraph = r.nextBoolean(),
        )
    }

    /** Both rules: filtered (and its marked variant) is never longer than full. 20,000 random pages each. */
    @Test
    fun i2_28_rulesNeverMakeFilteredLongerThanFull() {
        val r = Random(28)
        repeat(20_000) {
            val lines = randomLines(r)
            for (rule in listOf(OcrConfidenceFilter, PaddleConfidenceFilter)) {
                val full = rule.fullText(lines)
                val filtered = rule.filteredText(lines)
                assertTrue("$rule $lines: ${filtered.length} > ${full.length}", filtered.length <= full.length)
                assertTrue("$rule marked $lines", rule.filteredMarked(lines).text.length <= rule.fullMarked(lines).text.length)
            }
        }
    }

    /**
     * The client refuses any reply with units > fullUnits, so not even a hostile engine reply can
     * give a page a longer filtered text. Exhaustive over all (units, fullUnits) in 0..6 with a
     * file of exactly units + fullUnits chars.
     */
    @Test
    fun i2_28_replyCheckRefusesFilteredLongerThanFull() {
        for (u in 0..6) for (f in 0..6) {
            val file = tmp.newFile().apply { writeText("x".repeat(u + f)) }
            val texts = OcrLimits.readTexts(file, u, f)
            if (u > f) assertNull("units=$u full=$f accepted", texts)
            else { assertEquals(u, texts!!.first.length); assertEquals(f, texts.second.length) }
        }
    }
}
