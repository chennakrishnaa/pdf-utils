package app.venkat.offkit.properties.core

import kotlinx.coroutines.job
import androidx.lifecycle.viewModelScope
import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.PdfUtilApp
import app.venkat.offkit.R
import app.venkat.offkit.core.CoreTestSupport
import app.venkat.offkit.core.JobInput
import app.venkat.offkit.core.JobViewModel
import app.venkat.offkit.core.PdfJobs
import app.venkat.offkit.core.RecentFilesStore
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfResult
import app.venkat.offkit.ui.components.JobUiState
import app.venkat.offkit.ui.components.hasUnsavedWork
import app.venkat.offkit.ui.components.isSaving
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.Executors

/**
 * The job state machine ([JobViewModel]) under any sequence of user events (run, cancel, save,
 * failing save, share, share handled, reset, invalidate, leave), with random settling between
 * them: it never reaches an illegal state; only a successful save marks a result saved and a
 * share never does (RD-1); nothing runs while saving (H1); and once the tool is left and all
 * work has ended, no job file is left behind (H1). Also: a save without a result changes nothing
 * and reports it (M3); a handled share never surfaces later (Z2-4); a job started from a reader
 * never wipes shared copies (Z5-3); one result is shared through one copy (RD-3) and stale copies
 * do not pile up (PR-4).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class JobStatePropTest {
    class Vm(app: Application, jobs: PdfJobs) : JobViewModel(app, jobs) {
        fun merge(uris: List<Uri>) = startJob(inputs = uris.map { JobInput.Pdf(it) }) { e, files, out, job -> e.merge(files, out, job) }
        fun mergeReaderCopy(file: File) = startJob(inputs = listOf(JobInput.ReaderCopy(file))) { e, files, out, job -> e.merge(files, out, job) }
        fun invalidate() = invalidateResult()
        fun leave() = onCleared()
        override fun suggestedFileName() = "merged.pdf"
        override val toolId = "merge"
    }

    enum class Op { RUN, RUN_FAILING, RUN_READER, CANCEL, SAVE, SAVE_FAILING, SHARE, SHARE_HANDLED, SHARE_THEN_HANDLED, RESET, INVALIDATE, SETTLE }

    private lateinit var app: Application
    private lateinit var fake: FakePdfEngine
    private val engineExec = Executors.newSingleThreadExecutor()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        CoreTestSupport.clearFileProviderCache()
        fake = FakePdfEngine()
        (app as PdfUtilApp).engine = fake
        RecentFilesStore.resetForTesting()
    }

    @After
    fun tearDown() {
        engineExec.shutdownNow()
        RecentFilesStore.resetForTesting()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Job files, not counting the live reader's own copy. */
    private fun jobFiles(): List<File> =
        File(app.cacheDir, "jobs").walkTopDown().filter { it.isFile && it.parentFile?.name != "reader-prop" }.toList()

    private fun waitFor(what: String, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30_000
        while (!cond()) {
            idle()
            if (System.currentTimeMillis() > deadline) fail("timed out waiting for $what")
            Thread.sleep(2)
        }
    }

    private class FailingSink : OutputStream() {
        override fun write(b: Int) = throw IOException("disk full")
        override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("disk full")
    }

    @Test
    fun anyEventSequenceKeepsTheJobStateMachineLegal() {
        Prop.forAll("job state machine", cases = 60, gen = { r ->
            List(1 + r.nextInt(14)) { if (r.chance(0.15)) Op.SETTLE else r.pick(Op.entries) }
        }, shrink = Prop::shrinkList) { ops -> runSequence(ops) }
    }

    private fun runSequence(ops: List<Op>) {
        File(app.cacheDir, "jobs").deleteRecursively()
        File(app.cacheDir, "shared").deleteRecursively()
        val vm = Vm(app, PdfJobs(app, engineExec.asCoroutineDispatcher(), Dispatchers.IO, Dispatchers.Main))
        val sinks = HashMap<Uri, ByteArrayOutputStream>()
        val input = Uri.parse("content://app.venkat.offkit.test/${System.nanoTime()}/a.pdf")
        shadowOf(app.contentResolver).registerInputStreamSupplier(input) { ByteArrayInputStream("%PDF".toByteArray()) }
        // A live reader's copy and its share copy (Z5-3): only a job not started from a reader may wipe shared/.
        val readerCopy = File(app.cacheDir, "jobs/reader-prop/doc.pdf").apply { parentFile!!.mkdirs(); writeText("%PDF") }
        val sentinel = File(app.cacheDir, "shared/reader-share/doc.pdf").apply { parentFile!!.mkdirs(); writeText("%PDF") }
        var plainRunAccepted = false
        var resultId = 0 // bumped by every accepted run: one result per id
        val shareUris = HashMap<Int, MutableSet<Uri>>()
        val sharedResultsSinceWipe = HashSet<Int>()
        var expectNoRequest = false // Z2-4: after onShareHandled no share request may appear unasked
        val unavailable = app.getString(R.string.core_result_unavailable)

        fun sharedDirs() = File(app.cacheDir, "shared").listFiles()?.filter { it.name != "reader-share" }.orEmpty()

        fun check(after: String) {
            vm.shareRequest.value?.let { req ->
                assertFalse("$after: share request appeared after it was handled", expectNoRequest)
                // RD-3: one result is shared through one copy.
                val uris = shareUris.getOrPut(resultId) { HashSet() }.apply { add(req.uri) }
                assertTrue("$after: result $resultId shared through ${uris.size} copies", uris.size == 1)
                sharedResultsSinceWipe += resultId
            }
            if (!plainRunAccepted) assertTrue("$after: a reader's share copy was wiped", sentinel.isFile)
            val s = vm.jobState.value
            when (s) {
                JobUiState.Idle, is JobUiState.Failed -> Unit
                is JobUiState.Running -> assertTrue("$after: $s", s.done >= 0 && (s.total == 0 || s.done <= s.total))
                is JobUiState.Done -> {
                    if (s.saving) assertFalse("$after: running while saving", vm.isRunning)
                    // RD-1: a result is protected only by a save that really wrote it.
                    s.savedUri?.let { u ->
                        val sink = sinks[u] ?: fail("$after: savedUri $u was never a save destination")
                        assertArrayEquals("$after: savedUri $u holds no full copy", fake.outputContent, (sink as ByteArrayOutputStream).toByteArray())
                    }
                    assertTrue("$after: unsaved Done not protected", s.savedUri != null || s.hasUnsavedWork())
                }
            }
            if (s is JobUiState.Failed) assertTrue("$after: a cancel is not a failure", s.error != PdfError.Cancelled)
        }

        for ((i, op) in ops.withIndex()) {
            val tag = "op $i $op"
            val before = vm.jobState.value
            val canStart = !vm.isRunning && !before.isSaving
            if (canStart && op in setOf(Op.RUN, Op.RUN_FAILING, Op.RUN_READER)) {
                resultId++
                if (op != Op.RUN_READER) { plainRunAccepted = true; sharedResultsSinceWipe.clear() }
            }
            // A share attempt may leave the result's one copy even when cancelled (it is then reused).
            if (before is JobUiState.Done && op in setOf(Op.SHARE, Op.SHARE_THEN_HANDLED)) sharedResultsSinceWipe += resultId
            when (op) {
                Op.RUN -> { fake.results.remove(FakePdfEngine.Op.MERGE); vm.merge(listOf(input)) }
                Op.RUN_FAILING -> { fake.results[FakePdfEngine.Op.MERGE] = PdfResult.Err(PdfError.Corrupt); vm.merge(listOf(input)) }
                Op.RUN_READER -> { fake.results.remove(FakePdfEngine.Op.MERGE); vm.mergeReaderCopy(readerCopy) }
                Op.SHARE_THEN_HANDLED -> { vm.share(); vm.onShareHandled(); expectNoRequest = true }
                Op.CANCEL -> vm.cancel()
                Op.SAVE, Op.SAVE_FAILING -> {
                    val dest = Uri.parse("content://dest.test/${System.nanoTime()}.pdf")
                    if (op == Op.SAVE) {
                        val sink = ByteArrayOutputStream().also { sinks[dest] = it }
                        shadowOf(app.contentResolver).registerOutputStream(dest, sink)
                    } else {
                        shadowOf(app.contentResolver).registerOutputStream(dest, FailingSink())
                    }
                    vm.save(dest)
                    // M3: a save with no result changes nothing and says the result is gone.
                    if (before !is JobUiState.Done) {
                        assertEquals("$tag: state changed by a save without a result", before, vm.jobState.value)
                        assertEquals("$tag: no 'unavailable' message", unavailable, vm.saveError.value)
                    }
                }
                Op.SHARE -> {
                    expectNoRequest = false
                    vm.share()
                    // Let the share copy finish (or fail) so later events meet a prepared share.
                    val deadline = System.currentTimeMillis() + 2_000
                    while (vm.shareRequest.value == null && vm.saveError.value == null &&
                        (vm.jobState.value as? JobUiState.Done)?.saving == false && System.currentTimeMillis() < deadline
                    ) { idle(); Thread.sleep(2) }
                }
                Op.SHARE_HANDLED -> { vm.onShareHandled(); expectNoRequest = true }
                Op.RESET -> vm.reset()
                Op.INVALIDATE -> vm.invalidate()
                Op.SETTLE -> {
                    waitFor("$tag settled") { !vm.isRunning && !vm.jobState.value.isSaving }
                    // PR-4 / RD-3: at most one shared copy per result shared since the last wipe.
                    assertTrue("$tag: ${sharedDirs().size} shared copies for ${sharedResultsSinceWipe.size} results",
                        sharedDirs().size <= sharedResultsSinceWipe.size)
                }
            }
            check(tag)
            idle()
            check("$tag (idled)")
        }
        waitFor("final settle") { !vm.isRunning && !vm.jobState.value.isSaving }
        Thread.sleep(20) // a cancelled share that was handled has had time to answer, if it wrongly could
        idle()
        check("settled")
        assertTrue("settled: ${sharedDirs().size} shared copies for ${sharedResultsSinceWipe.size} results",
            sharedDirs().size <= sharedResultsSinceWipe.size)
        val end = vm.jobState.value
        if (end is JobUiState.Idle || end is JobUiState.Failed) {
            waitFor("no job files at rest in $end") { jobFiles().isEmpty() }
        }
        vm.leave()
        // leave() only cancels: a cancelled job or share may still be deleting its directory on IO.
        // Wait for every coroutine of the ViewModel to finish, so none outlives this sequence and
        // races the next sequence's (or the next test class's) deletion of cacheDir/jobs or shared/.
        waitFor("ViewModel coroutines finished after leaving") {
            vm.viewModelScope.coroutineContext.job.children.all { it.isCompleted }
        }
        waitFor("no job files after leaving (left ${jobFiles()})") { jobFiles().isEmpty() }
    }
}
