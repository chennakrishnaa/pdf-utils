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

    private val ev = app.venkat.offkit.ocr.CtcTestEvidence.mark(0, "quimdle", 3, 'n').ctc!!
    private val ev2 = app.venkat.offkit.ocr.CtcTestEvidence.mark(0, "zorxel", 3, 'b').ctc!!

    @Test
    fun evidenceAndAnchorsRoundTripAndAWordInBothViewsIsSentOnce() {
        val d = OcrMarkKind.DOUBTFUL
        val v = PdfOcrText.Ok(
            10, 30, false,
            marks = listOf(OcrMark(0, 7, d, ctc = ev), OcrMark(8, 10, d)),
            fullMarks = listOf(OcrMark(0, 7, d, ctc = ev), OcrMark(8, 10, d), OcrMark(20, 26, d, ctc = ev2)),
            anchors = listOf("Quindle", "zorbel"),
        )
        val b = EngineWire.encodeOcr(v)
        assertEquals(v, EngineWire.decodeOcr(b))
        assertEquals(v, EngineWire.decodeOcr(EngineWire.encodeAny(v)))
        // One pool entry per distinct evidence: the word of both views travels once.
        assertEquals(2, b.getStringArray("ctcLabels")!!.size)
        assertEquals(listOf(0, -1), b.getIntArray("markCtc")!!.toList())
        assertEquals(listOf(0, -1, 1), b.getIntArray("full:markCtc")!!.toList())
        assertEquals((ev.steps + ev2.steps) * app.venkat.offkit.engine.CtcEvidence.STEP_BYTES, b.getByteArray("ctcData")!!.size)
        // Evidence on a corrected mark is not sent.
        val c = PdfOcrText.Ok(10, 10, false, marks = listOf(OcrMark(0, 7, OcrMarkKind.CORRECTED, original = "quimdle", ctc = ev)))
        assertEquals(PdfOcrText.Ok(10, 10, false, marks = listOf(OcrMark(0, 7, OcrMarkKind.CORRECTED, original = "quimdle"))), EngineWire.decodeOcr(EngineWire.encodeOcr(c)))
    }

    @Test
    fun missingOrMalformedEvidenceAndAnchorsAreEmptyAndTheReplyStillSucceeds() {
        val d = OcrMarkKind.DOUBTFUL
        val v = PdfOcrText.Ok(10, 12, false, marks = listOf(OcrMark(0, 7, d, ctc = ev)), anchors = listOf("Quindle"))
        val b = EngineWire.encodeOcr(v)
        val plain = PdfOcrText.Ok(10, 12, false, marks = listOf(OcrMark(0, 7, d)), anchors = listOf("Quindle"))
        fun got(f: android.os.Bundle.() -> Unit) = EngineWire.decodeOcr(b.deepCopy().apply(f))
        // Missing pieces: none. The E1 key is no longer read.
        for (k in listOf("markCtc", "ctcLabels", "ctcSteps", "ctcData")) assertEquals(k, plain, got { remove(k) })
        assertEquals(plain, got { remove("markCtc"); putStringArray("markCands", arrayOf("3\u001Fm\u001F30\u001Fn\u001F60")) })
        // Malformed: that mark has none, the mark and the reply stand.
        val steps = ev.steps
        val bads: List<android.os.Bundle.() -> Unit> = listOf(
            { putIntArray("markCtc", intArrayOf(1)) }, // index outside the pool
            { putIntArray("markCtc", intArrayOf(0, 0)) }, // wrong length
            { putIntArray("ctcSteps", intArrayOf(steps + 1)) }, // bytes do not add up
            { putIntArray("ctcSteps", intArrayOf(0)) },
            { putIntArray("ctcSteps", intArrayOf(steps, 1)) }, // arrays disagree
            { putStringArray("ctcLabels", arrayOf("aa")) }, // repeated label
            { putStringArray("ctcLabels", arrayOf("")) }, // classes outside the table
            { putStringArray("ctcLabels", arrayOf(null)) },
            { putByteArray("ctcData", ByteArray(steps * 10) { 0x7F }) }, // class 127 outside the table
            { putInt("ctcData", 3) }, // wrong type
            { putString("markCtc", "0") },
        )
        for ((i, bad) in bads.withIndex()) assertEquals("case $i", plain, got(bad))
        // Anchors: bad entries dropped, the cap kept.
        val anchors = arrayOf("Good", "ba3d", "", "x".repeat(OcrLimits.MAX_ANCHOR_UNITS + 1), "stop.", null, "Fine")
        assertEquals(listOf("Good", "Fine"), (got { putStringArray("ocrAnchors", anchors) } as PdfOcrText.Ok).anchors)
        val many = Array(OcrLimits.MAX_ANCHORS + 5) { "word" }
        assertEquals(OcrLimits.MAX_ANCHORS, (got { putStringArray("ocrAnchors", many) } as PdfOcrText.Ok).anchors.size)
        assertEquals(emptyList<String>(), (got { putInt("ocrAnchors", 3) } as PdfOcrText.Ok).anchors)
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
