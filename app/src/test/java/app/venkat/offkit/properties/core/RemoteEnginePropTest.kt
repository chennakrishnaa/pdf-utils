package app.venkat.offkit.properties.core

import android.os.Bundle
import android.os.RemoteException
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.engine.CompressionLevel
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfResult
import app.venkat.offkit.engine.remote.EngineConnector
import app.venkat.offkit.engine.remote.EngineLimits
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * [RemoteEngine] deadlines and delivery: FR-1 (frozen time is discounted from the limits, within
 * the budget), PI2-B (a request that never reached the engine is resent once, and a request is
 * never executed twice), FR-9 (a call waiting for the request lock is cancellable).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RemoteEnginePropTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val root: File by lazy { File(tmp.root, "cache/jobs").apply { mkdirs() } }

    private fun jobDir(): Triple<File, File, File> {
        val dir = File(root, "j${System.nanoTime()}").apply { File(this, "in").mkdirs() }
        val input = File(dir, "in/in_000.pdf").apply { writeText("%PDF") }
        return Triple(dir, input, File(dir, "output.pdf"))
    }

    private class Conn(val services: List<() -> IEngineService>) : EngineConnector {
        val connects = AtomicInteger()
        @Volatile var lost: (() -> Unit)? = null
        override fun connect(onLost: () -> Unit): IEngineService {
            lost = onLost
            val i = connects.getAndIncrement()
            return services[minOf(i, services.size - 1)]()
        }
        override fun disconnect() {}
        override fun kill(pid: Int) { lost?.invoke() }
    }

    private val noJob = object : JobControl {
        override fun progress(done: Int, total: Int) {}
        override fun isCancelled() = false
    }

    // ---------------------------------------------------------------- FR-1

    data class Gaps(val gapsMs: List<Long>)

    private val stall = 5_000L
    private val total = 12_000L
    private val maxFrozen = 20_000L

    /** The documented rule: a gap over FREEZE_GAP_MS counts only one poll (100 ms), within the budget. */
    private fun expectTimedOut(g: Gaps): Boolean {
        var budget = maxFrozen
        var sum = 0L
        for (gap in g.gapsMs) {
            var counted = gap
            if (gap > RemoteEngine.FREEZE_GAP_MS) {
                val d = minOf(gap - 100, budget)
                if (d > 0) { budget -= d; counted = gap - d }
            }
            sum += counted
            if (counted >= stall || sum >= total) return true
        }
        return false
    }

    @Test
    fun frozenTimeIsDiscountedFromTheLimitsExactlyWithinTheBudget() {
        val gen = { r: java.util.SplittableRandom ->
            Gaps(List(1 + r.nextInt(8)) {
                when (r.nextInt(5)) {
                    0 -> r.nextLong(0, 2_001)
                    1 -> r.pick(listOf(1_999L, 2_000L, 2_001L, 4_999L, 5_000L, 5_001L))
                    2 -> r.nextLong(2_001, 8_000)
                    3 -> r.nextLong(8_000, 25_000)
                    else -> r.nextLong(0, 600)
                }
            })
        }
        Prop.forAll("FR-1 discount", cases = 500, gen = gen, shrink = { g -> Prop.shrinkList(g.gapsMs).filter { it.isNotEmpty() }.map(::Gaps) }) { g ->
            val clock = AtomicLong(5_000_000_000L)
            val conn = Conn(listOf({
                object : IEngineService.Stub() {
                    override fun pid() = 4242
                    override fun run(requestId: Long, request: Bundle?, callback: IEngineCallback?) {
                        for (i in 1..g.gapsMs.size) callback!!.progress(requestId, i, g.gapsMs.size)
                        callback!!.result(requestId, EngineWire.encodeResult(PdfResult.Ok(1, 1)))
                    }
                    override fun cancel(requestId: Long) {}
                }
            }))
            val engine = RemoteEngine(conn, deathWaitMs = 1, limits = EngineLimits(stallMs = stall, totalMs = total),
                nanoTime = clock::get, maxFrozenMs = maxFrozen)
            val job = object : JobControl {
                override fun progress(done: Int, total: Int) { clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(g.gapsMs[done - 1])) }
                override fun isCancelled() = false
            }
            val (_, input, out) = jobDir()
            val result = engine.compress(input, CompressionLevel.LOW, out, job)
            val expected = if (expectTimedOut(g)) PdfResult.Err(PdfError.TimedOut) else PdfResult.Ok(1, 1)
            assertEquals(g.toString(), expected, result)
        }
    }

    // ---------------------------------------------------------------- PI2-B

    data class Delivery(val deadFirst: Int, val merge: Boolean, val level: CompressionLevel, val inputs: Int)

    @Test
    fun aRequestThatNeverReachedTheEngineIsResentOnceAndNeverRunsTwice() {
        Prop.forAll("PI2-B resend", cases = 500, gen = { r ->
            Delivery(r.nextInt(3), r.nextBoolean(), r.pick(CompressionLevel.entries), 1 + r.nextInt(3))
        }) { d ->
            val fake = FakePdfEngine()
            val dead = {
                object : IEngineService.Stub() {
                    override fun pid() = 4242
                    override fun run(requestId: Long, request: Bundle?, callback: IEngineCallback?) = throw RemoteException("dead")
                    override fun cancel(requestId: Long) {}
                }
            }
            val healthy = { EngineServer({ fake }, root, myPid = { 4242 }) }
            val conn = Conn(List(d.deadFirst) { dead } + healthy)
            val engine = RemoteEngine(conn)
            val (dir, input, out) = jobDir()
            val result = if (d.merge) {
                val more = (1 until d.inputs).map { File(dir, "in/in_00$it.pdf").apply { writeText("%PDF") } }
                engine.merge(listOf(input) + more, out, noJob)
            } else {
                engine.compress(input, d.level, out, noJob)
            }
            if (d.deadFirst < 2) {
                assertEquals(d.toString(), PdfResult.Ok(1, fake.outputContent.size.toLong()), result)
                assertEquals("executed exactly once: $d", 1, fake.calls.size)
            } else {
                assertEquals(d.toString(), PdfResult.Err(PdfError.EngineUnavailable), result)
                assertEquals("never executed: $d", 0, fake.calls.size)
                assertTrue(!out.exists())
            }
        }
    }

    // ---------------------------------------------------------------- FR-9

    @Test
    fun aCallWaitingForTheLockReturnsCancelledSoonAfterItsJobIsCancelled() {
        // Real time: each case waits up to a few hundred ms, so fewer cases.
        Prop.forAll("FR-9 cancellable lock wait", cases = 25, gen = { r -> r.nextLong(0, 150) }) { delayMs ->
            val started = CountDownLatch(1)
            val conn = Conn(listOf({
                object : IEngineService.Stub() {
                    override fun pid() = 4242
                    override fun run(requestId: Long, request: Bundle?, callback: IEngineCallback?) { started.countDown() }
                    override fun cancel(requestId: Long) {}
                }
            }))
            val engine = RemoteEngine(conn, pollMs = 10, cancelGraceMs = 30, deathWaitMs = 30)
            val holderCancelled = AtomicBoolean(false)
            val holderResult = AtomicReference<PdfResult>()
            val (_, in1, out1) = jobDir()
            val holder = Thread {
                holderResult.set(engine.compress(in1, CompressionLevel.LOW, out1, object : JobControl {
                    override fun progress(done: Int, total: Int) {}
                    override fun isCancelled() = holderCancelled.get()
                }))
            }.apply { start() }
            assertTrue(started.await(30, TimeUnit.SECONDS))
            val cancelled = AtomicBoolean(false)
            val (_, in2, out2) = jobDir()
            val waiterResult = AtomicReference<PdfResult>()
            val waiter = Thread {
                waiterResult.set(engine.compress(in2, CompressionLevel.LOW, out2, object : JobControl {
                    override fun progress(done: Int, total: Int) {}
                    override fun isCancelled() = cancelled.get()
                }))
            }.apply { start() }
            Thread.sleep(delayMs)
            val t0 = System.nanoTime()
            cancelled.set(true)
            // The join deadline only bounds a hang; tookMs is what the test checks.
            waiter.join(30_000)
            val tookMs = (System.nanoTime() - t0) / 1_000_000
            holderCancelled.set(true)
            holder.join(30_000)
            assertEquals(PdfResult.Err(PdfError.Cancelled), waiterResult.get())
            assertTrue("waiter took $tookMs ms after its cancel", tookMs < 500)
            assertEquals(PdfResult.Err(PdfError.Cancelled), holderResult.get())
        }
    }
}
