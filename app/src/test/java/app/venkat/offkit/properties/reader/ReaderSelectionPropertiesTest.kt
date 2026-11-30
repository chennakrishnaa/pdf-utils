package app.venkat.offkit.properties.reader

import app.venkat.offkit.TestPageTexts
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.feature.reader.CopyNotice
import app.venkat.offkit.feature.reader.GoToPage
import app.venkat.offkit.feature.reader.ItemRect
import app.venkat.offkit.feature.reader.ReaderSelection
import app.venkat.offkit.feature.reader.SelectionMath
import app.venkat.offkit.feature.reader.saveCopyName
import org.junit.Test
import java.math.BigInteger
import java.util.SplittableRandom

/** Properties of text selection and copy, Go to page, and the names Share / Save a copy suggest. */
class ReaderSelectionPropertiesTest {
    private val emoji = String(Character.toChars(0x1F600))
    private val units = listOf("a", "b", "c", " ", "\t", "é", emoji, String(Character.toChars(0x10400)))
    private val dims = PageDims(2_000f, 2_000f)

    private data class Drags(val lines: List<String>, val startRow: Int, val startCol: Int, val all: Boolean, val drags: List<Triple<Boolean, Float, Float>>)

    private fun drags(r: SplittableRandom): Drags {
        val lines = List(r.nextInt(1, 6)) { buildString { repeat(r.nextInt(1, 14)) { append(units[r.nextInt(units.size)]) } } }
        val row = r.nextInt(lines.size)
        val moves = List(r.nextInt(0, 12)) { Triple(r.nextBoolean(), r.float(-500f, 2_500f), r.float(-500f, 2_500f)) }
        return Drags(lines, row, r.nextInt(lines[row].length), r.chance(0.2), moves)
    }

    /** The copy text the selection should give: each touched line's part, trailing blanks dropped, one "\n" between rows. */
    private fun oracle(lines: List<String>, range: IntRange): String {
        var at = 0
        val parts = ArrayList<String>()
        for (l in lines) {
            val lr = at until at + l.length
            at += l.length
            if (lr.isEmpty() || lr.last < range.first || lr.first > range.last) continue
            parts += l.substring(maxOf(lr.first, range.first) - lr.first, minOf(lr.last, range.last) + 1 - lr.first).trimEnd(' ', '\t')
        }
        return parts.joinToString("\n")
    }

    /**
     * Any long press then any handle drags (also off the page): the selection is one contiguous
     * range inside the text, its copy text is exactly the selected substring of each line, and it
     * never holds half of a surrogate pair (H5-6, `b642401`).
     */
    @Test
    fun anyDragKeepsAContiguousRangeAndCopiesExactlyItsText() = Prop.forAll(
        "selection-drags", 2_000, ::drags,
        shrink = { d -> Prop.shrinkList(d.drags).map { d.copy(drags = it) } },
    ) { d ->
        val t = TestPageTexts.grid(*d.lines.toTypedArray())
        val (x, y) = TestPageTexts.centre(d.startRow, d.startCol)
        var s: ReaderSelection = (if (d.all) SelectionMath.selectAll(0, t) else SelectionMath.selectWord(0, t, x, y, 5f))
            ?: return@forAll holds(d.lines[d.startRow][d.startCol].isWhitespace() && !d.all) { "no word under a letter" }
        for ((anchor, px, py) in d.drags) s = SelectionMath.drag(s, anchor, px, py, dims)
        val r = s.range
        holds(r.first in t.text.indices && r.last in t.text.indices && r.first <= r.last) { "range $r outside ${t.text.length}" }
        var wide = r
        if (wide.first > 0 && t.text[wide.first].isLowSurrogate() && t.text[wide.first - 1].isHighSurrogate()) wide = wide.first - 1..wide.last
        if (wide.last + 1 < t.text.length && t.text[wide.last].isHighSurrogate()) wide = wide.first..wide.last + 1
        val copied = s.string()
        holds(copied == oracle(d.lines, wide)) { "copied '$copied', expected '${oracle(d.lines, wide)}' for $r" }
        holds(!hasLoneSurrogate(copied)) { "lone surrogate in '$copied'" }
        holds(!s.all || r == 0 until t.text.length) { "'all' set on a partial range $r" }
    }

    private fun hasLoneSurrogate(s: String): Boolean = s.indices.any { i ->
        (s[i].isHighSurrogate() && (i + 1 >= s.length || !s[i + 1].isLowSurrogate())) ||
            (s[i].isLowSurrogate() && (i == 0 || !s[i - 1].isHighSurrogate()))
    }

