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
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors

/** Properties of sharing one result (RD-3 d258707, PR-4 f02083f, Y1 Z2-4 7cd279b) over any event sequence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ShareFlowPropertiesTest {
    class Vm(app: Application, jobs: PdfJobs) : JobViewModel(app, jobs) {
        fun merge(uris: List<Uri>) = startJob(inputs = uris.map { JobInput.Pdf(it) }) { engine, files, out, job -> engine.merge(files, out, job) }
        override fun suggestedFileName() = "merged.pdf"
        fun leave() = onCleared()

        /** True once every coroutine this ViewModel launched (jobs, shares, cancelled or not) has completed. */
        fun allCoroutinesDone() = viewModelScope.coroutineContext.job.children.all { it.isCompleted }
    }

    /** Generous deadline: these waits are for real conditions, so only a hang should reach it. */
    private fun waitFor(what: String, cond: () -> Boolean) = CoreTestSupport.idleUntil(timeoutMs = 30_000, message = what, condition = cond)

    private lateinit var app: Application
    private lateinit var engineDispatcher: ExecutorCoroutineDispatcher

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        CoreTestSupport.clearFileProviderCache()
        (app as PdfUtilApp).engine = FakePdfEngine()
        engineDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        RecentFilesStore.resetForTesting()
    }

    @After
    fun tearDown() {
        engineDispatcher.close()
        RecentFilesStore.resetForTesting()
    }

    /** Share tapped (and its copy prepared), share sheet handled, Open (drops a share being prepared), the copy deleted by someone, a share tapped then Open at once. */
    enum class Ev { SHARE, HANDLED, OPEN, DELETE_COPY, SHARE_THEN_OPEN }

    private fun sharedDirs(): List<File> = File(app.cacheDir, "shared").listFiles().orEmpty().filter { it.isDirectory }

    @Test
    fun oneCopyPerResultAndNoShareSheetAfterOpen() = Prop.forAll(
        "any share/handled/open/delete sequence: one shared folder at most, the same Uri while the copy exists (RD-3), " +
            "a new one with the stale folder gone after it was deleted (PR-4), no share request after Open (Z2-4)",
        cases = 40,
        gen = { r -> List(r.between(1, 12)) { r.pick(Ev.entries) } },
        shrink = { Prop.shrinkList(it) },
    ) { script ->
        File(app.cacheDir, "shared").deleteRecursively()
        val vm = Vm(app, PdfJobs(app, engineDispatcher, Dispatchers.IO, Dispatchers.Main))
        vm.merge(listOf(CoreTestSupport.contentUri(app, "a.pdf", "%PDF".toByteArray())))
        waitFor("ready") { vm.jobState.value.isReadyToSave }
        var lastUri: Uri? = null
        var copyDeleted = false
        for ((n, ev) in script.withIndex()) {
            when (ev) {
                Ev.SHARE -> {
                    vm.onShareHandled()
                    vm.share()
                    waitFor("share request at step $n") { vm.shareRequest.value != null }
                    val uri = vm.shareRequest.value!!.uri
                    if (lastUri != null && !copyDeleted) ensure(uri == lastUri) { "step $n: a new copy $uri although $lastUri still exists" }
                    if (lastUri != null && copyDeleted) ensure(uri != lastUri) { "step $n: the deleted copy's Uri came back" }
                    lastUri = uri
                    copyDeleted = false
                    ensure(sharedDirs().size == 1) { "step $n: shared folders ${sharedDirs().map { it.name }}" }
                }
                Ev.HANDLED -> vm.onShareHandled()
                Ev.OPEN -> {
                    vm.onShareHandled()
                    CoreTestSupport.idleUntil(message = "idle") { true }
                    ensure(vm.shareRequest.value == null) { "step $n: share request after Open" }
                }
                Ev.SHARE_THEN_OPEN -> {
                    vm.share()
                    vm.onShareHandled()
                    // Let the dropped share's coroutine finish (copy, cancellation, finally on Main):
                    // after that no request can appear for it any more.
                    waitFor("dropped share finished at step $n") { vm.allCoroutinesDone() }
                    ensure(vm.shareRequest.value == null) { "step $n: the dropped share still opened a share sheet" }
                }
                Ev.DELETE_COPY -> {
                    sharedDirs().forEach { d -> d.listFiles().orEmpty().forEach { it.delete() } }
                    if (lastUri != null) copyDeleted = true
                }
            }
            ensure(sharedDirs().size <= 1) { "step $n: shared folders ${sharedDirs().map { it.name }}" }
        }
        vm.onShareHandled()
        vm.leave()
        // leave() and onShareHandled() only cancel: a cancelled share may still be deleting its shared/
        // copy on IO. Wait for every ViewModel coroutine to finish, so none outlives this sequence and
        // races the next sequence's (or the next test class's) deletion of cacheDir/shared.
        waitFor("ViewModel coroutines finished after leaving") { vm.allCoroutinesDone() }
    }
}
