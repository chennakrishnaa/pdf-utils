package app.venkat.offkit.perf

import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.ocr.paddle.BoxSampler
import app.venkat.offkit.engine.ocr.paddle.CtcDecoder
import app.venkat.offkit.engine.ocr.paddle.DbPostProcessor
import app.venkat.offkit.engine.ocr.paddle.PaddlePipeline
import app.venkat.offkit.engine.ocr.paddle.PilResize
import app.venkat.offkit.engine.ocr.paddle.ReadingOrder
import app.venkat.offkit.engine.ocr.paddle.TextBox
import org.junit.Before
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

/**
 * The Enhanced OCR pipeline (PaddlePipeline) on the three synthetic A4 300-dpi pages
 * (2480 x 3509 gray): end to end with the real models on the desktop ONNX Runtime, split into
 * native inference (not ours to speed up from Kotlin) and our Kotlin stages; then every Kotlin
 * stage alone on replayed model outputs.
 */
class PaddleBench {
    @Before
    fun gate() = Bench.gate()

    private val labels by lazy { CtcDecoder.labels(PaddleData.dictionary) }

    @Test
    fun endToEndWithOnnxRuntime() {
        for (r in PaddleData.recorded.take(2)) {
            val p = r.page
            val det = PaddleData.Timed(PaddleData.models.det)
            val rec = PaddleData.Timed(PaddleData.models.rec)
            val pipe = PaddlePipeline(det, rec, PaddleData.dictionary)
            repeat(2) { Bench.consume(pipe.recognize(p.px, p.w, p.h, JobControl.None)) }
            val n = 10
            val total = DoubleArray(n); val detNs = DoubleArray(n); val recNs = DoubleArray(n); val kt = DoubleArray(n)
            var recCalls = 0
            for (i in 0 until n) {
                det.reset(); rec.reset()
                val t = System.nanoTime()
                Bench.consume(pipe.recognize(p.px, p.w, p.h, JobControl.None))
                total[i] = (System.nanoTime() - t).toDouble()
                detNs[i] = det.nanos.toDouble(); recNs[i] = rec.nanos.toDouble()
                kt[i] = total[i] - detNs[i] - recNs[i]
                recCalls = rec.calls
            }
            val input = "${p.name} ${p.w}x${p.h}, ${r.lines.size} lines"
            Bench.record("paddle.e2e.total", input, total)
            Bench.record("paddle.e2e.det-inference(ORT,native)", input, detNs)
            Bench.record("paddle.e2e.rec-inference(ORT,native)", "$input, $recCalls batches", recNs)
            Bench.record("paddle.e2e.kotlin(total-inference)", input, kt)
            Bench.note(
                "paddle ${p.name}: native inference %.1f%% of total, Kotlin %.1f%%".format(
                    100 * (Bench.median(detNs) + Bench.median(recNs)) / Bench.median(total), 100 * Bench.median(kt) / Bench.median(total),
                ),
            )
        }
    }

    @Test
    fun kotlinStagesOnReplayedModelOutputs() {
        for (r in PaddleData.recorded) {
            val p = r.page
            val (nw, nh) = PaddlePipeline.detSize(p.w, p.h)
            val pageIn = "${p.name} ${p.w}x${p.h}"

            // Whole pipeline without inference.
            val dRep = r.replayDet(); val rRep = r.replayRec()
            val pipe = PaddlePipeline(dRep, rRep, PaddleData.dictionary)
            Bench.run("paddle.kotlin.recognize(replayed)", "$pageIn, ${r.lines.size} lines") {
                dRep.rewind(); rRep.rewind(); pipe.recognize(p.px, p.w, p.h, JobControl.None)
            }

            // Detection side: resize, then resize + normalise + post-process.
            Bench.run("paddle.PilResize.resize", "$pageIn -> ${nw}x$nh") { PilResize.resize(p.px, p.w, p.h, nw, nh) }
            Bench.run("paddle.detect(resize+normalise+DB)", "$pageIn -> ${nw}x$nh") { dRep.rewind(); pipe.detect(p.px, p.w, p.h) { false } }
            val prob = r.det.outputs[0].data
            var boxes: List<TextBox> = emptyList()
            Bench.run("paddle.DbPostProcessor.boxes", "map ${nw}x$nh") {
                DbPostProcessor.boxes(prob, nw, nh, p.w, p.h, nw.toDouble() / p.w, nh.toDouble() / p.h, PaddlePipeline.MAX_BOXES)!!.also { boxes = it }
            }
            val labelsArr = IntArray(nw * nh)
            Bench.run("paddle.DbPostProcessor.label", "map ${nw}x$nh") { DbPostProcessor.label(prob, nw, nh, labelsArr) }

            // Recognition side: sampling of every box, decoding of every crop, both via recognizeBoxes.
            val widths = IntArray(boxes.size) { BoxSampler.width(boxes[it]) }
            val maxW = max(PaddlePipeline.REC_MIN_WIDTH, widths.maxOrNull() ?: 1)
            val dst = FloatArray(3 * BoxSampler.HEIGHT * maxW)
            Bench.run("paddle.BoxSampler.sample(all boxes)", "${boxes.size} boxes, sum width ${widths.sum()}") {
                for (b in boxes) BoxSampler.sample(p.px, p.w, p.h, b, dst, 0, maxW)
                dst
            }
            Bench.run("paddle.recognizeBoxes(sample+copy+decode)", "${boxes.size} boxes, ${r.rec.outputs.size} batches") {
                rRep.rewind(); pipe.recognizeBoxes(p.px, p.w, p.h, boxes, { false })
            }
            val steps = r.rec.outputs.sumOf { it.shape[0] * it.shape[1] }
            Bench.run("paddle.CtcDecoder.decode(all crops)", "${boxes.size} crops, $steps steps x ${labels.size} classes") {
                var acc = 0
                for (o in r.rec.outputs) {
                    val (n, t, c) = Triple(o.shape[0], o.shape[1], o.shape[2])
                    for (k in 0 until n) acc += CtcDecoder.decode(o.data, k * t * c, t, c, labels).text.length
                }
                acc
            }
            Bench.run("paddle.ReadingOrder.order+paragraphStarts", "${boxes.size} boxes") {
                val blocks = ReadingOrder.order(boxes)
                ReadingOrder.paragraphStarts(boxes, blocks.flatten())
            }
            val words = r.lines.flatMap { it.words }
            Bench.note("paddle ${p.name}: ${boxes.size} boxes, ${r.lines.size} lines, ${words.size} words, ${r.rec.calls} rec calls")
        }
    }

