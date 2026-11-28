package app.venkat.offkit.engine.ocr.paddle

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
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

    override fun run(input: FloatArray, shape: IntArray): PaddleTensor {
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
         * buffers are not needed afterwards). Throws [OrtException] for a model it cannot load.
         */
        fun open(det: ByteBuffer, rec: ByteBuffer, threads: Int = defaultThreads()): OrtPaddleModels {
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
