package app.venkat.offkit.feature.ocr

import app.venkat.offkit.core.textexport.TextExport
import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.feature.reader.ReaderDocState

/** Limits of the "Extract text" tool. */
object ExtractLimits {
    /** A page whose text layer has at least this many non-whitespace characters is not recognised. */
    const val MIN_TEXT_LAYER_CHARS = 50

    /** Most text one run keeps, in chars; the run stops when it is reached. */
    const val MAX_TOTAL_CHARS = 5_000_000

    /** A range longer than this shows the "this can take several minutes" note. */
    const val LONG_RANGE_PAGES = 50

    /** Most chars of one page shown in the preview (the whole page is still exported). */
    const val PREVIEW_PAGE_CHARS = 10_000
}

/** Why the page range cannot be used. */
enum class RangeProblem {
    /** From or To is empty or not a whole number. */
    NOT_A_NUMBER,

    /** From or To is below 1 or past the last page. */
    OUT_OF_RANGE,

    /** From is after To. */
    FROM_AFTER_TO,
}

/**
 * One variant of the text of a run: [pages] in page order. The counts are worked out once, here,
 * so switching between variants on the main thread costs nothing.
 */
class OcrText(val pages: List<String>, private val marks: List<List<OcrMark>> = emptyList()) {
    /** The marks of page entry [index] (offsets into `pages[index]`), empty when it has none. */
    fun marksOf(index: Int): List<OcrMark> = marks.getOrNull(index).orEmpty()

    /**
     * Some page shows a doubtful mark: one that ends within the part of its page the result
     * screen shows ([capText] to [ExtractLimits.PREVIEW_PAGE_CHARS], as `PageBlock` cuts it), so
     * the note on the dotted underline appears only when a word is actually underlined.
     */
    val hasMarks: Boolean = marks.withIndex().any { (i, ms) ->
        val shown = pages.getOrNull(i)?.let { capText(it, ExtractLimits.PREVIEW_PAGE_CHARS).length } ?: 0
        ms.any { it.kind == OcrMarkKind.DOUBTFUL && it.end <= shown }
    }

    /** Words the corrector changed ([OcrCorrector]), first reading and corrected, in page order. */
    val corrections: List<OcrCorrector.Correction> = OcrCorrector.corrections(pages, marks)

    /** Pages that gave some text. */
    val pagesWithText: Int = pages.count { it.isNotBlank() }

    /** No page gave any text: the actions are disabled. */
    val isBlank: Boolean get() = pagesWithText == 0

    /** Length of [TextExport.joinPages] of [pages], without building it. */
    val joinedLength: Long = pages.sumOf { it.length.toLong() } + 2L * (pages.size - 1).coerceAtLeast(0)
}

/** What one run produced. Memory only: never saved, never written to disk except by an export. */
data class OcrResult(
    /**
     * Text of every page read, in page order (empty for a blank page or one that could not be read),
     * without the words recognition was unsure about. This is the default view.
     */
    val pages: List<String>,
    /** 1-based number of the page each entry of [pages] came from. */
    val pageNumbers: List<Int>,
    /** Pages whose recognition failed. */
    val failedPages: Int,
    /** Some text was left out: a page's text was cut by the engine, or the run reached [ExtractLimits.MAX_TOTAL_CHARS]. */
    val textLeftOut: Boolean,
    /**
     * Every recognised word of each page ("Show uncertain text"). An entry equal to the one in
     * [pages] is the same String object, so nothing is held twice.
     */
    val fullPages: List<String> = pages,
    /** At least one page went to recognition (not only text layers): the engine mattered. */
    val recognised: Boolean = false,
    /**
     * The marks of each entry of [pages] ([OcrMark], offsets into that page's text; doubtful
     * words of the Enhanced engine, and words [OcrCorrector] changed). Shorter than [pages] or
     * empty: the rest have none.
     */
    val marks: List<List<OcrMark>> = emptyList(),
    /** The marks of each entry of [fullPages], as [marks]. */
    val fullMarks: List<List<OcrMark>> = marks,
) {
    /** The default variant. */
    val filtered: OcrText = OcrText(pages, marks)

    /** The variant with every recognised word. */
    val full: OcrText = if (fullPages === pages) filtered else OcrText(fullPages, fullMarks)

    /** At least one page left out uncertain words: the "Show uncertain text" switch is offered. */
    val hasUncertain: Boolean = full !== filtered && pages.indices.any { pages[it] != fullPages[it] }

    /** Corrections exist only in lines shown under "Show uncertain text" (F1): the result screen says so. */
    val correctionsOnlyInUncertain: Boolean get() = hasUncertain && filtered.corrections.isEmpty() && full.corrections.isNotEmpty()

    /** The variant shown when the switch is [showUncertain]. */
    fun text(showUncertain: Boolean): OcrText = if (showUncertain) full else filtered

    /** Pages that gave some text, in the default variant. */
    val pagesWithText: Int get() = filtered.pagesWithText

    /** No page gave any text in the default variant. */
    val isBlank: Boolean get() = filtered.isBlank

    /** Joined length of the default variant. */
    val joinedLength: Long get() = filtered.joinedLength
}

