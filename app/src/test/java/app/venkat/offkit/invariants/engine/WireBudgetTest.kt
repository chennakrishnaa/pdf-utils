package app.venkat.offkit.invariants.engine

import app.venkat.offkit.engine.CtcEvidence
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.PdfOcrText
import app.venkat.offkit.engine.remote.EngineWire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

/**
 * Wire budget of the OCR reply (docs/invariants/engine-core.md I1-19, I1-25, I1-30, I1-31,
 * I1-32), measured with a real (Robolectric) Parcel through the real EngineWire.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WireBudgetTest {
    private val rnd = Random(30)

    /** Distinct evidence: [steps] steps, slot classes over a [labels]-letter table, seeded by [seed]. */
    private fun evidence(steps: Int, seed: Int, labels: Int = 26): CtcEvidence {
        val table = (0 until labels).map { ('a' + it) }.joinToString("")
        val r = Random(seed)
        val data = ByteArray(steps * CtcEvidence.STEP_BYTES) { i -> if (i % 2 == 0) r.nextInt(0, labels + 1).toByte() else r.nextInt(0, 256).toByte() }
        // Make every entry distinct whatever the random bytes: the first slot's probability is the seed's low byte, the second the next.
        data[1] = seed.toByte(); data[3] = (seed shr 8).toByte(); data[5] = (seed shr 16).toByte()
        return CtcEvidence.of(table, data)!!
    }

    /** As OcrPageOp makes them: ordered, non-overlapping, at most MAX_MARKS, doubtful (the engine never makes CORRECTED). */
    private fun marks(n: Int, units: Int, seed: Int, steps: () -> Int): List<OcrMark> {
        val out = ArrayList<OcrMark>()
        var pos = 0
        for (i in 0 until n) {
            val start = pos + rnd.nextInt(0, 3)
            val end = start + 1 + rnd.nextInt(0, 8)
            if (end > units) break
            out.add(OcrMark(start, end, OcrMarkKind.DOUBTFUL, null, if (rnd.nextInt(4) == 0) null else evidence(steps(), seed * 4096 + i)))
            pos = end
        }
        return out
    }

    private fun anchors(n: Int, len: () -> Int) = List(n) { i -> (0 until len()).map { ('a' + (i + it) % 26) }.joinToString("") }

    private fun worstCase(): PdfOcrText.Ok {
        val u = OcrLimits.MAX_UNITS
        return PdfOcrText.Ok(
            u, u, true,
            marks(OcrLimits.MAX_MARKS, u, 1) { CtcEvidence.MAX_STEPS },
            marks(OcrLimits.MAX_MARKS, u, 2) { CtcEvidence.MAX_STEPS },
            anchors(OcrLimits.MAX_ANCHORS) { OcrLimits.MAX_ANCHOR_UNITS },
        )
    }

    private fun strip(ms: List<OcrMark>) = ms.map { Triple(it.start, it.end, it.kind) }

    /** I1-30/31: within budget; what is kept is decoded as sent. */
    private fun checkReply(r: PdfOcrText.Ok) {
        val b = EngineWire.encodeOcr(r)
        val size = EngineWire.parcelSize(b)
        assertTrue("reply $size bytes", size <= OcrLimits.MAX_REPLY_BYTES)
        val d = EngineWire.decodeOcr(b) as PdfOcrText.Ok
        assertEquals(r.units, d.units); assertEquals(r.fullUnits, d.fullUnits); assertEquals(r.truncated, d.truncated)
        assertTrue(d.marks.isEmpty() || strip(d.marks) == strip(r.marks))
        assertTrue(d.fullMarks.isEmpty() || strip(d.fullMarks) == strip(r.fullMarks))
        if (d.fullMarks.isNotEmpty()) assertEquals(strip(r.marks), strip(d.marks)) // full marks are dropped first
        assertEquals(r.anchors.take(d.anchors.size), d.anchors)
        for ((sent, got) in (r.marks.zip(d.marks) + r.fullMarks.zip(d.fullMarks))) if (got.ctc != null) assertEquals(sent.ctc, got.ctc)
    }

    @Test
    fun i1_30_worstCaseReplyFitsAndRoundTrips() = checkReply(worstCase())

    @Test
    fun i1_30_randomRepliesFitAndRoundTrip() {
        repeat(60) { k ->
            val u = rnd.nextInt(0, OcrLimits.MAX_UNITS + 1)
            val f = rnd.nextInt(u, OcrLimits.MAX_UNITS + 1)
            val stepMax = listOf(1, 20, 100, CtcEvidence.MAX_STEPS)[k % 4]
            val r = PdfOcrText.Ok(
                u, f, rnd.nextBoolean(),
                marks(rnd.nextInt(0, OcrLimits.MAX_MARKS + 1), u, 10 + 2 * k) { rnd.nextInt(1, stepMax + 1) },
                marks(rnd.nextInt(0, OcrLimits.MAX_MARKS + 1), f, 11 + 2 * k) { rnd.nextInt(1, stepMax + 1) },
                anchors(rnd.nextInt(0, OcrLimits.MAX_ANCHORS + 1)) { rnd.nextInt(4, OcrLimits.MAX_ANCHOR_UNITS + 1) },
            )
            checkReply(r)
        }
    }

    /** I1-25: the unmeasured fallback (EngineWire.kt:614) is far within the budget, whatever the reply. */
    @Test
    fun i1_25_fallbackIsSmall() {
        val b = EngineWire.fitOcr(worstCase(), 0)
        val size = EngineWire.parcelSize(b)
        assertTrue("fallback $size bytes", size <= 1024)
        assertEquals(setOf("kind", "units", "fullUnits", "truncated"), b.keySet())
    }

    /** I1-19: the largest pool the engine can produce (2 x MAX_MARKS distinct entries) is accepted by decodePool. */
    @Test
    fun i1_19_fullPoolIsAccepted() {
        val u = OcrLimits.MAX_UNITS
        val m1 = (0 until OcrLimits.MAX_MARKS).map { OcrMark(it * 3, it * 3 + 2, OcrMarkKind.DOUBTFUL, null, evidence(3, 100_000 + it)) }
        val m2 = (0 until OcrLimits.MAX_MARKS).map { OcrMark(it * 3, it * 3 + 2, OcrMarkKind.DOUBTFUL, null, evidence(3, 200_000 + it)) }
        val d = EngineWire.decodeOcr(EngineWire.fitOcr(PdfOcrText.Ok(u, u, false, m1, m2), Int.MAX_VALUE)) as PdfOcrText.Ok
        assertEquals(m1.map { it.ctc }, d.marks.map { it.ctc })
        assertEquals(m2.map { it.ctc }, d.fullMarks.map { it.ctc })
    }

    /** I1-19, the cap is load-bearing: one entry more than 2 x MAX_MARKS (only by bypassing cleanMarked) loses the whole pool. */
    @Test
    fun i1_19_oneMoreEntryLosesThePool() {
        val u = OcrLimits.MAX_UNITS
        val m1 = (0..OcrLimits.MAX_MARKS).map { OcrMark(it * 3, it * 3 + 2, OcrMarkKind.DOUBTFUL, null, evidence(3, 300_000 + it)) }
        val m2 = (0 until OcrLimits.MAX_MARKS).map { OcrMark(it * 3, it * 3 + 2, OcrMarkKind.DOUBTFUL, null, evidence(3, 400_000 + it)) }
        val d = EngineWire.decodeOcr(EngineWire.fitOcr(PdfOcrText.Ok(u, u, false, m1, m2), Int.MAX_VALUE)) as PdfOcrText.Ok
        assertTrue(d.marks.all { it.ctc == null } && d.fullMarks.all { it.ctc == null })
    }

    /** I1-19: cleanMarked (the engine's only path to PdfOcrText.Ok marks) keeps at most MAX_MARKS. */
    @Test
    fun i1_19_cleanMarkedCaps() {
        val raw = "ab ".repeat(5000)
        val ms = (0 until 5000).map { OcrMark(it * 3, it * 3 + 2, OcrMarkKind.DOUBTFUL, null, null) }
        assertEquals(OcrLimits.MAX_MARKS, OcrLimits.cleanMarked(raw, ms).third.size)
    }
}
