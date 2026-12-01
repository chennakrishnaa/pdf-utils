package app.venkat.offkit.invariants.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.PdfUtilApp
import app.venkat.offkit.core.CoreTestSupport
import app.venkat.offkit.core.PdfJobs
import app.venkat.offkit.core.PdfReader
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.feature.reader.ReaderDocState
import app.venkat.offkit.feature.reader.ReaderLimits
import app.venkat.offkit.feature.reader.ReaderTextLimits
import app.venkat.offkit.feature.reader.ReaderViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.job
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Random
import java.util.concurrent.Executors

/**
 * I2-27: ties proofs/ui-feature/reader_model.py to the real [ReaderViewModel] + [PdfReader] (fake
 * engine). The test keeps the SET of model states the real one may be in (events are sent without
 * waiting, so completions may land before or after the next event) and, at every SETTLE and at the
 * end, waits for the real ViewModel to come to rest and checks that its (phase, reader folders on
 * disk) is the projection of one of the model's possible rest states; the set is then narrowed to
 * those. Sequences: every sequence of length <= 2 over the 8 events (SETTLE included), from a fresh
 * reader and from one with a document open and settled (exhaustive, 144), and 40 seeded random
 * sequences of length 7 (sampled).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReaderLifecycleInvariantsTest {
    enum class Ev { OPEN_PLAIN, OPEN_LOCKED, OPEN_FAIL, UNLOCK_RIGHT, UNLOCK_WRONG, CANCEL_PASSWORD, CLOSE, SETTLE }

    /** The model's state (reader_model.py `S`). */
    data class M(val phase: String, val session: Boolean, val locked: Boolean, val pendOpen: String?, val pendUnlock: String?) {
        val atRest get() = pendOpen == null && pendUnlock == null
        val copies get() = (if (session) 1 else 0) + (if (locked) 1 else 0)
    }

    private fun asyncSteps(s: M): List<M> = buildList {
        when (s.pendOpen) {
            "plain" -> add(s.copy(phase = "Open", session = true, pendOpen = null))
            "locked" -> add(s.copy(phase = "Locked", locked = true, pendOpen = null))
            "fail" -> add(s.copy(phase = "Failed", session = false, pendOpen = null))
        }
        when (s.pendUnlock) {
            "wrong" -> add(s.copy(pendUnlock = null))
            "right" -> add(s.copy(phase = "Open", session = true, locked = false, pendUnlock = null))
        }
    }

    private fun closure(set: Set<M>): Set<M> {
        val out = HashSet(set)
        val todo = ArrayDeque(set)
        while (todo.isNotEmpty()) for (t in asyncSteps(todo.removeFirst())) if (out.add(t)) todo.add(t)
        return out
    }

    private fun userStep(s: M, ev: Ev): M = when (ev) {
        Ev.OPEN_PLAIN -> s.copy(phase = "Opening", locked = false, pendOpen = "plain", pendUnlock = null)
        Ev.OPEN_LOCKED -> s.copy(phase = "Opening", locked = false, pendOpen = "locked", pendUnlock = null)
        Ev.OPEN_FAIL -> s.copy(phase = "Opening", locked = false, pendOpen = "fail", pendUnlock = null)
        Ev.UNLOCK_RIGHT, Ev.UNLOCK_WRONG ->
            if (s.phase == "Locked" && s.locked && s.pendUnlock == null) s.copy(pendUnlock = if (ev == Ev.UNLOCK_RIGHT) "right" else "wrong") else s
        Ev.CANCEL_PASSWORD ->
            if (s.phase == "Locked") s.copy(locked = false, pendUnlock = null, pendOpen = null, phase = if (s.session) "Open" else "Idle") else s
        Ev.CLOSE -> M("Idle", false, false, null, null)
        Ev.SETTLE -> s
    }

    private lateinit var app: Application
    private lateinit var fake: FakePdfEngine
    private lateinit var engineDispatcher: ExecutorCoroutineDispatcher
    private lateinit var jobs: PdfJobs
    private lateinit var reader: PdfReader
    private val store = ViewModelStore()
    private var files = 0
    private val observed = HashSet<Pair<String, Int>>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        fake = FakePdfEngine()
        fake.readerPages = List(2) { PageDims(595f, 842f) }
        (app as PdfUtilApp).engine = fake
        engineDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        jobs = PdfJobs(app, engineDispatcher, Dispatchers.IO, Dispatchers.Main)
        reader = PdfReader(app, jobs)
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

    private fun readerDirs(): Int =
        File(app.cacheDir, "jobs").listFiles()?.count { it.isDirectory && it.name.startsWith("reader-") } ?: 0

    private fun phase(vm: ReaderViewModel): String = when (val d = vm.document.value) {
        ReaderDocState.Idle -> "Idle"
        ReaderDocState.Opening -> "Opening"
        is ReaderDocState.Open -> "Open"
        is ReaderDocState.Locked -> if (d.busy) "Busy" else "Locked"
        is ReaderDocState.Failed -> "Failed"
    }

    private fun send(vm: ReaderViewModel, ev: Ev) {
        when (ev) {
            Ev.OPEN_PLAIN -> { fake.readerPassword = null; vm.open(CoreTestSupport.contentUri(app, "p${files++}.pdf", "%PDF-1.7".toByteArray())) }
            Ev.OPEN_LOCKED -> { fake.readerPassword = "pw"; vm.open(CoreTestSupport.contentUri(app, "l${files++}.pdf", "%PDF-1.7".toByteArray())) }
            Ev.OPEN_FAIL -> vm.open(Uri.parse("content://app.venkat.offkit.test/missing-${files++}.pdf"))
            Ev.UNLOCK_RIGHT -> vm.unlock("pw")
            Ev.UNLOCK_WRONG -> vm.unlock("bad")
            Ev.CANCEL_PASSWORD -> vm.cancelPassword()
            Ev.CLOSE -> vm.close()
            Ev.SETTLE -> Unit
        }
    }

    /** The ViewModel's direct child coroutines that are not finished yet. */
    private fun unfinishedChildren(vm: ReaderViewModel): Set<Job> =
        vm.viewModelScope.coroutineContext.job.children.filterNot { it.isCompleted }.toSet()

    private fun runSequence(events: List<Ev>) {
        File(app.cacheDir, "jobs").deleteRecursively()
        val vm = newVm()
        // Coroutines that the events launched (opens and unlocks, superseded ones included).
        // Each creates and deletes its folder, or hands it to PdfReader.close/discard (processScope),
        // before it completes. Folders are created and deleted off the main thread, so the phase
        // can be at rest while a cancelled open is still about to create or delete its folder. The
        // folder count is therefore read once, after all of this work has finished.
        val ops = HashSet<Job>()
        var possible: Set<M> = setOf(M("Idle", false, false, null, null))
        fun quiescent(): Boolean =
            ops.all { it.isCompleted } && jobs.processScope.coroutineContext.job.children.all { it.isCompleted }
        fun settleAndCheck(tag: String) {
            CoreTestSupport.idleUntil(timeoutMs = 20_000, message = "$events $tag: rest") {
                phase(vm) != "Opening" && phase(vm) != "Busy" && quiescent()
            }
            val rest = closure(possible).filter { it.atRest }
            val p = phase(vm)
            val matching = rest.filter { it.phase == p }
            if (matching.isEmpty()) fail("$events $tag: real phase $p, model allows ${rest.map { it.phase }}")
            val copies = matching.map { it.copies }.toSet()
            val dirs = readerDirs() // single snapshot: all folder work has finished
            if (dirs !in copies) fail("$events $tag: $p with $dirs reader folders, model allows $copies")
            observed += p to dirs
            possible = matching.filter { it.copies == dirs }.toSet()
            assertTrue(possible.isNotEmpty())
        }
        for ((i, ev) in events.withIndex()) {
            val before = unfinishedChildren(vm)
            send(vm, ev)
            // An open or unlock still in flight leaves the phase Opening or Busy, and its coroutine is
            // the only new child. If it already finished inside send (withContext can return without
            // suspending), the new child, if any, is the opened session's long-lived render worker,
            // which must not be waited for.
            if (phase(vm) == "Opening" || phase(vm) == "Busy") ops += unfinishedChildren(vm) - before
            possible = closure(possible).map { userStep(it, ev) }.toSet()
            if (ev == Ev.SETTLE) settleAndCheck("after $i")
        }
        settleAndCheck("end")
        vm.close()
        possible = setOf(M("Idle", false, false, null, null))
        settleAndCheck("closed")
    }

    @Test
    fun i2_27_everySequenceUpToDepth2MatchesTheModel() {
        val evs = Ev.entries
        for (prefix in listOf(emptyList(), listOf(Ev.OPEN_PLAIN, Ev.SETTLE))) for (a in evs) {
            runSequence(prefix + a)
            for (b in evs) runSequence(prefix + listOf(a, b))
        }
        // The sequences really reach every rest projection of the model (not a vacuous pass).
        val all = setOf("Failed" to 0, "Idle" to 0, "Locked" to 1, "Locked" to 2, "Open" to 1)
        assertTrue("observed $observed", observed == all)
    }

    @Test
    fun i2_27_sampledLongerSequencesMatchTheModel() {
        val r = Random(2727)
        repeat(40) { runSequence(List(7) { Ev.entries[r.nextInt(Ev.entries.size)] }) }
    }
}
