package app.venkat.offkit.core.textexport

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.annotation.VisibleForTesting
import androidx.core.content.FileProvider
import app.venkat.offkit.R
import app.venkat.offkit.core.PdfJobs
import app.venkat.offkit.core.sanitizeDisplayName
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** What [TextExport.copy] did. */
enum class CopyOutcome {
    /** The whole text is on the clipboard. */
    Copied,

    /** Longer than [TextExport.MAX_INLINE_CHARS]: nothing was copied (offer Share or Save instead). */
    TooLarge,

    /** The clipboard service is missing or refused the clip; nothing was copied. */
    Refused,
}

/** Separator between pages in joined text and in the .txt file: one blank line. */
internal const val PAGE_SEPARATOR = "\n\n"

/**
 * Writes [pages] to [out] as UTF-8 text without a byte order mark, pages separated by one blank
 * line ([PAGE_SEPARATOR]), exactly as [TextExport.joinPages] would give, but streamed page by
 * page. Line endings are written as they are. An unpaired surrogate is written as `?` (the UTF-8
 * encoder's replacement). Does not close [out]; flushes it.
 *
 * No BOM: Android's text viewers, WhatsApp, Gmail and other mail apps read `text/plain` as UTF-8
 * by default, and a BOM can show up as a stray character in previews or when files are joined.
 */
fun writeTxt(pages: List<String>, out: OutputStream) {
    val writer = out.writer(Charsets.UTF_8).buffered(64 * 1024)
    pages.forEachIndexed { index, page ->
        if (index > 0) writer.write(PAGE_SEPARATOR)
        if (index == pages.lastIndex && page.isNotEmpty() && Character.isHighSurrogate(page.last())) {
            // The encoder holds a high surrogate back for its pair, and flush() does not release it
            // (only close() would, and [out] must stay open): write the lone last one as its '?'.
            writer.write(page, 0, page.length - 1)
            writer.write('?'.code)
        } else {
            writer.write(page)
        }
    }
    writer.flush()
}

/**
 * The three things the OCR screen does with the extracted text: copy it, share it, save it as a
 * Word document. Safe to call from a ViewModel; the suspend functions do their file work on the
 * app's IO dispatcher ([PdfJobs.ioDispatcher]).
 */
object TextExport {
    /**
     * Longest text copied to the clipboard or put inline into a share intent (`EXTRA_TEXT`), in
     * chars. Both travel to the system in one binder transaction, whose buffer is about 1 MB per
     * process and shared by all calls in flight; a Java string is 2 bytes a char in a parcel, so
     * 100,000 chars is about 200 KB, which leaves room for the intent being parcelled again by
     * the chooser. The same value as the reader's copy limit (`SelectionMath.MAX_COPY_CHARS`).
     * Longer text is not copied and is shared as a .txt file instead.
     */
    const val MAX_INLINE_CHARS = 100_000

    const val MIME_TEXT = "text/plain"

    private const val DOCX_EXTENSION = ".docx"
    private const val TXT_EXTENSION = ".txt"
    private const val PDF_EXTENSION = ".pdf"
    private const val FALLBACK_BASE = "document"

    /** Longest share-file name in UTF-8 bytes, as for the app's other shared copies (file systems allow 255). */
    private const val MAX_SHARE_NAME_BYTES = 200

    /** The directory of the last .txt shared from here, deleted when the next one is made. */
    @Volatile
    private var lastShareDir: File? = null

    /** Joined text for copy and share: pages as they are, separated by one blank line. */
    fun joinPages(pages: List<String>): String = pages.joinToString(PAGE_SEPARATOR)

    /** Length of [joinPages] without building it. */
    private fun joinedLength(pages: List<String>): Long =
        pages.sumOf { it.length.toLong() } + PAGE_SEPARATOR.length.toLong() * (pages.size - 1).coerceAtLeast(0)

