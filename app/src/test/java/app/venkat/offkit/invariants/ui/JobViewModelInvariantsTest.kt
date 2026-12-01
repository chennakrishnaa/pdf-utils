package app.venkat.offkit.invariants.ui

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
import app.venkat.offkit.ui.components.isSaving
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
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
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * I2-22 / I2-23: ties proofs/ui-feature/jobvm_model.py to the real [JobViewModel]. Every event
 * sequence of length 1, and every RUN-prefixed sequence of length 3 (RUN, a, b) over the
 * alphabet below (110 sequences, exhaustive), each event followed by a check, an idle, a check; then a full
 * settle and a check: every observed (phase, saving, lastResult != null, isRunning,
 * shareRequest != null) must be one of the model's reachable projections.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class JobViewModelInvariantsTest {
    class Vm(app: Application, private val testJobs: PdfJobs) : JobViewModel(app, testJobs) {
        /** True once every coroutine of this ViewModel (shares, cancelled or not) has completed. */
        fun ownWorkDone() = viewModelScope.coroutineContext.job.children.all { it.isCompleted }

        /** True once, in addition, every job, save and best-effort deletion in processScope has completed. */
        fun allWorkDone() = ownWorkDone() && testJobs.processScope.coroutineContext.job.children.all { it.isCompleted }
        fun merge(uris: List<Uri>) = startJob(inputs = uris.map { JobInput.Pdf(it) }) { e, files, out, job -> e.merge(files, out, job) }
        fun invalidate() = invalidateResult()
        override fun suggestedFileName() = "merged.pdf"
    }

    enum class Op { RUN, RUN_FAILING, CANCEL, SAVE, SAVE_FAILING, SHARE, SHARE_HANDLED, RESET, INVALIDATE, SETTLE }

    /** Printed by jobvm_model.py: (phase, saving, lastResult != null, isRunning, shareRequest != null). */
    private val modelProjection = setOf(
        listOf("Done", false, true, false, false),
        listOf("Done", false, true, false, true),
        listOf("Done", true, true, false, false),
        listOf("Failed", false, false, false, false),
        listOf("Idle", false, false, false, false),
        listOf("Running", false, false, true, false),
    )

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

    private fun waitFor(what: String, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30_000
        while (!cond()) {
            idle()
            if (System.currentTimeMillis() > deadline) fail("timed out waiting for $what")
            Thread.sleep(2)
        }
    }

    private fun projection(vm: Vm): List<Any> {
        val s = vm.jobState.value
        val phase = when (s) {
            JobUiState.Idle -> "Idle"
            is JobUiState.Running -> "Running"
            is JobUiState.Done -> "Done"
            is JobUiState.Failed -> "Failed"
        }
        return listOf(phase, s.isSaving, vm.lastResult != null, vm.isRunning, vm.shareRequest.value != null)
    }

    private fun newVm(): Pair<Vm, Uri> {
        val vm = Vm(app, PdfJobs(app, engineExec.asCoroutineDispatcher(), Dispatchers.IO, Dispatchers.Main))
        val input = Uri.parse("content://app.venkat.offkit.test/${System.nanoTime()}/a.pdf")
        shadowOf(app.contentResolver).registerInputStreamSupplier(input) { ByteArrayInputStream("%PDF".toByteArray()) }
        return vm to input
    }

    private fun apply(vm: Vm, input: Uri, op: Op) {
        when (op) {
            Op.RUN -> { fake.results.remove(FakePdfEngine.Op.MERGE); vm.merge(listOf(input)) }
            Op.RUN_FAILING -> { fake.results[FakePdfEngine.Op.MERGE] = PdfResult.Err(PdfError.Corrupt); vm.merge(listOf(input)) }
            Op.CANCEL -> vm.cancel()
            Op.SAVE, Op.SAVE_FAILING -> {
                val dest = Uri.parse("content://dest.test/${System.nanoTime()}.pdf")
                val sink: OutputStream = if (op == Op.SAVE) ByteArrayOutputStream() else object : OutputStream() {
                    override fun write(b: Int) = throw IOException("disk full")
                }
                shadowOf(app.contentResolver).registerOutputStream(dest, sink)
                vm.save(dest)
            }
            Op.SHARE -> vm.share()
            Op.SHARE_HANDLED -> vm.onShareHandled()
            Op.RESET -> vm.reset()
            Op.INVALIDATE -> vm.invalidate()
            Op.SETTLE -> waitFor("settle") { !vm.isRunning && !vm.jobState.value.isSaving }
        }
    }

    @Test
    fun i2_22_everySequenceUpToDepth2StaysInTheModel() {
        var observations = 0
        val seqs = Op.entries.flatMap { a -> Op.entries.map { b -> listOf(Op.RUN, a, b) } } +
            Op.entries.map { listOf(it) }
        for (ops in seqs) {
            val (vm, input) = newVm()
            fun check(tag: String) {
                observations++
                val p = projection(vm)
                assertTrue("$ops $tag: $p not reachable in the model", p in modelProjection)
            }
            check("initial")
            for ((i, op) in ops.withIndex()) {
                apply(vm, input, op)
                check("after $i $op")
                idle()
                check("after $i $op (idled)")
            }
            waitFor("final settle") { !vm.isRunning && !vm.jobState.value.isSaving }
            // Then every coroutine the sequence started (a share copying, a cancelled job cleaning
            // up) has completed, so the snapshot below is final.
            waitFor("all work completed") { vm.allWorkDone() }
            idle()
            check("settled")
        }
        assertTrue(observations > 500)
    }

    /**
     * I2-23 (was a counterexample, model trace run -> jobDone -> share -> save): share() refuses
     * while saving, and save() now drops a share still being prepared, so the share request (the
     * chooser) never arrives while the result is being saved. The save is held on a latch; the
     * test waits until the share coroutine has completed (delivered its request or been dropped)
     * while the save is still held, so a regressed share has delivered its request by then.
     */
    @Test
    fun i2_23_noShareWhileSaving() {
        val (vm, input) = newVm()
        apply(vm, input, Op.RUN)
        waitFor("done") { vm.jobState.value is JobUiState.Done }
        val release = CountDownLatch(1)
        val dest = Uri.parse("content://dest.test/${System.nanoTime()}.pdf")
        shadowOf(app.contentResolver).registerOutputStream(dest, object : OutputStream() {
            override fun write(b: Int) { release.await(30, TimeUnit.SECONDS) }
            override fun write(b: ByteArray, off: Int, len: Int) { release.await(30, TimeUnit.SECONDS) }
        })
        vm.share()
        vm.save(dest)
        try {
            assertTrue("save did not start", vm.jobState.value.isSaving)
            waitFor("share coroutine completed while saving") { vm.ownWorkDone() }
            idle()
            assertFalse(
                "share request ${vm.shareRequest.value} delivered while saving=${vm.jobState.value.isSaving}",
                vm.shareRequest.value != null && vm.jobState.value.isSaving,
            )
        } finally {
            release.countDown()
            waitFor("save ends") { !vm.jobState.value.isSaving }
        }
    }
}
