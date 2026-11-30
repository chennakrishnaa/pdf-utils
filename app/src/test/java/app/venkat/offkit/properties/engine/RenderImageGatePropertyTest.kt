package app.venkat.offkit.properties.engine

import app.venkat.offkit.engine.EngineSecurityTest
import app.venkat.offkit.engine.HostilePdf
import app.venkat.offkit.engine.HostilePdf.Companion.deflate
import app.venkat.offkit.engine.HostilePdf.Companion.latin1
import app.venkat.offkit.engine.MuPdfEngine
import app.venkat.offkit.engine.ObjStmAsciiTest
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfInputException
import app.venkat.offkit.engine.ops.RenderImageGate
import app.venkat.offkit.properties.engine.Prop.chance
import app.venkat.offkit.properties.engine.Prop.pick
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.PDFDocument
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.SplittableRandom

/**
 * Properties of the reader's image gate ([RenderImageGate.checkPage]) over generated pages: RDR-3,
 * RF-2, the over-refusal fix, H5-1, K7-1, M2-1, RF-7, W2. The oracle follows MuPDF's resource
 * lookup (`pdf_lookup_resource` walks the whole resource stack; a form without `/Resources` runs
 * on its parent's): an image drawn by a name that resolves to an oversized image must be refused,
 * and the same page with that image made small must pass.
 */
class RenderImageGatePropertyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    init { MuPdfEngine() }

    /**
     * A chain page → F0 → … → F(k-1) → `/Big Do`. [own] says which levels (0 = page, i+1 = form i)
     * have their own resource dictionary; [home] maps each drawn name (`F0`…, `Big`) to the level
     * whose dictionary holds it; [pad] adds that many benign entries per level (over 32 narrows);
     * [shared] makes all own-resource forms share one dictionary object with the page;
     * [maskForm] also references that form as a soft-mask group drawn before the chain (K7-1, M2-1);
     * [subtype] is the forms' /Subtype (M2-1: MuPDF runs a drawn form whatever its subtype).
     */
    data class Page(
        val k: Int, val own: List<Boolean>, val home: Map<String, Int>, val pad: List<Int>,
        val shared: Boolean, val maskForm: Int?, val subtype: String,
    )

    private fun gen(r: SplittableRandom): Page {
        val k = r.nextInt(5)
        val own = List(k + 1) { it == 0 || r.chance(0.5) }
        val shared = r.chance(0.2)
        fun homeFor(level: Int): Int { // any level <= [level] with its own dictionary
            val cands = (0..level).filter { own[it] }
            return r.pick(cands)
        }
        val home = HashMap<String, Int>()
        for (i in 0 until k) home["F$i"] = homeFor(i) // F$i is drawn at level i
        home["Big"] = homeFor(k)
        return Page(k, own, home, List(k + 1) { if (r.chance(0.5)) 33 + r.nextInt(10) else r.nextInt(5) }, shared,
            if (k > 0 && r.chance(0.4)) r.nextInt(k) else null, "/Form")
    }

    private fun build(p: Page, bigIsBomb: Boolean): ByteArray {
        val pdf = HostilePdf()
        fun dict(level: Int): String {
            if (p.shared) {
                // One dictionary for every level that has its own: all names and the union of padding.
                return "<</XObject<<" + (0 until p.pad.max()).joinToString("") { "/P$it 13 0 R" } +
                    p.home.keys.joinToString("") { name -> "/$name ${target(name)}" } + ">>/ExtGState<</GS0 15 0 R>>>>"
            }
            val names = p.home.filter { it.value == level }.keys
            val gs = if (level == 0) "/ExtGState<</GS0 15 0 R>>" else ""
            return "<</XObject<<" + (0 until p.pad[level]).joinToString("") { "/P${level}_$it 13 0 R" } +
                names.joinToString("") { "/$it ${target(it)}" } + ">>$gs>>"
        }
        pdf.add(1, "<</Type/Catalog/Pages 2 0 R>>")
        pdf.add(2, "<</Type/Pages/Kids[3 0 R]/Count 1>>")
        pdf.add(3, "<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]/Resources 40 0 R/Contents 4 0 R>>")
        pdf.add(40, dict(0))
        val mask = if (p.maskForm != null) "/GS0 gs " else ""
        pdf.stream(4, "", "q $mask${if (p.k > 0) "/F0 Do" else "200 0 0 200 0 0 cm /Big Do"} Q".latin1())
        for (i in 0 until p.k) {
            val res = if (p.own[i + 1]) "/Resources 4${i + 1} 0 R" else ""
            if (p.own[i + 1]) pdf.add(41 + i, dict(i + 1))
            val content = if (i + 1 < p.k) "/F${i + 1} Do" else "q 200 0 0 200 0 0 cm /Big Do Q"
            pdf.stream(20 + i, "/Type/XObject/Subtype${p.subtype}/BBox[0 0 200 200]$res", ("/P0_0 Do " + content).latin1())
        }
        pdf.add(15, "<</Type/ExtGState" + (p.maskForm?.let { "/SMask<</S/Luminosity/G ${20 + it} 0 R>>" } ?: "") + ">>")
        pdf.stream(13, "/Subtype/Image/Width 2/Height 2/ColorSpace/DeviceGray/BitsPerComponent 8", ByteArray(4))
        // Declared size only: never decoded by the test; MuPDF would allocate about 4 GB for it.
        val side = if (bigIsBomb) 65000 else 4
        pdf.stream(10, "/Subtype/Image/Width $side/Height $side/ColorSpace/DeviceGray/BitsPerComponent 8", ByteArray(64))
        return pdf.bytes()
    }

    private fun target(name: String) = if (name == "Big") "10 0 R" else "${20 + name.drop(1).toInt()} 0 R"

    private fun refused(bytes: ByteArray): Boolean {
        val f = File(tmp.root, "g.pdf").apply { writeBytes(bytes) }
        val doc = Document.openDocument(f.path) as PDFDocument
        try {
            RenderImageGate.checkPage(doc, 0)
            return false
        } catch (e: PdfInputException) {
            if (e.error == PdfError.OutOfMemory) return true
            throw e
        } finally {
            doc.destroy()
        }
    }

    private fun shrink(p: Page): Sequence<Page> = sequence {
        if (p.shared) yield(p.copy(shared = false))
        if (p.maskForm != null) yield(p.copy(maskForm = null))
        if (p.subtype != "/Form") yield(p.copy(subtype = "/Form"))
        for (l in p.pad.indices) if (p.pad[l] > 0) yield(p.copy(pad = p.pad.toMutableList().also { it[l] = if (it[l] > 33) 33 else 0 }))
    }

    @Test
    fun anImageDrawnThroughTheResourceStackIsAlwaysChecked() {
        Prop.forAll("a drawn oversized image is refused", 300, ::gen, ::shrink) { p ->
            assertTrue("oversized image drawn by name /Big was not refused", refused(build(p, bigIsBomb = true)))
        }
    }

    @Test
    fun theSamePageWithASmallImagePasses() {
        Prop.forAll("a page of small images passes", 300, ::gen, ::shrink) { p ->
            assertTrue("page with only small images was refused", !refused(build(p, bigIsBomb = false)))
        }
    }

    /**
     * RF-7, W2, SR-1: an oversized DCT image behind any chain of prefix filters (spelled in full or
     * abbreviated, with or without predictor parameters) is never accepted.
     */
    @Test
    fun aDctBombBehindAnyFilterChainIsNeverAccepted() {
        val bomb = EngineSecurityTest.progressiveJpegDeclaring(65500, 65500)
        data class Chain(val filters: List<String>, val predictor: Boolean, val dctName: String)
        Prop.forAll("DCT bomb behind a filter chain is refused", 300, { r ->
            Chain(List(r.nextInt(4)) { r.pick("Fl", "FlateDecode", "AHx", "ASCIIHexDecode", "A85", "ASCII85Decode", "LZW", "RL") },
                r.chance(0.3), r.pick("DCTDecode", "DCT"))
        }, { c -> Prop.shrinkList(c.filters).map { c.copy(filters = it) } + sequenceOf(c.copy(predictor = false)) }) { c ->
            var data = bomb
            for (f in c.filters.reversed()) data = when (f) {
                "Fl", "FlateDecode" -> deflate(data)
                "AHx", "ASCIIHexDecode" -> ObjStmAsciiTest.ahx(data)
                "A85", "ASCII85Decode" -> ObjStmAsciiTest.a85(data)
                else -> data // LZW / RunLength: labelled only; the gate must not read past them
            }
            val names = (c.filters + c.dctName).joinToString("") { "/$it" }
            val parms = if (c.predictor && c.filters.isNotEmpty()) "/DecodeParms[<</Predictor 12/Columns 8>>${" null".repeat(c.filters.size)}]" else ""
            val pdf = HostilePdf()
            pdf.add(1, "<</Type/Catalog/Pages 2 0 R>>")
            pdf.add(2, "<</Type/Pages/Kids[3 0 R]/Count 1>>")
            pdf.add(3, "<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]/Resources<</XObject<</Im0 10 0 R>>>>/Contents 4 0 R>>")
            pdf.stream(4, "", "q 200 0 0 200 0 0 cm /Im0 Do Q".latin1())
            pdf.stream(10, "/Type/XObject/Subtype/Image/Width 8/Height 8/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter[$names]$parms", data, flate = false)
            assertTrue("DCT bomb behind [$names]$parms was accepted", refused(pdf.bytes()))
        }
    }

    /**
     * RF-6 (the fixed part): an ICC profile named by a `/ColorSpace` resource is vetted however the
     * resource is spelled: direct or indirect array, Indexed base, an indirect `/ColorSpace`
     * dictionary, among benign entries, in the page's or a drawn form's resources, used by the
     * content or not. An 8 MiB profile is refused; the same shapes with a 3 KB profile pass.
     */
    @Test
    fun iccProfilesOfColourSpaceResourcesAreVetted() {
        val bombData = deflate(ByteArray(8 shl 20))
        val benignData = deflate(ByteArray(3000) { (it % 251).toByte() })
        data class Cs(val shape: String, val before: Int, val after: Int, val inForm: Boolean, val use: String, val n: Int)
        fun build(c: Cs, bomb: Boolean): ByteArray {
            val pdf = HostilePdf()
            val entry = when (c.shape) {
                "direct" -> "[/ICCBased 11 0 R]"
                "indirect" -> { pdf.add(12, "[/ICCBased 11 0 R]"); "12 0 R" }
                else -> "[/Indexed[/ICCBased 11 0 R]0<000000>]"
            }
            val dict = "<<" + (0 until c.before).joinToString("") { "/A$it/DeviceRGB" } + "/CS0 $entry" + (0 until c.after).joinToString("") { "/Z$it/DeviceGray" } + ">>"
            val cs = if (c.shape == "dictRef") { pdf.add(13, dict.replace("/CS0 $entry", "/CS0[/ICCBased 11 0 R]")); "13 0 R" } else dict
            val content = when (c.use) { "fill" -> "/CS0 cs 1 0 0 sc 0 0 10 10 re f"; "stroke" -> "/CS0 CS 1 0 0 SC 0 0 m 9 9 l S"; else -> "0 0 10 10 re f" }
            pdf.add(1, "<</Type/Catalog/Pages 2 0 R>>")
            pdf.add(2, "<</Type/Pages/Kids[3 0 R]/Count 1>>")
            val pageRes = if (c.inForm) "<</XObject<</F 20 0 R>>>>" else "<</ColorSpace $cs>>"
            pdf.add(3, "<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]/Resources $pageRes/Contents 4 0 R>>")
            pdf.stream(4, "", (if (c.inForm) "/F Do" else content).latin1())
            if (c.inForm) pdf.stream(20, "/Subtype/Form/BBox[0 0 200 200]/Resources<</ColorSpace $cs>>", content.latin1())
            pdf.stream(11, "/N ${c.n}/Filter/FlateDecode", if (bomb) bombData else benignData, flate = false)
            return pdf.bytes()
        }
        Prop.forAll("ICC profiles of colour-space resources are vetted", 150, { r ->
            Cs(r.pick("direct", "indirect", "indexed", "dictRef"), r.nextInt(4), r.nextInt(4), r.chance(0.4), r.pick("fill", "stroke", "none"), r.pick(listOf(1, 3)))
        }, { c -> sequenceOf(c.copy(before = 0), c.copy(after = 0), c.copy(inForm = false)).filter { it != c } }) { c ->
            assertTrue("8 MiB ICC profile in $c was not refused", refused(build(c, bomb = true)))
            assertTrue("3 KB ICC profile in $c was refused", !refused(build(c, bomb = false)))
        }
    }

    /**
     * W3: the nesting budget is a threshold. For random chain depths around [RenderImageGate.MAX_NESTING],
     * a chain of benign forms passes when it is well under the limit and is refused when well over it,
     * and refusal is monotone in depth (a deeper chain is never accepted when a shallower one is refused).
     */
    @Test
    fun nestingRefusalIsAMonotoneThreshold() {
        fun chain(d: Int): ByteArray {
            val pdf = HostilePdf()
            pdf.add(1, "<</Type/Catalog/Pages 2 0 R>>")
            pdf.add(2, "<</Type/Pages/Kids[3 0 R]/Count 1>>")
            pdf.add(3, "<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]/Resources<</XObject<</F 10 0 R>>>>/Contents 4 0 R>>")
            pdf.stream(4, "", "/F Do".latin1())
            for (i in 0 until d) pdf.stream(10 + i, "/Subtype/Form/BBox[0 0 1 1]/Resources<</XObject<</F ${11 + i} 0 R>>>>", (if (i + 1 < d) "/F Do" else "").latin1())
            return pdf.bytes()
        }
        val limit = RenderImageGate.MAX_NESTING
        val memo = HashMap<Int, Boolean>()
        fun ref(d: Int) = memo.getOrPut(d) { refused(chain(d)) }
        Prop.forAll("nesting threshold", 40, { r -> limit - 20 + r.nextInt(40) }, { d -> sequenceOf(d - 1).filter { it > 0 } }) { d ->
            if (d < limit - 8) assertTrue("depth $d refused", !ref(d))
            if (d > limit + 8) assertTrue("depth $d accepted", ref(d))
            if (ref(d)) assertTrue("depth ${d + 1} accepted after $d refused", ref(d + 1))
        }
    }

    /**
     * K7-1: an object reached first in other roles (an image's /SMask, an ICC profile, an /Annots
     * entry, an ExtGState soft-mask group) and then drawn by `Do` is checked in its drawn role. T is
     * either an oversized image or a form that draws one; the decoys come first in every order.
     */
    @Test
    fun anObjectFirstReachedInAnotherRoleIsCheckedWhenDrawn() {
        data class K(val tIsForm: Boolean, val decoys: List<String>, val drawDecoyFirst: Boolean, val bigBomb: Boolean)
        val huge = "/Subtype/Image/Width 60000/Height 60000/ColorSpace/DeviceRGB/BitsPerComponent 8"
        val small = "/Subtype/Image/Width 8/Height 8/ColorSpace/DeviceRGB/BitsPerComponent 8"
        fun build(k: K): ByteArray {
            val pdf = HostilePdf()
            val xo = StringBuilder()
            var annots = ""
            var gs = ""
            var pre = ""
            k.decoys.forEachIndexed { i, d ->
                when (d) {
                    "smask" -> { pdf.stream(30 + i, "$small/SMask 11 0 R", ByteArray(192)); xo.append("/B$i ${30 + i} 0 R"); if (k.drawDecoyFirst) pre += "q 10 0 0 10 0 0 cm /B$i Do Q " }
                    "icc" -> { pdf.stream(30 + i, "/Subtype/Image/Width 8/Height 8/ColorSpace[/ICCBased 11 0 R]/BitsPerComponent 8", ByteArray(192)); xo.append("/B$i ${30 + i} 0 R"); if (k.drawDecoyFirst) pre += "q 10 0 0 10 0 0 cm /B$i Do Q " }
                    "annots" -> annots = "/Annots[11 0 R]"
                    else -> { gs = "/ExtGState<</G0<</SMask<</S/Luminosity/G 11 0 R>>>>>>"; if (k.drawDecoyFirst) pre += "/G0 gs " }
                }
            }
            xo.append("/T 11 0 R")
            pdf.add(1, "<</Type/Catalog/Pages 2 0 R>>")
            pdf.add(2, "<</Type/Pages/Kids[3 0 R]/Count 1>>")
            pdf.add(3, "<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]/Resources<</XObject<<$xo>>$gs>>/Contents 4 0 R$annots>>")
            pdf.stream(4, "", "q $pre Q q 200 0 0 200 0 0 cm /T Do Q".latin1())
            val bomb = if (k.bigBomb) huge else small
            if (k.tIsForm) {
                pdf.stream(11, "/N 3/Type/XObject/Subtype/Form/BBox[0 0 1 1]/Resources<</XObject<</C 12 0 R>>>>", "/C Do".latin1())
                pdf.stream(12, bomb, ByteArray(64))
            } else {
                pdf.stream(11, "$bomb/N 3", ByteArray(64))
            }
            return pdf.bytes()
        }
        Prop.forAll("an object drawn after another role is checked", 400, { r ->
            K(r.chance(0.5), List(1 + r.nextInt(3)) { r.pick("smask", "icc", "annots", "gsmask") }.distinct(), r.chance(0.5), true)
        }, { k -> Prop.shrinkList(k.decoys).filter { it.isNotEmpty() }.map { k.copy(decoys = it) } + (if (k.drawDecoyFirst) sequenceOf(k.copy(drawDecoyFirst = false)) else emptySequence()) }) { k ->
            assertTrue("drawn oversized image (via ${if (k.tIsForm) "form" else "image"} T) after roles ${k.decoys} was not refused", refused(build(k)))
        }
    }
}
