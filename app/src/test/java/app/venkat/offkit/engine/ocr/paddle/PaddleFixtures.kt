package app.venkat.offkit.engine.ocr.paddle

import app.venkat.offkit.engine.JobControl
import java.io.DataInputStream
import java.util.zip.GZIPInputStream

/** Readers for the recorded fixtures in `src/test/resources/paddle` (format: README.md there). */
internal object PaddleFixtures {
    fun stream(name: String): DataInputStream {
        val s = PaddleFixtures::class.java.getResourceAsStream("/paddle/$name") ?: error("missing fixture $name")
        return DataInputStream(if (name.endsWith(".gz")) GZIPInputStream(s).buffered() else s.buffered())
    }

    class Gray(val w: Int, val h: Int, val px: ByteArray)

    fun gray(name: String): Gray = stream(name).use { s ->
        val w = s.readInt(); val h = s.readInt()
        Gray(w, h, ByteArray(w * h).also { s.readFully(it) })
    }

    /** The recorded probability map, dequantised (q / 255) exactly as the Python run used it. */
    fun prob(): Triple<Int, Int, FloatArray> = stream("det_prob.u8.gz").use { s ->
        val h = s.readInt(); val w = s.readInt()
        val q = ByteArray(w * h).also { s.readFully(it) }
        Triple(w, h, FloatArray(w * h) { (q[it].toInt() and 0xFF).toFloat() / 255f })
    }

    class Batch(val n: Int, val width: Int, val steps: Int, val input: ByteArray, val argmax: Array<ShortArray>, val max: Array<FloatArray>)

    fun batches(): List<Batch> = stream("rec_batches.bin.gz").use { s ->
        List(s.readInt()) {
            val n = s.readInt(); val w = s.readInt(); val t = s.readInt()
            val input = ByteArray(n * 48 * w).also { s.readFully(it) }
            val am = arrayOfNulls<ShortArray>(n); val mx = arrayOfNulls<FloatArray>(n)
            for (k in 0 until n) {
                am[k] = ShortArray(t) { s.readShort() }
                mx[k] = FloatArray(t) { s.readFloat() }
            }
            Batch(n, w, t, input, am.requireNoNulls(), mx.requireNoNulls())
        }
    }

    fun dictionary(): List<String> = stream("en_dict.txt").reader(Charsets.UTF_8).readLines()

    class CancelAfter(private var polls: Int) : JobControl {
        var count = 0
        override fun progress(done: Int, total: Int) {}
        override fun isCancelled(): Boolean { count++; return count > polls }
    }

    /** A recognition fake that reads every crop as [text] at probability [p] (one step per char). */
    fun recReading(labels: List<String>, text: String, p: Float = 0.9f) = PaddleInference { _, shape ->
        val n = shape[0]; val c = labels.size
        val steps = maxOf(1, shape[3] / 8)
        val data = FloatArray(n * steps * c)
        for (k in 0 until n) for (t in 0 until steps) {
            // char, blank, char, blank ...: each character once
            val ch = t / 2
            val idx = if (t % 2 == 0 && ch < text.length) labels.indexOf(text[ch].toString()) else 0
            data[(k * steps + t) * c + idx] = if (idx == 0) 1f else p
        }
        PaddleTensor(data, intArrayOf(n, steps, c))
    }
}
