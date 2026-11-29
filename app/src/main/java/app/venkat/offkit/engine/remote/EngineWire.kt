package app.venkat.offkit.engine.remote

import android.os.Bundle
import android.os.Process
import app.venkat.offkit.core.ImagePreparer
import app.venkat.offkit.core.PreparedImage
import app.venkat.offkit.engine.CompressionLevel
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.OcrEngineLoadException
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.PageSize
import app.venkat.offkit.engine.PdfEngine
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfEstimate
import app.venkat.offkit.engine.PdfOcrText
import app.venkat.offkit.engine.PdfPageInfo
import app.venkat.offkit.engine.PdfPageRenderer
import app.venkat.offkit.engine.PdfRender
import app.venkat.offkit.engine.PdfPageText
import app.venkat.offkit.engine.PageTextFormat
import app.venkat.offkit.engine.PdfResult
import app.venkat.offkit.engine.ReaderPassword
import app.venkat.offkit.engine.RenderLimits
import app.venkat.offkit.engine.RenderRequest
import app.venkat.offkit.engine.ocr.OcrAlternative
import app.venkat.offkit.engine.ocr.OcrCandidate
import java.io.File
import java.io.IOException

/**
 * One [PdfEngine] call as it crosses the process boundary. Only file PATHS travel, never bytes;
 * the engine process re-checks every path ([EngineServer]).
 */
sealed interface EngineRequest {
    /** Every input and output path of the request (validated by the server before running). */
    val paths: List<String>

    /** The output path, or null for [Estimate], [NormalizeImage] and [PageInfo]. */
    val out: String?

    data class ImagesToPdf(
        val images: List<String>,
        val pageSize: PageSize,
        override val out: String,
        val compression: CompressionLevel?,
    ) : EngineRequest {
        override val paths get() = images + out
    }

    data class Estimate(val image: String) : EngineRequest {
        override val paths get() = listOf(image)
        override val out: String? get() = null
    }

    data class Compress(val pdf: String, val level: CompressionLevel, override val out: String) : EngineRequest {
        override val paths get() = listOf(pdf, out)
    }

    data class Merge(val pdfs: List<String>, override val out: String) : EngineRequest {
        override val paths get() = pdfs + out
    }

    data class AppendImages(val pdf: String, val images: List<String>, override val out: String) : EngineRequest {
        override val paths get() = listOf(pdf) + images + out
    }

    /**
     * Decode/normalise the raw image bytes at [raw] into [destDir] as image input [index]
     * ([ImagePreparer]); the reply is [EngineWire.encodePrepared]. Runs in the engine process so
     * platform codecs never see untrusted image data in the UI process.
     */
    data class NormalizeImage(val raw: String, val destDir: String, val index: Int) : EngineRequest {
        override val paths get() = listOf(raw, destDir)
        override val out: String? get() = null
    }

    /**
     * [PdfPageRenderer.pageInfo] of [pdf]; the reply is [EngineWire.encodePageInfo]. [password]
     * (reader requests only) is the one value that is not a path: it travels in the request Bundle,
     * is checked with [app.venkat.offkit.engine.ReaderPassword] on both sides, and is never part of
     * [toString].
     */
    data class PageInfo(val pdf: String, val password: String? = null) : EngineRequest {
        override val paths get() = listOf(pdf)
        override val out: String? get() = null
        override fun toString() = "PageInfo(pdf=$pdf, password=${redacted(password)})"
    }

    /**
     * [PdfPageRenderer.renderPage] of [pdf] into [out]; the reply is [EngineWire.encodeRender].
     * [EngineWire.decodeRequest] rejects a [request] that fails `RenderLimits.check(request, null)`.
     */
    /** [PdfPageRenderer.pageText] of [page] of [pdf] into [out]; the reply is [EngineWire.encodePageText]. */
    data class PageText(val pdf: String, val page: Int, override val out: String, val password: String? = null) : EngineRequest {
        override val paths get() = listOf(pdf, out)
        override fun toString() = "PageText(pdf=$pdf, page=$page, out=$out, password=${redacted(password)})"
    }

    /**
     * [PdfPageRenderer.ocrPage] of [page] of [pdf] into [out] (two UTF-8 texts); the reply is
     * [EngineWire.encodeOcr].
     */
    data class OcrPage(
        val pdf: String,
        val page: Int,
        override val out: String,
        val password: String? = null,
        val engine: OcrEngineKind = OcrEngineKind.TESSERACT,
    ) : EngineRequest {
        override val paths get() = listOf(pdf, out)
        override fun toString() = "OcrPage(pdf=$pdf, page=$page, out=$out, password=${redacted(password)}, engine=${engine.wireName})"
    }

    /**
     * [PdfPageRenderer.decryptCopy] of [pdf] into [out]; the reply is [EngineWire.encodeResult].
     * The engine also requires [pdf] and [out] to share one `reader-*` folder directly under the
     * jobs directory ([EngineServer.checkReaderPair]).
     */
    data class DecryptCopy(val pdf: String, override val out: String, val password: String? = null) : EngineRequest {
        override val paths get() = listOf(pdf, out)
        override fun toString() = "DecryptCopy(pdf=$pdf, out=$out, password=${redacted(password)})"
    }

    data class RenderPage(val pdf: String, val request: RenderRequest, override val out: String, val password: String? = null) : EngineRequest {
        override val paths get() = listOf(pdf, out)
        override fun toString() = "RenderPage(pdf=$pdf, request=$request, out=$out, password=${redacted(password)})"
    }
}

