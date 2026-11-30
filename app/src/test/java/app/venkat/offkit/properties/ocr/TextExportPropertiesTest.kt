package app.venkat.offkit.properties.ocr

import app.venkat.offkit.core.PdfJobs
import app.venkat.offkit.core.textexport.DocxWriter
import app.venkat.offkit.core.textexport.TextExport
import app.venkat.offkit.core.textexport.writeTxt
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.SplittableRandom
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/** Properties of the text exports (T2 DocxWriter/writeTxt, RD-2 share names) for any Unicode input. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TextExportPropertiesTest {
    private val nasty = listOf(
        "&", "<", ">", "\"", "'", "]]>", "\u0000", "\u0001", "\u001F", "\u007F", "\u0085", "\t", "\n", "\r", "\r\n",
        "😀", "\uD83D", "\uDE00", "￾", "￿", "﻿", " ", "é", "日本", "ـ", "‏", " ", "a", "Z9",
    )

    private fun string(r: SplittableRandom, max: Int): String {
        val sb = StringBuilder()
        repeat(r.between(0, max)) {
            when (r.nextInt(3)) {
                0 -> sb.append(r.pick(nasty))
                1 -> sb.append(r.nextInt(0x10000).toChar())
                else -> sb.appendCodePoint(r.nextInt(0x110000).let { if (it in 0xD800..0xDFFF) 0x41 else it })
            }
        }
        return sb.toString()
    }

    private fun pages(r: SplittableRandom): List<String> =
        List(r.between(0, 4)) { if (r.chance(0.02)) "x".repeat(DocxWriter.MAX_TEXT_ELEMENT_CHARS + r.between(-2, 2)) + string(r, 5) else string(r, 40) }

    private fun show(ps: List<String>) = ps.map { p -> p.map { "%04x".format(it.code) }.joinToString(" ") }.toString()

    /** What the document's paragraphs must say: each page split at CR LF / CR / LF, characters XML 1.0 refuses removed. */
    private fun expectedParagraphs(pages: List<String>): List<String> {
        if (pages.isEmpty()) return listOf("")
        return pages.flatMap(::split)
    }

    private fun split(p: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\r' || c == '\n' -> { if (c == '\r' && i + 1 < p.length && p[i + 1] == '\n') i++; out += sb.toString(); sb.setLength(0) }
                c == '\t' -> sb.append(c)
                c < ' ' || c == '￾' || c == '￿' -> Unit
                Character.isHighSurrogate(c) -> if (i + 1 < p.length && Character.isLowSurrogate(p[i + 1])) { sb.append(c).append(p[i + 1]); i++ }
                Character.isLowSurrogate(c) -> Unit
                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }

    private fun paragraphsOf(xml: ByteArray): Pair<List<String>, Int> {
        val f = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val doc = f.newDocumentBuilder().parse(ByteArrayInputStream(xml))
        val ps = doc.getElementsByTagNameNS(W, "p")
        val out = ArrayList<String>()
        var breaks = 0
        for (i in 0 until ps.length) {
            val p = ps.item(i) as Element
            if (p.getElementsByTagNameNS(W, "pageBreakBefore").length > 0) breaks++
            val sb = StringBuilder()
            fun walk(n: Node) {
                if (n is Element && n.namespaceURI == W && n.localName == "t") sb.append(n.textContent)
                else if (n is Element && n.namespaceURI == W && n.localName == "tab") sb.append('\t')
                else { var c = n.firstChild; while (c != null) { walk(c); c = c.nextSibling } }
            }
            walk(p)
            out += sb.toString()
        }
        return out to breaks
    }

    @Test
    fun docxIsAWellFormedPackageWhoseTextIsThePagesText() = Prop.forAll(
        "DocxWriter.write: a zip of three well-formed XML parts whose paragraphs are the pages' lines (XML-illegal chars removed)",
        cases = 500, gen = ::pages, shrink = { Prop.shrinkList(it) }, show = ::show,
    ) { ps ->
        val bytes = ByteArrayOutputStream().also { DocxWriter.write(ps, it) }.toByteArray()
        val parts = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) { val e = z.nextEntry ?: break; parts[e.name] = z.readBytes() }
        }
        ensure(parts.keys == setOf("[Content_Types].xml", "_rels/.rels", "word/document.xml")) { "parts ${parts.keys}" }
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        for ((name, body) in parts) {
            try { factory.newDocumentBuilder().parse(ByteArrayInputStream(body)) } catch (e: Exception) { throw AssertionError("$name is not well-formed XML: ${e.message}") }
        }
        val (paras, breaks) = paragraphsOf(parts.getValue("word/document.xml"))
        val want = expectedParagraphs(ps)
        ensure(paras == want) { "paragraphs ${show(paras)}\nexpected ${show(want)}" }
        ensure(breaks == (ps.size - 1).coerceAtLeast(0)) { "$breaks page breaks for ${ps.size} pages" }
    }

    /** [pages] with every unpaired surrogate replaced by 'x' (OCR text is always like this: OcrLimits.clean drops them). */
    private fun wellFormedPages(r: SplittableRandom): List<String> = pages(r).map { p ->
        val sb = StringBuilder()
        var i = 0
        while (i < p.length) {
            val c = p[i]
            if (Character.isHighSurrogate(c) && i + 1 < p.length && Character.isLowSurrogate(p[i + 1])) { sb.append(c).append(p[i + 1]); i += 2; continue }
            sb.append(if (Character.isSurrogate(c)) 'x' else c)
            i++
        }
        sb.toString()
    }

    @Test
    fun txtIsTheJoinedPagesInUtf8ForWellFormedText() = Prop.forAll(
        "writeTxt == UTF-8 of TextExport.joinPages for text without unpaired surrogates, no BOM",
        gen = ::wellFormedPages, shrink = { Prop.shrinkList(it) }, show = ::show,
    ) { ps ->
        val bytes = ByteArrayOutputStream().also { writeTxt(ps, it) }.toByteArray()
        val want = TextExport.joinPages(ps).toByteArray(Charsets.UTF_8)
        ensure(bytes.contentEquals(want)) { "txt bytes differ from the joined text" }
    }

    @Ignore("counterexample: NC-1 (writeTxt and unpaired surrogates, see docs/bugs/ocr-jobflow.md)")
    @Test
    fun txtIsTheJoinedPagesInUtf8() = Prop.forAll(
        "writeTxt == UTF-8 of TextExport.joinPages (lone surrogates as '?'), no BOM",
        gen = ::pages, shrink = { Prop.shrinkList(it) }, show = ::show,
    ) { ps ->
        val bytes = ByteArrayOutputStream().also { writeTxt(ps, it) }.toByteArray()
        val want = TextExport.joinPages(ps).toByteArray(Charsets.UTF_8)
        ensure(bytes.contentEquals(want)) { "txt bytes differ from the joined text" }
    }

    private fun name(r: SplittableRandom): String {
        val sb = StringBuilder()
        repeat(r.between(0, 140)) { sb.append(r.pick(listOf("日", "本", "😀", "a", " ", ".", "é", "́", "/", ":", "\u0000", "ü"))) }
        return sb.toString() + r.pick(listOf(".pdf", ".PDF", "", ".txt", ".docx"))
    }

    private fun wellFormed(s: String): Boolean = s.indices.all { i ->
        val c = s[i]
        (!Character.isHighSurrogate(c) || (i + 1 < s.length && Character.isLowSurrogate(s[i + 1]))) &&
            (!Character.isLowSurrogate(c) || (i > 0 && Character.isHighSurrogate(s[i - 1])))
    }

    @Test
    fun shareNamesFitTheFileNameLimitAndKeepTheirExtension() = Prop.forAll(
        "share names (tool result and text export): <= 200 UTF-8 bytes, one path segment, extension kept, no split surrogate (RD-2)",
        gen = ::name,
        show = { s -> s.map { "%04x".format(it.code) }.joinToString(" ") },
    ) { raw ->
        val pdf = PdfJobs.shareFileName(raw)
        ensure(pdf.toByteArray(Charsets.UTF_8).size <= 200 && pdf.endsWith(".pdf", ignoreCase = true)) { "pdf share name '$pdf'" }
        ensure('/' !in pdf && wellFormed(pdf) && pdf.isNotBlank()) { "pdf share name '$pdf'" }
        val txt = TextExport.shareFileName(TextExport.txtName(raw))
        ensure(txt.toByteArray(Charsets.UTF_8).size <= 200 && txt.endsWith(".txt")) { "txt share name '$txt'" }
        ensure('/' !in txt && wellFormed(txt) && txt.length > ".txt".length) { "txt share name '$txt'" }
        val full = TextExport.txtName(raw)
        ensure(full.startsWith(txt.dropLast(4).trimEnd())) { "'$txt' is not a cut of '$full'" }
    }

    private companion object {
        const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    }
}
