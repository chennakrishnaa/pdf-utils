package app.venkat.offkit.engine

import app.venkat.offkit.engine.ocr.OcrCandidate

import java.io.File
import kotlin.math.ceil

/**
 * Read-only page access for the in-app reader. Blocking; same threading rules as [PdfEngine]: never
 * on the main thread, one call at a time per instance, `job.isCancelled()` honoured where possible.
 *
 * In the app this is the `RemoteEngine` (UI process), which runs every call in the `:engine`
 * process and checks the reply; the `:engine` process runs `MuPdfEngine`. Encrypted and corrupt
 * files give [PdfError.Encrypted] / [PdfError.Corrupt] as for the other operations.
 */
interface PdfPageRenderer {
    /**
     * Page count and page sizes of [pdf], in page order. A document with more than
     * [RenderLimits.MAX_PAGES] pages gives `Err(OutOfMemory)`.
     */
    fun pageInfo(pdf: File, job: JobControl = JobControl.None): PdfPageInfo

    /**
     * [pageInfo] of a PDF that may be encrypted: [password] is tried when the PDF needs one
     * (null or empty: none given). A PDF that needs a password gives `Err(Encrypted)` without one
     * and `Err(WrongPassword)` with a wrong one; a PDF with only an owner password (empty user
     * password) opens without one. A [password] that fails [ReaderPassword.check] gives
     * `Err(Io(IllegalArgumentException))`. The default (renderers without password support) passes
     * a null password on and answers `Err(Encrypted)` to any other.
     */
    fun pageInfo(pdf: File, password: String?, job: JobControl = JobControl.None): PdfPageInfo =
        if (password.isNullOrEmpty()) pageInfo(pdf, job) else PdfPageInfo.Err(PdfError.Encrypted)

    /**
     * Renders part of one page of [pdf] into [out] as raw pixels (see [RenderRequest] for the
     * geometry and [PdfRender.Ok] for the byte layout). An invalid [request]
     * ([RenderLimits.check] with the page's size) gives `Err(Io(IllegalArgumentException(reason)))`;
     * a page index past the end gives the same. On any `Err`, [out] does not exist.
     */
    fun renderPage(pdf: File, request: RenderRequest, out: File, job: JobControl = JobControl.None): PdfRender

    /** [renderPage] with a [password], as in the password [pageInfo]. */
    fun renderPage(pdf: File, request: RenderRequest, out: File, password: String?, job: JobControl = JobControl.None): PdfRender =
        if (password.isNullOrEmpty()) renderPage(pdf, request, out, job) else PdfRender.Err(PdfError.Encrypted).also { out.delete() }

    /**
     * Extracts the text of page [page] (0-based) of [pdf] with the box of every character, into
     * [out] as a [PageTextFormat] file (read it with [PageTextFormat.read]). Coordinates are in the
     * space of [PageDims]. A page without text (a scan) is `Ok(0, false)`; text past
     * [PageTextFormat.MAX_UNITS] units is dropped and the result is `truncated`. A page index out of
     * range gives `Err(Io(IllegalArgumentException))`. On any `Err`, [out] does not exist.
     *
     * The default (for renderers that have no text) is `Err(Io(UnsupportedOperationException))`.
     */
    fun pageText(pdf: File, page: Int, out: File, job: JobControl = JobControl.None): PdfPageText {
        out.delete()
        return PdfPageText.Err(PdfError.Io(UnsupportedOperationException("no page text")))
    }

    /** [pageText] with a [password], as in the password [pageInfo]. */
    fun pageText(pdf: File, page: Int, out: File, password: String?, job: JobControl = JobControl.None): PdfPageText =
        if (password.isNullOrEmpty()) pageText(pdf, page, out, job) else PdfPageText.Err(PdfError.Encrypted).also { out.delete() }

