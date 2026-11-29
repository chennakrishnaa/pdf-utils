package app.venkat.offkit.ocr

import app.venkat.offkit.engine.CtcEvidence
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.ocr.paddle.CtcDecoder
import kotlin.math.exp

/**
 * Hand-built recognition output for invented words (F1 tests): a `T x C` softmax block over the
 * labels blank, a-z, A-Z, space, turned into [CtcEvidence] through the engine's own decoder.
 */
object CtcTestEvidence {
    val labels: List<String> = CtcDecoder.labels(('a'..'z').map { it.toString() } + ('A'..'Z').map { it.toString() })
    val classes: Int get() = labels.size

    fun index(c: Char?): Int = if (c == null) 0 else labels.indexOf(c.toString()).also { require(it > 0) { "no label $c" } }

    /** One step: the given probabilities, the rest of the mass (1 - their sum) spread evenly over the other classes. */
    fun step(probs: Map<Char?, Double>): FloatArray {
        val row = FloatArray(classes)
        val rest = (1.0 - probs.values.sum()).coerceAtLeast(0.0) / (classes - probs.size)
        for (c in 0 until classes) row[c] = rest.toFloat()
        for ((k, p) in probs) row[index(k)] = p.toFloat()
        return row
    }

    /**
     * A clean reading of [reading]: each letter on one step (0.95, blank 0.04) then a blank step
     * (blank 0.97, the letter 0.02). At the letter steps named in [unsure], the letter has
     * probability `first` and the listed alternatives theirs; the blank takes what is left but 0.01.
     */
    fun matrix(reading: String, unsure: Map<Int, Pair<Double, List<Pair<Char, Double>>>> = emptyMap()): FloatArray {
        val rows = ArrayList<FloatArray>()
        for ((i, ch) in reading.withIndex()) {
            val u = unsure[i]
            if (u == null) {
                rows += step(mapOf(ch to 0.95, null to 0.04))
            } else {
                val m = HashMap<Char?, Double>()
                m[ch] = u.first
                for ((a, p) in u.second) m[a] = p
                m[null] = 1.0 - 0.01 - m.values.sum()
                rows += step(m)
            }
            rows += step(mapOf(null to 0.97, ch to 0.02))
        }
        val out = FloatArray(rows.size * classes)
        for ((t, r) in rows.withIndex()) System.arraycopy(r, 0, out, t * classes, classes)
        return out
    }

    /** The evidence of a whole block. */
    fun evidence(m: FloatArray): CtcEvidence {
        val steps = m.size / classes
        return CtcDecoder.evidence(CtcDecoder.decode(m, 0, steps, classes, labels), 0, steps)!!
    }

    /**
     * A doubtful mark at [start] over [reading] whose letter [at] was read at [p] with [alt] at
     * `p * e^-gap` (so the CTC gap to the spelling with [alt] there is about [gap] nats).
     */
    fun mark(start: Int, reading: String, at: Int, alt: Char, gap: Double = 2.0, p: Double = 0.45): OcrMark =
        OcrMark(start, start + reading.length, OcrMarkKind.DOUBTFUL, ctc = evidence(matrix(reading, mapOf(at to (p to listOf(alt to p * exp(-gap)))))))

    /** A doubtful mark over [reading] with evidence and no plausible alternative anywhere. */
    fun plain(start: Int, reading: String): OcrMark = OcrMark(start, start + reading.length, OcrMarkKind.DOUBTFUL, ctc = evidence(matrix(reading)))
}
