package app.venkat.offkit.properties.core

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.PdfUtilApp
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
 * work has ended, no job file is left behind (H1, Z5-2, RD-3/PR-4 cleanup).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class JobStatePropTest {
    class Vm(app: Application, jobs: PdfJobs) : JobViewModel(app, jobs) {
        fun merge(uris: List<Uri>) = startJob(inputs = uris.map { JobInput.Pdf(it) }) { e, files, out, job -> e.merge(files, out, job) }
        fun invalidate() = invalidateResult()
        fun leave() = onCleared()
        override fun suggestedFileName() = "merged.pdf"
        override val toolId = "merge"
    }

    enum class Op { RUN, RUN_FAILING, CANCEL, SAVE, SAVE_FAILING, SHARE, SHARE_HANDLED, RESET, INVALIDATE, SETTLE }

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

    private fun jobFiles(): List<File> = File(app.cacheDir, "jobs").walkTopDown().filter { it.isFile }.toList()

    private fun waitFor(what: String, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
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
        val vm = Vm(app, PdfJobs(app, engineExec.asCoroutineDispatcher(), Dispatchers.IO, Dispatchers.Main))
        val sinks = HashMap<Uri, ByteArrayOutputStream>()
        val input = Uri.parse("content://app.venkat.offkit.test/${System.nanoTime()}/a.pdf")
        shadowOf(app.contentResolver).registerInputStreamSupplier(input) { ByteArrayInputStream("%PDF".toByteArray()) }

        fun check(after: String) {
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
            when (op) {
                Op.RUN -> { fake.results.remove(FakePdfEngine.Op.MERGE); vm.merge(listOf(input)) }
                Op.RUN_FAILING -> { fake.results[FakePdfEngine.Op.MERGE] = PdfResult.Err(PdfError.Corrupt); vm.merge(listOf(input)) }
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
                }
                Op.SHARE -> {
                    vm.share()
                    // Let the share copy finish (or fail) so later events meet a prepared share.
                    val deadline = System.currentTimeMillis() + 2_000
                    while (vm.shareRequest.value == null && vm.saveError.value == null &&
                        (vm.jobState.value as? JobUiState.Done)?.saving == false && System.currentTimeMillis() < deadline
                    ) { idle(); Thread.sleep(2) }
                }
                Op.SHARE_HANDLED -> vm.onShareHandled()
                Op.RESET -> vm.reset()
                Op.INVALIDATE -> vm.invalidate()
                Op.SETTLE -> waitFor("$tag settled") { !vm.isRunning && !vm.jobState.value.isSaving }
            }
            check(tag)
            idle()
            check("$tag (idled)")
        }
        waitFor("final settle") { !vm.isRunning && !vm.jobState.value.isSaving }
        check("settled")
        val end = vm.jobState.value
        if (end is JobUiState.Idle || end is JobUiState.Failed) {
            waitFor("no job files at rest in $end") { jobFiles().isEmpty() }
        }
        vm.leave()
        waitFor("no job files after leaving (left ${jobFiles()})") { jobFiles().isEmpty() }
    }
}
