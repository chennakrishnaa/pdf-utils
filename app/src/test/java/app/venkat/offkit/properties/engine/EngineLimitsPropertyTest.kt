package app.venkat.offkit.properties.engine

import app.venkat.offkit.engine.HostilePdf
import app.venkat.offkit.engine.HostilePdf.Companion.deflate
import app.venkat.offkit.engine.HostilePdf.Companion.latin1
import app.venkat.offkit.engine.ImagePages
import app.venkat.offkit.engine.ImageTooLargeException
import app.venkat.offkit.engine.MuPdfEngine
import app.venkat.offkit.engine.ObjectGraph
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfInputException
import app.venkat.offkit.engine.UnsupportedImageFileException
import app.venkat.offkit.engine.ops.ColorSpaceGate
import app.venkat.offkit.properties.engine.Prop.bytes
import app.venkat.offkit.properties.engine.Prop.chance
import app.venkat.offkit.properties.engine.Prop.pick
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.SplittableRandom

/** Properties of the engine's input limits: SR-4, SR3-3, SR2-1, SR2-2/3/4. */
class EngineLimitsPropertyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    init { MuPdfEngine() }

    private fun <T> withDoc(bytes: ByteArray, block: (PDFDocument) -> T): T {
        val f = File(tmp.root, "l.pdf").apply { writeBytes(bytes) }
        val doc = Document.openDocument(f.path) as PDFDocument
        try { return block(doc) } finally { doc.destroy() }
    }

    private fun refusedForSize(block: () -> Unit): Boolean {
        val e = runCatching(block).exceptionOrNull() ?: return false
        if (e is PdfInputException && e.error == PdfError.OutOfMemory) return true
        throw AssertionError("unexpected failure", e)
    }

    /** Complete images MuPDF can decode but Offkit does not gate (BMP 1×1, 24-bit; GIF 1×1): SR-4's real-world bypass. */
    private val bmp1x1: ByteArray = java.nio.ByteBuffer.allocate(58).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        .put('B'.code.toByte()).put('M'.code.toByte()).putInt(58).putInt(0).putInt(54)
        .putInt(40).putInt(1).putInt(1).putShort(1).putShort(24).putInt(0).putInt(4).putInt(2835).putInt(2835).putInt(0).putInt(0)
        .put(byteArrayOf(0, 0, 0xFF.toByte(), 0)).array()
    private val gif1x1: ByteArray = intArrayOf(
        0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 1, 0, 1, 0, 0x80, 0, 0, 0, 0, 0, 0xFF, 0xFF, 0xFF,
        0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x44, 1, 0, 0x3B,
    ).map { it.toByte() }.toByteArray()

    /**
     * SR-4: an image file reaches MuPDF only when it is positively a JPEG (`FF D8 FF`, segments
     * walked) or a PNG (signature, chunks walked). For any bytes behind any signature-like prefix,
     * loading either fails as unsupported / too large, or the structural scan accepted the file.
     */
    @Test
    fun onlyPositivelyIdentifiedImagesAreOpened() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)
        val prefixes = listOf(ByteArray(0), byteArrayOf(0xFF.toByte(), 0xD8.toByte()), byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x00),
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()), png, png.copyOf(7), "GIF89a".latin1(), "BM".latin1(),
            "II*\u0000".latin1(), "%PDF-1.7\n".latin1(), "RIFF\u0000\u0000\u0000\u0000WEBP".latin1(), bmp1x1, gif1x1)
        val f = File(tmp.root, "i.bin")
        Prop.forAll("only sniffed images are opened", 600, { r -> r.pick(prefixes) + r.bytes(r.nextInt(300)) }, Prop::shrinkBytes, { Prop.hexDump(it) }) { b ->
            f.writeBytes(b)
            val jpeg = b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()
            val isPng = b.size >= 8 && b.copyOf(8).contentEquals(png)
            try {
                ImagePages.loadImage(f).destroy()
                assertTrue("opened a file that is neither a scanned JPEG nor PNG",
                    (jpeg && ImagePages.jpegScan(f) != null) || (isPng && ImagePages.pngScan(f) != null))
            } catch (e: UnsupportedImageFileException) {
                // refused before MuPDF, or MuPDF failed on a scanned file
            } catch (e: ImageTooLargeException) {
                assertTrue("too large but not sniffed", jpeg || isPng)
            }
            if (!jpeg && !isPng) assertTrue(runCatching { ImagePages.loadImage(f) }.exceptionOrNull() is UnsupportedImageFileException)
        }
    }

    /**
     * SR3-3 (and the reader cap of W2): for any pages whose `/Annots` are direct, indirect, shared
     * or inside an object stream, [ObjectGraph.checkAnnots] refuses exactly when some page has more
     * entries than the cap.
     */
    @Test
    fun annotationCapRefusesExactlyThePagesOverIt() {
        data class A(val cap: Int, val pages: List<Pair<String, Int>>)
        Prop.forAll("annotation cap", 300, { r ->
            val cap = 1 + r.nextInt(30)
            A(cap, List(1 + r.nextInt(4)) { r.pick("none", "direct", "indirect", "shared", "objstm") to r.nextInt(2 * cap + 2) })
        }, { a -> Prop.shrinkList(a.pages).filter { it.isNotEmpty() }.map { a.copy(pages = it) } }) { a ->
            val pdf = HostilePdf()
            pdf.add(1, "<</Type/Catalog/Pages 2 0 R>>")
            pdf.add(2, "<</Type/Pages/Kids[" + a.pages.indices.joinToString(" ") { "${10 + it} 0 R" } + "]/Count ${a.pages.size}>>")
            pdf.stream(4, "", "BT ET".latin1())
            pdf.add(6, "<</Type/Annot/Subtype/Link/Rect[0 0 10 10]>>")
            val sharedN = a.pages.firstOrNull { it.first == "shared" }?.second ?: 0
            pdf.add(8, "[" + "6 0 R ".repeat(sharedN) + "]")
            val inStm = ArrayList<Pair<Int, ByteArray>>()
            val counts = a.pages.mapIndexed { i, (kind, n) ->
                val arr = "[" + "6 0 R ".repeat(n) + "]"
                val annots = when (kind) {
                    "none" -> ""
                    "direct" -> "/Annots$arr"
                    "indirect" -> { pdf.add(30 + i, arr); "/Annots ${30 + i} 0 R" }
                    "shared" -> "/Annots 8 0 R"
                    else -> { inStm += (30 + i) to arr.latin1(); "/Annots ${30 + i} 0 R" }
                }
                pdf.add(10 + i, "<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]/Contents 4 0 R$annots>>")
                when (kind) { "none" -> 0; "shared" -> sharedN; else -> n }
            }
            if (inStm.isNotEmpty()) pdf.objStm(9, inStm)
            val got = withDoc(pdf.bytes()) { doc -> refusedForSize { ObjectGraph.checkAnnots(doc, ObjectGraph.Budget(), a.cap) } }
            assertEquals("counts $counts, cap ${a.cap}", counts.any { it > a.cap }, got)
        }
    }

    /**
     * SR2-1: Compress's colour-space gate is default-deny. For any generated colour space, the
     * decision equals an independent statement of the allowed shapes: device RGB/Gray names (and
     * abbreviations), CalRGB/CalGray with a direct dictionary, or ICCBased with N 1 or 3, no or one
     * Flate filter without parameters, no metadata, a plain or absent alternate, and a decoded size
     * within 4 MiB. Everything else is SKIP.
     */
    @Test
    fun colourSpaceGateAcceptsExactlyTheAllowedShapes() {
        val huge = deflate(ByteArray(5 shl 20))
        val profile = deflate(ByteArray(3000) { (it % 251).toByte() })
        data class C(val shape: String, val name: String, val n: Int, val filter: String, val parms: Boolean, val meta: Boolean, val alt: String, val big: Boolean, val indirectDict: Boolean)
        Prop.forAll("colour-space gate", 400, { r ->
            C(r.pick("name", "cal", "icc", "icc", "other"), r.pick("DeviceRGB", "RGB", "DeviceGray", "G", "DeviceCMYK", "CMYK", "Pattern", "Foo", "CalRGB", "CalGray"),
                r.pick(listOf(0, 1, 3, 4)), r.pick("", "/Filter/FlateDecode", "/Filter[/Fl]", "/Filter[/Fl/Fl]", "/Filter/LZWDecode", "/Filter/ASCIIHexDecode"),
                r.chance(0.2), r.chance(0.2), r.pick("", "/Alternate/DeviceRGB", "/Alternate/DeviceCMYK", "/Alternate[/CalRGB<<>>]", "/Alternate 12 0 R"),
                r.chance(0.15), r.chance(0.3))
        }) { c ->
            val pdf = HostilePdf()
            pdf.add(1, "<</Type/Catalog/Pages 2 0 R>>")
            pdf.add(2, "<</Type/Pages/Kids[]/Count 0>>")
            pdf.add(12, "[/Indexed/DeviceRGB 0<000000>]")
            pdf.add(13, "<</WhitePoint[1 1 1]>>")
            val flate = c.filter == "/Filter/FlateDecode" || c.filter == "/Filter[/Fl]"
            val data = if (c.big) huge else if (c.filter.isEmpty()) ByteArray(3000) { (it % 251).toByte() } else profile
            val calFamily = if (c.name == "CalGray") "CalGray" else "CalRGB"
            val cs = when (c.shape) {
                "name" -> "/${c.name}"
                "cal" -> "[/$calFamily ${if (c.indirectDict) "13 0 R" else "<</WhitePoint[1 1 1]>>"}]"
                "icc" -> {
                    pdf.stream(11, "/N ${c.n}${c.filter}${if (c.parms) "/DecodeParms<<>>" else ""}${if (c.meta) "/Metadata 13 0 R" else ""}${c.alt}", data, flate = false)
                    "[/ICCBased 11 0 R]"
                }
                else -> r2(c.name)
            }
            pdf.add(10, cs)
            val want = when (c.shape) {
                "name" -> when (c.name) { "DeviceRGB", "RGB" -> ColorSpaceGate.Kind.RGB; "DeviceGray", "G" -> ColorSpaceGate.Kind.GRAY; else -> ColorSpaceGate.Kind.SKIP }
                "cal" -> if (c.indirectDict) ColorSpaceGate.Kind.SKIP else if (calFamily == "CalGray") ColorSpaceGate.Kind.GRAY else ColorSpaceGate.Kind.RGB
                "icc" -> {
                    val ok = c.n in listOf(1, 3) && (c.filter.isEmpty() || flate) && !c.parms && !c.meta &&
                        c.alt in listOf("", "/Alternate/DeviceRGB", "/Alternate[/CalRGB<<>>]") && !(c.big && flate)
                    if (!ok) ColorSpaceGate.Kind.SKIP else if (c.n == 1) ColorSpaceGate.Kind.GRAY else ColorSpaceGate.Kind.RGB
                }
                else -> ColorSpaceGate.Kind.SKIP
            }
            val got = withDoc(pdf.bytes()) { doc ->
                val o = doc.newIndirect(10, 0)
                try { ColorSpaceGate.classify(o) } finally { o.destroy() }
            }
            assertEquals("$cs with profile ${if (c.shape == "icc") "/N ${c.n}${c.filter} parms=${c.parms} meta=${c.meta} ${c.alt} big=${c.big}" else "-"}", want, got)
        }
    }

    /**
     * SF6 / SR3-3 Merge link cap: for any inputs (one link page each, link counts small or around the
     * cap), the merged page i carries exactly min(links of input i, MAX_LINKS_PER_PAGE) links.
     * Cases near the cap cost about a second each, so this runs 200 cases, about 8% of them near the cap.
     */
    @Test
    fun mergeCopiesLinksUpToTheCap() {
        val cap = app.venkat.offkit.engine.ops.MergeOp.MAX_LINKS_PER_PAGE
        val engine = MuPdfEngine()
        Prop.forAll("merge link cap", 200, { r ->
            List(1 + r.nextInt(2)) { if (r.chance(0.08)) cap - 3 + r.nextInt(8) else r.nextInt(25) }
        }, { l -> Prop.shrinkList(l).filter { it.isNotEmpty() } + l.indices.filter { l[it] > 0 }.map { i -> l.toMutableList().also { it[i] = it[i] / 2 } } }) { counts ->
            val inputs = counts.mapIndexed { i, n -> File(tmp.root, "in$i.pdf").apply { writeBytes(HostilePdf.distinctLinks(n)) } }
            val out = File(tmp.root, "merged.pdf").apply { delete() }
            val res = engine.merge(inputs, out)
            assertTrue("merge failed: $res", res is app.venkat.offkit.engine.PdfResult.Ok)
            val doc = Document.openDocument(out.path)
            try {
                val got = counts.indices.map { i -> doc.loadPage(i).let { p -> try { p.links?.size ?: 0 } finally { p.destroy() } } }
                assertEquals("links per merged page", counts.map { minOf(it, cap) }, got)
            } finally {
                doc.destroy()
            }
        }
    }

    /** Colour spaces outside the allowed shapes, chosen by [name]. */
    private fun r2(name: String) = when (name.length % 5) {
        0 -> "[/Indexed/DeviceRGB 1<000000FFFFFF>]"
        1 -> "[/Separation/Spot/DeviceRGB 12 0 R]"
        2 -> "[/DeviceN[/A]/DeviceRGB 12 0 R]"
        3 -> "[/Lab<</WhitePoint[1 1 1]>>]"
        else -> "[/CalRGB<<>> 1]"
    }

    /**
     * SR2-2/3/4: the object walk never under-counts. For any document of objects with random direct
     * nesting (arrays and dictionaries of references and numbers), [ObjectGraph.checkObjects]
     * spends at least one unit per object plus one per direct entry, and a budget one unit below
     * what it spends refuses the document (monotone threshold).
     */
    @Test
    fun objectWalkChargesEveryDirectEntry() {
        fun nest(r: SplittableRandom, depth: Int): Pair<String, Int> { // text, direct entries inside
            if (depth == 0 || r.chance(0.3)) return r.pick("1 0 R", "7", "/N", "(s)") to 0
            val k = r.nextInt(6)
            val parts = List(k) { nest(r, depth - 1) }
            val dict = r.chance(0.5)
            val text = if (dict) "<<" + parts.mapIndexed { i, p -> "/K$i ${p.first}" }.joinToString("") + ">>" else "[" + parts.joinToString(" ") { it.first } + "]"
            return text to (k + parts.sumOf { it.second })
        }
        Prop.forAll("object walk charges every entry", 300, { r -> List(1 + r.nextInt(30)) { nest(r, 1 + r.nextInt(6)) } }, Prop::shrinkList, { l -> l.joinToString(" | ") { it.first } }) { objs ->
            val pdf = HostilePdf()
            pdf.add(1, "<</Type/Catalog/Pages 2 0 R>>")
            pdf.add(2, "<</Type/Pages/Kids[]/Count 0>>")
            objs.forEachIndexed { i, (t, _) -> pdf.add(10 + i, t) }
            val lower = objs.size + objs.sumOf { it.second }
            withDoc(pdf.bytes()) { doc ->
                val b = ObjectGraph.Budget(Int.MAX_VALUE, 60_000)
                ObjectGraph.checkObjects(doc, b)
                if (b.spent < lower) fail("spent ${b.spent} < $lower (objects plus direct entries)")
                assertTrue("budget ${b.spent - 1} accepted", refusedForSize { ObjectGraph.checkObjects(doc, ObjectGraph.Budget(b.spent - 1, 60_000)) })
                assertTrue("budget ${b.spent} refused", !refusedForSize { ObjectGraph.checkObjects(doc, ObjectGraph.Budget(b.spent, 60_000)) })
            }
        }
    }
}
