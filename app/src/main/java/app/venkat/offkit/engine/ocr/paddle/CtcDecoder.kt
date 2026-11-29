package app.venkat.offkit.engine.ocr.paddle

import app.venkat.offkit.engine.ocr.OcrAlternative
import app.venkat.offkit.engine.ocr.OcrChar

/**
 * A decoded recognition line: [text], one probability per character of it ([probs]) and, in the
 * same order, each character with the alternatives the model saw at its step ([chars]).
 */
internal class Decoded(val text: String, val probs: FloatArray, val chars: List<OcrChar> = emptyList()) {
    /** Mean character probability, 0 when nothing was read. */
    val score: Double get() = if (probs.isEmpty()) 0.0 else probs.sumOf { it.toDouble() } / probs.size
}

/**
 * Greedy CTC decoding of one `T x C` softmax block: argmax per step (first maximum wins), drop
 * blanks (index 0) and repeats of the previous step's index; each emitted character keeps the
 * maximum probability of the step that emitted it. Indices at or past [labels].size are ignored
 * (they still count as the previous index), as in the prototype.
 *
 * Per character ([Decoded.chars]): the step that emitted it (the first step of a run of the same
 * index) also gives its [ALTERNATIVES] most probable other characters, highest first (ties: the
 * lower index first), never the blank, the character itself or an index past [labels].
 */
internal object CtcDecoder {
    /** Alternatives kept per emitted character. */
    const val ALTERNATIVES = 3

    /** Recognition labels for [dictionary]: blank, the entries, then a space. */
    fun labels(dictionary: List<String>): List<String> = listOf("") + dictionary + listOf(" ")

    fun decode(data: FloatArray, offset: Int, steps: Int, classes: Int, labels: List<String>): Decoded {
        val sb = StringBuilder()
        var probs = FloatArray(16)
        val chars = ArrayList<OcrChar>()
        var n = 0
        var prev = 0
        for (t in 0 until steps) {
            val o = offset + t * classes
            var best = 0
            var bestP = data[o]
            for (c in 1 until classes) if (data[o + c] > bestP) { bestP = data[o + c]; best = c }
            if (best != 0 && best != prev && best < labels.size) {
                val s = labels[best]
                sb.append(s)
                // A multi-code-unit entry (none in the English list) still counts as one character.
                if (n == probs.size) probs = probs.copyOf(n * 2)
                probs[n++] = bestP
                chars.add(OcrChar(s, bestP, alternatives(data, o, classes, best, labels)))
            }
            prev = best
        }
        return Decoded(sb.toString(), probs.copyOf(n), chars)
    }

    /** The [ALTERNATIVES] most probable labels of the step at [o] other than blank and [best]. */
    private fun alternatives(data: FloatArray, o: Int, classes: Int, best: Int, labels: List<String>): List<OcrAlternative> {
        val idx = IntArray(ALTERNATIVES) { -1 }
        val p = FloatArray(ALTERNATIVES)
        val last = minOf(classes, labels.size)
        for (c in 1 until last) {
            if (c == best) continue
            val v = data[o + c]
            if (idx[ALTERNATIVES - 1] >= 0 && v <= p[ALTERNATIVES - 1]) continue
            var k = ALTERNATIVES - 1
            while (k > 0 && (idx[k - 1] < 0 || v > p[k - 1])) {
                idx[k] = idx[k - 1]; p[k] = p[k - 1]; k--
            }
            idx[k] = c; p[k] = v
        }
        return (0 until ALTERNATIVES).filter { idx[it] >= 0 }.map { OcrAlternative(labels[idx[it]], p[it]) }
    }
}