    /**
     * Recognises the text of page [page] (0-based) of [pdf] from a render of it (OCR). [out]
     * receives two UTF-8 texts back to back ([OcrLimits.readTexts]: the filtered text, low-
     * confidence words left out by [app.venkat.offkit.engine.ocr.OcrConfidenceFilter], then the
     * full text), no BOM, lines separated by '\n', only characters legal in XML 1.0
     * ([OcrLimits.isAllowed]). [password] as in the password [pageInfo] (null or empty: none).
     *
     * The page is checked exactly as for [renderPage] (pre-scan, password, annotation count, image
     * gate): a page the reader would refuse to draw is refused here with the same error; a page
     * index out of range gives `Err(Io(IllegalArgumentException))`. It is then drawn in grayscale
     * on white at [OcrLimits.DPI] dpi, scaled down to at most [OcrLimits.MAX_PIXELS] pixels and
     * [OcrLimits.MAX_SIDE] pixels a side. A page without recognisable text is `Ok(0, 0, false)`;
     * text past [OcrLimits.MAX_UNITS] UTF-16 units (each text on its own) is dropped (never inside
     * a surrogate pair) and the result is `truncated`. On any `Err`, [out] does not exist.
     *
     * [engine] picks the recogniser and its confidence rule ([OcrEngineKind]); the default is
     * Tesseract.
     *
     * The default (renderers without OCR) is `Err(Io(UnsupportedOperationException))`.
     */
    fun ocrPage(
        pdf: File,
        page: Int,
        out: File,
        password: String?,
        job: JobControl = JobControl.None,
        engine: OcrEngineKind = OcrEngineKind.TESSERACT,
    ): PdfOcrText {
        out.delete()
        return PdfOcrText.Err(PdfError.Io(UnsupportedOperationException("no ocr")))
    }

    /**
     * Writes an unencrypted copy of [pdf] to [out], for printing a password-protected PDF (the
     * print spooler opens the file in its own process, without the password). [pdf] is opened
     * exactly as for [pageInfo] with [password] (same pre-checks and password errors); a PDF with
     * only an owner password needs none. Streams are copied, not decoded or re-encoded; the PDF's
     * permission bits are dropped with its encryption. `Ok.pages` is [pdf]'s page count and
     * `Ok.bytes` the size of [out]. On any `Err`, [out] does not exist.
     *
     * The default (renderers without it) is `Err(Io(UnsupportedOperationException))`.
     */
    fun decryptCopy(pdf: File, out: File, password: String?, job: JobControl = JobControl.None): PdfResult {
        out.delete()
        return PdfResult.Err(PdfError.Io(UnsupportedOperationException("no decrypted copy")))
    }
}

/**
 * The password the reader may send with a call (a documented exception to "only paths cross the
 * process boundary": it travels in the request Bundle, never in a file). Checked by the client
 * before sending and by the engine before use.
 *
 * Cap: MuPDF 1.28.5 (`pdf-crypt.c`) truncates an R5/R6 (AES-256) password to 127 bytes of UTF-8
 * and an R2-R4 one to 32 bytes after conversion; the JNI hands MuPDF the Java string as modified
 * UTF-8 (`GetStringUTFChars`). So a password is refused when its modified-UTF-8 form is longer than
 * [MAX_UTF8_BYTES] (127; this also caps it at 127 UTF-16 units) or when it contains U+0000.
 * Each UTF-16 unit, surrogate halves included, counts its modified-UTF-8 size (1-3 bytes), so a
 * character outside the BMP counts 6: an upper bound on what MuPDF receives whether the runtime
 * passes it as two 3-byte surrogates (HotSpot) or as one 4-byte sequence.
 *
 * Known gap (U1): a password with a character outside the BMP matches an R5/R6 file encrypted
 * with real UTF-8 only if the runtime's JNI hands MuPDF 4-byte UTF-8 (HotSpot does not; see
 * `EncryptedFixturesTest`). For R2-R4 MuPDF drops characters outside PDFDocEncoding.
 */
object ReaderPassword {
    const val MAX_UTF8_BYTES = 127

    /** Why [password] is refused, or null when it may be used. Never includes the password. */
    fun check(password: String): String? {
        if (password.length > MAX_UTF8_BYTES) return "password longer than $MAX_UTF8_BYTES units"
        var bytes = 0
        for (c in password) {
            if (c == '\u0000') return "password contains U+0000"
            bytes += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                else -> 3 // BMP and each surrogate half (modified UTF-8)
            }
        }
        return if (bytes > MAX_UTF8_BYTES) "password longer than $MAX_UTF8_BYTES bytes" else null
    }
}

/** Displayed size of one page (its rotation applied), in PDF points (1/72 inch). Both finite and > 0. */
data class PageDims(val widthPt: Float, val heightPt: Float)

