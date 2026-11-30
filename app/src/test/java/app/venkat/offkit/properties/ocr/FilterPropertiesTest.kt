package app.venkat.offkit.properties.ocr

import app.venkat.offkit.engine.OcrEngineLoadException
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.ocr.OcrChar
import app.venkat.offkit.engine.ocr.OcrConfidenceFilter
import app.venkat.offkit.engine.ocr.OcrLine
import app.venkat.offkit.engine.ocr.OcrWord
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter
import app.venkat.offkit.engine.ocr.paddle.Decoded
import app.venkat.offkit.engine.ocr.paddle.PaddlePipeline
import app.venkat.offkit.feature.ocr.ExtractLimits
import app.venkat.offkit.feature.ocr.OcrText
import app.venkat.offkit.feature.ocr.capText
import app.venkat.offkit.feature.ocr.enhancedCannotRun
import org.junit.Test
import java.io.IOException
import java.util.Locale
import java.util.SplittableRandom

/** Properties of the confidence filters, marks, anchors, word confidence and the fallback rule (F1, A1, A2, E1, E2). */
class FilterPropertiesTest {
    private val pieces = listOf("form", "from", "farm", "then", "than", "docu-", "ment", "word,", "a", "42", "=", "—", "x1y2", "Ünïcode", "  ", "ab‐", "soft­", "lead")

    private fun lines(r: SplittableRandom): List<OcrLine> = List(r.between(0, 8)) {
        val lineConf = if (r.chance(0.5)) r.between(80.0, 100.0).toFloat() else r.between(0.0, 100.0).toFloat()
        val words = List(r.between(0, 6)) {
            val conf = when (r.nextInt(3)) { 0 -> r.between(0.0, 50.0); 1 -> r.between(40.0, 100.0); else -> r.pick(listOf(20.0, 40.0, 50.0, 90.0)) }.toFloat()
            OcrWord(r.pick(pieces), conf, lineConf)
        }
        OcrLine(words, newParagraph = r.chance(0.2))
    }

    private val shrinkLines: (List<OcrLine>) -> Sequence<List<OcrLine>> = { Prop.shrinkList(it) }

    private fun marked(text: String, marks: List<OcrMark>) = marks.map { text.substring(it.start, it.end) }

    @Test
    fun doubtfulWordsAreMarkedInKeptAndDroppedLines() = Prop.forAll(
        "full view marks every doubtful word of every line (F1); filtered view those of kept lines",
        gen = ::lines, shrink = shrinkLines,
    ) { ls ->
        val f = PaddleConfidenceFilter
        val full = f.fullMarked(ls)
        val wantFull = ls.flatMap { l -> l.words.filter { it.text.isNotBlank() && f.isDoubtful(it) }.map { it.text.trim() } }
        ensure(marked(full.text, full.marks) == wantFull) { "full marks ${marked(full.text, full.marks)}, want $wantFull" }
        val filtered = f.filteredMarked(ls)
        val wantKept = ls.flatMap { l -> f.keptWords(l).filter { f.isDoubtful(it) }.map { it.text.trim() } }
        ensure(marked(filtered.text, filtered.marks) == wantKept) { "filtered marks ${marked(filtered.text, filtered.marks)}, want $wantKept" }
        ensure(full.marks.all { it.kind == OcrMarkKind.DOUBTFUL } && filtered.marks.all { it.kind == OcrMarkKind.DOUBTFUL }) { "kind" }
        ensure(full.text == f.fullText(ls) && filtered.text == f.filteredText(ls)) { "marked text differs from plain text" }
    }

    @Test
    fun anchorsComeOnlyFromClearKeptWordsAndNeverFromAHyphenTail() = Prop.forAll(
        "anchorWords: kept, confident, letters-only, 4..64, distinct, never the first word after a hyphenated line end",
        gen = ::lines, shrink = shrinkLines,
    ) { ls ->
        val f = PaddleConfidenceFilter
        val anchors = f.anchorWords(ls)
        val allowed = HashSet<String>()
        var afterHyphen = false
        for (l in ls) {
            val nonBlank = l.words.filter { it.text.isNotBlank() }
            if (nonBlank.isEmpty()) continue
            val tail = afterHyphen
            afterHyphen = nonBlank.last().text.trim().last() in "-‐­"
            for ((i, w) in f.keptWords(l).withIndex()) {
                if (i == 0 && tail) continue
                val t = w.text.trim()
                if (t.length in f.MIN_ANCHOR_LENGTH..OcrLimits.MAX_ANCHOR_UNITS && w.confidence >= f.ANCHOR_WORD_CONFIDENCE &&
                    !f.isDoubtful(w) && f.isLettersOnly(t)
                ) allowed += t
            }
        }
        ensure(anchors.all { it in allowed }) { "anchors ${anchors - allowed} are not clear kept words" }
        ensure(anchors.map { it.lowercase(Locale.ROOT) }.toSet().size == anchors.size) { "anchors repeat: $anchors" }
        ensure(anchors.size <= OcrLimits.MAX_ANCHORS) { "too many anchors" }
        ensure(allowed.map { it.lowercase(Locale.ROOT) }.toSet() == anchors.map { it.lowercase(Locale.ROOT) }.toSet()) {
            "missing anchors: allowed $allowed, got $anchors"
        }
    }

