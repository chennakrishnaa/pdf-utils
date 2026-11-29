package app.venkat.offkit.feature.ocr

import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter
import java.util.Locale

/**
 * Corrects doubtful words of an Enhanced run from words read confidently elsewhere in the same
 * run (task A2). Pure: no Android types, no state; runs in the UI process after every page of a
 * run is recognised, because each page is its own engine request and the confident copy of a
 * word may be on another page.
 *
 * Inputs per page: the text, its marks (a [OcrMarkKind.DOUBTFUL] mark carries the model's CTC
 * evidence over the word's time span, [OcrMark.ctc]) and, for the whole run, the anchor words
 * the engine sent (`PdfOcrText.Ok.anchors`: letters only, 4+ long, own confidence at least
 * [PaddleConfidenceFilter.ANCHOR_WORD_CONFIDENCE], never doubtful, from kept lines only).
 * Doubtful words of lines only the full text holds are marked and corrected there too (F1).
 *
 * A doubtful word is corrected only when all of these hold:
 * - a. it is letters only and at least [PaddleConfidenceFilter.MIN_ANCHOR_LENGTH] long;
 * - b. it does not itself equal an anchor (case ignored);
 * - c. a candidate is an anchor of the same length that differs from the reading in exactly one
 *   position, case ignored; its spelling is the reading with that one letter replaced by the
 *   anchor's;
 * - d. with the CTC forward algorithm over the mark's evidence ([CtcForward]), the gap
 *   ln P(reading) - ln P(candidate) is at most [MAX_CTC_GAP] nats;
 * - e. exactly one distinct anchor (case ignored) qualifies; two or more give no correction;
 * - f. anchors come from the whole run and only from words that were not doubtful (the engine
 *   sends only such words, and no word that starts a line after a hyphenated line end).
 *
 * The corrected word keeps the reading's other characters; the replacing letter takes the case
 * of the character it replaces (upper or lower case), whatever case the anchor has; a replaced
 * character without case (or a letter whose case change would change its length) takes the
 * anchor's letter as given. Its mark becomes
 * [OcrMarkKind.CORRECTED] with [OcrMark.original] the first reading. The text keeps its length,
 * so no other mark moves. Words not corrected stay [OcrMarkKind.DOUBTFUL]. Running the corrector
 * on its own output changes nothing.
 */
object OcrCorrector {
    /** One correction, for the list on the result screen. */
    data class Correction(val original: String, val corrected: String)

