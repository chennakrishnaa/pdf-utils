package app.venkat.offkit.properties.ocr

import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter
import app.venkat.offkit.feature.ocr.CtcForward
import app.venkat.offkit.feature.ocr.OcrCorrector
import app.venkat.offkit.feature.ocr.OcrResult
import app.venkat.offkit.ocr.CtcTestEvidence
import org.junit.Test
import java.util.Locale
import java.util.SplittableRandom

/**
 * Properties of [OcrCorrector] (A2, E1 FR-2/FR-3, F1, H3 HR-1/HR-2) over generated runs: pages of
 * words, some marked doubtful with CTC evidence, and an anchor set that is made to sit one letter
 * away from many doubtful words (including anchors whose letter maps back to the reading, HR-2).
 */
class CorrectorPropertiesTest {
    /** One generated run. */
    data class Run(val pages: List<String>, val marks: List<List<OcrMark>>, val anchors: Set<String>) {
        override fun toString(): String =
            "Run(pages=$pages, marks=${marks.map { ms -> ms.map { "${it.start}..${it.end}:${it.kind}${if (it.ctc != null) "+ctc" else ""}" } }}, anchors=$anchors)"
    }

    private val letters = "aboiABOI"

    private fun word(r: SplittableRandom): String =
        String(CharArray(r.between(3, 6)) { if (r.chance(0.85)) letters[r.nextInt(4)] else letters[4 + r.nextInt(4)] })

    /** [w] with one position replaced by another letter (sometimes dotless i, HR-2). */
    private fun oneAway(r: SplittableRandom, w: String): String {
        val at = r.nextInt(w.length)
        val c = when {
            w[at] == 'I' && r.chance(0.5) -> '\u0131' // dotless i: maps back to the reading's own "I" (HR-2)
            else -> "aboi"[r.nextInt(4)]
        }
        return w.substring(0, at) + c + w.substring(at + 1)
    }

    private fun gen(r: SplittableRandom): Run {
        val pages = ArrayList<String>()
        val marks = ArrayList<List<OcrMark>>()
        val doubtful = ArrayList<String>()
        val anchors = HashSet<String>()
        repeat(r.between(1, 3)) {
            val sb = StringBuilder()
            val ms = ArrayList<OcrMark>()
            repeat(r.between(0, 10)) {
                if (sb.isNotEmpty()) sb.append(if (r.chance(0.2)) '\n' else ' ')
                var w = word(r)
                if (r.chance(0.08)) w += "," // punctuation: never corrected
                val start = sb.length
                sb.append(w)
                if (r.chance(0.6)) {
                    val lettersOnly = w.all { it.isLetter() }
                    val mark = when {
                        !lettersOnly || r.chance(0.1) -> OcrMark(start, start + w.length, OcrMarkKind.DOUBTFUL)
                        r.chance(0.15) -> CtcTestEvidence.plain(start, w)
                        else -> {
                            val at = r.nextInt(w.length)
                            val alt = letters[r.nextInt(8)].let { if (it == w[at]) (if (it == 'a') 'o' else 'a') else it }
                            CtcTestEvidence.mark(start, w, at, alt, gap = r.between(0.0, 9.0), p = r.between(0.2, 0.6))
                        }
                    }
                    ms += mark
                    doubtful += w
                } else if (r.chance(0.5)) {
                    anchors += w
                }
            }
            pages += sb.toString()
            marks += ms
        }
        for (d in doubtful) {
            if (d.all { it.isLetter() } && r.chance(0.7)) repeat(r.between(1, 2)) { anchors += oneAway(r, d) }
            if (r.chance(0.05)) anchors += d.uppercase(Locale.ROOT)
        }
        return Run(pages, marks, OcrCorrector.anchorSet(anchors))
    }

    private fun shrink(run: Run): Sequence<Run> = sequence {
        for (a in Prop.shrinkList(run.anchors.toList())) yield(run.copy(anchors = a.toSet()))
        for (i in run.marks.indices) for (ms in Prop.shrinkList(run.marks[i])) {
            yield(run.copy(marks = run.marks.toMutableList().also { it[i] = ms }))
        }
    }

    /** Rules a to e of [OcrCorrector] by a plain scan over every anchor: the oracle. */
    private fun oracle(word: String, m: OcrMark, anchors: Set<String>): String? {
        if (word.length < PaddleConfidenceFilter.MIN_ANCHOR_LENGTH || !PaddleConfidenceFilter.isLettersOnly(word)) return null
        val lower = word.lowercase(Locale.ROOT)
        if (lower in anchors) return null
        val ev = m.ctc ?: return null
        if (lower.length != word.length) return null
        val readingLp by lazy { CtcForward.logProb(ev, word) }
        val qualifying = HashSet<String>()
        var cand: String? = null
        for (a in anchors) {
            if (a.length != lower.length || a == lower) continue
            val diffs = lower.indices.filter { a[it] != lower[it] }
            if (diffs.size != 1) continue
            val at = diffs[0]
            val letter = OcrCorrector.inCaseOf(a[at].toString(), word[at].toString())
            if (letter.length != 1) continue
            val c = word.substring(0, at) + letter + word.substring(at + 1)
            if (c == word) continue
            if (readingLp == Double.NEGATIVE_INFINITY) return null
            if (readingLp - CtcForward.logProb(ev, c) <= OcrCorrector.MAX_CTC_GAP) {
                qualifying += a
                cand = c
            }
        }
        return if (qualifying.size == 1) cand else null
    }

