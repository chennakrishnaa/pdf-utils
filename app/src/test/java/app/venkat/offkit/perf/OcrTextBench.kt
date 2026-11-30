package app.venkat.offkit.perf

import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter
import app.venkat.offkit.feature.ocr.CtcForward
import app.venkat.offkit.feature.ocr.OcrCorrector
import app.venkat.offkit.ocr.CtcTestEvidence
import org.junit.Before
import org.junit.Test
import kotlin.random.Random

/**
 * OCR text work after recognition: the engine's per-page text rule (full and filtered text with
 * marks, anchors, cleaning) on a real recognised page, and the UI-side corrector over a run
 * (CTC forward rescoring against the run's anchors).
 */
class OcrTextBench {
    @Before
    fun gate() = Bench.gate()

    @Test
    fun textRuleOnARecognisedPage() {
        val r = PaddleData.recorded[0]
        val lines = r.lines
        val words = lines.sumOf { it.words.size }
        val input = "${r.page.name}: ${lines.size} lines, $words words"
        Bench.run("ocr.PaddleConfidenceFilter.fullMarked+filteredMarked+anchors", input) {
            val full = PaddleConfidenceFilter.fullMarked(lines)
            val filtered = PaddleConfidenceFilter.filteredMarked(lines)
            val a = PaddleConfidenceFilter.anchorWords(lines)
            OcrLimits.cleanMarked(full.text.trimEnd('\n'), full.marks)
            OcrLimits.cleanMarked(filtered.text.trimEnd('\n'), filtered.marks)
            a
        }
    }

    /** One step per letter (letter 0.9, blank 0.1), as OcrCorrectorSpeedTest. */
    private fun ev(word: String) = CtcTestEvidence.evidence(
        word.map { CtcTestEvidence.step(mapOf(it to 0.9, null to 0.1)) }.let { rows ->
            FloatArray(rows.size * CtcTestEvidence.classes).also { out ->
                for ((t, row) in rows.withIndex()) System.arraycopy(row, 0, out, t * CtcTestEvidence.classes, CtcTestEvidence.classes)
            }
        },
    )

    @Test
    fun ctcForward() {
        val e = CtcTestEvidence.mark(0, "Hendersan", 7, 'o', gap = 2.0).ctc!!
        Bench.run("ocr.CtcForward.logProb", "9 letters, ${e.steps} steps") { CtcForward.logProb(e, "Henderson") }
    }

    @Test
    fun corrector() {
        // Realistic run: 200 pages, about 30 doubtful words a page, 3,000 anchors.
        val rnd = Random(3)
        fun w(n: Int) = String(CharArray(n) { 'a' + rnd.nextInt(26) })
        val anchors = HashSet<String>()
        while (anchors.size < 3_000) anchors += w(4 + rnd.nextInt(7))
        val pages = ArrayList<String>()
        val marks = ArrayList<List<OcrMark>>()
        val anchorList = anchors.toList()
        repeat(200) {
            val sb = StringBuilder()
            val ms = ArrayList<OcrMark>()
            repeat(30) { k ->
                // Every third doubtful word is one letter away from an anchor.
                val word = if (k % 3 == 0) anchorList[rnd.nextInt(anchorList.size)].let { a -> a.substring(0, 1) + ('a' + rnd.nextInt(26)) + a.substring(2) } else w(4 + rnd.nextInt(7))
                ms += OcrMark(sb.length, sb.length + word.length, OcrMarkKind.DOUBTFUL, ctc = ev(word))
                sb.append(word).append(' ')
                repeat(20) { sb.append(w(5)).append(' ') }
            }
            pages += sb.toString()
            marks += ms
        }
        val set = OcrCorrector.anchorSet(anchors)
        Bench.run("ocr.OcrCorrector.correctPages", "200 pages, 6,000 doubtful, 3,000 anchors") { OcrCorrector.correctPages(pages, marks, set) }

        // HR-1 stress: 50,000 anchors, 18,000 doubtful words on one page (OcrCorrectorSpeedTest).
        val big = HashSet<String>()
        while (big.size < 50_000) big += w(4 + rnd.nextInt(7))
        val sb = StringBuilder()
        val ms = ArrayList<OcrMark>()
        repeat(18_000) {
            val word = w(4 + rnd.nextInt(7))
            ms += OcrMark(sb.length, sb.length + word.length, OcrMarkKind.DOUBTFUL, ctc = ev(word))
            sb.append(word).append(' ')
        }
        val text = sb.toString()
        Bench.run("ocr.OcrCorrector.correctPage", "18,000 doubtful, 50,000 anchors (HR-1 stress)") { OcrCorrector.correctPage(text, ms, big) }
    }
}
