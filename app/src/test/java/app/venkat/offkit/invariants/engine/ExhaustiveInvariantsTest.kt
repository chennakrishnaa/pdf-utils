package app.venkat.offkit.invariants.engine

import app.venkat.offkit.engine.ImageLimits
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.ocr.paddle.PaddlePipeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * PROVED (exhaustive) entries of docs/invariants/engine-core.md: the real Kotlin code is run over
 * its whole (finite) input domain.
 */
class ExhaustiveInvariantsTest {

    /**
     * I1-02: [ImageLimits.pngBytesPerPixel] is null or in 1..8 for EVERY Int bit depth and colour
     * type (outside -1..300 the `when` / `in` tests make the result null, checked at the Int
     * extremes too), and equals the PNG-spec table (channels x bytes per sample, + alpha for tRNS).
     */
    @Test
    fun i1_02_pngBytesPerPixel_wholeDomain() {
        val spec = mapOf(
            0 to (setOf(1, 2, 4, 8, 16) to 1), 2 to (setOf(8, 16) to 3), 3 to (setOf(1, 2, 4, 8) to 3),
            4 to (setOf(8, 16) to 2), 6 to (setOf(8, 16) to 4),
        )
        val depths = (-1..300) + listOf(Int.MIN_VALUE, Int.MAX_VALUE, 1 shl 16, 1 shl 24)
        val types = (-1..300) + listOf(Int.MIN_VALUE, Int.MAX_VALUE)
        for (t in listOf(false, true)) for (ct in types) for (bd in depths) {
            val got = ImageLimits.pngBytesPerPixel(bd, ct, t)
            val s = spec[ct]
            val want = if (s == null || bd !in s.first) null else {
                val alpha = if (t && (ct == 0 || ct == 2 || ct == 3)) 1 else 0
                (s.second + alpha) * (if (bd == 16) 2 else 1)
            }
            assertEquals("bd=$bd ct=$ct tRNS=$t", want, got)
            if (got != null) assertTrue(got in 1..8)
        }
    }

    /**
     * I1-13: [PaddlePipeline.detSize] gives both sides in 32..1600, multiples of 32, for every page
     * side up to OcrLimits.MAX_SIDE. For a fixed long side m, r = min(1, 1600 / m) is fixed and
     * each step of `max(32, rint(side * r / 32).toInt() * 32)` is monotone in `side` (IEEE
     * multiplication / division by a positive constant, rint, toInt, *32, max), so the largest
     * value over side <= m is at side = m: checking (m, 1) and (1, m) for every m covers all
     * pairs. As a cross-check, the full grid up to 1700 x 1700 is also run.
     */
    @Test
    fun i1_13_detSize_wholeDomain() {
        fun ok(v: Int) = v in 32..1600 && v % 32 == 0
        for (m in 1..OcrLimits.MAX_SIDE) {
            val (a, _) = PaddlePipeline.detSize(m, 1)
            val (_, b) = PaddlePipeline.detSize(1, m)
            if (!ok(a) || !ok(b)) fail("m=$m -> $a, $b")
        }
        for (w in 1..1700) for (h in 1..1700) {
            val (a, b) = PaddlePipeline.detSize(w, h)
            if (!ok(a) || !ok(b)) fail("$w x $h -> $a x $b")
        }
    }

    /**
     * I1-20: every code point [OcrLimits.isAllowed] keeps takes at most 3 UTF-8 bytes per UTF-16
     * unit, so a file of two cleaned texts of at most MAX_UNITS units each (OcrPageOp.kt:112
     * `out.writeText(filtered + full, Charsets.UTF_8)`) is at most [OcrLimits.MAX_FILE_BYTES].
     * Run over all 0x110000 code points with the real encoder.
     */
    @Test
    fun i1_20_utf8BytesPerUnit_allCodePoints() {
        var allowed = 0
        for (cp in 0..0x10FFFF) {
            if (!OcrLimits.isAllowed(cp)) continue
            allowed++
            val s = String(Character.toChars(cp))
            val bytes = s.toByteArray(Charsets.UTF_8).size
            if (bytes > 3 * s.length) fail("U+%X: $bytes bytes for ${s.length} units".format(cp))
        }
        assertTrue(allowed > 1_000_000)
        assertEquals(2L * OcrLimits.MAX_UNITS * 3, OcrLimits.MAX_FILE_BYTES)
    }
}
