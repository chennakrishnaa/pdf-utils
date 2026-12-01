package app.venkat.offkit.invariants.engine

import android.os.Bundle
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.engine.CompressionLevel
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfEstimate
import app.venkat.offkit.engine.PdfResult
import app.venkat.offkit.engine.remote.EngineConnector
import app.venkat.offkit.engine.remote.EngineLimits
import app.venkat.offkit.engine.remote.EngineRequest
import app.venkat.offkit.engine.remote.EngineServer
import app.venkat.offkit.engine.remote.EngineWire
import app.venkat.offkit.engine.remote.IEngineCallback
import app.venkat.offkit.engine.remote.IEngineService
import app.venkat.offkit.engine.remote.RemoteEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * Ties the explicit-state models of proofs/engine-core/remote_ordering.py (I1-33, I1-34, I1-35
 * in docs/invariants/engine-core.md) to the real RemoteEngine and EngineServer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RemoteOrderingTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class Connector(val service: () -> IEngineService?, val onConnect: ((() -> Unit)) -> Unit = {}) : EngineConnector {
        override fun connect(onLost: () -> Unit): IEngineService? = service().also { onConnect(onLost) }
        override fun disconnect() {}
        override fun kill(pid: Int) {}
    }

    private fun est(v: Long): Bundle = EngineWire.encodeEstimate(PdfEstimate.Ok(v, CompressionLevel.entries.associateWith { v }))

    /**
     * I1-33: on every run the service first calls the NEW callback with the previous id (stale),
     * then every OLD callback with its own id (late results), then the right result. Each call
     * must return the result for its own id, and ids must strictly increase, also across a
     * rebind (release() drops the session).
     */
    @Test
    fun i1_33_eachCallGetsItsOwnResult_idsIncrease() {
        val ids = CopyOnWriteArrayList<Long>()
        val old = CopyOnWriteArrayList<Pair<Long, IEngineCallback>>()
        val service = {
            object : IEngineService.Stub() {
                override fun pid() = 4242
                override fun run(requestId: Long, request: Bundle?, callback: IEngineCallback?) {
                    ids += requestId
                    callback!!.result(requestId - 1, est(-requestId))
                    for ((id, cb) in old) cb.result(id, est(-id))
                    old += requestId to callback
                    callback.result(requestId, est(requestId))
                }
                override fun cancel(requestId: Long) {}
            }
        }
        val engine = RemoteEngine(Connector(service))
        val got = ArrayList<PdfEstimate>()
        repeat(4) { k ->
            got += engine.estimateImage(File(tmp.root, "x$k.jpg"))
            if (k == 1) assertTrue(engine.release())
        }
        assertEquals(4, ids.size)
        assertTrue(ids.zipWithNext().all { (a, b) -> b > a })
        assertEquals(ids.map { (PdfEstimate.Ok(it, CompressionLevel.entries.associateWith { _ -> it })) }, got)
    }

    private fun server(fake: FakePdfEngine, root: File) = EngineServer({ fake }, root, myPid = { 4242 })

    private fun runCompress(srv: EngineServer, root: File, id: Long): () -> PdfResult {
        val dir = File(root, "j$id").apply { File(this, "in").mkdirs() }
        val input = File(dir, "in/in_000.pdf").apply { writeText("%PDF") }
        val out = File(dir, "output.pdf")
        val done = CountDownLatch(1)
        val reply = AtomicReference<Bundle>()
        srv.run(id, EngineWire.encodeRequest(EngineRequest.Compress(input.path, CompressionLevel.LOW, out.path)), object : IEngineCallback.Stub() {
            override fun progress(requestId: Long, done: Int, total: Int) {}
            override fun result(requestId: Long, result: Bundle?) { assertEquals(id, requestId); reply.set(result); done.countDown() }
        })
        return {
            assertTrue(done.await(20, TimeUnit.SECONDS))
            EngineWire.decodeResult(reply.get())
        }
    }

    /**
     * I1-34: cancels of other ids (older and newer) while request 5 runs do not stop it; a cancel
     * of its own id stops request 7. (Real EngineServer, real cancelledId.)
     */
    @Test
    fun i1_34_onlyOwnCancelStopsARequest() {
        val root = File(tmp.root, "cache/jobs").apply { mkdirs() }
        val fake = FakePdfEngine().apply { progressSteps = 40 }
        val srv = server(fake, root)
        val current = AtomicReference<Long>(5)
        fake.beforeStep = { _, step ->
            if (step == 3) {
                when (current.get()) {
                    5L -> { srv.cancel(4); srv.cancel(6); srv.cancel(Long.MIN_VALUE + 1) }
                    7L -> srv.cancel(7)
                }
            }
            Thread.sleep(2)
        }
        val r5 = runCompress(srv, root, 5)()
        assertTrue("request 5: $r5", r5 is PdfResult.Ok)
        current.set(7)
        assertEquals(PdfResult.Err(PdfError.Cancelled), runCompress(srv, root, 7)())
    }

    /**
     * I1-35: the engine dies at a random moment around the start of each call (0-2 ms after the
     * bind, racing `s.events = events` / `if (s.lost)` against `markLost`). No call may miss the
     * death and wait for its 60 s time limit: each ends EngineCrashed or EngineUnavailable quickly.
     */
    @Test
    fun i1_35_deathAroundCallStartIsNeverMissed() {
        val rnd = Random(35)
        val silent = {
            object : IEngineService.Stub() {
                override fun pid() = 4242
                override fun run(requestId: Long, request: Bundle?, callback: IEngineCallback?) {}
                override fun cancel(requestId: Long) {}
            }
        }
        val conn = Connector(silent) { onLost ->
            val delayUs = rnd.nextLong(0, 2_000)
            Thread { TimeUnit.MICROSECONDS.sleep(delayUs); onLost() }.start()
        }
        val engine = RemoteEngine(conn, limits = EngineLimits(imageTotalMs = 60_000, stallMs = 60_000, totalMs = 60_000))
        repeat(150) { k ->
            val t0 = System.nanoTime()
            val r = engine.estimateImage(File(tmp.root, "d$k.jpg"))
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("call $k: $r", r == PdfEstimate.Err(PdfError.EngineCrashed) || r == PdfEstimate.Err(PdfError.EngineUnavailable))
            // Far below the 60 s limit a missed death would wait for; generous so load cannot reach it.
            assertTrue("call $k took $ms ms", ms < 20_000)
        }
    }
}
