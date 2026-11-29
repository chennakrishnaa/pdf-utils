package app.venkat.offkit.ocr

import android.app.Application
import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.PdfUtilApp
import app.venkat.offkit.TestPageTexts
import app.venkat.offkit.core.CoreTestSupport
import app.venkat.offkit.core.PdfJobs
import app.venkat.offkit.core.PdfReader
import app.venkat.offkit.core.ReaderDocument
import app.venkat.offkit.core.ReaderOpenResult
import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.ocr.OcrAlternative
import app.venkat.offkit.engine.ocr.OcrChar
import app.venkat.offkit.feature.ocr.OcrCorrector
import app.venkat.offkit.engine.OcrEngineLoadException
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.PdfEngine
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfOcrText
import app.venkat.offkit.engine.remote.EngineWire
import app.venkat.offkit.engine.PdfPageRenderer
import app.venkat.offkit.engine.PdfPageText
import app.venkat.offkit.feature.ocr.ExtractLimits
import app.venkat.offkit.feature.ocr.OcrState
import app.venkat.offkit.feature.ocr.OcrViewModel
import app.venkat.offkit.feature.ocr.RangeProblem
import app.venkat.offkit.feature.reader.PasswordProblem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OcrViewModelTest {
    private lateinit var app: Application
    private lateinit var fake: FakePdfEngine
    private lateinit var engineDispatcher: ExecutorCoroutineDispatcher
    private lateinit var reader: PdfReader
    private val store = ViewModelStore()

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
        fake.beforeOcr = {}
        store.clear()
        engineDispatcher.close()
    }

    private fun newVm(savedState: SavedStateHandle = SavedStateHandle()): OcrViewModel = ViewModelProvider(
        store,
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = OcrViewModel(app, reader, savedState) as T
        },
    )["ocr-${System.nanoTime()}", OcrViewModel::class.java]

    /**
     * A real process-death round trip: [change] the ViewModel of one activity, save the activity's
     * state into a Bundle, send it through a Parcel, destroy the activity (and so its ViewModels),
     * and create a new activity from that state. Returns the new activity's ViewModel, made by the
     * activity's own factory from the restored SavedStateHandle.
     */
    private fun restoredAfterProcessDeath(change: (OcrViewModel) -> Unit): OcrViewModel {
        val first = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val before = ViewModelProvider(first.get())[OcrViewModel::class.java]
        change(before)
        val saved = Bundle()
        first.saveInstanceState(saved).pause().stop().destroy()
        val parcel = Parcel.obtain()
        val restored = try {
            parcel.writeBundle(saved)
            parcel.setDataPosition(0)
            checkNotNull(parcel.readBundle(javaClass.classLoader))
        } finally {
            parcel.recycle()
        }
        val second = Robolectric.buildActivity(ComponentActivity::class.java).setup(restored)
        val after = ViewModelProvider(second.get())[OcrViewModel::class.java]
        assertNotSame("a new ViewModel, not the old one", before, after)
        return after
    }

    private fun pdf(name: String = "scan.pdf") = CoreTestSupport.contentUri(app, name, "%PDF-1.7".toByteArray())

    private fun readerDirs() = File(app.cacheDir, "jobs").listFiles().orEmpty().filter { it.name.startsWith("reader-") }

    private fun pages(n: Int) {
        fake.readerPages = List(n) { PageDims(595f, 842f) }
    }

    private val longLine = "The quick brown fox jumps over the lazy dog again and again and again"

    private fun openReady(vm: OcrViewModel, name: String = "scan.pdf"): OcrState.Ready {
        vm.open(pdf(name))
        CoreTestSupport.idleUntil(message = "ready") { vm.state.value !is OcrState.Opening }
        return vm.state.value as OcrState.Ready
    }

    private fun runToEnd(vm: OcrViewModel): OcrState {
        vm.run()
        CoreTestSupport.idleUntil(message = "run ends") { vm.state.value !is OcrState.Running }
        return vm.state.value
    }

    private fun ocrPages() = fake.ocrCalls.map { it.second }

    @Test
    fun textLayerPageIsNotRecognisedAndShortPageIs() {
        pages(2)
        fake.readerTexts[0] = TestPageTexts.grid(longLine)
        fake.readerTexts[1] = TestPageTexts.grid("Page 2")
        fake.ocrTexts[1] = "Recognised words"
        val vm = newVm()
        openReady(vm)
        val done = runToEnd(vm) as OcrState.Done
        assertEquals(listOf(1), ocrPages())
        assertEquals(listOf(longLine, "Recognised words"), done.result.pages)
        assertEquals(listOf(1, 2), done.result.pageNumbers)
        assertEquals(2, done.result.pagesWithText)
        assertFalse(done.result.textLeftOut)
    }

    @Test
    fun mixedDocumentKeepsPageOrderAndRange() {
        pages(5)
        fake.readerTexts[1] = TestPageTexts.grid(longLine)
        fake.readerTexts[3] = TestPageTexts.grid(longLine + "!")
        for (p in 0 until 5) fake.ocrTexts[p] = "ocr $p"
        val vm = newVm()
        openReady(vm)
        vm.setRange("2", "5")
        val done = runToEnd(vm) as OcrState.Done
        assertEquals(listOf(2, 4), ocrPages())
        assertEquals(listOf(longLine, "ocr 2", "$longLine!", "ocr 4"), done.result.pages)
        assertEquals(listOf(2, 3, 4, 5), done.result.pageNumbers)
    }

    @Test
    fun failedPageContinuesAndIsCounted() {
        pages(3)
        fake.ocrTexts[0] = "a"
        fake.ocrErrors[1] = PdfError.Corrupt
        fake.ocrTexts[2] = "c"
        val vm = newVm()
        openReady(vm)
        val done = runToEnd(vm) as OcrState.Done
        assertEquals(listOf("a", "", "c"), done.result.pages)
        assertEquals(1, done.result.failedPages)
        assertEquals(listOf(0, 1, 2), ocrPages())
    }

    @Test
    fun singleTimeoutContinuesButTwoInARowStop() {
        pages(4)
        fake.ocrErrors[0] = PdfError.TimedOut
        fake.ocrTexts[1] = "ok"
        fake.ocrErrors[2] = PdfError.TimedOut
        val vm = newVm()
        openReady(vm)
        assertTrue(runToEnd(vm) is OcrState.Done)

        fake.ocrErrors[3] = PdfError.TimedOut
        fake.ocrCalls.clear()
        vm.retryFromDone()
        val stopped = runToEnd(vm) as OcrState.Failed
        assertEquals(PdfError.TimedOut, stopped.error)
        assertEquals(listOf(0, 1, 2, 3), ocrPages())
    }

    private fun OcrViewModel.retryFromDone() {
        reset()
        open(pdf())
        CoreTestSupport.idleUntil(message = "ready again") { state.value is OcrState.Ready }
    }

    @Test
    fun twoOutOfMemoryInARowStopAndCrashStopsAtOnce() {
        for ((errors, expected, calls) in listOf(
            Triple(mapOf(0 to PdfError.OutOfMemory, 1 to PdfError.OutOfMemory), PdfError.OutOfMemory, listOf(0, 1)),
            Triple(mapOf(1 to PdfError.EngineCrashed), PdfError.EngineCrashed, listOf(0, 1)),
            Triple(mapOf(0 to PdfError.EngineUnavailable), PdfError.EngineUnavailable, listOf(0)),
        )) {
            pages(3)
            fake.ocrErrors.clear()
            fake.ocrErrors.putAll(errors)
            fake.ocrCalls.clear()
            val vm = newVm()
            openReady(vm)
            // Standard: an Enhanced engine death after a read page ends the run with its pages
            // instead (enhancedFailureAfterAReadPageKeepsThePagesAndTheChoice).
            vm.setEngine(OcrEngineKind.TESSERACT)
            val s = runToEnd(vm) as OcrState.Failed
            assertEquals(expected, s.error)
            assertEquals(calls, ocrPages())
            vm.retry()
            assertTrue(vm.state.value is OcrState.Ready)
        }
    }

    @Test
    fun failedTextCallStillTriesRecognition() {
        pages(1)
        fake.readerTexts[0] = TestPageTexts.grid(longLine)
        (app as PdfUtilApp).engine = object : PdfEngine by fake, PdfPageRenderer by fake {
            override fun pageText(pdf: File, page: Int, out: File, job: JobControl): PdfPageText = PdfPageText.Err(PdfError.Corrupt)
            override fun pageText(pdf: File, page: Int, out: File, password: String?, job: JobControl): PdfPageText =
                PdfPageText.Err(PdfError.Corrupt)
        }
        val vm = newVm()
        openReady(vm)
        fake.ocrTexts[0] = "from ocr"
        val done = runToEnd(vm) as OcrState.Done
        assertEquals(listOf("from ocr"), done.result.pages)
    }

    @Test
    fun totalTextIsCappedAndTheRunStops() {
        pages(30)
        val big = "x".repeat(199_999) // the engine's limit per page is 200,000
        for (p in 0 until 30) fake.ocrTexts[p] = big
        val vm = newVm()
        openReady(vm)
        val done = runToEnd(vm) as OcrState.Done
        assertEquals(26, done.result.pages.size)
        assertEquals(ExtractLimits.MAX_TOTAL_CHARS, done.result.pages.sumOf { it.length })
        assertEquals(25, done.result.pages.last().length)
        assertTrue(done.result.textLeftOut)
        assertEquals((0 until 26).toList(), ocrPages())
    }

    @Test
    fun truncatedPageSaysTextWasLeftOut() {
        pages(1)
        fake.ocrTexts[0] = "cut"
        fake.ocrTruncated += 0
        val vm = newVm()
        openReady(vm)
        assertTrue((runToEnd(vm) as OcrState.Done).result.textLeftOut)
    }

    @Test
    fun cancelMidRunStopsTheEngineCallAndReturnsToReady() {
        pages(3)
        fake.ocrTexts[0] = "first"
        fake.ocrDelayMs[1] = 10_000
        val vm = newVm()
        openReady(vm)
        vm.setRange("1", "3")
        vm.run()
        CoreTestSupport.idleUntil(message = "page 2 started") { ocrPages().contains(1) }
        val t0 = System.currentTimeMillis()
        vm.cancel()
        assertEquals(OcrState.Ready("scan.pdf", 3, "1", "3", null), vm.state.value)
        // The engine call notices the cancel (it polls every 10 ms) long before its 10 s delay ends.
        runBlocking { kotlinx.coroutines.withContext(engineDispatcher) { } }
        assertTrue(System.currentTimeMillis() - t0 < 5_000)
        CoreTestSupport.idleUntil { true }
        assertEquals(listOf(0, 1), ocrPages())
        assertTrue(vm.state.value is OcrState.Ready)
    }

    @Test
    fun rangeValidation() {
        pages(10)
        val vm = newVm()
        val ready = openReady(vm)
        assertEquals("1", ready.from)
        assertEquals("10", ready.to)
        assertEquals(10, ready.rangePages)
        val cases = mapOf(
            ("" to "3") to RangeProblem.NOT_A_NUMBER,
            ("a" to "3") to RangeProblem.NOT_A_NUMBER,
            ("0" to "3") to RangeProblem.OUT_OF_RANGE,
            ("1" to "11") to RangeProblem.OUT_OF_RANGE,
            ("5" to "4") to RangeProblem.FROM_AFTER_TO,
            ("4" to "4") to null,
            (" 2 " to "9") to null,
        )
        for ((range, problem) in cases) {
            vm.setRange(range.first, range.second)
            assertEquals("$range", problem, (vm.state.value as OcrState.Ready).problem)
        }
        vm.setRange("5", "4")
        vm.run()
        assertTrue(vm.state.value is OcrState.Ready)
        vm.setRange("2", "9")
        assertEquals(8, (vm.state.value as OcrState.Ready).rangePages)
    }

    @Test
    fun passwordWrongThenRightAndCancelDiscards() {
        pages(1)
        fake.readerPassword = "secret"
        fake.ocrTexts[0] = "hello"
        val vm = newVm()
        vm.open(pdf("locked.pdf"))
        CoreTestSupport.idleUntil(message = "locked") { vm.state.value is OcrState.Locked }
        assertEquals("locked.pdf", (vm.state.value as OcrState.Locked).prompt.name)
        assertEquals(1, readerDirs().size)

        vm.unlock("nope")
        CoreTestSupport.idleUntil(message = "wrong") { (vm.state.value as? OcrState.Locked)?.prompt?.problem == PasswordProblem.WRONG }
        assertEquals(1, (vm.state.value as OcrState.Locked).prompt.attempt)

        vm.unlock("secret")
        CoreTestSupport.idleUntil(message = "open") { vm.state.value is OcrState.Ready }
        assertEquals("hello", (runToEnd(vm) as OcrState.Done).result.pages.single())

        vm.reset()
        CoreTestSupport.idleUntil(message = "closed") { readerDirs().isEmpty() }

        vm.open(pdf("locked.pdf"))
        CoreTestSupport.idleUntil(message = "locked again") { vm.state.value is OcrState.Locked }
        vm.cancelPassword()
        assertEquals(OcrState.Empty, vm.state.value)
        CoreTestSupport.idleUntil(message = "locked copy discarded") { readerDirs().isEmpty() }
    }

    @Test
    fun openingFailureIsShown() {
        fake.readerError = PdfError.Corrupt
        val vm = newVm()
        vm.open(pdf("bad.pdf"))
        CoreTestSupport.idleUntil { vm.state.value is OcrState.Failed }
        assertEquals(PdfError.Corrupt, (vm.state.value as OcrState.Failed).error)
        vm.retry()
        assertEquals(OcrState.Empty, vm.state.value)
        assertTrue(readerDirs().isEmpty())
    }

    private fun openInReader(): ReaderDocument = runBlocking {
        (reader.open(pdf("book.pdf")) as ReaderOpenResult.Opened).document
    }

    @Test
    fun borrowedReaderDocumentIsNeverClosed() {
        pages(2)
        fake.ocrTexts[0] = "zero"
        fake.ocrTexts[1] = "one"
        val doc = openInReader()
        val dirs = readerDirs()
        val vm = newVm()
        vm.useReaderDocument(doc)
        assertEquals(OcrState.Ready("book.pdf", 2, "1", "2", null), vm.state.value)
        assertSame(doc, vm.currentDocument)
        assertEquals(listOf("zero", "one"), (runToEnd(vm) as OcrState.Done).result.pages)
        assertEquals("not copied again", dirs, readerDirs())

        vm.reset() // "Extract from another PDF"
        assertNull(vm.currentDocument)
        store.clear()
        CoreTestSupport.idleUntil { true }
        assertEquals(dirs, readerDirs())
        assertTrue(dirs.single().resolve("document.pdf").isFile)
        reader.close(doc)
    }

    /**
     * The reader entry runs the same path: corrections use the anchors of the pages of that run
     * only. Page 1 holds doubtful "quimdle"; page 2 read "Quindle" clearly.
     */
    @Test
    fun readerRunCorrectsFromAnchorsOfItsOwnPagesOnly() {
        pages(2)
        val chars = "quimdle".mapIndexed { i, c ->
            if (i == 3) OcrChar("m", 0.3f, listOf(OcrAlternative("n", 0.6f))) else OcrChar(c.toString(), 0.99f, emptyList())
        }
        fake.ocrTexts[0] = "The quimdle ran"
        fake.ocrTexts[1] = "Quindle again"
        fake.ocrMarks[0] = listOf(OcrMark(4, 11, OcrMarkKind.DOUBTFUL, chars = chars))
        fake.ocrAnchors[1] = listOf("Quindle")
        val doc = openInReader()
        val vm = newVm()
        vm.useReaderDocument(doc)
        vm.setRange("1", "1")
        val single = (runToEnd(vm) as OcrState.Done).result
        assertEquals(listOf("The quimdle ran"), single.pages)
        assertEquals(OcrMarkKind.DOUBTFUL, single.marks[0].single().kind)
        vm.reset()
        vm.useReaderDocument(doc)
        val both = (runToEnd(vm) as OcrState.Done).result
        assertEquals(listOf("The quindle ran", "Quindle again"), both.pages)
        assertEquals(listOf(OcrMark(4, 11, OcrMarkKind.CORRECTED, original = "quimdle")), both.marks[0])
        assertEquals(listOf(OcrCorrector.Correction("quimdle", "quindle")), both.filtered.corrections)
        reader.close(doc)
    }

    @Test
    fun standaloneDocumentIsClosedOnClear() {
        pages(1)
        val vm = newVm()
        openReady(vm)
        assertEquals(1, readerDirs().size)
        store.clear()
        CoreTestSupport.idleUntil(message = "closed on clear") { readerDirs().isEmpty() }
    }

    // --- Show uncertain text ---

    private fun clipText(): String? =
        (app.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .primaryClip?.getItemAt(0)?.text?.toString()

    @Test
    fun bothVariantsAreKeptAndEqualPagesShareOneString() {
        pages(4)
        fake.readerTexts[0] = TestPageTexts.grid(longLine)
        fake.ocrTexts[1] = "Total due by Friday"
        fake.ocrFullTexts[1] = "Total due by Friday zq#~ vvlx"
        fake.ocrTexts[2] = "Plain words only"
        fake.ocrErrors[3] = PdfError.Corrupt
        val vm = newVm()
        openReady(vm)
        val done = runToEnd(vm) as OcrState.Done
        val r = done.result
        assertEquals(listOf(longLine, "Total due by Friday", "Plain words only", ""), r.pages)
        assertEquals(listOf(longLine, "Total due by Friday zq#~ vvlx", "Plain words only", ""), r.fullPages)
        assertSame("text layer page held once", r.pages[0], r.fullPages[0])
        assertSame("nothing left out: held once", r.pages[2], r.fullPages[2])
        assertTrue(r.hasUncertain)
        assertFalse("off by default", done.showUncertain)
        assertSame(r.filtered, done.shown)
    }

    @Test
    fun resultWithNothingLeftOutHasOneListAndNoSwitch() {
        pages(2)
        fake.ocrTexts[0] = "alpha"
        fake.ocrTexts[1] = "beta"
        val vm = newVm()
        openReady(vm)
        val done = runToEnd(vm) as OcrState.Done
        assertSame(done.result.pages, done.result.fullPages)
        assertSame(done.result.filtered, done.result.full)
        assertFalse(done.result.hasUncertain)
        vm.setShowUncertain(true)
        assertFalse("no switch to turn", (vm.state.value as OcrState.Done).showUncertain)
        vm.copy()
        val copied = vm.state.value as OcrState.Done
        assertTrue(copied.exportedFiltered && copied.exportedFull)
        assertFalse(copied.needsDiscardConfirm)
    }

    @Test
    fun countsFollowTheVariantAndOnlyUncertainTextIsSaid() {
        pages(3)
        fake.ocrTexts[0] = ""
        fake.ocrFullTexts[0] = "qx#zv"
        fake.ocrTexts[1] = ""
        fake.ocrFullTexts[1] = "wobble ~~"
        fake.ocrTexts[2] = "  "
        val vm = newVm()
        openReady(vm)
        val done = runToEnd(vm) as OcrState.Done
        assertEquals(0, done.shown.pagesWithText)
        assertTrue(done.shown.isBlank)
        assertTrue(done.onlyUncertainText)
        assertFalse("nothing on screen to lose", done.needsDiscardConfirm)
        vm.copy()
        assertEquals("actions stay off", null, clipText())

        vm.setShowUncertain(true)
        val on = vm.state.value as OcrState.Done
        assertEquals(2, on.shown.pagesWithText)
        assertFalse(on.onlyUncertainText)
        assertTrue(on.needsDiscardConfirm)
        vm.copy()
        assertEquals("qx#zv\n\nwobble ~~\n\n  ", clipText())
    }

    @Test
    fun capCountsTheFullVariant() {
        pages(30)
        val filtered = "x".repeat(100_000)
        val full = "x".repeat(199_999)
        for (p in 0 until 30) {
            fake.ocrTexts[p] = filtered
            fake.ocrFullTexts[p] = full
        }
        val vm = newVm()
        openReady(vm)
        val r = (runToEnd(vm) as OcrState.Done).result
        assertEquals(26, r.pages.size)
        assertEquals(26, r.fullPages.size)
        assertEquals(ExtractLimits.MAX_TOTAL_CHARS, r.fullPages.sumOf { it.length })
        assertEquals(25, r.fullPages.last().length)
        assertEquals(25 * 100_000 + 25, r.pages.sumOf { it.length })
        assertTrue(r.textLeftOut)
        assertEquals((0 until 26).toList(), ocrPages())
    }

    @Test
    fun toggleDoesNotRecogniseAgainAndResetsForANewRun() {
        pages(1)
        fake.ocrTexts[0] = "Signed below"
        fake.ocrFullTexts[0] = "Signed below ~lvq&"
        val vm = newVm()
        openReady(vm)
        runToEnd(vm)
        val calls = fake.ocrCalls.size
        vm.setShowUncertain(true)
        CoreTestSupport.idleUntil { true }
        val on = vm.state.value as OcrState.Done
        assertTrue(on.showUncertain)
        assertEquals("Signed below ~lvq&", on.shown.pages.single())
        vm.setShowUncertain(false)
        vm.setShowUncertain(true)
        CoreTestSupport.idleUntil { true }
        assertEquals("no new engine call", calls, fake.ocrCalls.size)

        vm.reset()
        openReady(vm)
        val again = runToEnd(vm) as OcrState.Done
        assertFalse("off again for a new run", again.showUncertain)
    }

    @Test
    fun discardIsAskedOnlyForAViewNotExported() {
        pages(1)
        fake.ocrTexts[0] = "Clear words"
        fake.ocrFullTexts[0] = "Clear words zx#q"
        val vm = newVm()
        openReady(vm)
        runToEnd(vm)
        fun s() = vm.state.value as OcrState.Done
        assertTrue(s().needsDiscardConfirm)
        vm.copy()
        assertEquals("Clear words", clipText())
        assertFalse("filtered view copied", s().needsDiscardConfirm)
        vm.setShowUncertain(true)
        assertTrue("full view not exported yet", s().needsDiscardConfirm)
        vm.setShowUncertain(false)
        assertFalse("back on the exported view", s().needsDiscardConfirm)
        vm.setShowUncertain(true)
        vm.copy()
        assertEquals("Clear words zx#q", clipText())
        assertFalse(s().needsDiscardConfirm)
        vm.setShowUncertain(false)
        assertFalse("both exported", s().needsDiscardConfirm)
    }

    @Test
    fun failedShareClearsOnlyTheViewThatWasShared() {
        pages(1)
        fake.ocrTexts[0] = "Clear words"
        fake.ocrFullTexts[0] = "Clear words zx#q"
        val vm = newVm()
        openReady(vm)
        runToEnd(vm)
        vm.copy() // filtered exported
        vm.setShowUncertain(true)
        vm.share()
        CoreTestSupport.idleUntil(message = "shared") { vm.busy.value == null && (vm.state.value as OcrState.Done).exportedFull }
        vm.shareFailed()
        val s = vm.state.value as OcrState.Done
        assertTrue(s.exportedFiltered)
        assertFalse(s.exportedFull)
    }

    @Test
    fun savedStateHoldsOnlyTheEngineNameNeverThePasswordOrText() {
        pages(1)
        fake.readerPassword = "secret-pw"
        fake.ocrTexts[0] = "private words"
        val saved = SavedStateHandle()
        val vm = newVm(saved)
        vm.open(pdf("locked.pdf"))
        CoreTestSupport.idleUntil(message = "locked") { vm.state.value is OcrState.Locked }
        vm.unlock("secret-pw")
        CoreTestSupport.idleUntil(message = "open") { vm.state.value is OcrState.Ready }
        vm.setEngine(OcrEngineKind.TESSERACT)
        assertEquals("private words", (runToEnd(vm) as OcrState.Done).result.pages.single())
        assertEquals(setOf("ocr_engine"), saved.keys())
        assertEquals("TESSERACT", saved.get<String>("ocr_engine"))
    }

    @Test
    fun theChosenEngineSurvivesARealRestore() {
        val restored = restoredAfterProcessDeath { vm ->
            assertEquals(OcrEngineKind.PADDLE, vm.engine.value)
            vm.setEngine(OcrEngineKind.TESSERACT)
        }
        assertEquals(OcrEngineKind.TESSERACT, restored.engine.value)
        assertEquals("the text and document are not restored", OcrState.Empty, restored.state.value)
        // And back: Enhanced chosen by hand is restored as Enhanced.
        val again = restoredAfterProcessDeath { vm -> vm.setEngine(OcrEngineKind.PADDLE) }
        assertEquals(OcrEngineKind.PADDLE, again.engine.value)
    }

    @Test
    fun theStandardSelectionAfterAnEnhancedFailureSurvivesARealRestore() {
        pages(1)
        fake.ocrErrors[0] = PdfError.EngineCrashed
        val restored = restoredAfterProcessDeath { vm ->
            openReady(vm)
            val failed = runToEnd(vm) as OcrState.Failed
            assertTrue(failed.offerStandard)
            assertEquals(OcrEngineKind.TESSERACT, vm.engine.value)
            vm.reset()
        }
        assertEquals(OcrEngineKind.TESSERACT, restored.engine.value)
        fake.ocrErrors.clear()
    }

    @Test
    fun enhancedEngineDeathOffersStandardAndTheOfferRunsStandardOnTheSameRange() {
        pages(3)
        for (p in 0 until 3) fake.ocrTexts[p] = "p$p"
        fake.ocrErrors[1] = PdfError.EngineCrashed
        val vm = newVm()
        openReady(vm)
        vm.setRange("2", "3")
        val failed = runToEnd(vm) as OcrState.Failed
        assertEquals(PdfError.EngineCrashed, failed.error)
        assertTrue("the offer", failed.offerStandard)
        assertEquals("the selection is Standard now", OcrEngineKind.TESSERACT, vm.engine.value)
        assertEquals(listOf(OcrEngineKind.PADDLE), fake.ocrEngines)

        fake.ocrErrors.clear()
        fake.ocrEngines.clear()
        fake.ocrCalls.clear()
        vm.tryStandardEngine()
        CoreTestSupport.idleUntil(message = "standard run ends") { vm.state.value !is OcrState.Running }
        val done = vm.state.value as OcrState.Done
        assertEquals(OcrEngineKind.TESSERACT, done.engine)
        assertEquals(listOf(OcrEngineKind.TESSERACT, OcrEngineKind.TESSERACT), fake.ocrEngines)
        assertEquals("same range", listOf(1, 2), ocrPages())
        assertEquals(listOf("p1", "p2"), done.result.pages)

        // The user can still choose Enhanced by hand.
        vm.reset()
        openReady(vm)
        assertEquals("still Standard on the next PDF", OcrEngineKind.TESSERACT, vm.engine.value)
        vm.setEngine(OcrEngineKind.PADDLE)
        fake.ocrEngines.clear()
        assertEquals(OcrEngineKind.PADDLE, (runToEnd(vm) as OcrState.Done).engine)
        assertEquals(List(3) { OcrEngineKind.PADDLE }, fake.ocrEngines)
    }

    @Test
    fun enhancedLoadFailuresStopTheRunAndOfferStandard() {
        for (error in listOf(
            // As it arrives from the engine process (EngineWire carries the kind and rebuilds the exception).
            wire(PdfError.Io(OcrEngineLoadException("Enhanced OCR models could not be loaded"))),
            wire(PdfError.Io(OcrEngineLoadException("no recogniser for paddle"))),
            // From an engine in this process.
            PdfError.Io(OcrEngineLoadException("Enhanced OCR runtime could not be loaded", UnsatisfiedLinkError("no libonnxruntime"))),
            PdfError.NotImplemented,
            PdfError.EngineCrashed,
        )) {
            pages(3)
            fake.ocrErrors.clear()
            fake.ocrErrors[0] = error
            fake.ocrCalls.clear()
            val vm = newVm()
            openReady(vm)
            val failed = runToEnd(vm) as? OcrState.Failed ?: throw AssertionError("$error: not Failed but ${vm.state.value}")
            assertTrue("$error", failed.offerStandard)
            assertEquals("$error: stopped at the first page", listOf(0), ocrPages())
            assertEquals(OcrEngineKind.TESSERACT, vm.engine.value)
        }
        fake.ocrErrors.clear()
    }

    @Test
    fun failuresThatAreNotAboutEnhancedOfferNothing() {
        // Stopping errors: the run stops, but Enhanced is not blamed.
        for (error in listOf(PdfError.Cancelled, PdfError.EngineUnavailable)) {
            pages(1)
            fake.ocrErrors.clear()
            fake.ocrErrors[0] = error
            val vm = newVm()
            openReady(vm)
            val failed = runToEnd(vm) as OcrState.Failed
            assertEquals(error, failed.error)
            assertFalse("$error", failed.offerStandard)
            assertEquals("$error", OcrEngineKind.PADDLE, vm.engine.value)
            vm.tryStandardEngine() // no offer: ignored
            assertSame(failed, vm.state.value)
        }
        // Per-page errors that fail the same on both engines: the run ends with pages not read.
        // Also linkage errors and UnsupportedOperationException not raised by the Enhanced
        // recogniser's load (a render-side failure), and an allocation failure (out of memory) (FR-4, FR-5).
        for (error in listOf(
            PdfError.WrongPassword, PdfError.Corrupt, PdfError.Io(IOException("disk full")), PdfError.Io(IOException("java.io.IOException: read failed")),
            PdfError.Io(UnsatisfiedLinkError("dlopen failed: libmupdf_java.so")),
            PdfError.Io(NoClassDefFoundError("com/artifex/mupdf/fitz/Page")),
            PdfError.Io(UnsupportedOperationException("read-only")),
            wire(PdfError.Io(UnsatisfiedLinkError("dlopen failed: libmupdf_java.so"))),
            wire(PdfError.Io(UnsupportedOperationException())),
            PdfError.Io(IOException("app.venkat.offkit.engine.OcrEngineLoadException: no kind sent")),
            PdfError.OutOfMemory,
        )) {
            pages(1)
            fake.ocrErrors.clear()
            fake.ocrErrors[0] = error
            val vm = newVm()
            openReady(vm)
            val done = runToEnd(vm) as? OcrState.Done ?: throw AssertionError("$error: ${vm.state.value}")
            assertEquals(1, done.result.failedPages)
            assertEquals("$error", OcrEngineKind.PADDLE, vm.engine.value)
        }
        fake.ocrErrors.clear()
        // A PDF that cannot be opened.
        fake.readerError = PdfError.Corrupt
        val vm = newVm()
        vm.open(pdf("bad.pdf"))
        CoreTestSupport.idleUntil { vm.state.value is OcrState.Failed }
        assertFalse((vm.state.value as OcrState.Failed).offerStandard)
        assertEquals(OcrEngineKind.PADDLE, vm.engine.value)
        fake.readerError = null
        // The user's cancel.
        pages(1)
        fake.ocrDelayMs[0] = 5_000L
        val running = newVm()
        openReady(running)
        running.run()
        CoreTestSupport.idleUntil(message = "ocr starts") { fake.ocrCalls.isNotEmpty() }
        running.cancel()
        assertTrue(running.state.value is OcrState.Ready)
        assertEquals(OcrEngineKind.PADDLE, running.engine.value)
        fake.ocrDelayMs.clear()
    }

    /** [e] as it arrives from the engine process. */
    private fun wire(e: PdfError): PdfError =
        (EngineWire.decodeOcr(EngineWire.encodeOcr(PdfOcrText.Err(e))) as PdfOcrText.Err).error

    @Test
    fun enhancedFailureAfterAReadPageKeepsThePagesAndTheChoice() {
        // FR-4: Enhanced read page 0, so it runs on this device; a load failure or an engine death
        // on a later page is an ordinary failure: the run ends with the pages read so far.
        for (error in listOf(
            PdfError.EngineCrashed,
            PdfError.Io(OcrEngineLoadException("Enhanced OCR models could not be loaded")),
            wire(PdfError.Io(OcrEngineLoadException("Enhanced OCR models could not be loaded"))),
            PdfError.NotImplemented,
        )) {
            pages(4)
            for (p in 0 until 4) fake.ocrTexts[p] = "p$p"
            fake.ocrErrors.clear()
            fake.ocrErrors[1] = error
            fake.ocrCalls.clear()
            val vm = newVm()
            openReady(vm)
            val done = runToEnd(vm) as? OcrState.Done ?: throw AssertionError("$error: not Done but ${vm.state.value}")
            assertEquals("$error", listOf("p0", ""), done.result.pages)
            assertEquals("$error", listOf(1, 2), done.result.pageNumbers)
            assertEquals("$error", 1, done.result.failedPages)
            assertTrue("$error: pages 3 and 4 were not read", done.result.textLeftOut)
            assertEquals("$error: stopped at the failing page", listOf(0, 1), ocrPages())
            assertEquals("$error", OcrEngineKind.PADDLE, done.engine)
            assertEquals("$error: the choice is unchanged", OcrEngineKind.PADDLE, vm.engine.value)
            vm.tryStandardEngine() // no offer: ignored
            assertTrue(vm.state.value is OcrState.Done)
        }
        // On the last page: nothing else was left out.
        pages(2)
        fake.ocrErrors.clear()
        fake.ocrErrors[1] = PdfError.EngineCrashed
        val vm = newVm()
        openReady(vm)
        val done = runToEnd(vm) as OcrState.Done
        assertEquals(listOf("p0", ""), done.result.pages)
        assertFalse(done.result.textLeftOut)
        assertEquals(OcrEngineKind.PADDLE, vm.engine.value)
        fake.ocrErrors.clear()
    }

    @Test
    fun aTextLayerPageDoesNotCountAsAnEnhancedPageRead() {
        // Page 0 has a text layer (no recognition); Enhanced dies on page 1, its first page: offer.
        pages(2)
        fake.readerTexts[0] = TestPageTexts.grid(longLine)
        fake.ocrErrors[1] = PdfError.EngineCrashed
        val vm = newVm()
        openReady(vm)
        val failed = runToEnd(vm) as OcrState.Failed
        assertTrue(failed.offerStandard)
        assertEquals(OcrEngineKind.TESSERACT, vm.engine.value)
        fake.ocrErrors.clear()
    }

    @Test
    fun aStandardFailureDoesNotSuggestEnhanced() {
        pages(2)
        fake.ocrErrors[0] = PdfError.EngineCrashed
        val vm = newVm()
        openReady(vm)
        vm.setEngine(OcrEngineKind.TESSERACT)
        val failed = runToEnd(vm) as OcrState.Failed
        assertEquals(PdfError.EngineCrashed, failed.error)
        assertFalse(failed.offerStandard)
        assertEquals(OcrEngineKind.TESSERACT, vm.engine.value)
        // A Standard recogniser that is missing fails its pages, as before; it does not stop the run.
        fake.ocrErrors.clear()
        fake.ocrUnsupported.add(OcrEngineKind.TESSERACT)
        vm.retry()
        val done = runToEnd(vm) as OcrState.Done
        assertEquals(2, done.result.failedPages)
        assertEquals(OcrEngineKind.TESSERACT, vm.engine.value)
        fake.ocrUnsupported.clear()
    }

    @Test
    fun defaultEngineIsEnhancedAndChoosingSendsItToTheReader() {
        pages(2)
        fake.ocrTexts[0] = "zero"
        fake.ocrTexts[1] = "one"
        val vm = newVm()
        assertEquals(OcrEngineKind.PADDLE, vm.engine.value)
        openReady(vm)
        val first = runToEnd(vm) as OcrState.Done
        assertEquals(OcrEngineKind.PADDLE, first.engine)
        assertTrue(first.result.recognised)
        assertEquals(listOf(OcrEngineKind.PADDLE, OcrEngineKind.PADDLE), fake.ocrEngines)

        // Chosen on Ready, kept for the next PDF.
        fake.ocrUnsupported.clear()
        fake.ocrEngines.clear()
        openReady(vm, "other.pdf")
        vm.setEngine(OcrEngineKind.TESSERACT)
        assertEquals(OcrEngineKind.TESSERACT, vm.engine.value)
        val second = runToEnd(vm) as OcrState.Done
        assertEquals(OcrEngineKind.TESSERACT, second.engine)
        assertEquals(listOf("zero", "one"), second.result.pages)
        assertEquals(listOf(OcrEngineKind.TESSERACT, OcrEngineKind.TESSERACT), fake.ocrEngines)
        openReady(vm, "third.pdf")
        assertEquals("kept for the next PDF", OcrEngineKind.TESSERACT, vm.engine.value)
    }

    @Test
    fun aRunStartedWithoutTouchingTheChoicePassesEnhancedToTheReader() {
        // A fresh ViewModel with an empty saved state (a first start): nothing calls setEngine.
        // A restore from saved state is theChosenEngineSurvivesARealRestore.
        pages(3)
        for (p in 0 until 3) fake.ocrTexts[p] = "p$p"
        val vm = newVm()
        openReady(vm)
        val done = runToEnd(vm) as OcrState.Done
        assertEquals(listOf(0, 1, 2), ocrPages())
        assertEquals(listOf(OcrEngineKind.PADDLE, OcrEngineKind.PADDLE, OcrEngineKind.PADDLE), fake.ocrEngines)
        assertEquals(OcrEngineKind.PADDLE, done.engine)
        assertEquals(listOf("p0", "p1", "p2"), done.result.pages)
    }

    @Test
    fun anEnhancedEngineThatCannotLoadStopsAtItsFirstRecognisedPageAndStandardThenReadsAll() {
        pages(2)
        fake.readerTexts[0] = TestPageTexts.grid(longLine)
        fake.ocrTexts[1] = "scan"
        val vm = newVm()
        openReady(vm)
        vm.setEngine(OcrEngineKind.PADDLE)
        fake.ocrUnsupported.add(OcrEngineKind.PADDLE)
        // The fake answers Paddle as an engine whose models cannot be loaded: Err(Io(UnsupportedOperationException)).
        val failed = runToEnd(vm) as OcrState.Failed
        assertTrue(failed.offerStandard)
        assertEquals(listOf(OcrEngineKind.PADDLE), fake.ocrEngines)
        // Standard works afterwards.
        vm.tryStandardEngine()
        CoreTestSupport.idleUntil(message = "rerun ends") { vm.state.value !is OcrState.Running }
        val again = vm.state.value as OcrState.Done
        assertEquals(listOf(longLine, "scan"), again.result.pages)
        assertEquals(0, again.result.failedPages)
        assertEquals(OcrEngineKind.TESSERACT, again.engine)
    }

    @Test
    fun tryOtherEngineRerunsTheSameRangeWithTheOtherEngine() {
        pages(4)
        for (p in 0 until 4) fake.ocrTexts[p] = "p$p"
        fake.ocrUnsupported.clear()
        val vm = newVm()
        openReady(vm)
        vm.setRange("2", "3")
        val first = runToEnd(vm) as OcrState.Done
        assertEquals(listOf("p1", "p2"), first.result.pages)
        fake.ocrCalls.clear()
        fake.ocrEngines.clear()
        vm.tryOtherEngine()
        CoreTestSupport.idleUntil(message = "rerun ends") { vm.state.value !is OcrState.Running }
        val second = vm.state.value as OcrState.Done
        assertEquals(OcrEngineKind.TESSERACT, second.engine)
        assertEquals(OcrEngineKind.TESSERACT, vm.engine.value)
        assertEquals(listOf(1, 2), ocrPages())
        assertEquals(listOf(OcrEngineKind.TESSERACT, OcrEngineKind.TESSERACT), fake.ocrEngines)
        // A new result: nothing exported, so leaving it asks again.
        assertTrue(second.needsDiscardConfirm)
        vm.tryOtherEngine()
        CoreTestSupport.idleUntil(message = "rerun ends") { vm.state.value !is OcrState.Running }
        assertEquals(OcrEngineKind.PADDLE, (vm.state.value as OcrState.Done).engine)
    }

    @Test
    fun engineCannotChangeWhileRunningAndTryOtherIsIgnoredOutsideDone() {
        pages(1)
        fake.ocrDelayMs[0] = 5_000L
        val vm = newVm()
        openReady(vm)
        vm.tryOtherEngine() // Ready: ignored
        assertTrue(vm.state.value is OcrState.Ready)
        assertEquals(OcrEngineKind.PADDLE, vm.engine.value)
        vm.run()
        CoreTestSupport.idleUntil(message = "ocr starts") { fake.ocrCalls.isNotEmpty() }
        vm.setEngine(OcrEngineKind.TESSERACT)
        assertEquals(OcrEngineKind.PADDLE, vm.engine.value)
        vm.cancel()
        vm.setEngine(OcrEngineKind.TESSERACT)
        assertEquals(OcrEngineKind.TESSERACT, vm.engine.value)
    }

    @Test
    fun textLayerOnlyResultIsNotMarkedRecognised() {
        pages(1)
        fake.readerTexts[0] = TestPageTexts.grid(longLine)
        val vm = newVm()
        openReady(vm)
        val done = runToEnd(vm) as OcrState.Done
        assertFalse(done.result.recognised)
        assertTrue(fake.ocrCalls.isEmpty())
    }

    @Test
    fun readerDocumentRunsWithTheChosenEngine() {
        pages(1)
        fake.ocrTexts[0] = "zero"
        fake.ocrUnsupported.clear()
        val doc = openInReader()
        val vm = newVm()
        vm.useReaderDocument(doc)
        vm.setEngine(OcrEngineKind.TESSERACT)
        assertEquals(OcrEngineKind.TESSERACT, (runToEnd(vm) as OcrState.Done).engine)
        assertEquals(listOf(OcrEngineKind.TESSERACT), fake.ocrEngines)
        vm.reset()
        reader.close(doc)
    }
}