    /** The anchors of a run, lower-cased, for lookup. */
    fun anchorSet(anchors: Iterable<String>): Set<String> = anchors.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }

    /**
     * [result] with its doubtful words corrected in both variants from [anchors] (all pages of
     * the run). Unchanged entries keep their objects, so a page equal in both variants stays one
     * String; [result] itself when nothing changes.
     */
    fun correct(result: OcrResult, anchors: Set<String>): OcrResult {
        if (anchors.isEmpty() || result.marks.all { it.isEmpty() } && result.fullMarks.all { it.isEmpty() }) return result
        val (pages, marks) = correctPages(result.pages, result.marks, anchors)
        val (fullPages, fullMarks) = if (result.fullPages === result.pages && result.fullMarks === result.marks) {
            pages to marks
        } else {
            val fp = ArrayList<String>(result.fullPages.size)
            val fm = ArrayList<List<OcrMark>>(result.fullMarks.size)
            for (i in result.fullPages.indices) {
                val m = result.fullMarks.getOrNull(i)
                val shared = i < result.pages.size && result.fullPages[i] === result.pages[i] && m === result.marks.getOrNull(i)
                val (t, ms) = if (shared) pages[i] to marks.getOrElse(i) { emptyList() } else correctPage(result.fullPages[i], m.orEmpty(), anchors)
                fp += t
                if (i < result.fullMarks.size) fm += ms
            }
            fp to fm
        }
        if (pages == result.pages && fullPages == result.fullPages && marks == result.marks && fullMarks == result.fullMarks) return result
        return result.copy(pages = pages, fullPages = fullPages, marks = marks, fullMarks = fullMarks)
    }

    /** [correctPage] for every page; [marks] may be shorter than [pages]. */
    fun correctPages(pages: List<String>, marks: List<List<OcrMark>>, anchors: Set<String>): Pair<List<String>, List<List<OcrMark>>> {
        val outPages = ArrayList<String>(pages.size)
        val outMarks = ArrayList<List<OcrMark>>(marks.size)
        for (i in pages.indices) {
            val (t, m) = correctPage(pages[i], marks.getOrNull(i).orEmpty(), anchors)
            outPages += t
            if (i < marks.size) outMarks += m
        }
        return outPages to outMarks
    }

    /** One page: [text] and its [marks] corrected from [anchors] (lower-cased, [anchorSet]). */
    fun correctPage(text: String, marks: List<OcrMark>, anchors: Set<String>): Pair<String, List<OcrMark>> {
        if (marks.none { it.kind == OcrMarkKind.DOUBTFUL } || anchors.isEmpty()) return text to marks
        var chars: CharArray? = null
        val out = ArrayList<OcrMark>(marks.size)
        for (m in marks) {
            val fixed = if (m.kind == OcrMarkKind.DOUBTFUL && m.start >= 0 && m.end <= text.length && m.start < m.end) {
                corrected(text.substring(m.start, m.end), m, anchors)
            } else {
                null
            }
            if (fixed == null) {
                out += m
                continue
            }
            val buf = chars ?: text.toCharArray().also { chars = it }
            check(fixed.length == m.end - m.start) // same length: no later offset moves
            fixed.toCharArray(buf, m.start)
            out += OcrMark(m.start, m.end, OcrMarkKind.CORRECTED, original = text.substring(m.start, m.end))
        }
        val buf = chars ?: return text to marks
        return String(buf) to out
    }

    /** The corrected reading of [word] (marked by [mark]), or null when a rule says no. */
    internal fun corrected(word: String, mark: OcrMark, anchors: Set<String>): String? {
        // a. letters only, long enough (so digits are never touched).
        if (word.length < PaddleConfidenceFilter.MIN_ANCHOR_LENGTH || !PaddleConfidenceFilter.isLettersOnly(word)) return null
        // b. the reading itself is confirmed elsewhere: leave it.
        if (word.lowercase(Locale.ROOT) in anchors) return null
        val ev = mark.ctc ?: return null
        val lower = word.lowercase(Locale.ROOT)
        if (lower.length != word.length) return null
        var readingLp = Double.NaN
        var result: String? = null
        for (anchor in anchors) {
            // c. same length, exactly one position differs (case ignored).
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
            // The new letter in the case of the one it replaces.
            val letter = inCaseOf(anchor[at].toString(), word[at].toString())
            if (letter.length != 1) continue
            val candidate = word.substring(0, at) + letter + word.substring(at + 1)
            if (readingLp.isNaN()) readingLp = CtcForward.logProb(ev, word)
            if (readingLp == Double.NEGATIVE_INFINITY) return null
            // d. the model's own evidence finds the candidate nearly as likely as the reading.
            val gap = readingLp - CtcForward.logProb(ev, candidate)
            if (!(gap <= MAX_CTC_GAP)) continue
            // e. exactly one distinct anchor qualifies.
            if (result != null) return null
            result = candidate
        }
        return result
    }

    /**
     * The gap (ln P(reading) - ln P(candidate), nats) of every same-length anchor one letter away
     * from doubtful [word], for diagnostics and tests: anchor (lower case) to gap. Empty without evidence.
     */
    internal fun gaps(word: String, mark: OcrMark, anchors: Set<String>): Map<String, Double> {
        val ev = mark.ctc ?: return emptyMap()
        val lower = word.lowercase(Locale.ROOT)
        if (lower.length != word.length) return emptyMap()
        val out = LinkedHashMap<String, Double>()
        val readingLp by lazy { CtcForward.logProb(ev, word) }
        for (anchor in anchors) {
            if (anchor.length != lower.length || anchor == lower) continue
            val at = lower.indices.filter { anchor[it] != lower[it] }.singleOrNull() ?: continue
            val letter = inCaseOf(anchor[at].toString(), word[at].toString())
            if (letter.length != 1) continue
            out[anchor] = readingLp - CtcForward.logProb(ev, word.substring(0, at) + letter + word.substring(at + 1))
        }
        return out
    }

    /**
     * Largest gap, in nats, between the CTC log probability of the reading and of the corrected
     * spelling at which a correction is made. Measured (F1): a misread handwritten name on a real
     * scan had a gap of 3.0, while correctly read confident words were at least 10.1 from their
     * nearest different same-length anchor.
     */
    const val MAX_CTC_GAP = 5.0

    /**
     * [alt] in the case of [read], the character it replaces: upper-cased when [read] is an
     * upper-case letter, lower-cased when it is a lower-case one, as given otherwise (no case) or
     * when changing its case would change its length.
     */
    internal fun inCaseOf(alt: String, read: String): String {
        val cp = read.codePointAt(0)
        val cased = when {
            Character.isUpperCase(cp) -> alt.uppercase(Locale.ROOT)
            Character.isLowerCase(cp) -> alt.lowercase(Locale.ROOT)
            else -> alt
        }
        return if (cased.length == alt.length) cased else alt
    }

    /** The corrections of one variant, in page and text order. */
    fun corrections(pages: List<String>, marks: List<List<OcrMark>>): List<Correction> {
        val out = ArrayList<Correction>()
        for ((i, ms) in marks.withIndex()) {
            val t = pages.getOrNull(i) ?: continue
            for (m in ms) {
                if (m.kind != OcrMarkKind.CORRECTED || m.original == null || m.end > t.length || m.start >= m.end) continue
                out += Correction(m.original, t.substring(m.start, m.end))
            }
        }
        return out
    }
}
