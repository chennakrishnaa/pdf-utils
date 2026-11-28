package app.venkat.offkit

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.PdfError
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

    /** One US Letter page with [lines] in 28 pt Helvetica, then [extra] content operators. */
    private fun textPdf(name: String = "text.pdf", lines: List<String> = this.lines, size: Int = 28, extra: String = ""): File {
        val content = buildString {
            append("BT /F1 $size Tf 72 720 Td ${size + size / 4} TL\n")
            lines.forEach { append("($it) Tj T*\n") }
            append("ET\n")
            append(extra)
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
        return File(dir, name).apply { writeBytes(out.toByteArray()) }
    }

    @Test
    fun tesseractInTheEngineProcessFindsTheWords() {
        val engine = (context.applicationContext as PdfUtilApp).engine as PdfPageRenderer
        val pdf = textPdf()
        val out = File(dir, "ocr.txt")
        val r = engine.ocrPage(pdf, 0, out, null, JobControl.None)
        assertTrue("got $r", r is PdfOcrText.Ok)
        val (text, full) = OcrLimits.readTexts(out, (r as PdfOcrText.Ok).units, r.fullUnits)!!
        assertEquals(full, text) // clean print: nothing left out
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

    /** PA3: the Enhanced engine (PP-OCRv5 on ONNX Runtime) in the `:engine` process. */
    @Test
    fun enhancedEngineInTheEngineProcessFindsTheWords() {
        val engine = (context.applicationContext as PdfUtilApp).engine as PdfPageRenderer
        val pdf = textPdf("enhanced.pdf")
        val out = File(dir, "ocr-enhanced.txt")
        val r = engine.ocrPage(pdf, 0, out, null, JobControl.None, app.venkat.offkit.engine.OcrEngineKind.PADDLE)
        assertTrue("got $r", r is PdfOcrText.Ok)
        val (text, _) = OcrLimits.readTexts(out, (r as PdfOcrText.Ok).units, r.fullUnits)!!
        val words = words(text)
        for (w in listOf("quick", "brown", "fox", "jumps", "lazy", "dog", "offline", "recognition")) {
            assertTrue("'$w' not in: $text", w in words)
        }
        // Three tightly set lines: one paragraph.
        assertFalse("no blank line expected in: $text", text.trim().contains("\n\n"))
        // The sessions are kept: a second page works too, and Standard still works afterwards.
        assertTrue(engine.ocrPage(pdf, 0, File(dir, "ocr-enhanced2.txt"), null, JobControl.None, app.venkat.offkit.engine.OcrEngineKind.PADDLE) is PdfOcrText.Ok)
        assertTrue(engine.ocrPage(pdf, 0, File(dir, "ocr-standard.txt"), null, JobControl.None) is PdfOcrText.Ok)
    }

    private fun words(text: String): List<String> =
        text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

    /** OCR-9: a recognition cancelled mid-way leaves the engine able to recognise the next page. */
    @Test
    fun aCancelledRecognitionDoesNotSpoilTheNext() {
        val engine = (context.applicationContext as PdfUtilApp).engine as PdfPageRenderer
        // A dense page (60 lines of 10 pt) takes Tesseract seconds: cancel it after 300 ms.
        val dense = textPdf("dense.pdf", List(60) { "Line $it of a long page of small printed words to recognise" }, size = 10)
        val start = System.nanoTime()
        val cancel = object : JobControl {
            override fun progress(done: Int, total: Int) = Unit
            override fun isCancelled() = System.nanoTime() - start > 300_000_000L
        }
        val first = File(dir, "cancelled.txt")
        val r1 = engine.ocrPage(dense, 0, first, null, cancel)
        assertEquals(PdfOcrText.Err(PdfError.Cancelled), r1)
        assertFalse(first.exists())
        val second = File(dir, "after.txt")
        val r2 = engine.ocrPage(textPdf(), 0, second, null, JobControl.None)
        assertTrue("got $r2", r2 is PdfOcrText.Ok)
        val (text, _) = OcrLimits.readTexts(second, (r2 as PdfOcrText.Ok).units, r2.fullUnits)!!
        assertTrue(text, words(text).containsAll(listOf("quick", "brown", "fox", "lazy", "dog")))
    }

    /** A pen scribble under printed text: the filtered text holds only printed words; the full text has them all. */
    @Test
    fun aScribbleIsLeftOutOfTheFilteredText() {
        val engine = (context.applicationContext as PdfUtilApp).engine as PdfPageRenderer
        // A tangled thick stroke, like a signature, below the three printed lines.
        val scribble = buildString {
            append("q 3 w 1 J 1 j 90 520 m\n")
            var x = 90
            repeat(14) { i ->
                val y = if (i % 2 == 0) 470 else 560
                append("${x + 10} $y ${x + 25} ${1030 - y} ${x + 30} ${500 + (i * 7) % 40} c\n")
                x += 28
            }
            append("S 120 505 m 460 530 l 140 545 l 430 490 l S Q\n")
        }
        val pdf = textPdf("scribble.pdf", extra = scribble)
        val out = File(dir, "scribble.txt")
        val r = engine.ocrPage(pdf, 0, out, null, JobControl.None)
        assertTrue("got $r", r is PdfOcrText.Ok)
        val (text, full) = OcrLimits.readTexts(out, (r as PdfOcrText.Ok).units, r.fullUnits)!!
        val printed = lines.flatMap { words(it) }.toSet()
        val kept = words(text)
        assertTrue("filtered: $text", kept.containsAll(printed))
        assertTrue("left in: ${kept - printed} of: $text\nfull: $full", printed.containsAll(kept))
        assertTrue(text.length <= full.length)
        assertTrue("full: $full", words(full).containsAll(kept))
    }
}
