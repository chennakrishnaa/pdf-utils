package app.venkat.offkit.properties.ocr

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.PdfUtilApp
import app.venkat.offkit.core.CoreTestSupport
import app.venkat.offkit.core.PdfJobs
import app.venkat.offkit.core.PdfReader
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.feature.ocr.ExtractLimits
import app.venkat.offkit.feature.ocr.OcrCorrector
import app.venkat.offkit.feature.ocr.OcrState
import app.venkat.offkit.feature.ocr.OcrViewModel
import app.venkat.offkit.ocr.CtcTestEvidence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.SplittableRandom
import java.util.concurrent.Executors

/**
 * HR-4 (docs/bugs/ocr-jobflow.md): a run that reaches [ExtractLimits.MAX_TOTAL_CHARS] keeps only
 * the anchors of the text it kept, so text the user never sees cannot confirm a correction.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RunAnchorsPropertiesTest {
    private lateinit var app: Application
    private lateinit var fake: FakePdfEngine
    private lateinit var engineDispatcher: ExecutorCoroutineDispatcher
    private lateinit var reader: PdfReader
    private val store = ViewModelStore()
    private var files = 0

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        fake = FakePdfEngine()
        (app as PdfUtilApp).engine = fake
        engineDispatcher = Executors.newSingleThreadExecutor { Thread(it, "engine-test") }.asCoroutineDispatcher()
        reader = PdfReader(app, PdfJobs(app, engineDispatcher, Dispatchers.IO, Dispatchers.Main))
    }

    @After
    fun tearDown() {
        store.clear()
        engineDispatcher.close()
    }

    private fun newVm(): OcrViewModel = ViewModelProvider(
        store,
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = OcrViewModel(app, reader, SavedStateHandle()) as T
        },
    )["ocr-${System.nanoTime()}", OcrViewModel::class.java]

    /** A doubtful [reading] on page 0 whose CTC evidence allows [target]; [target] is an anchor of the last page only. */
    data class Word(val reading: String, val at: Int, val target: String)

    /**
     * Page 0 holds the doubtful words, pages 1..[FILLERS] filler text, and the last page the
     * anchors (`x` filler, then the anchors with `y` gaps). [room] is what is left of the run's
     * cap when the last page is reached: the cut falls before the end of the last anchor, so
     * the last anchor is never kept whole, and the others are kept or not depending on [room].
     */
    data class Case(val words: List<Word>, val lead: Int, val gaps: List<Int>, val room: Int) {
        val page0 = "The " + words.joinToString(" and ") { it.reading } + " ran"
        val last = "x".repeat(lead) + words.withIndex().joinToString("") { (i, w) -> " " + w.target + " " + "y".repeat(gaps[i]) }
        override fun toString() = "Case(words=$words, lead=$lead, gaps=$gaps, room=$room, anchor ends=${words.map { last.indexOf(it.target) + it.target.length }})"
    }

    private fun gen(r: SplittableRandom): Case {
        val letters = "abcdefghijklmnoprstuvw"
        // Distinct two-letter heads: no target is within one edit of another word's reading.
        val heads = listOf("qu", "br", "fl", "gr", "sk").shuffled(java.util.Random(r.nextLong())).take(r.between(1, 3))
        val words = heads.map { h ->
            val reading = h + String(CharArray(r.between(4, 6)) { letters[r.nextInt(letters.length)] })
            val at = r.between(2, reading.length - 1)
            var alt = letters[r.nextInt(letters.length)]
            while (alt == reading[at]) alt = letters[r.nextInt(letters.length)]
            Word(reading, at, reading.substring(0, at) + alt + reading.substring(at + 1))
        }
        val lead = r.nextInt(2000)
        val gaps = List(words.size) { r.between(1, 40) }
        val c = Case(words, lead, gaps, 0)
        val lastEnd = c.last.indexOf(words.last().target) + words.last().target.length
        return c.copy(room = r.between(lead, lastEnd - 1))
    }

    /**
     * For any doubtful words whose only anchors lie on the page where the run reaches its cap, at
     * any cut position: a word is corrected exactly when its anchor is whole in the kept text.
     * Every case cuts through or before the last anchor, so text left out is always offered.
     */
    @Test
    fun onlyAnchorsInTheKeptTextConfirmCorrections() = Prop.forAll("run-anchors-kept-text-only", 5, ::gen) { c ->
        val fillers = ExtractLimits.MAX_TOTAL_CHARS - c.page0.length - c.room
        val q = fillers / FILLERS
        val rem = fillers % FILLERS
        assertTrue("filler page within the engine's 200,000 per page", q + 1 < 200_000 && c.last.length < 200_000)
        val small = "x".repeat(q)
        val large = small + "x"
        val lastPage = FILLERS + 1
        fake.readerPages = List(lastPage + 1) { PageDims(595f, 842f) }
        fake.readerTexts.clear()
        fake.ocrTexts.clear(); fake.ocrMarks.clear(); fake.ocrAnchors.clear()
        fake.ocrTexts[0] = c.page0
        var at = "The ".length
        fake.ocrMarks[0] = c.words.map { w -> CtcTestEvidence.mark(at, w.reading, w.at, w.target[w.at]).also { at += w.reading.length + " and ".length } }
        for (p in 1..FILLERS) fake.ocrTexts[p] = if (p <= rem) large else small
        fake.ocrTexts[lastPage] = c.last
        fake.ocrAnchors[lastPage] = c.words.map { it.target }
        val vm = newVm()
        vm.open(CoreTestSupport.contentUri(app, "anchors${files++}.pdf", "%PDF-1.7".toByteArray()))
        CoreTestSupport.idleUntil(message = "ready") { vm.state.value !is OcrState.Opening }
        vm.run()
        CoreTestSupport.idleUntil(timeoutMs = 60_000, message = "run ends") { vm.state.value !is OcrState.Running }
        val r = (vm.state.value as OcrState.Done).result
        assertEquals("the run stops at the cap on the anchor page", lastPage + 1, r.pages.size)
        assertTrue("text was left out", r.textLeftOut)
        val kept = r.pages[lastPage]
        assertTrue("the last anchor is never kept whole: $kept", kept.length < c.last.length)
        val want = c.words.filter { kept.contains(it.target) }.map { OcrCorrector.Correction(it.reading, it.target) }.toSet()
        assertEquals("corrections (kept anchor-page text ends at ${kept.length})", want, r.filtered.corrections.toSet())
        vm.reset()
    }

    private companion object {
        /**
         * Filler pages between page 0 and the anchor page. 26 pages of about 192,000 chars each stay
         * under the engine's 200,000 per page for any room (25 pages would not for a room under 25).
         */
        const val FILLERS = 26
    }
}
