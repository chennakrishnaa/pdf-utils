package app.venkat.offkit.properties.engine

import app.venkat.offkit.engine.ImagePages
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfInputs
import app.venkat.offkit.properties.engine.Prop.bytes
import app.venkat.offkit.properties.engine.Prop.chance
import app.venkat.offkit.properties.engine.Prop.pick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** Properties of JPEG metadata removal (SA-7) and open-failure mapping (SR3-5 / SA-4). */
class ImagePagesPropertyTest {
    private val secret = "SECRET-GPS".toByteArray(Charsets.ISO_8859_1)

    private fun seg(marker: Int, payload: ByteArray): ByteArray =
        byteArrayOf(0xFF.toByte(), marker.toByte(), ((payload.size + 2) shr 8).toByte(), (payload.size + 2).toByte()) + payload

    private fun contains(h: ByteArray, n: ByteArray) = (0..h.size - n.size).any { i -> n.indices.all { h[i + it] == n[it] } }

    /**
     * SA-7: for any sequence of APPn and comment segments before the frame (JFIF and Adobe with
     * extra bytes, EXIF, XMP, comments, unknown APPn), the edited JPEG keeps no byte of any
     * metadata payload, keeps an ICC profile whole, and keeps everything from the frame header on
     * byte for byte.
     */
    @Test
    fun jpegMetadataIsRemovedAndImageDataKept() {
        Prop.forAll("JPEG metadata removed", 1000, { r ->
            List(1 + r.nextInt(6)) {
                val extra = r.bytes(r.nextInt(12)).map { (it.toInt() and 0x7F).toByte() }.toByteArray()
                when (r.nextInt(7)) {
                    0 -> 0xE0 to "JFIF\u0000".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(1, 2, 0, 0, 72, 0, 72) + byteArrayOf(0, 0) + (if (r.chance(0.5)) secret + extra else ByteArray(0))
                    1 -> 0xEE to "Adobe".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0, 100, 0, 0, 0, 0, 1) + (if (r.chance(0.5)) secret + extra else ByteArray(0))
                    2 -> 0xE1 to "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + secret + extra
                    3 -> 0xE2 to "ICC_PROFILE\u0000".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(1, 1) + extra
                    4 -> 0xFE to secret + extra
                    5 -> (0xE3 + r.nextInt(13)).let { m -> m to (if (m == 0xEE) "X".toByteArray() else ByteArray(0)) + secret + extra }
                    else -> 0xE0 to "JFXX\u0000".toByteArray(Charsets.ISO_8859_1) + secret + extra
                }
            }
        }, { l -> Prop.shrinkList(l).filter { it.isNotEmpty() } }, { l -> l.joinToString { "%02X:%s".format(it.first, Prop.hexDump(it.second, 40)) } }) { segs ->
            val out = ByteArrayOutputStream()
            out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
            for ((m, p) in segs) out.write(seg(m, p))
            val imageStart = out.size()
            out.write(seg(0xC0, byteArrayOf(8, 0, 4, 0, 4, 1, 1, 0x11, 0)))
            out.write(seg(0xDA, byteArrayOf(1, 1, 0, 0, 63, 0)))
            out.write(byteArrayOf(1, 2, 3, 4, 0xFF.toByte(), 0xD9.toByte()))
            val jpeg = out.toByteArray()
            val layout = ImagePages.jpegScan(ByteArrayInputStream(jpeg))
            assertNotNull("scan rejected a well-formed JPEG", layout)
            val edits = (layout!!.metadata.map { it to ByteArray(0) } + layout.rewrites.map { it.span to it.bytes }).sortedBy { it.first.start }
            val edited = ByteArrayOutputStream()
            var pos = 0L
            for ((span, bytes) in edits) {
                assertTrue("overlapping edits", span.start >= pos)
                edited.write(jpeg, pos.toInt(), (span.start - pos).toInt()); edited.write(bytes); pos = span.end
            }
            edited.write(jpeg, pos.toInt(), (jpeg.size - pos).toInt())
            val e = edited.toByteArray()
            assertTrue("metadata payload survived", !contains(e, secret))
            val tail = jpeg.copyOfRange(imageStart, jpeg.size)
            assertTrue("image data changed", e.copyOfRange(e.size - tail.size, e.size).contentEquals(tail))
            for ((m, p) in segs) if (m == 0xE2) assertTrue("ICC profile not kept whole", contains(e, seg(m, p)))
        }
    }

    /**
     * SR3-5 / SA-4: an open failure maps to OutOfMemory exactly when it is an allocation failure
     * (Java OutOfMemoryError, or MuPDF's malloc/calloc/realloc messages), to Io for "cannot open"
     * messages that are not, and to Corrupt otherwise.
     */
    @Test
    fun openFailuresMapByCause() {
        Prop.forAll("open failure mapping", 2000, { r ->
            r.pick("malloc (", "calloc (", "realloc (", "cannot open ", "cycle in page tree ", "", "x OutOfMemoryError ", "cannot find page ") +
                String(CharArray(r.nextInt(20)) { ('a'.code + r.nextInt(26)).toChar() })
        }) { msg ->
            val oom = msg.startsWith("malloc (") || msg.startsWith("calloc (") || msg.startsWith("realloc (") || "OutOfMemoryError" in msg
            val want = when { oom -> PdfError.OutOfMemory; msg.startsWith("cannot open") -> null; else -> PdfError.Corrupt }
            val got = PdfInputs.classifyOpenFailure(RuntimeException(msg)).error
            if (want == null) assertTrue("$got", got is PdfError.Io) else assertEquals(want, got)
        }
    }
}