    /** H5-2 (`94024e4`): any text is copied as a prefix of at most the cap, never ending in half a pair; the note says when it was cut. */
    @Test
    fun theClipboardGetsABoundedWholeCharacterPrefix() = Prop.forAll("selection-copy-cap", 2_000, { r ->
        val max = r.nextInt(1, 40)
        buildString { repeat(r.nextInt(0, 60)) { append(units[r.nextInt(units.size)]) } } to max
    }) { (text, max) ->
        val capped = SelectionMath.capForClipboard(text, max)
        holds(text.startsWith(capped) && capped.length <= max) { "'$capped' from '$text' max $max" }
        holds(capped.length >= minOf(text.length, max) - 1) { "cut too much: ${capped.length} of $max" }
        holds(!hasLoneSurrogate(capped) || hasLoneSurrogate(text)) { "split pair in '$capped'" }
        var clip: String? = null
        val notice = SelectionMath.copy(text, false, 33) { clip = it }
        holds(clip == SelectionMath.capForClipboard(text)) { "clip" }
        holds(notice == CopyNotice.NONE) { "notice $notice for an uncut short text" }
        holds(SelectionMath.copy(text, false, 33) { throw IllegalStateException("refused") } == CopyNotice.FAILED) { "a refused clip throws" }
    }

    /** H5-2: any number of highlight rectangles is drawn as at most the cap, together covering every one. */
    @Test
    fun highlightsAreBoundedAndCoverEverySelectedLine() = Prop.forAll("selection-highlights", 500, { r ->
        val max = r.nextInt(1, 50)
        List(r.nextInt(0, 400)) { i -> ItemRect(r.float(0f, 50f), i * 10f, r.float(50f, 100f), i * 10f + 8f) } to max
    }) { (rects, max) ->
        val out = SelectionMath.boundedHighlights(rects, max)
        holds(out.size <= maxOf(max, 0) || rects.size <= max) { "${out.size} rectangles for max $max" }
        holds(rects.all { r -> out.any { it.contains(r, 0f) } }) { "a line is not covered" }
    }

    /** Go to page: any typed or pasted text maps to a page in 1..pageCount or to a refusal, as a big-integer oracle says. */
    @Test
    fun goToPageAcceptsExactlyTheInRangeNumbers() = Prop.forAll("go-to-page", 5_000, { r ->
        val digits = r.pick("0", "1", "9", "00", " ", "-", "+", "a", "٣", "１", "\n", "2147483648", "999999999")
        val text = buildString { repeat(r.nextInt(0, 14)) { append(if (r.chance(0.8)) ('0' + r.nextInt(10)).toString() else digits) } }
        text to r.pick(1, 2, 7, 300, 50_000, r.nextInt(1, 1_000_000))
    }, shrink = { (t, n) -> Prop.shrinkString(t).map { it to n } }) { (text, pages) ->
        val got = GoToPage.parse(text, pages)
        val t = text.trim()
        val want = if (t.isNotEmpty() && t.all { it in '0'..'9' }) BigInteger(t).takeIf { it >= BigInteger.ONE && it <= pages.toBigInteger() }?.toInt() else null
        holds(got == want) { "parse('$text', $pages) = $got, expected $want" }
        val cleaned = GoToPage.clean(text)
        holds(cleaned.length <= GoToPage.MAX_DIGITS && cleaned.all { it in '0'..'9' }) { "clean('$text') = '$cleaned'" }
        GoToPage.parse(cleaned, pages)?.let { p -> holds(p in 1..pages) { "cleaned page $p" } }
    }

    /** Any document name gives a Save a copy / Share name that ends in .pdf, stays in its folder and has no broken characters. */
    @Test
    fun suggestedNamesAreSafeFileNames() = Prop.forAll("save-copy-name", 3_000, { r ->
        buildString { repeat(r.nextInt(0, 300)) { append(r.pick("a", ".", "/", "\\", "\u0000", " ", "..", "PDF", ".pdf", "é", emoji, "\n", "‮", ":")) } }
    }, shrink = Prop::shrinkString) { name ->
        val out = saveCopyName(name)
        holds(out.endsWith(".pdf", ignoreCase = true)) { "'$out'" }
        holds(out.none { it == '/' || it == '\\' || it == '\u0000' } && out != "." && out != "..") { "unsafe '$out'" }
        holds(out.removeSuffix(".pdf").removeSuffix(".PDF").any { it != '.' && !it.isWhitespace() }) { "empty base '$out'" }
        holds(!hasLoneSurrogate(out) && out.toByteArray(Charsets.UTF_8).size <= 255) { "bad name '$out'" }
    }
}