/** How a password appears in `toString`: whether there is one, never its text or length. */
internal fun redacted(password: String?): String = if (password == null) "null" else "<redacted>"

/** Largest image input index accepted by [EngineRequest.NormalizeImage] (file names are `img_NNN`). */
internal const val MAX_IMAGE_INDEX = 99_999

/**
 * Runs [request] on [engine] (or [preparer], or [renderer]): a [PdfResult], a [PdfEstimate] for
 * [EngineRequest.Estimate], a [PreparedImage] for [EngineRequest.NormalizeImage], a [PdfPageInfo]
 * for [EngineRequest.PageInfo] or a [PdfRender] for [EngineRequest.RenderPage].
 */
internal fun EngineRequest.execute(
    engine: () -> PdfEngine,
    preparer: ImagePreparer,
    job: JobControl,
    renderer: () -> PdfPageRenderer = { engine() as PdfPageRenderer },
): Any = when (this) {
    is EngineRequest.NormalizeImage -> preparer.prepareImage(File(raw), File(destDir), index, job)
    is EngineRequest.PageInfo -> renderer().pageInfo(File(pdf), password, job)
    is EngineRequest.RenderPage -> renderer().renderPage(File(pdf), request, File(out), password, job)
    is EngineRequest.PageText -> renderer().pageText(File(pdf), page, File(out), password, job)
    is EngineRequest.OcrPage -> renderer().ocrPage(File(pdf), page, File(out), password, job, this.engine)
    is EngineRequest.DecryptCopy -> renderer().decryptCopy(File(pdf), File(out), password, job)
    else -> execute(engine(), job)
}

private fun EngineRequest.execute(engine: PdfEngine, job: JobControl): Any = when (this) {
    is EngineRequest.NormalizeImage, is EngineRequest.PageInfo, is EngineRequest.RenderPage, is EngineRequest.PageText,
    is EngineRequest.OcrPage, is EngineRequest.DecryptCopy ->
        error("not an engine request")
    is EngineRequest.ImagesToPdf -> engine.imagesToPdf(images.map(::File), pageSize, File(out), job, compression)
    is EngineRequest.Estimate -> engine.estimateImage(File(image))
    is EngineRequest.Compress -> engine.compress(File(pdf), level, File(out), job)
    is EngineRequest.Merge -> engine.merge(pdfs.map(::File), File(out), job)
    is EngineRequest.AppendImages -> engine.appendImages(File(pdf), images.map(::File), File(out), job)
}

/**
 * Bundle encoding of [EngineRequest], [PdfResult], [PdfError], [PdfEstimate], [PreparedImage],
 * [PdfPageInfo] and [PdfRender]. Bundles hold only strings, string arrays, ints, longs, floats and
 * float arrays, so no class loading happens on decode.
 *
 * Every variant round-trips exactly except [PdfError.Io], whose cause cannot cross as a
 * Throwable: it is sent as class name + message and rebuilt as
 * `Io(IOException("<class>: <message>"))` (just `"<class>"` when the message was null).
 */
object EngineWire {
    private const val OP = "op"
    private const val IMAGES = "images"
    private const val PDFS = "pdfs"
    private const val PDF = "pdf"
    private const val OUT = "out"
    private const val PAGE_SIZE = "pageSize"
    private const val LEVEL = "level"
    private const val RAW = "raw"
    private const val DEST_DIR = "destDir"
    private const val INDEX = "index"
    private const val FILE_NAME = "fileName"
    private const val PID = "pid"
    private const val PAGE = "page"
    private const val SCALE = "scale"
    private const val LEFT = "left"
    private const val TOP = "top"
    private const val WIDTH = "width"
    private const val HEIGHT = "height"
    private const val SIZES = "sizes"
    private const val PASSWORD = "password"
    private const val OCR_ENGINE = "ocrEngine"
    private const val FLAGS = "flags"
    private const val FLAG_ENCRYPTED = 1
    private const val FLAG_NO_PRINT = 2
    private const val FLAG_NO_COPY = 4

    private const val KIND = "kind"
    private const val PAGES = "pages"
    private const val BYTES = "bytes"
    private const val ERROR = "error"
    private const val IO_CLASS = "ioClass"
    private const val IO_MESSAGE = "ioMessage"
    /** Present (value [IO_KIND_ENGINE_LOAD]) when an `Io`'s cause is an [OcrEngineLoadException]. */
    private const val IO_KIND = "ioKind"
    private const val IO_KIND_ENGINE_LOAD = "engineLoad"
    private const val ORIGINAL = "original"
    private const val LEVEL_PREFIX = "level_"

    private const val KIND_OK = "ok"
    private const val KIND_ERR = "err"
    private const val KIND_EST_OK = "estOk"
    private const val KIND_EST_ERR = "estErr"
    private const val KIND_IMG_OK = "imgOk"
    private const val KIND_INFO_OK = "infoOk"
    private const val KIND_RENDER_OK = "renderOk"
    private const val KIND_TEXT_OK = "textOk"
    private const val KIND_OCR_OK = "ocrOk"
    private const val UNITS = "units"
    private const val TRUNCATED = "truncated"
    private const val FULL_UNITS = "fullUnits"

