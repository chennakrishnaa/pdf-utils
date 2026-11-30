package app.venkat.offkit.engine.ocr.paddle

import app.venkat.offkit.engine.CtcEvidence
import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.OcrLimits
import app.venkat.offkit.engine.ocr.OcrChar
import app.venkat.offkit.engine.ocr.OcrLine
import app.venkat.offkit.engine.ocr.PaddleConfidenceFilter
import app.venkat.offkit.engine.ocr.OcrWord
import kotlin.math.max
import kotlin.math.min

/**
 * PP-OCRv5 text detection + recognition in plain Kotlin around two model calls ([det], [rec]),
 * a port of the measured Python prototype (`paddle_min.py` with det long side 1600, oriented
 * boxes, XY-cut reading order). [dictionary] is the recognition model's character list (436
 * entries for the English model); its labels are blank, the entries, then a space.
 *
 * Steps: scale the page so its long side is at most [DET_LONG_SIDE] (never up, both sides
 * rounded half-to-even to multiples of 32, Pillow-compatible bilinear), detect, post-process
 * ([DbPostProcessor]), sample each box at height 48 from the full page ([BoxSampler]), recognise
 * in batches of [REC_BATCH] sorted by width ([CtcDecoder]), order ([ReadingOrder]).
 *
 * Not thread-safe per call; holds no state between calls. The inference objects are called
 * from the calling thread.
 */
