package app.venkat.offkit.properties.ocr

import android.app.Application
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
import app.venkat.offkit.engine.CtcEvidence
import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.OcrEngineLoadException
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfOcrText
import app.venkat.offkit.engine.remote.EngineWire
import app.venkat.offkit.feature.ocr.OcrState
import app.venkat.offkit.feature.ocr.OcrViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.SplittableRandom
import java.util.concurrent.Executors

/** Properties of the OCR reply on the wire (FR-1) and of an OCR run's engine fallback (FR-4). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OcrReplyPropertiesTest {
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
        engineDispatcher = Executors.newSingleThreadExecutor { Thread(it, "engine-prop") }.asCoroutineDispatcher()
        reader = PdfReader(app, PdfJobs(app, engineDispatcher, Dispatchers.IO, Dispatchers.Main))
    }

    @After
    fun tearDown() {
        store.clear()
        engineDispatcher.close()
    }

    private fun evidence(r: SplittableRandom): CtcEvidence {
        val labels = "abcdefgh"
        val steps = r.between(1, if (r.chance(0.1)) CtcEvidence.MAX_STEPS else 40)
        val data = ByteArray(steps * CtcEvidence.STEP_BYTES)
        for (i in data.indices step 2) {
            data[i] = (if (r.chance(0.2)) CtcEvidence.EMPTY else r.nextInt(labels.length + 1)).toByte()
            data[i + 1] = r.nextInt(256).toByte()
        }
        return CtcEvidence.of(labels, data)!!
    }

    private fun marks(r: SplittableRandom, units: Int): List<OcrMark> {
        val out = ArrayList<OcrMark>()
        var at = 0
        val n = r.pick(listOf(0, r.between(0, 50), r.between(0, OcrLimits.MAX_MARKS)))
        while (out.size < n) {
            val len = r.between(1, 64)
            if (at + len > units) break
            out += if (r.chance(0.1)) OcrMark(at, at + len, OcrMarkKind.CORRECTED, original = "x".repeat(len))
            else OcrMark(at, at + len, OcrMarkKind.DOUBTFUL, ctc = if (r.chance(0.6)) evidence(r) else null)
            at += len + 1
        }
        return out
    }

    data class Reply(val ok: PdfOcrText.Ok) {
        override fun toString() = "Ok(units=${ok.units}, fullUnits=${ok.fullUnits}, marks=${ok.marks.size}, fullMarks=${ok.fullMarks.size}, " +
            "evidence=${(ok.marks + ok.fullMarks).sumOf { it.ctc?.byteSize ?: 0 }} B, anchors=${ok.anchors.size})"
    }

    private fun key(m: OcrMark) = listOf(m.start, m.end, m.kind, m.original)

    @Test
    fun everyReplyFitsTheBudgetAndOnlyDropsAdvisoryData() = Prop.forAll(
        "EngineWire.encodeOcr: parcel <= MAX_REPLY_BYTES; units/truncated exact; marks, evidence and anchors only dropped, never changed (FR-1)",
        cases = 60,
        gen = { r ->
            val full = r.between(0, OcrLimits.MAX_UNITS)
            val units = r.between(0, full)
            val anchors = List(r.pick(listOf(0, r.between(0, 300), OcrLimits.MAX_ANCHORS))) { i ->
                val len = r.between(4, OcrLimits.MAX_ANCHOR_UNITS)
                String(CharArray(len) { k -> 'a' + ((i * 7 + k * 13 + len) % 26) }) + i.toString(26).map { 'a' + it.digitToInt(26) }.joinToString("")
            }.filter { it.length <= OcrLimits.MAX_ANCHOR_UNITS }.distinct()
            val ms = marks(r, units)
            Reply(PdfOcrText.Ok(units, full, r.chance(0.3), ms, if (r.chance(0.3)) ms else marks(r, full), anchors))
        },
    ) { (ok) ->
        val b = EngineWire.encodeOcr(ok)
        val size = EngineWire.parcelSize(b)
        ensure(size <= OcrLimits.MAX_REPLY_BYTES) { "reply of $size bytes" }
        val got = EngineWire.decodeOcr(b) as PdfOcrText.Ok
        ensure(got.units == ok.units && got.fullUnits == ok.fullUnits && got.truncated == ok.truncated) { "units changed: $got" }
        ensure(ok.anchors.take(got.anchors.size) == got.anchors) { "anchors are not a prefix of the sent ones" }
        for ((sent, back) in listOf(ok.marks to got.marks, ok.fullMarks to got.fullMarks)) {
            val sentKeys = sent.associateBy(::key)
            for (m in back) {
                val s = sentKeys[key(m)] ?: throw AssertionError("mark $m was never sent")
                ensure(m.ctc == null || m.ctc == s.ctc) { "evidence of $m changed" }
            }
        }
    }

    private val longLine = "The quick brown fox jumps over the lazy dog again and again and again"

    private fun newVm(): OcrViewModel = ViewModelProvider(
        store,
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = OcrViewModel(app, reader, SavedStateHandle()) as T
        },
    )["ocr-${System.nanoTime()}", OcrViewModel::class.java]

    /** A page of a run: its own text layer, read fine, an ordinary failure, or "Enhanced cannot run". */
    enum class Page { LAYER, OK, FAIL, CANNOT_RUN }

    @Test
    fun aCannotRunFailureOffersStandardOnlyBeforeAnEnhancedPageWasRead() = Prop.forAll(
        "Enhanced run, any page outcomes: 'cannot run' before any recognised page -> Failed, offer, choice Standard; " +
            "after one -> Done with the pages read, choice kept, nothing read past it (FR-4)",
        cases = 40,
        gen = { r -> List(r.between(1, 5)) { r.pick(Page.entries) } to r.nextInt(3) },
        shrink = { (ps, k) -> Prop.shrinkList(ps).filter { it.isNotEmpty() }.map { it to k } },
    ) { (pages, kind) ->
        fake.readerPages = List(pages.size) { PageDims(595f, 842f) }
        fake.readerTexts.clear(); fake.ocrTexts.clear(); fake.ocrErrors.clear(); fake.ocrCalls.clear()
        val cannot = listOf(PdfError.EngineCrashed, PdfError.NotImplemented, PdfError.Io(OcrEngineLoadException("load")))[kind]
        for ((i, p) in pages.withIndex()) when (p) {
            Page.LAYER -> fake.readerTexts[i] = TestPageTexts.grid(longLine)
            Page.OK -> fake.ocrTexts[i] = "p$i"
            Page.FAIL -> fake.ocrErrors[i] = PdfError.Io(IOException("page"))
            Page.CANNOT_RUN -> fake.ocrErrors[i] = cannot
        }
        val vm = newVm()
        vm.open(CoreTestSupport.contentUri(app, "scan.pdf", "%PDF-1.7".toByteArray()))
        CoreTestSupport.idleUntil(message = "ready") { vm.state.value !is OcrState.Opening }
        ensure(vm.engine.value == OcrEngineKind.PADDLE) { "default engine ${vm.engine.value}" }
        vm.run()
        CoreTestSupport.idleUntil(message = "run ends") { vm.state.value !is OcrState.Running }
        val stop = pages.indexOf(Page.CANNOT_RUN)
        val readBefore = stop > 0 && pages.subList(0, stop).contains(Page.OK)
        val s = vm.state.value
        val recognisedUpTo = pages.withIndex().filter { it.value != Page.LAYER && (stop < 0 || it.index <= stop) }.map { it.index }
        ensure(fake.ocrCalls.map { it.second } == recognisedUpTo) { "recognised ${fake.ocrCalls.map { it.second }}, expected $recognisedUpTo" }
        when {
            stop < 0 -> ensure(s is OcrState.Done && vm.engine.value == OcrEngineKind.PADDLE) { "no cannot-run page: $s" }
            !readBefore -> ensure(s is OcrState.Failed && s.offerStandard && vm.engine.value == OcrEngineKind.TESSERACT) { "$s, engine ${vm.engine.value}" }
            else -> {
                ensure(s is OcrState.Done && vm.engine.value == OcrEngineKind.PADDLE) { "$s, engine ${vm.engine.value}" }
                val done = s as OcrState.Done
                ensure(done.result.pageNumbers == (1..stop + 1).toList()) { "pages ${done.result.pageNumbers}" }
                ensure(done.result.textLeftOut == (stop < pages.size - 1)) { "textLeftOut ${done.result.textLeftOut}" }
                ensure(done.result.failedPages == pages.subList(0, stop + 1).count { it == Page.FAIL || it == Page.CANNOT_RUN }) { "failedPages ${done.result.failedPages}" }
            }
        }
    }
}