    /** Marks of an OCR reply, per text (prefix "" filtered, "full" full): see [encodeMarks]. */
    private const val MARK_RANGES = "markRanges"
    private const val MARK_KINDS = "markKinds"
    private const val MARK_ORIGINALS = "markOriginals"
    private const val FULL_PREFIX = "full:"
    /**
     * Per mark, its uncertain characters' candidates ([encodeCands]); left out when no mark has
     * any. Replaces A2's `markChars` (every character, full floats), which is neither written nor
     * read any more: both processes ship in one APK, and a missing key means no candidates.
     */
    private const val MARK_CANDS = "markCands"

    /** Int 1 under the full prefix: the full text's marks take the filtered marks' candidates, by wire index. */
    private const val MARK_CANDS_SAME = "markCandsSame"
    /** The page's anchor words, a string array ([PdfOcrText.Ok.anchors]); left out when none. */
    private const val OCR_ANCHORS = "ocrAnchors"
    private const val CHAR_SEP = '\u001E'
    private const val FIELD_SEP = '\u001F'

    // ---------------------------------------------------------------- requests

    fun encodeRequest(r: EngineRequest): Bundle = Bundle().apply {
        when (r) {
            is EngineRequest.ImagesToPdf -> {
                putString(OP, "imagesToPdf")
                putStringArray(IMAGES, r.images.toTypedArray())
                putString(PAGE_SIZE, r.pageSize.name)
                putString(OUT, r.out)
                r.compression?.let { putString(LEVEL, it.name) }
            }
            is EngineRequest.Estimate -> {
                putString(OP, "estimate")
                putString(PDF, r.image)
            }
            is EngineRequest.Compress -> {
                putString(OP, "compress")
                putString(PDF, r.pdf)
                putString(LEVEL, r.level.name)
                putString(OUT, r.out)
            }
            is EngineRequest.Merge -> {
                putString(OP, "merge")
                putStringArray(PDFS, r.pdfs.toTypedArray())
                putString(OUT, r.out)
            }
            is EngineRequest.NormalizeImage -> {
                putString(OP, "normalizeImage")
                putString(RAW, r.raw)
                putString(DEST_DIR, r.destDir)
                putInt(INDEX, r.index)
            }
            is EngineRequest.AppendImages -> {
                putString(OP, "appendImages")
                putString(PDF, r.pdf)
                putStringArray(IMAGES, r.images.toTypedArray())
                putString(OUT, r.out)
            }
            is EngineRequest.PageInfo -> {
                putString(OP, "pageInfo")
                putString(PDF, r.pdf)
                r.password?.let { putString(PASSWORD, it) }
            }
            is EngineRequest.PageText -> {
                putString(OP, "pageText")
                putString(PDF, r.pdf)
                putString(OUT, r.out)
                putInt(PAGE, r.page)
                r.password?.let { putString(PASSWORD, it) }
            }
            is EngineRequest.OcrPage -> {
                putString(OP, "ocrPage")
                putString(PDF, r.pdf)
                putString(OUT, r.out)
                putInt(PAGE, r.page)
                putString(OCR_ENGINE, r.engine.wireName)
                r.password?.let { putString(PASSWORD, it) }
            }
            is EngineRequest.DecryptCopy -> {
                putString(OP, "decryptCopy")
                putString(PDF, r.pdf)
                putString(OUT, r.out)
                r.password?.let { putString(PASSWORD, it) }
            }
            is EngineRequest.RenderPage -> {
                putString(OP, "renderPage")
                putString(PDF, r.pdf)
                putString(OUT, r.out)
                putInt(PAGE, r.request.page)
                putFloat(SCALE, r.request.scale)
                putInt(LEFT, r.request.left)
                putInt(TOP, r.request.top)
                putInt(WIDTH, r.request.width)
                putInt(HEIGHT, r.request.height)
                r.password?.let { putString(PASSWORD, it) }
            }
        }
    }

