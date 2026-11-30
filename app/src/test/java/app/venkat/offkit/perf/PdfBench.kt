package app.venkat.offkit.perf

import app.venkat.offkit.engine.HostilePdf
import app.venkat.offkit.engine.HostilePdf.Companion.latin1
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.MuPdfEngine
import app.venkat.offkit.engine.ObjStmScan
import app.venkat.offkit.engine.ObjectGraph
import app.venkat.offkit.engine.PageTextFormat
import app.venkat.offkit.engine.PageTextParse
import app.venkat.offkit.engine.PdfInputs
import app.venkat.offkit.engine.PdfPageText
import app.venkat.offkit.engine.ScanMemo
import app.venkat.offkit.engine.ops.RenderImageGate
import app.venkat.offkit.feature.reader.SearchMath
import org.junit.AfterClass
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * Engine-side work around MuPDF (host build of the same MuPDF Java library): the raw-file
 * object-stream pre-scan (pure Kotlin over file bytes), the object-graph and image pre-checks
 * (Kotlin walks made of many small JNI calls), the open itself, and the reader's per-page text
 * request split into its parts.
 *
 * Inputs, generated once: a 500-page text PDF (dense text, Helvetica, 50 lines a page) whose page
 * and resource dictionaries live in object streams (100 objects each), as modern writers save;
 * and a 64 MiB PDF of 32 incompressible 2 MiB image streams (a scanned or photo PDF).
 */
class PdfBench {
    companion object {
        private val dir: File by lazy { Files.createTempDirectory("offkit-pdfbench").toFile() }

        val book: File by lazy { File(dir, "book500.pdf").apply { writeBytes(book(500)) } }

        val photos: File by lazy { File(dir, "photos64.pdf").apply { writeBytes(photos(32, 2 shl 20)) } }

        private val words = "the quick brown fox jumps over a lazy dog while searching offline documents for words".split(" ")

        fun book(pages: Int): ByteArray {
            val p = HostilePdf()
            p.add(1, "<</Type/Catalog/Pages 2 0 R>>")
            p.add(2, "<</Type/Pages/Kids[${(0 until pages).joinToString(" ") { "${10 + 3 * it} 0 R" }}]/Count $pages>>")
            p.add(5, "<</Type/Font/Subtype/Type1/BaseFont/Helvetica/Encoding/WinAnsiEncoding>>")
            val inStm = ArrayList<Pair<Int, ByteArray>>()
            for (i in 0 until pages) {
                val content = StringBuilder("BT /F1 9 Tf 40 800 Td 11 TL ")
                for (line in 0 until 50) {
                    val text = (0 until 15).joinToString(" ") { words[(i * 7 + line * 3 + it) % words.size] }
                    content.append("($text page ${i + 1}) ' ")
                }
                content.append("ET")
                inStm += (10 + 3 * i) to "<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Resources ${12 + 3 * i} 0 R/Contents ${11 + 3 * i} 0 R>>".latin1()
                inStm += (12 + 3 * i) to "<</Font<</F1 5 0 R>>/ProcSet[/PDF/Text]>>".latin1()
                p.stream(11 + 3 * i, "", content.toString().latin1())
            }
            var stm = 10 + 3 * pages + 10
            for (chunk in inStm.chunked(100)) p.objStm(stm++, chunk)
            return p.bytes()
        }

        fun photos(n: Int, size: Int): ByteArray {
            val rnd = Random(5)
            val p = HostilePdf()
            p.add(1, "<</Type/Catalog/Pages 2 0 R>>")
            p.add(2, "<</Type/Pages/Kids[${(0 until n).joinToString(" ") { "${10 + 2 * it} 0 R" }}]/Count $n>>")
            for (i in 0 until n) {
                p.add(10 + 2 * i, "<</Type/Page/Parent 2 0 R/MediaBox[0 0 595 842]/Contents 3 0 R/Resources<</XObject<</Im0 ${11 + 2 * i} 0 R>>>>>>")
                p.stream(11 + 2 * i, "/Type/XObject/Subtype/Image/Width 1600/Height 1200/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode", rnd.nextBytes(size), flate = false)
            }
            p.stream(3, "", "q 595 0 0 842 0 0 cm /Im0 Do Q".latin1())
            return p.bytes()
        }

        @JvmStatic
        @AfterClass
        fun cleanup() {
            if (Bench.enabled) dir.deleteRecursively()
        }
    }

    @Before
    fun gate() = Bench.gate()

    private fun mb(f: File) = "%.1f MB".format(f.length() / 1e6)

    @Test
    fun objStmScan() {
        val r1 = Bench.run("pdf.ObjStmScan.check", "500-page text PDF, ${mb(book)}, 10 obj streams") { ObjStmScan.check(book) }
        Bench.note("ObjStmScan book: %.0f MB/s".format(book.length() / (r1.medianNs / 1e9) / 1e6))
        val r2 = Bench.run("pdf.ObjStmScan.check", "photo PDF, ${mb(photos)}, 32 raw images") { ObjStmScan.check(photos) }
        Bench.note("ObjStmScan photos: %.0f MB/s".format(photos.length() / (r2.medianNs / 1e9) / 1e6))
    }

