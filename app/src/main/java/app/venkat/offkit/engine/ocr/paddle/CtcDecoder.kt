package app.venkat.offkit.engine.ocr.paddle

import app.venkat.offkit.engine.CtcEvidence
import app.venkat.offkit.engine.ocr.OcrAlternative
import app.venkat.offkit.engine.ocr.OcrChar

/**
 * A decoded recognition line: [text], one probability per character of it ([probs]) and, in the
 * same order, each character with the alternatives the model saw at its step ([chars]). With
 * per-step data ([steps] > 0): for each time step its [CtcEvidence.CTC_TOP_K] most probable
 * classes ([topClasses], -1 for an empty slot) and their quantised probabilities ([topQ]).
 */
internal class Decoded(
    val text: String,
    val probs: FloatArray,
    val chars: List<OcrChar> = emptyList(),
    val steps: Int = 0,
    val topClasses: ShortArray = ShortArray(0),
    val topQ: ByteArray = ByteArray(0),
    val labels: List<String> = emptyList(),
) {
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
 * index, [OcrChar.step]) also gives its [ALTERNATIVES] most probable other characters, highest
 * first (ties: the lower index first), never the blank, the character itself or an index past
 * [labels].
 *
 * Per step ([Decoded.topClasses], [Decoded.topQ]): the [CtcEvidence.CTC_TOP_K] most probable
 * classes, the blank included (ties: the lower index first), probabilities quantised with
 * [CtcEvidence.quantise]; a class below [CtcEvidence.CTC_FLOOR] leaves its slot empty.
 * [evidence] cuts a word's time span out of these (the span is defined in
 * [PaddlePipeline.addWords]).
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
        val k = CtcEvidence.CTC_TOP_K
        val topC = ShortArray(steps * k)
        val topQ = ByteArray(steps * k)
        val tp = FloatArray(k)
        var n = 0
        var prev = 0
        for (t in 0 until steps) {
            val o = offset + t * classes
            // One pass: the top K and the argmax (first maximum) of the step.
            val r = topK(data, o, classes, topC, t * k, tp)
            val best = r and ARGMAX_MASK
            val bestP = data[o + best]
            // The step's own top K (read before quantisation empties slots) gives the
            // alternatives when it holds enough of them and no value is NaN; else they are scanned.
            val alts = if (best != 0 && best != prev && best < labels.size) {
                (if (r and NAN_SEEN == 0) alternativesFromTop(topC, t * k, tp, classes, best, labels) else null)
                    ?: alternatives(data, o, classes, best, labels)
            } else null
            for (j in 0 until k) {
                val q = if (topC[t * k + j] < 0) -1 else CtcEvidence.quantise(tp[j].toDouble())
                if (q < 0) topC[t * k + j] = -1 else topQ[t * k + j] = q.toByte()
            }
            if (alts != null) {
                val s = labels[best]
                sb.append(s)
                // A multi-code-unit entry (none in the English list) still counts as one character.
                if (n == probs.size) probs = probs.copyOf(n * 2)
                probs[n++] = bestP
                chars.add(OcrChar(s, bestP, alts, t))
            }
            prev = best
        }
        return Decoded(sb.toString(), probs.copyOf(n), chars, steps, topC, topQ, labels)
    }

    private const val ARGMAX_MASK = 0x7FFFFFFF
    private const val NAN_SEEN = 1 shl 31

    /**
     * The `p.size` most probable classes of the step at [o] into [cls] from [at] (-1 for none),
     * probabilities into [p]. Returns the step's argmax over all [classes] (first maximum:
     * `data[o + c] > best` from class 0), or-ed with [NAN_SEEN] when a value the top K looked at
     * is NaN.
     */
    private fun topK(data: FloatArray, o: Int, classes: Int, cls: ShortArray, at: Int, p: FloatArray): Int {
        val k = p.size
        var filled = 0
        var best = 0
        var bestP = data[o]
        var nan = false
        val cap = minOf(classes, Short.MAX_VALUE.toInt())
        for (c in 0 until cap) {
            val v = data[o + c]
            if (v > bestP) { bestP = v; best = c }
            if (v != v) nan = true
            if (filled == k && !(v > p[k - 1])) continue
            var j = if (filled < k) filled++ else k - 1
            while (j > 0 && v > p[j - 1]) {
                cls[at + j] = cls[at + j - 1]; p[j] = p[j - 1]; j--
            }
            cls[at + j] = c.toShort(); p[j] = v
        }
        for (j in filled until k) cls[at + j] = -1
        for (c in cap until classes) if (data[o + c] > bestP) { bestP = data[o + c]; best = c }
        return if (nan) best or NAN_SEEN else best
    }

    /**
     * [alternatives] read off the step's top K (classes at [at] in [cls], values in [p], before
     * quantisation), or null when it cannot be: fewer than [ALTERNATIVES] eligible entries in it,
     * or labels past the top K's class cap. With no NaN both rank by value, ties to the lower
     * index (I1-18), so the first eligible entries of the top K are the alternatives.
     */
    private fun alternativesFromTop(cls: ShortArray, at: Int, p: FloatArray, classes: Int, best: Int, labels: List<String>): List<OcrAlternative>? {
        val last = minOf(classes, labels.size)
        if (last > Short.MAX_VALUE.toInt()) return null
        var out: ArrayList<OcrAlternative>? = null
        for (j in p.indices) {
            val c = cls[at + j].toInt()
            if (c <= 0 || c == best || c >= last) continue
            if (out == null) out = ArrayList(ALTERNATIVES)
            out.add(OcrAlternative(labels[c], p[j]))
            if (out.size == ALTERNATIVES) return out
        }
        return null
    }

    /**
     * The evidence of steps [from] (inclusive) to [until] (exclusive) of [d], or null when the
     * span is empty or over [CtcEvidence.MAX_STEPS] steps, [d] has no per-step data, or the label
     * table would exceed [CtcEvidence.MAX_LABELS]. A class past [Decoded.labels], or whose label
     * is not one UTF-16 unit, becomes an empty slot (so the receiver gives it the floor).
     */
    fun evidence(d: Decoded, from: Int, until: Int): CtcEvidence? {
        val k = CtcEvidence.CTC_TOP_K
        if (from < 0 || until > d.steps || from >= until || until - from > CtcEvidence.MAX_STEPS) return null
        if (d.topClasses.size < d.steps * k || d.topQ.size < d.steps * k) return null
        val table = StringBuilder()
        val out = ByteArray((until - from) * CtcEvidence.STEP_BYTES)
        for (t in from until until) {
            for (j in 0 until k) {
                val c = d.topClasses[t * k + j].toInt()
                val o = (t - from) * CtcEvidence.STEP_BYTES + 2 * j
                val v = when {
                    c == 0 -> 0
                    c < 0 || c >= d.labels.size || d.labels[c].length != 1 -> CtcEvidence.EMPTY
                    else -> {
                        val ch = d.labels[c][0]
                        var i = table.indexOf(ch)
                        if (i < 0) {
                            if (table.length >= CtcEvidence.MAX_LABELS) return null
                            table.append(ch)
                            i = table.length - 1
                        }
                        i + 1
                    }
                }
                out[o] = v.toByte()
                out[o + 1] = if (v == CtcEvidence.EMPTY) CtcEvidence.EMPTY.toByte() else d.topQ[t * k + j]
            }
        }
        return CtcEvidence.of(table.toString(), out)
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