/** Outcome of [PdfPageRenderer.pageInfo]. */
sealed interface PdfPageInfo {
    /**
     * One [PageDims] per page, at most [RenderLimits.MAX_PAGES] entries. [encrypted]: the PDF uses
     * encryption (password or owner-password only). [canPrint] / [canCopy]: the PDF's permission
     * bits as MuPDF reports them after opening (`Document.hasPermission`): always true for an
     * unencrypted PDF and for one opened with its OWNER password (MuPDF `pdf_has_permission`:
     * owner access grants everything); otherwise its /P bits. Advisory: the reader does not
     * enforce them.
     */
    data class Ok(
        val pages: List<PageDims>,
        val encrypted: Boolean = false,
        val canPrint: Boolean = true,
        val canCopy: Boolean = true,
    ) : PdfPageInfo

    data class Err(val error: PdfError) : PdfPageInfo
}

/**
 * One tile of one page. [page] is 0-based. The page is laid out at [scale] pixels per PDF point
 * with its top-left corner at (0, 0), so the scaled page is [RenderLimits.scaledWidth] x
 * [RenderLimits.scaledHeight] pixels (`ceil(widthPt * scale)` x `ceil(heightPt * scale)`); the
 * output is its pixel rectangle `[left, left + width) x [top, top + height)`, which must lie inside
 * the scaled page. Limits: [RenderLimits].
 */
data class RenderRequest(val page: Int, val scale: Float, val left: Int, val top: Int, val width: Int, val height: Int)

/** Outcome of [PdfPageRenderer.renderPage]. */
sealed interface PdfRender {
    /**
     * `out` holds exactly `width * height * 4` bytes: RGBA, 8 bits per channel, rows top to bottom,
     * no header, every pixel fully opaque (the page is drawn on white). This is the byte layout of
     * an Android `ARGB_8888` bitmap buffer (`Bitmap.copyPixelsFromBuffer`). [width] and [height]
     * equal the request's.
     */
    data class Ok(val width: Int, val height: Int) : PdfRender

    /** `out` does not exist. */
    data class Err(val error: PdfError) : PdfRender
}

/** Bounds of [PdfPageRenderer] requests and replies, enforced on both sides of the process boundary. */
object RenderLimits {
    /** Most pages [PdfPageRenderer.pageInfo] reports; a larger document is `Err(OutOfMemory)`. */
    const val MAX_PAGES = 50_000

    /** Most pixels (`width * height`) in one [RenderRequest]: 32 MB of RGBA. */
    const val MAX_PIXELS = 8_000_000

    /** Largest [RenderRequest.scale] (pixels per PDF point; 16 is about 1150 dpi). */
    const val MAX_SCALE = 16f

    /**
     * Width in pixels of a page [dims] laid out at [scale]: `ceil(widthPt * scale)`, computed in
     * Double. Every party (engine, client, UI) must use this, so the pixel count never differs by one.
     */
    fun scaledWidth(dims: PageDims, scale: Float): Long = scaled(dims.widthPt, scale)

    /** Height in pixels of a page [dims] laid out at [scale]: `ceil(heightPt * scale)`, as [scaledWidth]. */
    fun scaledHeight(dims: PageDims, scale: Float): Long = scaled(dims.heightPt, scale)

    private fun scaled(pt: Float, scale: Float): Long = ceil(pt.toDouble() * scale.toDouble()).toLong()

    /**
     * Why [request] is invalid, or null if it is valid. Invalid: `page < 0`; `scale` not finite or
     * not in `(0, MAX_SCALE]`; `width` or `height < 1`; `left` or `top < 0`;
     * `width * height > MAX_PIXELS` (computed in Long); and, when the page's [dims] are known, a
     * rectangle that extends past the scaled page ([scaledWidth] x [scaledHeight]).
     */
    fun check(request: RenderRequest, dims: PageDims?): String? {
        val r = request
        return when {
            r.page < 0 -> "page ${r.page} < 0"
            !r.scale.isFinite() || r.scale <= 0f || r.scale > MAX_SCALE -> "scale ${r.scale} not in (0, $MAX_SCALE]"
            r.width < 1 || r.height < 1 -> "size ${r.width}x${r.height} is empty"
            r.left < 0 || r.top < 0 -> "origin ${r.left},${r.top} is negative"
            r.width.toLong() * r.height.toLong() > MAX_PIXELS -> "size ${r.width}x${r.height} exceeds $MAX_PIXELS pixels"
            dims != null && (
                r.left.toLong() + r.width > scaledWidth(dims, r.scale) ||
                    r.top.toLong() + r.height > scaledHeight(dims, r.scale)
                ) -> "rectangle extends past the ${scaledWidth(dims, r.scale)}x${scaledHeight(dims, r.scale)} page"
            else -> null
        }
    }
}

