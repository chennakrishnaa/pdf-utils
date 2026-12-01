package app.venkat.offkit.properties.reader

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.PdfUtilApp
import app.venkat.offkit.TestPageTexts
import app.venkat.offkit.core.CoreTestSupport
import app.venkat.offkit.core.PdfJobs
import app.venkat.offkit.core.PdfReader
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.PdfEngine
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfPageRenderer
import app.venkat.offkit.engine.PdfPageText
import app.venkat.offkit.feature.reader.ItemRect
import app.venkat.offkit.feature.reader.ReaderDocState
import app.venkat.offkit.feature.reader.ReaderLimits
import app.venkat.offkit.feature.reader.ReaderPlanner
import app.venkat.offkit.feature.reader.ReaderTextLimits
import app.venkat.offkit.feature.reader.ReaderViewModel
import app.venkat.offkit.feature.reader.SearchMath
import app.venkat.offkit.feature.reader.SearchReveal
import app.venkat.offkit.feature.reader.VisiblePage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.job
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Model-based properties of [ReaderViewModel] with the fake engine: search highlight fetching over
 * any sequence of scrolls, Next/Previous, engine failures and opening another PDF (Z2-1, Z2-2,
 * Z2-3, Z4-1, K4-close), and the "opened from another app" origin over any sequence of opens,
 * password prompts and cancels (Z5-4).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReaderViewModelPropertiesTest {
    private lateinit var app: Application
    private lateinit var fake: FakePdfEngine
    private lateinit var engineDispatcher: ExecutorCoroutineDispatcher
    private lateinit var reader: PdfReader
    private val store = ViewModelStore()

    /** Error every page-text call returns now (null: success), and every call as (page, error). */
    @Volatile private var textError: PdfError? = null
    private val reads = CopyOnWriteArrayList<Pair<Int, PdfError?>>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        fake = FakePdfEngine()
        (app as PdfUtilApp).engine = object : PdfEngine by fake, PdfPageRenderer by fake {
            override fun pageText(pdf: File, page: Int, out: File, job: JobControl): PdfPageText {
                val e = textError
                reads += page to e
                return if (e != null) PdfPageText.Err(e) else fake.pageText(pdf, page, out, job)
            }
        }
        engineDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        reader = PdfReader(app, PdfJobs(app, engineDispatcher, Dispatchers.IO, Dispatchers.Main))
    }

    @After
    fun tearDown() {
        store.clear()
        engineDispatcher.close()
    }

    private fun newVm(): ReaderViewModel = ViewModelProvider(
        store,
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                ReaderViewModel(app, reader, ReaderLimits(), ReaderTextLimits(), SavedStateHandle(), Dispatchers.Default) as T
        },
    )["reader-${System.nanoTime()}", ReaderViewModel::class.java]

    private var files = 0
    private fun pdf() = CoreTestSupport.contentUri(app, "doc${files++}.pdf", "%PDF-1.7".toByteArray())

    private fun band(page: Int) = VisiblePage(page, ItemRect(0f, 0f, WIDTH.toFloat(), ReaderPlanner.itemHeightPx(PageDims(595f, 842f), WIDTH).toFloat()))

    /** The ViewModel's direct child coroutines that have not finished. */
    private fun unfinished(vm: ReaderViewModel): Set<Job> =
        vm.viewModelScope.coroutineContext.job.children.filterNot { it.isCompleted }.toSet()

    /**
     * Opens a PDF and returns the open session's render worker: the one ViewModel coroutine that
     * runs for as long as the document is open (it waits for renders to do and never completes).
     * The open coroutine completes right after the document is shown (and an open it superseded
     * once its engine call returns), so once a single one of the coroutines started since the open
     * call is left, that one is the worker.
     */
    private fun openDocument(vm: ReaderViewModel): Job {
        val before = unfinished(vm)
        vm.open(pdf())
        CoreTestSupport.idleUntil(timeoutMs = REST_MS, message = "open") { vm.document.value is ReaderDocState.Open }
        var started: Set<Job> = emptySet()
        CoreTestSupport.idleUntil(timeoutMs = REST_MS, message = "open coroutine done, render worker left") {
            started = unfinished(vm) - before
            started.size == 1
        }
        return started.single()
    }

    /**
     * Waits until the ViewModel is at rest: every coroutine it launched (search scan, hit-rectangle
     * reads, page-text fetches, opens), except the open document's render [worker], has completed,
     * and the main looper has run what they posted. Page-text reads run inside those coroutines
     * (withContext returns only after the engine call did, cancelled or not), so after this nothing
     * the test checks can change any more and a single snapshot is final. Replaces a fixed 30 ms
     * pause, which on a loaded machine could end before the work did and otherwise wasted time.
     */
    private fun rest(vm: ReaderViewModel, worker: Job?, what: String) {
        CoreTestSupport.idleUntil(timeoutMs = REST_MS, message = "$what: ViewModel at rest") {
            unfinished(vm).all { it === worker }
        }
        CoreTestSupport.idleUntil { true } // deliver what the last coroutine sent (search reveals)
    }

    private sealed interface Ev
    private data class View(val page: Int, val settle: Boolean) : Ev
    private data class Step(val forward: Boolean) : Ev
    private data class Fail(val error: PdfError?) : Ev
    private object OpenAnother : Ev { override fun toString() = "OpenAnother" }

    private data class SearchCase(val catPages: Set<Int>, val start: Int, val events: List<Ev>)

    private fun searchCase(r: java.util.SplittableRandom): SearchCase {
        val cats = (0 until PAGES).filter { r.chance(0.4) }.toSet() + r.nextInt(PAGES)
        return SearchCase(
            cats,
            r.nextInt(PAGES),
            List(r.nextInt(1, 16)) {
                when (r.nextInt(11)) {
                    in 0..1 -> listOf(View(r.nextInt(PAGES), true))
                    in 2..3 -> r.nextInt(PAGES).let { p -> listOf(View(p, false), View((p + 4 + r.nextInt(PAGES - 8)) % PAGES, true)) }
                    in 4..6 -> listOf(Step(r.nextBoolean()))
                    7 -> listOf(Fail(r.pick(null, PdfError.EngineUnavailable, PdfError.Corrupt, PdfError.TimedOut)))
                    8 -> listOf(Fail(r.pick(PdfError.EngineUnavailable, PdfError.EngineUnavailable, PdfError.Corrupt)), View(r.nextInt(PAGES), true), Fail(null))
                    // Z4-1: an unreachable engine fails a page with hits, the engine comes back, the view
                    // leaves that page's neighbourhood and returns: the page must be read again.
                    9 -> cats.elementAt(r.nextInt(cats.size)).let { p ->
                        listOf(Fail(PdfError.EngineUnavailable), View(p, true), Fail(null), View((p + 4 + r.nextInt(PAGES - 8)) % PAGES, true), View(p, true))
                    }
                    else -> listOf(OpenAnother)
                }
            }.flatten(),
        )
    }

    private fun near(page: Int, shown: Int?) = shown != null && page in shown - SearchMath.RECT_PAGES..shown + SearchMath.RECT_PAGES

    /**
     * For any document, start page and event sequence:
     * - opening another PDF closes the search at once (K4-close);
     * - a page whose highlight read failed for good is never read again for that query, and one that
     *   failed with an unreachable engine is read again only after it left the viewport's
     *   neighbourhood and came back, or Next/Previous reached it (Z2-3, Z4-1);
     * - after things settle, rectangles are kept only for pages near the viewport or the current
     *   hit's page (Z2-2), they are the right ones, every visible page with hits that may be read has
     *   them, and a step onto a hit ends with a reveal carrying that hit's rectangle (Z2-1, Z4-1).
     */
    @Test
    fun searchHighlightsFollowTheViewportAndFailuresAcrossAnyEvents() = Prop.forAll(
        "vm-search-rects", 14, ::searchCase, shrink = { c -> Prop.shrinkList(c.events).map { c.copy(events = it) } },
    ) { c -> runSearchCase(c) }

    private fun runSearchCase(c: SearchCase) {
        fake.readerPages = List(PAGES) { PageDims(595f, 842f) }
        fake.readerTexts.clear()
        for (p in c.catPages) fake.readerTexts[p] = TestPageTexts.grid("a cat and", "another cat")
        textError = null
        val vm = newVm()
        val reveals = CopyOnWriteArrayList<SearchReveal>()
        val scope = MainScope()
        vm.searchReveals.onEach { reveals += it }.launchIn(scope)
        try {
            var worker: Job? = null
            fun openAndSearch() {
                textError = null
                worker = openDocument(vm)
                vm.onViewport(WIDTH, 1f, listOf(band(c.start)))
                vm.search("cat", c.start)
                // The scan lets the visible page's renders go first, then reads all PAGES pages one
                // by one on the engine thread, hopping to compute and back to main for each: on a
                // loaded machine that takes seconds (the 5 s default deadline was hit).
                CoreTestSupport.idleUntil(timeoutMs = REST_MS, message = "scan") { vm.search.value?.scanning == false }
                rest(vm, worker, "after the scan")
            }
            openAndSearch()
            var shown: Int? = c.start
            val failedForGood = HashSet<Int>()
            val retry = HashSet<Int>()
            var seen = reads.size
            var lastWasStep = false
            val stepped = HashSet<Int>()
            fun account(where: String) {
                while (seen < reads.size) {
                    val (p, e) = reads[seen++]
                    holds(p !in failedForGood) { "$where: page $p read again after failing for good" }
                    holds(p !in retry) { "$where: page $p re-read while its passing failure still stands" }
                    when {
                        e == null || e == PdfError.Cancelled -> Unit
                        e == PdfError.EngineUnavailable -> retry += p
                        else -> failedForGood += p
                    }
                }
            }
            for ((i, ev) in c.events.withIndex()) {
                val where = "event $i $ev"
                when (ev) {
                    is View -> {
                        retry.removeAll { !near(it, ev.page) }
                        stepped.clear()
                        shown = ev.page
                        vm.onViewport(WIDTH, 1f, listOf(band(ev.page)))
                        if (!ev.settle) { account(where); lastWasStep = false; continue }
                    }
                    is Step -> {
                        val s = vm.search.value ?: continue
                        val idx = SearchMath.step(s.hits.size, s.currentIndex, ev.forward)
                        if (idx >= 0) { retry -= s.hits[idx].page; stepped += s.hits[idx].page }
                        vm.searchStep(ev.forward)
                    }
                    is Fail -> textError = ev.error
                    OpenAnother -> {
                        vm.open(pdf())
                        holds(vm.search.value == null) { "$where: search still open after opening another PDF" }
                        account(where)
                        openAndSearch()
                        shown = c.start; failedForGood.clear(); retry.clear(); stepped.clear(); seen = reads.size
                        lastWasStep = false
                        continue
                    }
                }
                rest(vm, worker, where)
                account(where)
                lastWasStep = ev is Step && vm.search.value?.current != null
                val s = vm.search.value ?: continue
                val cur = s.current
                for ((p, pr) in s.rects) {
                    holds(near(p, shown) || p in stepped) { "$where: rects kept for page $p, viewport at $shown" }
                    holds(pr.hits == s.hits.filter { it.page == p }) { "$where: rects of page $p for other hits" }
                }
                val vis = shown
                if (textError == null && vis != null && s.hits.any { it.page == vis } && vis !in failedForGood && vis !in retry) {
                    holds(vm.search.value?.rects?.containsKey(vis) == true) { "$where: visible page $vis with hits has no rectangles" }
                }
                if (lastWasStep && cur != null && textError == null && cur.page !in failedForGood) {
                    holds(vm.search.value?.rects?.containsKey(cur.page) == true) { "$where: stepped onto page ${cur.page}, which may be read, but it has no rectangles" }
                }
                val s2 = vm.search.value!!
                if (lastWasStep && cur != null && cur.page in s2.rects) {
                    val want = SearchReveal(cur.page, s2.rects.getValue(cur.page).rectsOf(cur)!!.first())
                    holds(reveals.lastOrNull() == want) { "$where: last reveal ${reveals.lastOrNull()}, expected $want" }
                }
            }
        } finally {
            scope.cancel()
            vm.close()
            // Join what close cancelled (worker, reads in flight) before the next case starts.
            CoreTestSupport.idleUntil(timeoutMs = REST_MS, message = "closed: ViewModel coroutines done") { unfinished(vm).isEmpty() }
        }
    }

    private sealed interface OriginEv
    private data class OpenPlain(val fromOtherApp: Boolean) : OriginEv
    private data class OpenLocked(val fromOtherApp: Boolean, val unlock: Boolean) : OriginEv
    private object Launcher : OriginEv { override fun toString() = "Launcher" }

    /**
     * Z5-4: for any sequence of opens (from Offkit or another app), protected opens whose prompt is
     * cancelled or answered, and returns through the launcher icon, "opened from another app" is
     * always the origin of the document on screen.
     */
    @Test
    fun theShownDocumentAlwaysKeepsItsOwnOrigin() = Prop.forAll("vm-origin", 30, { r ->
        List(r.nextInt(1, 8)) {
            when (r.nextInt(5)) {
                0, 1 -> OpenPlain(r.nextBoolean())
                2, 3 -> OpenLocked(r.nextBoolean(), r.nextBoolean())
                else -> Launcher
            }
        }
    }, shrink = { Prop.shrinkList(it) }) { events ->
        fake.readerPages = List(2) { PageDims(595f, 842f) }
        val vm = newVm()
        var shownOrigin: Boolean? = null
        try {
            for ((i, ev) in events.withIndex()) {
                when (ev) {
                    is OpenPlain -> {
                        fake.readerPassword = null
                        vm.setOpenedFromOtherApp(ev.fromOtherApp)
                        vm.open(pdf())
                        CoreTestSupport.idleUntil(timeoutMs = REST_MS, message = "open") { vm.document.value is ReaderDocState.Open }
                        shownOrigin = ev.fromOtherApp
                    }
                    is OpenLocked -> {
                        fake.readerPassword = "pw"
                        vm.setOpenedFromOtherApp(ev.fromOtherApp)
                        vm.open(pdf())
                        CoreTestSupport.idleUntil(timeoutMs = REST_MS, message = "locked") { vm.document.value is ReaderDocState.Locked }
                        if (ev.unlock) {
                            vm.unlock("pw")
                            CoreTestSupport.idleUntil(timeoutMs = REST_MS, message = "unlocked") { vm.document.value is ReaderDocState.Open }
                            shownOrigin = ev.fromOtherApp
                        } else {
                            vm.cancelPassword()
                        }
                        fake.readerPassword = null
                    }
                    Launcher -> { vm.forgetOtherApp(); if (shownOrigin != null) shownOrigin = false }
                }
                val o = shownOrigin
                if (o != null) holds(vm.openedFromOtherApp.value == o) { "after event $i $ev: openedFromOtherApp ${vm.openedFromOtherApp.value}, shown document's origin $o" }
            }
        } finally {
            fake.readerPassword = null
            vm.close()
            CoreTestSupport.idleUntil(timeoutMs = REST_MS, message = "closed: ViewModel coroutines done") { unfinished(vm).isEmpty() }
        }
    }

    private companion object {
        const val PAGES = 12
        const val WIDTH = 1080

        /** Deadline of waits for a real condition (the ViewModel at rest, a scan done): generous for a loaded machine. */
        const val REST_MS = 30_000L
    }
}