    @Test
    fun openAndGraphChecks() {
        Bench.run("pdf.PdfInputs.open(scan+MuPDF open+countPages)", "500-page text PDF, ${mb(book)}") {
            PdfInputs.open(book).also { it.destroy() }
        }
        val memo = ScanMemo.keyOf(book)!!
        PdfInputs.openForReader(book, null, memo).destroy() // records the passed scan
        Bench.run("pdf.PdfInputs.openForReader(memo hit)", "500-page text PDF, ${mb(book)}") {
            PdfInputs.openForReader(book, null, ScanMemo.keyOf(book)).also { it.destroy() }
        }
        Bench.run("pdf.ScanMemo.keyOf", "${mb(book)} (CRC of head+tail 64 KiB)") { ScanMemo.keyOf(book) }
        val doc = PdfInputs.open(book)
        try {
            Bench.run("pdf.ObjectGraph.checkObjects (Compress)", "500-page text PDF, ${doc.countObjects()} objects") {
                ObjectGraph.Budget().also { ObjectGraph.checkObjects(doc, it) }.spent
            }
            Bench.run("pdf.ObjectGraph.checkPages (Merge)", "500-page text PDF") {
                ObjectGraph.Budget().also { ObjectGraph.checkPages(doc, it) }.spent
            }
            Bench.run("pdf.ObjectGraph.checkAnnots", "500-page text PDF") {
                ObjectGraph.Budget().also { ObjectGraph.checkAnnots(doc, it) }.spent
            }
            Bench.run("pdf.RenderImageGate.checkPage", "text page (1 font, 1 content stream)") { RenderImageGate.checkPage(doc, 7); doc }
        } finally {
            doc.destroy()
        }
        val pdoc = PdfInputs.open(photos)
        try {
            Bench.run("pdf.RenderImageGate.checkPage", "photo page (1 DCT image, 2 MiB raw read)") {
                try { RenderImageGate.checkPage(pdoc, 3) } catch (e: Exception) { e }
            }
        } finally {
            pdoc.destroy()
        }
    }

    @Test
    fun contentNameScan() {
        // A 4 MiB content stream of typical operators with name operands.
        val sb = StringBuilder()
        var i = 0
        while (sb.length < 4 shl 20) {
            sb.append("q 1 0 0 1 ${i % 500} ${i % 700} cm /Im${i % 300} Do Q /F${i % 4} 9 Tf (text run $i) Tj\n")
            i++
        }
        val data = sb.toString().latin1()
        Bench.run("pdf.RenderImageGate.forEachName", "${data.size / 1024} KiB content, ~${i * 2} names") {
            var n = 0
            RenderImageGate.forEachName(data) { n++; true }
            n
        }
    }

    /**
     * The reader's search scan of the 500-page PDF, per page: the engine request (open with the
     * memo, image gate, MuPDF text extraction through the JNI walker, file write), the UI's file
     * parse, and the search itself. Timed over all pages (one sample = one page).
     */
    @Test
    fun searchScanPerPage() {
        val engine = MuPdfEngine()
        val query = SearchMath.parse("lazy dog")!!
        val tmp = Files.createTempDirectory("offkit-scan").toFile()
        try {
            repeat(5) { engine.pageText(book, it, File(tmp, "w$it.bin"), JobControl.None) }
            val pages = 200
            val eng = DoubleArray(pages); val parse = DoubleArray(pages); val find = DoubleArray(pages)
            var units = 0L
            for (i in 0 until pages) {
                val out = File(tmp, "t$i.bin")
                val t0 = System.nanoTime()
                val r = engine.pageText(book, i, out, JobControl.None)
                val t1 = System.nanoTime()
                assertTrue("$r", r is PdfPageText.Ok)
                val text = (PageTextFormat.read(out) as PageTextParse.Ok).text
                val t2 = System.nanoTime()
                Bench.consume(SearchMath.find(text.text, SearchMath.lineStarts(text), query, i))
                val t3 = System.nanoTime()
                eng[i] = (t1 - t0).toDouble(); parse[i] = (t2 - t1).toDouble(); find[i] = (t3 - t2).toDouble()
                units += text.length
                out.delete()
            }
            val input = "per page, 200 of 500 pages, ${units / pages} units/page"
            Bench.record("pdf.search-scan.engine.pageText(op)", input, eng)
            Bench.record("pdf.search-scan.PageTextFormat.read", input, parse)
            Bench.record("pdf.search-scan.SearchMath.find", input, find)
            // The op's parts on one page, measured separately.
            val doc = PdfInputs.open(book)
            try {
                Bench.run("pdf.MuPDF loadPage+toStructuredText (native)", "1 page, ${units / pages} units") {
                    val page = doc.loadPage(9)
                    try { page.toStructuredText("").also { it.destroy() } } finally { page.destroy() }
                }
            } finally {
                doc.destroy()
            }
        } finally {
            tmp.deleteRecursively()
        }
    }
}
