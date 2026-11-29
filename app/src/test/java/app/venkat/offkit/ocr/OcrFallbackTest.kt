package app.venkat.offkit.ocr

import app.venkat.offkit.engine.OcrEngineLoadException
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfOcrText
import app.venkat.offkit.engine.ops.classifyRenderFailure
import app.venkat.offkit.engine.remote.EngineWire
import app.venkat.offkit.feature.ocr.enhancedCannotRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.nio.ReadOnlyBufferException

/**
 * FR-5: [enhancedCannotRun] decides on one signal, and the same failure gets the same answer
 * whether the engine runs in this process (the op's `classifyRenderFailure`) or in `:engine` (the
 * reply through [EngineWire]).
 */
@RunWith(RobolectricTestRunner::class)
class OcrFallbackTest {
    /** The error as an in-process engine answers it, and as it arrives from the engine process. */
    private fun bothWays(t: Throwable): Pair<PdfError, PdfError> {
        val inProcess = classifyRenderFailure(t)
        val wire = (EngineWire.decodeOcr(EngineWire.encodeOcr(PdfOcrText.Err(inProcess))) as PdfOcrText.Err).error
        return inProcess to wire
    }

    @Test
    fun theSameFailureIsClassifiedTheSameInProcessAndAcrossTheWire() {
        val cases = listOf<Pair<Throwable, Boolean>>(
            // The Enhanced recogniser's load path and the engine without a recogniser for the kind.
            OcrEngineLoadException("Enhanced OCR models could not be loaded", IllegalStateException("bad model")) to true,
            OcrEngineLoadException("Enhanced OCR runtime could not be loaded", UnsatisfiedLinkError("no libonnxruntime")) to true,
            OcrEngineLoadException("no recogniser for paddle") to true,
            OcrEngineLoadException("bad OCR dictionary") to true,
            // Render-side linkage errors (MuPDF runs in the same page call): Standard would fail the same.
            UnsatisfiedLinkError("dlopen failed: libmupdf_java.so") to false,
            NoClassDefFoundError("com/artifex/mupdf/fitz/Page") to false,
            ExceptionInInitializerError("fitz") to false,
            VerifyError("bad class") to false,
            AbstractMethodError("run") to false,
            // UnsupportedOperationException that is not about the Enhanced engine.
            UnsupportedOperationException("read-only list") to false,
            ReadOnlyBufferException() to false,
            UnsupportedOperationException() to false,
            // Other failures.
            IOException("disk full") to false,
            IllegalArgumentException("page 9 past the end") to false,
            // An IOException whose message only names the class is not the signal.
            IOException("app.venkat.offkit.engine.OcrEngineLoadException: spoofed") to false,
            // Out of memory, also an ONNX Runtime allocation failure (OrtInference.kt throws it as this).
            OutOfMemoryError("ONNX Runtime: Failed to allocate memory for requested buffer of size 4096") to false,
        )
        for ((t, expected) in cases) {
            val (inProcess, wire) = bothWays(t)
            assertEquals("$t in process", expected, enhancedCannotRun(inProcess))
            assertEquals("$t across the wire", expected, enhancedCannotRun(wire))
        }
        // The allocation failure takes the out-of-memory route both ways.
        val (oomIn, oomWire) = bothWays(OutOfMemoryError("ONNX Runtime: Failed to allocate memory"))
        assertEquals(PdfError.OutOfMemory, oomIn)
        assertEquals(PdfError.OutOfMemory, oomWire)
    }

    @Test
    fun errorKindsWithoutAThrowableAreClassifiedTheSameAcrossTheWire() {
        for ((e, expected) in listOf(
            PdfError.EngineCrashed to true,
            PdfError.NotImplemented to true,
            PdfError.OutOfMemory to false,
            PdfError.TimedOut to false,
            PdfError.EngineUnavailable to false,
            PdfError.Cancelled to false,
            PdfError.Corrupt to false,
            PdfError.WrongPassword to false,
        )) {
            val wire = (EngineWire.decodeOcr(EngineWire.encodeOcr(PdfOcrText.Err(e))) as PdfOcrText.Err).error
            assertEquals(e, wire)
            assertEquals("$e", expected, enhancedCannotRun(e))
            assertEquals("$e across the wire", expected, enhancedCannotRun(wire))
        }
    }

    @Test
    fun aMissingOrUnknownErrorKindIsNotAFallbackCase() {
        val load = EngineWire.encodeOcr(PdfOcrText.Err(PdfError.Io(OcrEngineLoadException("no recogniser for paddle"))))
        val decoded = (EngineWire.decodeOcr(load) as PdfOcrText.Err).error as PdfError.Io
        assertTrue(decoded.cause is OcrEngineLoadException)
        assertEquals("app.venkat.offkit.engine.OcrEngineLoadException: no recogniser for paddle", decoded.cause.message)
        // An engine that does not send the kind (only the class name), or sends one this side does not know.
        load.remove("ioKind")
        val old = (EngineWire.decodeOcr(load) as PdfOcrText.Err).error
        assertFalse(enhancedCannotRun(old))
        load.putString("ioKind", "somethingNew")
        val unknown = (EngineWire.decodeOcr(load) as PdfOcrText.Err).error
        assertFalse(enhancedCannotRun(unknown))
        assertTrue((unknown as PdfError.Io).cause.javaClass == IOException::class.java)
    }
}
