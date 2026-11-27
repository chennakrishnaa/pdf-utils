package app.venkat.offkit.core.textexport

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.core.CoreTestSupport
import app.venkat.offkit.core.PdfJobs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TextExportTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        CoreTestSupport.clearFileProviderCache()
    }

    @After
    fun tearDown() {
        PdfJobs.resetForTesting()
    }

    private val sharedRoot get() = File(context.cacheDir, "shared")
    private fun sharedFiles() = sharedRoot.walkTopDown().filter { it.isFile }.toList()
    private fun clipText(): String? =
        context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

    @Suppress("DEPRECATION")
    private fun inner(chooser: Intent): Intent {
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        return chooser.getParcelableExtra(Intent.EXTRA_INTENT)!!
    }

    // --- join ---

    @Test
    fun joinPagesSeparatesPagesWithOneBlankLine() {
        assertEquals("", TextExport.joinPages(emptyList()))
        assertEquals("a", TextExport.joinPages(listOf("a")))
        assertEquals("a\nb\n\n\n\nc", TextExport.joinPages(listOf("a\nb", "", "c")))
    }

    @Test
    fun writeTxtMatchesJoinPagesInUtf8WithoutBom() {
        val pages = listOf("Hello 😀", "", "नमस्ते\r\nend")
        val out = ByteArrayOutputStream()
        writeTxt(pages, out)
        val bytes = out.toByteArray()
        assertEquals(TextExport.joinPages(pages), String(bytes, Charsets.UTF_8))
        assertFalse(bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte())
    }

    // --- copy ---

    @Test
    fun copyPutsTextOnTheClipboard() {
        assertEquals(CopyOutcome.Copied, TextExport.copy(context, "Hello & bye"))
        assertEquals("Hello & bye", clipText())
        val atCap = "x".repeat(TextExport.MAX_INLINE_CHARS)
        assertEquals(CopyOutcome.Copied, TextExport.copy(context, atCap))
        assertEquals(atCap, clipText())
    }

    @Test
    fun copyRefusesTextOverTheCapAndLeavesTheClipboardAlone() {
        TextExport.copy(context, "before")
        assertEquals(CopyOutcome.TooLarge, TextExport.copy(context, "x".repeat(TextExport.MAX_INLINE_CHARS + 1)))
        assertEquals("before", clipText())
    }

    @Test
    fun copyReportsRefusedWhenThereIsNoClipboardOrItThrows() {
        val noClipboard = object : ContextWrapper(context) {
            override fun getSystemService(name: String): Any? = if (name == Context.CLIPBOARD_SERVICE) null else super.getSystemService(name)
        }
        assertEquals(CopyOutcome.Refused, TextExport.copy(noClipboard, "x"))
        val throwing = object : ContextWrapper(context) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.CLIPBOARD_SERVICE) throw RuntimeException("binder") else super.getSystemService(name)
        }
        assertEquals(CopyOutcome.Refused, TextExport.copy(throwing, "x"))
    }

    // --- share ---

    @Test
    fun smallTextIsSharedInline() = runBlocking {
        val chooser = TextExport.prepareShare(context, listOf("one", "two"), "Report.pdf")
        val send = inner(chooser)
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals("one\n\ntwo", send.getStringExtra(Intent.EXTRA_TEXT))
        assertFalse(send.hasExtra(Intent.EXTRA_STREAM))
        assertNull(send.clipData)
        assertEquals(0, send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertTrue(sharedFiles().isEmpty())
    }

    @Test
    fun textExactlyAtTheCapIsInlineAndOneMoreGoesToAFile() = runBlocking {
        val half = TextExport.MAX_INLINE_CHARS / 2 - 1 // two pages + "\n\n" = cap
        val atCap = listOf("a".repeat(half), "b".repeat(half))
        assertEquals(TextExport.MAX_INLINE_CHARS, TextExport.joinPages(atCap).length)
        assertTrue(inner(TextExport.prepareShare(context, atCap, "r.pdf")).hasExtra(Intent.EXTRA_TEXT))
        val over = listOf("a".repeat(half), "b".repeat(half + 1))
        val send = inner(TextExport.prepareShare(context, over, "r.pdf"))
        assertFalse(send.hasExtra(Intent.EXTRA_TEXT))
        assertTrue(send.hasExtra(Intent.EXTRA_STREAM))
    }

    @Suppress("DEPRECATION")
    @Test
    fun largeTextIsSharedAsATxtFileThroughTheShareProvider() = runBlocking {
        val pages = listOf("😀 " + "x".repeat(TextExport.MAX_INLINE_CHARS), "page two\tend")
        val chooser = TextExport.prepareShare(context, pages, "Annual Report.PDF")
        assertTrue(chooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val send = inner(chooser)
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("content", uri.scheme)
        assertEquals(PdfJobs.shareAuthority(context), uri.authority)
        assertEquals(uri, send.clipData!!.getItemAt(0).uri)
        assertEquals("text/plain", send.clipData!!.description.getMimeType(0))
        assertEquals("Annual Report.txt", uri.lastPathSegment)
        val file = sharedFiles().single()
        assertEquals("Annual Report.txt", file.name)
        assertEquals(sharedRoot.canonicalFile, file.parentFile!!.parentFile!!.canonicalFile)
        assertEquals(TextExport.joinPages(pages), file.readText(Charsets.UTF_8))
    }

    @Test
    fun aNewLargeShareReplacesTheLastTxtAndWipeSharedRemovesIt() = runBlocking {
        val big = listOf("y".repeat(TextExport.MAX_INLINE_CHARS + 1))
        TextExport.prepareShare(context, big, "a.pdf")
        val first = sharedFiles().single()
        TextExport.prepareShare(context, big, "b.pdf")
        assertFalse(first.exists())
        assertEquals("b.txt", sharedFiles().single().name)
        PdfJobs.get(context).wipeShared()
        assertTrue(sharedFiles().isEmpty())
    }

    // --- save ---

    private fun docxText(bytes: ByteArray): String {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.name == "word/document.xml") {
                    val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                        .newDocumentBuilder().parse(ByteArrayInputStream(zip.readBytes()))
                    return doc.documentElement.textContent
                }
            }
        }
        error("no document.xml")
    }

    @Test
    fun saveDocxWritesAReadableDocumentToTheChosenUri() = runBlocking {
        val sink = ByteArrayOutputStream()
        val dest = CoreTestSupport.saveDestination(context, sink, "Report.docx")
        val result = TextExport.saveDocx(context, listOf("Hello", "World & co"), dest)
        assertTrue(result.isSuccess)
        assertEquals("HelloWorld & co", docxText(sink.toByteArray()))
    }

    @Test
    fun saveDocxDeletesThePartlyWrittenDocumentOnFailure() = runBlocking {
        val target = tmp.newFile("partial.docx")
        val dest = Uri.fromFile(target)
        val failing: (Context, Uri) -> OutputStream? = { _, uri ->
            val real = File(uri.path!!).outputStream()
            object : OutputStream() {
                var n = 0
                override fun write(b: Int) {
                    if (++n > 100) throw IOException("disk full")
                    real.write(b)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    for (i in off until off + len) write(b[i].toInt())
                }

                override fun close() = real.close()
            }
        }
        val result = TextExport.saveDocx(context, listOf("x".repeat(10_000)), dest, failing)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IOException)
        assertFalse(target.exists())
    }

    @Test
    fun saveDocxKeepsAnExistingDocumentItCouldNotOpen() = runBlocking {
        val existing = tmp.newFile("existing.docx").apply { writeText("keep me") }
        val result = TextExport.saveDocx(context, listOf("x"), Uri.fromFile(existing)) { _, _ -> null }
        assertTrue(result.isFailure)
        assertEquals("keep me", existing.readText())
        val empty = tmp.newFile("empty.docx")
        assertTrue(TextExport.saveDocx(context, listOf("x"), Uri.fromFile(empty)) { _, _ -> null }.isFailure)
        assertFalse(empty.exists())
    }

    // --- names ---

    @Test
    fun namesReplaceThePdfExtension() {
        assertEquals("Report.docx", TextExport.docxName("Report.pdf"))
        assertEquals("Report.txt", TextExport.txtName("Report.pdf"))
        assertEquals("Report.docx", TextExport.docxName("Report.PDF"))
        assertEquals("Report.docx", TextExport.docxName("Report"))
        assertEquals("scan.2024.docx", TextExport.docxName("scan.2024.pdf"))
        assertEquals("notes.txt.docx", TextExport.docxName("notes.txt"))
        assertEquals("Report.docx", TextExport.docxName("  Report .pdf "))
    }

    @Test
    fun oddNamesFallBackOrAreCleaned() {
        assertEquals("document.docx", TextExport.docxName(""))
        assertEquals("document.docx", TextExport.docxName(".pdf"))
        assertEquals("document.txt", TextExport.txtName("..."))
        assertEquals("document.docx", TextExport.docxName("‮\u0000\n"))
        assertEquals("a_b_c_d.docx", TextExport.docxName("a/b\\c:d.pdf"))
        assertEquals("_.._etc_passwd.txt", TextExport.txtName("/../etc/passwd"))
        assertEquals("Rechnung März 😀.docx", TextExport.docxName("Rechnung  März 😀.pdf"))
        assertEquals("RechnungMärz.docx", TextExport.docxName("Rechnung\tMärz.pdf")) // controls are removed, not spaced
    }

    @Test
    fun veryLongNamesAreCappedAndKeepTheirExtension() {
        val long = "名".repeat(500) + ".pdf"
        val docx = TextExport.docxName(long)
        assertTrue(docx.endsWith(".docx"))
        assertTrue(docx.codePointCount(0, docx.length) <= 120)
        val txt = TextExport.txtName(long)
        val file = TextExport.shareFileName(txt)
        assertTrue(file.endsWith(".txt"))
        assertTrue(file.toByteArray(Charsets.UTF_8).size <= 200)
        assertEquals("short.txt", TextExport.shareFileName("short.txt"))
    }
}
