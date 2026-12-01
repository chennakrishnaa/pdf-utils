package app.venkat.offkit.properties.engine

import app.venkat.offkit.engine.ImageLimits
import app.venkat.offkit.engine.ImageLimits.Verdict
import app.venkat.offkit.engine.ImagePages
import app.venkat.offkit.engine.ScanMemo
import app.venkat.offkit.engine.ops.ImageFilters
import app.venkat.offkit.engine.ops.RenderImageGate
import app.venkat.offkit.properties.engine.Prop.bytes
import app.venkat.offkit.properties.engine.Prop.chance
import app.venkat.offkit.properties.engine.Prop.pick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

/** Properties of the pure gate functions: RF-1, RF-3, SF1/SF3/SR-2, SR-1, SR-5, RDR-4. */
class GateFunctionsPropertyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val white = listOf(0x00, 0x09, 0x0A, 0x0C, 0x0D, 0x20)
    private val delims = "()<>[]{}/%".map { it.code }

    /** Independent reference of MuPDF's `lex_name` over content bytes: every name token, decoded. */
    private fun mupdfNames(d: ByteArray): Set<String> {
        val out = HashSet<String>()
        var i = 0
        fun hex(k: Int) = if (k < d.size) Character.digit((d[k].toInt() and 0xFF).toChar(), 16) else -1
        while (i < d.size) {
            if (d[i] != '/'.code.toByte()) { i++; continue }
            i++
            val sb = StringBuilder()
            while (i < d.size) {
                val c = d[i].toInt() and 0xFF
                if (c in white || c in delims) break
                if (c == '#'.code && hex(i + 1) >= 0 && hex(i + 2) >= 0 && !(hex(i + 1) == 0 && hex(i + 2) == 0)) {
                    sb.append(((hex(i + 1) shl 4) or hex(i + 2)).toChar()); i += 3
                } else { sb.append(c.toChar()); i++ }
            }
            out += sb.toString()
        }
        return out
    }

    /**
     * RF-1: narrowing never misses a name MuPDF resolves. For any set of plain keys and any content
     * (random bytes plus keys spelled with random `#xx` escapes), every key that MuPDF's lexer
     * produces from the content is matched, and [RenderImageGate.plainKey] rejects every key
     * MuPDF could spell differently (control, non-ASCII, `#`, over 127 chars).
     */
    @Test
    fun nameNarrowingMatchesEveryNameMuPdfLexes() {
        data class In(val keys: Set<String>, val data: ByteArray, val odd: String) {
            override fun toString() = "In(keys=$keys, odd=${odd.take(40).map { it.code }}, data=${Prop.hexDump(data)})"
        }
        Prop.forAll("forEachName finds every lexed key", 800, { r ->
            val keys = List(1 + r.nextInt(6)) { String(CharArray(1 + if (r.chance(0.1)) r.nextInt(127) else r.nextInt(6)) { ('!'.code + r.nextInt(94)).toChar() }).replace('#', 'H') }.toSet()
            val out = ByteArrayOutputStream()
            repeat(1 + r.nextInt(8)) {
                if (r.chance(0.5)) out.write(r.bytes(r.nextInt(20)))
                val k = r.pick(keys.toList())
                out.write('/'.code)
                for (ch in k) {
                    val c = ch.code
                    if (c in delims || r.chance(0.3)) out.write("#%02${r.pick("x", "X")}".format(c).toByteArray()) else out.write(c)
                }
                out.write(r.pick(white + delims))
            }
            val odd = when (r.nextInt(4)) {
                0 -> "A" + (r.nextInt(0x20)).toChar()
                1 -> "Im" + (0x80 + r.nextInt(0x700)).toChar()
                2 -> "B#00"
                else -> "L".repeat(128 + r.nextInt(5000))
            }
            In(keys, out.toByteArray(), odd)
        }, { x -> Prop.shrinkBytes(x.data).map { x.copy(data = it) } }) { x ->
            assertTrue("keys are plain", x.keys.all(RenderImageGate::plainKey))
            assertFalse("odd key accepted as plain", RenderImageGate.plainKey(x.odd))
            val got = HashSet<String>()
            RenderImageGate.forEachName(x.data) { name -> if (name in x.keys) got.add(name); true }
            val want = mupdfNames(x.data).filter { it in x.keys }.toSet()
            assertTrue("missed ${want - got}", got.containsAll(want))
        }
    }

    private fun siz(w: Long, h: Long, c: Int): ByteArray = ByteBuffer.allocate(4 + 38 + 3 * c)
        .put(byteArrayOf(0xFF.toByte(), 0x4F, 0xFF.toByte(), 0x51)).putShort((38 + 3 * c).toShort()).putShort(0)
        .putInt(w.toInt()).putInt(h.toInt()).putInt(0).putInt(0).putInt(w.toInt()).putInt(h.toInt()).putInt(0).putInt(0)
        .putShort(c.toShort()).put(ByteArray(3 * c) { 7 }).array()

    /**
     * RF-3: the JPX size is read where openjpeg reads it. For any JP2 file whose earlier boxes
     * (and the bytes after the codestream's SIZ) hold decoy SIZ markers, the size is that of the
     * first `jp2c` box; a bare codestream is read at offset 0 only.
     */
    @Test
    fun jpxSizeIsTheFirstCodestreamsSiz() {
        data class Jp2(val boxes: List<Pair<String, ByteArray>>, val xl: Boolean, val lastOpen: Boolean, val w: Long, val h: Long, val c: Int)
        Prop.forAll("jpxSize reads the first jp2c box", 800, { r ->
            val decoy = siz(65000, 65000, 3)
            val pre = List(r.nextInt(5)) {
                r.pick("jP  ", "ftyp", "jp2h", "xml ", "uuid", "jp2i") to (r.bytes(r.nextInt(40)) + (if (r.chance(0.5)) decoy else ByteArray(0)))
            }
            val (w, h, c) = Triple(1L + r.nextInt(5000), 1L + r.nextInt(5000), r.pick(listOf(1, 3, 4)))
            val code = siz(w, h, c) + decoy + r.bytes(r.nextInt(30))
            Jp2(pre + ("jp2c" to code) + List(r.nextInt(2)) { "jp2c" to decoy }, r.chance(0.3), r.chance(0.3), w, h, c)
        }, { j -> Prop.shrinkList(j.boxes).filter { b -> b.any { it.first == "jp2c" } }.map { j.copy(boxes = it) } }, { j -> "Jp2(${j.boxes.map { it.first + ":" + it.second.size }}, xl=${j.xl}, open=${j.lastOpen}, ${j.w}x${j.h}x${j.c})" }) { j ->
            val out = ByteArrayOutputStream()
            j.boxes.forEachIndexed { i, (type, body) ->
                val open = j.lastOpen && i == j.boxes.lastIndex
                if (j.xl) out.write(ByteBuffer.allocate(16).putInt(1).put(type.toByteArray()).putLong(16L + body.size).array())
                else out.write(ByteBuffer.allocate(8).putInt(if (open) 0 else 8 + body.size).put(type.toByteArray()).array())
                out.write(body)
            }
            assertEquals(Triple(j.w, j.h, j.c.toLong()), RenderImageGate.jpxSize(out.toByteArray()))
            // A bare codestream with anything in front of its SOC is not read at the later SIZ.
            val shifted = byteArrayOf(0x00) + siz(65000, 65000, 3)
            assertTrue(RenderImageGate.jpxSize(shifted)?.first != 65000L)
        }
    }

    /**
     * Reference walk of the JP2 top-level boxes in unbounded (BigInteger) arithmetic, forward only:
     * the SIZ of the first `jp2c` box, or null. A box running past the end leaves no next box.
     */
    private fun jpxOracle(raw: ByteArray): Triple<Long, Long, Long>? {
        fun u(o: Int, n: Int) = (0 until n).fold(java.math.BigInteger.ZERO) { a, k -> a.shiftLeft(8).add(java.math.BigInteger.valueOf((raw[o + k].toLong() and 0xFF))) }
        if (raw.size >= 2 && raw[0] == 0xFF.toByte() && raw[1] == 0x4F.toByte()) return sizOracle(raw, 0)
        val size = java.math.BigInteger.valueOf(raw.size.toLong())
        var off = java.math.BigInteger.ZERO
        var boxes = 0
        while (off.add(java.math.BigInteger.valueOf(8)) <= size && boxes++ < 1000) {
            val o = off.toInt()
            val lbox = u(o, 4).toLong()
            val header: Long
            val length = when (lbox) {
                // XLBox >= 2^63 (negative as a signed Long) is malformed, as in the gate.
                1L -> { if (o + 16 > raw.size) return null; header = 16; u(o + 8, 8).takeIf { it.bitLength() < 64 } ?: return null }
                0L -> { header = 8; size.subtract(off) }
                else -> { header = 8; java.math.BigInteger.valueOf(lbox) }
            }
            if (length < java.math.BigInteger.valueOf(header)) return null
            if (String(raw, o + 4, 4, Charsets.ISO_8859_1) == "jp2c") return sizOracle(raw, o + header.toInt())
            off = off.add(length)
        }
        return null
    }

    private fun sizOracle(raw: ByteArray, p: Int): Triple<Long, Long, Long>? {
        if (p + 42 > raw.size) return null
        val b = ByteBuffer.wrap(raw, p, 42)
        if (b.getInt() != 0xFF4FFF51.toInt()) return null
        b.getInt() // Lsiz, Rsiz
        val x = b.getInt().toLong() and 0xFFFFFFFFL; val y = b.getInt().toLong() and 0xFFFFFFFFL
        val xo = b.getInt().toLong() and 0xFFFFFFFFL; val yo = b.getInt().toLong() and 0xFFFFFFFFL
        b.position(p + 40)
        return Triple(x - xo, y - yo, b.getShort().toLong() and 0xFFFF)
    }

    /**
     * I1-10: jpxSize never throws and agrees with the unbounded-arithmetic reference walk, on box
     * headers built to break the offset arithmetic (LBox 0/1/small/near Int.MAX/0xFFFFFFFF, XLBox
     * 0/1/15/16/near Int.MAX/near Long.MAX/negative as signed/random, truncated buffers, a hidden
     * `jp2c` in an earlier box's payload). When the adversarial box comes after a well-formed
     * `jp2c` box, the result is the generated size.
     */
    @Test
    fun jpxSizeNeverThrowsOnAdversarialBoxLengths() {
        data class Case(val raw: ByteArray, val want: Triple<Long, Long, Long>?) {
            override fun toString() = "Case(want=$want, raw=${Prop.hexDump(raw)})"
        }
        Prop.forAll("jpxSize survives hostile box lengths", 3000, { r ->
            val (w, h, c) = Triple(1L + r.nextInt(5000), 1L + r.nextInt(5000), r.pick(listOf(1, 3, 4)))
            val good = ByteBuffer.allocate(8).putInt(8 + 42 + 3 * c).put("jp2c".toByteArray()).array() + siz(w, h, c)
            fun hostile(): ByteArray {
                val type = r.pick("jP  ", "ftyp", "jp2h", "free", "jp2c")
                val near = listOf(0L, 1L, 7L, 8L, 9L, 15L, 16L, 17L, 50L)
                return if (r.chance(0.5)) {
                    val l = r.pick(listOf(0L, 2L, 7L, 8L, 9L, 50L, Int.MAX_VALUE - 8L, Int.MAX_VALUE.toLong(), 0x80000000L, 0xFFFFFFFFL, r.nextLong(1L shl 32)))
                    ByteBuffer.allocate(8).putInt(l.toInt()).put(type.toByteArray()).array()
                } else {
                    val l = when (r.nextInt(6)) {
                        0 -> r.pick(near)
                        1 -> Int.MAX_VALUE.toLong() + r.nextInt(64) - 32
                        2 -> Long.MAX_VALUE - r.nextInt(128)
                        3 -> Long.MIN_VALUE + r.nextInt(128) // negative as signed
                        4 -> (Long.MIN_VALUE + r.nextInt(128)) and Long.MAX_VALUE // I1-10b shape
                        else -> r.nextLong()
                    }
                    ByteBuffer.allocate(16).putInt(1).put(type.toByteArray()).putLong(l).array()
                }
            }
            val out = ByteArrayOutputStream()
            val goodFirst = r.chance(0.3)
            if (goodFirst) out.write(good)
            if (r.chance(0.3)) { // a jp2c hidden in a box's payload
                out.write(ByteBuffer.allocate(8).putInt(8 + good.size).put("free".toByteArray()).array()); out.write(good)
            }
            repeat(1 + r.nextInt(3)) { out.write(hostile()); if (r.chance(0.5)) out.write(r.bytes(r.nextInt(80))) }
            if (r.chance(0.3)) out.write(good)
            var raw = out.toByteArray()
            if (!goodFirst && r.chance(0.3)) raw = raw.copyOf(r.nextInt(raw.size + 1)) // truncated
            Case(raw, if (goodFirst) Triple(w, h, c.toLong()) else null)
        }, { x -> Prop.shrinkBytes(x.raw).map { Case(it, null) } }) { x ->
            val got = RenderImageGate.jpxSize(x.raw) // must not throw
            assertEquals(jpxOracle(x.raw), got)
            if (x.want != null) assertEquals(x.want, got)
        }
    }

    /**
     * SF1, SF3, SR-2: the image-size verdicts equal an independent oracle and are monotone (a
     * smaller image, fewer components or no tRNS never turns OK into TOO_LARGE).
     */
    @Test
    fun imageLimitVerdictsMatchTheOracleAndAreMonotone() {
        fun edge(r: java.util.SplittableRandom) = when (r.nextInt(4)) { 0 -> r.nextInt(70_000).toLong(); 1 -> 65_495L + r.nextInt(10); 2 -> r.nextLong(1L shl 32); else -> r.nextInt(20_000).toLong() }
        data class P(val w: Long, val h: Long, val depth: Int, val type: Int, val trns: Boolean, val marker: Int, val comps: Int, val scan: Int)
        Prop.forAll("image limits", 3000, { r ->
            P(edge(r), edge(r), r.pick(listOf(1, 2, 4, 8, 16, 3)), r.pick(listOf(0, 2, 3, 4, 6, 5)), r.chance(0.5),
                r.pick(listOf(0xC0, 0xC1, 0xC2, 0xC3)), r.pick(listOf(1, 2, 3, 4)), r.pick(listOf(-1, 1, 3, 4)))
        }) { p ->
            val chans = when (p.type) {
                0 -> if (p.depth in listOf(1, 2, 4, 8, 16)) 1 + (if (p.trns) 1 else 0) else null
                2 -> if (p.depth == 8 || p.depth == 16) 3 + (if (p.trns) 1 else 0) else null
                3 -> if (p.depth in listOf(1, 2, 4, 8)) 3 + (if (p.trns) 1 else 0) else null
                4 -> if (p.depth == 8 || p.depth == 16) 2 else null
                6 -> if (p.depth == 8 || p.depth == 16) 4 else null
                else -> null
            }
            val bpp = chans?.times(if (p.depth == 16) 2 else 1)
            val png = when {
                p.w > Int.MAX_VALUE || p.h > Int.MAX_VALUE || p.w <= 0 || p.h <= 0 -> Verdict.UNSUPPORTED
                p.w > 65_500 || p.h > 65_500 || p.w * p.h > 20_000_000 -> Verdict.TOO_LARGE
                bpp == null -> Verdict.UNSUPPORTED
                p.w * p.h * bpp > 60_000_000 -> Verdict.TOO_LARGE
                else -> Verdict.OK
            }
            assertEquals("png", png, ImageLimits.png(p.w, p.h, p.depth, p.type, p.trns))
            if (p.trns && ImageLimits.png(p.w, p.h, p.depth, p.type, true) == Verdict.OK) assertEquals(Verdict.OK, ImageLimits.png(p.w, p.h, p.depth, p.type, false))
            if (p.w > Int.MAX_VALUE || p.h > Int.MAX_VALUE) return@forAll
            val frame = ImagePages.JpegFrame(p.marker, p.w.toInt(), p.h.toInt(), p.comps)
            val streamed = (p.marker == 0xC0 || p.marker == 0xC1) && p.scan == p.comps
            val jpeg = when {
                p.comps !in listOf(1, 3, 4) || p.w <= 0 || p.h <= 0 -> Verdict.UNSUPPORTED
                p.w > 65_500 || p.h > 65_500 -> Verdict.TOO_LARGE
                streamed -> if (p.w * p.h > 250_000_000) Verdict.TOO_LARGE else Verdict.OK
                p.w * p.h > 50_000_000 || p.w * p.h * p.comps > 120_000_000 -> Verdict.TOO_LARGE
                else -> Verdict.OK
            }
            assertEquals("jpeg", jpeg, ImageLimits.jpeg(frame, 1, p.scan))
            assertEquals("two frames", Verdict.UNSUPPORTED, ImageLimits.jpeg(frame, 2, p.scan))
            if (jpeg == Verdict.OK && p.w > 1) assertEquals("monotone", Verdict.OK, ImageLimits.jpeg(ImagePages.JpegFrame(p.marker, p.w.toInt() - 1, p.h.toInt(), p.comps), 1, p.scan))
        }
    }

    /**
     * SR-1, SR-5: Compress's filter decision depends only on the canonical filter names (an
     * abbreviation never changes it), allows only exactly one Flate or one DCT, and an accepted
     * predictor always describes exactly the image row.
     */
    @Test
    fun compressFilterDecisionIsAbbreviationInvariantAndStrict() {
        val names = ImageFilters.CANONICAL.keys.toList() + listOf("Foo", "flatedecode", "")
        Prop.forAll("filter decision", 3000, { r -> List(r.nextInt(4)) { if (r.chance(0.1)) null else r.pick(names) } }, Prop::shrinkList) { l ->
            val d = ImageFilters.decide(true, l)
            val canon = l.map { it?.let { n -> ImageFilters.CANONICAL[n] } }
            assertEquals("abbreviation-invariant", d, ImageFilters.decide(true, canon))
            val want = when {
                l.isEmpty() -> ImageFilters.Chain.RAW
                l.size == 1 && canon[0] == "FlateDecode" -> ImageFilters.Chain.FLATE
                l.size == 1 && canon[0] == "DCTDecode" -> ImageFilters.Chain.DCT
                else -> ImageFilters.Chain.SKIP
            }
            assertEquals(want, d)
        }
        Prop.forAll("predictor params", 3000, { r ->
            fun v() = if (r.chance(0.2)) null else r.pick(listOf(0, 1, 2, 3, 8, 10, 15, 16, 4_194_000))
            listOf(v(), v(), v(), v(), 1 + r.nextInt(8), r.pick(listOf(1, 3, 4)))
        }) { p ->
            val ok = ImageFilters.flateParamsOk(p[0], p[1], p[2], p[3], p[4]!!, p[5]!!)
            val pred = p[0] ?: 1
            if (ok && pred > 1) assertTrue("row ${p}", (p[1] ?: 1).toLong() * (p[2] ?: 1) * (p[3] ?: 8) == p[4]!!.toLong() * p[5]!! * 8)
        }
    }

    /**
     * RDR-4: the remembered pre-scan verdict is keyed so that a change to any byte of the first
     * 64 KiB, or to the length, gives a different key; a password changes the auth tag.
     */
    @Test
    fun scanMemoKeyChangesWithTheFile() {
        val f = File(tmp.root, "m.pdf")
        Prop.forAll("memo key", 500, { r -> Triple(r.bytes(1 + r.nextInt(100_000)), r.nextInt(1 shl 16), r.nextInt(255) + 1) }, show = { "size=${it.first.size} at=${it.second} xor=${it.third}" }) { (b, at0, x) ->
            f.writeBytes(b)
            val k0 = ScanMemo.keyOf(f)!!
            val at = at0 % b.size
            val m = b.copyOf().also { it[at] = (it[at].toInt() xor x).toByte() }
            f.writeBytes(m)
            f.setLastModified(k0.modified)
            assertNotEquals("byte $at changed", k0, ScanMemo.keyOf(f))
            f.writeBytes(b + 0.toByte())
            f.setLastModified(k0.modified)
            assertNotEquals("length changed", k0, ScanMemo.keyOf(f))
            val pw = String(b.copyOf(minOf(8, b.size)), Charsets.ISO_8859_1)
            assertEquals(0L, ScanMemo.authTag(""))
            assertNotEquals(0L, ScanMemo.authTag(pw.ifEmpty { "x" }))
            assertNotEquals(ScanMemo.authTag(pw + "a"), ScanMemo.authTag(pw + "b"))
        }
    }
}
