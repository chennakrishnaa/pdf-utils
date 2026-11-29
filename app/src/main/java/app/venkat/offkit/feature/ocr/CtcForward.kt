package app.venkat.offkit.feature.ocr

import app.venkat.offkit.engine.CtcEvidence
import kotlin.math.exp
import kotlin.math.ln1p
import kotlin.math.max

/**
 * The CTC forward algorithm over a word's evidence (pure Kotlin, no Android types): the log
 * probability that the model's output over the span spells exactly a given string, summed over
 * every alignment (the standard recursion over the string with a blank before, between and
 * after its characters; a character may repeat over steps; two equal neighbours need a blank
 * between them). Classes the evidence does not hold count as [CtcEvidence.CTC_FLOOR].
 */
object CtcForward {
    /** ln P([text] | [ev]), or negative infinity when no alignment fits (the text is longer than the span allows). */
    fun logProb(ev: CtcEvidence, text: String): Double = logProb(ev.steps, text) { t, c -> ev.logProb(t, c) }

    /** The same over any emission table: [emit] gives ln P(label at step), a null label the blank. */
    fun logProb(steps: Int, text: String, emit: (Int, Char?) -> Double): Double {
        if (steps <= 0) return Double.NEGATIVE_INFINITY
        val n = 2 * text.length + 1
        // ext[s]: null at even s (blank), text[(s - 1) / 2] at odd s.
        fun label(s: Int): Char? = if (s % 2 == 0) null else text[s / 2]
        var a = DoubleArray(n) { Double.NEGATIVE_INFINITY }
        var b = DoubleArray(n)
        a[0] = emit(0, null)
        if (n > 1) a[1] = emit(0, label(1))
        for (t in 1 until steps) {
            for (s in 0 until n) {
                var v = a[s]
                if (s >= 1) v = logAdd(v, a[s - 1])
                if (s >= 2 && s % 2 == 1 && text[s / 2] != text[s / 2 - 1]) v = logAdd(v, a[s - 2])
                b[s] = if (v == Double.NEGATIVE_INFINITY) v else v + emit(t, label(s))
            }
            val tmp = a; a = b; b = tmp
        }
        return if (n > 1) logAdd(a[n - 1], a[n - 2]) else a[0]
    }

    /** ln(e^x + e^y), exact at negative infinity. */
    fun logAdd(x: Double, y: Double): Double {
        if (x == Double.NEGATIVE_INFINITY) return y
        if (y == Double.NEGATIVE_INFINITY) return x
        val m = max(x, y)
        return m + ln1p(exp(-(kotlin.math.abs(x - y))))
    }
}
