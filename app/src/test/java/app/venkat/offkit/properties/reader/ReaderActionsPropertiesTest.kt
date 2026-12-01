package app.venkat.offkit.properties.reader

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.PdfUtilApp
import app.venkat.offkit.core.PdfJobs
import app.venkat.offkit.core.PdfReader
import app.venkat.offkit.core.ReaderDocument
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.feature.reader.ReaderActionEvent
import app.venkat.offkit.feature.reader.ReaderActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/**
 * Model-based property of the reader's Print and Share ([ReaderActions]) with the fake engine:
 * for any sequence of open (plain or protected), close, Print, cancel print, Share and waits,
 * every Print handed to the system is for the document open at that moment and carries its
 * readable bytes (the decrypted copy for a protected one, never the still-encrypted file:
 * P1-3, `e6b6f27`); every Share is for the open document; no document is decrypted twice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReaderActionsPropertiesTest {
    private lateinit var app: Application
    private lateinit var fake: FakePdfEngine
    private lateinit var engine: ExecutorCoroutineDispatcher
    private lateinit var main: ExecutorCoroutineDispatcher
    private lateinit var reader: PdfReader

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        fake = FakePdfEngine().apply { readerPages = List(2) { PageDims(595f, 842f) } }
        (app as PdfUtilApp).engine = fake
        engine = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        main = Executors.newSingleThreadExecutor { Thread(it, "actions-main") }.asCoroutineDispatcher()
        reader = PdfReader(app, PdfJobs(app, engine, Dispatchers.IO, Dispatchers.Unconfined))
    }

    @After
    fun tearDown() {
        engine.close()
        main.close()
    }

    private enum class Op { OPEN_PLAIN, OPEN_PROTECTED, CLOSE, PRINT, CANCEL_PRINT, SHARE, WAIT }

    @Test
    fun printAndShareOnlyEverHandOverTheOpenDocumentsReadableBytes() = Prop.forAll(
        "reader-actions", 60,
        gen = { r -> List(r.nextInt(1, 16)) { Op.entries[r.nextInt(Op.entries.size)] } },
        shrink = { Prop.shrinkList(it) },
    ) { ops -> runModel(ops) }

    private fun runModel(ops: List<Op>) = runBlocking(main) {
        val scope = CoroutineScope(SupervisorJob() + main)
        var current: ReaderDocument? = null
        val contents = HashMap<ReaderDocument, ByteArray>()
        val problems = ArrayList<String>()
        val actions = ReaderActions(reader, scope) { current }
        scope.launch(Dispatchers.Unconfined) {
            actions.events.collect { e ->
                val doc = current
                when (e) {
                    is ReaderActionEvent.Print -> {
                        if (doc == null || e.job.name != doc.name) problems += "print of ${e.job.name} while ${doc?.name} is open"
                        else {
                            val bytes = e.job.openSource().use { ch -> ByteBuffer.allocate(ch.size().toInt()).also { ch.read(it, 0) }.array() }
                            val want = if (doc.isEncrypted) FakePdfEngine.DECRYPTED_PREFIX + contents.getValue(doc) else contents.getValue(doc)
                            if (!bytes.contentEquals(want)) problems += "print of ${doc.name} (encrypted=${doc.isEncrypted}) hands over ${String(bytes).take(30)}"
                        }
                    }
                    is ReaderActionEvent.Share -> if (doc == null || e.request.name != doc.name) problems += "share of ${e.request.name} while ${doc?.name} is open"
                    is ReaderActionEvent.Message -> Unit
                }
            }
        }
        var n = 0
        val decryptsBefore = fake.decryptCalls.size
        val protectedOpened = ArrayList<ReaderDocument>()
        for (op in ops) {
            when (op) {
                Op.OPEN_PLAIN, Op.OPEN_PROTECTED -> {
                    current?.let { reader.close(it) }
                    val dir = File(app.cacheDir, "jobs/reader-prop-${n++}-${System.nanoTime()}").apply { mkdirs() }
                    val bytes = "%PDF-1.7\ndoc $n\n".toByteArray()
                    val file = File(dir, "document.pdf").apply { writeBytes(bytes) }
                    val d = ReaderDocument("doc$n.pdf", List(2) { PageDims(595f, 842f) }, dir, file, null, op == Op.OPEN_PROTECTED)
                    contents[d] = bytes
                    if (d.isEncrypted) protectedOpened += d
                    current = d
                }
                Op.CLOSE -> { current?.let { reader.close(it) }; current = null }
                Op.PRINT -> actions.print()
                Op.CANCEL_PRINT -> actions.cancelPrint()
                Op.SHARE -> actions.share()
                Op.WAIT -> settle(actions)
            }
            if (problems.isNotEmpty()) break
        }
        settle(actions)
        scope.cancel()
        current?.let { reader.close(it) }
        withContext(engine) {}
        holds(problems.isEmpty()) { problems.joinToString("; ") }
        holds(fake.decryptCalls.size - decryptsBefore <= protectedOpened.size) {
            "${fake.decryptCalls.size - decryptsBefore} decrypt calls for ${protectedOpened.size} protected documents"
        }
    }

    private suspend fun settle(actions: ReaderActions) {
        // Waits for the real condition; the deadline only bounds a hang (was 400 polls, about 1 s).
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            withContext(engine) {}
            withContext(Dispatchers.IO) { Thread.sleep(2) }
            if (!actions.printPreparing.value && !actions.sharing) return
        }
    }
}