    /**
     * Decodes a request bundle; throws [IllegalArgumentException] if it is malformed, or if a
     * [EngineRequest.RenderPage] fails `RenderLimits.check(request, null)`.
     */
    fun decodeRequest(b: Bundle): EngineRequest {
        fun str(k: String) = requireNotNull(b.getString(k)) { "missing $k" }
        fun int(k: String): Int {
            require(b.containsKey(k)) { "missing $k" }
            return b.getInt(k)
        }
        fun list(k: String) = requireNotNull(b.getStringArray(k)) { "missing $k" }.map { requireNotNull(it) }
        fun password(): String? = b.getString(PASSWORD)?.also { p ->
            ReaderPassword.check(p)?.let { throw IllegalArgumentException(it) }
        }
        return when (val op = b.getString(OP)) {
            "imagesToPdf" -> EngineRequest.ImagesToPdf(
                list(IMAGES),
                PageSize.valueOf(str(PAGE_SIZE)),
                str(OUT),
                b.getString(LEVEL)?.let(CompressionLevel::valueOf),
            )
            "estimate" -> EngineRequest.Estimate(str(PDF))
            "compress" -> EngineRequest.Compress(str(PDF), CompressionLevel.valueOf(str(LEVEL)), str(OUT))
            "merge" -> EngineRequest.Merge(list(PDFS), str(OUT))
            "appendImages" -> EngineRequest.AppendImages(str(PDF), list(IMAGES), str(OUT))
            "normalizeImage" -> {
                require(b.containsKey(INDEX)) { "missing $INDEX" }
                val index = b.getInt(INDEX)
                require(index in 0..MAX_IMAGE_INDEX) { "bad index $index" }
                EngineRequest.NormalizeImage(str(RAW), str(DEST_DIR), index)
            }
            "pageInfo" -> EngineRequest.PageInfo(str(PDF), password())
            "pageText" -> {
                val page = int(PAGE)
                require(page >= 0) { "bad page $page" }
                EngineRequest.PageText(str(PDF), page, str(OUT), password())
            }
            "ocrPage" -> {
                val page = int(PAGE)
                require(page >= 0) { "bad page $page" }
                // A request without the field (an older client) is Tesseract; an unknown name is malformed.
                val engine = b.getString(OCR_ENGINE)?.let { name ->
                    requireNotNull(OcrEngineKind.fromWire(name)) { "unknown OCR engine" }
                } ?: OcrEngineKind.TESSERACT
                EngineRequest.OcrPage(str(PDF), page, str(OUT), password(), engine)
            }
            "decryptCopy" -> EngineRequest.DecryptCopy(str(PDF), str(OUT), password())
            "renderPage" -> {
                require(b.containsKey(SCALE)) { "missing $SCALE" }
                val request = RenderRequest(int(PAGE), b.getFloat(SCALE), int(LEFT), int(TOP), int(WIDTH), int(HEIGHT))
                RenderLimits.check(request, null)?.let { throw IllegalArgumentException(it) }
                EngineRequest.RenderPage(str(PDF), request, str(OUT), password())
            }
            else -> throw IllegalArgumentException("unknown op $op")
        }
    }

    // ---------------------------------------------------------------- results

    fun encodeResult(r: PdfResult): Bundle = Bundle().apply {
        when (r) {
            is PdfResult.Ok -> {
                putString(KIND, KIND_OK)
                putInt(PAGES, r.pages)
                putLong(BYTES, r.bytes)
            }
            is PdfResult.Err -> {
                putString(KIND, KIND_ERR)
                putError(this, r.error)
            }
        }
    }

    /** Decodes a result bundle; a malformed one becomes `Err(Io)`. */
    fun decodeResult(b: Bundle): PdfResult = when (b.getString(KIND)) {
        KIND_OK -> PdfResult.Ok(b.getInt(PAGES), b.getLong(BYTES))
        KIND_ERR -> PdfResult.Err(getError(b))
        else -> PdfResult.Err(malformed())
    }

    fun encodeEstimate(e: PdfEstimate): Bundle = Bundle().apply {
        when (e) {
            is PdfEstimate.Ok -> {
                putString(KIND, KIND_EST_OK)
                putLong(ORIGINAL, e.original)
                e.byLevel.forEach { (level, bytes) -> putLong(LEVEL_PREFIX + level.name, bytes) }
            }
            is PdfEstimate.Err -> {
                putString(KIND, KIND_EST_ERR)
                putError(this, e.error)
            }
        }
    }

    /** Decodes an estimate bundle; a malformed one becomes `Err(Io)`. */
    fun decodeEstimate(b: Bundle): PdfEstimate = when (b.getString(KIND)) {
        KIND_EST_OK -> PdfEstimate.Ok(
            b.getLong(ORIGINAL),
            CompressionLevel.entries
                .filter { b.containsKey(LEVEL_PREFIX + it.name) }
                .associateWith { b.getLong(LEVEL_PREFIX + it.name) },
        )
        KIND_EST_ERR -> PdfEstimate.Err(getError(b))
        else -> PdfEstimate.Err(malformed())
    }

    /**
     * Encodes a [PreparedImage]. `Ok` carries only the file NAME (the client rebuilds it inside
     * the directory it asked for) and the engine process id [pid] (diagnostics and tests).
     */
    fun encodePrepared(p: PreparedImage, pid: Int = Process.myPid()): Bundle = when (p) {
        is PreparedImage.Ok -> Bundle().apply {
            putString(KIND, KIND_IMG_OK)
            putString(FILE_NAME, p.file.name)
            putInt(PID, pid)
        }
        is PreparedImage.Err -> encodeResult(PdfResult.Err(p.error))
    }

    /**
     * Decodes a [PreparedImage] bundle for a request whose destination was [destDir]. The name must
     * be one [app.venkat.offkit.core.ImageNormalizer.normalizedFile] produces for [index];
     * anything else (or a malformed bundle) becomes `Err(Io)`.
     */
    fun decodePrepared(b: Bundle, destDir: File, index: Int): PreparedImage = when (b.getString(KIND)) {
        KIND_IMG_OK -> {
            val name = b.getString(FILE_NAME)
            val expected = listOf("jpg", "png").map { app.venkat.offkit.core.ImageNormalizer.normalizedFile(destDir, index, it).name }
            if (name != null && name in expected) PreparedImage.Ok(File(destDir, name)) else PreparedImage.Err(malformed())
        }
        KIND_ERR -> PreparedImage.Err(getError(b))
        else -> PreparedImage.Err(malformed())
    }

