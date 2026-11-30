package app.venkat.offkit.properties.ocr

import app.venkat.offkit.engine.CtcEvidence
import app.venkat.offkit.engine.ocr.paddle.CtcDecoder
import app.venkat.offkit.feature.ocr.CtcForward
import org.junit.Test
import java.util.SplittableRandom
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/** Properties of greedy CTC decoding, the CTC forward score and the evidence quantisation (PA1, A1, F1). */
class CtcPropertiesTest {
    data class Block(val steps: Int, val classes: Int, val labels: List<String>, val data: FloatArray) {
        override fun toString(): String = "Block(steps=$steps, classes=$classes, labels=$labels, data=${data.toList()})"
    }

    private fun block(r: SplittableRandom, ties: Boolean): Block {
        val classes = r.between(2, 8)
        val steps = r.between(0, 12)
        // Labels may be shorter than the model's classes (indices past them are ignored).
        val labels = listOf("") + List(r.between(0, classes)) { ('a' + it).toString() }
        val data = FloatArray(steps * classes) { if (ties) r.nextInt(4) / 4f else r.nextDouble().toFloat() }
        return Block(steps, classes, labels, data)
    }

    @Test
    fun greedyDecodingEqualsANaiveOracle() = Prop.forAll(
        "CtcDecoder.decode == argmax (first max), collapse repeats, drop blanks and unknown indices",
        gen = { r -> block(r, r.chance(0.5)) },
    ) { b ->
        val d = CtcDecoder.decode(b.data, 0, b.steps, b.classes, b.labels)
        val text = StringBuilder()
        val probs = ArrayList<Float>()
        val emitSteps = ArrayList<Int>()
        var prev = 0
        for (t in 0 until b.steps) {
            val row = (0 until b.classes).map { b.data[t * b.classes + it] }
            val best = row.indices.first { row[it] == row.max() }
            if (best != 0 && best != prev && best < b.labels.size) {
                text.append(b.labels[best]); probs += row[best]; emitSteps += t
            }
            prev = best
        }
        ensure(d.text == text.toString()) { "text '${d.text}', oracle '$text'" }
        ensure(d.probs.toList() == probs) { "probs ${d.probs.toList()}, oracle $probs" }
        ensure(d.chars.map { it.step } == emitSteps) { "steps ${d.chars.map { it.step }}, oracle $emitSteps" }
        for (c in d.chars) {
            ensure(c.alternatives.none { it.text == c.text || it.text.isEmpty() }) { "alternatives of '${c.text}': ${c.alternatives}" }
        }
    }

    /** An emission table over blank + "abc" for [steps] steps, each row a distribution. */
    private fun table(r: SplittableRandom, steps: Int): Array<DoubleArray> = Array(steps) {
        val row = DoubleArray(4) { r.nextDouble() + (if (r.chance(0.2)) 0.0 else 1e-3) }
        val s = row.sum()
        DoubleArray(4) { row[it] / s }
    }

    private fun lp(table: Array<DoubleArray>, text: String): Double =
        CtcForward.logProb(table.size, text) { t, c -> ln(table[t][if (c == null) 0 else c - 'a' + 1]) }

    /** Sum over every path of [steps] labels that collapses to [text]: the brute-force oracle. */
    private fun brute(table: Array<DoubleArray>, text: String): Double {
        val steps = table.size
        var total = 0.0
        val path = IntArray(steps)
        var n = 1
        repeat(steps) { n *= 4 }
        for (code in 0 until n) {
            var c = code
            for (t in 0 until steps) { path[t] = c % 4; c /= 4 }
            val sb = StringBuilder()
            var prev = -1
            for (t in 0 until steps) {
                if (path[t] != prev && path[t] != 0) sb.append('a' + path[t] - 1)
                prev = path[t]
            }
            if (sb.toString() == text) {
                var p = 1.0
                for (t in 0 until steps) p *= table[t][path[t]]
                total += p
            }
        }
        return total
    }

    private fun text(r: SplittableRandom): String = String(CharArray(r.between(0, 3)) { "abc"[r.nextInt(if (r.chance(0.5)) 2 else 3)] })

