package app.venkat.offkit.engine

import java.io.IOException

/**
 * A recognition engine could not be started on this device: its native library, a model or its
 * dictionary failed to load. Answered per page as `PdfError.Io` (its class name crosses the
 * engine process boundary, `EngineWire`), so the UI can tell it from a problem with the PDF and
 * offer the other engine (`feature/ocr/OcrFallback.kt`).
 */
class OcrEngineLoadException(message: String, cause: Throwable? = null) : IOException(message, cause)