    @Test
    fun standardFilterIsMonotoneInConfidenceAndNeverDropsClearText() = Prop.forAll(
        "OcrConfidenceFilter.keptWords: raising one word's confidence keeps every word kept before; clear words of a line with clear text stay",
        gen = { r -> lines(r).filter { it.words.isNotEmpty() }.ifEmpty { listOf(OcrLine(listOf(OcrWord("form", 10f)))) } to r.nextLong() },
        show = { (ls, s) -> "seed=$s lines=$ls" },
    ) { (ls, seed) ->
        val r = SplittableRandom(seed)
        for (l in ls) {
            val nonBlank = l.words.filter { it.text.isNotBlank() }
            val kept = OcrConfidenceFilter.keptWords(l)
            val clear = nonBlank.filter { it.confidence >= OcrConfidenceFilter.MIN_WORD_CONFIDENCE }
            if (clear.any { w -> w.text.any { it.isLetterOrDigit() } }) {
                ensure(kept.containsAll(clear)) { "clear words ${clear - kept.toSet()} dropped from $l" }
            }
            if (l.words.isEmpty()) continue
            val i = r.nextInt(l.words.size)
            val raised = l.copy(words = l.words.toMutableList().also { it[i] = it[i].copy(confidence = it[i].confidence + r.between(0.0, 60.0).toFloat()) })
            val keptIdx = l.words.indices.filter { j -> kept.any { it === l.words[j] } }
            val keptAfter = OcrConfidenceFilter.keptWords(raised)
            val afterIdx = raised.words.indices.filter { j -> keptAfter.any { it === raised.words[j] } }
            ensure(afterIdx.containsAll(keptIdx)) { "raising word $i dropped ${keptIdx - afterIdx.toSet()} in $l" }
        }
    }

    @Test
    fun wordConfidenceCountsLettersAndDigitsOnly() = Prop.forAll(
        "addWords: a word's confidence is its lowest letter or digit probability (FR-8), punctuation ignored",
        gen = { r ->
            List(r.between(1, 20)) {
                val c = if (r.chance(0.15)) " " else r.pick(listOf("a", "b", "7", ",", ".", "-", "é", "\""))
                OcrChar(c, r.nextDouble().toFloat(), emptyList(), it)
            }
        },
        shrink = { Prop.shrinkList(it) },
    ) { chars ->
        val d = Decoded(chars.joinToString("") { it.text }, FloatArray(chars.size) { chars[it].probability }, chars, steps = 0)
        val out = ArrayList<OcrWord>()
        PaddlePipeline.addWords(d, out)
        val groups = ArrayList<List<OcrChar>>()
        var cur = ArrayList<OcrChar>()
        for (c in chars) if (c.text == " ") { if (cur.isNotEmpty()) groups += cur; cur = ArrayList() } else cur += c
        if (cur.isNotEmpty()) groups += cur
        ensure(out.map { it.text } == groups.map { g -> g.joinToString("") { it.text } }) { "words ${out.map { it.text }}" }
        for ((w, g) in out.zip(groups)) {
            val counted = g.filter { c -> c.text.any { it.isLetterOrDigit() } }.ifEmpty { g }
            ensure(w.confidence == counted.minOf { it.probability } * 100) { "'${w.text}' confidence ${w.confidence}" }
        }
    }

    @Test
    fun theDottedUnderlineNoteNeedsADoubtfulMarkInsideThePreview() = Prop.forAll(
        "OcrText.hasMarks iff some doubtful mark ends within the shown (capped) part of its page (FR-8)", cases = 300,
        gen = { r ->
            val pages = List(r.between(0, 3)) { if (r.chance(0.3)) "x".repeat(ExtractLimits.PREVIEW_PAGE_CHARS + r.between(-3, 40)) else "word ".repeat(r.between(0, 5)) }
            val marks = pages.map { p ->
                List(r.between(0, 3)) {
                    val s = r.nextInt(p.length + 1); val e = (s + r.between(1, 6)).coerceAtMost(p.length)
                    OcrMark(s, maxOf(e, s), if (r.chance(0.7)) OcrMarkKind.DOUBTFUL else OcrMarkKind.CORRECTED, original = "zz")
                }
            }
            pages to marks
        },
        show = { (p, m) -> "pageLengths=${p.map { it.length }} marks=$m" },
    ) { (pages, marks) ->
        val want = marks.withIndex().any { (i, ms) ->
            ms.any { it.kind == OcrMarkKind.DOUBTFUL && it.end <= capText(pages[i], ExtractLimits.PREVIEW_PAGE_CHARS).length }
        }
        ensure(OcrText(pages, marks).hasMarks == want) { "hasMarks ${!want}, expected $want" }
    }

    @Test
    fun onlyALoadFailureOrAnEngineDeathOffersTheOtherEngine() = Prop.forAll(
        "enhancedCannotRun iff EngineCrashed, NotImplemented, or Io whose own cause is an OcrEngineLoadException (FR-5)",
        gen = { r ->
            val fixed = listOf(
                PdfError.Encrypted, PdfError.WrongPassword, PdfError.Corrupt, PdfError.UnsupportedImage, PdfError.OutOfMemory,
                PdfError.ImageTooLarge, PdfError.Cancelled, PdfError.NotImplemented, PdfError.EngineCrashed, PdfError.EngineUnavailable,
                PdfError.TimedOut,
            )
            if (r.chance(0.3)) r.pick(fixed) else {
                val inner: Throwable = when (r.nextInt(6)) {
                    0 -> OcrEngineLoadException("load")
                    1 -> UnsatisfiedLinkError("OcrEngineLoadException")
                    2 -> UnsupportedOperationException("x")
                    3 -> java.nio.ReadOnlyBufferException()
                    4 -> IOException("wrapped", OcrEngineLoadException("deep"))
                    else -> NoClassDefFoundError("ai/onnxruntime/OrtEnvironment")
                }
                PdfError.Io(inner)
            }
        },
    ) { e ->
        val want = e == PdfError.EngineCrashed || e == PdfError.NotImplemented || (e is PdfError.Io && e.cause is OcrEngineLoadException)
        ensure(enhancedCannotRun(e) == want) { "enhancedCannotRun($e) = ${!want}" }
    }
}
