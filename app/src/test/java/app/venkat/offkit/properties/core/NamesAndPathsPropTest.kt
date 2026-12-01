package app.venkat.offkit.properties.core

import app.venkat.offkit.core.MAX_DISPLAY_NAME_LENGTH
import app.venkat.offkit.core.PdfJobs
import app.venkat.offkit.core.PdfReader
import app.venkat.offkit.core.sanitizeDisplayName
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.remote.EngineLimits
import app.venkat.offkit.engine.remote.EngineServer
import app.venkat.offkit.engine.remote.ProcRss
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.SplittableRandom

/**
 * Names and paths: SB-2 / SR-6 (display names), RD-2 (share file name), PI1 path validation and
 * Z3-2 (decrypted copy pair), RDR-1 (sane page sizes), PI3 memory limit and statm parsing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NamesAndPathsPropTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val removedTypes = setOf(
        Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
    ).map { it.toInt() }.toSet()

    private fun isMark(cp: Int) = Character.getType(cp).let { it == Character.NON_SPACING_MARK.toInt() || it == Character.ENCLOSING_MARK.toInt() }

    @Test
    fun sanitisedDisplayNamesAreSafeForAnyInput() {
        Prop.forAll("sanitizeDisplayName safety", cases = 2_000, gen = { it.nastyString(if (it.chance(0.1)) 3_000 else 200) },
            shrink = Prop::shrinkString, show = { s -> s.codePoints().toArray().joinToString(" ") { "%04X".format(it) } }) { raw ->
            val out = sanitizeDisplayName(raw, "FB")
            assertTrue("blank", out.isNotBlank())
            assertTrue("separator in '$out'", out.none { it == '/' || it == '\\' || it == ':' })
            val cps = out.codePoints().toArray()
            assertTrue("too long: ${cps.size}", cps.size <= MAX_DISPLAY_NAME_LENGTH)
            for (cp in cps) assertFalse("removed category %04X kept".format(cp), Character.getType(cp) in removedTypes)
            assertFalse("leading space", out.first().isWhitespace())
            assertFalse("double space", out.contains("  "))
            var run = 0
            for (cp in cps) { run = if (isMark(cp)) run + 1 else 0; assertTrue("more than 3 marks", run <= 3) }
        }
    }

    @Test
    fun shareFileNamesAreOneBoundedSegmentInsideTheirFolder() {
        // RD-2: at most 200 UTF-8 bytes on a code-point boundary, a .pdf, one path segment.
        val dir = tmp.newFolder("shared", "abc").canonicalFile
        val wide = intArrayOf(0x4E2D, 0xAC00, 0x1F600, 0xE9, 'a'.code, 0x0301, ' '.code, '.'.code)
        Prop.forAll("shareFileName", cases = 1_500, gen = { r ->
            // Half the inputs are long runs of 2-, 3- and 4-byte characters (RD-2's CJK names).
            if (r.nextBoolean()) r.nastyString(if (r.chance(0.3)) 400 else 60)
            else buildString { repeat(r.nextInt(150)) { appendCodePoint(wide[r.nextInt(wide.size)]) } }
        },
            shrink = Prop::shrinkString, show = { s -> s.codePoints().toArray().joinToString(" ") { "%04X".format(it) } }) { raw ->
            val name = PdfJobs.shareFileName(raw)
            val bytes = name.toByteArray(Charsets.UTF_8)
            assertTrue("${bytes.size} bytes", bytes.size <= 200)
            assertEquals("not valid UTF-16: '$name'", name, String(bytes, Charsets.UTF_8))
            assertTrue(name.endsWith(".pdf", ignoreCase = true))
            assertTrue(name.none { it == '/' || it == '\\' || it == '\u0000' })
            assertFalse(name == "." || name == "..")
            val f = File(dir, name)
            assertEquals(dir, f.canonicalFile.parentFile)
            f.writeText("x") // the file system takes it
            assertTrue(f.delete())
        }
    }

    /**
     * Where the kernel would open [p]: an existing path's real path; a missing leaf in an existing
     * folder is that folder's real path plus the name; otherwise it cannot be opened (null).
     */
    private fun osTarget(p: Path): Path? = try {
        val name = p.fileName?.toString()
        when {
            Files.exists(p) -> p.toRealPath()
            name == null || name == "." || name == ".." -> null
            p.parent != null && Files.isDirectory(p.parent) -> p.parent.toRealPath().resolve(name)
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    @Test
    fun checkPathsAcceptsExactlyThePathsThatResolveInsideTheJobsRoot() {
        val base = tmp.newFolder("cache")
        val root = File(base, "jobs").apply { mkdirs() }
        val outside = tmp.newFolder("outside")
        File(root, "j1/in").mkdirs()
        File(root, "j1/in/a.pdf").writeText("%PDF")
        Files.createSymbolicLink(File(root, "out").toPath(), outside.toPath())
        Files.createSymbolicLink(File(root, "in").toPath(), File(root, "j1").toPath())
        Files.createSymbolicLink(File(root, "j1/up").toPath(), base.toPath())
        val segs = listOf("j1", "in", "a.pdf", "..", ".", "out", "up", "jobs", "x.pdf", "j1/in")
        val rootReal = root.toPath().toRealPath()
        Prop.forAll("checkPaths vs real-path oracle", cases = 1_500, gen = { r ->
            val prefix = r.pick(listOf(root.path, base.path, outside.path, root.path + "/", "jobs"))
            (listOf(prefix) + List(r.nextInt(6)) { r.pick(segs) }).joinToString("/")
        }, shrink = { p -> p.split('/').let { s -> (s.size - 1 downTo 1).asSequence().map { s.take(it).joinToString("/") } } }) { p ->
            val path = File(p).toPath()
            val target = if (path.isAbsolute) osTarget(path) else null
            val inside = target != null && target.startsWith(rootReal) && target != rootReal
            val accepted = try {
                EngineServer.checkPaths(root, listOf(p)); true
            } catch (e: SecurityException) {
                false
            }
            // Sound: never accepts a path the kernel would open outside the root. Complete: every
            // openable path inside the root is accepted (unopenable ones may go either way).
            if (accepted) assertTrue("accepted $p, opens at $target", target == null || inside)
            if (target != null) assertEquals("path $p (opens at $target)", inside, accepted)
        }
    }

    @Test
    fun readerPairsAreAcceptedOnlyForTwoDistinctPlainFilesInOneReaderFolder() {
        // Z3-2 and the P1-1 same-folder check, over random pairs of names.
        val root = tmp.newFolder("cache2", "jobs").canonicalFile
        val a = File(root, "reader-a").apply { mkdirs() }
        File(root, "reader-b").mkdirs()
        File(root, "j1").mkdirs()
        File(a, "doc.pdf").writeText("%PDF")
        File(a, "old.pdf").writeText("x")
        File(a, "sub").mkdirs()
        Files.createSymbolicLink(File(a, "link.pdf").toPath(), File(a, "doc.pdf").toPath())
        Files.createSymbolicLink(File(a, "dangling.pdf").toPath(), File(a, "nowhere.pdf").toPath())
        val names = listOf("doc.pdf", "old.pdf", "new.pdf", "sub", "link.pdf", "dangling.pdf", "./doc.pdf", "sub/../new.pdf",
            "../reader-b/new.pdf", "../j1/new.pdf", "../../new.pdf", "../reader-a/doc.pdf")
        Prop.forAll("checkReaderPair", cases = 600, gen = { r -> r.pick(names) to r.pick(names) }) { (pn, on) ->
            val pdf = File(a, pn).path
            val out = File(a, on).path
            val accepted = try {
                EngineServer.checkReaderPair(root, pdf, out); true
            } catch (e: SecurityException) {
                false
            }
            val pdfReal = File(pdf).canonicalFile
            val outFile = File(out).canonicalFile
            val outPath = File(out).toPath()
            val plainOrAbsent = !Files.exists(outPath, LinkOption.NOFOLLOW_LINKS) ||
                (Files.isRegularFile(outPath, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(outPath))
            val ok = pdfReal.parentFile == outFile.parentFile && pdfReal.parentFile.parentFile == root &&
                pdfReal.parentFile.name.startsWith("reader-") && pdfReal != outFile && plainOrAbsent
            assertEquals("pdf=$pn out=$on", ok, accepted)
        }
    }

    @Test
    fun sanePageDimsIsNullExactlyForUnusableSidesAndOtherwiseBounded() {
        val specials = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -0f, -1f, Float.MIN_VALUE, 1e-30f, 0.5f, 1f,
            612f, 14_400f, 2.88e6f, 3e6f, Float.MAX_VALUE)
        Prop.forAll("sanePageDims", cases = 2_000, gen = { r ->
            fun f() = if (r.chance(0.5)) r.pick(specials) else Float.fromBits(r.nextInt())
            PageDims(f(), f())
        }) { d ->
            val s = PdfReader.sanePageDims(d)
            val usable = d.widthPt.isFinite() && d.heightPt.isFinite() && d.widthPt > 0f && d.heightPt > 0f
            assertEquals(usable, s != null)
            if (s != null) for (v in listOf(s.widthPt, s.heightPt)) assertTrue("$v", v in PdfReader.MIN_PAGE_PT..PdfReader.MAX_PAGE_PT)
        }
    }

    @Test
    fun memoryLimitAndStatmParsingAreTotalAndBounded() {
        Prop.forAll("memoryLimitFor / parseStatm", cases = 2_000, gen = { r: SplittableRandom ->
            // A third in 1 B..8 GiB, where 40 % is below the ceiling (a random Long almost never is).
            val ram = when {
                r.chance(0.3) -> r.pick(listOf(Long.MIN_VALUE, -1L, 0L, 1L, 99L, 100L, Long.MAX_VALUE))
                r.chance(0.5) -> r.nextLong(1L, 8L shl 30)
                else -> r.nextLong()
            }
            ram to r.nastyString(20)
        }) { (ram, text) ->
            val limit = EngineLimits.memoryLimitFor(ram)
            assertTrue(limit in 1..EngineLimits.MEMORY_CEILING_BYTES)
            // Exact contract: 40 % of the RAM size, capped at the ceiling, at least 1 byte (ram 1..99
            // truncates to 0 percent; G3 keeps the limit positive). No RAM size reads as the ceiling.
            val want = if (ram > 0) minOf(EngineLimits.MEMORY_CEILING_BYTES, maxOf(1L, ram / 100 * 40)) else EngineLimits.MEMORY_CEILING_BYTES
            assertEquals("ram $ram", want, limit)
            ProcRss.parseStatm(text, 4096) // never throws
            ProcRss.parseStatm("1 $ram 3", 4096)?.let { assertEquals(ram * 4096, it) }
        }
    }
}
