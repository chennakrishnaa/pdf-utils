package app.venkat.offkit.perf

import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.PageText
import app.venkat.offkit.engine.PageTextFormat
import app.venkat.offkit.engine.PageTextParse
import app.venkat.offkit.feature.reader.ItemRect
import app.venkat.offkit.feature.reader.ReaderLimits
import app.venkat.offkit.feature.reader.ReaderPlanner
import app.venkat.offkit.feature.reader.ReaderViewport
import app.venkat.offkit.feature.reader.SearchMath
import app.venkat.offkit.feature.reader.SelectionMath
import app.venkat.offkit.feature.reader.VisiblePage
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * The reader's pure-Kotlin work: search over a 200-page document (per query), the page-text file
 * parse (per page shown or searched), hit rectangles, hit-testing a touch (per drag event) and
 * render planning (per scroll frame). Page texts are dense A4 text: 50 lines of about 90
 * characters (4,500 units), built in memory with a box per unit as MuPDF reports them.
 */
class ReaderBench {
    @Before
    fun gate() = Bench.gate()

    private val words = "the quick brown fox jumps over a lazy dog while searching offline documents for words".split(" ")

    private fun pageText(i: Int, lines: Int = 50, perLine: Int = 15): PageText {
        val sb = StringBuilder()
        val starts = IntArray(lines)
        for (l in 0 until lines) {
            starts[l] = sb.length
            sb.append((0 until perLine).joinToString(" ") { words[(i * 7 + l * 3 + it) % words.size] })
            sb.append(" page ${i + 1} ")
        }
        val text = sb.toString()
        val boxes = FloatArray(text.length * 4)
        var l = 0
        for (k in text.indices) {
            while (l + 1 < lines && starts[l + 1] <= k) l++
            val col = k - starts[l]
            boxes[4 * k] = 40f + col * 5.5f; boxes[4 * k + 1] = 40f + l * 15f
            boxes[4 * k + 2] = 45.5f + col * 5.5f; boxes[4 * k + 3] = 51f + l * 15f
        }
        return PageText(text, boxes, starts, IntArray(lines), false)
    }

    private val doc by lazy { List(200) { pageText(it) } }

    @Test
    fun search() {
        val units = doc.sumOf { it.length }
        val starts = doc.map { SearchMath.lineStarts(it) }
        val q = SearchMath.parse("lazy dog")!!
        val input = "200 pages, $units units"
        Bench.run("reader.SearchMath.find('lazy dog') x200 pages", input) {
            var n = 0
            for (i in doc.indices) n += SearchMath.find(doc[i].text, starts[i], q, i).size
            n
        }
        val e = SearchMath.parse("e")!!
        Bench.run("reader.SearchMath.find('e') x200 pages", "$input, capped 10,000 hits") {
            var n = 0
            for (i in doc.indices) n += SearchMath.find(doc[i].text, starts[i], e, i, SearchMath.MAX_HITS - n).size
            n
        }
        Bench.run("reader.SearchMath.fold x200 pages", input) {
            var n = 0
            for (p in doc) n += SearchMath.fold(p.text).length
            n
        }
        Bench.run("reader.SearchMath.lineStarts x200 pages", input) { doc.sumOf { SearchMath.lineStarts(it).size } }
        val page = doc[0]
        val hits = SearchMath.find(page.text, starts[0], e, 0)
        Bench.run("reader.SearchMath.rectsOf(all hits of a page)", "${page.length} units, ${hits.size} hits") { SearchMath.rectsOf(page, hits) }
    }

    @Test
    fun pageTextFile() {
        val dir = createTempDir()
        try {
            val dense = File(dir, "dense.bin")
            val p = doc[0]
            PageTextFormat.write(dense, p)
            Bench.run("reader.PageTextFormat.read", "${p.length} units, ${dense.length()} B") { (PageTextFormat.read(dense) as PageTextParse.Ok).text }
            Bench.run("reader.PageTextFormat.write", "${p.length} units") { PageTextFormat.write(dense, p); dense }
            // The cap: 200,000 units on one page (a dense map or a huge table).
            val big = pageText(1, lines = 2000, perLine = 15)
            val bigFile = File(dir, "big.bin")
            PageTextFormat.write(bigFile, big)
            Bench.run("reader.PageTextFormat.read", "${big.length} units, ${bigFile.length()} B") { (PageTextFormat.read(bigFile) as PageTextParse.Ok).text }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun selectionAndPlanning() {
        val p = doc[3]
        // A touch near the bottom right: charAt scans every line's boxes.
        Bench.run("reader.SelectionMath.selectWord(touch)", "${p.length} units, ${p.lineCount} lines") {
            SelectionMath.selectWord(3, p, 300f, 770f, 8f)
        }
        Bench.run("reader.PageText.string(all)", "${p.length} units") { p.string(0 until p.length) }
        val pages = List(500) { PageDims(595f, 842f) }
        val vp = ReaderViewport(1080, 2.5f, listOf(VisiblePage(10, ItemRect(0f, 300f, 1080f, 1527f)), VisiblePage(11, ItemRect(0f, 0f, 1080f, 600f))))
        Bench.run("reader.ReaderPlanner.plan(frame)", "500 pages, 2 visible, zoom 2.5") { ReaderPlanner.plan(pages, vp, ReaderLimits()) }
    }

    private fun createTempDir(): File = java.nio.file.Files.createTempDirectory("offkit-bench").toFile()
}
