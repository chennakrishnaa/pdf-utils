package app.venkat.offkit.properties.engine

import app.venkat.offkit.engine.HostilePdf
import app.venkat.offkit.engine.HostilePdf.Companion.deflate
import app.venkat.offkit.engine.HostilePdf.Companion.latin1
import app.venkat.offkit.engine.HostilePdf.Companion.repeated
import app.venkat.offkit.engine.MuPdfEngine
import app.venkat.offkit.engine.ObjStmAsciiTest
import app.venkat.offkit.engine.ObjStmScan
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfInputException
import app.venkat.offkit.properties.engine.Prop.bytes
import app.venkat.offkit.properties.engine.Prop.chance
import app.venkat.offkit.properties.engine.Prop.pick
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.SplittableRandom

/**
 * Properties of the raw-file object-stream pre-scan ([ObjStmScan]): SR3-1, K7-2, M2-2, Q1, W1, W4, W5.
 * The differential oracle is MuPDF itself: whatever MuPDF decodes from an object stream, the scan
 * must measure at least that much, for every spelling of the header, dictionary, filter and start.
 */
class ObjStmScanPropertyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    init { MuPdfEngine() }

    /** One object-stream file: every knob the fixed bugs turned on. */
    data class Case(
        val kw: String, // spelling of `obj` in object 5's header (W5)
        val xref: String, // classic | stream | repair
        val noise: ByteArray, // data of an image stream before object 5 (Q1)
        val parts: List<String>, // dictionary entries of object 5 except /Length, in order (K7-2, M2-2)
        val enc: String, // fl | a85fl | ahxfl | a85 | ahx | raw (W1)
        val start: String, // bytes after the `stream` keyword (W4)
        val units: Int, // payload size in "1 0 R " units
        val zeros: Int = 0, // NUL bytes (PDF white space) after the payload: `z` groups in ASCII85 (W1)
    ) {
        override fun toString() =
            "Case(kw=$kw, xref=$xref, enc=$enc, start=${start.esc()}, units=$units, zeros=$zeros, parts=${parts.map { it.esc() }}, noise=${Prop.hexDump(noise, 120)})"
    }

    private fun gen(r: SplittableRandom, maxUnits: Int = 40_000): Case {
        val enc = r.pick("fl", "fl", "a85fl", "ahxfl", "a85", "ahx", "raw")
        val filterVal = when (enc) {
            "fl" -> r.pick("/FlateDecode", "/Fl", "[/FlateDecode]", "[/Fl]", "[ /Fl ]", "/Fl#61teDecode", "/Fl#00", "[/Fl#00ateDecode]")
            "a85fl" -> r.pick("[/A85/Fl]", "[/ASCII85Decode/FlateDecode]", "[/A85 /FlateDecode]")
            "ahxfl" -> r.pick("[/AHx/Fl]", "[/ASCIIHexDecode/FlateDecode]")
            "a85" -> r.pick("/A85", "[/ASCII85Decode]")
            "ahx" -> r.pick("/AHx", "[/ASCIIHexDecode]")
            else -> null
        }
        val parts = ArrayList<String>()
        parts += r.pick("/N 1", "/#4E 1", "/N  1")
        parts += "/First 4"
        if (r.chance(0.7)) parts += r.pick("/Type/ObjStm", "/Ty#70e/Obj#53tm", "/Type /ObjStm")
        if (filterVal != null) parts += r.pick("/Filter", "/F", "/Fi#6cter", "/#46", "/F#00") + filterVal
        repeat(r.nextInt(4)) {
            parts += r.pick(
                "/X<</Filter[]>>", "/X<</F[]>>", "/X[<</Filter[]>>]", "/X[/Filter]", "/X(<<)",
                "/Y(endobj stream \\) >>)", "%c >> endobj\n", "/Z<</Y>>", "/D<</DecodeParms<</Predictor 1>>>>",
                "/W[1 2 3]", "/S<414243>",
            )
        }
        for (i in parts.indices.reversed()) { val j = r.nextInt(i + 1); val t = parts[i]; parts[i] = parts[j]; parts[j] = t }
        val noise = ByteArray(r.nextInt(600)).also { r.nextBytes(it) }.toMutableList()
        repeat(r.nextInt(6)) {
            val tok = r.pick("(", "<", "[", "<<", "%", "/Filter", ">>", "\\", "stream", "endobj", "5 0 obj")
            noise.addAll(minOf(noise.size, r.nextInt(noise.size + 1)), tok.latin1().toList())
        }
        val kw = "obj".map { c -> if (r.chance(0.3)) "#%02${r.pick("x", "X")}".format(c.code) else c.toString() }.joinToString("")
        return Case(
            kw = kw,
            xref = r.pick("classic", "stream", "repair"),
            noise = noise.toByteArray(),
            parts = parts,
            enc = enc,
            start = r.pick("stream\n", "stream\r\n", "stream\r", "stream \n", "stream  \r\n", "stream(", "stream%", "stream>", "stream\t\n", "stream <", "s#74ream\n"),
            units = 1 + r.nextInt(maxUnits),
            // W1: 8 or more NULs always hold an aligned 4-byte zero group, which ASCII85 writes as `z`.
            zeros = if (r.chance(0.5)) 8 + r.nextInt(120) else 0,
        )
    }

    private fun encode(enc: String, b: ByteArray): ByteArray = when (enc) {
        "fl" -> deflate(b)
        "a85fl" -> ObjStmAsciiTest.a85(deflate(b))
        "ahxfl" -> ObjStmAsciiTest.ahx(deflate(b))
        "a85" -> ObjStmAsciiTest.a85(b)
        "ahx" -> ObjStmAsciiTest.ahx(b)
        else -> b
    }

    private fun build(c: Case): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n".latin1())
        val offs = IntArray(9)
        fun obj(n: Int, body: ByteArray, k: String = "obj") {
            offs[n] = out.size()
            out.write("$n 0 $k\n".latin1()); out.write(body); out.write("\nendobj\n".latin1())
        }
        obj(1, "<</Type/Catalog/Pages 2 0 R>>".latin1())
        obj(2, "<</Type/Pages/Kids[3 0 R]/Count 1>>".latin1())
        obj(3, "<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]/Contents 4 0 R>>".latin1())
        obj(4, "<</Length 5>>stream\nBT ET\nendstream".latin1())
        obj(8, "<</Type/XObject/Subtype/Image/Width 4/Height 4/ColorSpace/DeviceGray/BitsPerComponent 8/Filter/DCTDecode/Length ${c.noise.size}>>stream\n".latin1() + c.noise + "\nendstream".latin1())
        val data = encode(c.enc, "6 0\n".latin1() + repeated("1 0 R ", c.units) + ByteArray(c.zeros))
        obj(5, ("<<" + c.parts.joinToString("") + "/Length ${data.size}>>" + c.start).latin1() + data + "\nendstream".latin1(), c.kw)
        val nums = listOf(1, 2, 3, 4, 5, 8)
        when (c.xref) {
            "classic" -> {
                val at = out.size()
                val sb = StringBuilder("xref\n0 9\n0000000000 65535 f\r\n")
                for (n in 1..8) sb.append(if (n in nums) "%010d 00000 n\r\n".format(offs[n]) else "0000000000 00000 f\r\n")
                sb.append("trailer\n<</Size 9/Root 1 0 R>>\nstartxref\n$at\n%%EOF\n")
                out.write(sb.toString().latin1())
            }
            "stream" -> {
                val at = out.size()
                val rows = java.nio.ByteBuffer.allocate(10 * 7)
                for (n in 0 until 10) when {
                    n == 9 -> rows.put(1).putInt(at).putShort(0)
                    n in nums -> rows.put(1).putInt(offs[n]).putShort(0)
                    else -> rows.put(0).putInt(0).putShort(if (n == 0) -1 else 0)
                }
                val x = deflate(rows.array())
                out.write("9 0 obj\n<</Type/XRef/Size 10/W[1 4 2]/Root 1 0 R/Filter/FlateDecode/Length ${x.size}>>stream\n".latin1())
                out.write(x)
                out.write("\nendstream\nendobj\nstartxref\n$at\n%%EOF\n".latin1())
            }
            else -> out.write("trailer\n<</Size 9/Root 1 0 R>>\n%%EOF\n".latin1())
        }
        return out.toByteArray()
    }

    private fun write(b: ByteArray) = File(tmp.root, "p.pdf").apply { writeBytes(b) }

    private fun mupdfDecoded(f: File): Int {
        val doc = runCatching { Document.openDocument(f.path) as PDFDocument }.getOrNull() ?: return 0
        try {
            val o = doc.newIndirect(5, 0)
            try { return runCatching { o.readStream().size }.getOrDefault(0) } finally { o.destroy() }
        } finally {
            doc.destroy()
        }
    }

    private fun scanRefuses(f: File, maxStream: Long, maxTotal: Long = Long.MAX_VALUE / 4): Boolean {
        val e = runCatching { ObjStmScan.check(f, maxStream, maxTotal) }.exceptionOrNull() ?: return false
        if (e is PdfInputException && e.error == PdfError.OutOfMemory) return true
        throw AssertionError("scan threw something other than a size refusal", e)
    }

    private fun shrinkCase(c: Case): Sequence<Case> = sequence {
        if (c.units > 1) yield(c.copy(units = c.units / 2))
        if (c.zeros > 8) yield(c.copy(zeros = 8))
        for (n in Prop.shrinkBytes(c.noise)) yield(c.copy(noise = n))
        for (p in Prop.shrinkList(c.parts)) if (p.any { it.startsWith("/N") || it.startsWith("/#4E") }) yield(c.copy(parts = p))
        if (c.kw != "obj") yield(c.copy(kw = "obj"))
        if (c.start != "stream\n") yield(c.copy(start = "stream\n"))
        if (c.xref != "classic") yield(c.copy(xref = "classic"))
    }

    /**
     * Never under-measures (SR3-1, K7-2, M2-2, Q1, W1, W4, W5): for any generated file, a limit one
     * byte under what MuPDF decodes from object 5 makes the scan refuse the file.
     */
    @Test
    fun scanNeverMeasuresLessThanMuPdfDecodes() {
        // NC-1 (ignored test below) is excluded: unfiltered object streams in repaired files.
        fun ok(c: Case) = !(c.xref == "repair" && c.parts.none { p -> listOf("/Filter", "/F/", "/F[", "/Fi#", "/#46").any { p.startsWith(it) } })
        Prop.forAll("scan refuses below MuPDF's decoded size", 400, { r -> gen(r).let { if (ok(it)) it else it.copy(xref = "classic") } }, { c -> shrinkCase(c).filter(::ok) }) { c ->
            val f = write(build(c))
            val n = mupdfDecoded(f)
            if (n > 0) assertTrue("MuPDF decoded $n bytes but a limit of ${n - 1} passed", scanRefuses(f, n - 1L))
        }
    }

    /**
     * No false refusal: where MuPDF's data start is the first data byte, a limit of what MuPDF
     * decodes (plus a few bytes for ASCII trailers) passes, whatever image data precedes it (Q1).
     */
    @Test
    fun scanAcceptsWhatMuPdfDecodesWithinTheLimit() {
        val exact = setOf("stream\n", "stream\r\n", "stream \n", "stream  \r\n", "stream(", "stream%", "stream>", "stream <", "s#74ream\n")
        // M2-2 refuses by design a candidate with a nested /Filter or /F that MuPDF might read differently.
        // An unknown filter name (such as `Fl#00ate`, which MuPDF keeps literally: Z1-3) is refused by design.
        fun trusted(p: String) = !(p.startsWith("/X") && "/F" in p) && "#00" !in p
        fun ok(c: Case) = c.start in exact && c.parts.all(::trusted)
        Prop.forAll("scan accepts at MuPDF's decoded size", 400, { r ->
            gen(r).let { it.copy(start = if (it.start in exact) it.start else "stream\n", parts = it.parts.filter(::trusted)) }
        }, { c -> shrinkCase(c).filter(::ok) }) { c ->
            val f = write(build(c))
            val n = mupdfDecoded(f)
            if (n > 0) assertTrue("MuPDF decoded $n bytes but the scan refused at ${n + 8}", !scanRefuses(f, n + 8L))
        }
    }

    /**
     * Q1 metamorphic: inserting an image stream with arbitrary binary data (spiked with syntax
     * bytes) before an object stream never changes the scan's verdict on it.
     */
    @Test
    fun binaryStreamDataNeverChangesTheVerdict() {
        val big = repeated("1 0 R ", 50_000) // 300 KB decoded
        val small = repeated("null ", 1000)
        fun pdf(noise: ByteArray?, payload: ByteArray): ByteArray {
            val p = HostilePdf()
            p.stream(4, "", "BT ET".latin1())
            if (noise != null) p.stream(5, "/Type/XObject/Subtype/Image/Width 4/Height 4/ColorSpace/DeviceGray/BitsPerComponent 8/Filter/DCTDecode", noise, flate = false)
            p.objStm(7, listOf(1 to "<</Type/Catalog/Pages 2 0 R>>".latin1(), 2 to "<</Type/Pages/Kids[3 0 R]/Count 1>>".latin1(),
                3 to "<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]/Contents 4 0 R>>".latin1(), 9 to payload))
            return p.bytes()
        }
        val verdicts = listOf(big, small).associateWith { scanRefuses(write(pdf(null, it)), 200_000, 1_000_000) }
        assertTrue("baseline", verdicts.getValue(big) && !verdicts.getValue(small))
        Prop.forAll("noise before an object stream is inert", 600, { r ->
            val b = r.bytes(r.nextInt(2000)).toMutableList()
            repeat(1 + r.nextInt(8)) {
                b.addAll(r.nextInt(b.size + 1), r.pick("(", "<", "[", "<<", "%", "/Filter[", ">>", "(\\", "{", "<</N 1/Filter/Fl").latin1().toList())
            }
            b.toByteArray()
        }, Prop::shrinkBytes, { Prop.hexDump(it) }) { noise ->
            for (payload in listOf(big, small)) {
                val got = scanRefuses(write(pdf(noise, payload)), 200_000, 1_000_000)
                if (got != verdicts.getValue(payload)) fail("verdict ${if (got) "refused" else "accepted"} differs from the noise-free file for the ${if (payload === big) "bomb" else "benign"} payload")
            }
        }
    }

    /** Never crashes: on arbitrary corruptions of a generated file the scan returns or refuses for size. */
    @Test
    fun scanNeverCrashesOnCorruptedFiles() {
        Prop.forAll("scan never crashes", 600, { r ->
            val b = build(gen(r, 2000)).toMutableList()
            repeat(1 + r.nextInt(10)) {
                when (r.nextInt(4)) {
                    0 -> if (b.isNotEmpty()) b[r.nextInt(b.size)] = r.nextInt(256).toByte()
                    1 -> b.addAll(r.nextInt(b.size + 1), r.pick("obj", "#", "stream", "<<", "(", "/F", "%", "\r").latin1().toList())
                    2 -> if (b.size > 10) { val at = r.nextInt(b.size - 5); repeat(r.nextInt(5)) { b.removeAt(at) } }
                    else -> if (b.size > 2) b.subList(r.nextInt(b.size), b.size).clear()
                }
            }
            b.toByteArray()
        }, Prop::shrinkBytes, { Prop.hexDump(it) }) { bytes ->
            scanRefuses(write(bytes), 1L shl 20) // throws AssertionError on anything but a size refusal
        }
    }

    /**
     * Z1-3, W5: the scan's name lexer reads every name as MuPDF does. Names are built from plain
     * characters and `#` escapes: `#00`, `#000`, `#0` or `#` before a non-hex character or the
     * name's end, `#6F`/`#6f`, and `#xx` of any printable ASCII byte.
     */
    @Test
    fun nameLexingMatchesMuPdf() {
        fun seg(r: SplittableRandom): String = when (r.nextInt(9)) {
            0, 1 -> "#00"
            2 -> "#000"
            3 -> "#0" + r.pick("g", "z", "#", "")
            4 -> "#" + r.pick("g", "#", "", "x")
            5 -> r.pick("#6F", "#6f")
            6 -> "#%02${r.pick("x", "X")}".format(0x21 + r.nextInt(0x7e - 0x21 + 1))
            // Plain characters are never a hex digit above 7: after a bare `#` they could form a
            // byte over 0x7F, which MuPDF's Java binding returns through UTF-8, not as the byte.
            else -> r.pick("g", "l", "0", "7", "N", "z", "q")
        }
        Prop.forAll("scan lexes names as MuPDF", 200, { r ->
            List(1 + r.nextInt(6)) { r.pick("A", "F", "Fl", "K") + List(1 + r.nextInt(6)) { seg(r) }.joinToString("") }
        }, { Prop.shrinkList(it).filter { l -> l.isNotEmpty() } }) { names ->
            val body = names.withIndex().joinToString("") { (i, n) -> "/K$i /$n " }
            val text = "%PDF-1.7\n1 0 obj\n<</Type/Catalog/Pages 2 0 R>>\nendobj\n2 0 obj\n<</Type/Pages/Kids[]/Count 0>>\nendobj\n" +
                "6 0 obj\n<<$body>>\nendobj\ntrailer\n<</Size 7/Root 1 0 R>>\n%%EOF\n"
            val f = write(text.latin1())
            val doc = Document.openDocument(f.path) as PDFDocument
            try {
                val o = doc.newIndirect(6, 0)
                try {
                    names.forEachIndexed { i, n ->
                        val at = text.indexOf("/K$i /$n ") + "/K$i /".length
                        val mupdf = o.get("K$i").asName()
                        org.junit.Assert.assertEquals("name /$n", mupdf, ObjStmScan.lexToken(f, at.toLong()))
                    }
                } finally { o.destroy() }
            } finally { doc.destroy() }
        }
    }

    /**
     * New counterexample NC-1 (docs/bugs/engine-parsing.md): an UNFILTERED object stream that is the
     * last object of a file without an xref: MuPDF's repaired entry reads it to the end of the file
     * (past `/Length` and `endstream`, 67 bytes here); the scan measures `/Length` (12).
     */
    @Ignore("counterexample: NC-1")
    @Test
    fun nc1_unfilteredLastObjectStreamInARepairedFile() {
        val f = write(build(Case("obj", "repair", byteArrayOf(0xa4.toByte()), listOf("/N 1"), "raw", "stream \n", 1)))
        val n = mupdfDecoded(f)
        assertTrue("MuPDF decoded $n bytes but a limit of ${n - 1} passed", scanRefuses(f, n - 1L))
    }
}

private fun String.esc() = replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t")
