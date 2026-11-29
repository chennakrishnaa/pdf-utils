package app.venkat.offkit.engine.ocr.paddle

import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.remote.EngineWire
import app.venkat.offkit.feature.ocr.OcrCorrector
import app.venkat.offkit.feature.ocr.OcrResult
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.ocr.OcrLine
import app.venkat.offkit.engine.ocr.OcrWord
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter
import app.venkat.offkit.engine.ocr.PaddleRecognizer
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import javax.imageio.ImageIO
import kotlin.concurrent.thread

/**
 * The Enhanced engine end to end on the host: the real PP-OCRv5 models as shipped in
 * `src/main/assets/paddle/` (ORT format, the only format the app's minimal runtime reads), through
 * [PaddleRecognizer] and [OrtInference]. The desktop ONNX Runtime artifact (a full build of the
 * same release) provides the same `ai.onnxruntime` API with a linux-x64 native library and reads
 * ORT-format files too; it is not the app's runtime, whose own host build agrees with it (README.md).
 *
 * Pages: the recorded 840 x 420 fixture (exact text) and three synthetic A4 pages at 300 dpi
 * (`src/test/resources/paddle/pages`, README.md there): paragraphs with real gaps, two columns,
 * digits and punctuation, each with a character error rate bound and its paragraph breaks.
 */
class PaddleOrtEndToEndTest {
    companion object {
        private val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }

        fun map(name: String): ByteBuffer = RandomAccessFile(File(assets, name), "r").use { f ->
            f.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length())
        }

        private val recognizer = PaddleRecognizer(::map) { File(assets, PaddleRecognizer.DICTIONARY).inputStream().use(PaddleRecognizer::dictionaryLines) }

        @JvmStatic @AfterClass
        fun close() = recognizer.close()

        internal fun page(name: String): PaddleFixtures.Gray {
            val img = ImageIO.read(PaddleOrtEndToEndTest::class.java.getResourceAsStream("/paddle/pages/$name")!!)
            val px = ByteArray(img.width * img.height)
            img.raster.getDataElements(0, 0, img.width, img.height, px)
            return PaddleFixtures.Gray(img.width, img.height, px)
        }

        fun truth(name: String): String =
            PaddleOrtEndToEndTest::class.java.getResourceAsStream("/paddle/pages/$name")!!.reader(Charsets.UTF_8).readText()

        fun norm(s: String) = s.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

        fun cer(got: String, want: String): Double {
            val a = norm(got); val b = norm(want)
            var prev = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val cur = IntArray(b.length + 1)
                cur[0] = i
                for (j in 1..b.length) {
                    cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                }
                prev = cur
            }
            return prev[b.length].toDouble() / b.length
        }

        /** Paragraph breaks in a truth file: lines that follow a blank line. */
        fun truthBreaks(t: String): Int = t.trimEnd().lines().zipWithNext().count { (a, b) -> a.isBlank() && b.isNotBlank() }
    }

    private fun run(p: PaddleFixtures.Gray): List<OcrLine> = recognizer.recognize(p.px, p.w, p.h, 300, JobControl.None)

    /** The shipped models are ORT-format flatbuffers (file identifier "ORTM" at bytes 4-7), not ONNX. */
    @Test
    fun shippedModelsAreOrtFormat() {
        for (name in listOf(PaddleRecognizer.DET_MODEL, PaddleRecognizer.REC_MODEL)) {
            assertTrue("$name ends in .ort", name.endsWith(".ort"))
            val head = File(assets, name).inputStream().use { it.readNBytes(8) }
            assertEquals("$name file identifier", "ORTM", String(head, 4, 4, Charsets.US_ASCII))
        }
    }

    @Test
    fun recordedPageReadsExactly() {
        val page = PaddleFixtures.gray("page.gray.gz")
        val lines = run(page)
        val expected = PaddleFixtures.stream("expected.txt").reader(Charsets.UTF_8).readLines().filter { it.isNotEmpty() }
        assertEquals(expected.map { it.split('\t')[2] }, lines.map { l -> l.words.joinToString(" ") { it.text } })
        // One real paragraph break: the "Chapter two" line follows a gap (README.md: flags).
        assertEquals(listOf(false, false, false, true, false, false), lines.map { it.newParagraph })
        for ((e, l) in expected.zip(lines)) assertEquals(e.split('\t')[1].toDouble(), l.words[0].lineConfidence / 100.0, 0.02)
    }

    private fun checkPage(name: String, maxCer: Double, breaks: Int): String {
        val text = PaddleConfidenceFilter.fullText(run(page("$name-300.png")))
        val want = truth("$name.txt")
        val c = cer(text, want)
        val got = text.lines().zipWithNext().count { (a, b) -> a.isBlank() && b.isNotBlank() }
        println("PaddleOrtEndToEndTest $name: CER %.4f, paragraph breaks %d (truth %d)".format(c, got, truthBreaks(want)))
        assertTrue("$name CER $c", c <= maxCer)
        assertEquals("$name paragraph breaks", breaks, got)
        return text
    }

    @Test
    fun paragraphsPage() {
        checkPage("paras", maxCer = 0.01, breaks = 5)
    }

    @Test
    fun twoColumnPageReadsLeftColumnFirst() {
        val text = checkPage("twocol", maxCer = 0.03, breaks = 1)
        val want = truth("twocol.txt").lines()
        val lastLeft = text.indexOf(norm(want[61]).take(30))
        val firstRight = text.indexOf(norm(want[62]).take(30))
        assertTrue("left column ends ($lastLeft) before the right one starts ($firstRight)", lastLeft in 0 until firstRight)
        // The break comes exactly at the column change.
        assertTrue(text.substring(lastLeft, firstRight).contains("\n\n"))
    }

    @Test
    fun digitsAndPunctuationPage() {
        checkPage("symbols", maxCer = 0.03, breaks = 0)
    }

    /**
     * Per-word confidence changes no kept line: on the recorded page and the three A4 pages the
     * texts built with every word carrying its line score (the rule before per-word scores) are
     * the same. And on this clean print at most 1 % of the kept words are marked doubtful.
     */
    @Test
    fun keptLinesAreUnchangedAndFewWordsAreDoubtfulOnCleanPrint() {
        var words = 0
        var marked = 0
        val pages = listOf("recorded" to PaddleFixtures.gray("page.gray.gz")) +
            listOf("paras", "twocol", "symbols").map { it to page("$it-300.png") }
        for ((name, p) in pages) {
            val lines = run(p)
            val before = lines.map { l -> OcrLine(l.words.map { OcrWord(it.text, it.lineConfidence) }, l.newParagraph) }
            assertEquals(name, PaddleConfidenceFilter.filteredText(before), PaddleConfidenceFilter.filteredText(lines))
            assertEquals(name, PaddleConfidenceFilter.fullText(before), PaddleConfidenceFilter.fullText(lines))
            if (name == "recorded") continue
            val kept = lines.flatMap(PaddleConfidenceFilter::keptWords)
            val m = PaddleConfidenceFilter.filteredMarked(lines)
            words += kept.size
            marked += m.marks.size
            val low = kept.sortedBy { it.confidence }.take(5).joinToString { "%s %.1f".format(it.text, it.confidence) }
            println("PaddleOrtEndToEndTest $name: ${m.marks.size} of ${kept.size} words doubtful; lowest: $low")
        }
        println("PaddleOrtEndToEndTest doubtful share %.4f (%d of %d)".format(marked.toDouble() / words, marked, words))
        assertTrue("$marked of $words doubtful", marked * 100 <= words)
    }

    /**
     * No harm from the corrector (A2): the three clean A4 pages read as one Enhanced run, the
     * candidates passed through their wire encoding, corrected over the run. The character error
     * rate of no page (either view) may get worse; every correction is printed with whether the
     * corrected word is in the ground truth (and the first reading is not).
     */
    @Test
    fun correctorDoesNoHarmOnCleanPrint() {
        val names = listOf("paras", "twocol", "symbols")
        val texts = ArrayList<String>()
        val marks = ArrayList<List<OcrMark>>()
        val fullTexts = ArrayList<String>()
        val fullMarks = ArrayList<List<OcrMark>>()
        val anchors = HashSet<String>()
        for (name in names) {
            val lines = run(page("$name-300.png"))
            // The evidence as the wire carries it (label table + slot bytes, rebuilt and validated as decodePool does).
            fun wire(ms: List<OcrMark>) = ms.map { m -> m.copy(ctc = m.ctc?.let { app.venkat.offkit.engine.CtcEvidence.of(it.labels, it.bytes()) }) }
            val f = PaddleConfidenceFilter.filteredMarked(lines)
            val (ft, _, fm) = OcrLimits.cleanMarked(f.text.trimEnd('\n'), f.marks)
            val u = PaddleConfidenceFilter.fullMarked(lines)
            val (ut, _, um) = OcrLimits.cleanMarked(u.text.trimEnd('\n'), u.marks)
            texts += ft; marks += wire(fm); fullTexts += ut; fullMarks += wire(um)
            val a = PaddleConfidenceFilter.anchorWords(lines)
            println("PaddleOrtEndToEndTest corrector $name: ${a.size} anchors, ${fm.size} doubtful, ${um.size} doubtful in the full text, ${um.count { it.ctc != null }} with evidence")
            anchors += OcrCorrector.anchorSet(a)
        }
        val before = OcrResult(texts, listOf(1, 2, 3), 0, false, fullTexts, true, marks, fullMarks)
        val after = OcrCorrector.correct(before, anchors)
        // Every doubtful word with evidence: its smallest gap to a one-letter-different same-length anchor.
        for ((i, name) in names.withIndex()) {
            for (m in before.fullMarks[i]) {
                if (m.ctc == null) continue
                val w = before.fullPages[i].substring(m.start, m.end)
                val g = OcrCorrector.gaps(w, m, anchors).values.minOrNull()
                println("PaddleOrtEndToEndTest corrector $name gap: ${w.length}-letter doubtful word, smallest gap ${g?.let { "%.2f".format(it) } ?: "none (no such anchor)"}")
            }
        }
        var right = 0
        var wrong = 0
        for ((i, name) in names.withIndex()) {
            val want = truth("$name.txt")
            val truthWords = want.split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }.toSet()
            for (c in OcrCorrector.corrections(listOf(after.pages[i]), listOf(after.marks[i]))) {
                val ok = c.corrected in truthWords && c.original !in truthWords
                if (ok) right++ else wrong++
                println("PaddleOrtEndToEndTest corrector $name: ${c.original} -> ${c.corrected} (${if (ok) "right" else "WRONG"})")
            }
            for ((view, b, a) in listOf(Triple("filtered", before.pages[i], after.pages[i]), Triple("full", before.fullPages[i], after.fullPages[i]))) {
                val cb = cer(b, want)
                val ca = cer(a, want)
                println("PaddleOrtEndToEndTest corrector $name $view: CER before %.5f, after %.5f".format(cb, ca))
                assertTrue("$name $view CER $cb -> $ca", ca <= cb)
            }
        }
        println("PaddleOrtEndToEndTest corrector: ${right + wrong} corrections, $right right, $wrong wrong")
        // Idempotent on real data.
        assertSame(after, OcrCorrector.correct(after, anchors))
    }

    /** Time, heap and the longest single model call for an A4 page at 300 dpi and a 12 MP page. */
    @Test
    fun costOnTheHost() {
        val a4 = page("paras-300.png")
        // 12 MP: the A4 page on a 3000 x 4000 white canvas.
        val big = PaddleFixtures.Gray(3000, 4000, ByteArray(3000 * 4000) { -1 }).also { b ->
            for (y in 0 until a4.h) System.arraycopy(a4.px, y * a4.w, b.px, (y + 200) * b.w + 260, a4.w)
        }
        val models = OrtPaddleModels.open(map(PaddleRecognizer.DET_MODEL), map(PaddleRecognizer.REC_MODEL))
        models.use { m ->
            var longest = 0L; var longestWhat = ""
            fun timed(what: String, inf: PaddleInference) = PaddleInference { input, shape ->
                val t0 = System.nanoTime()
                inf.run(input, shape).also {
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    if (ms > longest) { longest = ms; longestWhat = "$what ${shape.contentToString()}" }
                }
            }
            val dict = File(assets, PaddleRecognizer.DICTIONARY).inputStream().use(PaddleRecognizer::dictionaryLines)
            val pipe = PaddlePipeline(timed("det", m.det), timed("rec", m.rec), dict)
            pipe.recognize(a4.px, a4.w, a4.h, JobControl.None) // warm-up
            for ((label, p) in listOf("A4 300 dpi ${a4.w}x${a4.h}" to a4, "12 MP ${big.w}x${big.h}" to big)) {
                longest = 0
                val mem = ManagementFactory.getMemoryMXBean()
                System.gc()
                val base = mem.heapMemoryUsage.used
                var peak = base
                val done = java.util.concurrent.atomic.AtomicBoolean(false)
                val sampler = thread { while (!done.get()) { peak = maxOf(peak, mem.heapMemoryUsage.used); Thread.sleep(2) } }
                val t0 = System.nanoTime()
                val lines = pipe.recognize(p.px, p.w, p.h, JobControl.None)
                val ms = (System.nanoTime() - t0) / 1_000_000
                done.set(true); sampler.join()
                println(
                    "PaddleOrtEndToEndTest cost $label: ${ms} ms, ${lines.size} lines, heap peak +%.1f MiB over %.1f MiB, longest call $longest ms ($longestWhat), threads ${OrtPaddleModels.defaultThreads()}"
                        .format((peak - base) / 1048576.0, base / 1048576.0),
                )
                assertTrue(lines.isNotEmpty())
            }
        }
    }
}
