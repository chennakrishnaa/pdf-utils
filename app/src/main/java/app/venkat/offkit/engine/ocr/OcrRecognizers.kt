package app.venkat.offkit.engine.ocr

import android.content.Context
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.OcrEngineKind

/** How the two texts of a page are built from recognised lines (one rule per [OcrEngineKind]). */
interface OcrTextRule {
    /** Every non-blank word. Lines end in '\n'; a blank line separates paragraphs. */
    fun fullText(lines: List<OcrLine>): String

    /** [fullText] without what the rule leaves out (the default view). */
    fun filteredText(lines: List<OcrLine>): String
}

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
    // Replaced by the PaddleOCR recogniser once it is built.
    OcrEngineKind.PADDLE -> PaddleRecognizerNotBuilt
}

/**
 * Stand-in for the PaddleOCR recogniser until it is built: every call throws
 * [UnsupportedOperationException], which [app.venkat.offkit.engine.ops.OcrPageOp] answers as
 * `Err(Io)` (in the UI: the page could not be read); the engine process carries on.
 */
object PaddleRecognizerNotBuilt : OcrRecognizer {
    override fun recognize(gray: ByteArray, width: Int, height: Int, dpi: Int, job: JobControl): List<OcrLine> =
        throw UnsupportedOperationException("paddle recogniser not built")
}