class PaddlePipeline(
    private val det: PaddleInference,
    private val rec: PaddleInference,
    dictionary: List<String>,
) {
    private val labels = CtcDecoder.labels(dictionary)

    /**
     * Text lines of the 8-bit gray page [gray] (`width * height` bytes, rows top to bottom,
     * 0 black, 255 white) in reading order. Each line is one text row; its words are the row's
     * text split on spaces; every word carries its own confidence (lowest character probability
     * x 100), its box's recognition score (mean character probability) x 100 as
     * [OcrWord.lineConfidence], and its characters with their alternatives ([addWords]). `newParagraph` marks a line
     * after a real vertical gap or a column change ([ReadingOrder.paragraphStarts], measured
     * between the rows that have text). Rows with no text are left out.
     *
     * When [job] is cancelled (checked around each model call and inside long loops) this
     * returns an empty list quickly. Exceptions from the inference objects propagate.
     */
    fun recognize(gray: ByteArray, width: Int, height: Int, job: JobControl): List<OcrLine> {
        require(width > 0 && height > 0 && gray.size >= width.toLong() * height) { "bad page size" }
        val cancelled = { job.isCancelled() }
        if (cancelled()) return emptyList()
        val boxes = detect(gray, width, height, cancelled) ?: return emptyList()
        if (boxes.isEmpty()) return emptyList()
        val texts = recognizeBoxes(gray, width, height, boxes, cancelled) ?: return emptyList()
        val blocks = ReadingOrder.order(boxes, cancelled)
        if (cancelled()) return emptyList()
        val rows = ArrayList<List<Int>>()
        val lineWords = ArrayList<List<OcrWord>>()
        for (row in blocks.flatten()) {
            val words = ArrayList<OcrWord>()
            for (i in row) addWords(texts[i], words)
            if (words.isEmpty()) continue
            rows.add(row)
            lineWords.add(words)
        }
        val starts = ReadingOrder.paragraphStarts(boxes, rows)
        val out = ArrayList<OcrLine>(rows.size)
        for (k in rows.indices) out.add(OcrLine(lineWords[k], newParagraph = starts[k]))
        return out
    }

    /** Detection boxes in page pixels, or null when cancelled. */
    internal fun detect(gray: ByteArray, width: Int, height: Int, cancelled: () -> Boolean): List<TextBox>? {
        val (nw, nh) = detSize(width, height)
        val small = PilResize.resize(gray, width, height, nw, nh, cancelled) ?: return null
        val plane = nw * nh
        val input = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val v = (small[i].toInt() and 0xFF) / 255f
            input[i] = (v - MEAN[0]) / STD[0]
            input[plane + i] = (v - MEAN[1]) / STD[1]
            input[2 * plane + i] = (v - MEAN[2]) / STD[2]
        }
        if (cancelled()) return null
        val out = det.run(input, intArrayOf(1, 3, nh, nw))
        if (cancelled()) return null
        val s = out.shape
        require(s.size >= 2 && s[s.size - 2] == nh && s[s.size - 1] == nw && out.data.size >= plane) {
            "detection output ${s.contentToString()} for input $nw x $nh"
        }
        return DbPostProcessor.boxes(
            out.data, nw, nh, width, height, nw.toDouble() / width, nh.toDouble() / height, MAX_BOXES, cancelled,
        )
    }

    /**
     * One [Decoded] per box (same order), or null when cancelled.
     *
     * The batching (width order, [REC_BATCH] per call, each batch padded to its widest crop and
     * at least [REC_MIN_WIDTH]) decides the width every crop is recognised at, and that width
     * changes the model's output, not only in the last bits: measured in perf/RESULTS-X4.md, a
     * different batch plan flips the text of borderline lines and dropping the minimum width
     * changes the text of about 30% of narrow crops. Which crops share a batch at a fixed width
     * does not matter (scores agree to 1e-4). So a faster plan is a change of results, to be
     * checked against the accuracy fixtures, not a free optimisation.
     */
    internal fun recognizeBoxes(
        gray: ByteArray, width: Int, height: Int, boxes: List<TextBox>, cancelled: () -> Boolean,
    ): List<Decoded>? {
        val widths = IntArray(boxes.size) { BoxSampler.width(boxes[it]) }
        val order = boxes.indices.sortedBy { widths[it] }   // stable, like numpy's sort for short arrays
        val result = arrayOfNulls<Decoded>(boxes.size)
        val plane = BoxSampler.HEIGHT
        var s = 0
        while (s < order.size) {
            if (cancelled()) return null
            val idx = order.subList(s, min(s + REC_BATCH, order.size))
            val w = max(REC_MIN_WIDTH, idx.maxOf { widths[it] })
            val chw = 3 * plane * w
            val input = FloatArray(idx.size * chw)   // zero padding = mid grey after normalisation
            for ((k, i) in idx.withIndex()) {
                val o = k * chw
                BoxSampler.sample(gray, width, height, boxes[i], input, o, w)
                val cw = widths[i]
                for (r in 0 until plane) {
                    System.arraycopy(input, o + r * w, input, o + plane * w + r * w, cw)
                    System.arraycopy(input, o + r * w, input, o + 2 * plane * w + r * w, cw)
                }
            }
            val out = rec.run(input, intArrayOf(idx.size, 3, plane, w))
            val sh = out.shape
            require(sh.size == 3 && sh[0] == idx.size && out.data.size >= sh[0] * sh[1] * sh[2]) {
                "recognition output ${sh.contentToString()} for ${idx.size} crops"
            }
            for ((k, i) in idx.withIndex()) {
                result[i] = CtcDecoder.decode(out.data, k * sh[1] * sh[2], sh[1], sh[2], labels)
            }
            s += REC_BATCH
        }
        return result.map { it!! }
    }

    companion object {
        const val DET_LONG_SIDE = 1600
        const val REC_BATCH = 6
        const val REC_MIN_WIDTH = 320

        /** At most this many boxes per page; the rest (in raster order of their top pixel) are dropped. */
        const val MAX_BOXES = 4000
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

        /**
         * Adds the words of one decoded box to [out]: its text split on spaces (empty pieces
         * skipped), each word with its own confidence (the lowest probability x 100 of its letters and digits),
         * the box score x 100 as [OcrWord.lineConfidence], and its characters. Without per-character
         * data (a hand-built [Decoded]) a word gets the box score as its own confidence too.
         */
        internal fun addWords(d: Decoded, out: MutableList<OcrWord>) {
            val line = (d.score * 100).toFloat()
            if (d.chars.isEmpty()) {
                for (w in d.text.split(' ')) if (w.isNotEmpty()) out.add(OcrWord(w, line, line))
                return
            }
            var start = 0
            for (k in 0..d.chars.size) {
                if (k < d.chars.size && d.chars[k].text != " ") continue
                if (k > start) {
                    val cs = d.chars.subList(start, k).toList()
                    val text = cs.joinToString("") { it.text }
                    // A word's own confidence counts its letters and digits only: an unsure comma does
                    // not make "word," doubtful. A word with neither keeps its lowest character's
                    // (it is never marked doubtful nor an anchor anyway).
                    val counted = cs.filter { c -> c.text.codePoints().anyMatch { Character.isLetterOrDigit(it) } }.ifEmpty { cs }
                    val conf = counted.minOf { it.probability } * 100
                    val until = if (k < d.chars.size) d.chars[k].step else d.steps
                    out.add(OcrWord(text, conf, line, cs, evidenceOf(d, text, cs, conf, until)))
                }
                start = k + 1
            }
        }

        /**
         * The CTC evidence of a word ([CtcDecoder.evidence]) when the corrector could use it: its
         * own confidence [conf] is below [PaddleConfidenceFilter.DOUBTFUL_WORD_CONFIDENCE], it is
         * letters only, [PaddleConfidenceFilter.MIN_ANCHOR_LENGTH] to [OcrLimits.MAX_EVIDENCE_UNITS]
         * units, one unit per character, and every character knows its step.
         *
         * The word's time span: from the step that emitted its first character (inclusive) to
         * [until] (exclusive), the step that emitted the character after the word, which is the
         * space that ends it, or the end of the block for the line's last word. So the span holds
         * the word's own steps with the blanks and repeats between and after its letters, and
         * none of the steps of the space or of the blanks before the word.
         */
        private fun evidenceOf(d: Decoded, text: String, cs: List<OcrChar>, conf: Float, until: Int): CtcEvidence? {
            if (!(conf < PaddleConfidenceFilter.DOUBTFUL_WORD_CONFIDENCE) || d.steps == 0) return null
            if (text.length < PaddleConfidenceFilter.MIN_ANCHOR_LENGTH || text.length > OcrLimits.MAX_EVIDENCE_UNITS) return null
            if (!PaddleConfidenceFilter.isLettersOnly(text) || cs.size != text.length || cs.any { it.step < 0 }) return null
            return CtcDecoder.evidence(d, cs[0].step, until)
        }

        /** Detection input size (width, height): long side <= 1600, never upscaled, multiples of 32. */
        internal fun detSize(width: Int, height: Int): Pair<Int, Int> {
            val r = min(1.0, DET_LONG_SIDE.toDouble() / max(width, height))
            val nh = max(32, Math.rint(height * r / 32).toInt() * 32)
            val nw = max(32, Math.rint(width * r / 32).toInt() * 32)
            return nw to nh
        }
    }
}
