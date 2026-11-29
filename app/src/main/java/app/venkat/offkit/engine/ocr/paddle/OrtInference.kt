package app.venkat.offkit.engine.ocr.paddle

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import app.venkat.offkit.engine.OcrEngineLoadException
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.FloatBuffer

/**
 * [PaddleInference] over one ONNX Runtime session. This file is the only one that imports
 * `ai.onnxruntime` (`scripts/verify.sh` checks that no other file under `src/main` names it), and it
 * runs only in the `:engine` process: [OrtPaddleModels.open] is called by
 * [app.venkat.offkit.engine.ocr.PaddleRecognizer] on the first Enhanced OCR request.
 *
 * Each call creates the input tensor, runs the session, copies the first output into a
 * [PaddleTensor] and closes the input tensor and the result before returning, so no native
 * tensor outlives the call. A single call cannot be interrupted.
 */
class OrtInference internal constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
) : PaddleInference {
    private val inputName: String = session.inputNames.first()

    override fun run(input: FloatArray, shape: IntArray): PaddleTensor = try {
        runOnce(input, shape)
    } catch (e: OrtException) {
        throw asOutOfMemory(e) ?: e
    }

    private fun runOnce(input: FloatArray, shape: IntArray): PaddleTensor {
        val dims = LongArray(shape.size) { shape[it].toLong() }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), dims).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val out = result.get(0) as? OnnxTensor ?: throw OrtException("model output is not a tensor")
                val outShape = out.info.shape
                val buf = out.floatBuffer ?: throw OrtException("model output is not float32")
                val data = FloatArray(buf.remaining())
                buf.get(data)
                return PaddleTensor(data, IntArray(outShape.size) { Math.toIntExact(outShape[it]) })
            }
        }
    }
}

/**
 * The detection and recognition sessions of the Enhanced engine, created once per `:engine`
 * process and kept until [close].
 *
 * Session options: CPU execution provider only (no NNAPI or XNNPACK), [threads] intra-op
 * threads, one inter-op thread, sequential execution, every graph optimisation. The runtime
 * (`app/libs/`, `scripts/build-onnxruntime.sh`) is a minimal build without telemetry; the
 * [OrtEnvironment.setTelemetry] call below has nothing to switch off there and is kept as a second line of defence.
 * The models must be in ORT format (a minimal build cannot parse `.onnx`).
 */
class OrtPaddleModels private constructor(
    private val detSession: OrtSession,
    private val recSession: OrtSession,
    env: OrtEnvironment,
) : Closeable {
    val det: PaddleInference = OrtInference(env, detSession)
    val rec: PaddleInference = OrtInference(env, recSession)

    /** The recognition model's class count (last output dimension), or -1 when it is dynamic. */
    val recClasses: Long =
        (recSession.outputInfo.values.first().info as? TensorInfo)?.shape?.lastOrNull() ?: -1L

    override fun close() {
        try {
            detSession.close()
        } finally {
            recSession.close()
        }
    }

    companion object {
        /** min(4, available processors). */
        fun defaultThreads(): Int = minOf(4, Runtime.getRuntime().availableProcessors()).coerceAtLeast(1)

        /**
         * Creates both sessions from the model bytes [det] and [rec] (direct buffers, for
         * example memory-mapped from the APK; ONNX Runtime parses them into its own memory, the
         * buffers are not needed afterwards).
         *
         * Failures are translated here, the only place that can name [OrtException]: a memory
         * allocation failure ([isAllocationFailure]) is thrown as an [OutOfMemoryError] (the
         * engine's out-of-memory route, `PdfError.OutOfMemory`: it is not a sign that Enhanced
         * cannot run on this device); any other [OrtException] (a model the runtime cannot parse or
         * load) as an [OcrEngineLoadException]. A [LinkageError] (the native runtime does not link)
         * is left to the caller.
         */
        fun open(det: ByteBuffer, rec: ByteBuffer, threads: Int = defaultThreads()): OrtPaddleModels = try {
            openSessions(det, rec, threads)
        } catch (e: OrtException) {
            throw asOutOfMemory(e) ?: OcrEngineLoadException("Enhanced OCR models could not be loaded", e)
        }

        private fun openSessions(det: ByteBuffer, rec: ByteBuffer, threads: Int): OrtPaddleModels {
            val env = OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR, "offkit")
            env.setTelemetry(false)
            OrtSession.SessionOptions().use { opt ->
                opt.setIntraOpNumThreads(threads)
                opt.setInterOpNumThreads(1)
                opt.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
                opt.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                val d = env.createSession(det, opt)
                val r = try {
                    env.createSession(rec, opt)
                } catch (e: Throwable) {
                    d.close()
                    throw e
                }
                return OrtPaddleModels(d, r, env)
            }
        }
    }
}

/**
 * Messages of ONNX Runtime memory allocation failures, lower case: the runtime's own
 * ("Failed to allocate memory for requested buffer of size", "Memory allocation failed.",
 * "Allocation failed."), a C++ `std::bad_alloc` that the C API turns into an error, and the Java
 * binding's ("Not enough memory", "Out of memory when trying to allocate ..."). The runtime has no
 * error code for this: they arrive as `ORT_FAIL` or `ORT_RUNTIME_EXCEPTION` beside many other
 * failures, so the message decides. Taken from the strings of the bundled 1.32.0 libraries.
 */
private val ALLOCATION_FAILURES = listOf(
    "failed to allocate",
    "allocation failed",
    "bad_alloc",
    "not enough memory",
    "out of memory",
)

/** True when [e] reports that ONNX Runtime could not allocate memory. */
internal fun isAllocationFailure(e: OrtException): Boolean {
    val m = e.message?.lowercase(java.util.Locale.ROOT) ?: return false
    return ALLOCATION_FAILURES.any { it in m }
}

/** [e] as an [OutOfMemoryError] (with [e] as its cause) when it is an allocation failure, else null. */
internal fun asOutOfMemory(e: OrtException): OutOfMemoryError? =
    if (isAllocationFailure(e)) OutOfMemoryError("ONNX Runtime: ${e.message}").apply { initCause(e) } else null
