package app.venkat.offkit.engine.ocr.paddle

/** A decoded recognition line: [text] and one probability per character of it. */
internal class Decoded(val text: String, val probs: FloatArray) {
    /** Mean character probability, 0 when nothing was read. */
    val score: Double get() = if (probs.isEmpty()) 0.0 else probs.sumOf { it.toDouble() } / probs.size
}

/**
 * Greedy CTC decoding of one `T x C` softmax block: argmax per step (first maximum wins), drop
 * blanks (index 0) and repeats of the previous step's index; each emitted character keeps the
 * maximum probability of the step that emitted it. Indices at or past [labels].size are ignored
 * (they still count as the previous index), as in the prototype.
 */
internal object CtcDecoder {
    /** Recognition labels for [dictionary]: blank, the entries, then a space. */
    fun labels(dictionary: List<String>): List<String> = listOf("") + dictionary + listOf(" ")

    fun decode(data: FloatArray, offset: Int, steps: Int, classes: Int, labels: List<String>): Decoded {
        val sb = StringBuilder()
        var probs = FloatArray(16)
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
            }
            prev = best
        }
        return Decoded(sb.toString(), probs.copyOf(n))
    }
}