/** Outcome of [PdfPageRenderer.ocrPage]. */
sealed interface PdfOcrText {
    /**
     * `out` holds two texts ([OcrLimits.readTexts]): first the filtered text (low-confidence
     * words left out, the default view) of [units] UTF-16 units, then right after it the full
     * text (every recognised word) of [fullUnits] units; `units <= fullUnits`, both 0 for a page
     * without text. [truncated]: either text was cut at [OcrLimits.MAX_UNITS].
     *
     * [marks] and [fullMarks]: the marked words of each text ([OcrMark], offsets into that text,
     * in text order, not overlapping, at most [OcrLimits.MAX_MARKS] each). Empty for Tesseract.
     *
     * [anchors]: the page's anchor words (Enhanced only; see
     * [app.venkat.offkit.engine.ocr.PaddleConfidenceFilter.anchorWords]): distinct words of kept
     * lines, letters only, read with high confidence. The UI process uses them, with the
     * candidates of the doubtful marks ([OcrMark.chars]), to correct doubtful words across the
     * pages of a run (`feature/ocr/OcrCorrector`). Empty for Tesseract.
     */
    data class Ok(
        val units: Int,
        val fullUnits: Int,
        val truncated: Boolean,
        val marks: List<OcrMark> = emptyList(),
        val fullMarks: List<OcrMark> = emptyList(),
        val anchors: List<String> = emptyList(),
    ) : PdfOcrText

    /** `out` does not exist. */
    data class Err(val error: PdfError) : PdfOcrText
}

/**
 * A marked stretch of an OCR page text: UTF-16 offsets [start] (inclusive) to [end] (exclusive)
 * into that text, of [kind]. [original]: the text as first read, for a mark that stands for a
 * change (null otherwise, and always null for [OcrMarkKind.DOUBTFUL]). Marks travel beside the
 * text (never inside it), so copied, shared and exported text is plain.
 */
data class OcrMark(
    val start: Int,
    val end: Int,
    val kind: OcrMarkKind,
    val original: String? = null,
    /**
     * For a [OcrMarkKind.DOUBTFUL] mark of the Enhanced engine: the word's uncertain characters
     * (those the corrector may replace: own probability below the doubtful threshold), each with
     * its offset in the word, its probability and its usable alternatives
     * ([app.venkat.offkit.engine.ocr.PaddleConfidenceFilter.candidatesOf]); empty when none or not
     * known. Used only by the corrector; never shown, never saved. Advisory on the wire: may be
     * dropped to keep the reply within [OcrLimits.MAX_REPLY_BYTES].
     */
    val candidates: List<OcrCandidate> = emptyList(),
)

/**
 * What an [OcrMark] says. [wireName] is its stable name on the wire; a reader that does not know
 * a name ignores that mark, so a kind can be added without breaking an older reader.
 *
 * - [DOUBTFUL]: the Enhanced engine was unsure of this word (a character below
 *   [app.venkat.offkit.engine.ocr.PaddleConfidenceFilter.DOUBTFUL_WORD_CONFIDENCE]) in a line it
 *   kept. The result screen underlines it (dotted).
 * - [CORRECTED]: a doubtful word changed in one letter to match a word read confidently
 *   elsewhere in the same run (`feature/ocr/OcrCorrector`); [OcrMark.original] is the first
 *   reading. Made in the UI process only, never by the engine. Underlined solid.
 */
enum class OcrMarkKind(val wireName: String) {
    DOUBTFUL("doubtful"),
    CORRECTED("corrected"),
    ;

    companion object {
        /** The kind named [name] on the wire, or null for an unknown name. */
        fun fromWire(name: String?): OcrMarkKind? = entries.firstOrNull { it.wireName == name }
    }
}

