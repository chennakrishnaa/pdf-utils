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
import org.junit.Ignore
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
     * I1-08: Columns 2^30 x Colors 2^30 x BitsPerComponent 16 is a 2^61-byte row, but the Long
     * product wraps to 0 (RenderImageGate.kt:587), so the gate does NOT refuse it. (MuPDF itself
     * rejects more than 32 colours when it opens the predictor, so nothing large is allocated.)
     */
    @Ignore("counterexample: I1-08")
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
    @Ignore("counterexample: I1-10")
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
    @Ignore("counterexample: I1-10")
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
     * I1-29: BoxSampler.sample is not total over every TextBox: a corner at +Infinity (or any
     * value >= 2^31) makes `ceil(..).toInt() + 1` wrap to Int.MIN_VALUE (BoxSampler.kt:43), then
     * `rx1 - rx0` wraps to a huge positive region width and the read goes far past the page.
     * Exhibited (the test passes by catching the exception). Unreachable in the app: TextBox is
     * internal and DbPostProcessor clamps every corner to the page (DbPostProcessor.kt:159-160).
     */
    @Test
    fun i1_29_boxSamplerUnclampedCornerReadsPastThePage() {
        val q = doubleArrayOf(1.0, 1.0, Double.POSITIVE_INFINITY, 1.0, Double.POSITIVE_INFINITY, 9.0, 1.0, 9.0)
        val gray = ByteArray(20 * 10)
        val b = app.venkat.offkit.engine.ocr.paddle.TextBox(q, 1.0)
        val w = app.venkat.offkit.engine.ocr.paddle.BoxSampler.width(b)
        val dst = FloatArray(48 * w)
        try {
            app.venkat.offkit.engine.ocr.paddle.BoxSampler.sample(gray, 20, 10, b, dst, 0, w)
            org.junit.Assert.fail("expected an out-of-range read")
        } catch (e: ArrayIndexOutOfBoundsException) {
            // the bad value: an index far past the 200-byte page
        }
    }

    // ------------------------------------------------------------------ I1-21

    /** I1-21: a positive RAM size under 100 bytes gives a memory limit of 0 (exhibited; unreachable on a device). */
    @Test
    fun i1_21_memoryLimitFor_isZeroForTinyRam() {
        assertEquals(0L, EngineLimits.memoryLimitFor(64))
        assertEquals(0L, EngineLimits.memoryLimitFor(99))
        assertEquals(40L, EngineLimits.memoryLimitFor(100))
    }
}
