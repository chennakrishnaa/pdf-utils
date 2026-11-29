package app.venkat.offkit.feature.ocr

import app.venkat.offkit.engine.OcrEngineLoadException
import app.venkat.offkit.engine.PdfError

/**
 * Failures that may say the Enhanced engine cannot run on this device, not that the PDF is bad.
 * The ViewModel acts on one only during an Enhanced run and only while no page of that run was
 * recognised yet: then the run stops and the user is offered the Standard engine (RD-1). After an
 * Enhanced page was read the engine evidently loads here, and the failure is an ordinary one
 * (FR-4).
 *
 * One explicit signal decides, the same in this process and across the engine process boundary
 * (FR-5):
 * - `Io` whose cause is an [OcrEngineLoadException]: raised only by the Enhanced recogniser's load
 *   path (the recogniser's first-call load in the engine: native runtime does not link, a model cannot be opened or
 *   parsed, the dictionary is invalid) and by the engine when it has no recogniser for the kind
 *   (`OcrPageOp`). `EngineWire` carries it as an explicit error kind and rebuilds an
 *   [OcrEngineLoadException]; a reply without that kind is a plain `IOException`, never a fallback.
 * - [PdfError.NotImplemented]: the engine answered that it cannot do OCR at all.
 * - [PdfError.EngineCrashed]: the `:engine` process died during the call with the app in the
 *   foreground (a native crash, out of memory, killed by the system).
 *
 * Not: any other `Io`, also a [LinkageError] or [UnsupportedOperationException] (for example from
 * the MuPDF render that runs inside the same page call: Standard would fail the same way),
 * [PdfError.OutOfMemory] (an ONNX Runtime allocation failure arrives as this), [PdfError.Cancelled],
 * [PdfError.WrongPassword], [PdfError.Encrypted], [PdfError.Corrupt], [PdfError.EngineUnavailable]
 * (the engine could not be reached or the app was in the background; trying again usually works),
 * [PdfError.TimedOut].
 */
internal fun enhancedCannotRun(error: PdfError): Boolean = when (error) {
    PdfError.EngineCrashed, PdfError.NotImplemented -> true
    is PdfError.Io -> error.cause is OcrEngineLoadException
    else -> false
}
