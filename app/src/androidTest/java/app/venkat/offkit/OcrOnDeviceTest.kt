package app.venkat.offkit

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.PdfOcrText
import app.venkat.offkit.engine.PdfPageRenderer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Real Tesseract in the real `:engine` process (through the app's RemoteEngine) on a page of
 * clear printed English text. The PDF is written by hand here: the test process is the UI
 * process, where neither MuPDF nor Tesseract may load.
 */
@RunWith(AndroidJUnit4::class)
class OcrOnDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = File(context.cacheDir, "jobs/reader-ocr-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private val lines = listOf("The quick brown fox", "jumps over the lazy dog", "Offline text recognition")

    /** One US Letter page with [lines] in 28 pt Helvetica. */
    private fun textPdf(): File {
        val content = buildString {
            append("BT /F1 28 Tf 72 680 Td 36 TL\n")
            lines.forEach { append("($it) Tj T*\n") }
            append("ET\n")
        }.toByteArray(Charsets.ISO_8859_1)
        val objs = listOf(
            "<</Type/Catalog/Pages 2 0 R>>".toByteArray(),
            "<</Type/Pages/Kids[3 0 R]/Count 1>>".toByteArray(),
            "<</Type/Page/Parent 2 0 R/MediaBox[0 0 612 792]/Resources<</Font<</F1 5 0 R>>>>/Contents 4 0 R>>".toByteArray(),
            "<</Length ${content.size}>>\nstream\n".toByteArray() + content + "\nendstream".toByteArray(),
            "<</Type/Font/Subtype/Type1/BaseFont/Helvetica/Encoding/WinAnsiEncoding>>".toByteArray(),
        )
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.7\n".toByteArray())
        val offsets = ArrayList<Int>()
        objs.forEachIndexed { i, b ->
            offsets += out.size()
            out.write("${i + 1} 0 obj\n".toByteArray()); out.write(b); out.write("\nendobj\n".toByteArray())
        }
        val xref = out.size()
        val sb = StringBuilder("xref\n0 ${objs.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { sb.append(String.format("%010d 00000 n \n", it)) }
        sb.append("trailer\n<</Size ${objs.size + 1}/Root 1 0 R>>\nstartxref\n$xref\n%%EOF\n")
        out.write(sb.toString().toByteArray())
        return File(dir, "text.pdf").apply { writeBytes(out.toByteArray()) }
    }

    @Test
    fun tesseractInTheEngineProcessFindsTheWords() {
        val engine = (context.applicationContext as PdfUtilApp).engine as PdfPageRenderer
        val pdf = textPdf()
        val out = File(dir, "ocr.txt")
        val r = engine.ocrPage(pdf, 0, out, null, JobControl.None)
        assertTrue("got $r", r is PdfOcrText.Ok)
        val text = OcrLimits.readText(out)!!
        assertEquals((r as PdfOcrText.Ok).units, text.length)
        assertFalse(r.truncated)
        val words = text.lowercase()
        for (w in listOf("quick", "brown", "fox", "jumps", "lazy", "dog", "offline", "recognition")) {
            assertTrue("'$w' not in: $text", words.contains(w))
        }
        // The model is installed once and reused: a second page works too.
        val again = File(dir, "ocr2.txt")
        assertTrue(engine.ocrPage(pdf, 0, again, null, JobControl.None) is PdfOcrText.Ok)
        // Out of range is refused by the engine.
        val bad = File(dir, "ocr3.txt")
        assertTrue(engine.ocrPage(pdf, 1, bad, null, JobControl.None) is PdfOcrText.Err)
        assertFalse(bad.exists())
    }
}