    /**
     * Recognition inference cost as a function of batch size x width (random input; the model's
     * cost does not depend on the values), and the padding the current batching feeds per page:
     * the measurements behind perf/RESULTS-X4.md.
     */
    @Test
    fun recognitionCostByBatchShape() {
        val rec = PaddleData.models.rec
        val rnd = java.util.Random(1)
        for (n in listOf(1, 6, 12)) for (w in listOf(160, 320, 880, 1600)) {
            val input = FloatArray(n * 3 * BoxSampler.HEIGHT * w) { rnd.nextFloat() * 2 - 1 }
            val shape = intArrayOf(n, 3, BoxSampler.HEIGHT, w)
            Bench.run("paddle.rec-inference(ORT,native) by shape", "n=$n w=$w (${n * w} columns)") { rec.run(input, shape) }
        }
        for (r in PaddleData.recorded) {
            val p = r.page
            val boxes = PaddlePipeline(r.replayDet(), r.replayRec(), PaddleData.dictionary).detect(p.px, p.w, p.h) { false }!!
            val widths = boxes.map(BoxSampler::width).sorted()
            val real = widths.sumOf { it.toLong() }
            val fed = widths.chunked(PaddlePipeline.REC_BATCH).sumOf { b -> max(PaddlePipeline.REC_MIN_WIDTH, b.max()).toLong() * b.size }
            Bench.note("paddle ${p.name}: ${boxes.size} crops, widths ${widths.first()}..${widths.last()}, real columns $real, fed $fed (padding %.1f%%)".format(100.0 * (fed - real) / fed))
        }
    }

    /** A dense synthetic layout: 3 columns x 110 rows x 4 boxes = 1,320 boxes (a newspaper page). */
    @Test
    fun readingOrderDenseLayout() {
        val boxes = ArrayList<TextBox>()
        for (c in 0 until 3) for (r in 0 until 110) for (k in 0 until 4) {
            val x0 = 100.0 + c * 800 + k * 180; val x1 = x0 + 160
            val y0 = 100.0 + r * 30 + (k % 2); val y1 = y0 + 22
            boxes += TextBox(doubleArrayOf(x0, y0, x1, y0, x1, y1, x0, y1), 0.9)
        }
        Bench.run("paddle.ReadingOrder.order+paragraphStarts", "synthetic ${boxes.size} boxes (3 cols)") {
            val blocks = ReadingOrder.order(boxes)
            ReadingOrder.paragraphStarts(boxes, blocks.flatten())
        }
        // Worst case the budget allows: one column of 4000 evenly spaced rows (r^2/2 XY-cut work, capped).
        val col = ArrayList<TextBox>()
        for (r in 0 until 4000) {
            val y0 = 10.0 + r * 3; val y1 = y0 + 2
            col += TextBox(doubleArrayOf(10.0, y0, 900.0, y0, 900.0, y1, 10.0, y1), 0.9)
        }
        Bench.run("paddle.ReadingOrder.order+paragraphStarts", "synthetic 4000 rows, 1 column (cap)") {
            val blocks = ReadingOrder.order(col)
            ReadingOrder.paragraphStarts(col, blocks.flatten())
        }
    }

    /** PilResize on a 12 MP photo-sized page (4000 x 3000), the largest common camera input. */
    @Test
    fun resizeTwelveMegapixels() {
        val w = 4000; val h = 3000
        val src = ByteArray(w * h) { (it * 31 + (it / w) * 7).toByte() }
        val (nw, nh) = PaddlePipeline.detSize(w, h)
        Bench.run("paddle.PilResize.resize", "${w}x$h -> ${nw}x$nh") { PilResize.resize(src, w, h, nw, nh) }
        Bench.note("PilResize 12MP: kernel taps per output ~ ${min(w / nw, h / nh) * 2 + 1}")
    }
}
