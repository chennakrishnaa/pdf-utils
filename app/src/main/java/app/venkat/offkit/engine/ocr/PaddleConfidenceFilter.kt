package app.venkat.offkit.engine.ocr

import app.venkat.offkit.engine.CtcEvidence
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
 * 3. In both texts a word is marked [OcrMarkKind.DOUBTFUL] when its own confidence is below
 *    [DOUBTFUL_WORD_CONFIDENCE] and it holds a letter or digit. Since F1 this holds for the
 *    words of dropped lines too, which only the full text contains (so they can be corrected
 *    there); anchors still come from kept lines only.
 *
 * Blank words are skipped in both texts. Lines and paragraphs are laid out exactly as for
 * Tesseract ([OcrConfidenceFilter.build]): words joined by a space, a blank line between
 * paragraphs, no blank lines left where a line disappeared.
 *
 * For the corrector (A2, `feature/ocr/OcrCorrector`, in the UI process, over all pages of a
 * run): each doubtful mark carries the model's CTC evidence over its word's time span
 * ([evidenceOf], [CtcEvidence]), and [anchorWords] lists the page's confidently read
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

    /** Characters that end a line with a word split over two lines: hyphen-minus, U+2010 hyphen, soft hyphen. */
    val HYPHENS: Set<Char> = setOf('-', '‐', '­')

    /** A word of a kept line with at least this own confidence (and letters only, 4+ long) is an anchor. */
    const val ANCHOR_WORD_CONFIDENCE = 90f

    /** Shortest anchor word, in UTF-16 units (the corrector corrects no shorter word either). */
    const val MIN_ANCHOR_LENGTH = 4

    override fun fullText(lines: List<OcrLine>): String = OcrConfidenceFilter.build(lines, ::nonBlankWords)

    override fun filteredText(lines: List<OcrLine>): String = OcrConfidenceFilter.build(lines, ::keptWords)

    override fun fullMarked(lines: List<OcrLine>): MarkedText = OcrConfidenceFilter.buildMarked(lines, ::nonBlankWords, ::markOf, ::evidenceOf)

    override fun filteredMarked(lines: List<OcrLine>): MarkedText = OcrConfidenceFilter.buildMarked(lines, ::keptWords, ::markOf, ::evidenceOf)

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
     *
     * The first word of a line that follows a line ending in a hyphen ([HYPHENS]) is never an
     * anchor: it may be the tail of a word split over the two lines ("docu-" / "ment"). The
     * check looks at the line before in reading order, whether or not it was kept and also across
     * a paragraph or column break (a word split at the foot of a column continues at the top of
     * the next). The hyphen-ended word itself is not letters only, so it is never an anchor either.
     */
    override fun anchorWords(lines: List<OcrLine>): List<String> {
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        var afterHyphen = false
        for (line in lines) {
            val nonBlank = nonBlankWords(line)
            if (nonBlank.isEmpty()) continue
            val tail = afterHyphen
            afterHyphen = nonBlank.last().text.trim().lastOrNull()?.let { it in HYPHENS } == true
            for ((i, w) in keptWords(line).withIndex()) {
                if (out.size >= OcrLimits.MAX_ANCHORS) return out
                if (i == 0 && tail) continue
                val t = w.text.trim()
                if (t.length < MIN_ANCHOR_LENGTH || t.length > OcrLimits.MAX_ANCHOR_UNITS) continue
                if (w.confidence < ANCHOR_WORD_CONFIDENCE || isDoubtful(w) || !isLettersOnly(t)) continue
                if (seen.add(t.lowercase(Locale.ROOT))) out.add(t)
            }
        }
        return out
    }

    /**
     * The evidence sent with doubtful [word]: its [OcrWord.ctc] when the corrector could look at
     * the word (letters only, [MIN_ANCHOR_LENGTH] to [OcrLimits.MAX_EVIDENCE_UNITS] units, its
     * characters spelling it, one step each); null otherwise.
     */
    fun evidenceOf(word: OcrWord): CtcEvidence? {
        val ev = word.ctc ?: return null
        val t = word.text.trim()
        if (t.length > OcrLimits.MAX_EVIDENCE_UNITS || t.length < MIN_ANCHOR_LENGTH || !isLettersOnly(t)) return null
        if (word.chars.joinToString("") { it.text } != t) return null
        return ev
    }

    /** Every code point of [s] is a letter. */
    fun isLettersOnly(s: String): Boolean = s.isNotEmpty() && s.codePoints().allMatch { Character.isLetter(it) }

    /** [word] is doubtful: low own confidence, and it holds a letter or digit. */
    fun isDoubtful(word: OcrWord): Boolean =
        word.confidence < DOUBTFUL_WORD_CONFIDENCE && word.text.any { it.isLetterOrDigit() }

    /** Same rule in every line (F1): in the full text the words of dropped lines are marked too. */
    @Suppress("UNUSED_PARAMETER")
    private fun markOf(line: OcrLine, word: OcrWord): OcrMarkKind? = if (isDoubtful(word)) OcrMarkKind.DOUBTFUL else null

    private fun nonBlankWords(line: OcrLine): List<OcrWord> = line.words.filter { it.text.isNotBlank() }
}
