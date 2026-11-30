package app.venkat.offkit.properties.ocr

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.PdfUtilApp
import app.venkat.offkit.core.CoreTestSupport
import app.venkat.offkit.core.JobInput
import app.venkat.offkit.core.JobViewModel
import app.venkat.offkit.core.PdfJobs
import app.venkat.offkit.core.RecentFilesStore
import app.venkat.offkit.core.isReadyToSave
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.feature.merge.MergeViewModel
import app.venkat.offkit.ui.components.JobFlowScreen
import app.venkat.offkit.ui.components.JobUiState
import app.venkat.offkit.ui.components.hasUnsavedWork
import app.venkat.offkit.ui.components.isSaving
import app.venkat.offkit.ui.components.jobFlowScreen
import app.venkat.offkit.ui.components.savingPercent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.SplittableRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Properties of the shared job flow (T2, T10, T21/RD-1, RD-4, RD-7/PR-1) and of the Merge list (T7). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class JobFlowPropertiesTest {
    class Vm(app: Application, jobs: PdfJobs) : JobViewModel(app, jobs) {
        fun merge(uris: List<Uri>) = startJob(inputs = uris.map { JobInput.Pdf(it) }) { engine, files, out, job -> engine.merge(files, out, job) }
        override fun suggestedFileName() = "merged.pdf"
        override val toolId = "merge"
    }

    private lateinit var app: Application
    private lateinit var fake: FakePdfEngine
    private lateinit var engineDispatcher: ExecutorCoroutineDispatcher

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        CoreTestSupport.clearFileProviderCache()
        fake = FakePdfEngine()
        (app as PdfUtilApp).engine = fake
        engineDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        RecentFilesStore.resetForTesting()
    }

    @After
    fun tearDown() {
        engineDispatcher.close()
        RecentFilesStore.resetForTesting()
    }

    private fun state(r: SplittableRandom): JobUiState = when (r.nextInt(4)) {
        0 -> JobUiState.Idle
        1 -> JobUiState.Running(r.nextInt(5), r.nextInt(5))
        2 -> JobUiState.Failed(r.pick(listOf(PdfError.Corrupt, PdfError.OutOfMemory, PdfError.EngineCrashed)))
        else -> JobUiState.Done(
            pages = r.nextInt(9),
            bytes = r.pick(listOf(0L, 1L, 99L, 100L, 101L, Long.MAX_VALUE)),
            originalBytes = r.pick(listOf(null, -5L, 0L, 1L, 100L, 5000L)),
            suggestedName = "x.pdf",
            saving = r.chance(0.3),
            savedName = r.pick(listOf(null, "a.pdf")),
            savedUri = if (r.chance(0.5)) Uri.parse("content://x/${r.nextInt(3)}") else null,
        )
    }

    @Test
    fun onlyACompletedSaveProtectsAResultAndUnknownSizesNeverShowNoGain() = Prop.forAll(
        "hasUnsavedWork/jobFlowScreen over every state: share never protects (RD-1); originalBytes <= 0 is unknown (T10)",
        gen = { r -> state(r) to r.chance(0.5) },
    ) { (s, noGainAsError) ->
        val unsaved = when (s) {
            is JobUiState.Running -> true
            is JobUiState.Done -> s.saving || s.savedUri == null
            else -> false
        }
        ensure(s.hasUnsavedWork() == unsaved) { "hasUnsavedWork($s) = ${!unsaved}" }
        val screen = jobFlowScreen(s, noGainAsError)
        if (s is JobUiState.Done) {
            val noGain = noGainAsError && (s.originalBytes ?: 0) > 0 && s.bytes >= s.originalBytes!!
            ensure(screen == (if (noGain) JobFlowScreen.NoGain else JobFlowScreen.Result)) { "screen $screen for $s" }
        }
    }

    @Test
    fun savingPercentIsBoundedAndHonest() = Prop.forAll(
        "savingPercent in 0..100; 0 exactly when the file did not get smaller; never more than the real saving",
        cases = 2000,
        gen = { r -> r.pick(listOf(-1L, 0L, 1L, 3L, 100L, Long.MAX_VALUE / 200, r.nextLong(1L shl 40))) to r.nextLong(1L shl 40).let { if (r.chance(0.3)) r.nextLong(4) else it } },
    ) { (o, n) ->
        val p = savingPercent(o, n)
        ensure(p in 0..100) { "$p" }
        ensure((p == 0) == (o <= 0 || n >= o)) { "savingPercent($o, $n) = $p" }
        if (p > 1) ensure(p.toDouble() <= (o - n).toDouble() * 100 / o + 1e-9) { "savingPercent($o, $n) = $p overstates" }
    }

    /** One step of a user's session on the Result screen. */
    sealed interface Ev {
        data class SaveNew(val named: Boolean) : Ev
        data object SaveNull : Ev
        data object SaveSameAgain : Ev
        data object Share : Ev
        data object Settle : Ev
    }

    /** A sink that blocks its first write until [gate] opens, so a save stays in flight until the script settles. */
    private class GatedSink(val gate: CountDownLatch) : ByteArrayOutputStream() {
        override fun write(b: ByteArray, off: Int, len: Int) { gate.await(10, TimeUnit.SECONDS); super.write(b, off, len) }
        override fun write(b: Int) { gate.await(10, TimeUnit.SECONDS); super.write(b) }
    }

    @Test
    fun anyTapSequenceSavesEachStartedDestinationOnceAndNeverGuessesAName() = Prop.forAll(
        "save/share/dialog-result sequences: a save starts only when not saving; each started destination gets the output once, " +
            "others nothing; savedUri is the last started; savedName is the provider's or null (RD-4, RD-7/PR-1)",
        cases = 40,
        gen = { r ->
            List(r.between(1, 10)) {
                when (r.nextInt(6)) { 0, 1 -> Ev.SaveNew(r.chance(0.5)); 2 -> Ev.SaveNull; 3 -> Ev.SaveSameAgain; 4 -> Ev.Share; else -> Ev.Settle }
            }
        },
        shrink = { Prop.shrinkList(it) },
    ) { script ->
        val vm = Vm(app, PdfJobs(app, engineDispatcher, Dispatchers.IO, Dispatchers.Main))
        vm.merge(listOf(CoreTestSupport.contentUri(app, "a.pdf", "%PDF".toByteArray())))
        CoreTestSupport.idleUntil(message = "ready") { vm.jobState.value.isReadyToSave }
        var gate = CountDownLatch(1)
        val sinks = ArrayList<Triple<Uri, GatedSink, String?>>()
        val started = ArrayList<Triple<Uri, GatedSink, String?>>()
        fun settle() {
            gate.countDown()
            gate = CountDownLatch(1)
            CoreTestSupport.idleUntil(message = "save settled") { !vm.jobState.value.isSaving }
        }
        for ((n, ev) in script.withIndex()) {
            val saving = vm.jobState.value.isSaving
            when (ev) {
                is Ev.SaveNew -> {
                    val sink = GatedSink(gate)
                    val name = if (ev.named) "named$n.pdf" else null
                    val uri = CoreTestSupport.saveDestination(app, sink, name)
                    val t = Triple(uri, sink, name)
                    sinks += t
                    vm.save(uri)
                    if (!saving) started += t
                    ensure(vm.jobState.value.isSaving) { "not saving after Save at step $n" }
                }
                Ev.SaveNull -> { vm.save(null); ensure(vm.jobState.value.isSaving == saving) { "save(null) changed the state" } }
                Ev.SaveSameAgain -> if (saving) started.lastOrNull()?.let { vm.save(it.first) }
                Ev.Share -> vm.share()
                Ev.Settle -> settle()
            }
        }
        settle()
        vm.onShareHandled()
        for (t in sinks) {
            val size = t.second.size()
            val count = started.count { it.first == t.first }
            if (count > 0) ensure(t.second.toByteArray().contentEquals(fake.outputContent)) { "${t.first} got $size bytes, not the output once" }
            else ensure(size == 0) { "${t.first} was written ($size bytes) though no save started for it" }
        }
        val done = vm.jobState.value as JobUiState.Done
        ensure(done.savedUri == started.lastOrNull()?.first) { "savedUri ${done.savedUri}, last started ${started.lastOrNull()?.first}" }
        ensure(done.savedName == started.lastOrNull()?.third) { "savedName '${done.savedName}', provider reported '${started.lastOrNull()?.third}'" }
        ensure(done.hasUnsavedWork() == started.isEmpty()) { "hasUnsavedWork ${done.hasUnsavedWork()} after ${started.size} saves" }
    }

    @Test
    fun anyMoveAndRemoveSequenceKeepsTheMergeListAPermutationOfTheModel() = Prop.forAll(
        "Merge moveUp/moveDown/remove (any index, out of range too) == a list model; keys stay unique (T7)",
        cases = 60,
        gen = { r -> r.between(1, 6) to List(r.between(0, 30)) { r.nextInt(3) to r.between(-1, 7) } },
    ) { (n, ops) ->
        val vm = MergeViewModel(app)
        vm.add((0 until n).map { CoreTestSupport.contentUri(app, "f$it.pdf", "%PDF".toByteArray()) })
        CoreTestSupport.idleUntil(message = "added") { vm.items.value.size == n }
        val model = vm.items.value.toMutableList()
        for ((op, i) in ops) {
            when (op) {
                0 -> { vm.moveUp(i); if (i in model.indices && i - 1 in model.indices) model[i] = model[i - 1].also { model[i - 1] = model[i] } }
                1 -> { vm.moveDown(i); if (i in model.indices && i + 1 in model.indices) model[i] = model[i + 1].also { model[i + 1] = model[i] } }
                else -> { vm.remove(i); if (i in model.indices) model.removeAt(i) }
            }
            ensure(vm.items.value == model) { "after op ($op, $i): ${vm.items.value.map { it.key }} vs model ${model.map { it.key }}" }
        }
        ensure(vm.items.value.map { it.key }.toSet().size == vm.items.value.size) { "duplicate keys" }
    }
}
