package app.venkat.offkit.properties.engine

import app.venkat.offkit.engine.PageText
import app.venkat.offkit.engine.PageTextFormat
import app.venkat.offkit.engine.PageTextParse
import app.venkat.offkit.properties.engine.Prop.chance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.util.SplittableRandom

/** Properties of page text and its wire format: H5-6, H5-7, H2 (format validation). */
class PageTextPropertyTest {
    @get:Rule
    val tmp = TemporaryFolder()

    /** Parts of a valid page text: lines start at code-point boundaries. */
    data class Parts(val text: String, val starts: IntArray, val blocks: IntArray) {
        override fun toString() = "Parts(text=${text.map { "%04x".format(it.code) }}, starts=${starts.toList()}, blocks=${blocks.toList()})"
    }

    private fun gen(r: SplittableRandom): Parts {
        val sb = StringBuilder()
        val starts = ArrayList<Int>()
        val blocks = ArrayList<Int>()
        var block = 0
        repeat(1 + r.nextInt(5)) { line ->
            if (line > 0 && r.chance(0.4)) block++
            starts += sb.length; blocks += block
            repeat(1 + r.nextInt(8)) {
                when (r.nextInt(4)) {
                    0 -> sb.appendCodePoint(0x10000 + r.nextInt(0xFFFFF)) // a surrogate pair
                    1 -> sb.append(' ')
                    else -> sb.append(('a'.code + r.nextInt(26)).toChar())
                }
            }
        }
        return Parts(sb.toString(), starts.toIntArray(), blocks.toIntArray())
    }

    private fun build(p: Parts): PageText {
        val boxes = FloatArray(p.text.length * 4)
        var line = 0
        for (i in p.text.indices) {
            while (line + 1 < p.starts.size && p.starts[line + 1] <= i) line++
            boxes[4 * i] = i * 5f; boxes[4 * i + 1] = line * 20f; boxes[4 * i + 2] = i * 5f + 4; boxes[4 * i + 3] = line * 20f + 10
        }
        return PageTextFormat.build(p.text, boxes, p.starts, p.blocks, false)
    }

    private fun lone(s: String): Int? = s.indices.firstOrNull { i ->
        (Character.isHighSurrogate(s[i]) && (i + 1 >= s.length || !Character.isLowSurrogate(s[i + 1]))) ||
            (Character.isLowSurrogate(s[i]) && (i == 0 || !Character.isHighSurrogate(s[i - 1])))
    }

    /**
     * H5-6: for any text with supplementary characters and any range (also ranges starting or
     * ending inside a pair, or out of bounds), the copied string never holds a lone surrogate, and
     * on one line it is exactly the text widened to whole code points (less trailing spaces).
     */
    @Test
    fun selectionNeverSplitsASupplementaryCharacter() {
        Prop.forAll("selection keeps surrogate pairs whole", 2000, { r ->
            val p = gen(r)
            Triple(p, r.nextInt(p.text.length + 4) - 2, r.nextInt(p.text.length + 4) - 2)
        }, { (p, a, b) -> sequenceOf(Triple(p, a + 1, b), Triple(p, a, b - 1)).filter { it.second <= it.third } }) { (p, a, b) ->
            val t = build(p)
            val s = t.string(a..b)
            lone(s)?.let { fail("lone surrogate at $it in \"$s\"") }
            if (p.starts.size == 1 && a <= b && b >= 0 && a < p.text.length) {
                var x = a.coerceIn(0, p.text.length - 1)
                var y = b.coerceIn(0, p.text.length - 1)
                if (Character.isLowSurrogate(p.text[x])) x--
                if (Character.isHighSurrogate(p.text[y])) y++
                assertEquals(p.text.substring(x, y + 1).trimEnd(' ', '\t'), s)
                assertEquals(if (x <= y) 1 else 0, t.rects(a..b).size)
            }
        }
    }

    /** Round trip: write then read gives the same text, boxes, lines and blocks. */
    @Test
    fun formatRoundTrips() {
        val f = File(tmp.root, "t.bin")
        Prop.forAll("page text round trip", 1000, ::gen) { p ->
            val t = build(p)
            PageTextFormat.write(f, t)
            val back = (PageTextFormat.read(f) as PageTextParse.Ok).text
            assertEquals(t.text, back.text)
            assertEquals(t.lineCount, back.lineCount)
            for (l in 0 until t.lineCount) { assertEquals(t.lineRange(l), back.lineRange(l)); assertEquals(t.blockOf(l), back.blockOf(l)) }
            for (i in t.text.indices) assertEquals(t.box(i), back.box(i))
        }
    }

    /**
     * H5-7 (and H2's validation): after any change to one line-table entry, [PageTextFormat.read]
     * accepts exactly when an independent statement of the rules holds: line 0 starts at 0 in
     * block 0, starts strictly increase below the length, a block number stays or grows by one,
     * and the last line's block is the header's block count less one.
     */
    @Test
    fun lineTableValidationMatchesTheRules() {
        val f = File(tmp.root, "t.bin")
        Prop.forAll("line table validation", 2000, { r ->
            val p = gen(r)
            val line = r.nextInt(p.starts.size)
            val isBlock = r.chance(0.5)
            val v = if (r.chance(0.5)) r.nextInt(7) - 2 else (if (isBlock) p.blocks[line] else p.starts[line]) + r.nextInt(3) - 1
            listOf(p, line, isBlock, v)
        }) { (p0, line0, isBlock0, v0) ->
            val p = p0 as Parts; val line = line0 as Int; val isBlock = isBlock0 as Boolean; val v = v0 as Int
            PageTextFormat.write(f, build(p))
            val bytes = f.readBytes()
            val n = p.text.length
            val at = PageTextFormat.HEADER_BYTES + n * 18 + line * 8 + (if (isBlock) 4 else 0)
            ByteBuffer.wrap(bytes).putInt(at, v)
            f.writeBytes(bytes)
            val starts = p.starts.copyOf(); val blocks = p.blocks.copyOf()
            if (isBlock) blocks[line] = v else starts[line] = v
            val nBlocks = p.blocks.last() + 1
            val valid = starts[0] == 0 && blocks[0] == 0 &&
                (1 until starts.size).all { starts[it] > starts[it - 1] && (blocks[it] == blocks[it - 1] || blocks[it] == blocks[it - 1] + 1) } &&
                starts.all { it < n } && blocks.last() == nBlocks - 1
            val got = PageTextFormat.read(f)
            assertEquals("accepts=$valid for starts=${starts.toList()} blocks=${blocks.toList()}: $got", valid, got is PageTextParse.Ok)
        }
    }

    /** Never crashes: any corruption of a valid file is read as Ok or Err, never an exception. */
    @Test
    fun readNeverThrows() {
        val f = File(tmp.root, "t.bin")
        Prop.forAll("read never throws", 1000, { r ->
            PageTextFormat.write(f, build(gen(r)))
            val b = f.readBytes()
            repeat(1 + r.nextInt(4)) { b[r.nextInt(b.size)] = r.nextInt(256).toByte() }
            if (r.chance(0.2)) b.copyOf(r.nextInt(b.size)) else b
        }, Prop::shrinkBytes, { Prop.hexDump(it) }) { b ->
            f.writeBytes(b)
            val got = PageTextFormat.read(f)
            assertTrue(got is PageTextParse.Ok || got is PageTextParse.Err)
        }
    }
}