    /** Encodes a [PdfPageInfo]: `Ok` as one float array `[w0, h0, w1, h1, ...]`. */
    fun encodePageInfo(p: PdfPageInfo): Bundle = when (p) {
        is PdfPageInfo.Ok -> Bundle().apply {
            putString(KIND, KIND_INFO_OK)
            val sizes = FloatArray(p.pages.size * 2)
            p.pages.forEachIndexed { i, d ->
                sizes[2 * i] = d.widthPt
                sizes[2 * i + 1] = d.heightPt
            }
            putFloatArray(SIZES, sizes)
            putInt(
                FLAGS,
                (if (p.encrypted) FLAG_ENCRYPTED else 0) or (if (p.canPrint) 0 else FLAG_NO_PRINT) or
                    (if (p.canCopy) 0 else FLAG_NO_COPY),
            )
        }
        is PdfPageInfo.Err -> encodeResult(PdfResult.Err(p.error))
    }

    /**
     * Decodes a [PdfPageInfo] bundle (untrusted). An `Ok` whose size array is missing, of odd
     * length, longer than [RenderLimits.MAX_PAGES] pages, or holds a size that is not finite and
     * > 0 becomes `Err(Io)`, as does any other malformed bundle.
     */
    fun decodePageInfo(b: Bundle): PdfPageInfo = when (b.getString(KIND)) {
        KIND_INFO_OK -> {
            val sizes = b.getFloatArray(SIZES)
            val flags = b.getInt(FLAGS, -1)
            if (sizes == null || sizes.size % 2 != 0 || sizes.size / 2 > RenderLimits.MAX_PAGES ||
                sizes.any { !it.isFinite() || it <= 0f } || flags !in 0..7 ||
                (flags != 0 && flags and FLAG_ENCRYPTED == 0) // restrictions only on an encrypted PDF
            ) {
                PdfPageInfo.Err(malformed())
            } else {
                PdfPageInfo.Ok(
                    List(sizes.size / 2) { PageDims(sizes[2 * it], sizes[2 * it + 1]) },
                    encrypted = flags and FLAG_ENCRYPTED != 0,
                    canPrint = flags and FLAG_NO_PRINT == 0,
                    canCopy = flags and FLAG_NO_COPY == 0,
                )
            }
        }
        KIND_ERR -> PdfPageInfo.Err(getError(b))
        else -> PdfPageInfo.Err(malformed())
    }

    /** Encodes a [PdfRender]. */
    fun encodeRender(r: PdfRender): Bundle = when (r) {
        is PdfRender.Ok -> Bundle().apply {
            putString(KIND, KIND_RENDER_OK)
            putInt(WIDTH, r.width)
            putInt(HEIGHT, r.height)
        }
        is PdfRender.Err -> encodeResult(PdfResult.Err(r.error))
    }

    /**
     * Decodes a [PdfRender] bundle; a malformed one becomes `Err(Io)`. The output file is not
     * checked here (the caller compares the dimensions with its request and the file length).
     */
    fun decodeRender(b: Bundle): PdfRender = when (b.getString(KIND)) {
        KIND_RENDER_OK ->
            if (b.containsKey(WIDTH) && b.containsKey(HEIGHT)) PdfRender.Ok(b.getInt(WIDTH), b.getInt(HEIGHT))
            else PdfRender.Err(malformed())
        KIND_ERR -> PdfRender.Err(getError(b))
        else -> PdfRender.Err(malformed())
    }

    /** Encodes a [PdfPageText] (`truncated` as an int 0 / 1). */
    fun encodePageText(r: PdfPageText): Bundle = when (r) {
        is PdfPageText.Ok -> Bundle().apply {
            putString(KIND, KIND_TEXT_OK)
            putInt(UNITS, r.units)
            putInt(TRUNCATED, if (r.truncated) 1 else 0)
        }
        is PdfPageText.Err -> encodeResult(PdfResult.Err(r.error))
    }

    /**
     * Decodes a [PdfPageText] bundle; a malformed one (missing fields, units outside
     * `0..PageTextFormat.MAX_UNITS`, truncated not 0 or 1) becomes `Err(Io)`. The file is checked
     * by the caller.
     */
    fun decodePageText(b: Bundle): PdfPageText = when (b.getString(KIND)) {
        KIND_TEXT_OK -> {
            val units = b.getInt(UNITS, -1)
            val truncated = b.getInt(TRUNCATED, -1)
            if (b.containsKey(UNITS) && units in 0..PageTextFormat.MAX_UNITS && (truncated == 0 || truncated == 1)) {
                PdfPageText.Ok(units, truncated == 1)
            } else {
                PdfPageText.Err(malformed())
            }
        }
        KIND_ERR -> PdfPageText.Err(getError(b))
        else -> PdfPageText.Err(malformed())
    }

    /**
     * Encodes a [PdfOcrText] (`truncated` as an int 0 / 1). Written to a Parcel, an `Ok` bundle
     * never exceeds [OcrLimits.MAX_REPLY_BYTES] (measured with [parcelSize], not estimated): when
     * it would, advisory data is dropped in this order until it fits: anchors (the later ones
     * first), then the candidates of both texts, then the full text's marks, then the filtered
     * text's marks. Units and `truncated` are always sent (the texts travel in the output file).
     */
    fun encodeOcr(r: PdfOcrText): Bundle = when (r) {
        is PdfOcrText.Ok -> fitOcr(r, OcrLimits.MAX_REPLY_BYTES)
        is PdfOcrText.Err -> encodeResult(PdfResult.Err(r.error))
    }

