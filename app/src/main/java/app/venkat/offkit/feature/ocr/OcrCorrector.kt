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
 * Inputs per page: the text, its marks (a [OcrMarkKind.DOUBTFUL] mark carries the word's
 * characters with their probabilities and alternatives, [OcrMark.chars]) and, for the whole run,
 * the anchor words the engine sent (`PdfOcrText.Ok.anchors`: letters only, 4+ long, own
 * confidence at least [PaddleConfidenceFilter.ANCHOR_WORD_CONFIDENCE], never doubtful).
 *
 * A doubtful word is corrected only when all of these hold:
 * - a. it is letters only and at least [PaddleConfidenceFilter.MIN_ANCHOR_LENGTH] long;
 * - b. it does not itself equal an anchor (case ignored);
 * - c. replacing exactly one character by one of that character's sent alternatives (same
 *   length, so no insertion or deletion) gives a string equal to an anchor, case ignored;
 * - d. that character's own probability is below the doubtful threshold
 *   ([PaddleConfidenceFilter.DOUBTFUL_WORD_CONFIDENCE] / 100);
 * - e. exactly one distinct anchor (case ignored) is reachable that way over all positions and
 *   alternatives;
 * - f. anchors come from the whole run and only from words that were not doubtful (the engine
 *   sends only such words; doubtful words' texts are never anchors here).
 *
 * The corrected word keeps the reading's other characters and takes the alternative as the
 * model gave it (the anchor's letter case is not copied). Its mark becomes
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
        val cs = mark.chars
        if (cs.isEmpty() || cs.joinToString("") { it.text } != word) return null
        val threshold = PaddleConfidenceFilter.DOUBTFUL_WORD_CONFIDENCE / 100f
        var reached: String? = null
        var result: String? = null
        var offset = 0
        for (c in cs) {
            val at = offset
            offset += c.text.length
            // d. only a character the model was unsure of.
            if (!(c.probability < threshold)) continue
            for (alt in c.alternatives) {
                // c. one substitution, same length.
                if (alt.text == c.text || alt.text.length != c.text.length) continue
                val candidate = word.substring(0, at) + alt.text + word.substring(at + c.text.length)
                val key = candidate.lowercase(Locale.ROOT)
                if (key !in anchors) continue
                // e. exactly one distinct anchor.
                if (reached != null && reached != key) return null
                reached = key
                if (result == null) result = candidate
            }
        }
        return result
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
