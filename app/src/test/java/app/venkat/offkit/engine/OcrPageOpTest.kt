package app.venkat.offkit.engine

import app.venkat.offkit.engine.HostilePdf.Companion.latin1
import app.venkat.offkit.engine.ocr.OcrLine
import app.venkat.offkit.engine.ocr.OcrRecognizer
import app.venkat.offkit.engine.ocr.OcrWord
import app.venkat.offkit.engine.ops.OcrPageOp
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** MuPdfEngine.ocrPage (OcrPageOp) with the real host MuPDF render and a fake recogniser. */
class OcrPageOpTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun setUp() = ScanMemo.clear()

    @After
    fun tearDown() = ScanMemo.clear()

    /** Records what it was given and answers [lines] ([answer]: one confident word per line). */
    private class Fake(answer: String = "Hello world\n") : OcrRecognizer {
        var lines: List<OcrLine> = linesOf(answer)
        var answer: String = answer
            set(v) { field = v; lines = linesOf(v) }
        var gray: ByteArray? = null
        var width = 0
        var height = 0
        var dpi = 0
        var calls = 0
        var onRecognize: (JobControl) -> Unit = {}
        override fun recognize(gray: ByteArray, width: Int, height: Int, dpi: Int, job: JobControl): List<OcrLine> {
            calls++
            this.gray = gray; this.width = width; this.height = height; this.dpi = dpi
            onRecognize(job)
            return lines
        }

        companion object {
            /** Each '\n'-separated line of [text] as one word of confidence 95 (blank lines skipped). */
            fun linesOf(text: String) = text.split('\n').filter { it.isNotBlank() }.map { OcrLine(listOf(OcrWord(it, 95f))) }
        }
    }

    private fun texts(out: File, r: PdfOcrText): Pair<String, String> {
        r as PdfOcrText.Ok
        return OcrLimits.readTexts(out, r.units, r.fullUnits)!!
    }

    private fun pdf(name: String, content: String = "BT /F1 40 Tf 20 100 Td (Hello world) Tj ET", w: Int = 200, h: Int = 300): File {
        val p = HostilePdf()
        p.add(1, "<</Type/Catalog/Pages 2 0 R>>")
        p.add(2, "<</Type/Pages/Kids[3 0 R]/Count 1>>")
        p.add(3, "<</Type/Page/Parent 2 0 R/MediaBox[0 0 $w $h]/Resources<</Font<</F1 5 0 R>>>>/Contents 4 0 R>>")
        p.stream(4, "", content.latin1())
        p.add(5, "<</Type/Font/Subtype/Type1/BaseFont/Helvetica/Encoding/WinAnsiEncoding>>")
        return File(tmp.root, name).apply { writeBytes(p.bytes()) }
    }

    private fun out() = File(tmp.root, "ocr-${System.nanoTime()}.txt").apply { writeText("stale") }

    private fun assertErr(r: PdfOcrText, out: File, check: (PdfError) -> Boolean) {
        assertTrue("got $r", r is PdfOcrText.Err && check(r.error))
        assertFalse(out.exists())
    }

    @Test
    fun recogniserGetsTheGrayRenderAndOutHoldsTheText() {
        val fake = Fake()
        val engine = MuPdfEngine(ocr = { fake })
        val out = out()
        val r = engine.ocrPage(pdf("a.pdf"), 0, out, null)
        assertEquals(PdfOcrText.Ok(11, 11, false), r)
        assertEquals("Hello worldHello world", out.readText())
        assertEquals("Hello world" to "Hello world", texts(out, r))
        // 200 x 300 pt at 300 dpi.
        assertEquals(834, fake.width)
        assertEquals(1250, fake.height)
        assertEquals(300, fake.dpi)
        val g = fake.gray!!
        assertEquals(834 * 1250, g.size)
        val dark = g.count { (it.toInt() and 0xFF) < 128 }
        assertTrue("dark pixels $dark", dark > 1000)
        assertEquals(0xFF, g[0].toInt() and 0xFF) // white background
        // A blank page: white only, no text.
        fake.answer = "  \n\n"
        val blank = out()
        assertEquals(PdfOcrText.Ok(0, 0, false), engine.ocrPage(pdf("blank.pdf", content = ""), 0, blank, null))
        assertTrue(fake.gray!!.all { it == 0xFF.toByte() })
        assertEquals(0L, blank.length())
    }

    @Test
    fun largePagesAreScaledUnderThePixelCap() {
        val fake = Fake()
        val engine = MuPdfEngine(ocr = { fake })
        assertTrue(engine.ocrPage(pdf("big.pdf", w = 5000, h = 5000), 0, out(), null) is PdfOcrText.Ok)
        assertTrue(fake.width.toLong() * fake.height <= OcrLimits.MAX_PIXELS)
        assertTrue(fake.width > 3000)
        assertTrue(fake.dpi < 300)
        val s = OcrPageOp.scaleFor(PageDims(1f, 2_880_000f))
        assertTrue(RenderLimits.scaledHeight(PageDims(1f, 2_880_000f), s) <= OcrLimits.MAX_SIDE)
    }

    @Test
    fun truncationAtTheCapNeverSplitsAPair() {
        val fake = Fake("ab😀cd")
        val engine = MuPdfEngine(ocr = { fake })
        val out = out()
        val r = OcrPageOp(fake, maxUnits = 3).run(pdf("t.pdf"), 0, out, JobControl.None)
        assertEquals(PdfOcrText.Ok(2, 2, true), r)
        assertEquals("abab", out.readText())
        fake.answer = "x".repeat(OcrLimits.MAX_UNITS + 5)
        val big = out()
        val r2 = engine.ocrPage(pdf("t2.pdf"), 0, big, null)
        assertEquals(PdfOcrText.Ok(OcrLimits.MAX_UNITS, OcrLimits.MAX_UNITS, true), r2)
        assertEquals(2L * OcrLimits.MAX_UNITS, big.length())
        assertEquals("x".repeat(OcrLimits.MAX_UNITS), texts(big, r2).second)
    }

    @Test
    fun illegalXmlCharactersAreStrippedAndLineEndsNormalised() {
        val fake = Fake("a\u0000b\u0001c\r\nd\re￾f﻿g\uD800h\ti\u000Cj")
        val out = out()
        val r = MuPdfEngine(ocr = { fake }).ocrPage(pdf("x.pdf"), 0, out, null)
        val expected = "abc\nd\nefg" + "h\tij"
        assertEquals(PdfOcrText.Ok(expected.length, expected.length, false), r)
        assertEquals(expected + expected, String(out.readBytes(), Charsets.UTF_8))
        assertEquals(expected to expected, texts(out, r))
    }

    private fun w(text: String, conf: Float) = OcrWord(text, conf)

    @Test
    fun lowConfidenceWordsAreLeftOutOfTheFilteredTextOnly() {
        val fake = Fake()
        fake.lines = listOf(
            OcrLine(listOf(w("Certificate", 95f), w("of", 94f), w("Merit", 96f))),
            OcrLine(listOf(w("xxv", 3f), w("wvw", 0f), w("xxv", 30f))), // a pen stroke
            OcrLine(listOf(w("scribble", 12f), w("Signed", 92f), w("here", 90f)), newParagraph = true),
            OcrLine(listOf(w("=", 45f))),
        )
        val out = out()
        val r = MuPdfEngine(ocr = { fake }).ocrPage(pdf("w.pdf"), 0, out, null)
        val full = "Certificate of Merit\nxxv wvw xxv\n\nscribble Signed here\n="
        val filtered = "Certificate of Merit\n\nSigned here"
        assertEquals(PdfOcrText.Ok(filtered.length, full.length, false), r)
        assertEquals(filtered to full, texts(out, r))
    }

    @Test
    fun eachTextIsCappedOnItsOwnAndCleaned() {
        val fake = Fake()
        // Full: "abc\u0000 zz\uD800zz" -> "abc zzzz" (8 units); filtered: "abc" (3).
        fake.lines = listOf(OcrLine(listOf(w("abc\u0000", 95f), w("zz\uD800zz", 5f))))
        val capped = out()
        val r = OcrPageOp(fake, maxUnits = 5).run(pdf("c.pdf"), 0, capped, JobControl.None)
        assertEquals(PdfOcrText.Ok(3, 5, true), r) // only the full text was cut
        assertEquals("abc" to "abc z", texts(capped, r))
        val roomy = out()
        val r2 = OcrPageOp(fake, maxUnits = 8).run(pdf("c.pdf"), 0, roomy, JobControl.None)
        assertEquals(PdfOcrText.Ok(3, 8, false), r2)
        assertEquals("abc" to "abc zzzz", texts(roomy, r2))
        // Filtered cut too.
        val tight = out()
        val r3 = OcrPageOp(fake, maxUnits = 2).run(pdf("c.pdf"), 0, tight, JobControl.None)
        assertEquals(PdfOcrText.Ok(2, 2, true), r3)
        assertEquals("ab" to "ab", texts(tight, r3))
        // Everything low: filtered empty, full not.
        fake.lines = listOf(OcrLine(listOf(w("qj", 10f), w("k", 2f))))
        val low = out()
        val r4 = MuPdfEngine(ocr = { fake }).ocrPage(pdf("l.pdf"), 0, low, null)
        assertEquals(PdfOcrText.Ok(0, 4, false), r4)
        assertEquals("" to "qj k", texts(low, r4))
    }

    @Test
    fun encryptedWithAndWithoutPassword() {
        val src = pdf("plain.pdf")
        val enc = File(tmp.root, "enc.pdf")
        val doc = Document.openDocument(src.absolutePath) as PDFDocument
        try {
            doc.save(enc.absolutePath, "encrypt=aes-256,user-password=user1,owner-password=owner1")
        } finally {
            doc.destroy()
        }
        val fake = Fake()
        val engine = MuPdfEngine(ocr = { fake })
        out().let { assertErr(engine.ocrPage(enc, 0, it, null), it) { e -> e == PdfError.Encrypted } }
        out().let { assertErr(engine.ocrPage(enc, 0, it, "nope"), it) { e -> e == PdfError.WrongPassword } }
        assertEquals(0, fake.calls)
        val ok = out()
        assertEquals(PdfOcrText.Ok(11, 11, false), engine.ocrPage(enc, 0, ok, "user1"))
        assertTrue(fake.gray!!.count { (it.toInt() and 0xFF) < 128 } > 1000)
    }

    @Test
    fun pageOutOfRangeCancelledAndNoRecogniser() {
        val fake = Fake()
        val engine = MuPdfEngine(ocr = { fake })
        val f = pdf("p.pdf")
        out().let { assertErr(engine.ocrPage(f, 1, it, null), it) { e -> e is PdfError.Io && e.cause is IllegalArgumentException } }
        out().let { assertErr(engine.ocrPage(f, -1, it, null), it) { e -> e is PdfError.Io && e.cause is IllegalArgumentException } }
        val cancelled = object : JobControl {
            override fun progress(done: Int, total: Int) = Unit
            override fun isCancelled() = true
        }
        out().let { assertErr(engine.ocrPage(f, 0, it, null, cancelled), it) { e -> e == PdfError.Cancelled } }
        assertEquals(0, fake.calls)
        // Cancelled while recognising: the text is dropped.
        val flag = AtomicBoolean(false)
        fake.onRecognize = { flag.set(true) }
        val during = object : JobControl {
            override fun progress(done: Int, total: Int) = Unit
            override fun isCancelled() = flag.get()
        }
        out().let { assertErr(engine.ocrPage(f, 0, it, null, during), it) { e -> e == PdfError.Cancelled } }
        // A recogniser that throws is Io.
        val throwing = MuPdfEngine(ocr = { object : OcrRecognizer {
            override fun recognize(gray: ByteArray, width: Int, height: Int, dpi: Int, job: JobControl): List<OcrLine> =
                throw java.io.IOException("init failed")
        } })
        out().let { assertErr(throwing.ocrPage(f, 0, it, null), it) { e -> e is PdfError.Io } }
        // No recogniser at all.
        for (e in listOf(MuPdfEngine(), MuPdfEngine(ocr = { null }))) {
            out().let { assertErr(e.ocrPage(f, 0, it, null), it) { err -> err is PdfError.Io && err.cause is UnsupportedOperationException } }
        }
    }

    @Test
    fun corruptFileIsRefusedLikeARender() {
        val bad = File(tmp.root, "bad.pdf").apply { writeText("not a pdf") }
        val fake = Fake()
        val out = out()
        val r = MuPdfEngine(ocr = { fake }).ocrPage(bad, 0, out, null)
        val render = MuPdfEngine().renderPage(bad, RenderRequest(0, 1f, 0, 0, 10, 10), File(tmp.root, "r.rgba"))
        assertErr(r, out) { e -> e == (render as PdfRender.Err).error }
        assertEquals(0, fake.calls)
    }

    @Test
    fun recogniserAndTextRuleArePickedByEngineKind() {
        // One line: two words at 70 (Tesseract keeps them: >= 40), and Paddle drops the line (< 80).
        val line = listOf(OcrLine(listOf(OcrWord("faded", 70f), OcrWord("words", 70f))))
        val tesseract = Fake().apply { lines = line }
        val paddle = Fake().apply { lines = line }
        val asked = ArrayList<OcrEngineKind>()
        val engine = MuPdfEngine(ocr = { kind ->
            asked += kind
            if (kind == OcrEngineKind.TESSERACT) tesseract else paddle
        })
        val f = pdf("k.pdf")
        val t = out().let { o -> o to engine.ocrPage(f, 0, o, null) }
        assertEquals("faded words" to "faded words", texts(t.first, t.second))
        val p = out().let { o -> o to engine.ocrPage(f, 0, o, null, JobControl.None, OcrEngineKind.PADDLE) }
        assertEquals("" to "faded words", texts(p.first, p.second))
        engine.ocrPage(f, 0, out(), null, JobControl.None, OcrEngineKind.PADDLE)
        assertEquals(1, tesseract.calls)
        assertEquals(2, paddle.calls)
        assertEquals("each provider asked once", listOf(OcrEngineKind.TESSERACT, OcrEngineKind.PADDLE), asked)
    }

    @Test
    fun aRecogniserThatThrowsAndAThrowingProviderAreIoAndTheEngineCarriesOn() {
        val f = pdf("s.pdf")
        val fake = Fake()
        var throwOnce = true
        val engine = MuPdfEngine(ocr = { kind ->
            when (kind) {
                OcrEngineKind.TESSERACT -> fake
                // As the Enhanced recogniser does when its models cannot be used.
                OcrEngineKind.PADDLE -> object : app.venkat.offkit.engine.ocr.OcrRecognizer {
                    override fun recognize(gray: ByteArray, width: Int, height: Int, dpi: Int, job: JobControl) =
                        throw UnsupportedOperationException("no model")
                }
            }
        })
        out().let { o -> assertErr(engine.ocrPage(f, 0, o, null, JobControl.None, OcrEngineKind.PADDLE), o) { e -> e is PdfError.Io && e.cause is UnsupportedOperationException } }
        out().let { o -> assertTrue(engine.ocrPage(f, 0, o, null) is PdfOcrText.Ok) }
        // A provider that throws is an Err, and is asked again next time.
        val flaky = MuPdfEngine(ocr = { if (throwOnce) { throwOnce = false; throw IllegalStateException("cannot load") } else fake })
        out().let { o -> assertErr(flaky.ocrPage(f, 0, o, null), o) { e -> e is PdfError.Io } }
        out().let { o -> assertTrue(flaky.ocrPage(f, 0, o, null) is PdfOcrText.Ok) }
    }
}
