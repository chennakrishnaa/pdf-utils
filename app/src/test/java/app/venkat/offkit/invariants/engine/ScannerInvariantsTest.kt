package app.venkat.offkit.invariants.engine

import app.venkat.offkit.engine.ImagePages
import app.venkat.offkit.engine.ObjStmScan
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.RenderLimits
import app.venkat.offkit.engine.RenderRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random

/** I1-26, I1-27, I1-28 of docs/invariants/engine-core.md, on the real code. */
class ScannerInvariantsTest {
    private val rnd = Random(27)

    // ------------------------------------------------------------------ I1-27

    /**
     * Exhaustive over (mode, group state, next byte): from every reachable count (a85: 0..4
     * digits pending, hex: 0..1 digit pending), one input byte is decoded into a 4-byte buffer,
     * the least room the loop condition `o <= out.size - 4` admits. A branch writing more than 4
     * bytes would throw; the bytes written must be <= 4. The number of bytes a step writes depends
     * only on (mode, count, byte), never on `word` (doc I1-27), so this covers every state.
     * Each prefix is also tried with white space inside it (count unchanged).
     */
    @Test
    fun i1_27_asciiDecoderWritesAtMostFourPerStep() {
        for (a85 in listOf(true, false)) {
            val digit = if (a85) '!'.code.toByte() else '0'.code.toByte()
            for (count in 0..(if (a85) 4 else 1)) for (ws in listOf(false, true)) for (c in 0..255) {
                val dec = ObjStmScan.AsciiDecoder(a85)
                val prefix = ByteArray(count) { digit }.let { if (ws) byteArrayOf(' '.code.toByte()) + it + byteArrayOf('\n'.code.toByte()) else it }
                val big = ByteArray(64)
                assertEquals(prefix.size, dec.decode(prefix, 0, prefix.size, big, 0))
                assertEquals(0, dec.produced)
                val out = ByteArray(4)
                try {
                    dec.decode(byteArrayOf(c.toByte()), 0, 1, out, 0)
                } catch (e: IndexOutOfBoundsException) {
                    fail("a85=$a85 count=$count byte=$c wrote past 4 bytes")
                }
                assertTrue(dec.produced in 0..4)
            }
        }
    }

    /** Randomized: arbitrary data, chunking and buffer room; never writes past the buffer. */
    @Test
    fun i1_27_asciiDecoderRandomStreams() {
        val alphabet85 = "!\"#\$%&'()*+,-./0123456789:;<=>?@ABCDEFGHIJKLMNOPQRSTUVWXYZ[\\]^_`abcdefghijklmnopqrstuz~ \n\t".map { it.code.toByte() }
        val alphabetHex = "0123456789abcdefABCDEF> \n\tz".map { it.code.toByte() }
        repeat(20_000) {
            val a85 = rnd.nextBoolean()
            val alpha = if (a85) alphabet85 else alphabetHex
            val data = ByteArray(rnd.nextInt(0, 200)) { if (rnd.nextInt(30) == 0) rnd.nextInt(256).toByte() else alpha[rnd.nextInt(alpha.size)] }
            val dec = ObjStmScan.AsciiDecoder(a85)
            var i = 0
            while (i < data.size && !dec.ended) {
                val outOff = rnd.nextInt(0, 3)
                val out = ByteArray(outOff + 4 + rnd.nextInt(0, 6))
                val end = minOf(data.size, i + 1 + rnd.nextInt(0, 20))
                val used = dec.decode(data, i, end, out, outOff)
                assertTrue(dec.produced in 0..out.size - outOff)
                if (used == 0 && !dec.ended) fail("no progress")
                i += used
            }
        }
    }

    // ------------------------------------------------------------------ I1-26

    private fun seg(marker: Int, payload: ByteArray) = byteArrayOf(0xFF.toByte(), marker.toByte(), ((payload.size + 2) shr 8).toByte(), (payload.size + 2).toByte()) + payload