/**
 * The recogniser [PdfPageRenderer.ocrPage] uses. [wireName] is its stable name in the request
 * bundle (never the enum name, so a rename cannot change the wire).
 *
 * - [TESSERACT]: Tesseract, words with their own confidence
 *   ([app.venkat.offkit.engine.ocr.OcrConfidenceFilter]). The default ("Standard" in the UI).
 * - [PADDLE]: PaddleOCR, lines kept or dropped on their score, words marked by their own
 *   ([app.venkat.offkit.engine.ocr.PaddleConfidenceFilter]). "Enhanced" in the UI.
 */
enum class OcrEngineKind(val wireName: String) {
    TESSERACT("tesseract"),
    PADDLE("paddle"),
    ;

    companion object {
        /** The kind named [name] on the wire, or null for an unknown name. */
        fun fromWire(name: String): OcrEngineKind? = entries.firstOrNull { it.wireName == name }
    }
}

/** Bounds of [PdfPageRenderer.ocrPage], enforced on both sides of the process boundary. */
object OcrLimits {
    /** Most UTF-16 units of recognised text kept per page (as page text). */
    const val MAX_UNITS = 200_000

    /** Most [OcrMark]s per text of a page (they travel in the reply bundle); later ones are dropped. */
    const val MAX_MARKS = 2_000

    /** Longest [OcrMark.original] accepted, in UTF-16 units; a mark with a longer one is ignored. */
    const val MAX_MARK_ORIGINAL_UNITS = 200

    /** Longest word (UTF-16 units) whose characters travel as candidates; longer words carry none. */
    const val MAX_CANDIDATE_CHARS = 64

    /**
     * Most bytes of an OCR reply bundle as written to a Parcel (the whole `IEngineCallback.result`
     * transaction adds only the request id and the interface token, well under 1 KB). The callback
     * is `oneway`, so a transaction gets at most about half of the client's 1 MB Binder buffer,
     * shared with any other transaction in flight; 256 KB leaves room for that. The texts do not
     * travel in the reply (they are in the output file), so only advisory data can grow it:
     * [app.venkat.offkit.engine.remote.EngineWire.encodeOcr] drops anchors (truncated), then
     * candidates, then marks until the measured parcel fits. The text and its lengths are never
     * dropped.
     */
    const val MAX_REPLY_BYTES = 256 * 1024

    /** Most alternatives per character on the wire. */
    const val MAX_CANDIDATE_ALTERNATIVES = 3

    /** Most anchor words per page on the wire ([PdfOcrText.Ok.anchors]); later ones are dropped. */
    const val MAX_ANCHORS = 3_000

    /** Longest anchor word in UTF-16 units; longer words are not anchors. */
    const val MAX_ANCHOR_UNITS = 64

    /**
     * Most bytes of the UTF-8 file, which holds two texts of at most [MAX_UNITS] units each:
     * every UTF-16 unit takes at most 3 bytes (a pair takes 4).
     */
    const val MAX_FILE_BYTES = 2 * MAX_UNITS * 3L

    /** Target resolution of the render: 300 dpi, the resolution Tesseract is tuned for. */
    const val DPI = 300

    /**
     * Most pixels of the gray render. 12 million holds A4 (2481 x 3508 = 8.7 M), US Letter
     * (8.4 M) and US Legal (10.7 M) at the full 300 dpi; larger pages are scaled down. One byte a
     * pixel: 12 MB native while MuPDF draws, plus its 12 MB Java copy, freed before Tesseract runs
     * on its own copy and the thresholded and scaled images it derives (a few times the input in
     * all). This stays within the spirit of [RenderLimits.MAX_PIXELS] (8 M RGBA = 32 MB a tile).
     */
    const val MAX_PIXELS = 12_000_000L

    /** Longest side of the render in pixels (Tesseract refuses images over 32,767 a side). */
    const val MAX_SIDE = 30_000

    /** Languages recognised, as Tesseract names them; one `<lang>.traineddata` model each. */
    val LANGUAGES: List<String> = listOf("eng")

    /**
     * True for a code point that may appear in the text: the characters of XML 1.0 (tab, line
     * feed, `U+0020..U+D7FF`, `U+E000..U+FFFD`, `U+10000..U+10FFFF`) except carriage return
     * (lines end in '\n') and U+FEFF (no BOM).
     */
    fun isAllowed(cp: Int): Boolean =
        cp == 0x9 || cp == 0xA || (cp in 0x20..0xD7FF) || (cp in 0xE000..0xFFFD && cp != 0xFEFF) || (cp in 0x10000..0x10FFFF)