    /** [encodeOcr] of [r] within [budget] bytes (a parameter for tests). */
    internal fun fitOcr(r: PdfOcrText.Ok, budget: Int): Bundle {
        val anchors = r.anchors.take(OcrLimits.MAX_ANCHORS)
        val whole = ocrBundle(r, anchors, candidates = true, marks = true, fullMarks = true)
        if (parcelSize(whole) <= budget) return whole
        // 1. Anchors: the longest prefix that fits, guessed from the per-string cost, then measured.
        val bare = if (anchors.isEmpty()) whole else ocrBundle(r, emptyList(), candidates = true, marks = true, fullMarks = true)
        val bareSize = parcelSize(bare)
        if (bareSize <= budget) {
            var room = budget - bareSize - ANCHOR_KEY_COST
            var n = 0
            while (n < anchors.size && room >= stringCost(anchors[n])) room -= stringCost(anchors[n++])
            while (n > 0) {
                val b = ocrBundle(r, anchors.subList(0, n), candidates = true, marks = true, fullMarks = true)
                if (parcelSize(b) <= budget) return b
                n = n * 3 / 4
            }
            return bare
        }
        // 2. Candidates; 3. the full text's marks; 4. all marks.
        ocrBundle(r, emptyList(), candidates = false, marks = true, fullMarks = true).let { if (parcelSize(it) <= budget) return it }
        ocrBundle(r, emptyList(), candidates = false, marks = true, fullMarks = false).let { if (parcelSize(it) <= budget) return it }
        return ocrBundle(r, emptyList(), candidates = false, marks = false, fullMarks = false)
    }

    /** Bytes of the anchor array's key and header (a generous bound). */
    private const val ANCHOR_KEY_COST = 64

    /** Bytes a string takes in a Parcel string array: its length, then UTF-16 and a terminator, padded to 4. */
    private fun stringCost(s: String): Int = 4 + ((s.length + 1) * 2 + 3) / 4 * 4

    /** Bytes [b] takes written to a Parcel (as the Binder transaction carries it). */
    internal fun parcelSize(b: Bundle): Int {
        val p = android.os.Parcel.obtain()
        return try {
            p.writeBundle(b)
            p.dataSize()
        } finally {
            p.recycle()
        }
    }

    private fun ocrBundle(r: PdfOcrText.Ok, anchors: List<String>, candidates: Boolean, marks: Boolean, fullMarks: Boolean) = Bundle().apply {
        putString(KIND, KIND_OCR_OK)
        putInt(UNITS, r.units)
        putInt(FULL_UNITS, r.fullUnits)
        putInt(TRUNCATED, if (r.truncated) 1 else 0)
        if (marks) encodeMarks(this, "", r.marks, candidates)
        if (fullMarks) {
            // The full text's doubtful words are those of the filtered text (same lines): send their candidates once.
            val same = candidates && marks && sameCandidates(r.marks, r.fullMarks)
            encodeMarks(this, FULL_PREFIX, r.fullMarks, candidates && !same)
            if (same) putInt(FULL_PREFIX + MARK_CANDS_SAME, 1)
        }
        if (anchors.isNotEmpty()) putStringArray(OCR_ANCHORS, anchors.toTypedArray())
    }

    /** Index by index, the full text's marks carry the filtered marks' candidates, over words of the same length. */
    private fun sameCandidates(marks: List<OcrMark>, full: List<OcrMark>): Boolean =
        full.size <= marks.size && full.any { it.candidates.isNotEmpty() } &&
            full.indices.all { i -> full[i].candidates == marks[i].candidates && full[i].end - full[i].start == marks[i].end - marks[i].start }

    /**
     * Marks under keys starting with [prefix]: an int array of start, end pairs, a string array of
     * kind wire names ([OcrMarkKind.wireName]) and a string array of originals (null entries for
     * none; left out when every entry is null); with [candidates], a string array of candidates
     * ([encodeCands]; null entries for none; left out when no mark has any). No keys for no marks.
     */
    private fun encodeMarks(b: Bundle, prefix: String, marks: List<OcrMark>, candidates: Boolean) {
        if (marks.isEmpty()) return
        val ranges = IntArray(marks.size * 2)
        for ((i, m) in marks.withIndex()) { ranges[2 * i] = m.start; ranges[2 * i + 1] = m.end }
        b.putIntArray(prefix + MARK_RANGES, ranges)
        b.putStringArray(prefix + MARK_KINDS, Array(marks.size) { marks[it].kind.wireName })
        if (marks.any { it.original != null }) b.putStringArray(prefix + MARK_ORIGINALS, Array(marks.size) { marks[it].original })
        if (candidates && marks.any { it.candidates.isNotEmpty() }) {
            b.putStringArray(prefix + MARK_CANDS, Array(marks.size) { encodeCands(marks[it].candidates).ifEmpty { null } })
        }
    }

