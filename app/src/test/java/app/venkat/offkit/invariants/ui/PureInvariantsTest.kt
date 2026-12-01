package app.venkat.offkit.invariants.ui

import app.venkat.offkit.feature.ocr.capText
import app.venkat.offkit.feature.reader.SearchHit
import app.venkat.offkit.feature.reader.SearchMath
import app.venkat.offkit.feature.reader.SearchResults
import app.venkat.offkit.ui.reader.ZoomMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Invariants of docs/invariants/ui-feature.md settled by running the REAL code over a whole
 * finite domain (PROVED (exhaustive)) or demonstrating a counterexample (ignored tests).
 */
class PureInvariantsTest {
    private fun cpString(cp: Int): String = String(Character.toChars(cp))

    /** I2-15: fold keeps the UTF-16 length of every code point and every lone surrogate. */
    @Test
    fun i2_15_foldKeepsLengthOfEveryCodePoint() {
        for (cp in 0..Character.MAX_CODE_POINT) {
            val s = cpString(cp) // lone surrogates (D800-DFFF) are single chars here
            val f = SearchMath.fold(s)
            if (f.length != s.length) fail("U+%04X: length %d -> %d".format(cp, s.length, f.length))
        }
    }

    /**
     * I2-15 (concatenation): fold works code point by code point, so for any a, b where a does
     * not end with a high surrogate (no pair is split), fold(a + b) == fold(a) + fold(b). Checked
     * over every pair of a small alphabet that holds every class (ASCII, cased BMP, supplementary
     * cased, lone high, lone low, the dotted capital I).
     */
    @Test
    fun i2_15_foldIsHomomorphicAwayFromPairs() {
        val alphabet = listOf("a", "Z", "İ", "Σ", "ß", cpString(0x10400), cpString(0x1E900), "\uD800", "\uDC00", " ")
        for (a in alphabet) for (b in alphabet) for (c in alphabet) {
            val left = a + b
            if (Character.isHighSurrogate(left.last())) continue
            assertEquals("'$left' + '$c'", SearchMath.fold(left) + SearchMath.fold(c), SearchMath.fold(left + c))
        }
    }

    /**
     * I2-16: fold is idempotent on every code point, i.e. a query typed in folded form
     * (fold(q) == q) finds text that folds to it. Exhaustive over all code points.
     */
    @Test
    fun i2_16_foldIsIdempotent() {
        val bad = ArrayList<String>()
        for (cp in 0..Character.MAX_CODE_POINT) {
            val f = SearchMath.fold(cpString(cp))
            if (SearchMath.fold(f) != f) bad += "U+%04X".format(cp)
        }
        assertTrue("not idempotent: $bad", bad.isEmpty())
    }

    /** I2-17: scanOrder(start, n) is a permutation of 0 until n, starting at the clamped start. */
    @Test
    fun i2_17_scanOrderIsAPermutation() {
        val starts = (-3..203).toList() + listOf(Int.MIN_VALUE, Int.MAX_VALUE)
        for (n in 0..200) for (start in starts) {
            val order = SearchMath.scanOrder(start, n)
            assertEquals("n=$n start=$start", (0 until n).toList(), order.sorted())
            if (n > 0) assertEquals(start.coerceIn(0, n - 1), order[0])
        }
    }

    /**
     * I2-19: whatever order the pages are scanned in (each once, hits of a page in increasing
     * start as find() returns them), SearchResults.hits stays strictly sorted and hitsOn(page)
     * returns exactly that page's hits. All 720 orders of 6 pages, each with 0, 1 or 2 hits.
     */
    @Test
    fun i2_19_addPageKeepsHitsSortedForEveryScanOrder() {
        val q = SearchMath.parse("x")!!
        val perPage = (0 until 6).associateWith { p -> List(p % 3) { k -> SearchHit(p, 3 * k, 3 * k + 1) } }
        fun perms(xs: List<Int>): List<List<Int>> =
            if (xs.isEmpty()) listOf(emptyList()) else xs.flatMap { x -> perms(xs - x).map { listOf(x) + it } }
        for (order in perms((0 until 6).toList())) {
            val r = SearchResults(q)
            for (p in order) {
                r.addPage(perPage.getValue(p))
                for (i in 1 until r.hits.size) assertTrue("order $order: ${r.hits}", r.hits[i - 1] < r.hits[i])
            }
            for (p in 0 until 6) assertEquals("order $order page $p", perPage.getValue(p), r.hitsOn(p))
        }
    }

    /**
     * I2-24: capText(s, max): a prefix of s, at most max(0, max) chars, at least max - 1 when
     * cut, and never ending between the halves of a surrogate pair it cut. Exhaustive over all
     * strings of length <= 6 over {a, high, low} and max in -2..7.
     */
    @Test
    fun i2_24_capTextExhaustive() {
        val alphabet = charArrayOf('a', '\uD800', '\uDC00')
        fun all(len: Int): List<String> =
            if (len == 0) listOf("") else all(len - 1).flatMap { p -> alphabet.map { p + it } }
        for (len in 0..6) for (s in all(len)) for (max in -2..7) {
            val r = capText(s, max)
            assertTrue(s.startsWith(r))
            if (s.length <= max) { assertEquals(s, r); continue }
            val m = max.coerceAtLeast(0)
            assertTrue("'$s' $max -> ${r.length}", r.length <= m && r.length >= m - 1)
            if (r.isNotEmpty() && r.length < s.length) {
                assertFalse("split pair: '$s' $max", Character.isHighSurrogate(r.last()) && Character.isLowSurrogate(s[r.length]))
            }
        }
    }

    /** I2-10: the out-of-domain witness of the SMT script, run on the real code (documents the domain bound). */
    @Test
    fun i2_10_stepWrapsOnlyAbove2pow30() {
        assertTrue(SearchMath.step(1_317_555_636, 1_270_279_245, forward = false) < 0)
        for (size in 1..300) for (cur in -2..size + 1) for (fwd in listOf(true, false)) {
            assertTrue(SearchMath.step(size, cur, fwd) in 0 until size)
        }
    }

    /**
     * I2-03: the list measured at listHeight(h, s) and drawn s times larger reaches the bottom of
     * the viewport. The two cases were counterexamples before the fix (17 * 3.5882351f < 61).
     */
    @Test
    fun i2_03_scaledListFillsViewport() {
        val cases = listOf(61 to 3.5882351398468017578125f, 32800 to 2.0017087459564208984375f)
        for ((h, s) in cases) {
            val lh = ZoomMath.listHeight(h, s)
            assertTrue("h=$h s=$s listHeight=$lh drawn=${lh * s} (exact ${lh.toBigDecimal() * s.toBigDecimal()})", lh * s >= h)
            assertTrue("exact: h=$h s=$s", lh.toBigDecimal() * s.toBigDecimal() >= h.toBigDecimal())
            // least such height: one row less would fall short (not over-measured)
            assertTrue("minimal: h=$h s=$s", lh == 1 || (lh - 1).toBigDecimal() * s.toBigDecimal() < h.toBigDecimal())
        }
    }
}
