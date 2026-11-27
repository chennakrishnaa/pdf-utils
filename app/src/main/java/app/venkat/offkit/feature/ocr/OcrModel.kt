package app.venkat.offkit.feature.ocr

import app.venkat.offkit.core.textexport.TextExport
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

/** What one run produced. Memory only: never saved, never written to disk except by an export. */
data class OcrResult(
    /** Text of every page read, in page order (empty for a blank page or one that could not be read). */
    val pages: List<String>,
    /** 1-based number of the page each entry of [pages] came from. */
    val pageNumbers: List<Int>,
    /** Pages whose recognition failed. */
    val failedPages: Int,
    /** Some text was left out: a page's text was cut by the engine, or the run reached [ExtractLimits.MAX_TOTAL_CHARS]. */
    val textLeftOut: Boolean,
) {
    /** Pages that gave some text. */
    val pagesWithText: Int = pages.count { it.isNotBlank() }

    /** No page gave any text: the actions are disabled. */
    val isBlank: Boolean get() = pagesWithText == 0

    /** Length of [TextExport.joinPages] of [pages], without building it. */
    val joinedLength: Long = pages.sumOf { it.length.toLong() } + 2L * (pages.size - 1).coerceAtLeast(0)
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

    /** The run ended; [exported] once the text was copied, saved or shared. */
    data class Done(val name: String, val result: OcrResult, val exported: Boolean = false) : OcrState

    /** Opening failed, or [error] stopped the run. [name] of the PDF, when known. */
    data class Failed(val error: PdfError, val name: String?) : OcrState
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

/** Number of characters in [s] that are not whitespace. */
fun nonWhitespaceCount(s: String): Int = s.count { !it.isWhitespace() }

/** [s] cut to at most [max] chars, never between the two halves of a surrogate pair. */
fun capText(s: String, max: Int): String {
    if (s.length <= max) return s
    var end = max.coerceAtLeast(0)
    if (end > 0 && Character.isHighSurrogate(s[end - 1])) end--
    return s.substring(0, end)
}
