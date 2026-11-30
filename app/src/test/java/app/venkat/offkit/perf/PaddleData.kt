package app.venkat.offkit.perf

import app.venkat.offkit.engine.JobControl
import app.venkat.offkit.engine.ocr.OcrLine
import app.venkat.offkit.engine.ocr.PaddleRecognizer
import app.venkat.offkit.engine.ocr.paddle.OrtPaddleModels
import app.venkat.offkit.engine.ocr.paddle.PaddleInference
import app.venkat.offkit.engine.ocr.paddle.PaddlePipeline
import app.venkat.offkit.engine.ocr.paddle.PaddleTensor
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import javax.imageio.ImageIO

/**
 * Shared inputs of the Paddle benchmarks: the shipped PP-OCRv5 models on the desktop ONNX Runtime
 * (as in `PaddleOrtEndToEndTest`), the three synthetic A4 pages at 300 dpi from
 * `src/test/resources/paddle/pages`, and, per page, every model call recorded once (inputs'
 * shapes and outputs) so the Kotlin stages can be replayed without inference.
 * Loaded lazily, only by a benchmark that runs.
 */
internal object PaddleData {
    private val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }

    private fun map(name: String): ByteBuffer = RandomAccessFile(File(assets, name), "r").use { f ->
        f.channel.map(FileChannel.MapMode.READ_ONLY, 0, f.length())
    }

    val dictionary: List<String> by lazy { File(assets, PaddleRecognizer.DICTIONARY).inputStream().use(PaddleRecognizer::dictionaryLines) }

    /** The real sessions, as the app opens them (default threads: min(4, cores)). */
    val models: OrtPaddleModels by lazy { OrtPaddleModels.open(map(PaddleRecognizer.DET_MODEL), map(PaddleRecognizer.REC_MODEL)) }

    class Gray(val name: String, val w: Int, val h: Int, val px: ByteArray)

    fun page(name: String): Gray {
        val img = ImageIO.read(PaddleData::class.java.getResourceAsStream("/paddle/pages/$name")!!)
        val px = ByteArray(img.width * img.height)
        img.raster.getDataElements(0, 0, img.width, img.height, px)
        return Gray(name, img.width, img.height, px)
    }

    val pages: List<Gray> by lazy { listOf("paras-300.png", "twocol-300.png", "symbols-300.png").map(::page) }

    /** Times each call of [inner] (wall clock, ns) and keeps every output. */
    class Timed(private val inner: PaddleInference) : PaddleInference {
        var nanos = 0L
        var calls = 0
        val outputs = ArrayList<PaddleTensor>()
        val shapes = ArrayList<IntArray>()
        var keep = false
        override fun run(input: FloatArray, shape: IntArray): PaddleTensor {
            val t = System.nanoTime()
            val out = inner.run(input, shape)
            nanos += System.nanoTime() - t
            calls++
            if (keep) { outputs.add(out); shapes.add(shape.copyOf()) }
            return out
        }
        fun reset() { nanos = 0; calls = 0 }
    }

    /** Replays recorded outputs in call order (the pipeline is deterministic, so the calls repeat). */
    class Replay(private val outputs: List<PaddleTensor>, private val shapes: List<IntArray>) : PaddleInference {
        private var i = 0
        override fun run(input: FloatArray, shape: IntArray): PaddleTensor {
            val k = i++ % outputs.size
            check(shapes[k].contentEquals(shape)) { "replay out of step at call $k: ${shape.contentToString()} vs ${shapes[k].contentToString()}" }
            return outputs[k]
        }
        fun rewind() { i = 0 }
    }

    /** One page's recorded model calls and the pipeline's result. */
    class Recorded(val page: Gray, val det: Timed, val rec: Timed, val lines: List<OcrLine>) {
        fun replayDet() = Replay(det.outputs, det.shapes)
        fun replayRec() = Replay(rec.outputs, rec.shapes)
    }

    val recorded: List<Recorded> by lazy {
        pages.map { p ->
            val det = Timed(models.det).apply { keep = true }
            val rec = Timed(models.rec).apply { keep = true }
            val lines = PaddlePipeline(det, rec, dictionary).recognize(p.px, p.w, p.h, JobControl.None)
            det.keep = false
            rec.keep = false
            Recorded(p, det, rec, lines)
        }
    }
}
