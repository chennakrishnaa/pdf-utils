package app.venkat.offkit.properties.core

import android.os.Bundle
import app.venkat.offkit.engine.CompressionLevel
import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.PageSize
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.PdfEstimate
import app.venkat.offkit.engine.PdfPageInfo
import app.venkat.offkit.engine.PdfPageText
import app.venkat.offkit.engine.PdfRender
import app.venkat.offkit.engine.PdfResult
import app.venkat.offkit.engine.RenderLimits
import app.venkat.offkit.engine.RenderRequest
import app.venkat.offkit.engine.ReaderPassword
import app.venkat.offkit.engine.remote.EngineRequest
import app.venkat.offkit.engine.remote.EngineWire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.SplittableRandom

/**
 * The engine wire: any request survives encode/decode unchanged, and any corrupted request or
 * reply bundle is refused only through the declared channel (IllegalArgumentException for a
 * request, an `Err(Io)` value for a reply), never another exception, and a decoded page-info or
 * page-text reply always lies inside its limits (PI1 codec, PI1 estimate errors, RDR-1, H2).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WirePropTest {
    private fun path(r: SplittableRandom) = "/data/cache/jobs/j${r.nextInt(1000)}/" + r.nastyString(12).replace("\u0000", "")

    private fun password(r: SplittableRandom): String? =
        if (r.chance(0.5)) null else r.nastyString(40).takeIf { ReaderPassword.check(it) == null } ?: "pw"

    private fun renderRequest(r: SplittableRandom): RenderRequest {
        while (true) {
            val rq = RenderRequest(r.nextInt(5000), r.nextFloat() * 8 + 0.01f, r.nextInt(4000), r.nextInt(4000), 1 + r.nextInt(2048), 1 + r.nextInt(2048))
            if (RenderLimits.check(rq, null) == null) return rq
        }
    }

    private fun request(r: SplittableRandom): EngineRequest = when (r.nextInt(11)) {
        0 -> EngineRequest.ImagesToPdf(List(r.nextInt(5)) { path(r) }, r.pick(PageSize.entries), path(r),
            if (r.nextBoolean()) null else r.pick(CompressionLevel.entries))
        1 -> EngineRequest.Estimate(path(r))
        2 -> EngineRequest.Compress(path(r), r.pick(CompressionLevel.entries), path(r))
        3 -> EngineRequest.Merge(List(r.nextInt(5)) { path(r) }, path(r))
        4 -> EngineRequest.AppendImages(path(r), List(r.nextInt(5)) { path(r) }, path(r))
        5 -> EngineRequest.NormalizeImage(path(r), path(r), r.nextInt(100_000))
        6 -> EngineRequest.PageInfo(path(r), password(r))
        7 -> EngineRequest.PageText(path(r), r.nextInt(Int.MAX_VALUE), path(r), password(r))
        8 -> EngineRequest.OcrPage(path(r), r.nextInt(10_000), path(r), password(r), r.pick(OcrEngineKind.entries))
        9 -> EngineRequest.DecryptCopy(path(r), path(r), password(r))
        else -> EngineRequest.RenderPage(path(r), renderRequest(r), path(r), password(r))
    }

    private val errors = listOf(
        PdfError.Encrypted, PdfError.WrongPassword, PdfError.Corrupt, PdfError.UnsupportedImage, PdfError.OutOfMemory,
        PdfError.ImageTooLarge, PdfError.Cancelled, PdfError.NotImplemented, PdfError.EngineCrashed, PdfError.EngineUnavailable,
        PdfError.TimedOut,
    )

    @Test
    fun everyRequestRoundTrips() {
        Prop.forAll("decodeRequest(encodeRequest(x)) == x", cases = 1_000, gen = ::request) { rq ->
            assertEquals(rq, EngineWire.decodeRequest(EngineWire.encodeRequest(rq)))
        }
    }

    @Test
    fun everyReplyRoundTrips() {
        Prop.forAll("reply round trip", cases = 1_000, gen = { r -> r.nextInt(1 shl 30) to r }) { (n, r) ->
            val err = r.pick(errors)
            assertEquals(PdfResult.Ok(n, n * 3L), EngineWire.decodeResult(EngineWire.encodeResult(PdfResult.Ok(n, n * 3L))))
            assertEquals(PdfResult.Err(err), EngineWire.decodeResult(EngineWire.encodeResult(PdfResult.Err(err))))
            assertEquals(PdfEstimate.Err(err), EngineWire.decodeEstimate(EngineWire.encodeEstimate(PdfEstimate.Err(err))))
            val est = PdfEstimate.Ok(n.toLong(), CompressionLevel.entries.associateWith { r.nextLong(0, 1L shl 40) })
            assertEquals(est, EngineWire.decodeEstimate(EngineWire.encodeEstimate(est)))
            val info = PdfPageInfo.Ok(List(1 + r.nextInt(50)) { PageDims(1f + r.nextInt(20_000), 1f + r.nextInt(20_000)) },
                encrypted = r.nextBoolean().also { }, canPrint = true, canCopy = true)
            assertEquals(info, EngineWire.decodePageInfo(EngineWire.encodePageInfo(info)))
            assertEquals(PdfRender.Ok(n, n / 2), EngineWire.decodeRender(EngineWire.encodeRender(PdfRender.Ok(n, n / 2))))
            assertEquals(PdfPageText.Err(err), EngineWire.decodePageText(EngineWire.encodePageText(PdfPageText.Err(err))))
        }
    }

    private val keys = listOf("op", "images", "pdfs", "pdf", "out", "pageSize", "level", "raw", "destDir", "index", "page", "scale",
        "left", "top", "width", "height", "sizes", "password", "ocrEngine", "flags", "kind", "pages", "bytes", "error", "units",
        "truncated", "original", "level_LOW", "level_MEDIUM", "level_HIGH", "fileName", "pid", "ioClass", "ioMessage")
    private val strings = listOf("ok", "err", "estOk", "estErr", "infoOk", "renderOk", "textOk", "imgOk", "ocrOk", "compress",
        "merge", "renderPage", "pageInfo", "ocrPage", "normalizeImage", "LOW", "A4", "nope", "", "tesseract", "Corrupt", "io")

    /** Applies 1..6 random corruptions: drop a key, retype it, or put an arbitrary value. */
    private fun corrupt(b: Bundle, r: SplittableRandom): Bundle {
        repeat(1 + r.nextInt(6)) {
            val k = r.pick(keys)
            when (r.nextInt(8)) {
                0 -> b.remove(k)
                1 -> b.putString(k, r.pick(strings))
                2 -> b.putInt(k, if (r.nextBoolean()) r.nextInt() else r.nextInt(-2, 10))
                3 -> b.putLong(k, r.nextLong())
                4 -> b.putFloat(k, Float.fromBits(r.nextInt()))
                5 -> b.putStringArray(k, Array(r.nextInt(3)) { if (r.chance(0.2)) null else r.nastyString(5) })
                6 -> b.putFloatArray(k, FloatArray(r.pick(listOf(0, 1, 2, 3, 20_002, 20_001))) { Float.fromBits(r.nextInt()) })
                else -> b.putIntArray(k, IntArray(r.nextInt(4)) { r.nextInt() })
            }
        }
        return b
    }

    @Test
    fun corruptedRequestsAreRefusedOnlyWithIllegalArgumentException() {
        Prop.forAll("decodeRequest(corrupt) throws only IAE", cases = 2_000, gen = { r -> corrupt(EngineWire.encodeRequest(request(r)), r) to r.nextLong() },
            show = { it.first.toString() }) { (b, _) ->
            try {
                val rq = EngineWire.decodeRequest(b)
                if (rq is EngineRequest.RenderPage) assertEquals(null, RenderLimits.check(rq.request, null))
                if (rq is EngineRequest.NormalizeImage) assertTrue(rq.index in 0..99_999)
                rq.password()?.let { assertEquals(null, ReaderPassword.check(it)) }
            } catch (e: IllegalArgumentException) {
                // the declared refusal
            }
        }
    }

    private fun EngineRequest.password(): String? = when (this) {
        is EngineRequest.PageInfo -> password
        is EngineRequest.PageText -> password
        is EngineRequest.OcrPage -> password
        is EngineRequest.DecryptCopy -> password
        is EngineRequest.RenderPage -> password
        else -> null
    }

    @Test
    fun corruptedRepliesNeverThrowAndDecodedRepliesStayInsideTheirLimits() {
        val seeds = listOf<(SplittableRandom) -> Bundle>(
            { EngineWire.encodeResult(PdfResult.Ok(it.nextInt(100), 10)) },
            { EngineWire.encodeResult(PdfResult.Err(it.pick(errors))) },
            { EngineWire.encodePageInfo(PdfPageInfo.Ok(listOf(PageDims(612f, 792f)), false, true, true)) },
            { EngineWire.encodeRender(PdfRender.Ok(10, 10)) },
            { EngineWire.encodePageText(PdfPageText.Ok(5, false)) },
            { EngineWire.encodeEstimate(PdfEstimate.Ok(5, CompressionLevel.entries.associateWith { 1L })) },
            { Bundle() },
        )
        Prop.forAll("decode*(corrupt reply) total", cases = 2_000, gen = { r -> corrupt(r.pick(seeds)(r), r) }, show = { it.toString() }) { b ->
            EngineWire.decodeResult(b)
            EngineWire.decodeEstimate(b)
            EngineWire.decodeRender(b)
            EngineWire.decodeOcr(b)
            when (val info = EngineWire.decodePageInfo(b)) {
                is PdfPageInfo.Ok -> {
                    assertTrue(info.pages.size in 1..RenderLimits.MAX_PAGES || info.pages.isEmpty())
                    assertTrue(info.pages.all { it.widthPt.isFinite() && it.widthPt > 0f && it.heightPt.isFinite() && it.heightPt > 0f })
                    assertTrue(info.encrypted || (info.canPrint && info.canCopy))
                }
                is PdfPageInfo.Err -> Unit
            }
            when (val t = EngineWire.decodePageText(b)) {
                is PdfPageText.Ok -> assertTrue(t.units >= 0)
                is PdfPageText.Err -> Unit
            }
        }
    }
}
