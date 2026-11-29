package app.venkat.offkit.ocr

import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter
import app.venkat.offkit.feature.ocr.CtcForward
import app.venkat.offkit.feature.ocr.OcrCorrector
import app.venkat.offkit.feature.ocr.OcrResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.CancellationException
import kotlin.math.exp
import kotlin.random.Random

/** H3: the indexed corrector equals the linear scan, phantom candidates, the run's anchor cap, cancellation. Invented words only. */
class OcrCorrectorIndexTest {
    private val d = OcrMarkKind.DOUBTFUL
    private val e = CtcTestEvidence

    /** The linear scan of F1 (rules a to e), with the HR-2 rule (a candidate equal to the reading is skipped). */
    private fun reference(word: String, mark: OcrMark, anchors: Set<String>): String? {
        if (word.length < PaddleConfidenceFilter.MIN_ANCHOR_LENGTH || !PaddleConfidenceFilter.isLettersOnly(word)) return null
        if (word.lowercase(Locale.ROOT) in anchors) return null
        val ev = mark.ctc ?: return null
        val lower = word.lowercase(Locale.ROOT)
        if (lower.length != word.length) return null
        var readingLp = Double.NaN
        var result: String? = null
        for (anchor in anchors) {
            if (anchor.length != lower.length) continue
            var at = -1
            var diffs = 0
            for (i in lower.indices) {
                if (anchor[i] != lower[i]) {
                    at = i
                    if (++diffs > 1) break
                }
            }
            if (diffs != 1) continue
            val letter = OcrCorrector.inCaseOf(anchor[at].toString(), word[at].toString())
            if (letter.length != 1) continue
            val candidate = word.substring(0, at) + letter + word.substring(at + 1)
            if (candidate == word) continue
            if (readingLp.isNaN()) readingLp = CtcForward.logProb(ev, word)
            if (readingLp == Double.NEGATIVE_INFINITY) return null
            if (!(readingLp - CtcForward.logProb(ev, candidate) <= OcrCorrector.MAX_CTC_GAP)) continue
            if (result != null) return null
            result = candidate
        }
        return result
    }

    @Test
    fun theIndexGivesTheSameCorrectionsAsTheLinearScan() {
        val rnd = Random(7)
        val letters = "abcAB"
        val anchorLetters = "abcıAB"
        var corrected = 0
        var blockedByTwo = 0
        repeat(600) { case ->
            val n = 4 + rnd.nextInt(7)
            val word = String(CharArray(n) { letters[rnd.nextInt(letters.length)] })
            // Some unsure letters with one or two alternatives at random gaps.
            val unsure = HashMap<Int, Pair<Double, List<Pair<Char, Double>>>>()
            repeat(1 + rnd.nextInt(3)) {
                val at = rnd.nextInt(n)
                val alts = "abcAB".filter { it != word[at] }.toList().shuffled(rnd).take(1 + rnd.nextInt(2))
                unsure[at] = 0.3 to alts.map { it to 0.3 * exp(-rnd.nextDouble(0.0, 8.0)) }
            }
            val mark = OcrMark(0, n, d, ctc = e.evidence(e.matrix(word, unsure)))
            val raw = ArrayList<String>()
            repeat(rnd.nextInt(12)) {
                raw += when (rnd.nextInt(4)) {
                    // The reading with an unsure letter replaced by one of its alternatives (mixed case).
                    0 -> {
                        val (at, u) = unsure.entries.random(rnd).toPair()
                        val alt = u.second.random(rnd).first
                        val cs = word.toCharArray()
                        cs[at] = if (rnd.nextBoolean()) alt.uppercaseChar() else alt.lowercaseChar()
                        if (rnd.nextBoolean()) String(cs).uppercase(Locale.ROOT) else String(cs)
                    }
                    // A near-duplicate of the reading: one or two letters changed.
                    1, 2 -> {
                        val cs = word.toCharArray()
                        repeat(1 + rnd.nextInt(2)) { cs[rnd.nextInt(n)] = anchorLetters[rnd.nextInt(anchorLetters.length)] }
                        String(cs)
                    }
                    else -> String(CharArray(4 + rnd.nextInt(7)) { anchorLetters[rnd.nextInt(anchorLetters.length)] })
                }
            }
            if (rnd.nextInt(10) == 0) raw += word // the reading itself confirmed: rule b
            raw += raw.take(2) // duplicates
            val anchors = OcrCorrector.anchorSet(raw)
            val want = reference(word, mark, anchors)
            val (t, m) = OcrCorrector.correctPage(word, listOf(mark), anchors)
            assertEquals("case $case: $word in $anchors", want ?: word, t)
            assertEquals("case $case", if (want == null) d else OcrMarkKind.CORRECTED, m.single().kind)
            if (want != null) corrected++
            val qualifying = OcrCorrector.gaps(word, mark, anchors).values.count { it <= OcrCorrector.MAX_CTC_GAP }
            if (want == null && qualifying >= 2 && word.lowercase(Locale.ROOT) !in anchors) blockedByTwo++
        }
        // The cases cover both outcomes, two qualifying anchors included.
        assertTrue("corrected $corrected", corrected >= 30)
        assertTrue("blocked $blockedByTwo", blockedByTwo >= 5)
    }

