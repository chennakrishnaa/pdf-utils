package app.venkat.offkit.invariants.ui

import android.app.Application
import kotlinx.coroutines.job
import androidx.lifecycle.viewModelScope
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
import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.feature.ocr.OcrState
import app.venkat.offkit.feature.ocr.OcrViewModel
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
import java.util.Random
import java.util.concurrent.Executors

/**
 * I2-26: ties proofs/ui-feature/ocr_model.py to the real [OcrViewModel] (+ PdfReader, fake engine).
 * A Kotlin port of the model's transition function predicts the observable state (phase, chosen
 * engine, offerStandard, Done.engine, failed pages) after every event, and the real ViewModel must
 * match it. A run may end before the next event (the fake engine is fast; the main looper may run
 * its completion), so when the model says Running and the real run has ended, the model takes its
 * completion step first (the model allows both orders of "complete" and the next event).
 * Sequences, for each of the 6 engine scenarios (3 here, 3 in the subclass): RUN, SETTLE then every
 * pair of events (exhaustive, 6 x 64), and 2 x 30 seeded random sequences of length 6 (sampled).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
open class OcrRunInvariantsTest {
    enum class Ev { SET_T, SET_P, RUN, CANCEL, RETRY, TRY_STANDARD, TRY_OTHER, SETTLE }
    data class Scenario(val unsupportedP: Boolean, val pageErr: String?)

    /** Model state (ocr_model.py `S`, without the scenario). */
    data class M(
        val phase: String, val choice: Char, val runKind: Char? = null, val outcome: List<Any>? = null,
        val doneEngine: Char? = null, val failed: Int? = null, val offer: Boolean = false,
    ) {
        fun observed() = listOf(phase, choice, offer, doneEngine, failed)
    }

    private fun extract(kind: Char, sc: Scenario): List<Any> {
        var enhancedRead = false
        var lastError: String? = null
        var failed = 0
        for (page in 0..1) {
            val e = when {
                kind == 'P' && sc.unsupportedP -> "LOAD"
                sc.pageErr == "crash2" && page == 1 -> "CRASH"
                sc.pageErr == "timeout" -> "TIMEOUT"
                else -> null
            }
            if (e == null) { if (kind == 'P') enhancedRead = true; lastError = null; continue }
            val repeated = e == "TIMEOUT" && lastError == "TIMEOUT"
            val cannotRun = kind == 'P' && (e == "CRASH" || e == "LOAD")
            if (cannotRun && enhancedRead) return listOf("Finished", failed + 1)
            if (e == "CRASH" || repeated || cannotRun) return listOf("Stopped", cannotRun)
            lastError = e
            failed++
        }
        return listOf("Finished", failed)
    }

    private fun start(s: M, choice: Char, sc: Scenario) = M("Running", choice, choice, extract(choice, sc))
    private fun ready(s: M) = M("Ready", s.choice)

    private fun step(s: M, ev: Ev, sc: Scenario): M = when (ev) {
        Ev.SET_T -> if (s.phase != "Running") s.copy(choice = 'T') else s
        Ev.SET_P -> if (s.phase != "Running") s.copy(choice = 'P') else s
        Ev.RUN -> if (s.phase == "Ready") start(s, s.choice, sc) else s
        Ev.CANCEL -> if (s.phase == "Running") ready(s) else s
        Ev.RETRY -> if (s.phase == "Failed") ready(s) else s
        Ev.TRY_STANDARD -> if (s.phase == "Failed" && s.offer) start(s, 'T', sc) else s
        Ev.TRY_OTHER -> if (s.phase == "Done") start(s, if (s.doneEngine == 'T') 'P' else 'T', sc) else s
        Ev.SETTLE -> if (s.phase != "Running") s else s.outcome!!.let { o ->
            if (o[0] == "Finished") M("Done", s.choice, s.runKind, null, s.runKind, o[1] as Int)
            else M("Failed", if (o[1] as Boolean) 'T' else s.choice, s.runKind, null, null, null, o[1] as Boolean)
        }
    }

    private lateinit var app: Application
    private lateinit var fake: FakePdfEngine
    private lateinit var engineDispatcher: ExecutorCoroutineDispatcher
    private lateinit var reader: PdfReader
    private val store = ViewModelStore()
    private var files = 0
    private val longLine = "The quick brown fox jumps over the lazy dog again and again and again"

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        fake = FakePdfEngine()
        fake.readerPages = List(2) { PageDims(595f, 842f) }
        (app as PdfUtilApp).engine = fake
        engineDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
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

    private fun observed(vm: OcrViewModel): List<Any?> {
        val s = vm.state.value
        val choice = if (vm.engine.value == OcrEngineKind.PADDLE) 'P' else 'T'
        return when (s) {
            is OcrState.Ready -> listOf("Ready", choice, false, null, null)
            is OcrState.Running -> listOf("Running", choice, false, null, null)
            is OcrState.Done -> listOf("Done", choice, false, if (s.engine == OcrEngineKind.PADDLE) 'P' else 'T', s.result.failedPages)
            is OcrState.Failed -> listOf("Failed", choice, s.offerStandard, null, null)
            else -> listOf(s.toString(), choice, false, null, null)
        }
    }

    private val seenOffer = HashSet<Scenario>()

    private fun runSequence(sc: Scenario, events: List<Ev>) {
        fake.ocrUnsupported.clear(); fake.ocrErrors.clear(); fake.ocrTexts.clear()
        fake.ocrTexts[0] = longLine; fake.ocrTexts[1] = longLine
        if (sc.unsupportedP) fake.ocrUnsupported += OcrEngineKind.PADDLE
        when (sc.pageErr) {
            "crash2" -> fake.ocrErrors[1] = PdfError.EngineCrashed
            "timeout" -> { fake.ocrErrors[0] = PdfError.TimedOut; fake.ocrErrors[1] = PdfError.TimedOut }
        }
        val vm = newVm()
        vm.open(CoreTestSupport.contentUri(app, "o${files++}.pdf", "%PDF-1.7".toByteArray()))
        CoreTestSupport.idleUntil(message = "ready") { vm.state.value !is OcrState.Opening }
        var m = M("Ready", if (vm.engine.value == OcrEngineKind.PADDLE) 'P' else 'T')
        assertEquals("$sc start", m.observed(), observed(vm))
        for ((i, ev) in events.withIndex()) {
            when (ev) {
                Ev.SET_T -> vm.setEngine(OcrEngineKind.TESSERACT)
                Ev.SET_P -> vm.setEngine(OcrEngineKind.PADDLE)
                Ev.RUN -> vm.run()
                Ev.CANCEL -> vm.cancel()
                Ev.RETRY -> vm.retry()
                Ev.TRY_STANDARD -> vm.tryStandardEngine()
                Ev.TRY_OTHER -> vm.tryOtherEngine()
                Ev.SETTLE -> CoreTestSupport.idleUntil(message = "$sc $events settle") { vm.state.value !is OcrState.Running }
            }
            m = step(m, ev, sc)
            // A run may already have ended (the fake engine is fast): the model then takes its completion step.
            if (m.phase == "Running" && vm.state.value !is OcrState.Running) m = step(m, Ev.SETTLE, sc)
            assertEquals("$sc $events after $i $ev", m.observed(), observed(vm))
            if (m.offer) seenOffer += sc
        }
        // O4: a cancelled run never lands later.
        CoreTestSupport.idleUntil(message = "end") { vm.state.value !is OcrState.Running }
        // Wait until every coroutine of the ViewModel (a cancelled run still unwinding included) has
        // completed: after that nothing can land, so the snapshot below is final.
        CoreTestSupport.idleUntil(message = "$sc $events all runs completed") {
            vm.viewModelScope.coroutineContext.job.children.all { it.isCompleted }
        }
        if (m.phase != "Running") assertEquals("$sc $events late result", m.observed(), observed(vm))
        vm.reset()
    }

    /** Enhanced loads (this class) or not ([OcrRunInvariantsUnsupportedTest]): split to keep each class under ~20 s. */
    protected open val unsupportedP = false
    private val scenarios get() = listOf(null, "crash2", "timeout").map { Scenario(unsupportedP, it) }

    @Test
    fun i2_26_everyPairAfterARunMatchesTheModel() {
        for (sc in scenarios) for (a in Ev.entries) for (b in Ev.entries) runSequence(sc, listOf(Ev.RUN, Ev.SETTLE, a, b))
        // offerStandard needs an Enhanced engine that cannot load: every such scenario reaches it.
        assertEquals("offerStandard reached in $seenOffer", if (unsupportedP) 3 else 0, seenOffer.size)
    }

    @Test
    fun i2_26_sampledSequencesMatchTheModel() {
        val r = Random(2626)
        repeat(30) { runSequence(scenarios[r.nextInt(scenarios.size)], List(6) { Ev.entries[r.nextInt(Ev.entries.size)] }) }
    }
}

/** The three scenarios in which the Enhanced engine cannot load (the fallback offer). */
class OcrRunInvariantsUnsupportedTest : OcrRunInvariantsTest() {
    override val unsupportedP = true
}
