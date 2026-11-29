package app.venkat.offkit.engine.ocr

import android.content.Context
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.OcrMark

/** How the two texts of a page are built from recognised lines (one rule per [OcrEngineKind]). */
interface OcrTextRule {
    /** Every non-blank word. Lines end in '\n'; a blank line separates paragraphs. */
    fun fullText(lines: List<OcrLine>): String

    /** [fullText] without what the rule leaves out (the default view). */
    fun filteredText(lines: List<OcrLine>): String

    /** [fullText] with its marks (offsets into it). None by default (Tesseract). */
    fun fullMarked(lines: List<OcrLine>): MarkedText = MarkedText(fullText(lines), emptyList())

    /** [filteredText] with its marks (offsets into it). None by default (Tesseract). */
    fun filteredMarked(lines: List<OcrLine>): MarkedText = MarkedText(filteredText(lines), emptyList())

    /** The page's anchor words for the corrector (`PdfOcrText.Ok.anchors`). None by default (Tesseract). */
    fun anchorWords(lines: List<OcrLine>): List<String> = emptyList()
}

/** A page text and its [marks], in text order, offsets into [text]. */
class MarkedText(val text: String, val marks: List<OcrMark>)

/** The text rule of [kind]: words with their own confidence for Tesseract, line scores for Paddle. */
fun ocrTextRuleFor(kind: OcrEngineKind): OcrTextRule = when (kind) {
    OcrEngineKind.TESSERACT -> OcrConfidenceFilter
    OcrEngineKind.PADDLE -> PaddleConfidenceFilter
}

/**
 * The recogniser of [kind], created in the `:engine` process only
 * ([app.venkat.offkit.engine.remote.EngineService] hands this to
 * [app.venkat.offkit.engine.MuPdfEngine], which calls it once per kind, on the first OCR request
 * of that kind, and keeps the result).
 */
fun ocrRecognizerFor(kind: OcrEngineKind, context: Context): OcrRecognizer = when (kind) {
    OcrEngineKind.TESSERACT -> TesseractRecognizer(context)
    OcrEngineKind.PADDLE -> PaddleRecognizer(context)
}