    @Test
    fun aCandidateEqualToTheReadingIsNoCorrection() { // HR-2
        for ((reading, anchor) in listOf("KIRK" to "kırk", "SAND" to "ſand")) {
            val text = "x $reading y"
            val mark = OcrMark(2, 6, d, ctc = e.evidence(e.matrix(reading)))
            val anchors = setOf(anchor)
            val (t, m) = OcrCorrector.correctPage(text, listOf(mark), anchors)
            assertSame(text, t)
            assertEquals(listOf(mark), m)
            assertEquals(emptyMap<String, Double>(), OcrCorrector.gaps(reading, mark, anchors))
        }
    }

    @Test
    fun aPhantomCandidateDoesNotBlockARealCorrection() { // HR-2
        val text = "x KIRK y"
        val mark = OcrMark(2, 6, d, ctc = e.evidence(e.matrix("KIRK", mapOf(3 to (0.45 to listOf('T' to 0.45 * exp(-2.0)))))))
        val (t, m) = OcrCorrector.correctPage(text, listOf(mark), setOf("kırk", "kirt"))
        assertEquals("x KIRT y", t)
        assertEquals(listOf(OcrMark(2, 6, OcrMarkKind.CORRECTED, original = "KIRK")), m)
    }

    @Test
    fun theRunsAnchorSetStopsAtTheCap() {
        val run = HashSet<String>()
        OcrCorrector.addAnchors(run, listOf("Blorp", "blorp", "ZORBEL"))
        assertEquals(setOf("blorp", "zorbel"), run)
        val many = (0 until OcrLimits.MAX_RUN_ANCHORS + 500).map { "Anchor$it" }
        OcrCorrector.addAnchors(run, many)
        assertEquals(OcrLimits.MAX_RUN_ANCHORS, run.size)
        OcrCorrector.addAnchors(run, listOf("quindle"))
        assertEquals(OcrLimits.MAX_RUN_ANCHORS, run.size)
        assertTrue("first pages win", "blorp" in run && many[0].lowercase(Locale.ROOT) in run && "quindle" !in run)
    }

    @Test
    fun aCancelledRunStopsCorrecting() {
        val pageMarks = (0 until 1_000).map { e.mark(it * 8, "quimdle", 3, 'n') }
        val page = (0 until 1_000).joinToString("") { "quimdle " }
        val r = OcrResult(listOf(page, page, page), listOf(1, 2, 3), 0, false, listOf(page, page, page), true, listOf(pageMarks, pageMarks, pageMarks), listOf(pageMarks, pageMarks, pageMarks))
        val anchors = setOf("quindle")
        // Checked between pages and inside a page.
        var checks = 0
        OcrCorrector.correct(r, anchors) { checks++ }
        assertTrue("checks $checks", checks >= 3 + 3 * (1_000 / 256))
        // A cancelled job stops it at the first check.
        val job = Job().apply { cancel() }
        assertThrows(CancellationException::class.java) { OcrCorrector.correct(r, anchors) { job.ensureActive() } }
        // A cancellation in the middle of a page stops it there.
        var left = 2
        assertThrows(CancellationException::class.java) {
            OcrCorrector.correct(r, anchors) { if (left-- == 0) throw CancellationException("stop") }
        }
    }
}