    private fun randomJpeg(): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        val jfix = "JFIF\u0000".toByteArray(Charsets.ISO_8859_1)
        repeat(rnd.nextInt(0, 12)) {
            if (rnd.nextInt(10) == 0) o.write(byteArrayOf(0x12, 0x34)) // garbage between segments
            if (rnd.nextInt(6) == 0) o.write(ByteArray(rnd.nextInt(1, 4)) { 0xFF.toByte() }) // fill bytes
            val extra = ByteArray(rnd.nextInt(0, 40)) { rnd.nextInt(256).toByte() }
            o.write(
                when (rnd.nextInt(9)) {
                    0 -> seg(0xE0, jfix + byteArrayOf(1, 2, 0, 0, 1, 0, 1) + extra)               // JFIF (+ thumbnail: rewritten)
                    1 -> seg(0xE1, "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + extra) // metadata
                    2 -> seg(0xE2, "ICC_PROFILE\u0000".toByteArray(Charsets.ISO_8859_1) + extra)
                    3 -> seg(0xEE, "Adobe".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0, 100, 0, 0, 0, 0, 1) + extra)
                    4 -> seg(0xFE, extra)                                                         // COM
                    5 -> seg(0xED, "Photoshop 3.0\u0000".toByteArray(Charsets.ISO_8859_1) + extra)
                    6 -> seg(0xDB, extra)                                                         // DQT
                    7 -> seg(0xE0 + rnd.nextInt(16), extra)
                    else -> seg(0xC4, extra)                                                      // DHT
                },
            )
        }
        o.write(seg(0xC0, byteArrayOf(8, 0, 1, 0, 1, 1, 1, 0x11, 0)))
        o.write(seg(0xDA, byteArrayOf(1, 1, 0, 0, 63, 0)))
        repeat(rnd.nextInt(0, 50)) { val b = rnd.nextInt(256); o.write(b); if (b == 0xFF) o.write(0) }
        o.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return o.toByteArray()
    }

    /**
     * I1-26: the metadata spans and rewrite spans of one scan, merged and sorted as
     * ImagePages.kt:106-107 does, are disjoint and inside [2, end], so readKept's
     * `k = span.start - pos` (ImagePages.kt:154) is never negative and its final `end - pos >= 0`.
     */
    @Test
    fun i1_26_jpegEditSpansDisjointAndInRange() {
        var withEdits = 0
        repeat(20_000) {
            val bytes = randomJpeg()
            val l = ImagePages.jpegScan(ByteArrayInputStream(bytes))
            if (l == null) fail("null layout: " + bytes.joinToString(" ") { "%02x".format(it) })
            l!!
            val spans = (l.metadata + l.rewrites.map { it.span }).sortedBy { it.start }
            if (spans.isNotEmpty()) withEdits++
            var pos = 2L
            for (s in spans) {
                if (s.start < pos || s.end < s.start) fail("overlap/order: $spans")
                pos = s.end
            }
            if (pos > l.end || l.end > bytes.size) fail("past end ${l.end}: $spans")
        }
        assertTrue("withEdits=$withEdits", withEdits > 10_000)
    }

    // ------------------------------------------------------------------ I1-28

    /** I1-28: RenderLimits.check at the Int and Float extremes: no wrap, the saturated page size still compares right. */
    @Test
    fun i1_28_renderCheckExtremes() {
        val huge = PageDims(Float.MAX_VALUE, Float.MAX_VALUE)
        val tiny = PageDims(Float.MIN_VALUE, Float.MIN_VALUE)
        assertEquals(Long.MAX_VALUE, RenderLimits.scaledWidth(huge, 16f)) // ceil(5.4e39).toLong() saturates
        assertNull(RenderLimits.check(RenderRequest(0, 16f, Int.MAX_VALUE, Int.MAX_VALUE, 1, 1), huge))
        assertNotNull(RenderLimits.check(RenderRequest(0, 16f, Int.MAX_VALUE, 0, Int.MAX_VALUE, 1), PageDims(1f, 1f)))
        assertNull(RenderLimits.check(RenderRequest(0, Float.MIN_VALUE, 0, 0, 1, 1), tiny)) // ceil of a tiny positive product is 1
        assertNotNull(RenderLimits.check(RenderRequest(0, 1f, 1, 0, 1, 1), tiny))
        for (w in listOf(1, 2, 2828, 8_000_000)) for (h in listOf(1, 2, 2829, 8_000_000)) {
            val r = RenderLimits.check(RenderRequest(0, 1f, 0, 0, w, h), null)
            assertEquals(w.toLong() * h > RenderLimits.MAX_PIXELS, r != null)
        }
    }
}