    /**
     * A word's candidates in one string: per candidate `at US text US percent (US alt US percent)*`,
     * candidates joined by RS (U+001E, U+001F). `at` is the offset in the word; a percent is a
     * whole number 0 to 100: the character's own probability rounded down (so "below 0.5" stays
     * true), an alternative's rounded to the nearest. Empty when there are none, more than
     * [OcrLimits.MAX_CANDIDATE_CHARS], an offset out of range, or a text holding a separator.
     */
    internal fun encodeCands(cands: List<OcrCandidate>): String {
        if (cands.isEmpty() || cands.size > OcrLimits.MAX_CANDIDATE_CHARS) return ""
        val sb = StringBuilder()
        for ((i, c) in cands.withIndex()) {
            if (i > 0) sb.append(CHAR_SEP)
            if (!wireSafe(c.text) || c.at !in 0 until OcrLimits.MAX_CANDIDATE_CHARS) return ""
            sb.append(c.at).append(FIELD_SEP).append(c.text).append(FIELD_SEP).append(percentDown(c.probability))
            for (a in c.alternatives.take(OcrLimits.MAX_CANDIDATE_ALTERNATIVES)) {
                if (!wireSafe(a.text)) return ""
                sb.append(FIELD_SEP).append(a.text).append(FIELD_SEP).append(percentNear(a.probability))
            }
        }
        return sb.toString()
    }

    /** The largest whole percent whose probability (as decoded, `n / 100f`) is not above [p]. */
    private fun percentDown(p: Float): Int {
        if (p.isNaN()) return 0
        val n = percentNear(p)
        return if (n > 0 && n / 100f > p) n - 1 else n
    }

    private fun percentNear(p: Float): Int = if (p.isNaN()) 0 else Math.round(p * 100.0).toInt().coerceIn(0, 100)

    private fun wireSafe(t: String) = t.isNotEmpty() && t.length <= 2 && t.none { it == CHAR_SEP || it == FIELD_SEP }

    /**
     * The inverse of [encodeCands] for a word of [length] units. Anything malformed (or null)
     * gives no candidates: a bad offset or percent, a wrong field count, no alternative, or
     * candidates out of the word, out of order or overlapping.
     */
    internal fun decodeCands(s: String?, length: Int): List<OcrCandidate> {
        if (s.isNullOrEmpty() || s.length > OcrLimits.MAX_CANDIDATE_CHARS * 32) return emptyList()
        val parts = s.split(CHAR_SEP)
        if (parts.size > OcrLimits.MAX_CANDIDATE_CHARS) return emptyList()
        val out = ArrayList<OcrCandidate>(parts.size)
        var next = 0
        for (p in parts) {
            val f = p.split(FIELD_SEP)
            if (f.size % 2 != 1 || f.size < 5 || f.size > 3 + 2 * OcrLimits.MAX_CANDIDATE_ALTERNATIVES) return emptyList()
            val at = f[0].toIntOrNull()?.takeIf { f[0] == it.toString() } ?: return emptyList()
            val text = f[1]
            if (!wireSafe(text) || at < next || at + text.length > length) return emptyList()
            val prob = percent(f[2]) ?: return emptyList()
            val alts = ArrayList<OcrAlternative>()
            for (k in 0 until (f.size - 3) / 2) {
                val a = f[3 + 2 * k]
                val ap = percent(f[4 + 2 * k])
                if (!wireSafe(a) || ap == null) return emptyList()
                alts.add(OcrAlternative(a, ap))
            }
            out.add(OcrCandidate(at, text, prob, alts))
            next = at + text.length
        }
        return out
    }

    /** A wire percent as a probability, or null when it is not a whole number 0 to 100. */
    private fun percent(s: String): Float? = s.toIntOrNull()?.takeIf { it in 0..100 && s == it.toString() }?.let { it / 100f }

    /** Anchor words of a reply: missing gives none; a bad entry is dropped; at most [OcrLimits.MAX_ANCHORS]. */
    private fun decodeAnchors(b: Bundle): List<String> {
        val raw = b.getStringArray(OCR_ANCHORS) ?: return emptyList()
        val out = ArrayList<String>()
        for (a in raw) {
            if (out.size >= OcrLimits.MAX_ANCHORS) break
            if (a == null || a.length > OcrLimits.MAX_ANCHOR_UNITS || !a.codePoints().allMatch { Character.isLetter(it) } || a.isEmpty()) continue
            out.add(a)
        }
        return out
    }

    /**
     * The marks under [prefix] for a text of [units] units. Marks are advisory, so a bad one never
     * fails the reply: missing keys give no marks, arrays of different lengths give no marks, and
     * a mark of an unknown kind, outside `0..units`, empty, overlapping the one before, or with an
     * original over [OcrLimits.MAX_MARK_ORIGINAL_UNITS] units is ignored; at most
     * [OcrLimits.MAX_MARKS] are kept.
     */
    private fun decodeMarks(b: Bundle, prefix: String, units: Int, inherited: Array<String?>? = null): List<OcrMark> {
        val ranges = b.getIntArray(prefix + MARK_RANGES) ?: return emptyList()
        val kinds = b.getStringArray(prefix + MARK_KINDS) ?: return emptyList()
        val originals = b.getStringArray(prefix + MARK_ORIGINALS)
        val own = b.getStringArray(prefix + MARK_CANDS)
        // Own candidates: one entry per mark. Inherited ones (the filtered marks'): at least as many entries.
        val chars = own?.takeIf { it.size == kinds.size } ?: inherited?.takeIf { own == null && it.size >= kinds.size }
        if (ranges.size != kinds.size * 2 || (originals != null && originals.size != kinds.size)) return emptyList()
        val out = ArrayList<OcrMark>()
        for (i in kinds.indices) {
            if (out.size >= OcrLimits.MAX_MARKS) break
            val kind = OcrMarkKind.fromWire(kinds[i]) ?: continue
            val start = ranges[2 * i]
            val end = ranges[2 * i + 1]
            if (start < 0 || end > units || start >= end) continue
            if (out.isNotEmpty() && start < out.last().end) continue
            val original = originals?.get(i)
            if (original != null && original.length > OcrLimits.MAX_MARK_ORIGINAL_UNITS) continue
            val cands = if (kind == OcrMarkKind.DOUBTFUL) decodeCands(chars?.get(i), end - start) else emptyList()
            out.add(OcrMark(start, end, kind, original, cands))
        }
        return out
    }

