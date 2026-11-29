package app.venkat.offkit.engine.ocr

import android.content.Context
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.OcrEngineLoadException
import app.venkat.offkit.engine.ocr.paddle.OrtPaddleModels
import app.venkat.offkit.engine.ocr.paddle.PaddlePipeline
import java.io.Closeable
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * The Enhanced engine: [PaddlePipeline] (PP-OCRv5 mobile detection + English recognition) on ONNX
 * Runtime. Only the `:engine` process creates one ([ocrRecognizerFor]); the UI process never
 * loads ONNX Runtime (only `engine/ocr/paddle/OrtInference.kt` names its package; `scripts/verify.sh` checks
 * this). Only raw gray pixels reach it.
 *
 * Lazy: the first call memory-maps the two models from the APK (`assets/paddle/`, stored
 * uncompressed), creates the sessions ([OrtPaddleModels]) and the pipeline, and keeps them for
 * the life of the process. No copy of a model is written to disk and none is held on the Java
 * heap (a model that cannot be mapped is read once into a direct buffer instead). A failed load
 * throws [OcrEngineLoadException] (the op answers `Err(Io)`, the per-page error; the UI stops the
 * run and offers the Standard engine when no page of the run was read yet) and is tried again on
 * the next call. Out of memory during the load is an [OutOfMemoryError] (`PdfError.OutOfMemory`). Not thread-safe: the engine runs one request at a time.
 *
 * Cancellation: the pipeline checks [JobControl] between model calls; one model call cannot be
 * interrupted. [dpi] is not used (the pipeline scales the page for detection itself).
 */
class PaddleRecognizer(
    private val openModel: (String) -> ByteBuffer,
    private val readDictionary: () -> List<String>,
) : OcrRecognizer, Closeable {
    constructor(context: Context) : this(
        { name -> mapAsset(context, name) },
        { context.assets.open(DICTIONARY).use(::dictionaryLines) },
    )

    private var models: OrtPaddleModels? = null
    private var pipeline: PaddlePipeline? = null

    override fun recognize(gray: ByteArray, width: Int, height: Int, dpi: Int, job: JobControl): List<OcrLine> {
        require(width > 0 && height > 0 && gray.size.toLong() == width.toLong() * height) { "bad image ${width}x$height" }
        if (job.isCancelled()) return emptyList()
        val p = pipeline ?: init()
        return p.recognize(gray, width, height, job)
    }

    private fun init(): PaddlePipeline {
        // Only a genuine load failure is an OcrEngineLoadException, the one signal on which the UI
        // offers the Standard engine (OcrFallback.kt): a native runtime that does not link
        // (LinkageError), a model file that cannot be opened (IOException) or that the runtime
        // cannot parse (OrtPaddleModels.open translates its OrtException), a dictionary that does
        // not read or does not fit the model. Running out of memory is not: OrtPaddleModels.open
        // throws an ONNX Runtime allocation failure as an OutOfMemoryError, and that, like any
        // other OutOfMemoryError or unexpected exception, is left as it is (PdfError.OutOfMemory
        // or an ordinary per-page Io).
        val m = try {
            OrtPaddleModels.open(openModel(DET_MODEL), openModel(REC_MODEL))
        } catch (e: OcrEngineLoadException) {
            throw e
        } catch (e: IOException) {
            throw OcrEngineLoadException("Enhanced OCR models could not be loaded", e)
        } catch (e: LinkageError) {
            throw OcrEngineLoadException("Enhanced OCR runtime could not be loaded", e)
        }
        try {
            val dict = try {
                readDictionary()
            } catch (e: IOException) {
                throw OcrEngineLoadException("OCR dictionary could not be read", e)
            }
            if (dict.isEmpty() || dict.any { it.isEmpty() }) throw OcrEngineLoadException("bad OCR dictionary")
            if (m.recClasses >= 0 && m.recClasses != dict.size + 2L) {
                throw OcrEngineLoadException("OCR dictionary has ${dict.size} entries, model has ${m.recClasses} classes")
            }
            val p = PaddlePipeline(m.det, m.rec, dict)
            models = m
            pipeline = p
            return p
        } catch (e: Throwable) {
            m.close()
            throw e
        }
    }

    /** Frees both sessions. The next [recognize] loads them again. */
    override fun close() {
        pipeline = null
        models?.let {
            models = null
            try {
                it.close()
            } catch (ignored: Throwable) {
                // Best effort.
            }
        }
    }

    companion object {
        const val DET_MODEL = "paddle/ch_PP-OCRv5_det_mobile.ort"
        const val REC_MODEL = "paddle/en_PP-OCRv5_rec_mobile.ort"
        const val DICTIONARY = "paddle/en_dict.txt"

        /** One dictionary entry per line, UTF-8 (a final newline does not add an entry). */
        fun dictionaryLines(input: InputStream): List<String> = input.reader(Charsets.UTF_8).readLines()

        /**
         * The asset [name] as a read-only mapping of the APK (it must be stored uncompressed:
         * `noCompress += "ort"`), or, when it cannot be mapped, read once into a direct buffer.
         */
        private fun mapAsset(context: Context, name: String): ByteBuffer {
            try {
                context.assets.openFd(name).use { fd ->
                    fd.createInputStream().channel.use { ch ->
                        return ch.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
                    }
                }
            } catch (e: FileNotFoundException) {
                // Compressed in the APK (openFd refuses those) or missing: read it instead.
            }
            context.assets.open(name).use { input ->
                val bytes = input.readBytes()
                return ByteBuffer.allocateDirect(bytes.size).put(bytes).also { it.flip() }
            }
        }
    }
}
