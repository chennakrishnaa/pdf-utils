package app.venkat.offkit.engine.remote

import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfOcrText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** EngineWire encoding of the OCR request and reply, and the engine's path check for it. */
@RunWith(RobolectricTestRunner::class)
class OcrWireTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun requestRoundTripMalformedAndRedacted() {
        val r = EngineRequest.OcrPage("/j/in.pdf", 3, "/j/ocr.txt", "secret")
        assertEquals(r, EngineWire.decodeRequest(EngineWire.encodeRequest(r)))
        val plain = EngineRequest.OcrPage("/j/in.pdf", 0, "/j/ocr.txt")
        assertEquals(plain, EngineWire.decodeRequest(EngineWire.encodeRequest(plain)))
        assertEquals(listOf("/j/in.pdf", "/j/ocr.txt"), r.paths)
        assertEquals("/j/ocr.txt", r.out)
        assertFalse(r.toString(), r.toString().contains("secret"))
        val b = EngineWire.encodeRequest(r)
        for (bad in listOf(
            b.deepCopy().apply { putInt("page", -1) },
            b.deepCopy().apply { remove("page") },
            b.deepCopy().apply { remove("out") },
            b.deepCopy().apply { remove("pdf") },
            b.deepCopy().apply { putString("password", "a\u0000b") },
            b.deepCopy().apply { putString("password", "x".repeat(200)) },
        )) {
            assertTrue(runCatching { EngineWire.decodeRequest(bad) }.isFailure)
        }
    }

    @Test
    fun replyRoundTripAndMalformedReplies() {
        for (v in listOf(PdfOcrText.Ok(0, 0, false), PdfOcrText.Ok(3, 9, false), PdfOcrText.Ok(OcrLimits.MAX_UNITS, OcrLimits.MAX_UNITS, true), PdfOcrText.Err(PdfError.WrongPassword), PdfOcrText.Err(PdfError.Cancelled))) {
            assertEquals(v, EngineWire.decodeOcr(EngineWire.encodeOcr(v)))
            assertEquals(v, EngineWire.decodeOcr(EngineWire.encodeAny(v)))
        }
        fun malformed(p: PdfOcrText) = p is PdfOcrText.Err && p.error is PdfError.Io
        val ok = EngineWire.encodeOcr(PdfOcrText.Ok(5, 7, false))
        assertTrue(malformed(EngineWire.decodeOcr(ok.deepCopy().apply { putInt("units", OcrLimits.MAX_UNITS + 1) })))
        assertTrue(malformed(EngineWire.decodeOcr(ok.deepCopy().apply { putInt("units", -1) })))
        assertTrue(malformed(EngineWire.decodeOcr(ok.deepCopy().apply { remove("units") })))
        assertTrue(malformed(EngineWire.decodeOcr(ok.deepCopy().apply { remove("fullUnits") })))
        assertTrue(malformed(EngineWire.decodeOcr(ok.deepCopy().apply { putInt("fullUnits", 4) }))) // filtered longer
        assertTrue(malformed(EngineWire.decodeOcr(ok.deepCopy().apply { putInt("fullUnits", OcrLimits.MAX_UNITS + 1) })))
        assertTrue(malformed(EngineWire.decodeOcr(ok.deepCopy().apply { putInt("fullUnits", -1) })))
        assertEquals(PdfOcrText.Ok(5, 5, false), EngineWire.decodeOcr(ok.deepCopy().apply { putInt("fullUnits", 5) }))
        assertTrue(malformed(EngineWire.decodeOcr(ok.deepCopy().apply { putInt("truncated", 2) })))
        assertTrue(malformed(EngineWire.decodeOcr(ok.deepCopy().apply { putString("kind", "textOk") })))
        // A page-text reply is not an OCR reply.
        assertTrue(malformed(EngineWire.decodeOcr(EngineWire.encodePageText(app.venkat.offkit.engine.PdfPageText.Ok(1, false)))))
    }

    @Test
    fun checkPathsCoversBothPathsOfTheRequest() {
        val root = File(tmp.root, "cache/jobs").apply { mkdirs() }
        val job = File(root, "reader-1").apply { mkdirs() }
        val pdf = File(job, "in.pdf").apply { writeText("%PDF") }
        EngineServer.checkPaths(root, EngineRequest.OcrPage(pdf.path, 0, File(job, "ocr.txt").path).paths)
        for (req in listOf(
            EngineRequest.OcrPage(pdf.path, 0, File(tmp.root, "outside.txt").path),
            EngineRequest.OcrPage(File(tmp.root, "outside.pdf").path, 0, File(job, "ocr.txt").path),
            EngineRequest.OcrPage(pdf.path, 0, File(job, "../../escape.txt").path),
        )) {
            assertTrue(req.toString(), runCatching { EngineServer.checkPaths(root, req.paths) }.exceptionOrNull() is SecurityException)
        }
    }

    @Test
    fun engineKindTravelsMissingIsTesseractUnknownIsMalformed() {
        val paddle = EngineRequest.OcrPage("/j/in.pdf", 2, "/j/ocr.txt", null, OcrEngineKind.PADDLE)
        val b = EngineWire.encodeRequest(paddle)
        assertEquals("paddle", b.getString("ocrEngine"))
        assertEquals(paddle, EngineWire.decodeRequest(b))
        assertEquals("tesseract", EngineWire.encodeRequest(EngineRequest.OcrPage("/j/in.pdf", 0, "/j/ocr.txt")).getString("ocrEngine"))
        assertEquals(OcrEngineKind.TESSERACT, (EngineWire.decodeRequest(b.deepCopy().apply { remove("ocrEngine") }) as EngineRequest.OcrPage).engine)
        for (bad in listOf("PADDLE", "Tesseract", "", "easyocr")) {
            assertTrue(bad, runCatching { EngineWire.decodeRequest(b.deepCopy().apply { putString("ocrEngine", bad) }) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(paddle.toString().contains("engine=paddle"))
        // Stable names.
        assertEquals(listOf("tesseract", "paddle"), OcrEngineKind.entries.map { it.wireName })
        assertEquals(OcrEngineKind.PADDLE, OcrEngineKind.fromWire("paddle"))
    }

    @Test
    fun marksRoundTripMissingAreEmptyAndUnknownOrBadOnesAreIgnored() {
        val d = OcrMarkKind.DOUBTFUL
        val v = PdfOcrText.Ok(
            10, 20, false,
            marks = listOf(OcrMark(0, 3, d), OcrMark(5, 9, d, original = "wrdx")),
            fullMarks = listOf(OcrMark(12, 15, d)),
        )
        assertEquals(v, EngineWire.decodeOcr(EngineWire.encodeOcr(v)))
        assertEquals(v, EngineWire.decodeOcr(EngineWire.encodeAny(v)))
        // Stable names on the wire.
        assertEquals(listOf("doubtful", "corrected"), OcrMarkKind.entries.map { it.wireName })
        val b = EngineWire.encodeOcr(v)
        // An older reply without marks: no marks, the text is fine.
        val bare = b.deepCopy().apply { for (k in keySet().filter { it.contains("mark") }) remove(k) }
        assertEquals(PdfOcrText.Ok(10, 20, false), EngineWire.decodeOcr(bare))
        // A kind this build does not know (added later): that mark only is ignored.
        val newer = b.deepCopy().apply { putStringArray("markKinds", arrayOf("corrected-later", "doubtful")) }
        assertEquals(listOf(OcrMark(5, 9, d, "wrdx")), (EngineWire.decodeOcr(newer) as PdfOcrText.Ok).marks)
        // Out of the text, empty, overlapping, or a too long original: ignored, never an error.
        fun marksOf(ranges: IntArray, originals: Array<String?>? = null): List<OcrMark> {
            val x = b.deepCopy().apply {
                putIntArray("markRanges", ranges)
                putStringArray("markKinds", Array(ranges.size / 2) { "doubtful" })
                if (originals != null) putStringArray("markOriginals", originals) else remove("markOriginals")
            }
            return (EngineWire.decodeOcr(x) as PdfOcrText.Ok).marks
        }
        assertEquals(listOf(OcrMark(0, 10, d)), marksOf(intArrayOf(0, 10, 9, 11, -1, 2, 4, 4)))
        assertEquals(listOf(OcrMark(0, 2, d), OcrMark(3, 5, d)), marksOf(intArrayOf(0, 2, 1, 3, 3, 5)))
        val long = "x".repeat(OcrLimits.MAX_MARK_ORIGINAL_UNITS + 1)
        assertEquals(listOf(OcrMark(3, 5, d, "ok")), marksOf(intArrayOf(0, 2, 3, 5), arrayOf(long, "ok")))
        // Arrays that do not match: no marks.
        assertEquals(emptyList<OcrMark>(), marksOf(intArrayOf(0, 2, 3)))
        assertEquals(emptyList<OcrMark>(), marksOf(intArrayOf(0, 2), arrayOf("a", "b")))
        // The full text's marks are checked against the full text's length.
        val full = b.deepCopy().apply { putIntArray("full:markRanges", intArrayOf(19, 21)) }
        assertEquals(emptyList<OcrMark>(), (EngineWire.decodeOcr(full) as PdfOcrText.Ok).fullMarks)
        // Never more than MAX_MARKS.
        val n = OcrLimits.MAX_MARKS + 3
        val many = PdfOcrText.Ok(2 * n, 2 * n, false, List(n) { OcrMark(2 * it, 2 * it + 1, d) })
        assertEquals(OcrLimits.MAX_MARKS, (EngineWire.decodeOcr(EngineWire.encodeOcr(many)) as PdfOcrText.Ok).marks.size)
    }

    private fun alt(t: String, p: Float) = app.venkat.offkit.engine.ocr.OcrAlternative(t, p)

    // Probabilities in whole percents: they travel so.
    private val cands = listOf(app.venkat.offkit.engine.ocr.OcrCandidate(3, "m", 0.3f, listOf(alt("n", 0.6f), alt("r", 0.03f))))

    @Test
    fun candidatesAndAnchorsRoundTrip() {
        val d = OcrMarkKind.DOUBTFUL
        val v = PdfOcrText.Ok(
            10, 12, false,
            marks = listOf(OcrMark(0, 4, d, candidates = cands), OcrMark(5, 7, d)),
            fullMarks = listOf(OcrMark(2, 6, d, candidates = cands)),
            anchors = listOf("Quindle", "zorbel"),
        )
        val b = EngineWire.encodeOcr(v)
        assertEquals(v, EngineWire.decodeOcr(b))
        assertEquals(v, EngineWire.decodeOcr(EngineWire.encodeAny(v)))
        // The full view's candidates equal the filtered view's: sent once.
        assertEquals(null, b.getStringArray("full:markCands"))
        assertEquals(1, b.getInt("full:markCandsSame"))
        // Different candidates in the full view: sent for it.
        val other = v.copy(fullMarks = listOf(OcrMark(2, 6, d, candidates = listOf(cands[0].copy(at = 1)))))
        assertEquals(other, EngineWire.decodeOcr(EngineWire.encodeOcr(other)))
        // The reading's percent is rounded down, so a character below 0.5 stays below it.
        val edge = app.venkat.offkit.engine.ocr.OcrCandidate(0, "a", 0.4999f, listOf(alt("o", 0.304f)))
        assertEquals(listOf(edge.copy(probability = 0.49f, alternatives = listOf(alt("o", 0.3f)))), EngineWire.decodeCands(EngineWire.encodeCands(listOf(edge)), 4))
    }

    @Test
    fun missingOrMalformedCandidatesAndAnchorsAreEmptyAndTheReplyStillSucceeds() {
        val d = OcrMarkKind.DOUBTFUL
        val v = PdfOcrText.Ok(10, 12, false, marks = listOf(OcrMark(0, 4, d, candidates = cands)), anchors = listOf("Quindle"))
        val b = EngineWire.encodeOcr(v)
        val plain = PdfOcrText.Ok(10, 12, false, marks = listOf(OcrMark(0, 4, d)))
        // Missing: none. The A2 key is no longer read.
        assertEquals(plain, EngineWire.decodeOcr(b.deepCopy().apply { remove("markCands"); remove("ocrAnchors") }))
        assertEquals(plain, EngineWire.decodeOcr(b.deepCopy().apply { remove("markCands"); remove("ocrAnchors"); putStringArray("markChars", arrayOf("m\u001F0.3\u001Fn\u001F0.6")) }))
        // Malformed candidates: that mark has none, the mark and the reply stand.
        for (bad in listOf("", "3", "3\u001Fm\u001F30", "x\u001Fm\u001F30\u001Fn\u001F60", "3\u001Fm\u001F101\u001Fn\u001F60",
            "3\u001Fm\u001F0.3\u001Fn\u001F60", "-1\u001Fm\u001F30\u001Fn\u001F60", "4\u001Fm\u001F30\u001Fn\u001F60", // offset outside the word
            "03\u001Fm\u001F30\u001Fn\u001F60", "3\u001Fmm\u001F30\u001Fn\u001F60", "3\u001F\u001F30\u001Fn\u001F60",
            "2\u001Fm\u001F30\u001Fn\u001F60\u001E1\u001Fu\u001F30\u001Fa\u001F60", // out of order
            "3\u001Fm\u001F30\u001Fn\u001F60\u001E",
            (1..70).joinToString("\u001E") { "3\u001Fm\u001F30\u001Fn\u001F60" })) {
            val got = EngineWire.decodeOcr(b.deepCopy().apply { putStringArray("markCands", arrayOf(bad)) })
            assertEquals(bad, PdfOcrText.Ok(10, 12, false, marks = listOf(OcrMark(0, 4, d)), anchors = listOf("Quindle")), got)
        }
        // An array of the wrong length: no candidates.
        assertEquals(listOf(OcrMark(0, 4, d)), (EngineWire.decodeOcr(b.deepCopy().apply { putStringArray("markCands", arrayOf("a", "b")) }) as PdfOcrText.Ok).marks)
        // Anchors: bad entries dropped, the cap kept.
        val anchors = arrayOf("Good", "ba3d", "", "x".repeat(OcrLimits.MAX_ANCHOR_UNITS + 1), "stop.", null, "Fine")
        assertEquals(listOf("Good", "Fine"), (EngineWire.decodeOcr(b.deepCopy().apply { putStringArray("ocrAnchors", anchors) }) as PdfOcrText.Ok).anchors)
        val many = Array(OcrLimits.MAX_ANCHORS + 5) { "word" }
        assertEquals(OcrLimits.MAX_ANCHORS, (EngineWire.decodeOcr(b.deepCopy().apply { putStringArray("ocrAnchors", many) }) as PdfOcrText.Ok).anchors.size)
        // A wrong type under the key: none, still Ok.
        assertEquals(emptyList<String>(), (EngineWire.decodeOcr(b.deepCopy().apply { putInt("ocrAnchors", 3) }) as PdfOcrText.Ok).anchors)
    }

    @Test
    fun anA1StyleReplyStillParses() {
        // As A1 wrote it: marks without candidates, no anchors.
        val b = android.os.Bundle().apply {
            putString("kind", "ocrOk")
            putInt("units", 10)
            putInt("fullUnits", 12)
            putInt("truncated", 0)
            putIntArray("markRanges", intArrayOf(0, 4))
            putStringArray("markKinds", arrayOf("doubtful"))
        }
        assertEquals(PdfOcrText.Ok(10, 12, false, marks = listOf(OcrMark(0, 4, OcrMarkKind.DOUBTFUL))), EngineWire.decodeOcr(b))
        // And a corrected mark sent by a newer writer is read with its original.
        val c = android.os.Bundle(b).apply {
            putStringArray("markKinds", arrayOf("corrected"))
            putStringArray("markOriginals", arrayOf("quimdle"))
        }
        assertEquals(listOf(OcrMark(0, 4, OcrMarkKind.CORRECTED, "quimdle")), (EngineWire.decodeOcr(c) as PdfOcrText.Ok).marks)
    }
}