    /**
     * Decodes a [PdfOcrText] bundle; a malformed one (missing fields, fullUnits outside
     * `0..OcrLimits.MAX_UNITS`, units outside `0..fullUnits`, truncated not 0 or 1) becomes `Err(Io)`;
     * bad marks, candidates and anchors are only dropped ([decodeMarks], [decodeCands]). The file is checked by
     * the caller ([RemoteEngine.ocrPage]).
     */
    fun decodeOcr(b: Bundle): PdfOcrText = when (b.getString(KIND)) {
        KIND_OCR_OK -> {
            val units = b.getInt(UNITS, -1)
            val fullUnits = b.getInt(FULL_UNITS, -1)
            val truncated = b.getInt(TRUNCATED, -1)
            if (b.containsKey(UNITS) && b.containsKey(FULL_UNITS) && fullUnits in 0..OcrLimits.MAX_UNITS &&
                units in 0..fullUnits && (truncated == 0 || truncated == 1)
            ) {
                // The full text's marks may take the filtered marks' candidates, by wire index ([MARK_CANDS_SAME]).
                val inherited = if (b.getInt(FULL_PREFIX + MARK_CANDS_SAME, 0) == 1) b.getStringArray(MARK_CANDS) else null
                PdfOcrText.Ok(units, fullUnits, truncated == 1, decodeMarks(b, "", units), decodeMarks(b, FULL_PREFIX, fullUnits, inherited), decodeAnchors(b))
            } else {
                PdfOcrText.Err(malformed())
            }
        }
        KIND_ERR -> PdfOcrText.Err(getError(b))
        else -> PdfOcrText.Err(malformed())
    }

    /** The engine process id carried by an `Ok` [encodePrepared] bundle, or 0. */
    fun preparedPid(b: Bundle): Int = b.getInt(PID, 0)

    /** Encodes whatever [EngineRequest.execute] returned. */
    internal fun encodeAny(value: Any): Bundle = when (value) {
        is PdfResult -> encodeResult(value)
        is PdfEstimate -> encodeEstimate(value)
        is PreparedImage -> encodePrepared(value)
        is PdfPageInfo -> encodePageInfo(value)
        is PdfRender -> encodeRender(value)
        is PdfPageText -> encodePageText(value)
        is PdfOcrText -> encodeOcr(value)
        else -> throw IllegalArgumentException("not a result: $value")
    }

    // ---------------------------------------------------------------- errors

    private fun putError(b: Bundle, e: PdfError) {
        val code = when (e) {
            PdfError.Encrypted -> "Encrypted"
            PdfError.WrongPassword -> "WrongPassword"
            PdfError.Corrupt -> "Corrupt"
            PdfError.UnsupportedImage -> "UnsupportedImage"
            PdfError.OutOfMemory -> "OutOfMemory"
            PdfError.ImageTooLarge -> "ImageTooLarge"
            PdfError.Cancelled -> "Cancelled"
            PdfError.NotImplemented -> "NotImplemented"
            PdfError.EngineCrashed -> "EngineCrashed"
            PdfError.EngineUnavailable -> "EngineUnavailable"
            PdfError.TimedOut -> "TimedOut"
            is PdfError.Io -> {
                b.putString(IO_CLASS, e.cause.javaClass.name)
                e.cause.message?.let { b.putString(IO_MESSAGE, it) }
                // The one signal the UI's fallback decides on (feature/ocr/OcrFallback.kt), carried
                // explicitly so the class need not be matched by name.
                if (e.cause is OcrEngineLoadException) b.putString(IO_KIND, IO_KIND_ENGINE_LOAD)
                "Io"
            }
        }
        b.putString(ERROR, code)
    }

    private fun getError(b: Bundle): PdfError = when (b.getString(ERROR)) {
        "Encrypted" -> PdfError.Encrypted
        "WrongPassword" -> PdfError.WrongPassword
        "Corrupt" -> PdfError.Corrupt
        "UnsupportedImage" -> PdfError.UnsupportedImage
        "OutOfMemory" -> PdfError.OutOfMemory
        "ImageTooLarge" -> PdfError.ImageTooLarge
        "Cancelled" -> PdfError.Cancelled
        "NotImplemented" -> PdfError.NotImplemented
        "EngineCrashed" -> PdfError.EngineCrashed
        "EngineUnavailable" -> PdfError.EngineUnavailable
        "TimedOut" -> PdfError.TimedOut
        "Io" -> {
            val cls = b.getString(IO_CLASS) ?: "?"
            val msg = b.getString(IO_MESSAGE)
            val text = if (msg == null) cls else "$cls: $msg"
            // An unknown or missing kind is a plain IOException: never a fallback case.
            PdfError.Io(if (b.getString(IO_KIND) == IO_KIND_ENGINE_LOAD) OcrEngineLoadException(text) else IOException(text))
        }
        else -> malformed()
    }

    private fun malformed() = PdfError.Io(IOException("Malformed reply from the engine process"))
}