    private fun result(run: Run, shareFull: Boolean): OcrResult = OcrResult(
        pages = run.pages,
        pageNumbers = run.pages.indices.map { it + 1 },
        failedPages = 0,
        textLeftOut = false,
        fullPages = if (shareFull) run.pages else run.pages.map { String(it.toCharArray()) },
        marks = run.marks,
        fullMarks = if (shareFull) run.marks else run.marks.map { it.toList() },
    )

    @Test
    fun correctionsEqualTheOracleAndAreSingleLetterSubstitutionsFromAnchors() = Prop.forAll(
        "corrector == naive oracle; every correction is a one-letter, case-kept, non-phantom anchor match",
        gen = ::gen, shrink = ::shrink,
    ) { run ->
        val shareFull = run.pages.size % 2 == 0
        val out = OcrCorrector.correct(result(run, shareFull), run.anchors)
        for ((pages, marks) in listOf(out.pages to out.marks, out.fullPages to out.fullMarks)) {
            for (i in run.pages.indices) {
                val text = run.pages[i]
                val newText = pages[i]
                val inMarks = run.marks[i]
                val outMarks = marks.getOrElse(i) { emptyList() }
                ensure(newText.length == text.length) { "length changed on page $i" }
                ensure(outMarks.size == inMarks.size) { "mark count changed on page $i" }
                val expected = text.toCharArray()
                for ((k, m) in inMarks.withIndex()) {
                    val o = outMarks[k]
                    val word = text.substring(m.start, m.end)
                    val want = if (m.kind == OcrMarkKind.DOUBTFUL) oracle(word, m, run.anchors) else null
                    if (want == null) {
                        ensure(o == m) { "mark $m of '$word' changed to $o; the oracle corrects nothing" }
                        continue
                    }
                    want.toCharArray(expected, m.start)
                    val got = newText.substring(m.start, m.end)
                    ensure(o.kind == OcrMarkKind.CORRECTED && o.original == word && got == want) {
                        "'$word' -> '$got' ($o), oracle '$want'"
                    }
                    // No phantom (HR-2), one letter (rule c), from an anchor (rule f), within the gap (rule d).
                    val diffs = word.indices.filter { word[it] != got[it] }
                    ensure(diffs.size == 1) { "'$word' -> '$got' is not one substitution" }
                    ensure(got.lowercase(Locale.ROOT) in run.anchors) { "'$got' is not an anchor" }
                    val gap = CtcForward.logProb(m.ctc!!, word) - CtcForward.logProb(m.ctc!!, got)
                    ensure(gap <= OcrCorrector.MAX_CTC_GAP) { "'$word' -> '$got' at gap $gap" }
                    // FR-2: the new letter keeps the case of the one it replaces.
                    val at = diffs[0]
                    ensure(!(word[at].isUpperCase() && got[at].isLowerCase()) && !(word[at].isLowerCase() && got[at].isUpperCase())) {
                        "'$word' -> '$got' changed the letter case"
                    }
                }
                // The corrected text is the original with exactly the listed substitutions.
                ensure(String(expected) == newText) { "page $i: '$newText' but expected '${String(expected)}'" }
            }
            // Export text (the shown pages) round-trips to the reading through the corrections list.
            val list = OcrCorrector.corrections(pages, marks)
            ensure(list.size == marks.sumOf { ms -> ms.count { it.kind == OcrMarkKind.CORRECTED } }) { "corrections list incomplete" }
        }
        // Idempotent: running it again on its own output changes nothing.
        ensure(OcrCorrector.correct(out, run.anchors) == out) { "a second pass changed the text" }
    }

    @Test
    fun cancellationAtAnyPointLeavesNoPartialState() = Prop.forAll(
        "a cancel at any checkActive call throws and leaves the input result untouched",
        gen = { r -> gen(r) to r.between(1, 4) }, shrink = { (run, k) -> shrink(run).map { it to k } },
    ) { (run, k) ->
        val input = result(run, false)
        val snapshot = input.copy(pages = input.pages.toList(), marks = input.marks.map { it.toList() })
        var calls = 0
        val cancelled = try {
            OcrCorrector.correct(input, run.anchors) { if (++calls >= k) throw IllegalStateException("cancel") }
            false
        } catch (e: IllegalStateException) {
            true
        }
        ensure(input == snapshot) { "input changed" }
        // Every page passes a check, so with marks and anchors present a cancel at call 1 always stops it.
        val works = run.anchors.isNotEmpty() && run.marks.any { it.isNotEmpty() }
        if (works && k == 1) ensure(cancelled) { "checkActive was not called before the first page" }
    }

    @Test
    fun theRunAnchorSetIsCappedAndFirstPagesWin() = Prop.forAll(
        "addAnchors never grows past MAX_RUN_ANCHORS and keeps the first distinct words", cases = 40,
        gen = { r -> Pair(r.between(OcrLimits.MAX_RUN_ANCHORS - 30, OcrLimits.MAX_RUN_ANCHORS + 5), r.nextLong()) },
        show = { "start=${it.first} seed=${it.second}" },
    ) { (start, seed) ->
        val r = SplittableRandom(seed)
        val set = HashSet<String>()
        repeat(start) { set += "w$it" }
        val words = List(r.between(0, 80)) { if (r.chance(0.3)) "W${r.nextInt(start + 1)}" else "n${r.nextInt(100)}" }
        val before = set.size
        OcrCorrector.addAnchors(set, words)
        val expected = HashSet<String>().apply { addAll((0 until start).map { "w$it" }) }
        for (w in words) { if (expected.size >= OcrLimits.MAX_RUN_ANCHORS) break; expected += w.lowercase(Locale.ROOT) }
        ensure(set.size <= maxOf(before, OcrLimits.MAX_RUN_ANCHORS)) { "set grew to ${set.size}" }
        ensure(set == expected) { "kept ${set.size} words, expected ${expected.size}" }
    }
}
