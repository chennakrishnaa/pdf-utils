package app.venkat.offkit.core.textexport

import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.Writer
import java.util.GregorianCalendar
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes plain text as a minimal Word document (.docx, OOXML WordprocessingML), with no library.
 *
 * The package has exactly three parts: `[Content_Types].xml`, `_rels/.rels` and
 * `word/document.xml`. There are no styles, fonts, settings or `docProps` (no author, dates or
 * application name): nothing about the user or the device goes into the file. Word, LibreOffice,
 * Google Docs and WPS open such a package with their default style.
 *
 * The output is deterministic: entries in a fixed order, each stamped 1980-01-01 00:00 (the DOS
 * epoch, in local time so the stored DOS fields are the same in every time zone), default
 * compression.
 */
object DocxWriter {
    const val MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    /**
     * Longest text kept in one `<w:t>` element, in chars; longer stretches are split into several
     * `<w:t>` in the same run (same rendering). Keeps one very long line (OCR text without line
     * breaks) from becoming a single multi-megabyte element, which some readers handle badly.
     */
    internal const val MAX_TEXT_ELEMENT_CHARS = 16_384

    private const val W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    private const val CONTENT_TYPES =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
            "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
            "<Override PartName=\"/word/document.xml\" " +
            "ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
            "</Types>"

    private const val RELS =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
            "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" " +
            "Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" " +
            "Target=\"word/document.xml\"/>" +
            "</Relationships>"

    private const val DOCUMENT_START =
        "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
            "<w:document xmlns:w=\"$W_NS\"><w:body>"

    private const val DOCUMENT_END = "</w:body></w:document>"

    /** Paragraph that starts a new page (every page after the first begins with one). */
    private const val P_PAGE_BREAK = "<w:p><w:pPr><w:pageBreakBefore/></w:pPr>"
    private const val P_START = "<w:p>"
    private const val P_END = "</w:p>"
    private const val R_START = "<w:r>"
    private const val R_END = "</w:r>"
    private const val T_START = "<w:t xml:space=\"preserve\">"
    private const val T_END = "</w:t>"
    private const val TAB = "<w:tab/>"

    private const val WRITE_BUFFER_CHARS = 64 * 1024

    /** 1980-01-01 00:00 local time: the earliest DOS time, the same stored fields in any zone. */
    private fun fixedTime(): Long = GregorianCalendar(1980, 0, 1, 0, 0, 0).timeInMillis

    /**
     * Writes [pages] as a .docx to [out]. One entry of [pages] per PDF page; each line break
     * (`\n`, `\r\n` or `\r`) starts a new paragraph (so an empty page, or an empty line, is an
     * empty paragraph); every page after the first starts on a new page (`w:pageBreakBefore` on
     * its first paragraph). An empty list gives a document with one empty paragraph.
     *
     * Tabs become `<w:tab/>`; `& < > " '` are escaped; characters that XML 1.0 does not allow
     * (U+0000–U+001F other than tab, LF and CR, U+FFFE, U+FFFF and unpaired surrogates) are
     * dropped. Supplementary characters (emoji) and every script are kept as they are.
     *
     * Streams through a small buffer: memory use is the input plus about 64 K chars, whatever the
     * input size. Does not close [out] (the zip is finished and [out] flushed).
     */
    fun write(pages: List<String>, out: OutputStream) {
        val zip = ZipOutputStream(NonClosing(out))
        val time = fixedTime()
        val writer = zip.writer(Charsets.UTF_8).buffered(WRITE_BUFFER_CHARS)
        fun part(name: String, body: (Writer) -> Unit) {
            zip.putNextEntry(ZipEntry(name).apply { this.time = time })
            body(writer)
            writer.flush()
            zip.closeEntry()
        }
        part("[Content_Types].xml") { it.write(CONTENT_TYPES) }
        part("_rels/.rels") { it.write(RELS) }
        part("word/document.xml") { w ->
            w.write(DOCUMENT_START)
            if (pages.isEmpty()) {
                w.write("<w:p/>")
            } else {
                pages.forEachIndexed { index, page -> writePage(page, index > 0, w) }
            }
            w.write(DOCUMENT_END)
        }
        zip.finish()
        out.flush()
    }

    /** One page: its paragraphs, the first marked to begin a new page when [newPage]. */
    private fun writePage(page: String, newPage: Boolean, w: Writer) {
        val p = ParagraphWriter(w)
        w.write(if (newPage) P_PAGE_BREAK else P_START)
        var i = 0
        val n = page.length
        while (i < n) {
            val c = page[i]
            when {
                c == '\n' || c == '\r' -> {
                    if (c == '\r' && i + 1 < n && page[i + 1] == '\n') i++
                    p.endRun()
                    w.write(P_END)
                    w.write(P_START)
                }
                c == '\t' -> p.tab()
                c < ' ' || c == '￾' || c == '￿' -> Unit // Not allowed in XML 1.0.
                Character.isHighSurrogate(c) -> {
                    if (i + 1 < n && Character.isLowSurrogate(page[i + 1])) {
                        p.pair(c, page[i + 1])
                        i++
                    } // else unpaired: dropped.
                }
                Character.isLowSurrogate(c) -> Unit // Unpaired: dropped.
                else -> p.char(c)
            }
            i++
        }
        p.endRun()
        w.write(P_END)
    }

    /** Writes the runs of one paragraph: opens `<w:r>`/`<w:t>` lazily, splits long `<w:t>`. */
    private class ParagraphWriter(private val w: Writer) {
        private var inRun = false
        private var inText = false
        private var textChars = 0

        private fun openRun() {
            if (!inRun) {
                w.write(R_START)
                inRun = true
            }
        }

        private fun openText(needed: Int) {
            if (inText && textChars + needed > MAX_TEXT_ELEMENT_CHARS) closeText()
            if (!inText) {
                openRun()
                w.write(T_START)
                inText = true
                textChars = 0
            }
            textChars += needed
        }

        private fun closeText() {
            if (inText) {
                w.write(T_END)
                inText = false
            }
        }

        fun char(c: Char) {
            openText(1)
            when (c) {
                '&' -> w.write("&amp;")
                '<' -> w.write("&lt;")
                '>' -> w.write("&gt;")
                '"' -> w.write("&quot;")
                '\'' -> w.write("&apos;")
                else -> w.write(c.code)
            }
        }

        fun pair(high: Char, low: Char) {
            openText(2)
            w.write(high.code)
            w.write(low.code)
        }

        fun tab() {
            closeText()
            openRun()
            w.write(TAB)
        }

        fun endRun() {
            closeText()
            if (inRun) {
                w.write(R_END)
                inRun = false
            }
        }
    }

    /** Passes everything through to [out] but never closes it. */
    private class NonClosing(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun close() = flush()
    }
}
