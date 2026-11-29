package app.venkat.offkit.engine.ocr.paddle

import ai.onnxruntime.OrtException
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.OcrEngineLoadException
import app.venkat.offkit.engine.isOutOfMemoryFailure
import app.venkat.offkit.engine.ocr.PaddleRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer

/**
 * FR-4: only genuine load failures of the Enhanced engine are [OcrEngineLoadException] (the UI's
 * fallback signal); running out of memory takes the out-of-memory route. Uses the host ONNX
 * Runtime (as [PaddleOrtEndToEndTest]).
 */
class PaddleLoadFailureTest {
    private val gray = ByteArray(16) { -1 }

    private fun failureOf(openModel: (String) -> ByteBuffer, dictionary: () -> List<String> = { listOf("a") }): Throwable {
        try {
            PaddleRecognizer(openModel, dictionary).recognize(gray, 4, 4, 300, JobControl.None)
        } catch (t: Throwable) {
            return t
        }
        fail("no failure")
        throw AssertionError()
    }

    private fun direct(bytes: ByteArray): ByteBuffer = ByteBuffer.allocateDirect(bytes.size).put(bytes).also { it.flip() }

    @Test
    fun aModelTheRuntimeCannotParseIsALoadFailure() {
        val t = failureOf({ direct(ByteArray(64) { 7 }) })
        assertTrue("$t", t is OcrEngineLoadException)
        assertTrue("${t.cause}", t.cause is OrtException)
    }

    @Test
    fun aModelFileThatCannotBeOpenedIsALoadFailure() {
        val t = failureOf({ throw IOException("asset missing") })
        assertTrue("$t", t is OcrEngineLoadException)
    }

    @Test
    fun aRuntimeThatDoesNotLinkIsALoadFailure() {
        val t = failureOf({ throw UnsatisfiedLinkError("dlopen failed: libonnxruntime.so") })
        assertTrue("$t", t is OcrEngineLoadException)
        assertTrue(t.cause is UnsatisfiedLinkError)
    }

    @Test
    fun outOfMemoryDuringTheLoadIsNotALoadFailure() {
        val oom = OutOfMemoryError("Failed to allocate a 40000000 byte allocation")
        val t = failureOf({ throw oom })
        assertSame(oom, t)
        assertTrue(isOutOfMemoryFailure(t))
    }

    @Test
    fun anUnexpectedExceptionIsNotALoadFailure() {
        val t = failureOf({ throw IllegalStateException("something else") })
        assertFalse("$t", t is OcrEngineLoadException)
    }

    @Test
    fun aDictionaryThatDoesNotReadIsALoadFailure() {
        val models = PaddleOrtEndToEndTest.Companion::map
        assertTrue(failureOf(models, { throw IOException("unreadable") }) is OcrEngineLoadException)
        assertTrue(failureOf(models, { emptyList() }) is OcrEngineLoadException)
        // The shipped model has 438 classes: a one-entry dictionary does not fit it.
        assertTrue(failureOf(models, { listOf("a") }) is OcrEngineLoadException)
    }

    @Test
    fun ortAllocationFailuresAreOutOfMemoryAndOthersAreNot() {
        for (msg in listOf(
            "Failed to allocate memory for requested buffer of size 123456789",
            "Memory allocation failed. Size=123",
            "Allocation failed.",
            "std::bad_alloc",
            "Not enough memory",
            "Out of memory when trying to allocate dimensions array",
        )) {
            for (code in listOf(OrtException.OrtErrorCode.ORT_FAIL, OrtException.OrtErrorCode.ORT_RUNTIME_EXCEPTION)) {
                val e = OrtException(code, msg)
                assertTrue(msg, isAllocationFailure(e))
                val oom = asOutOfMemory(e)
                assertNotNull(msg, oom)
                assertSame(e, oom!!.cause)
                assertTrue(isOutOfMemoryFailure(oom))
            }
        }
        for (msg in listOf("Failed to load model because protobuf parsing failed.", "Invalid model", "No graph was found in the protobuf.")) {
            val e = OrtException(OrtException.OrtErrorCode.ORT_INVALID_PROTOBUF, msg)
            assertFalse(msg, isAllocationFailure(e))
            assertNull(asOutOfMemory(e))
        }
        assertEquals(false, isAllocationFailure(OrtException("model output is not float32")))
    }
}
