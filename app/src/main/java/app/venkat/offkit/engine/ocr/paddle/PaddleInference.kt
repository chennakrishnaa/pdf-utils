package app.venkat.offkit.engine.ocr.paddle

/**
 * The only seam between the PaddleOCR pipeline and a model runtime: runs one model on one
 * float32 tensor. [input] is row-major with dimensions [shape] (detection: `1 x 3 x H x W`,
 * recognition: `N x 3 x 48 x W`, both NCHW). The detection model returns `1 x 1 x H x W`
 * probabilities, the recognition model `N x T x C` softmax probabilities.
 *
 * Nothing in this package imports a model runtime; the real implementation (ONNX Runtime) lives
 * elsewhere and JVM tests pass fakes. May throw; [PaddlePipeline.recognize] lets it propagate.
 */
fun interface PaddleInference {
    fun run(input: FloatArray, shape: IntArray): PaddleTensor
}

/** A row-major float32 tensor: [data] holds the product of [shape] values. */
class PaddleTensor(val data: FloatArray, val shape: IntArray)
