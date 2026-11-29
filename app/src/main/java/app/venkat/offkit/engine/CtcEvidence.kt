package app.venkat.offkit.engine

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * The recognition model's evidence for one doubtful word (Enhanced engine, F1): for each time
 * step of the word's span (see `CtcDecoder` / `PaddlePipeline.addWords`), its [CTC_TOP_K] most
 * probable classes, blank included, with their probabilities. The corrector (UI process) scores
 * whole spellings over it with the CTC forward algorithm; a class not sent counts as
 * probability [CTC_FLOOR].
 *
 * Layout, as on the wire: [labels] is the word's label table (the distinct non-blank labels
 * that occur, one UTF-16 unit each); [data] holds, per step, [CTC_TOP_K] slots of two bytes:
 * the class (0 the blank, 1..`labels.length` the label `labels[v - 1]`, [EMPTY] an unused slot)
 * and its quantised probability ([quantise]). So a step costs 10 bytes, a 6-letter word of about
 * 15 steps about 150 bytes plus its table.
 *
 * Quantisation: one byte, log scale, `q = round(-ln(p) * Q_SCALE)` with `q = 255` at [CTC_FLOOR],
 * so a step is 0.036 nats and the rounding error at most 0.018 nats per entry, whatever the
 * size of the probability (a linear 1/255 step would lose all precision below 0.004, exactly
 * where the corrector's alternatives lie). Probabilities below the floor are not sent.
 *
 * Immutable; equal by content. Never shown, never saved.
 */
class CtcEvidence private constructor(val labels: String, private val data: ByteArray) {
    /** Time steps of the span. */
    val steps: Int get() = data.size / STEP_BYTES

    /** Bytes of [data] (what the wire carries besides [labels]). */
    val byteSize: Int get() = data.size

    /** A copy of the raw slots (for the wire). */
    fun bytes(): ByteArray = data.copyOf()

    /** ln P([label] at step [t]); a null [label] is the blank. Classes not sent give ln [CTC_FLOOR]. */
    fun logProb(t: Int, label: Char?): Double {
        val want = if (label == null) 0 else labels.indexOf(label).let { if (it < 0) return LN_FLOOR else it + 1 }
        val o = t * STEP_BYTES
        for (k in 0 until CTC_TOP_K) {
            val v = data[o + 2 * k].toInt() and 0xFF
            if (v == want) return dequantise(data[o + 2 * k + 1].toInt() and 0xFF)
        }
        return LN_FLOOR
    }

    override fun equals(other: Any?): Boolean = other is CtcEvidence && other.labels == labels && other.data.contentEquals(data)

    override fun hashCode(): Int = labels.hashCode() * 31 + data.contentHashCode()

    override fun toString(): String = "CtcEvidence(steps=$steps, labels=${labels.length})"

    companion object {
        /** Classes kept per time step (blank included). */
        const val CTC_TOP_K = 5

        /** Probability the receiver gives a class that was not sent (and the lowest one sent). */
        const val CTC_FLOOR = 1e-4

        /** Most time steps of one word's span; a longer span carries no evidence. */
        const val MAX_STEPS = 512

        /** Most labels in one table (byte values 1..254). */
        const val MAX_LABELS = 254

        /** Slot class byte of an unused slot. */
        const val EMPTY = 0xFF

        const val STEP_BYTES = 2 * CTC_TOP_K

        private val LN_FLOOR = ln(CTC_FLOOR)

        /** Quantisation steps per nat: 255 steps from p = 1 down to [CTC_FLOOR]. */
        val Q_SCALE: Double = 255.0 / -LN_FLOOR

        /** The byte for probability [p], or -1 when it is below [CTC_FLOOR] (or not a number). */
        fun quantise(p: Double): Int {
            if (p.isNaN() || p < CTC_FLOOR) return -1
            if (p >= 1.0) return 0
            return (-ln(p) * Q_SCALE).roundToInt().coerceIn(0, 255)
        }

        /** ln p for byte [q]. */
        fun dequantise(q: Int): Double = -q / Q_SCALE

        /** The probability for byte [q] (tests, diagnostics). */
        fun probability(q: Int): Double = exp(dequantise(q))

        /**
         * Evidence from a label table and raw slots, or null when malformed: no steps, more than
         * [MAX_STEPS], a size not a multiple of a step, a table over [MAX_LABELS] or with a
         * repeated label, or a slot class outside the table.
         */
        fun of(labels: String, data: ByteArray): CtcEvidence? {
            if (data.isEmpty() || data.size % STEP_BYTES != 0 || data.size / STEP_BYTES > MAX_STEPS) return null
            if (labels.length > MAX_LABELS || labels.toSet().size != labels.length) return null
            for (i in data.indices step 2) {
                val v = data[i].toInt() and 0xFF
                if (v != EMPTY && v > labels.length) return null
            }
            return CtcEvidence(labels, data.copyOf())
        }
    }
}
