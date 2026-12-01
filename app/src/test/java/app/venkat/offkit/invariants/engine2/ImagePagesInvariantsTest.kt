package app.venkat.offkit.invariants.engine2

import app.venkat.offkit.engine.ImageLimits
import app.venkat.offkit.engine.ImagePages
import app.venkat.offkit.engine.PageSize
import com.artifex.mupdf.fitz.PDFDocument
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.random.Random

/** docs/invariants/engine-core-2.md, ImagePages entries I3-07..I3-10, on the real code. */
class ImagePagesInvariantsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun seg(marker: Int, payload: ByteArray): ByteArray {
        val len = payload.size + 2
        return byteArrayOf(0xFF.toByte(), marker.toByte(), (len shr 8).toByte(), len.toByte()) + payload
    }

    private fun ascii(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    /** A random JPEG-shaped byte sequence: segments of every class the scanner distinguishes, fill bytes, garbage, scans. */
    private fun randomJpeg(r: Random): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        val heads = listOf(ascii("JFIF\u0000"), ascii("Adobe"), ascii("ICC_PROFILE\u0000"), ascii("Exif\u0000\u0000"), ascii("http://ns.adobe.com/xap/1.0/\u0000"), ByteArray(0))
        fun payload(): ByteArray {
            val h = heads[r.nextInt(heads.size)]
            val extra = when (r.nextInt(4)) { 0 -> 0; 1 -> r.nextInt(0, 8); 2 -> r.nextInt(0, 40); else -> r.nextInt(0, 400) }
            return (h + r.nextBytes(extra)).copyOf(r.nextInt(0, h.size + extra + 1).coerceAtLeast(if (r.nextBoolean()) h.size + extra else 0))
        }
        repeat(r.nextInt(0, 12)) {
            when (r.nextInt(9)) {
                0 -> out.write(seg(0xE0, payload()))
                1 -> out.write(seg(0xEE, payload()))
                2 -> out.write(seg(0xE0 + r.nextInt(16), payload()))
                3 -> out.write(seg(0xFE, payload()))
                4 -> out.write(seg(0xDB, r.nextBytes(r.nextInt(0, 70))))
                5 -> out.write(seg(0xC0, byteArrayOf(8, 0, 10, 0, 12, 3) + r.nextBytes(r.nextInt(0, 9))))
                6 -> out.write(ByteArray(r.nextInt(1, 4)) { 0xFF.toByte() }) // fill bytes before the next marker
                7 -> out.write(r.nextBytes(r.nextInt(0, 3)).map { if (it == 0xFF.toByte()) 0 else it }.toByteArray()) // garbage
                else -> out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
            }
        }
        if (r.nextInt(5) > 0) {
            out.write(seg(0xDA, byteArrayOf(1, 1, 0, 0x3F, 0)))
            repeat(r.nextInt(0, 6)) {
                out.write(r.nextBytes(r.nextInt(0, 50)).map { if (it == 0xFF.toByte()) 0x12 else it }.toByteArray())
                when (r.nextInt(4)) {
                    0 -> out.write(byteArrayOf(0xFF.toByte(), 0))
                    1 -> out.write(byteArrayOf(0xFF.toByte(), (0xD0 + r.nextInt(8)).toByte()))
                    2 -> out.write(seg(0xC4, r.nextBytes(r.nextInt(0, 20))))
                    else -> out.write(seg(0xE1, payload())) // after the first scan: never classified
                }
            }
        }
        if (r.nextInt(6) > 0) out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        out.write(r.nextBytes(r.nextInt(0, 20)))
        return out.toByteArray()
    }

    private val readKept = ImagePages::class.java.getDeclaredMethod("readKept", File::class.java, Long::class.javaPrimitiveType, List::class.java)
        .apply { isAccessible = true }

    /**
     * I3-07: for every random layout the scanner accepts, the sorted edit spans are ascending,
     * disjoint and within [0, end], every one lies before the first scan; and the real private
     * `readKept` builds exactly `end + sum(delta)` bytes: the kept bytes of the file in order with
     * each span replaced.
     */
    @Test
    fun i3_07_editSpansAreDisjointAscendingAndInsideTheImage() {
        val r = Random(707)
        var accepted = 0
        var withEdits = 0
        repeat(6000) { case ->
            val bytes = randomJpeg(r)
            val f = File(tmp.root, "j.jpg").apply { writeBytes(bytes) }
            val layout = ImagePages.jpegScan(f) ?: return@repeat
            accepted++
            val edits = (layout.metadata.map { ImagePages.Rewrite(it, ByteArray(0)) } + layout.rewrites).sortedBy { it.span.start }
            var pos = 0L
            for (e in edits) {
                assertTrue("case $case", e.span.start >= pos && e.span.start < e.span.end)
                assertTrue("case $case", layout.scanStart < 0 || e.span.end <= layout.scanStart)
                pos = e.span.end
            }
            assertTrue("case $case", pos <= layout.end && layout.end <= bytes.size)
            if (edits.isEmpty()) return@repeat
            withEdits++
            val kept = readKept.invoke(ImagePages, f, layout.end, edits) as ByteArray
            val expect = ByteArrayOutputStream()
            var p = 0
            for (e in edits) {
                expect.write(bytes, p, (e.span.start - p).toInt())
                expect.write(e.bytes)
                p = e.span.end.toInt()
            }
            expect.write(bytes, p, (layout.end - p).toInt())
            assertArrayEquals("case $case", expect.toByteArray(), kept)
        }
        assertTrue("too few accepted: $accepted / $withEdits", accepted > 1500 && withEdits > 500)
    }

    /**
     * I3-08 (exhaustive over the branch): the rewrite branch runs only with k == META_PEEK (12) and
     * payload > 12; for every JFIF/Adobe payload length 13..1000 the rewritten segment declares
     * exactly its own length (2 marker bytes + declared length).
     */
    @Test
    fun i3_08_rewrittenSegmentsDeclareTheirOwnLength() {
        for (marker in intArrayOf(0xE0, 0xEE)) for (len in 13..1000) {
            val head = if (marker == 0xE0) ascii("JFIF\u0000") else ascii("Adobe")
            val payload = head + ByteArray(len - head.size) { 7 }
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + seg(marker, payload) + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
            val f = File(tmp.root, "r.jpg").apply { writeBytes(jpeg) }
            val layout = ImagePages.jpegScan(f)!!
            assertEquals(1, layout.rewrites.size)
            val seg = layout.rewrites[0].bytes
            assertEquals(0, seg[2].toInt())
            assertEquals(seg.size - 2, seg[3].toInt() and 0xFF)
            assertEquals(if (marker == 0xE0) 18 else 16, seg.size)
        }
    }

    private val upright = ImagePages::class.java.getDeclaredMethod(
        "uprightCm", Int::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType,
        Float::class.javaPrimitiveType, Float::class.javaPrimitiveType,
    ).apply { isAccessible = true }
    private val quarter = ImagePages::class.java.getDeclaredMethod("isQuarterTurn", Int::class.javaPrimitiveType).apply { isAccessible = true }

    /**
     * I3-09 (exhaustive over MuPDF's orientation range 0..8, dyadic boxes so every product is
     * exact): the cm matrix maps the unit square's corners onto exactly the box's corners, and the
     * image's u axis (its stored width) is drawn vertically exactly when isQuarterTurn. Outside
     * 0..8 the two disagree for even values (shown, not reachable: MuPDF returns 0..8).
     */
    @Test
    fun i3_09_cmMatrixCoversTheBoxAndAgreesWithQuarterTurn() {
        val boxes = listOf(floatArrayOf(0f, 0f, 1f, 1f), floatArrayOf(24f, 36.5f, 547f, 769f), floatArrayOf(0.25f, 0f, 14400f, 0.125f))
        for (o in 0..8) for (bx in boxes) {
            val (x, y, w, h) = bx.toList()
            val m = upright.invoke(ImagePages, o, x, y, w, h) as FloatArray
            val corners = listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f).map { (u, v) -> (m[0] * u + m[2] * v + m[4] + 0f) to (m[1] * u + m[3] * v + m[5] + 0f) }.toSet()
            assertEquals("o=$o", setOf(x to y, x + w to y, x to y + h, x + w to y + h), corners)
            val qt = quarter.invoke(ImagePages, o) as Boolean
            if (qt) assertTrue("o=$o", m[0] == 0f && m[3] == 0f) else assertTrue("o=$o", m[1] == 0f && m[2] == 0f)
        }
        // Outside MuPDF's range: an even value is a "quarter turn" for the page size but drawn as stored.
        assertEquals(true, quarter.invoke(ImagePages, 10))
        val m = upright.invoke(ImagePages, 10, 0f, 0f, 1f, 1f) as FloatArray
        assertEquals(1f, m[0])
    }

    private fun png(w: Int, h: Int): File {
        val img = BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY)
        return File(tmp.root, "p-${w}x$h.png").apply { ImageIO.write(img, "png", this) }
    }

    private fun fitPage(w: Int, h: Int): Pair<Float, Float> {
        val doc = PDFDocument()
        try {
            ImagePages.appendImagePage(doc, png(w, h), PageSize.FIT_IMAGE)
            val b = ImagePages.pageSizeOf(doc, 0)
            return b.x1 to b.y1
        } finally {
            doc.destroy()
        }
    }

    /**
     * I3-10 asserted (failed before the fix: a 65,500 x 1 image made a 14,400 x 0.22 pt page, read
     * back as 1 x 1). Now the short side is raised to 1 pt, so the page reads back as 14,400 x 1.
     */
    @Test
    fun i3_10_fitImagePagesAreAtLeastOnePoint() {
        // Every FIT_IMAGE page side must be >= 1 pt, else MuPDF does not read the page the app wrote:
        // the page read back must have the image's long side (14,400 pt).
        val (pw, ph) = fitPage(65_500, 1)
        assertEquals("page $pw x $ph", 14_400f, pw, 0.01f)
        assertEquals("page $pw x $ph", 1f, ph, 0f)
        val (tw, th) = fitPage(1, 65_500) // the tall case
        assertEquals(1f, tw, 0f)
        assertEquals(14_400f, th, 0.01f)
    }

    /**
     * I3-10 regression (formerly the counterexample exhibit, which asserted the 1 x 1 read-back):
     * the extreme panorama now reads back exactly like the 14,400 x 1 control, which is unchanged.
     */
    @Test
    fun i3_10_panoramaPageMatchesTheControl() {
        val (pw, ph) = fitPage(65_500, 1)
        val (qw, qh) = fitPage(14_400, 1) // control: aspect 14,400:1 gives a 14,400 x 1 pt page
        assertEquals(14_400f, qw, 0.01f)
        assertEquals(1f, qh, 1e-4f)
        assertEquals(qw, pw, 0.01f)
        assertEquals(qh, ph, 1e-4f)
    }

    /** The pre-fix FIT_IMAGE formula (before I3-10), kept as the reference for ordinary images. */
    private fun preFixPage(dw: Float, dh: Float): Pair<Float, Float> {
        val s = minOf(1f, 14400f / maxOf(dw, dh))
        return dw * s to dh * s
    }

    /**
     * I3-10 for every size the gate admits (each edge 1..ImageLimits.MAX_EDGE = 65,500):
     * - exhaustive over the worst cases, one side 1 or 2 px and the other 1..65,500 (both ways),
     *   plus 2,000,000 seeded random sizes (log-uniform edges, so extreme aspects are common);
     * - each page side is in [1, 14400] pt, and the image fitted into it as `appendImagePage` does
     *   (scale = min(pageW / dw, pageH / dh)) fits inside the page and fills its long side;
     * - below 14,000:1 the page equals the pre-fix formula;
     * - exhaustive over both edges in 1..10,000 with aspect <= 100:1: bit-identical to the pre-fix
     *   formula.
     */
    /** G3: the long side never exceeds 14,400 pt, also where the float scale rounds up. */
    @Test
    fun fitPageLongSideIsCappedExactly() {
        assertEquals(14400f to 1f, ImagePages.fitImagePageSize(16_559f, 1f))
        assertEquals(1f to 14400f, ImagePages.fitImagePageSize(1f, 16_559f))
    }

    @Test
    fun i3_10_property_fitPageSidesAreAtLeastOnePointAndOrdinarySizesUnchanged() {
        fun check(w: Int, h: Int) {
            val dw = w.toFloat()
            val dh = h.toFloat()
            val (pw, ph) = ImagePages.fitImagePageSize(dw, dh)
            // Both bounds exact: >= 1 pt (I3-10) and <= 14,400 pt (the scale-down alone rounded
            // e.g. 16,559 x 1 to 14,400.001 pt; capped since G3).
            assertTrue("$w x $h -> $pw x $ph", pw >= 1f && ph >= 1f && pw <= 14400f && ph <= 14400f)
            val scale = minOf(pw / dw, ph / dh)
            val iw = dw * scale
            val ih = dh * scale
            assertTrue("$w x $h image $iw x $ih in $pw x $ph", iw <= pw * (1 + 1e-6f) && ih <= ph * (1 + 1e-6f))
            assertEquals("$w x $h long side filled", maxOf(pw, ph), if (w >= h) iw else ih, maxOf(pw, ph) * 1e-6f)
            if (maxOf(w, h).toDouble() / minOf(w, h) < 14_000.0) {
                val (ew, eh) = preFixPage(dw, dh)
                assertEquals("$w x $h", minOf(14400f, ew) to minOf(14400f, eh), pw to ph)
            }
        }
        val maxEdge = ImageLimits.MAX_EDGE
        for (l in 1..maxEdge) { check(l, 1); check(1, l); check(l, 2); check(2, l) }
        val r = Random(310)
        repeat(2_000_000) {
            fun edge() = Math.exp(r.nextDouble() * Math.log(maxEdge.toDouble())).toInt().coerceIn(1, maxEdge)
            check(edge(), edge())
        }
        var ordinary = 0L
        for (w in 1..10_000) {
            for (h in maxOf(1, (w + 99) / 100)..minOf(10_000, w * 100)) {
                val (pw, ph) = ImagePages.fitImagePageSize(w.toFloat(), h.toFloat())
                val (ew, eh) = preFixPage(w.toFloat(), h.toFloat())
                if (pw.toRawBits() != ew.toRawBits() || ph.toRawBits() != eh.toRawBits()) {
                    throw AssertionError("$w x $h: $pw x $ph, pre-fix $ew x $eh")
                }
                ordinary++
            }
        }
        assertTrue("ordinary sizes checked: $ordinary", ordinary > 50_000_000L)
    }
}
