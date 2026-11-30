package app.venkat.offkit.properties.ocr

import app.venkat.offkit.engine.ocr.paddle.ReadingOrder
import app.venkat.offkit.engine.ocr.paddle.TextBox
import org.junit.Test
import java.util.SplittableRandom

/** Properties of paragraph breaks in one column (PA3 4cfee4b, PD-6 7365839, F2 71b9ff8). */
class ParagraphPropertiesTest {
    private fun rect(x0: Double, y0: Double, x1: Double, y1: Double) = TextBox(doubleArrayOf(x0, y0, x1, y0, x1, y1, x0, y1), 0.9)

    /** One line of a column: [boxes] words, [height] tall, from [top]. */
    internal data class Line(val top: Double, val height: Double, val words: Int)

    internal data class Column(val lines: List<Line>, val special: Int, val kind: String) {
        override fun toString() = "Column(kind=$kind, special=$special, lines=$lines)"
    }

    /** Boxes of [c]: a body line is [Line.words] boxes across 50..1050 with 12 px gaps; a one-word line spans it all. */
    private fun boxes(c: Column): Pair<List<TextBox>, List<List<Int>>> {
        val out = ArrayList<TextBox>()
        val rows = ArrayList<List<Int>>()
        for (l in c.lines) {
            val w = (1000.0 - 12.0 * (l.words - 1)) / l.words
            val row = ArrayList<Int>()
            for (k in 0 until l.words) {
                val x = 50 + k * (w + 12)
                row += out.size
                out += rect(x, l.top, x + w, l.top + l.height)
            }
            rows += row
        }
        return out to rows
    }

    /** Evenly spaced body lines (height 38..42, gap [gap]); line [special] is replaced by one of [height] (same gap). */
    private fun column(r: SplittableRandom, n: Int, special: Int, specialHeight: Double, specialWords: Int, kind: String): Column {
        val gap = r.between(8.0, 14.0)
        val lines = ArrayList<Line>()
        var y = 100.0
        for (i in 0 until n) {
            val h = if (i == special) specialHeight else r.between(38.0, 42.0)
            lines += Line(y, h, if (i == special) specialWords else r.between(2, 5))
            y += h + gap
        }
        return Column(lines, special, kind)
    }

    private fun starts(c: Column): BooleanArray {
        val (bs, _) = boxes(c)
        val rows = ReadingOrder.order(bs).flatten()
        val want = boxes(c).second
        ensure(rows == want) { "rows $rows, expected one row per line $want" }
        return ReadingOrder.paragraphStarts(bs, rows)
    }

    @Test
    fun evenlySpacedLinesOfOneColumnAreOneParagraph() = Prop.forAll(
        "a column of evenly spaced body lines has no paragraph break after its first line (PA3)",
        gen = { r -> column(r, r.between(2, 30), -1, 0.0, 0, "body") },
    ) { c ->
        val s = starts(c)
        ensure((1 until s.size).none { s[it] }) { "breaks at ${s.indices.filter { s[it] }}" }
    }

    @Test
    fun aFullWidthHeadingStartsAParagraphAndSoDoesTheBodyAfterIt() = Prop.forAll(
        "a full-width heading 1.6..2.4x the body height, at the same gap: a break before it (if not first) and after it (PD-6)",
        gen = { r -> val n = r.between(3, 20); column(r, n, r.nextInt(n - 1), r.between(1.6, 2.4) * 40, 1, "heading") },
    ) { c ->
        val s = starts(c)
        if (c.special > 0) ensure(s[c.special]) { "no break before the heading; breaks at ${s.indices.filter { s[it] }}" }
        ensure(s[c.special + 1]) { "no break after the heading; breaks at ${s.indices.filter { s[it] }}" }
    }

    @Test
    fun aSingleBoxLineUnderTheLoneBoxRatioBreaksNothing() = Prop.forAll(
        "one full-width single-box line up to 1.4x the shortest body line (a superscript or handwriting) adds no break (F2)",
        gen = { r -> val n = r.between(3, 20); column(r, n, r.between(1, n - 1), r.between(1.0, 1.4) * 38, 1, "lone") },
    ) { c ->
        val s = starts(c)
        ensure((1 until s.size).none { s[it] }) { "breaks at ${s.indices.filter { s[it] }}" }
    }
}
