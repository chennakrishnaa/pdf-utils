package app.venkat.offkit.invariants.engine

import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.RenderLimits
import app.venkat.offkit.engine.ops.OcrPageOp
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * I1-24 (PROVED (argument), docs/invariants/engine-core.md): for every finite positive Float
 * page size (what `pageDimsOf`, ops/RenderPageOp.kt:31-35, lets through) [OcrPageOp.scaleFor]
 * returns after at most 2 shrink steps of its 64, with the caps holding. The proof is the
 * argument in the doc; this test runs the real function over deliberately chosen boundary
 * sizes (every Float exponent, extreme aspect ratios, sizes whose side or pixel cap lands within
 * a few ulps of the bound) and checks the step count the argument predicts.
 */
class ScaleForBoundaryTest {
    /** The scale before any shrink step: ops/OcrPageOp.kt:253-256, transcribed. */
    private fun s0(d: PageDims): Float {
        val w = d.widthPt.toDouble()
        val h = d.heightPt.toDouble()
        return min(OcrLimits.DPI / 72.0, min(sqrt(OcrLimits.MAX_PIXELS / (w * h)), min(OcrLimits.MAX_SIDE / w, OcrLimits.MAX_SIDE / h))).toFloat()
    }

    private var checked = 0L

    private fun check(w: Float, h: Float) {
        if (!(w.isFinite() && h.isFinite() && w > 0f && h > 0f)) return
        val d = PageDims(w, h)
        val s = OcrPageOp.scaleFor(d)
        val pw = RenderLimits.scaledWidth(d, s)
        val ph = RenderLimits.scaledHeight(d, s)
        if (!(s > 0f && pw >= 1 && ph >= 1 && pw * ph <= OcrLimits.MAX_PIXELS && pw <= OcrLimits.MAX_SIDE && ph <= OcrLimits.MAX_SIDE)) {
            fail("caps: $w x $h -> s=$s ${pw}x$ph")
        }
        val a = s0(d)
        val b = a * 0.999f
        val c = b * 0.999f
        if (s != a && s != b && s != c) fail("more than 2 shrink steps: $w x $h s0=$a s=$s")
        checked++
    }

    @Test
    fun boundarySizes() {
        val rnd = Random(24)
        // Every Float exponent (subnormals included), a few mantissas each.
        val all = ArrayList<Float>()
        for (e in 0..254) for (m in intArrayOf(0, 1, 0x400000, 0x7FFFFF, rnd.nextInt(0x800000))) {
            val f = Float.fromBits((e shl 23) or m)
            if (f > 0f) all.add(f)
        }
        val partners = all.filterIndexed { i, _ -> i % 7 == 0 } + listOf(1f, 72f, 595f, 842f, 14400f)
        for (w in all) {
            check(w, w)
            for (h in partners) { check(w, h); check(h, w) }
        }
        // Side cap within ulps: w * s0 near 30000 with s0 = DPI/72 (w near 7200) and with the side bound binding.
        var x = 7200f
        repeat(2000) { check(x, 1f); check(1f, x); check(x, x / 1.0001f); x = Math.nextDown(x) }
        x = 7200f
        repeat(2000) { check(x, 1f); x = Math.nextUp(x) }
        for (h in listOf(1e-30f, 1e-3f, 0.4f, 1f, 3f)) {
            var w = 30000f / 4.1666665f
            repeat(500) { check(w * 1000f, h); check(w * 1e30f, h); w = Math.nextUp(w) }
        }
        // Pixel cap within ulps: w * h * s0^2 near 12 M (sqrt bound binding) at many aspect ratios.
        for (k in 0..40) {
            val ratio = Math.pow(2.0, k - 20.0)
            val area = OcrLimits.MAX_PIXELS / (OcrLimits.DPI / 72.0).let { it * it }
            val w0 = sqrt(area * ratio).toFloat()
            var w = w0
            repeat(300) {
                val h = (area / w).toFloat()
                check(w, h); check(w, Math.nextUp(h)); check(w, Math.nextDown(h))
                check(w * 1e20f, h * 1e15f)
                w = Math.nextUp(w)
            }
        }
        // Extreme aspect ratios.
        for (a in listOf(Float.MIN_VALUE, 1e-40f, 1e-38f, 1e-20f, 1e-6f)) for (b in listOf(1f, 7200f, 1e10f, 1e38f, Float.MAX_VALUE)) {
            check(a, b); check(b, a)
        }
        repeat(200_000) {
            check(Float.fromBits(1 + rnd.nextInt(0x7F7FFFFF)), Float.fromBits(1 + rnd.nextInt(0x7F7FFFFF)))
        }
        if (checked < 500_000) fail("only $checked sizes checked")
    }
}