    /**
     * Cleans recognised [raw] text: CR LF and lone CR become '\n', characters [isAllowed] refuses
     * (U+0000, other controls, lone surrogates, U+FFFE, U+FFFF, BOM) are dropped, trailing white
     * space is trimmed, and text past [maxUnits] units is cut before the first code point that
     * does not fit. Returns the text and whether it was cut.
     */
    fun clean(raw: String, maxUnits: Int = MAX_UNITS): Pair<String, Boolean> = clean(raw, maxUnits, null)

    /**
     * [clean], and [marks] (offsets into [raw]) moved to the cleaned text: a mark whose stretch
     * was cut off or became empty is dropped, and at most [MAX_MARKS] are kept.
     */
    fun cleanMarked(raw: String, marks: List<OcrMark>, maxUnits: Int = MAX_UNITS): Triple<String, Boolean, List<OcrMark>> {
        if (marks.isEmpty()) return clean(raw, maxUnits).let { Triple(it.first, it.second, emptyList()) }
        val map = IntArray(raw.length + 1) { -1 }
        val (text, cut) = clean(raw, maxUnits, map)
        val out = ArrayList<OcrMark>()
        for (m in marks) {
            if (out.size >= MAX_MARKS) break
            if (m.start < 0 || m.end > raw.length || m.start >= m.end) continue
            val s = map[m.start]
            val e = map[m.end]
            if (s < 0 || e < 0 || e > text.length || s >= e) continue
            if (out.isNotEmpty() && s < out.last().end) continue
            out.add(m.copy(start = s, end = e))
        }
        return Triple(text, cut, out)
    }

    /**
     * [map], when given (size `raw.length + 1`): for each index of [raw] up to the cut, the length
     * of the output before it; indices past the cut stay as they are (-1 from the caller).
     */
    private fun clean(raw: String, maxUnits: Int, map: IntArray?): Pair<String, Boolean> {
        val sb = StringBuilder(minOf(raw.length, maxUnits))
        var truncated = false
        var i = 0
        while (i < raw.length) {
            var cp = raw.codePointAt(i)
            val len = Character.charCount(cp)
            val from = i
            if (cp == 0xD) {
                cp = 0xA
                if (i + 1 < raw.length && raw[i + 1] == '\n') i++
            }
            i += len
            if (map != null) for (k in from until i) map[k] = sb.length
            if (!isAllowed(cp)) continue
            if (sb.length + Character.charCount(cp) > maxUnits) {
                truncated = true
                break
            }
            sb.appendCodePoint(cp)
        }
        if (map != null && !truncated) map[raw.length] = sb.length
        var end = sb.length
        while (end > 0 && (sb[end - 1] == ' ' || sb[end - 1] == '\n' || sb[end - 1] == '\t')) end--
        sb.setLength(end)
        return sb.toString() to truncated
    }

    /**
     * The two texts of an OCR output file as (filtered, full), or null when the file is not
     * acceptable for a reply of [units] and [fullUnits]: missing, over [MAX_FILE_BYTES], not
     * valid UTF-8, not exactly `units + fullUnits` UTF-16 units, `units` over `fullUnits` or
     * either over [MAX_UNITS], or a text holding a character [isAllowed] refuses (a BOM too, and a
     * surrogate pair split between the two texts). Used by the client to check the engine's reply.
     *
     * Layout (written by [app.venkat.offkit.engine.ops.OcrPageOp]): the UTF-8 of the filtered
     * text immediately followed by the UTF-8 of the full text; no header, no separator. The
     * lengths travel in the reply ([PdfOcrText.Ok]).
     */
    fun readTexts(file: File, units: Int, fullUnits: Int): Pair<String, String>? {
        if (units !in 0..fullUnits || fullUnits > MAX_UNITS) return null
        return try {
            if (!file.isFile || file.length() > MAX_FILE_BYTES) return null
            val bytes = file.readBytes()
            if (bytes.size > MAX_FILE_BYTES) return null
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            if (text.length != units + fullUnits) return null
            val filtered = text.substring(0, units)
            val full = text.substring(units)
            if (!allAllowed(filtered) || !allAllowed(full)) return null
            filtered to full
        } catch (e: java.io.IOException) {
            null
        }
    }

    private fun allAllowed(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!isAllowed(cp)) return false
            i += Character.charCount(cp)
        }
        return true
    }
}
