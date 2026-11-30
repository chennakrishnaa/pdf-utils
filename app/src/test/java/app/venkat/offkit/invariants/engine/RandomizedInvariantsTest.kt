package app.venkat.offkit.invariants.engine

import app.venkat.offkit.engine.CtcEvidence
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.RenderLimits
import app.venkat.offkit.engine.ocr.paddle.BoxSampler
import app.venkat.offkit.engine.ocr.paddle.CtcDecoder
import app.venkat.offkit.engine.ocr.paddle.PilResize
import app.venkat.offkit.engine.ocr.paddle.TextBox
import app.venkat.offkit.engine.ops.OcrPageOp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.random.Random

/**
 * Randomized tests of the real code backing the PROVED (argument) entries of
 * docs/invariants/engine-core.md (I1-11, I1-16, I1-17, I1-18) and the TESTED ONLY entry I1-24.
 * They are evidence, not proofs: the proofs are the written arguments in the doc.
 */
class RandomizedInvariantsTest {
    private val rnd = Random(0x11)

    // ------------------------------------------------------------------ I1-11 (+ I1-12 cross-check)

    private val coeffs = PilResize::class.java.getDeclaredMethod("coeffs", Int::class.java, Int::class.java).apply { isAccessible = true }

    private fun field(o: Any, name: String): Any = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o)

    /**
     * I1-11: for every output position the kernel window has at most `ksize` taps and stays inside
     * the input (xmin >= 0, xmin + count <= inSize), so `kk[xx * ksize + x]` never spills into the
     * next position's coefficients. I1-12 cross-check: the coefficient sum is <= 2^22 + count / 2 + 1.
     */
    @Test
    fun i1_11_pilResizeWindowWithinKernel() {
        val outs = (1..50).map { it * 32 } + listOf(1, 2, 3, 31, 33)
        val pairs = ArrayList<Pair<Int, Int>>()
        repeat(3000) { pairs.add((1 + rnd.nextInt(OcrLimits.MAX_SIDE)) to outs[rnd.nextInt(outs.size)]) }
        for (o in outs) for (i in listOf(1, 2, 3, 31, 32, 33, 47, 48, 49, o - 1, o, o + 1, 2 * o, 3 * o + 1, 1600, 30_000)) if (i >= 1) pairs.add(i to o)
        for ((inSize, outSize) in pairs) {
            val c = coeffs.invoke(PilResize, inSize, outSize)!!
            val bounds = field(c, "bounds") as IntArray
            val k = field(c, "k") as IntArray
            val ksize = field(c, "ksize") as Int
            for (xx in 0 until outSize) {
                val xmin = bounds[2 * xx]; val n = bounds[2 * xx + 1]
                if (xmin < 0 || n < 0 || n > ksize || xmin + n > inSize) fail("in=$inSize out=$outSize xx=$xx xmin=$xmin n=$n ksize=$ksize")
                var sum = 0L
                for (x in 0 until n) { val v = k[xx * ksize + x]; assertTrue(v >= 0); sum += v }
                if (sum > (1L shl 22) + n / 2 + 1) fail("in=$inSize out=$outSize xx=$xx sum=$sum")
            }
        }
    }

    // ------------------------------------------------------------------ I1-16 (+ I1-15 backing)

    private fun quad(pw: Int, ph: Int): DoubleArray {
        val special = doubleArrayOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1e9, 1e9, 0.0)
        return DoubleArray(8) { i ->
            when (rnd.nextInt(10)) {
                0 -> special[rnd.nextInt(special.size)]
                else -> rnd.nextDouble() * (if (i % 2 == 0) pw else ph)
            }
        }
    }

    /**
     * I1-16: [BoxSampler.width] is in 1..MAX_WIDTH for any quad, NaN and infinities included;
     * sampling any quad (the clamped ones DbPostProcessor makes and wild ones) never reads outside
     * the page for the clamped quads DbPostProcessor makes (an out-of-range read would throw) and writes only `48 x stride` from the offset.
     */
    @Test
    fun i1_16_boxSamplerWidthAndReads() {
        repeat(4000) {
            val pw = 1 + rnd.nextInt(if (rnd.nextBoolean()) 8 else 600)
            val ph = 1 + rnd.nextInt(if (rnd.nextBoolean()) 8 else 600)
            val gray = ByteArray(pw * ph) { rnd.nextInt().toByte() }
            val q = quad(pw, ph)
            // width(): any quad, NaN and infinities included.
            assertTrue(BoxSampler.width(TextBox(q, 1.0)) in 1..BoxSampler.MAX_WIDTH)
            // sample(): the quads DbPostProcessor makes, corners clamped to the page (its
            // precondition; an unclamped corner >= 2^31 breaks it, see I1-29 in CounterexamplesTest).
            for (i in 0 until 8) q[i] = q[i].coerceIn(0.0, (if (i % 2 == 0) pw else ph).toDouble())
            val b = TextBox(q, 1.0)
            val w = BoxSampler.width(b)
            assertTrue("width $w", w in 1..BoxSampler.MAX_WIDTH)
            val stride = w + rnd.nextInt(3)
            val off = rnd.nextInt(5)
            val dst = FloatArray(off + BoxSampler.HEIGHT * stride + 3) { 7f }
            BoxSampler.sample(gray, pw, ph, b, dst, off, stride)
            for (i in 0 until off) assertEquals(7f, dst[i])
            for (i in off + BoxSampler.HEIGHT * stride until dst.size) assertEquals(7f, dst[i])
        }
    }

    // ------------------------------------------------------------------ I1-17, I1-18

    private val dictionary = (0 until 400).map { (0x100 + it).toChar().toString() }
    private val labels = CtcDecoder.labels(dictionary)

    private fun block(steps: Int, classes: Int): FloatArray = FloatArray(steps * classes) {
        // Coarse values make ties frequent (tie rule), a few large ones make the argmax vary.
        when (rnd.nextInt(20)) { 0 -> 0.5f + rnd.nextInt(5) / 10f; else -> rnd.nextInt(8) / 4000f }
    }

    /**
     * I1-18: per step, topClasses are the CTC_TOP_K most probable classes, ties to the lower index,
     * and a slot is empty exactly when its probability is below the floor (reference: a full sort).
     * I1-17: evidence() over any valid span whose distinct labels fit the table is non-null (its own
     * encoding is always accepted by CtcEvidence.of), and logProb gives back every sent slot.
     */
    @Test
    fun i1_17_18_ctcTopKAndEvidence() {
        val k = CtcEvidence.CTC_TOP_K
        repeat(400) {
            val steps = 1 + rnd.nextInt(80)
            val classes = labels.size
            val data = block(steps, classes)
            val d = CtcDecoder.decode(data, 0, steps, classes, labels)
            for (t in 0 until steps) {
                val ref = (0 until classes).sortedWith(compareByDescending<Int> { data[t * classes + it] }.thenBy { it }).take(k)
                for (j in 0 until k) {
                    val c = ref[j]
                    val p = data[t * classes + c].toDouble()
                    val want = if (CtcEvidence.quantise(p) < 0) -1 else c
                    assertEquals("t=$t j=$j", want, d.topClasses[t * k + j].toInt())
                }
            }
            val from = rnd.nextInt(steps)
            val until = from + 1 + rnd.nextInt(steps - from)
            val distinct = (from until until).flatMap { t -> (0 until k).map { d.topClasses[t * k + it].toInt() } }
                .filter { it > 0 && it < labels.size && labels[it].length == 1 }.toSet()
            val e = CtcDecoder.evidence(d, from, until)
            if (distinct.size <= CtcEvidence.MAX_LABELS) {
                assertNotNull("span $from..$until", e)
                for (t in from until until) for (j in 0 until k) {
                    val c = d.topClasses[t * k + j].toInt()
                    if (c <= 0) continue
                    val q = d.topQ[t * k + j].toInt() and 0xFF
                    assertEquals(CtcEvidence.dequantise(q), e!!.logProb(t - from, labels[c][0]), 0.0)
                }
            }
        }
    }

    /** I1-17: a span with more than 254 distinct labels gives null, never a malformed table. */
    @Test
    fun i1_17_tableOverflowGivesNull() {
        val classes = labels.size
        val steps = 80
        val data = FloatArray(steps * classes)
        // Step t puts the top-5 on 5 fresh labels: 80 x 5 = 400 distinct labels in the span.
        for (t in 0 until steps) for (j in 0 until 5) data[t * classes + 1 + (t * 5 + j) % 400] = 0.2f - j * 0.01f
        val d = CtcDecoder.decode(data, 0, steps, classes, labels)
        assertEquals(null, CtcDecoder.evidence(d, 0, steps))
        assertNotNull(CtcDecoder.evidence(d, 0, 50)) // 250 labels fit
    }

    // ------------------------------------------------------------------ I1-24

    /**
     * I1-24 (TESTED ONLY): [OcrPageOp.scaleFor] returns a scale whose render is within
     * OcrLimits.MAX_PIXELS and MAX_SIDE for page sizes across the whole positive finite Float range.
     */
    @Test
    fun i1_24_scaleForWithinCaps() {
        val edges = floatArrayOf(Float.MIN_VALUE, 1e-30f, 1e-3f, 0.5f, 1f, 72f, 595f, 842f, 7200f, 14400f, 1e6f, 1e20f, 1e38f, Float.MAX_VALUE)
        val cases = ArrayList<PageDims>()
        for (a in edges) for (b in edges) cases.add(PageDims(a, b))
        repeat(200_000) {
            val w = Math.pow(10.0, rnd.nextDouble(-6.0, 38.0)).toFloat()
            val h = if (rnd.nextInt(4) == 0) w else Math.pow(10.0, rnd.nextDouble(-6.0, 38.0)).toFloat()
            cases.add(PageDims(w.coerceIn(Float.MIN_VALUE, Float.MAX_VALUE), h.coerceIn(Float.MIN_VALUE, Float.MAX_VALUE)))
        }
        for (d in cases) {
            val s = OcrPageOp.scaleFor(d)
            val pw = RenderLimits.scaledWidth(d, s)
            val ph = RenderLimits.scaledHeight(d, s)
            if (!(s > 0f && s.isFinite() && pw >= 1 && ph >= 1 && pw * ph <= OcrLimits.MAX_PIXELS && pw <= OcrLimits.MAX_SIDE && ph <= OcrLimits.MAX_SIDE)) {
                fail("$d -> s=$s ${pw}x$ph")
            }
        }
    }
}
