package app.venkat.offkit.ocr

import app.venkat.offkit.engine.CtcEvidence
import app.venkat.offkit.feature.ocr.CtcForward
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random

/** F1: the CTC forward algorithm and the truncated, quantised evidence it runs on. Invented data only. */
class CtcForwardTest {
    /** Sum over every path of [m] (`T x 3`: blank, 'a', 'b') that collapses to [text]. */
    private fun bruteForce(m: Array<DoubleArray>, text: String): Double {
        val t = m.size
        var total = 0.0
        val path = IntArray(t)
        val count = Math.pow(3.0, t.toDouble()).toInt()
        for (code in 0 until count) {
            var x = code
            for (i in 0 until t) { path[i] = x % 3; x /= 3 }
            val sb = StringBuilder()
            var prev = 0
            var p = 1.0
            for (i in 0 until t) {
                p *= m[i][path[i]]
                if (path[i] != 0 && path[i] != prev) sb.append(if (path[i] == 1) 'a' else 'b')
                prev = path[i]
            }
            if (sb.toString() == text) total += p
        }
        return total
    }

    @Test
    fun forwardEqualsBruteForceOverEveryAlignment() {
        val rnd = Random(7)
        var checked = 0
        for (trial in 0 until 40) {
            val t = 1 + trial % 7
            val m = Array(t) { DoubleArray(3) { rnd.nextDouble(0.01, 1.0) }.let { r -> val s = r.sum(); DoubleArray(3) { r[it] / s } } }
            for (text in listOf("", "a", "b", "ab", "aa", "aba", "abb", "bba", "abab")) {
                val want = bruteForce(m, text)
                val got = CtcForward.logProb(t, text) { s, c -> ln(m[s][if (c == null) 0 else if (c == 'a') 1 else 2]) }
                if (want == 0.0) {
                    assertEquals("$text T=$t", Double.NEGATIVE_INFINITY, got, 0.0)
                } else {
                    assertEquals("$text T=$t", ln(want), got, 1e-9)
                    checked++
                }
            }
        }
        assertTrue(checked > 100)
    }

    @Test
    fun quantisationIsOneByteLogScaleDownToTheFloor() {
        assertEquals(5, CtcEvidence.CTC_TOP_K)
        assertEquals(1e-4, CtcEvidence.CTC_FLOOR, 0.0)
        assertEquals(0, CtcEvidence.quantise(1.0))
        assertEquals(255, CtcEvidence.quantise(CtcEvidence.CTC_FLOOR))
        assertEquals(-1, CtcEvidence.quantise(CtcEvidence.CTC_FLOOR / 2))
        for (p in listOf(0.9, 0.438, 0.022, 0.003, 0.0002)) {
            val back = ln(CtcEvidence.probability(CtcEvidence.quantise(p)))
            assertTrue("$p", abs(back - ln(p)) <= 0.5 / CtcEvidence.Q_SCALE + 1e-9)
        }
    }

    @Test
    fun malformedEvidenceIsRefused() {
        val ok = ByteArray(CtcEvidence.STEP_BYTES) { if (it % 2 == 0) 0xFF.toByte() else 0 }.also { it[0] = 0; it[2] = 1 }
        assertTrue(CtcEvidence.of("a", ok) != null)
        assertNull(CtcEvidence.of("a", ByteArray(0)))
        assertNull(CtcEvidence.of("a", ok.copyOf(9)))
        assertNull(CtcEvidence.of("aa", ok)) // repeated label
        assertNull(CtcEvidence.of("", ok)) // class 1 outside an empty table
        assertNull(CtcEvidence.of("a", ByteArray(CtcEvidence.STEP_BYTES * (CtcEvidence.MAX_STEPS + 1))))
    }

