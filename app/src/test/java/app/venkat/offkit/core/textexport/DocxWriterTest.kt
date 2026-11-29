package app.venkat.offkit.core.textexport

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.TimeZone
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.SAXParserFactory

class DocxWriterTest {
    private val wNs = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    private fun docx(pages: List<String>): ByteArray = ByteArrayOutputStream().also { DocxWriter.write(pages, it) }.toByteArray()

    /** Entries in order, name to bytes. */
    private fun entries(bytes: ByteArray): List<Pair<String, ByteArray>> {
        val out = mutableListOf<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                out += e.name to zip.readBytes()
            }
        }
        return out
    }

    private fun parse(xml: ByteArray): org.w3c.dom.Document =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            .parse(ByteArrayInputStream(xml))

    private fun documentXml(bytes: ByteArray): ByteArray = entries(bytes).single { it.first == "word/document.xml" }.second

    /** A paragraph as read back: its text (`w:tab` as a tab) and whether it starts a new page. */
    private data class Para(val text: String, val pageBreak: Boolean)

    private fun paragraphs(bytes: ByteArray): List<Para> {
        val doc = parse(documentXml(bytes))
        val body = doc.documentElement.getElementsByTagNameNS(wNs, "body").item(0) as Element
        val ps = body.getElementsByTagNameNS(wNs, "p")
        return (0 until ps.length).map { i ->
            val p = ps.item(i) as Element
            val sb = StringBuilder()
            fun walk(n: org.w3c.dom.Node) {
                if (n is Element && n.namespaceURI == wNs) {
                    when (n.localName) {
                        "t" -> {
                            assertEquals("preserve", n.getAttributeNS("http://www.w3.org/XML/1998/namespace", "space"))
                            sb.append(n.textContent)
                            return
                        }
                        "tab" -> sb.append('\t')
                    }
                }
                val kids = n.childNodes
                for (k in 0 until kids.length) walk(kids.item(k))
            }
            walk(p)
            Para(sb.toString(), p.getElementsByTagNameNS(wNs, "pageBreakBefore").length > 0)
        }
    }

    private fun texts(pages: List<String>) = paragraphs(docx(pages)).map { it.text }

    @Test
    fun packageHasExactlyTheThreePartsAndEachParsesAsXml() {
        val e = entries(docx(listOf("Hello")))
        assertEquals(listOf("[Content_Types].xml", "_rels/.rels", "word/document.xml"), e.map { it.first })
        e.forEach { (_, xml) -> parse(xml) }
        val types = parse(e[0].second).documentElement
        assertEquals("http://schemas.openxmlformats.org/package/2006/content-types", types.namespaceURI)
        val rels = parse(e[1].second).documentElement
        assertEquals("word/document.xml", (rels.getElementsByTagName("Relationship").item(0) as Element).getAttribute("Target"))
        assertEquals(wNs, parse(e[2].second).documentElement.namespaceURI)
        // No metadata at all: no author, no dates, no application name.
        val all = e.joinToString("") { String(it.second, Charsets.UTF_8) }
        assertFalse(all.contains("creator") || all.contains("dcterms") || all.contains("Application"))
    }

    @Test
    fun eachLineIsAParagraphAndPagesAfterTheFirstStartANewPage() {
        assertEquals(
            listOf(Para("a", false), Para("b", false), Para("c", true), Para("d", false), Para("e", true)),
            paragraphs(docx(listOf("a\nb", "c\nd", "e"))),
        )
    }

    @Test
    fun emptyPageStillGivesAPageAndEmptyListGivesAValidDocument() {
        assertEquals(listOf(Para("x", false), Para("", true), Para("y", true)), paragraphs(docx(listOf("x", "", "y"))))
        assertEquals(listOf(Para("", false)), paragraphs(docx(emptyList())))
        assertEquals(listOf(Para("", false)), paragraphs(docx(listOf(""))))
    }

    @Test
    fun tabsBecomeTabElements() {
        val bytes = docx(listOf("a\tb\t\tc\t"))
        assertEquals(listOf("a\tb\t\tc\t"), paragraphs(bytes).map { it.text })
        assertTrue(String(documentXml(bytes), Charsets.UTF_8).contains("<w:tab/><w:tab/>"))
    }

    @Test
    fun markupCharactersAreEscaped() {
        val s = "Tom & Jerry <b>\"quoted\" 'single'</b> ]]> &amp;"
        val bytes = docx(listOf(s))
        assertEquals(listOf(s), paragraphs(bytes).map { it.text })
        val xml = String(documentXml(bytes), Charsets.UTF_8)
        assertTrue(xml.contains("Tom &amp; Jerry &lt;b&gt;&quot;quoted&quot; &apos;single&apos;"))
        assertFalse(xml.contains("<b>"))
    }

    @Test
    fun charactersIllegalInXmlAreDropped() {
        val s = "a\u0000b\u0001c\u0008d\u000Be\u000Cf\u001Fg￾h￿i\u007F\u0085j"
        assertEquals(listOf("abcdefghi\u007F\u0085j"), texts(listOf(s)))
    }

    @Test
    fun loneSurrogatesAreDroppedAndPairsKept() {
        assertEquals(listOf("abc😀d"), texts(listOf("\uDC00a\uD800b\uDBFFc😀d\uD83D")))
        assertEquals(listOf("", "x"), texts(listOf("\uD800\n\uDFFFx")))
    }

    @Test
    fun emojiAndNonLatinScriptsAreKept() {
        val s = "😀 👍🏽 👨‍👩‍👧 नमस्ते 日本語 مرحبا Ελληνικά עברית 𝄞"
        assertEquals(listOf(s), texts(listOf(s)))
    }

    @Test
    fun crLfAndCrAreLineBreaks() {
        assertEquals(listOf("a", "b", "c", "", "d", ""), texts(listOf("a\r\nb\rc\n\nd\r")))
        assertEquals(listOf("a", "", "b"), texts(listOf("a\r\rb")))
    }

    @Test
    fun longLineIsSplitIntoSeveralTextElementsWithoutLosingText() {
        // A surrogate pair straddles the split point.
        val s = "x".repeat(DocxWriter.MAX_TEXT_ELEMENT_CHARS - 1) + "😀" + "y".repeat(40_000)
        val bytes = docx(listOf(s))
        assertEquals(listOf(s), paragraphs(bytes).map { it.text })
        val ts = parse(documentXml(bytes)).getElementsByTagNameNS(wNs, "t")
        assertTrue(ts.length >= 3)
        for (i in 0 until ts.length) assertTrue(ts.item(i).textContent.length <= DocxWriter.MAX_TEXT_ELEMENT_CHARS)
    }

    @Test
    fun outputIsByteIdenticalForTheSameInputInAnyTimeZone() {
        val pages = listOf("Page one\twith tab", "", "😀 & <done>")
        val first = docx(pages)
        assertArrayEquals(first, docx(pages))
        val saved = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))
            assertArrayEquals(first, docx(pages))
            TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
            assertArrayEquals(first, docx(pages))
        } finally {
            TimeZone.setDefault(saved)
        }
    }

    @Test
    fun doesNotCloseTheStream() {
        var closed = false
        val sink = object : ByteArrayOutputStream() {
            override fun close() {
                closed = true
            }
        }
        DocxWriter.write(listOf("x"), sink)
        assertFalse(closed)
        assertEquals(3, entries(sink.toByteArray()).size)
    }

    @Test
    fun tenMillionCharactersStreamWithinTheTestHeap() {
        val line = "The quick brown fox & the <lazy> dog\tjumps 😀 नमस्ते over it.\n" // 60 chars
        val perPage = 100_000
        val page = line.repeat(perPage / line.length + 1).substring(0, perPage)
        val pages = List(100) { page } // 10,000,000 chars (the same String, as an OCR result may be distinct ones)
        var written = 0L
        val counting = object : OutputStream() {
            override fun write(b: Int) {
                written++
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                written += len
            }
        }
        val start = System.nanoTime()
        DocxWriter.write(pages, counting)
        val seconds = (System.nanoTime() - start) / 1e9
        assertTrue("took $seconds s", seconds < 60)
        assertTrue(written > 0)

        // A real copy, read back with a streaming (SAX) parser: every char of text arrives.
        val bytes = docx(pages)
        var textChars = 0L
        var paragraphs = 0
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.name != "word/document.xml") continue
                val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser()
                var inT = false
                parser.parse(
                    object : java.io.FilterInputStream(zip) {
                        override fun close() = Unit
                    },
                    object : DefaultHandler() {
                        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
                            if (uri == wNs && localName == "t") inT = true
                            if (uri == wNs && localName == "tab") textChars++
                            if (uri == wNs && localName == "p") paragraphs++
                        }

                        override fun endElement(uri: String, localName: String, qName: String) {
                            if (uri == wNs && localName == "t") inT = false
                        }

                        override fun characters(ch: CharArray, start: Int, length: Int) {
                            if (inT) textChars += length
                        }
                    },
                )
            }
        }
        val newlines = pages.sumOf { p -> p.count { it == '\n' } }
        assertEquals(10_000_000L - newlines, textChars)
        assertEquals(newlines + pages.size, paragraphs)
    }
}