/** A long-running export started from the result. */
enum class OcrBusy { SAVING, SHARING }

/** One-off messages of the result screen. */
enum class OcrMessage {
    /** Copied (shown on Android 12 and older; later versions show their own notice). */
    COPIED,
    COPY_TOO_LARGE,
    COPY_FAILED,
    SAVED,
    SAVE_FAILED,
    SHARE_FAILED,
}

/** State of the "Extract text" screen. */
sealed interface OcrState {
    /** No PDF: the picker button. */
    data object Empty : OcrState

    /** Copying the picked PDF and reading its pages. */
    data object Opening : OcrState

    /** The picked PDF needs a password ([prompt] drives the reader's password prompt). */
    data class Locked(val prompt: ReaderDocState.Locked) : OcrState

    /**
     * A PDF of [pageCount] pages is open; [from] and [to] are the range as typed (1-based),
     * [problem] why it cannot be used, or null.
     */
    data class Ready(
        val name: String,
        val pageCount: Int,
        val from: String,
        val to: String,
        val problem: RangeProblem?,
    ) : OcrState {
        /** Pages in the range, or 0 while it is invalid. */
        val rangePages: Int get() = if (problem != null) 0 else to.trim().toInt() - from.trim().toInt() + 1
    }

    /** Reading page [current] (1-based position in the run) of [total]. */
    data class Running(val name: String, val current: Int, val total: Int) : OcrState

    /**
     * The run ended. [showUncertain] is the "Show uncertain text" switch (off for each new run).
     * [exportedFiltered] and [exportedFull]: that variant was copied, saved or shared (both at
     * once when the result has no uncertain text, as they are then the same).
     */
    data class Done(
        val name: String,
        val result: OcrResult,
        val showUncertain: Boolean = false,
        val exportedFiltered: Boolean = false,
        val exportedFull: Boolean = false,
        /** The recognition engine of the run (named in the summary when [OcrResult.recognised]). */
        val engine: OcrEngineKind = OcrEngineKind.TESSERACT,
    ) : OcrState {
        /** The variant on screen, which Copy, Save as Word and Share use. */
        val shown: OcrText get() = result.text(showUncertain)

        /** The variant on screen was copied, saved or shared. */
        val exported: Boolean get() = if (showUncertain) exportedFull else exportedFiltered

        /**
         * Back asks before discarding: the variant on screen has text and was not exported. So after
         * an export, turning the switch asks again only until that other view is exported too, and
         * turning it back to an exported view does not ask.
         */
        val needsDiscardConfirm: Boolean get() = !exported && !shown.isBlank

        /** The default view is blank only because every word was uncertain: say so, point to the switch. */
        val onlyUncertainText: Boolean get() = !showUncertain && result.filtered.isBlank && !result.full.isBlank
    }

    /**
     * Opening failed, or [error] stopped the run. [name] of the PDF, when known. [offerStandard]:
     * the Enhanced engine could not run on this device ([enhancedCannotRun]); the screen says so
     * and offers "Try the Standard engine".
     */
    data class Failed(val error: PdfError, val name: String?, val offerStandard: Boolean = false) : OcrState
}

/** [from] and [to] (as typed) checked against [pageCount]: null when usable. */
fun rangeProblem(from: String, to: String, pageCount: Int): RangeProblem? {
    val f = from.trim().toIntOrNull()
    val t = to.trim().toIntOrNull()
    return when {
        f == null || t == null -> RangeProblem.NOT_A_NUMBER
        f < 1 || t < 1 || f > pageCount || t > pageCount -> RangeProblem.OUT_OF_RANGE
        f > t -> RangeProblem.FROM_AFTER_TO
        else -> null
    }
}

/** The engine "Try the other engine" switches to. */
fun OcrEngineKind.other(): OcrEngineKind = when (this) {
    OcrEngineKind.TESSERACT -> OcrEngineKind.PADDLE
    OcrEngineKind.PADDLE -> OcrEngineKind.TESSERACT
}

/** The marks of [marks] that lie wholly within the first [length] chars (after [capText]). */
fun clipMarks(marks: List<OcrMark>, length: Int): List<OcrMark> =
    if (marks.all { it.end <= length }) marks else marks.filter { it.end <= length }

/** Number of characters in [s] that are not whitespace. */
fun nonWhitespaceCount(s: String): Int = s.count { !it.isWhitespace() }

/** [s] cut to at most [max] chars, never between the two halves of a surrogate pair. */
fun capText(s: String, max: Int): String {
    if (s.length <= max) return s
    var end = max.coerceAtLeast(0)
    if (end > 0 && Character.isHighSurrogate(s[end - 1])) end--
    return s.substring(0, end)
}
