package app.venkat.offkit.engine.ocr

/**
 * Builds the page text from the lines of the PaddleOCR recogniser, with or without the
 * low-confidence ones ("Enhanced" in the UI).
 *
 * PaddleOCR scores whole lines, not words: its recogniser gives each word of a line the LINE's
 * score times 100 as [OcrWord.confidence], so every word of a line has the same confidence. The
 * rule works on lines:
 *
 * 1. [filteredText] keeps a line when its confidence (the highest word confidence of the line,
 *    which is the line's score) is at least [MIN_LINE_CONFIDENCE] and its words hold a letter or
 *    digit. Otherwise the whole line is left out.
 * 2. [fullText] keeps every line with a non-blank word.
 *
 * Blank words are skipped in both texts. Lines and paragraphs are laid out exactly as for
 * Tesseract ([OcrConfidenceFilter.build]): words joined by a space, a blank line between
 * paragraphs, no blank lines left where a line disappeared.
 */
object PaddleConfidenceFilter : OcrTextRule {
    /** Lowest line confidence (score times 100) at which a line is kept in the filtered text. */
    const val MIN_LINE_CONFIDENCE = 80f

    override fun fullText(lines: List<OcrLine>): String = OcrConfidenceFilter.build(lines, ::nonBlankWords)

    override fun filteredText(lines: List<OcrLine>): String = OcrConfidenceFilter.build(lines, ::keptWords)

    /** The words of [line] the rule keeps: all its non-blank words, or none. */
    fun keptWords(line: OcrLine): List<OcrWord> {
        val words = nonBlankWords(line)
        if (words.isEmpty()) return words
        if (words.maxOf { it.confidence } < MIN_LINE_CONFIDENCE) return emptyList()
        return if (words.any { w -> w.text.any { it.isLetterOrDigit() } }) words else emptyList()
    }

    private fun nonBlankWords(line: OcrLine): List<OcrWord> = line.words.filter { it.text.isNotBlank() }
}
