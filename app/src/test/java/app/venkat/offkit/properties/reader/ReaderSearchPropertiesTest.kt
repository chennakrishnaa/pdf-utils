package app.venkat.offkit.properties.reader

import app.venkat.offkit.TestPageTexts
import app.venkat.offkit.core.ReaderText
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.feature.reader.SearchHit
import app.venkat.offkit.feature.reader.SearchMath
import app.venkat.offkit.feature.reader.SearchResults
import app.venkat.offkit.feature.reader.scanPages
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Test
import java.util.SplittableRandom
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** Properties of reader search: matching against a naive oracle, result bookkeeping, scan order, cancellation. */
class ReaderSearchPropertiesTest {
    private val emoji = String(Character.toChars(0x1F600))
    private val deseretUpper = String(Character.toChars(0x10400))
    private val deseretLower = String(Character.toChars(0x10428))
    private val units = listOf("a", "A", "b", "B", " ", " ", "\t", " ", "é", "É", "Σ", "σ", "ς", "İ", "i", "ß", emoji, deseretUpper, deseretLower)

    private fun line(r: SplittableRandom) = buildString { repeat(r.nextInt(1, 12)) { append(units[r.nextInt(units.size)]) } }
    private fun page(r: SplittableRandom) = List(r.nextInt(1, 5)) { line(r) }

    private fun query(r: SplittableRandom, lines: List<String>): String {
        val all = lines.joinToString("")
        return if (all.isNotEmpty() && r.chance(0.6)) {
            val s = r.nextInt(all.length)
            all.substring(s, r.nextInt(s, minOf(all.length, s + 6)) + 1)
        } else {
            buildString { repeat(r.nextInt(1, 4)) { append(units[r.nextInt(units.size)]) } }
        }
    }