    /**
     * Copies [text] to the system clipboard as plain text. Text longer than [MAX_INLINE_CHARS] is
     * not copied at all ([CopyOutcome.TooLarge]): a cut copy would silently lose text. Returns
     * [CopyOutcome.Refused] when there is no clipboard service or it throws (for example a binder
     * transaction that is still too large). Never throws. Android 13 and later show their own
     * "Copied" notice; the screen decides whether to add one (as the reader does).
     */
    fun copy(context: Context, text: String): CopyOutcome {
        if (text.length > MAX_INLINE_CHARS) return CopyOutcome.TooLarge
        return try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return CopyOutcome.Refused
            clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.textexport_clip_label), text))
            CopyOutcome.Copied
        } catch (e: Exception) {
            CopyOutcome.Refused
        }
    }

    /**
     * A system chooser (`Intent.createChooser`, no title, as the app's other shares) for the text
     * of [pages], joined as in [joinPages]:
     * - up to [MAX_INLINE_CHARS] chars: `ACTION_SEND`, `text/plain`, the text as `EXTRA_TEXT`;
     * - longer: the text is written ([writeTxt]) to `cacheDir/shared/<random id>/<[txtName] of
     *   [baseName]>` and shared as `EXTRA_STREAM` (and `ClipData`) from the app's share provider,
     *   with `FLAG_GRANT_READ_URI_PERMISSION` so only the chosen app may read it.
     *
     * The file follows the rules of every shared copy: it stays until `PdfJobs.wipeShared` (the
     * next tool job) or the next process start, and the previous .txt made here is deleted when a
     * new one is made. Throws [IOException] (the partial file is deleted) or [CancellationException].
     */
    suspend fun prepareShare(context: Context, pages: List<String>, baseName: String): Intent {
        val jobs = PdfJobs.get(context)
        if (joinedLength(pages) <= MAX_INLINE_CHARS) {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = MIME_TEXT
                putExtra(Intent.EXTRA_TEXT, joinPages(pages))
            }
            return Intent.createChooser(send, null)
        }
        val app = context.applicationContext ?: context
        val (uri, name) = withContext(jobs.ioDispatcher) { writeShareFile(app, jobs.sharedRoot, pages, baseName) }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = MIME_TEXT
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData(name, arrayOf(MIME_TEXT), ClipData.Item(uri))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private suspend fun writeShareFile(app: Context, sharedRoot: File, pages: List<String>, baseName: String): Pair<Uri, String> {
        lastShareDir?.let { stale ->
            lastShareDir = null
            if (stale.parentFile?.canonicalFile == sharedRoot.canonicalFile) stale.deleteRecursively()
        }
        val name = shareFileName(txtName(baseName))
        val dir = File(sharedRoot, UUID.randomUUID().toString())
        try {
            if (!dir.mkdirs()) throw IOException("Cannot create share directory")
            val target = File(dir, name)
            currentCoroutineContext().ensureActive()
            FileOutputStream(target).use { writeTxt(pages, it) }
            currentCoroutineContext().ensureActive()
            val uri = FileProvider.getUriForFile(app, PdfJobs.shareAuthority(app), target)
            lastShareDir = dir
            return uri to name
        } catch (e: Throwable) {
            withContext(NonCancellable) { dir.deleteRecursively() }
            if (e is IllegalArgumentException) throw IOException("Cannot share file", e)
            throw e
        }
    }

    /**
     * Writes [pages] as a .docx ([DocxWriter]) to [dest], a Uri from the system "create document"
     * picker, opened with mode `"wt"`, on the IO dispatcher. Success only once the document is
     * written, flushed and closed. On failure the destination is cleaned up as the tools' save
     * does it ([PdfJobs.deleteDestination] once opened, [PdfJobs.deleteDestinationIfEmpty] if
     * it could not be opened) and the error returned; a cancellation is rethrown after cleanup.
     */
    suspend fun saveDocx(context: Context, pages: List<String>, dest: Uri): Result<Unit> =
        saveDocx(context, pages, dest) { ctx, uri -> ctx.contentResolver.openOutputStream(uri, "wt") }

    @VisibleForTesting
    internal suspend fun saveDocx(
        context: Context,
        pages: List<String>,
        dest: Uri,
        open: (Context, Uri) -> OutputStream?,
    ): Result<Unit> {
        val jobs = PdfJobs.get(context)
        val app = context.applicationContext ?: context
        return withContext(jobs.ioDispatcher) {
            var opened = false
            try {
                val stream = open(app, dest) ?: throw IOException("Cannot open destination")
                opened = true
                stream.use { out ->
                    if (!currentCoroutineContext().isActive) throw CancellationException("Save cancelled")
                    DocxWriter.write(pages, out)
                    if (out is FileOutputStream) {
                        try {
                            out.fd.sync()
                        } catch (e: IOException) {
                            // Best effort: pipes and some providers cannot sync.
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                Result.success(Unit)
            } catch (e: Throwable) {
                withContext(NonCancellable) {
                    if (opened) jobs.deleteDestination(dest) else jobs.deleteDestinationIfEmpty(dest)
                }
                when (e) {
                    is CancellationException -> throw e
                    is Exception -> Result.failure(e)
                    else -> Result.failure(IOException("Save failed", e))
                }
            }
        }
    }

    /** Suggested Word file name: "Report.pdf" -> "Report.docx" (see [exportName]). */
    fun docxName(pdfName: String): String = exportName(pdfName, DOCX_EXTENSION)

    /** Suggested text file name: "Report.pdf" -> "Report.txt" (see [exportName]). */
    fun txtName(pdfName: String): String = exportName(pdfName, TXT_EXTENSION)

    /**
     * [pdfName] made safe by [sanitizeDisplayName] (no controls, no `/ \ :`, at most 120 code
     * points with the extension), a trailing `.pdf` (any case) replaced by [extension], or
     * [extension] added. "document" is used when no visible name is left.
     */
    private fun exportName(pdfName: String, extension: String): String {
        val clean = sanitizeDisplayName(pdfName, "")
        val base = (if (clean.endsWith(PDF_EXTENSION, ignoreCase = true)) clean.dropLast(PDF_EXTENSION.length) else clean)
            .trimEnd()
        val usableBase = base.takeIf { b -> b.any { !it.isWhitespace() && it != '.' } } ?: FALLBACK_BASE
        val named = sanitizeDisplayName(usableBase + extension, FALLBACK_BASE + extension)
        return if (named.endsWith(extension)) named else FALLBACK_BASE + extension
    }

    /**
     * [name] (already an [exportName]) cut to [MAX_SHARE_NAME_BYTES] UTF-8 bytes for a file on
     * disk, keeping its extension and never splitting a code point.
     */
    @VisibleForTesting
    internal fun shareFileName(name: String): String {
        if (name.toByteArray(Charsets.UTF_8).size <= MAX_SHARE_NAME_BYTES) return name
        val dot = name.lastIndexOf('.')
        val ext = if (dot > 0) name.substring(dot) else ""
        val base = name.substring(0, name.length - ext.length)
        val budget = MAX_SHARE_NAME_BYTES - ext.toByteArray(Charsets.UTF_8).size
        var bytes = 0
        var end = 0
        while (end < base.length) {
            val cp = base.codePointAt(end)
            val size = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8).size
            if (bytes + size > budget) break
            bytes += size
            end += Character.charCount(cp)
        }
        return base.substring(0, end).trimEnd() + ext
    }
}
