package app.venkat.offkit.invariants.engine2

import app.venkat.offkit.engine.ObjStmScan
import app.venkat.offkit.engine.PdfInputException
import app.venkat.offkit.engine.ops.ColorSpaceGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater
import kotlin.random.Random

/**
 * docs/invariants/engine-core-2.md, ObjStmScan entries (I3-01..I3-04) and the inflate loops
 * (I3-15). Runs the real scanner and decoder.
 */
class ObjStmScanInvariantsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    // ------------------------------------------------------------------ I3-01, I3-02 (exhaustive)

    /**
     * The decoder's index-relevant state is (mode, count, ended): `word` only feeds the bytes
     * written, never an index or a branch on count. Every reachable (mode, count) is set up by a
     * prefix ('!' x count for A85, one hex digit for AHx), then every byte 0..255 is decoded with
     * an output buffer that has EXACTLY 4 bytes of room (the least the loop guard admits) at
     * several offsets. No write may fail, at most 4 bytes are produced, and the one input byte is
     * consumed (progress, I3-02). This is the inductive step for the loop at ObjStmScan.kt:347.
     */
    @Test
    fun i3_01_02_everyStateAndByteWritesAtMostFourAndConsumesOne() {
        var cases = 0
        var maxProduced = 0
        for (a85 in listOf(true, false)) {
            val counts = if (a85) 0..4 else 0..1
            for (count in counts) for (c in 0..255) for (off in intArrayOf(0, 1, 3, 61)) for (wordSeed in 0..1) {
                val dec = ObjStmScan.AsciiDecoder(a85)
                val prefix = ByteArray(count) { (if (a85) (if (wordSeed == 0) '!' else 'u') else 'F').code.toByte() }
                val big = ByteArray(64)
                assertEquals(count, dec.decode(prefix, 0, prefix.size, big, 0))
                assertEquals(0, dec.produced)
                val out = ByteArray(off + 4)
                val used = dec.decode(byteArrayOf(c.toByte()), 0, 1, out, off)
                assertEquals("progress a85=$a85 count=$count c=$c", 1, used)
                assertTrue(dec.produced in 0..4)
                maxProduced = maxOf(maxProduced, dec.produced)
                // With less than 4 bytes of room nothing is consumed (the guard), never an overflow.
                val tight = ByteArray(off + 3)
                val dec2 = ObjStmScan.AsciiDecoder(a85)
                dec2.decode(prefix, 0, prefix.size, big, 0)
                assertEquals(0, dec2.decode(byteArrayOf(c.toByte()), 0, 1, tight, off))
                cases++
            }
        }
        assertEquals(4, maxProduced) // the bound is tight ('z', or the 5th digit of a group)
        assertEquals((5 + 2) * 256 * 4 * 2, cases) // (a85 counts 0..4 + hex counts 0..1) x bytes x offsets x seeds
    }

    /** I3-01 end to end: long random inputs through one call each with random room never fail. */
    @Test
    fun i3_01_randomLongInputsNeverWritePastTheBuffer() {
        val r = Random(101)
        val alphabet = "!!uuz~~>> \n\t0123456789abcdefABCDEFzzzz~>".toByteArray()
        repeat(20_000) {
            val inp = ByteArray(r.nextInt(1, 300)) { if (r.nextInt(10) == 0) r.nextInt(256).toByte() else alphabet[r.nextInt(alphabet.size)] }
            val dec = ObjStmScan.AsciiDecoder(r.nextBoolean())
            var i = 0
            while (i < inp.size && !dec.ended) {
                val out = ByteArray(r.nextInt(4, 40))
                val off = r.nextInt(0, out.size - 3)
                val used = dec.decode(inp, i, inp.size, out, off)
                assertTrue(used >= 1)
                assertTrue(dec.produced <= out.size - off)
                i += used
            }
        }
    }

    // ------------------------------------------------------------------ I3-03, I3-04 (randomized)

    private fun file(b: ByteArray) = File(tmp.root, "s-${System.nanoTime()}.pdf").apply { writeBytes(b) }

    private sealed interface Verdict {
        data object Refused : Verdict
        data class Passed(val refs: List<ObjStmScan.Ref>, val rawTotal: Long) : Verdict
    }

    private fun scan(b: ByteArray): Verdict = try {
        val res = ObjStmScan.check(file(b))
        Verdict.Passed(res.flate, res.rawTotal)
    } catch (e: PdfInputException) {
        Verdict.Refused
    }

    private fun deflate(b: ByteArray): ByteArray {
        val d = Deflater()
        d.setInput(b); d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    /** Prefix tokens that leave a parse in every nesting / filter-reading state, with strings and comments closed. */
    private val prefixTokens = listOf(
        "<<", "<<", ">>", "[", "[", "]", "/Filter", "/Filter [", "/F", "/F [ /Fl", "/Filter /AHx",
        "/DecodeParms <<", "(str)", "(a(b)c)", "<0a1b>", "% comment\n", "1", "0", "R", "/Name",
        "/Fi#6cter", "{", "}", "true", " ", "\n",
    )

    private fun prefix(r: Random): String = buildString {
        repeat(r.nextInt(0, 6)) { k ->
            append("\n${k + 50} 0 obj ")
            repeat(r.nextInt(0, 12)) { append(prefixTokens[r.nextInt(prefixTokens.size)]).append(' ') }
        }
        append('\n')
    }

    private fun target(r: Random): ByteArray {
        val payload = ByteArray(r.nextInt(0, 3000)) { ('a' + r.nextInt(3)).code.toByte() }
        val (filter, data) = when (r.nextInt(7)) {
            0 -> "" to payload
            1 -> "/Filter/FlateDecode" to deflate(payload)
            2 -> "/Filter[/Fl]" to deflate(payload)
            3 -> "/Filter/AHx" to (payload.joinToString("") { "%02x".format(it) } + ">").toByteArray()
            4 -> "/Filter/LZWDecode" to payload
            5 -> "/DecodeParms<</F 1>>/Filter/Fl" to deflate(payload)
            else -> "/F/Fl" to deflate(payload)
        }
        val n = if (r.nextBoolean()) "/N 3" else "/Type/ObjStm/N 2"
        return "7 0 obj\n<<$n/First 4$filter/Length ${data.size}>>stream\n".toByteArray() + data + "\nendstream endobj\n".toByteArray()
    }

    /**
     * I3-04: whatever an earlier object's parse leaves behind (open dictionaries and arrays, a
     * `/Filter` or `/F` waiting for its value or inside its array), the verdict on the target
     * object is the verdict it gets alone. The prefix holds no `stream` keyword and only closed
     * strings / comments, so its own parses end at the next `obj` and record nothing.
     */
    @Test
    fun i3_04_anEarlierParseNeverChangesTheVerdictOnALaterObject() {
        val r = Random(404)
        repeat(1500) { case ->
            val t = target(r)
            val p = prefix(r).toByteArray(Charsets.ISO_8859_1)
            val alone = scan(t)
            val after = scan(p + t)
            assertEquals("case $case prefix=${String(p, Charsets.ISO_8859_1)}", alone, after)
        }
    }

    /** I3-03: random bytes and token soup: the scan always returns or refuses, never hangs or crashes. */
    @Test
    fun i3_03_scanTerminatesOnArbitraryFiles() {
        val r = Random(303)
        val words = listOf("obj", "o#62j", "endobj", "stream", "endstream", "<<", ">>", "(", ")", "\\", "%", "/N", "/Filter", "/Fl", "/A85", "[", "]", "#", "1 0 ", "\r\n", "~>", "z")
        val t0 = System.nanoTime()
        repeat(3000) {
            val b = if (r.nextBoolean()) r.nextBytes(r.nextInt(0, 4000)) else buildString {
                repeat(r.nextInt(0, 400)) { append(words[r.nextInt(words.size)]); if (r.nextBoolean()) append(' ') }
            }.toByteArray(Charsets.ISO_8859_1)
            scan(b)
        }
        assertTrue("3000 scans took too long", System.nanoTime() - t0 < 60_000_000_000L)
    }

    // ------------------------------------------------------------------ I3-15 (randomized, under A-ZLIB)

    private fun <T> within(ms: Long, block: () -> T): T {
        var result: Result<T>? = null
        val th = Thread { result = runCatching(block) }
        th.isDaemon = true
        th.start()
        th.join(ms)
        if (th.isAlive) fail("did not terminate within $ms ms")
        return result!!.getOrThrow()
    }

    @Test
    fun i3_15_boundedInflateLoopsTerminateOnAnyInput() {
        val r = Random(1515)
        repeat(1200) {
            val good = deflate(ByteArray(r.nextInt(0, 20_000)) { (r.nextInt(4)).toByte() })
            val b = when (r.nextInt(6)) {
                0 -> r.nextBytes(r.nextInt(0, 2000))
                1 -> good.copyOf(r.nextInt(0, good.size + 1)) // truncated
                2 -> good + r.nextBytes(r.nextInt(1, 200)) // trailing junk
                3 -> good.copyOf().also { if (it.isNotEmpty()) it[r.nextInt(it.size)] = r.nextInt(256).toByte() } // corrupted
                4 -> byteArrayOf(0x78, 0xBB.toByte()) + r.nextBytes(r.nextInt(0, 50)) // preset dictionary flag
                else -> ByteArray(0)
            }
            within(5_000) { ColorSpaceGate.decodedSizeWithin(b, r.nextInt(0, 100_000)) }
            val obj = "1 0 obj\n<</N 1/Filter/FlateDecode>>stream\n".toByteArray() + b
            within(5_000) { scan(obj) }
        }
    }
}
