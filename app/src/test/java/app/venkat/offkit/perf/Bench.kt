package app.venkat.offkit.perf

import org.junit.Assume
import java.io.File
import java.util.Locale

/**
 * A minimal JVM micro-benchmark harness for the P0 baseline (perf/BASELINE.md). No dependencies
 * beyond JUnit: benchmarks are ordinary JUnit 4 tests that run only when the environment variable
 * `OFFKIT_BENCH=1` is set ([gate]); otherwise each test is reported as skipped.
 *
 * Method ([run]): the block is called until both [MIN_WARMUP] calls and [WARMUP_NANOS] have
 * passed (JIT warm-up), then calibrated: a sample repeats the block `ops` times so that one sample
 * lasts at least [MIN_SAMPLE_NANOS] (fast operations are batched, slow ones are one call per
 * sample). Then at least [MIN_SAMPLES] samples are timed; median and min per operation are
 * reported. Every result is passed to [consume] so the JIT cannot drop the work.
 *
 * Output: one `BENCH` line per benchmark on stdout (shown with `gradle -i`) and the same row
 * appended to `build/perf/bench.tsv` of the app module (the test JVM's working directory).
 */
object Bench {
    const val MIN_WARMUP = 3
    const val WARMUP_NANOS = 1_000_000_000L
    const val MIN_SAMPLE_NANOS = 20_000_000L
    const val MIN_SAMPLES = 10

    val enabled: Boolean get() = System.getenv("OFFKIT_BENCH") == "1"

    /** Skips the calling test unless `OFFKIT_BENCH=1`. Call it first in every benchmark (an `@Before`). */
    fun gate() = Assume.assumeTrue("benchmarks run only with OFFKIT_BENCH=1", enabled)

    @Volatile
    private var sink = 0

    /** Keeps [x] alive as far as the JIT can tell (identity hash: cheap, forces materialisation). */
    fun consume(x: Any?) {
        sink = sink xor System.identityHashCode(x)
    }

    fun consume(x: Int) {
        sink = sink xor x
    }

    class Result(val name: String, val input: String, val medianNs: Double, val minNs: Double, val samples: Int, val opsPerSample: Int)

    private val out: File by lazy {
        File("build/perf").apply { mkdirs() }.resolve("bench.tsv").also { f ->
            if (!f.exists()) f.writeText("benchmark\tinput\tmedian_ns\tmin_ns\tsamples\tops_per_sample\n")
        }
    }

    /** Times [block] (see the class comment); [input] describes the input size for the table. */
    fun run(name: String, input: String, minSamples: Int = MIN_SAMPLES, block: () -> Any?): Result {
        // Warm-up.
        val w0 = System.nanoTime()
        var calls = 0
        var last = 0L
        while (calls < MIN_WARMUP || System.nanoTime() - w0 < WARMUP_NANOS) {
            val t = System.nanoTime()
            consume(block())
            last = System.nanoTime() - t
            calls++
            if (calls >= MIN_WARMUP && last > WARMUP_NANOS) break // very slow op: a few calls are warm-up enough
        }
        val ops = if (last >= MIN_SAMPLE_NANOS) 1 else (MIN_SAMPLE_NANOS / maxOf(1L, last)).toInt().coerceIn(1, 10_000_000)
        val samples = DoubleArray(minSamples)
        for (s in 0 until minSamples) {
            val t = System.nanoTime()
            for (k in 0 until ops) consume(block())
            samples[s] = (System.nanoTime() - t).toDouble() / ops
        }
        return record(name, input, samples, ops)
    }

    /** Records externally timed [samplesNs] (one value per operation) as a row. */
    fun record(name: String, input: String, samplesNs: DoubleArray, opsPerSample: Int = 1): Result {
        val sorted = samplesNs.sortedArray()
        val n = sorted.size
        val median = if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2
        val r = Result(name, input, median, sorted[0], n, opsPerSample)
        val line = String.format(
            Locale.ROOT, "BENCH %-48s | %-44s | median %12s | min %12s | n=%d x%d",
            name, input, fmt(median), fmt(sorted[0]), n, opsPerSample,
        )
        println(line)
        synchronized(this) {
            out.appendText(String.format(Locale.ROOT, "%s\t%s\t%.1f\t%.1f\t%d\t%d\n", name, input, median, sorted[0], n, opsPerSample))
        }
        return r
    }

    /** Free-form note line (e.g. a derived split) on stdout and in the TSV as a comment. */
    fun note(text: String) {
        println("BENCH-NOTE $text")
        synchronized(this) { out.appendText("# $text\n") }
    }

    fun fmt(ns: Double): String = when {
        ns >= 1e9 -> String.format(Locale.ROOT, "%.2f s", ns / 1e9)
        ns >= 1e6 -> String.format(Locale.ROOT, "%.2f ms", ns / 1e6)
        ns >= 1e3 -> String.format(Locale.ROOT, "%.2f us", ns / 1e3)
        else -> String.format(Locale.ROOT, "%.0f ns", ns)
    }

    fun median(v: DoubleArray): Double {
        val s = v.sortedArray()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
    }
}
