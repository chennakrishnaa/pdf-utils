package app.venkat.offkit.engine.ocr

import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.OcrMarkKind
import java.util.Locale

/**
 * Builds the page text from the lines of the PaddleOCR recogniser, with or without the
 * low-confidence ones ("Enhanced" in the UI), and marks the doubtful words of the lines it keeps.
 *
 * Each word carries two scores: [OcrWord.lineConfidence], its detected line's score (mean
 * character probability x 100), and [OcrWord.confidence], its own lowest character probability
 * x 100. Lines are kept or dropped on the line score only (the rule was tuned on measurements):
 *
 * 1. [filteredText] keeps a line when its line confidence (the highest [OcrWord.lineConfidence]
 *    of its words: a text row may join several detected boxes) is at least
 *    [MIN_LINE_CONFIDENCE] and its words hold a letter or digit. Otherwise the whole line is left
 *    out.
 * 2. [fullText] keeps every line with a non-blank word.
 * 3. In both texts a word of a line rule 1 keeps is marked [OcrMarkKind.DOUBTFUL] when its own
 *    confidence is below [DOUBTFUL_WORD_CONFIDENCE] and it holds a letter or digit. Words of
 *    dropped lines are not marked (in the full text the whole line is already uncertain).
 *
 * Blank words are skipped in both texts. Lines and paragraphs are laid out exactly as for
 * Tesseract ([OcrConfidenceFilter.build]): words joined by a space, a blank line between
 * paragraphs, no blank lines left where a line disappeared.
 *
 * For the corrector (A2, `feature/ocr/OcrCorrector`, in the UI process, over all pages of a
 * run): each doubtful mark carries its word's characters with their alternatives at or above
 * [ALTERNATIVE_FLOOR] ([candidatesOf]), and [anchorWords] lists the page's confidently read
 * letters-only words. The engine itself never changes a word.
 */
object PaddleConfidenceFilter : OcrTextRule {
    /** Lowest line confidence (score times 100) at which a line is kept in the filtered text. */
    const val MIN_LINE_CONFIDENCE = 80f

    /**
     * A word of a kept line whose own confidence (lowest character probability x 100) is below
     * this is marked doubtful. Measured on the three clean printed A4 fixture pages
     * (`PaddleOrtEndToEndTest`): see [isDoubtful]'s test for the share of words marked.
     */
    const val DOUBTFUL_WORD_CONFIDENCE = 50f

    /** An alternative character below this probability (0 to 1) is not sent to the corrector. */
    const val ALTERNATIVE_FLOOR = 0.02f

    /** A word of a kept line with at least this own confidence (and letters only, 4+ long) is an anchor. */
    const val ANCHOR_WORD_CONFIDENCE = 90f

    /** Shortest anchor word, in UTF-16 units (the corrector corrects no shorter word either). */
    const val MIN_ANCHOR_LENGTH = 4

    override fun fullText(lines: List<OcrLine>): String = OcrConfidenceFilter.build(lines, ::nonBlankWords)

    override fun filteredText(lines: List<OcrLine>): String = OcrConfidenceFilter.build(lines, ::keptWords)

    override fun fullMarked(lines: List<OcrLine>): MarkedText = OcrConfidenceFilter.buildMarked(lines, ::nonBlankWords, ::markOf, ::candidatesOf)

    override fun filteredMarked(lines: List<OcrLine>): MarkedText = OcrConfidenceFilter.buildMarked(lines, ::keptWords, ::markOf, ::candidatesOf)

    /** The words of [line] the rule keeps: all its non-blank words, or none. */
    fun keptWords(line: OcrLine): List<OcrWord> {
        val words = nonBlankWords(line)
        if (words.isEmpty()) return words
        if (words.maxOf { it.lineConfidence } < MIN_LINE_CONFIDENCE) return emptyList()
        return if (words.any { w -> w.text.any { it.isLetterOrDigit() } }) words else emptyList()
    }

    /**
     * The anchor words of a page: distinct (case ignored, first spelling kept) words of lines the
     * filtered text keeps, that are not doubtful, consist of letters only ([Character.isLetter]
     * for every code point; no digits, no punctuation), are [MIN_ANCHOR_LENGTH] to
     * [OcrLimits.MAX_ANCHOR_UNITS] units long and have an own confidence of at least
     * [ANCHOR_WORD_CONFIDENCE]. At most [OcrLimits.MAX_ANCHORS], in reading order.
     */
    override fun anchorWords(lines: List<OcrLine>): List<String> {
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (line in lines) {
            for (w in keptWords(line)) {
                if (out.size >= OcrLimits.MAX_ANCHORS) return out
                val t = w.text.trim()
                if (t.length < MIN_ANCHOR_LENGTH || t.length > OcrLimits.MAX_ANCHOR_UNITS) continue
                if (w.confidence < ANCHOR_WORD_CONFIDENCE || isDoubtful(w) || !isLettersOnly(t)) continue
                if (seen.add(t.lowercase(Locale.ROOT))) out.add(t)
            }
        }
        return out
    }

    /**
     * The candidates sent for doubtful [word]: its characters, each with its alternatives at or
     * above [ALTERNATIVE_FLOOR] (at most [OcrLimits.MAX_CANDIDATE_ALTERNATIVES]). None when the
     * characters do not spell the word or it is longer than [OcrLimits.MAX_CANDIDATE_CHARS].
     */
    fun candidatesOf(word: OcrWord): List<OcrChar> {
        val t = word.text.trim()
        if (word.chars.isEmpty() || t.length > OcrLimits.MAX_CANDIDATE_CHARS) return emptyList()
        if (word.chars.joinToString("") { it.text } != t) return emptyList()
        return word.chars.map { c ->
            c.copy(alternatives = c.alternatives.filter { it.probability >= ALTERNATIVE_FLOOR }.take(OcrLimits.MAX_CANDIDATE_ALTERNATIVES))
        }
    }

    /** Every code point of [s] is a letter. */
    fun isLettersOnly(s: String): Boolean = s.isNotEmpty() && s.codePoints().allMatch { Character.isLetter(it) }

    /** [word] is doubtful: low own confidence, and it holds a letter or digit. */
    fun isDoubtful(word: OcrWord): Boolean =
        word.confidence < DOUBTFUL_WORD_CONFIDENCE && word.text.any { it.isLetterOrDigit() }

    private fun markOf(line: OcrLine, word: OcrWord): OcrMarkKind? =
        if (isDoubtful(word) && keptWords(line).isNotEmpty()) OcrMarkKind.DOUBTFUL else null

    private fun nonBlankWords(line: OcrLine): List<OcrWord> = line.words.filter { it.text.isNotBlank() }
}
