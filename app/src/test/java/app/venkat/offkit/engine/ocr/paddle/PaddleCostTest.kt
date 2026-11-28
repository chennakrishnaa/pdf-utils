package app.venkat.offkit.engine.ocr.paddle

import app.venkat.offkit.engine.JobControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType

/**
 * The pure-Kotlin cost of the pipeline on a 12-megapixel page (4000 x 3000) with fake models
 * that return instantly: an all-white page and a text-dense one (two columns of 75 lines each).
 * Prints wall time and the heap peak above the baseline (sum of the heap pools' peaks, an
 * upper bound); asserts only that the results are right. The fakes' own arrays are allocated
 * once, before measuring.
 */
class PaddleCostTest {
    private val dict = PaddleFixtures.dictionary()
    private val labels = CtcDecoder.labels(dict)
    private val pw = 4000
    private val ph = 3000

    private fun measure(name: String, block: () -> Int) {
        repeat(2) { block() }   // warm up the JIT
        val pools = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == MemoryType.HEAP }
        System.gc()
        val base = pools.sumOf { it.usage.used }
        pools.forEach { it.resetPeakUsage() }
        val t0 = System.nanoTime()
        val n = block()
        val ms = (System.nanoTime() - t0) / 1e6
        val peak = pools.sumOf { it.peakUsage.used }
        println("PaddleCostTest $name: lines=$n time=%.0f ms heapPeakAboveBase=%.1f MB".format(ms, (peak - base) / 1e6))
    }

    @Test
    fun whitePage() {
        val page = ByteArray(pw * ph) { -1 }
        val det = PaddleInference { _, s -> PaddleTensor(FloatArray(s[2] * s[3]), intArrayOf(1, 1, s[2], s[3])) }
        val p = PaddlePipeline(det, { _, _ -> error("no rec") }, dict)
        measure("white 12MP") { p.recognize(page, pw, ph, JobControl.None).size.also { assertEquals(0, it) } }
    }

    @Test
    fun textDensePage() {
        // Page: black text-like bars; det map (1600 x 1216): matching bars at det scale.
        val page = ByteArray(pw * ph) { -1 }
        val (dw, dh) = PaddlePipeline.detSize(pw, ph)
        val map = FloatArray(dw * dh)
        val sx = dw.toDouble() / pw; val sy = dh.toDouble() / ph
        for (col in 0 until 2) for (r in 0 until 75) {
            val x0 = 200 + col * 1900; val x1 = x0 + 1700; val y0 = 100 + r * 37; val y1 = y0 + 20
            for (y in y0 until y1) for (x in x0 until x1) if ((x / 14) % 5 != 4) page[y * pw + x] = 0
            for (y in (y0 * sy).toInt() until (y1 * sy).toInt()) for (x in (x0 * sx).toInt() until (x1 * sx).toInt()) map[y * dw + x] = 0.9f
        }
        val det = PaddleInference { _, s -> assertEquals(dh, s[2]); PaddleTensor(map, intArrayOf(1, 1, dh, dw)) }
        val text = "The quick brown fox jumps over the lazy dog again and again"
        val cache = HashMap<Int, PaddleTensor>()
        val reader = PaddleFixtures.recReading(labels, text)
        val rec = PaddleInference { i, s -> cache.getOrPut(s[0] * 100000 + s[3]) { reader.run(i, s) } }
        val p = PaddlePipeline(det, rec, dict)
        measure("text-dense 12MP (150 boxes)") {
            val lines = p.recognize(page, pw, ph, JobControl.None)
            assertTrue(lines.all { l -> l.words.joinToString(" ") { it.text } == text })
            lines.size.also { assertEquals(150, it) }
        }
    }
}
