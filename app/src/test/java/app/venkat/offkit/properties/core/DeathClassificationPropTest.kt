package app.venkat.offkit.properties.core

import android.os.Bundle
import app.venkat.offkit.engine.CompressionLevel
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfResult
import app.venkat.offkit.engine.remote.EngineConnector
import app.venkat.offkit.engine.remote.EngineLimits
import app.venkat.offkit.engine.remote.IEngineCallback
import app.venkat.offkit.engine.remote.IEngineService
import app.venkat.offkit.engine.remote.RemoteEngine
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.SplittableRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * PI4R-1, T22R-1, FR-1/FR-3: for any interleaving of scheduling gaps, freezes and cached /
 * foreground changes ending in an engine death, [RemoteEngine] classifies the death as
 * `EngineCrashed` or `EngineUnavailable` exactly as its documented rule says. The clock is
 * virtual (moved only by the steps), so every gap is exact and the run takes no real time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DeathClassificationPropTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** One step: optionally change the "app is cached" flag, then let [gapMs] pass. */
    data class Step(val setCached: Boolean?, val gapMs: Long)
    data class Scenario(val startCached: Boolean, val steps: List<Step>)

    private fun gap(r: SplittableRandom): Long = when (r.nextInt(7)) {
        0 -> r.nextLong(0, 1_500)
        1 -> r.nextLong(1_900, 2_101)
        2 -> r.pick(listOf(1_000L, 2_000L, 2_001L, 4_999L, 5_000L, 9_999L, 10_000L, 10_001L))
        3 -> r.nextLong(2_001, 10_000)
        4 -> r.nextLong(10_000, 300_000)
        else -> r.pick(listOf(100L, 500L, 1_000L))
    }

    private fun scenario(r: SplittableRandom) = Scenario(
        r.chance(0.2),
        List(1 + r.nextInt(8)) { Step(if (r.chance(0.35)) r.nextBoolean() else null, gap(r)) },
    )

    private fun shrink(s: Scenario): Sequence<Scenario> =
        Prop.shrinkList(s.steps).filter { it.isNotEmpty() }.map { s.copy(steps = it) } +
            sequenceOf(s.copy(startCached = false)).filter { s.startCached }

    /** The documented rule (class KDoc of [RemoteEngine]), written out over a virtual clock. */
    private fun expected(s: Scenario): PdfError {
        val freezeGap = RemoteEngine.FREEZE_GAP_MS
        var t = 0L
        var real = s.startCached
        var sampled = real
        var nextSample = t + RemoteEngine.BACKGROUND_SAMPLE_MS
        var lastWake = t
        var thawedAt: Long? = null
        fun wake() {
            val g = t - lastWake
            lastWake = t
            if (g > freezeGap) {
                if (sampled) thawedAt = t
                nextSample = t
            }
            if (g >= EngineLimits.FROZEN_DEATH_GAP_MS) thawedAt = t
            if (t >= nextSample) { sampled = real; nextSample = t + RemoteEngine.BACKGROUND_SAMPLE_MS }
        }
        for (step in s.steps) {
            wake()
            step.setCached?.let { real = it }
            t += step.gapMs
            wake()
        }
        wake()
        val afterThaw = thawedAt?.let { t - it < RemoteEngine.THAW_WINDOW_MS } ?: false
        return if (afterThaw || real) PdfError.EngineUnavailable else PdfError.EngineCrashed
    }

    private fun run(s: Scenario): PdfError {
        val clock = AtomicLong(1_000_000_000L)
        val cached = AtomicBoolean(s.startCached)
        val conn = object : EngineConnector {
            override fun connect(onLost: () -> Unit): IEngineService {
                lastLost = onLost
                return object : IEngineService.Stub() {
                    override fun pid() = 4242
                    override fun run(requestId: Long, request: Bundle?, callback: IEngineCallback?) {
                        for (i in 1..s.steps.size) callback!!.progress(requestId, i, s.steps.size)
                    }
                    override fun cancel(requestId: Long) {}
                }
            }
            override fun disconnect() {}
            override fun kill(pid: Int) { lastLost?.invoke() }
        }
        val engine = RemoteEngine(conn, nanoTime = clock::get, inBackground = cached::get)
        val job = object : JobControl {
            override fun progress(done: Int, total: Int) {
                val step = s.steps[done - 1]
                step.setCached?.let(cached::set)
                clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(step.gapMs))
                if (done == total) lastLost!!.invoke()
            }
            override fun isCancelled() = false
        }
        val dir = File(tmp.root, "cache/jobs/j${System.nanoTime()}").apply { mkdirs() }
        val input = File(dir, "in.pdf").apply { writeText("%PDF") }
        val result = engine.compress(input, CompressionLevel.LOW, File(dir, "output.pdf"), job)
        return (result as PdfResult.Err).error
    }

    @Volatile private var lastLost: (() -> Unit)? = null

    @Test
    fun deathIsClassifiedByTheDocumentedRuleForAnyGapInterleaving() {
        Prop.forAll("death classification == model", cases = 600, gen = ::scenario, shrink = ::shrink) { s ->
            assertEquals(s.toString(), expected(s), run(s))
        }
    }

    @Test
    fun aForegroundAppWithGapsUnderTheFrozenDeathGapAlwaysSeesEngineCrashed() {
        // PI4R-1: never cached, every gap < FROZEN_DEATH_GAP_MS: a death is the engine's crash.
        val gen = { r: SplittableRandom ->
            Scenario(false, List(1 + r.nextInt(8)) { Step(null, r.nextLong(0, EngineLimits.FROZEN_DEATH_GAP_MS)) })
        }
        Prop.forAll("foreground crash is EngineCrashed", cases = 500, gen = gen, shrink = ::shrink) { s ->
            assertEquals(s.toString(), PdfError.EngineCrashed, run(s))
        }
    }

    @Test
    fun aCachedAppAtDeathOrARecentLongFreezeAlwaysSeesEngineUnavailable() {
        // FR-1/FR-3: cached at death, or a gap >= FROZEN_DEATH_GAP_MS ending < THAW_WINDOW_MS before it.
        Prop.forAll("unavailable when cached or just thawed", cases = 500, gen = ::scenario, shrink = ::shrink) { s ->
            val cachedAtEnd = s.steps.fold(s.startCached) { c, st -> st.setCached ?: c }
            var sinceLong: Long? = null
            for (st in s.steps) {
                sinceLong = sinceLong?.plus(st.gapMs)
                if (st.gapMs >= EngineLimits.FROZEN_DEATH_GAP_MS) sinceLong = 0
            }
            val justThawed = sinceLong != null && sinceLong < RemoteEngine.THAW_WINDOW_MS
            if (cachedAtEnd || justThawed) assertEquals(s.toString(), PdfError.EngineUnavailable, run(s))
        }
    }
}