    /** Independent oracle: fold per code point, then try every start left to right, greedily and without overlap. */
    private fun oracle(lines: List<String>, q: String): List<Pair<Int, Int>> {
        fun fold(s: String) = buildString { s.codePoints().forEach { appendCodePoint(Character.toLowerCase(Character.toUpperCase(it))) } }
        fun space(c: Char) = Character.isWhitespace(c) || Character.isSpaceChar(c)
        val words = fold(q).split(Regex("[\\s\\p{Zs}]+")).filter { it.isNotEmpty() }.filter { w -> w.any { !space(it) } }
        if (words.isEmpty()) return emptyList()
        val t = fold(lines.joinToString(""))
        val breaks = HashSet<Int>()
        var at = 0
        for (l in lines) { if (at in 1 until t.length) breaks += at; at += l.length }
        fun matchFrom(start: Int): Int {
            var p = start
            for ((k, w) in words.withIndex()) {
                if (k > 0) {
                    val g = p
                    while (p < t.length && space(t[p])) p++
                    if (p == g && p !in breaks) return -1
                }
                if (!t.startsWith(w, p)) return -1
                if ((1 until w.length).any { (p + it) in breaks }) return -1
                p += w.length
            }
            if (p < t.length && t[p].isLowSurrogate() && t[p - 1].isHighSurrogate()) return -1
            return p
        }
        val out = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i < t.length) {
            val inside = i > 0 && t[i].isLowSurrogate() && t[i - 1].isHighSurrogate()
            val e = if (inside) -1 else matchFrom(i)
            if (e > 0) { out += i to e; i = e } else i++
        }
        return out
    }

    @Test
    fun hitsEqualANaiveOracleAndAreOrderedDisjointAndWhole() = Prop.forAll(
        "search-oracle", 3_000,
        gen = { r -> page(r).let { it to query(r, it) } },
        shrink = { (lines, q) ->
            Prop.shrinkList(lines).filter { it.isNotEmpty() }.map { it to q } +
                Prop.shrinkString(q).filter { it.isNotEmpty() }.map { lines to it }
        },
    ) { (lines, q) ->
        val parsed = SearchMath.parse(q)
        val want = oracle(lines, q)
        if (parsed == null) {
            holds(q.isBlank() || want.isEmpty()) { "query '$q' refused but the oracle finds $want" }
            return@forAll
        }
        val t = TestPageTexts.grid(*lines.toTypedArray())
        val got = SearchMath.find(t.text, SearchMath.lineStarts(t), parsed, 3).map { it.start to it.endExclusive }
        holds(got == want) { "query '$q' in $lines: got $got, oracle $want" }
        val text = t.text
        for ((s, e) in got) {
            holds(!(s > 0 && text[s].isLowSurrogate() && text[s - 1].isHighSurrogate())) { "hit $s..$e starts inside a pair" }
            holds(!(e < text.length && text[e].isLowSurrogate() && text[e - 1].isHighSurrogate())) { "hit $s..$e ends inside a pair" }
        }
        holds(got.zipWithNext().all { (a, b) -> a.second <= b.first }) { "hits overlap or are out of order: $got" }
    }

    @Test
    fun resultsStayInDocumentOrderWhateverOrderPagesArriveIn() = Prop.forAll("search-results-order", 1_000, { r ->
        val n = r.nextInt(1, 40)
        val perPage = List(n) { p -> List(r.nextInt(0, 4)) { k -> SearchHit(p, k * 3, k * 3 + 2) } }
        perPage to SearchMath.scanOrder(r.nextInt(-3, n + 3), n)
    }) { (perPage, order) ->
        holds(order.sorted() == perPage.indices.toList()) { "scan order $order is not a permutation" }
        val res = SearchResults(SearchMath.parse("x")!!)
        for (p in order) res.addPage(perPage[p])
        holds(res.hits == perPage.flatten()) { "hits ${res.hits}" }
        for (p in perPage.indices) holds(res.hitsOn(p) == perPage[p]) { "hitsOn($p)" }
        for (size in 0..5) for (cur in -1..size) {
            val s = SearchMath.step(size, cur, true)
            holds(if (size == 0) s == -1 else s in 0 until size) { "step($size, $cur)" }
        }
    }

    private data class ScanCase(val pages: List<List<String>?>, val query: String, val start: Int, val cancelAt: Int, val nearMask: Long)

    private fun scanCase(r: SplittableRandom): ScanCase {
        val pages = List(r.nextInt(1, 12)) { if (r.chance(0.15)) null else List(r.nextInt(1, 4)) { buildString { repeat(r.nextInt(1, 10)) { append(r.pick("a", "b", " ", "A")) } } } }
        return ScanCase(pages, r.pick("a", "ab", "b a", "A b"), r.nextInt(pages.size), if (r.chance(0.3)) Int.MAX_VALUE else r.nextInt(0, 60), r.nextLong())
    }

    private fun runScan(c: ScanCase, compute: CoroutineContext, observe: (SearchResults, String) -> Unit): SearchResults = runBlocking {
        val q = SearchMath.parse(c.query)!!
        val res = SearchResults(q)
        var calls = 0
        lateinit var job: Job
        fun tick(where: String) {
            observe(res, where)
            if (++calls == c.cancelAt) job.cancel()
        }
        job = launch(start = CoroutineStart.LAZY) {
            scanPages(
                SearchMath.scanOrder(c.start, c.pages.size), res,
                textOf = { p -> tick("textOf"); yield(); c.pages[p]?.let { ReaderText.Ok(TestPageTexts.grid(*it.toTypedArray())) } ?: ReaderText.Err(PdfError.Corrupt) },
                awaitTurn = { tick("awaitTurn"); yield() },
                near = { p -> tick("near"); (c.nearMask ushr (p + calls) % 60) and 1L == 1L },
                publish = { tick("publish") },
                reveal = { _, _ -> tick("reveal") },
                compute = compute,
            )
        }
        job.join()
        observe(res, "end")
        res
    }

    /**
     * Any scan, cancelled at any callback or not at all: at every point the caller can observe,
     * the hits are in document order, are exactly the oracle's hits of whole pages, and a current
     * hit exists as soon as any hit does (V1, `a179c55`); unreadable pages are counted once.
     */
    @Test
    fun aScanCancelledAnywhereLeavesConsistentResults() = Prop.forAll("search-scan-cancel", 600, ::scanCase) { c ->
        val perPage = c.pages.mapIndexed { p, lines -> lines?.let { oracle(it, c.query).map { (s, e) -> SearchHit(p, s, e) } } ?: emptyList() }
        val order = SearchMath.scanOrder(c.start, c.pages.size)
        holds(order.first() == c.start) { "scan does not start at the visible page" }
        val res = runScan(c, EmptyCoroutineContext) { res, where ->
            holds(res.hits == res.hits.sorted()) { "$where: hits out of order ${res.hits}" }
            holds(res.hits.isEmpty() || (res.current != null && res.current in res.hits)) { "$where: hits ${res.hits} but current ${res.current}" }
            val pagesSeen = res.hits.map { it.page }.toSet()
            holds(pagesSeen.all { res.hitsOn(it) == perPage[it] }) { "$where: a page's hits are partial: ${res.hits}" }
            holds(res.rects.keys.all { it in pagesSeen }) { "$where: rects for a page without hits ${res.rects.keys}" }
        }
        if (c.cancelAt == Int.MAX_VALUE) {
            holds(res.hits == perPage.flatten()) { "complete scan: ${res.hits} vs ${perPage.flatten()}" }
            holds(res.skipped == c.pages.count { it == null }) { "skipped ${res.skipped}" }
            holds(res.current == order.flatMap { perPage[it] }.firstOrNull()) { "current ${res.current} is not the first hit from the start page" }
            holds(!res.scanning) { "still scanning" }
        }
    }

    /** V1 (K7-6): matching off the caller's thread gives the same results as inline. */
    @Test
    fun matchingOnTheComputeDispatcherGivesTheSameResultsAsInline() = Prop.forAll("search-compute-metamorphic", 300, { r -> scanCase(r).copy(cancelAt = Int.MAX_VALUE, nearMask = 0) }) { c ->
        val inline = runScan(c, EmptyCoroutineContext) { _, _ -> }
        val off = runScan(c, Dispatchers.Default) { _, _ -> }
        holds(inline.state() == off.state()) { "inline ${inline.state()} vs compute ${off.state()}" }
    }
}
