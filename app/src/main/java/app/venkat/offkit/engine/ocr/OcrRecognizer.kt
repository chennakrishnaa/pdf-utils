package app.venkat.offkit.engine.ocr

import app.venkat.offkit.engine.JobControl

/**
 * Recognises text in a page image. Runs only in the `:engine` process, on pixels MuPDF rendered
 * there ([app.venkat.offkit.engine.ops.OcrPageOp]); one call at a time.
 *
 * The real one is [TesseractRecognizer]; JVM tests pass a fake, so the MuPDF render is tested
 * without the native OCR library.
 */
interface OcrRecognizer {
    /**
     * The words of the 8-bit grayscale image [gray] (`width * height` bytes, rows top to bottom,
     * no padding, 0 black, 255 white) drawn at [dpi], as text lines in reading order, each word
     * with its confidence. The caller builds the texts ([OcrConfidenceFilter]) and cleans them
     * ([app.venkat.offkit.engine.OcrLimits.clean]). [job] may be cancelled while this runs: the
     * recogniser should stop early when it can (the caller checks [job] afterwards and drops the
     * result) and may report progress. Throws on failure (for example a model that cannot be
     * loaded).
     */
    fun recognize(gray: ByteArray, width: Int, height: Int, dpi: Int, job: JobControl): List<OcrLine>
}