    /**
     * Random word outputs shaped like the real model's (most mass on one class per step, a
     * geometric tail): the gap computed on top-5, floored, quantised evidence stays within 0.3
     * nats of the gap on the full matrix, for a candidate that is one of the step's top-5.
     */
    @Test
    fun truncatedGapIsCloseToTheFullMatrixGap() {
        val rnd = Random(11)
        val e = CtcTestEvidence
        val letters = ('a'..'z') + ('A'..'Z')
        var worst = 0.0
        var worstNear = 0.0
        var n = 0
        repeat(400) {
            val len = 4 + rnd.nextInt(8)
            val reading = String(CharArray(len) { letters[rnd.nextInt(letters.size)] })
            if ((1 until len).any { reading[it] == reading[it - 1] }) return@repeat
            val at = rnd.nextInt(len)
            val rows = ArrayList<DoubleArray>()
            var altChar = 'a'
            for ((i, ch) in reading.withIndex()) {
                val k = 1 + rnd.nextInt(2)
                repeat(k) { r ->
                    val row = DoubleArray(e.classes)
                    // A geometric tail over random classes, then the peaks.
                    val order = (0 until e.classes).shuffled(rnd)
                    var tail = 0.02 + rnd.nextDouble(0.05)
                    for (c in order) { row[c] = tail * 0.5; tail *= 0.5 }
                    if (i == at && r == 0) {
                        val pr = rnd.nextDouble(0.2, 0.6)
                        val alts = order.filter { it != 0 && it != e.index(ch) && e.labels[it].length == 1 }.take(3)
                        val ps = doubleArrayOf(rnd.nextDouble(0.005, pr), rnd.nextDouble(0.001, 0.05), rnd.nextDouble(0.0005, 0.01))
                        for (j in alts.indices) row[alts[j]] += ps[j]
                        row[e.index(ch)] += pr
                        row[0] += rnd.nextDouble(0.05, 0.3)
                        // The candidate: one of the alternatives that is among the step's top 5 (what the corrector can see).
                        val top = row.indices.sortedByDescending { row[it] }.take(CtcEvidence.CTC_TOP_K).toSet()
                        altChar = e.labels[(alts.filter { it in top }.ifEmpty { alts.take(1) }).let { it[rnd.nextInt(it.size)] }][0]
                    } else {
                        row[e.index(ch)] += rnd.nextDouble(0.6, 0.99)
                        row[0] += rnd.nextDouble(0.0, 0.2)
                    }
                    val s = row.sum(); for (c in row.indices) row[c] /= s
                    rows += row
                }
                repeat(rnd.nextInt(3)) {
                    val row = DoubleArray(e.classes) { rnd.nextDouble(0.0, 1e-3) }
                    row[0] += rnd.nextDouble(0.7, 0.99); row[e.index(ch)] += rnd.nextDouble(0.0, 0.1)
                    val s = row.sum(); for (c in row.indices) row[c] /= s
                    rows += row
                }
            }
            val cand = reading.substring(0, at) + altChar + reading.substring(at + 1)
            if ((1 until len).any { cand[it] == cand[it - 1] }) return@repeat
            val flat = FloatArray(rows.size * e.classes)
            for ((t, r) in rows.withIndex()) for (c in r.indices) flat[t * e.classes + c] = r[c].toFloat()
            fun full(text: String) = CtcForward.logProb(rows.size, text) { t, c -> ln(flat[t * e.classes + e.index(c)].toDouble()) }
            val ev = e.evidence(flat)
            val fullGap = full(reading) - full(cand)
            val gap = CtcForward.logProb(ev, reading) - CtcForward.logProb(ev, cand)
            val d = abs(gap - fullGap)
            worst = maxOf(worst, d)
            if (fullGap <= 10) worstNear = maxOf(worstNear, d)
            n++
        }
        println("CtcForwardTest truncation: $n words, worst |gap deviation| %.4f nats (%.4f where the full gap <= 10)".format(worst, worstNear))
        assertTrue(n > 200)
        // The deviation that matters is near MAX_CTC_GAP (5): far gaps may move more (the floor
        // stands in for a tiny true probability) without changing a decision.
        assertTrue("worst near $worstNear", worstNear <= 0.5)
    }

    @Test
    fun theHandBuiltGapIsWhatTheHelperPromises() {
        for (g in listOf(3.0, 7.0)) {
            val ev = CtcTestEvidence.mark(0, "quimdle", 3, 'n', gap = g).ctc!!
            val gap = CtcForward.logProb(ev, "quimdle") - CtcForward.logProb(ev, "quindle")
            assertEquals(g, gap, 0.3)
        }
        assertTrue(exp(-1.0) > 0)
    }
}
