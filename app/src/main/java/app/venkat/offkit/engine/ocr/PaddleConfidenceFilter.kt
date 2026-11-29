package app.venkat.offkit.engine.ocr

import app.venkat.offkit.engine.OcrMarkKind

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
 * For a later correction step: the words of the lines handed to [filteredMarked] / [fullMarked]
 * carry [OcrWord.chars] (each character with its probability and its top alternatives, from
 * `paddle/CtcDecoder`). A corrector belongs here, inside `engine/` (the alternatives never leave
 * the `:engine` process): rewrite the doubtful word's text before the texts are built and add a
 * mark of a new kind holding the original reading ([app.venkat.offkit.engine.OcrMark.original]).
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

    override fun fullText(lines: List<OcrLine>): String = OcrConfidenceFilter.build(lines, ::nonBlankWords)

    override fun filteredText(lines: List<OcrLine>): String = OcrConfidenceFilter.build(lines, ::keptWords)

    override fun fullMarked(lines: List<OcrLine>): MarkedText = OcrConfidenceFilter.buildMarked(lines, ::nonBlankWords, ::markOf)

    override fun filteredMarked(lines: List<OcrLine>): MarkedText = OcrConfidenceFilter.buildMarked(lines, ::keptWords, ::markOf)

    /** The words of [line] the rule keeps: all its non-blank words, or none. */
    fun keptWords(line: OcrLine): List<OcrWord> {
        val words = nonBlankWords(line)
        if (words.isEmpty()) return words
        if (words.maxOf { it.lineConfidence } < MIN_LINE_CONFIDENCE) return emptyList()
        return if (words.any { w -> w.text.any { it.isLetterOrDigit() } }) words else emptyList()
    }

    /** [word] is doubtful: low own confidence, and it holds a letter or digit. */
    fun isDoubtful(word: OcrWord): Boolean =
        word.confidence < DOUBTFUL_WORD_CONFIDENCE && word.text.any { it.isLetterOrDigit() }

    private fun markOf(line: OcrLine, word: OcrWord): OcrMarkKind? =
        if (isDoubtful(word) && keptWords(line).isNotEmpty()) OcrMarkKind.DOUBTFUL else null

    private fun nonBlankWords(line: OcrLine): List<OcrWord> = line.words.filter { it.text.isNotBlank() }
}
