package app.venkat.offkit.engine.ocr.paddle

import app.venkat.offkit.engine.ocr.OcrAlternative
import app.venkat.offkit.engine.ocr.OcrWord
import org.junit.Assert.assertEquals
import org.junit.Test

/** Per-character data from [CtcDecoder] and per-word confidence in [PaddlePipeline.addWords]. */
class PaddleCharDataTest {
    private val labels = CtcDecoder.labels(listOf("a", "b", "c"))   // 0 blank, 1 a, 2 b, 3 c, 4 space

    private fun block(vararg steps: FloatArray): FloatArray = steps.reduce { x, y -> x + y }

    private fun alt(vararg pairs: Pair<String, Float>) = pairs.map { OcrAlternative(it.first, it.second) }

    @Test
    fun eachEmittedCharacterKeepsItsProbabilityAndTopThreeAlternatives() {
        val data = block(
            floatArrayOf(.1f, .6f, .2f, .05f, .05f),   // a
            floatArrayOf(.1f, .7f, .1f, .05f, .05f),   // a repeated: not emitted, first step's data kept
            floatArrayOf(.9f, .05f, .03f, .01f, .01f), // blank
            floatArrayOf(.2f, .5f, .1f, .15f, .05f),   // a again after a blank: emitted
            floatArrayOf(.1f, .1f, .1f, .1f, .6f),     // space
            floatArrayOf(0f, .3f, 0f, .4f, .3f),       // c
        )
        val d = CtcDecoder.decode(data, 0, 6, 5, labels)
        assertEquals("aa c", d.text)
        assertEquals(listOf(.6f, .5f, .6f, .4f), d.probs.toList())
        assertEquals((.6 + .5 + .6 + .4) / 4, d.score, 1e-6)   // line score as before
        assertEquals(listOf("a", "a", " ", "c"), d.chars.map { it.text })
        assertEquals(d.probs.toList(), d.chars.map { it.probability })
        // Highest first, the blank and the character itself never; ties: the lower index first.
        assertEquals(alt("b" to .2f, "c" to .05f, " " to .05f), d.chars[0].alternatives)
        assertEquals(alt("c" to .15f, "b" to .1f, " " to .05f), d.chars[1].alternatives)
        assertEquals(alt("a" to .1f, "b" to .1f, "c" to .1f), d.chars[2].alternatives)
        assertEquals(alt("a" to .3f, " " to .3f, "b" to 0f), d.chars[3].alternatives)
    }

    @Test
    fun classesPastTheLabelsAreNeverAlternativesAndOffsetsAreHonoured() {
        val pad = FloatArray(6) { 9f }   // a step of another crop before this one
        val data = pad + floatArrayOf(0f, .5f, .1f, 0f, 0f, .4f) + floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f)
        val d = CtcDecoder.decode(data, 6, 2, 6, labels)
        assertEquals("a", d.text)
        assertEquals(alt("b" to .1f, "c" to 0f, " " to 0f), d.chars.single().alternatives)
        // Fewer classes than alternatives wanted: only what exists.
        val small = CtcDecoder.labels(listOf("a"))   // blank, a, space
        val e = CtcDecoder.decode(floatArrayOf(.1f, .8f, .1f), 0, 1, 3, small)
        assertEquals(alt(" " to .1f), e.chars.single().alternatives)
        assertEquals(0, CtcDecoder.decode(floatArrayOf(1f, 0f, 0f), 0, 1, 3, small).chars.size)
    }

    @Test
    fun aWordsConfidenceIsItsLowestCharacterAndTheLineScoreIsKept() {
        val data = block(
            floatArrayOf(.1f, .6f, .2f, .05f, .05f),
            floatArrayOf(.9f, .05f, .03f, .01f, .01f),
            floatArrayOf(.2f, .5f, .1f, .15f, .05f),
            floatArrayOf(.1f, .1f, .1f, .1f, .6f),
            floatArrayOf(.1f, .1f, .1f, .1f, .6f),   // a second space step right after: a repeat, dropped
            floatArrayOf(0f, .3f, 0f, .4f, .3f),
        )
        val d = CtcDecoder.decode(data, 0, 6, 5, labels)
        val words = ArrayList<OcrWord>().also { PaddlePipeline.addWords(d, it) }
        assertEquals(listOf("aa", "c"), words.map { it.text })
        assertEquals(listOf(50f, 40f), words.map { it.confidence })
        for (w in words) assertEquals(52.5f, w.lineConfidence, 1e-4f)
        assertEquals(listOf(listOf(.6f, .5f), listOf(.4f)), words.map { w -> w.chars.map { it.probability } })
    }

    @Test
    fun spacesAtTheEdgesAndInARowGiveNoEmptyWords() {
        // " a  b ": blanks between the two middle spaces so both are emitted.
        fun step(c: Int, p: Float = .9f) = FloatArray(5) { if (it == c) p else (1 - p) / 4 }
        val seq = listOf(4, 1, 4, 0, 4, 2, 4)
        val d = CtcDecoder.decode(block(*seq.map { step(it) }.toTypedArray()), 0, seq.size, 5, labels)
        assertEquals(" a  b ", d.text)
        val words = ArrayList<OcrWord>().also { PaddlePipeline.addWords(d, it) }
        assertEquals(d.text.split(' ').filter { it.isNotEmpty() }, words.map { it.text })
        // A hand-built Decoded without character data: the line score for every word, as before.
        val plain = ArrayList<OcrWord>().also { PaddlePipeline.addWords(Decoded("x y", floatArrayOf(.8f, .8f, .8f)), it) }
        assertEquals(listOf(OcrWord("x", 80f, 80f), OcrWord("y", 80f, 80f)), plain)
    }
}
