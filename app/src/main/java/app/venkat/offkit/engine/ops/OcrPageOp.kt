package app.venkat.offkit.engine.ops

import app.venkat.offkit.engine.EngineStack
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfInputException
import app.venkat.offkit.engine.PdfInputs
import app.venkat.offkit.engine.PdfOcrText
import app.venkat.offkit.engine.RenderLimits
import app.venkat.offkit.engine.ScanMemo
import app.venkat.offkit.engine.isOutOfMemoryFailure
import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.OcrEngineLoadException
import app.venkat.offkit.engine.ocr.OcrRecognizer
import app.venkat.offkit.engine.ocr.ocrTextRuleFor
import com.artifex.mupdf.fitz.ColorSpace
import com.artifex.mupdf.fitz.Cookie
import com.artifex.mupdf.fitz.DrawDevice
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Page
import com.artifex.mupdf.fitz.Pixmap
import com.artifex.mupdf.fitz.Rect
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Implementation of [app.venkat.offkit.engine.PdfPageRenderer.ocrPage]: page text obtained by
 * recognising a render.
 *
 * Pre-checks exactly as [RenderPageOp] (and [PageTextOp]): [PdfInputs.openForReader] with the
 * [ScanMemo] key (size, object-stream pre-scan, Encrypted / WrongPassword / Corrupt), page index,
 * [checkPageAnnots], [RenderImageGate] (memoised per page, shared with renders). So a page the
 * reader would refuse to draw is refused here with the same error.
 *
 * Render: the page (contents, annotations, widgets, as the reader draws it) into a DeviceGray
 * pixmap cleared to white, at [scaleFor] (300 dpi, scaled down to [OcrLimits.MAX_PIXELS] and
 * [OcrLimits.MAX_SIDE]), with a [Cookie] that a watcher thread aborts on cancel. The document,
 * page and pixmap are freed before recognition, so MuPDF's memory and Tesseract's do not add up.
 *
 * Recognition: the recogniser of the request's [OcrEngineKind] ([recognizers], asked inside the
 * op's error handling, so a provider or recogniser that throws is an `Err`, never a crash) on the
 * packed gray bytes gives words with confidences; from them that kind's rule ([ocrTextRuleFor]:
 * [app.venkat.offkit.engine.ocr.OcrConfidenceFilter] for Tesseract,
 * [app.venkat.offkit.engine.ocr.PaddleConfidenceFilter] for Paddle) builds the full text and the
 * filtered text (low-confidence words or lines left out). Each is cleaned with [OcrLimits.clean] (XML 1.0 characters only, '\n' line ends, cut at
 * [maxUnits]) and [out] receives, as UTF-8, the filtered text followed by the full text
 * ([OcrLimits.readTexts]). The rule's marks (doubtful words, Enhanced only) are moved along by
 * [OcrLimits.cleanMarked] and travel in the reply ([PdfOcrText.Ok.marks]), the doubtful ones with
 * their characters' candidates, beside the page's anchor words ([PdfOcrText.Ok.anchors]). The filtered text's words are a subsequence of the full text's, so it
 * is never the longer one.
 *
 * Cancellation: polled before opening, before the render, during it (cookie), before and after
 * recognition (the recogniser also stops early when it can). With no recogniser for the kind the
 * op answers `Err(Io(OcrEngineLoadException))` before opening the file (this engine cannot do OCR
 * with that kind: the UI's one fallback signal, `feature/ocr/OcrFallback.kt`). On any non-Ok
 * outcome [out] is deleted.
 */
class OcrPageOp(
    private val recognizers: (OcrEngineKind) -> OcrRecognizer?,
    private val maxUnits: Int = OcrLimits.MAX_UNITS,
) {
    /** One [recognizer] for every kind (tests). */
    constructor(recognizer: OcrRecognizer?, maxUnits: Int = OcrLimits.MAX_UNITS) : this({ _: OcrEngineKind -> recognizer }, maxUnits)

    fun run(
        pdf: File,
        page: Int,
        out: File,
        job: JobControl,
        password: String? = null,
        engine: OcrEngineKind = OcrEngineKind.TESSERACT,
    ): PdfOcrText {
        val result = try {
            out.delete()
            EngineStack.run {
                try {
                    ocr(pdf, page, out, job, password, engine)
                } catch (e: PdfInputException) {
                    PdfOcrText.Err(e.error)
                }
            }
        } catch (t: Throwable) {
            PdfOcrText.Err(classifyRenderFailure(t))
        }
        if (result !is PdfOcrText.Ok) {
            try { out.delete() } catch (ignored: Throwable) { /* best effort */ }
        }
        return result
    }

    private fun ocr(pdf: File, index: Int, out: File, job: JobControl, password: String?, engine: OcrEngineKind): PdfOcrText {
        val recognizer = recognizers(engine)
            ?: return PdfOcrText.Err(PdfError.Io(OcrEngineLoadException("no recogniser for ${engine.wireName}")))
        if (index < 0) return invalid("page $index < 0")
        if (job.isCancelled()) return PdfOcrText.Err(PdfError.Cancelled)
        val image = render(pdf, index, job, password) ?: return PdfOcrText.Err(PdfError.Cancelled)
        if (image is Rendered.Refused) return image.err
        image as Rendered.Gray
        if (job.isCancelled()) return PdfOcrText.Err(PdfError.Cancelled)
        val lines = recognizer.recognize(image.bytes, image.width, image.height, image.dpi, job)
        if (job.isCancelled()) return PdfOcrText.Err(PdfError.Cancelled)
        // The last line's '\n' is dropped first, so it never counts as text past the cap.
        val rule = ocrTextRuleFor(engine)
        val fullRaw = rule.fullMarked(lines)
        val filteredRaw = rule.filteredMarked(lines)
        val (full, fullCut, fullMarks) = OcrLimits.cleanMarked(fullRaw.text.trimEnd('\n'), fullRaw.marks, maxUnits)
        val (filtered, filteredCut, marks) = OcrLimits.cleanMarked(filteredRaw.text.trimEnd('\n'), filteredRaw.marks, maxUnits)
        out.writeText(filtered + full, Charsets.UTF_8)
        return PdfOcrText.Ok(filtered.length, full.length, filteredCut || fullCut, marks, fullMarks, rule.anchorWords(lines))
    }

    private sealed interface Rendered {
        class Gray(val bytes: ByteArray, val width: Int, val height: Int, val dpi: Int) : Rendered
        class Refused(val err: PdfOcrText.Err) : Rendered
    }

    /** The page as packed gray bytes, a refusal, or null when cancelled. */
    private fun render(pdf: File, index: Int, job: JobControl, password: String?): Rendered? {
        val memo = ScanMemo.keyOf(pdf, password)
        val doc = PdfInputs.openForReader(pdf, password, memo)
        try {
            if (job.isCancelled()) return null
            val count = doc.countPages()
            if (index >= count) return Rendered.Refused(invalid("page $index past the end ($count pages)"))
            checkPageAnnots(doc, index)
            if (memo == null || !ScanMemo.pagePassed(memo, index)) {
                PdfInputs.checkGraph { RenderImageGate.checkPage(doc, index) { job.isCancelled() } }
                if (memo != null) ScanMemo.rememberPage(memo, index)
            }
            val page = loading { doc.loadPage(index) }
            try {
                val bounds = loading { page.bounds }
                val dims = pageDimsOf(bounds) ?: return Rendered.Refused(PdfOcrText.Err(PdfError.Corrupt))
                if (job.isCancelled()) return null
                val scale = scaleFor(dims)
                val w = RenderLimits.scaledWidth(dims, scale).toInt()
                val h = RenderLimits.scaledHeight(dims, scale).toInt()
                val bytes = draw(page, bounds, scale, w, h, job) ?: return null
                val dpi = (scale * 72.0).roundToInt().coerceAtLeast(1)
                return Rendered.Gray(bytes, w, h, dpi)
            } finally {
                page.destroy()
            }
        } finally {
            doc.destroy()
        }
    }

    /** Draws the whole page in gray on white; returns `w * h` packed bytes, or null if cancelled. */
    private fun draw(page: Page, b: Rect, s: Float, w: Int, h: Int, job: JobControl): ByteArray? {
        val ctm = Matrix(s, 0f, 0f, s, -b.x0 * s, -b.y0 * s)
        val pix = Pixmap(ColorSpace.DeviceGray, 0, 0, w, h, false)
        try {
            pix.clear(255)
            val cookie = Cookie()
            try {
                val watcher = CancelWatcher(job, cookie)
                watcher.start()
                try {
                    val dev = DrawDevice(pix)
                    try {
                        page.run(dev, ctm, cookie)
                        dev.close()
                    } finally {
                        dev.destroy()
                    }
                } catch (e: RuntimeException) {
                    if (job.isCancelled()) return null
                    throw e
                } finally {
                    watcher.stopAndJoin()
                }
                if (job.isCancelled() || watcher.aborted) return null
            } finally {
                cookie.destroy()
            }
            val stride = pix.stride
            check(pix.numberOfComponents == 1 && pix.width == w && pix.height == h && stride >= w) {
                "unexpected pixmap layout n=${pix.numberOfComponents} stride=$stride ${pix.width}x${pix.height}"
            }
            val samples = pix.samples
            if (stride == w) return samples
            val packed = ByteArray(w * h)
            for (y in 0 until h) System.arraycopy(samples, y * stride, packed, y * w, w)
            return packed
        } finally {
            pix.destroy()
        }
    }

    private fun invalid(reason: String) = PdfOcrText.Err(PdfError.Io(IllegalArgumentException(reason)))

    private inline fun <T> loading(block: () -> T): T = try {
        block()
    } catch (e: RuntimeException) {
        if (e is PdfInputException || isOutOfMemoryFailure(e)) throw e
        throw PdfInputException(PdfError.Corrupt, e)
    }

    /** As in [RenderPageOp]: polls [job] while `Page.run` runs and aborts [cookie] on cancel. */
    private class CancelWatcher(private val job: JobControl, private val cookie: Cookie) {
        @Volatile private var stop = false
        @Volatile var aborted = false
            private set
        private val thread = Thread({
            try {
                while (!stop) {
                    if (job.isCancelled()) {
                        cookie.abort()
                        aborted = true
                        return@Thread
                    }
                    Thread.sleep(WATCH_MS)
                }
            } catch (ignored: InterruptedException) {
                // Asked to stop.
            }
        }, "offkit-ocr-cancel").apply { isDaemon = true }

        fun start() = thread.start()

        fun stopAndJoin() {
            stop = true
            thread.interrupt()
            var interrupted = false
            while (true) {
                try {
                    thread.join()
                    break
                } catch (e: InterruptedException) {
                    interrupted = true
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    companion object {
        private const val WATCH_MS = 50L

        /**
         * Pixels per PDF point for the OCR render of a page of [dims]: [OcrLimits.DPI] / 72,
         * reduced so the render has at most [OcrLimits.MAX_PIXELS] pixels and [OcrLimits.MAX_SIDE]
         * pixels a side (sizes by [RenderLimits.scaledWidth] / [RenderLimits.scaledHeight]).
         */
        fun scaleFor(dims: PageDims): Float {
            val w = dims.widthPt.toDouble()
            val h = dims.heightPt.toDouble()
            var s = min(
                OcrLimits.DPI / 72.0,
                min(sqrt(OcrLimits.MAX_PIXELS / (w * h)), min(OcrLimits.MAX_SIDE / w, OcrLimits.MAX_SIDE / h)),
            ).toFloat()
            // ceil() may add a pixel row or column: shrink until both caps hold.
            repeat(64) {
                val pw = RenderLimits.scaledWidth(dims, s)
                val ph = RenderLimits.scaledHeight(dims, s)
                if (pw * ph <= OcrLimits.MAX_PIXELS && pw <= OcrLimits.MAX_SIDE && ph <= OcrLimits.MAX_SIDE) return s
                s *= 0.999f
            }
            return s
        }
    }
}
