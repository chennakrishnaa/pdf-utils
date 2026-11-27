package app.venkat.offkit.engine.ocr

import android.content.Context
import app.venkat.offkit.engine.JobControl
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * [OcrRecognizer] backed by Tesseract 5 (Tesseract4Android). Only the `:engine` process creates
 * one ([app.venkat.offkit.engine.remote.EngineService]); the UI process never loads its native
 * libraries (no class of `com.googlecode.*` is referenced outside `engine/`, `scripts/verify.sh`
 * checks this).
 *
 * Only raw pixels reach Tesseract (`setImage(byte[], w, h, 1, w)`): never a file or an encoded
 * image, so Leptonica's image decoders never see data from the user's PDF.
 *
 * Lazy: the model is installed ([OcrModel.install] into `noBackupFilesDir/ocr/`) and Tesseract
 * initialised on the first call, then reused for later pages. A failed initialisation throws
 * [IOException] (the op answers `Err(Io)`) and is tried again on the next call. Not thread-safe:
 * the engine runs one request at a time.
 *
 * Cancellation and progress: recognition runs through `getHOCRText`, the only call of this
 * binding that passes Tesseract a monitor; the monitor reports progress on the recognising
 * thread, and there the notifier forwards it to [JobControl.progress] and, once the job is
 * cancelled, calls `stop()` (on the same thread, so the binding's unsynchronised cancel flag is
 * never written from another thread); Tesseract then stops at its next check. The plain text is
 * read afterwards with `getUTF8Text`, which reuses that recognition.
 */
class TesseractRecognizer(
    private val dataRoot: () -> File,
    private val openAsset: (String) -> java.io.InputStream,
) : OcrRecognizer, Closeable {
    constructor(context: Context) : this(
        { File(context.noBackupFilesDir, "ocr") },
        { name -> context.assets.open(name) },
    )

    private var api: TessBaseAPI? = null

    @Volatile private var currentJob: JobControl? = null

    override fun recognize(gray: ByteArray, width: Int, height: Int, dpi: Int, job: JobControl): String {
        require(width > 0 && height > 0 && gray.size.toLong() == width.toLong() * height) { "bad image ${width}x$height" }
        val tess = api ?: init().also { api = it }
        if (job.isCancelled()) return ""
        currentJob = job
        try {
            tess.setImage(gray, width, height, 1, width)
            tess.setVariable("user_defined_dpi", dpi.coerceIn(MIN_DPI, MAX_DPI).toString())
            if (job.isCancelled()) return ""
            tess.getHOCRText(0) // recognises, with the monitor (progress, stop)
            if (job.isCancelled()) return ""
            return tess.getUTF8Text() ?: ""
        } finally {
            currentJob = null
            try {
                tess.clear() // frees the image and the results; keeps the loaded model
            } catch (ignored: Throwable) {
                // Best effort.
            }
        }
    }

    private fun init(): TessBaseAPI {
        val root = OcrModel.install(dataRoot(), openAsset)
        val tess = TessBaseAPI(::onProgress)
        val ok = try {
            tess.init(root.path, OcrModel.languageString, TessBaseAPI.OEM_LSTM_ONLY)
        } catch (e: RuntimeException) {
            tess.recycle()
            throw IOException("Tesseract init failed", e)
        }
        if (!ok) {
            tess.recycle()
            throw IOException("Tesseract init failed")
        }
        tess.pageSegMode = TessBaseAPI.PageSegMode.PSM_AUTO
        return tess
    }

    private fun onProgress(values: TessBaseAPI.ProgressValues) {
        val job = currentJob ?: return
        try {
            if (job.isCancelled()) {
                api?.stop()
            } else {
                job.progress(values.percent.coerceIn(0, 100), 100)
            }
        } catch (ignored: Throwable) {
            // Never throw back into native code.
        }
    }

    /** Frees Tesseract and its model. The next [recognize] initialises again. */
    override fun close() {
        api?.let {
            api = null
            try {
                it.recycle()
            } catch (ignored: Throwable) {
                // Best effort.
            }
        }
    }

    private companion object {
        const val MIN_DPI = 70
        const val MAX_DPI = 2400
    }
}
