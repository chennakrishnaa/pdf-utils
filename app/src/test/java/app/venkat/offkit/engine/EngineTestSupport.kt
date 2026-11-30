package app.venkat.offkit.engine

import app.venkat.offkit.engine.HostilePdf.Companion.latin1
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFObject
import org.junit.Assert.assertTrue
import org.junit.rules.ExternalResource
import java.io.File
import java.nio.file.Files

/** Runs [block] and asserts it took under two seconds. */
internal inline fun <T> fast(what: String, block: () -> T): T {
    val t0 = System.nanoTime()
    val r = block()
    val ms = (System.nanoTime() - t0) / 1_000_000
    assertTrue("$what took $ms ms", ms < 2000)
    return r
}

/** Runs [block] on the first image XObject of [file]. */
internal fun <T> withImage(file: File, block: (PDFObject) -> T): T {
    val doc = Document.openDocument(file.absolutePath) as PDFDocument
    try {
        for (num in 1 until doc.countObjects()) {
            val obj = doc.newIndirect(num, 0)
            try {
                if (obj.isStream && obj.get("Subtype").let { it.isName && it.asName() == "Image" }) return block(obj)
            } finally {
                obj.destroy()
            }
        }
        error("no image in ${file.name}")
    } finally {
        doc.destroy()
    }
}

/** Objects 1-4 of [pdf]: catalog, page tree and one 200x200 page with content `BT ET`. */
internal fun basicPage(pdf: HostilePdf) {
    pdf.add(1, "<</Type/Catalog/Pages 2 0 R>>")
    pdf.add(2, "<</Type/Pages/Kids[3 0 R]/Count 1>>")
    pdf.add(3, "<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]/Contents 4 0 R>>")
    pdf.stream(4, "", "BT ET".latin1())
}

/** Asserts [block] throws [PdfInputException] with [PdfError.OutOfMemory]. */
internal fun assertTooLarge(what: String = "", block: () -> Unit) {
    val e = runCatching(block).exceptionOrNull()
    assertTrue("$what: expected OutOfMemory, got $e", e is PdfInputException && e.error == PdfError.OutOfMemory)
}

/** A temporary directory shared by one test class (use as a `@ClassRule`), deleted after the class. */
class ClassScratch(private val prefix: String) : ExternalResource() {
    lateinit var dir: File
        private set

    override fun before() {
        dir = Files.createTempDirectory(prefix).toFile()
    }

    override fun after() {
        dir.deleteRecursively()
    }

    /** Writes [bytes] to [name] in [dir]. */
    fun write(name: String, bytes: ByteArray) = File(dir, name).also { it.writeBytes(bytes) }

    /** [name] in [dir], deleted if it exists. */
    fun out(name: String) = File(dir, name).also { it.delete() }
}