    @Test
    fun forwardScoreEqualsTheSumOverAllAlignments() = Prop.forAll(
        "CtcForward.logProb == ln(sum of the probabilities of all paths collapsing to the text)",
        gen = { r -> table(r, r.between(1, 6)) to text(r) },
        show = { (t, s) -> "text='$s' table=${t.map { it.toList() }}" },
    ) { (table, s) ->
        val got = lp(table, s)
        val want = brute(table, s)
        if (want == 0.0) {
            ensure(got == Double.NEGATIVE_INFINITY) { "no path, but logProb $got" }
        } else {
            ensure(abs(got - ln(want)) < 1e-9) { "logProb $got, oracle ${ln(want)}" }
        }
    }

    @Test
    fun forwardScoreIsALogProbabilityOverAllTexts() = Prop.forAll(
        "the forward scores of every text over one table are <= 0 and sum to 1",
        cases = 300,
        gen = { r -> table(r, r.between(1, 4)) },
        show = { t -> t.map { it.toList() }.toString() },
    ) { table ->
        var all = listOf("")
        var sum = 0.0
        for (len in 0..table.size) {
            for (s in all) {
                val v = lp(table, s)
                ensure(v <= 1e-12) { "logProb('$s') = $v > 0" }
                sum += exp(v)
            }
            all = all.flatMap { p -> "abc".map { p + it } }
        }
        ensure(abs(sum - 1.0) < 1e-9) { "total probability $sum" }
    }

    @Test
    fun forwardScoreIsMonotoneInEveryEmission() = Prop.forAll(
        "raising one emission probability never lowers the score of any text",
        gen = { r -> Triple(table(r, r.between(1, 7)), text(r), r.nextLong()) },
        show = { (t, s, seed) -> "text='$s' seed=$seed table=${t.map { it.toList() }}" },
    ) { (table, s, seed) ->
        val r = SplittableRandom(seed)
        val before = lp(table, s)
        val raised = Array(table.size) { table[it].copyOf() }
        val t = r.nextInt(table.size)
        val c = r.nextInt(4)
        raised[t][c] = raised[t][c] * (1.0 + r.nextDouble() * 3) + 1e-6
        val after = lp(raised, s)
        ensure(after >= before - 1e-12) { "score fell from $before to $after when raising ($t, $c)" }
    }

    @Test
    fun evidenceGivesTheTopClassesWithinTheQuantisationErrorAndTheFloorOtherwise() = Prop.forAll(
        "CtcEvidence from decode: logProb is ln p within 0.0181 for the top-5 classes >= floor, ln floor otherwise",
        cases = 300,
        gen = { r ->
            val labels = CtcDecoder.labels(('a'..'h').map { it.toString() })
            val steps = r.between(1, 10)
            val data = FloatArray(steps * labels.size) { (r.nextDouble() * r.nextDouble() * r.nextDouble()).toFloat() }
            Block(steps, labels.size, labels, data)
        },
    ) { b ->
        val d = CtcDecoder.decode(b.data, 0, b.steps, b.classes, b.labels)
        val ev = CtcDecoder.evidence(d, 0, b.steps)!!
        val lnFloor = ln(CtcEvidence.CTC_FLOOR)
        for (t in 0 until b.steps) {
            val row = (0 until b.classes).map { b.data[t * b.classes + it].toDouble() }
            val top = row.indices.sortedWith(compareByDescending<Int> { row[it] }.thenBy { it }).take(CtcEvidence.CTC_TOP_K).toSet()
            for (c in 0 until b.classes) {
                val label = if (c == 0) null else b.labels[c][0]
                val got = ev.logProb(t, label)
                val p = row[c].toFloat().toDouble()
                if (c in top && p >= CtcEvidence.CTC_FLOOR) {
                    ensure(abs(got - ln(p)) <= 0.0181) { "step $t class $c: ${ln(p)} -> $got" }
                } else {
                    ensure(got == lnFloor) { "step $t class $c (p=$p, not sent): $got, expected the floor" }
                }
            }
        }
    }
}
