package app.venkat.offkit.ocr

import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.feature.ocr.OcrCorrector
import org.junit.Assert.assertTrue
import org.junit.Test

/** HR-1: a large run (50,000 anchors, 18,000 doubtful words) is corrected quickly. Random invented words. */
class OcrCorrectorSpeedTest {
    private val e = CtcTestEvidence

    /** One step per letter: the letter at 0.9, the blank at 0.1. */
    private fun ev(word: String) = e.evidence(
        word.map { e.step(mapOf(it to 0.9, null to 0.1)) }.let { rows ->
            FloatArray(rows.size * e.classes).also { out -> for ((t, r) in rows.withIndex()) System.arraycopy(r, 0, out, t * e.classes, e.classes) }
        },
    )

    @Test
    fun fiftyThousandAnchorsAndEighteenThousandDoubtfulWordsAreFast() {
        val rnd = kotlin.random.Random(1)
        fun w(n: Int) = String(CharArray(n) { 'a' + rnd.nextInt(26) })
        val anchors = HashSet<String>()
        while (anchors.size < 50_000) anchors += w(4 + rnd.nextInt(7))
        val sb = StringBuilder()
        val marks = ArrayList<OcrMark>()
        repeat(18_000) {
            val word = w(4 + rnd.nextInt(7))
            marks += OcrMark(sb.length, sb.length + word.length, OcrMarkKind.DOUBTFUL, ctc = ev(word))
            sb.append(word).append(' ')
        }
        val text = sb.toString()
        val t0 = System.nanoTime()
        OcrCorrector.correctPage(text, marks, anchors)
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("OcrCorrectorSpeedTest: correctPage took $ms ms")
        assertTrue("took $ms ms", ms < 5_000)
    }
}
