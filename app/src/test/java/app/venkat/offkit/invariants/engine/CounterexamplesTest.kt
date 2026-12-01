package app.venkat.offkit.invariants.engine

import app.venkat.offkit.engine.HostilePdf
import app.venkat.offkit.engine.HostilePdf.Companion.latin1
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.MuPdfEngine
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfRender
import app.venkat.offkit.engine.RenderRequest
import app.venkat.offkit.engine.ops.RenderImageGate
import app.venkat.offkit.engine.remote.EngineLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * COUNTEREXAMPLE entries of docs/invariants/engine-core.md, each run on the real code. A test
 * that asserts the invariant and fails is kept @Ignore'd (seen failing un-ignored); a test that
 * exhibits the bad value passes.
 */
class CounterexamplesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    // ------------------------------------------------------------------ I1-08

    private fun predictorPdf(columns: Long, colors: Long, bits: Long): File {
        val pdf = HostilePdf()
        pdf.add(1, "<</Type/Catalog/Pages 2 0 R>>")
        pdf.add(2, "<</Type/Pages/Kids[3 0 R]/Count 1>>")
        pdf.add(3, "<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]/Resources <</XObject<</Im0 10 0 R>>>>/Contents 4 0 R>>")
        pdf.stream(4, "", "q 200 0 0 200 0 0 cm /Im0 Do Q".latin1())
        pdf.stream(
            10,
            "/Type/XObject/Subtype/Image/Width 1/Height 1/ColorSpace/DeviceGray/BitsPerComponent 8" +
                "/DecodeParms<</Predictor 12/Columns $columns/Colors $colors/BitsPerComponent $bits>>",
            ByteArray(2),
        )
        return File(tmp.root, "pred-$columns-$colors-$bits.pdf").apply { writeBytes(pdf.bytes()) }
    }

    private fun render(f: File): PdfRender =
        MuPdfEngine().renderPage(f, RenderRequest(0, 1f, 0, 0, 200, 200), File(tmp.root, f.name + ".rgba"), JobControl.None)

    /** Control: a predictor row of 2^31-1 columns x 1 colour x 8 bits (256 MiB) is refused by the gate. */
    @Test
    fun i1_08_control_largeRowIsRefused() {
        assertEquals(PdfRender.Err(PdfError.OutOfMemory), render(predictorPdf(Int.MAX_VALUE.toLong(), 1, 8)))
    }

    /**
     * I1-08 (fixed): Columns 2^30 x Colors 2^30 x BitsPerComponent 16 is a 2^61-byte row whose Long
     * product used to wrap to 0, so the gate did not refuse it. The gate now refuses a
     * columns x colors product over the limit in bits before multiplying by bits. (MuPDF itself
     * rejects more than 32 colours when it opens the predictor, so nothing large was allocated.)
     */
    @Test
    fun i1_08_wrappedRowIsRefusedToo() {
        assertEquals(PdfRender.Err(PdfError.OutOfMemory), render(predictorPdf(1L shl 30, 1L shl 30, 16)))
    }

    // ------------------------------------------------------------------ I1-10

    private fun u32(v: Long) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun u64(v: Long) = u32(v ushr 32) + u32(v and 0xFFFFFFFFL)
    private fun box(type: String, payload: ByteArray) = u32(8L + payload.size) + type.latin1() + payload
    private fun xlBox(type: String, length: Long, payload: ByteArray) = u32(1) + type.latin1() + u64(length) + payload

    /** A SIZ marker segment (SOC + SIZ) declaring [w] x [h] with [c] components. */
    private fun siz(w: Long, h: Long, c: Int): ByteArray {
        val b = ByteArray(4 + 38)
        b[0] = 0xFF.toByte(); b[1] = 0x4F; b[2] = 0xFF.toByte(); b[3] = 0x51
        u32(w).copyInto(b, 4 + 4); u32(h).copyInto(b, 4 + 8)
        b[4 + 36] = (c shr 8).toByte(); b[4 + 37] = c.toByte()
        return b
    }

    /**
     * I1-10 (a): a first box with XLBox length 2^63 - 8 makes `off + 8` wrap negative, the loop
     * continues with `off.toInt()` = -8 and `u32(raw, -8)` throws instead of returning null.
     */
    @Test
    fun i1_10a_jpxSize_neverThrows() {
        val raw = xlBox("jp2h", Long.MAX_VALUE - 7, ByteArray(16))
        assertNull(RenderImageGate.jpxSize(raw)) // throws ArrayIndexOutOfBoundsException
    }

    /**
     * I1-10 (b): openjpeg reads the boxes forward only. Here a 'jp2c' box sits INSIDE the first
     * box's payload (so a forward walk never sees it); the second box's XLBox length wraps `off`
     * to a negative Long whose low 32 bits point back to it, and jpxSize returns the size it
     * declares (1 x 1) instead of null. (openjpeg refuses XLBox lengths >= 2^32, so this file is
     * not decoded either: the wrap makes the gate read a size the decoder never uses.)
     */
    @Test
    fun i1_10b_jpxSize_readsOnlyForward() {
        val hidden = box("jp2c", siz(1, 1, 1))              // 50 bytes, at offset 8 inside box 1
        val first = box("free", hidden)                     // offset 0, 58 bytes
        val a = first.size.toLong()                         // offset of the second box
        // off = a + L wraps to a - 2^64 + L; choose L so that the low 32 bits of off are 8.
        val target = 8L
        val l = Long.MIN_VALUE + target - a                  // a + l = Long.MIN_VALUE + 8 (negative)
        val l2 = l and Long.MAX_VALUE                        // positive XLBox length with the same low bits
        val raw = first + xlBox("free", l2, ByteArray(0)) + ByteArray(64)
        assertNull("jpxSize read a jp2c box behind the walk", RenderImageGate.jpxSize(raw))
    }

    // ------------------------------------------------------------------ I1-29

    /**
     * I1-29 (was COUNTEREXAMPLE, fixed in G3): BoxSampler.sample is total over every TextBox the
     * type admits. A corner at +Infinity (or any value >= 2^31) used to make
     * `ceil(..).toInt() + 1` wrap to Int.MIN_VALUE, so `rx1 - rx0` wrapped to a huge region width
     * and the read went far past the page. The end is now clamped to the page before `toInt`.
     * Every corner here is drawn from extreme values (infinities, NaN, +-2^31, huge, negative)
     * mixed with in-page ones, on pages of several sizes; no read may leave the page.
     */
    @Test
    fun i1_29_boxSamplerIsTotalForAnyCorners() {
        val q0 = doubleArrayOf(1.0, 1.0, Double.POSITIVE_INFINITY, 1.0, Double.POSITIVE_INFINITY, 9.0, 1.0, 9.0)
        val extremes = doubleArrayOf(
            Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NaN, 2147483647.0, 2147483648.0,
            -2147483649.0, 1e300, -1e300, Double.MAX_VALUE, -0.0, 0.0, 1.0, 5.5, 300.0, 1e9,
        )
        val rnd = java.util.Random(29)
        val cases = ArrayList<DoubleArray>()
        cases += q0
        repeat(20_000) {
            cases += DoubleArray(8) { if (rnd.nextInt(3) == 0) extremes[rnd.nextInt(extremes.size)] else rnd.nextDouble() * 400 - 50 }
        }
        for ((pw, ph) in listOf(20 to 10, 1 to 1, 300 to 200)) {
            val gray = ByteArray(pw * ph) { (it * 7).toByte() }
            for (q in cases) {
                val b = app.venkat.offkit.engine.ocr.paddle.TextBox(q, 1.0)
                val w = app.venkat.offkit.engine.ocr.paddle.BoxSampler.width(b)
                val dst = FloatArray(48 * w)
                try {
                    app.venkat.offkit.engine.ocr.paddle.BoxSampler.sample(gray, pw, ph, b, dst, 0, w)
                } catch (e: RuntimeException) {
                    throw AssertionError("page ${pw}x$ph, quad ${q.contentToString()}", e)
                }
            }
        }
    }

    // ------------------------------------------------------------------ I1-21

    /**
     * I1-21 (was COUNTEREXAMPLE, fixed in G3): a positive RAM size gives a positive memory limit,
     * also under 100 bytes (`total / 100 * 40` used to truncate to 0 there).
     */
    @Test
    fun i1_21_memoryLimitFor_isPositiveForPositiveRam() {
        for (t in (1L..1000L) + listOf(Long.MAX_VALUE, Long.MAX_VALUE / 40, 3L shl 30)) {
            val m = EngineLimits.memoryLimitFor(t)
            org.junit.Assert.assertTrue("memoryLimitFor($t) = $m", m in 1..EngineLimits.MEMORY_CEILING_BYTES)
        }
        assertEquals(1L, EngineLimits.memoryLimitFor(64))
        assertEquals(40L, EngineLimits.memoryLimitFor(100))
        assertEquals(EngineLimits.MEMORY_CEILING_BYTES, EngineLimits.memoryLimitFor(Long.MAX_VALUE))
    }
}
