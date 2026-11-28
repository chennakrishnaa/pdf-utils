package app.venkat.offkit.engine.ocr

/** One recognised word: its [text] and Tesseract's word [confidence] (0 to 100). */
data class OcrWord(val text: String, val confidence: Float)

/**
 * One recognised text line, words in reading order. [newParagraph]: the line starts a paragraph
 * (Tesseract's paragraph or block boundary); in the text a blank line comes before it.
 */
data class OcrLine(val words: List<OcrWord>, val newParagraph: Boolean = false)

/**
 * Builds the page text from recognised words, with or without the low-confidence ones.
 *
 * Signatures, stamps, logos, pen strokes and handwriting come out of Tesseract as short garbage
 * words with low word confidence, while printed text scores
 * about 90 to 96. The rule (tuned on a scanned certificate set and on clean 300 dpi print with
 * desktop Tesseract 5.5 and the app's `eng` model; on clean print it dropped none of 1008
 * words of a Times page and, of 497 words of a Markdown-heavy Helvetica page, three words that
 * Tesseract itself scored 0 to 14):
 *
 * 1. A word is kept when its confidence is at least [MIN_WORD_CONFIDENCE].
 * 2. A word below that is still kept when it reaches [MIN_RESCUED_CONFIDENCE] and the mean
 *    confidence of the other words on its line is at least [MIN_LINE_CONTEXT]: Tesseract
 *    sometimes scores a correct word low inside a cleanly printed line (on clean print "a job"
 *    scored 28), while garbage sits on lines of garbage.
 * 3. A line whose kept words hold no letter or digit is left out (lone "=", "———", "|" from
 *    decoration). A line or paragraph left with nothing disappears; no blank lines pile up.
 *
 * Blank words (Tesseract reports some empty words in figures) are skipped in both texts. No word
 * list or language knowledge is used.
 */
object OcrConfidenceFilter : OcrTextRule {
    /** Words at or above this confidence are always kept. */
    const val MIN_WORD_CONFIDENCE = 40f

    /** Lowest confidence a word may have and still be kept for its line ([MIN_LINE_CONTEXT]). */
    const val MIN_RESCUED_CONFIDENCE = 20f

    /** Mean confidence of the other words of a line at which its weaker words are kept. */
    const val MIN_LINE_CONTEXT = 80f

    /** Every non-blank word. Lines end in '\n'; a blank line separates paragraphs. */
    override fun fullText(lines: List<OcrLine>): String = build(lines) { line -> line.words.filter { it.text.isNotBlank() } }

    /** [fullText] without the words and lines the rule leaves out (the default view). */
    override fun filteredText(lines: List<OcrLine>): String = build(lines, ::keptWords)

    /** The words of [line] that the rule keeps, in order (empty: the whole line is left out). */
    fun keptWords(line: OcrLine): List<OcrWord> {
        val words = line.words.filter { it.text.isNotBlank() }
        val total = words.sumOf { it.confidence.toDouble() }
        val kept = words.filter { w ->
            w.confidence >= MIN_WORD_CONFIDENCE || (
                w.confidence >= MIN_RESCUED_CONFIDENCE && words.size > 1 &&
                    (total - w.confidence) / (words.size - 1) >= MIN_LINE_CONTEXT
                )
        }
        return if (kept.any { w -> w.text.any { it.isLetterOrDigit() } }) kept else emptyList()
    }

    /**
     * The text of [lines], each line holding the [words] picked from it: kept words joined by one
     * space, lines ending in '\n', a blank line before a line that starts a paragraph. A line with
     * no word picked disappears; its paragraph start carries over to the next line that has words.
     * Shared with [PaddleConfidenceFilter], so both engines lay text out the same way.
     */
    internal inline fun build(lines: List<OcrLine>, words: (OcrLine) -> List<OcrWord>): String {
        val sb = StringBuilder()
        var paragraphBreak = false
        for (line in lines) {
            if (line.newParagraph) paragraphBreak = true
            val kept = words(line)
            if (kept.isEmpty()) continue
            if (paragraphBreak && sb.isNotEmpty()) sb.append('\n')
            paragraphBreak = false
            kept.joinTo(sb, " ") { it.text.trim() }
            sb.append('\n')
        }
        return sb.toString()
    }
}
