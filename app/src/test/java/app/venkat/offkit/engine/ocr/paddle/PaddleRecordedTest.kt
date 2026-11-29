package app.venkat.offkit.engine.ocr.paddle

import app.venkat.offkit.engine.JobControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * End to end against the Python prototype on one synthetic page (fixtures and the script that
 * recorded them: src/test/resources/paddle/README.md). The fake detection returns the recorded
 * probability map; the fake recognition first checks that the Kotlin crops of each batch match
 * the Python crops, then replays the recorded argmax / max per time step.
 */
class PaddleRecordedTest {
    @Test
    fun matchesPythonPrototype() {
        val page = PaddleFixtures.gray("page.gray.gz")
        val (pw, ph, prob) = PaddleFixtures.prob()
        val batches = PaddleFixtures.batches()
        val dict = PaddleFixtures.dictionary()
        val classes = dict.size + 2
        var detInputChecked = false
        val det = PaddleInference { input, shape ->
            assertEquals(listOf(1, 3, ph, pw), shape.toList())
            // channel 0 of pixel 0 is (v/255 - 0.485) / 0.229 of the resized page
            val v = (PaddleFixtures.gray("det_resized.gray.gz").px[0].toInt() and 0xFF) / 255f
            assertEquals((v - 0.485f) / 0.229f, input[0], 1e-6f)
            detInputChecked = true
            PaddleTensor(prob, intArrayOf(1, 1, ph, pw))
        }
        var call = 0
        val mads = ArrayList<Double>()
        val rec = PaddleInference { input, shape ->
            val b = batches[call++]
            assertEquals(listOf(b.n, 3, 48, b.width), shape.toList())
            val plane = 48 * b.width
            for (k in 0 until b.n) {
                var sum = 0.0
                for (i in 0 until plane) {
                    val want = (b.input[k * plane + i].toInt() and 0xFF) / 127.5 - 1
                    val o = k * 3 * plane + i
                    sum += abs(input[o] - want)
                    assertEquals(input[o], input[o + plane], 0f)
                    assertEquals(input[o], input[o + 2 * plane], 0f)
                }
                mads.add(sum / plane)
            }
            val data = FloatArray(b.n * b.steps * classes)
            for (k in 0 until b.n) for (t in 0 until b.steps) data[(k * b.steps + t) * classes + b.argmax[k][t]] = b.max[k][t]
            PaddleTensor(data, intArrayOf(b.n, b.steps, classes))
        }
        val lines = PaddlePipeline(det, rec, dict).recognize(page.px, page.w, page.h, JobControl.None)
        assertTrue(detInputChecked)
        assertEquals(batches.size, call)
        println("PaddleRecordedTest crop MAD per crop: " + mads.joinToString { "%.5f".format(it) })
        assertTrue("crop MAD ${mads.max()}", mads.max() < 0.01)

        val expected = PaddleFixtures.stream("expected.txt").reader(Charsets.UTF_8).readLines().filter { it.isNotEmpty() }
        assertEquals(expected.size, lines.size)
        for ((e, l) in expected.zip(lines)) {
            val (para, score, text) = e.split('\t')
            assertEquals(text, l.words.joinToString(" ") { it.text })
            assertEquals(para == "1", l.newParagraph)
            for (w in l.words) assertEquals(score.toDouble(), w.lineConfidence / 100.0, 0.02)
            for (w in l.words) assertTrue(w.confidence <= w.lineConfidence + 1e-3f)
            println("PaddleRecordedTest line: py=$score kt=${l.words.first().lineConfidence / 100} $text")
        }
    }
}
