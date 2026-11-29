package app.venkat.offkit.feature.ocr

import app.venkat.offkit.engine.OcrEngineLoadException
import app.venkat.offkit.engine.PdfError
import java.io.IOException

/**
 * Failures that say the Enhanced engine cannot run on this device, not that the PDF is bad: after
 * one, the run stops and the user is offered the Standard engine (RD-1).
 *
 * - [PdfError.EngineCrashed]: the `:engine` process died during the call with the app in the
 *   foreground (a native crash, out of memory, killed by the system).
 * - [PdfError.NotImplemented], or `Io` caused by [UnsupportedOperationException]: the engine
 *   answered that it has no such recogniser.
 * - `Io` caused by [OcrEngineLoadException] or a [LinkageError] (an unlinked native library, a
 *   class that failed to initialise): the runtime, a model or the dictionary did not load.
 *
 * Not: [PdfError.Cancelled], [PdfError.WrongPassword], [PdfError.Encrypted], [PdfError.Corrupt]
 * (these fail the same with either engine), [PdfError.EngineUnavailable] (the engine could not be
 * reached or the app was in the background; trying again usually works), and per-page failures
 * such as [PdfError.TimedOut] or [PdfError.OutOfMemory], or any other `Io`.
 *
 * An `Io` from the engine process arrives as `IOException("<class>: <message>")` (`EngineWire`);
 * one from an engine in this process carries the original throwable. Both are recognised.
 */
internal fun enhancedCannotRun(error: PdfError): Boolean = when (error) {
    PdfError.EngineCrashed, PdfError.NotImplemented -> true
    is PdfError.Io -> causedByEngineLoad(error.cause)
    else -> false
}

private val LOAD_FAILURE_CLASSES = listOf(
    OcrEngineLoadException::class.java.name,
    UnsupportedOperationException::class.java.name,
    UnsatisfiedLinkError::class.java.name,
    NoClassDefFoundError::class.java.name,
    ExceptionInInitializerError::class.java.name,
)

private fun causedByEngineLoad(cause: Throwable): Boolean {
    var t: Throwable? = cause
    var depth = 0
    while (t != null && depth < 8) {
        if (t is OcrEngineLoadException || t is UnsupportedOperationException || t is LinkageError) return true
        if (t.javaClass == IOException::class.java && wireNamesLoadFailure(t.message)) return true
        t = t.cause
        depth++
    }
    return false
}

/** An `Io` message rebuilt by `EngineWire`: the class name, then nothing or ": <message>". */
private fun wireNamesLoadFailure(message: String?): Boolean {
    val m = message ?: return false
    return LOAD_FAILURE_CLASSES.any { m == it || m.startsWith("$it: ") }
}
