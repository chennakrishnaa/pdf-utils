"""
Z3 proofs of the arithmetic invariants of the image / render / process limits (engine-core
inventory, docs/invariants/engine-core.md): I1-01, I1-03, I1-04, I1-05, I1-06, I1-07, I1-08,
I1-21, I1-22, I1-23.

Each check asserts the NEGATION of the invariant under the preconditions the Kotlin code actually
establishes before the line in question, and prints PROVED on unsat or the model on sat.
Kotlin Int = 32-bit and Long = 64-bit two's complement with wrap-around (BitVec), `/` truncates
toward zero (Z3 bvsdiv), `*` and `+` wrap (bvmul / bvadd). Overflow is detected with Z3's
BVMulNoOverflow / BVMulNoUnderflow / BVAddNoOverflow / BVAddNoUnderflow (signed).

The proof is only as good as the transcription of the Kotlin lines quoted above each check:
a reviewer should compare each quote with the file:line it names (tree at commit 4760f04).
"""
from z3 import (BitVec, BitVecVal, BVAddNoOverflow, BVAddNoUnderflow, BVMulNoOverflow,
                BVMulNoUnderflow, If, Not, Or, And, Solver, sat, unsat, SignExt)

L = 64
I = 32


def report(name, s):
    r = s.check()
    if r == unsat:
        print(f"{name}: PROVED")
    elif r == sat:
        print(f"{name}: COUNTEREXAMPLE {s.model()}")
    else:
        print(f"{name}: UNKNOWN ({s.reason_unknown()})")


def L_(v):
    return BitVecVal(v, L)


def mul_ovf(a, b):
    """True when the signed product a*b wraps."""
    return Or(Not(BVMulNoOverflow(a, b, True)), Not(BVMulNoUnderflow(a, b)))


def add_ovf(a, b):
    return Or(Not(BVAddNoOverflow(a, b, True)), Not(BVAddNoUnderflow(a, b)))


def i2l(x):
    """Kotlin Int.toLong()."""
    return SignExt(L - I, x)


MAX_EDGE = 65_500

# ---------------------------------------------------------------------------------------------
# I1-01  ImageLimits.dimensions: `width * height` never wraps.
#   engine/ImageLimits.kt:90-93
#     fun dimensions(width: Long, height: Long, maxPixels: Long): Verdict = when {
#         width <= 0 || height <= 0 -> Verdict.UNSUPPORTED
#         width > MAX_EDGE || height > MAX_EDGE -> Verdict.TOO_LARGE
#         width * height > maxPixels -> Verdict.TOO_LARGE
#   `when` branches are evaluated in order, so the product is reached only with 1..MAX_EDGE.
w, h = BitVec("w", L), BitVec("h", L)
s = Solver()
s.add(Not(Or(w <= 0, h <= 0)), Not(Or(w > MAX_EDGE, h > MAX_EDGE)))
s.add(mul_ovf(w, h))
report("I1-01 dimensions width*height no overflow", s)

# ---------------------------------------------------------------------------------------------
# I1-03  ImageLimits.jpeg: `frame.width.toLong() * frame.height.toLong() * frame.components`
#   engine/ImageLimits.kt:110-113
#     val dims = dimensions(frame.width.toLong(), frame.height.toLong(), cap)
#     if (dims != Verdict.OK || streamed) return dims
#     val samples = frame.width.toLong() * frame.height.toLong() * frame.components
#   with frame.components in ALLOWED_COMPONENTS = {1,3,4} (ImageLimits.kt:149) and dims OK
#   (1..MAX_EDGE by I1-01's guard). components is an Int widened to Long.
fw, fh, fc = BitVec("fw", I), BitVec("fh", I), BitVec("fc", I)
s = Solver()
s.add(fw >= 1, fw <= MAX_EDGE, fh >= 1, fh <= MAX_EDGE, Or(fc == 1, fc == 3, fc == 4))
p = i2l(fw) * i2l(fh)
s.add(Or(mul_ovf(i2l(fw), i2l(fh)), mul_ovf(p, i2l(fc))))
report("I1-03 jpeg width*height*components no overflow", s)

# ---------------------------------------------------------------------------------------------
# I1-04  ImageLimits.png: `width * height * bytesPerPixel` (Long * Long * Int)
#   engine/ImageLimits.kt:123-127
#     if (width > Int.MAX_VALUE || height > Int.MAX_VALUE) return Verdict.UNSUPPORTED
#     val dims = dimensions(width, height, MAX_PNG_PIXELS)
#     if (dims != Verdict.OK) return dims
#     val bytesPerPixel = pngBytesPerPixel(...) ?: return Verdict.UNSUPPORTED
#     return if (width * height * bytesPerPixel > MAX_PNG_SAMPLE_BYTES) ...
#   bytesPerPixel in 1..8: established by the exhaustive test PngBytesPerPixelExhaustiveTest (I1-02).
pw_, ph_, bpp = BitVec("pw", L), BitVec("ph", L), BitVec("bpp", I)
s = Solver()
s.add(pw_ >= 1, pw_ <= MAX_EDGE, ph_ >= 1, ph_ <= MAX_EDGE, bpp >= 1, bpp <= 8)
s.add(Or(mul_ovf(pw_, ph_), mul_ovf(pw_ * ph_, i2l(bpp))))
report("I1-04 png width*height*bytesPerPixel no overflow", s)

# ---------------------------------------------------------------------------------------------
# I1-05  RenderImageGate.charge: `pageCost += cost` never wraps and pageCost stays in
#   [0, MAX_PAGE_DECODED_BYTES] between calls (induction: base pageCost = 0).
#   engine/ops/RenderImageGate.kt:520-524
#     private fun charge(cost: Long) {
#         if (cost > MAX_IMAGE_DECODED_BYTES) refuse()      // 256L shl 20
#         pageCost += cost
#         if (pageCost > MAX_PAGE_DECODED_BYTES) refuse()   // 1L shl 30
#   cost >= 0 at both call sites: see I1-06 / I1-07 (products of positive factors).
#   refuse() throws, so a call that returns leaves pageCost <= 2^30.
P, c = BitVec("pageCost", L), BitVec("cost", L)
s = Solver()
s.add(P >= 0, P <= (1 << 30), c >= 0, Not(c > (256 << 20)))
P2 = P + c
s.add(Or(add_ovf(P, c), And(Not(P2 > (1 << 30)), Or(P2 < 0, P2 > (1 << 30)))))
report("I1-05 charge pageCost no overflow, inductive bound", s)

# ---------------------------------------------------------------------------------------------
# I1-06  RenderImageGate.checkImage: `w.toLong() * h * n * (if (bpc > 8) 2 else 1)` is > 0 and
#   never wraps.
#   engine/ops/RenderImageGate.kt:511-514
#     if (w <= 0 || h <= 0 || bpc !in 1..16) return
#     if (w > ImageLimits.MAX_EDGE || h > ImageLimits.MAX_EDGE) refuse()
#     val n = if (imageMask) 1 else components(t, geta(t, img, "ColorSpace", "CS"))
#     charge(w.toLong() * h * n * (if (bpc > 8) 2 else 1))
#   w, h: Int; n: Long in 1..32 (case analysis of components(), RenderImageGate.kt:605-630:
#   every branch returns 1, 3, 4, n in 1..32, coerceIn(1, 32) or maxOf(1, <recursive value>)).
cw, ch_, n, f = BitVec("w", I), BitVec("h", I), BitVec("n", L), BitVec("f", I)
s = Solver()
s.add(cw >= 1, cw <= MAX_EDGE, ch_ >= 1, ch_ <= MAX_EDGE, n >= 1, n <= 32, Or(f == 1, f == 2))
a = i2l(cw) * i2l(ch_)
b = a * n
s.add(Or(mul_ovf(i2l(cw), i2l(ch_)), mul_ovf(a, n), mul_ovf(b, i2l(f)), b * i2l(f) <= 0))
report("I1-06 checkImage cost positive, no overflow", s)

# ---------------------------------------------------------------------------------------------
# I1-07  RenderImageGate.jpx: `w * h * c` and `w * h * minOf(c, 4L)` never wrap, cost > 0.
#   engine/ops/RenderImageGate.kt:561-569 and sizAt (842-852):
#     val xsiz = u32(raw, l + 4); val xo = u32(raw, l + 12)      (0 .. 2^32-1 each)
#     val csiz = ((raw[l+36].toLong() and 0xFF) shl 8) or (raw[l+37].toLong() and 0xFF)
#     return Triple(xsiz - xo, ysiz - yo, csiz)
#     if (w <= 0 || h <= 0 || c <= 0) refuse()
#     if (w > ImageLimits.MAX_EDGE || h > ImageLimits.MAX_EDGE) refuse()
#     val samples = w * h * c
#     if (samples > MAX_JPX_SAMPLES) refuse()
#     charge(w * h * minOf(c, 4L))
xs, xo, ys, yo, cs = (BitVec(nm, L) for nm in ("xsiz", "xo", "ysiz", "yo", "csiz"))
# Step a (BitVec, cheap): after the two refuse() guards w = xsiz - xo and h = ysiz - yo are in
# 1..MAX_EDGE and c in 1..65535 (the subtraction itself cannot wrap: both operands are < 2^32).
s = Solver()
for v in (xs, xo, ys, yo):
    s.add(v >= 0, v <= 0xFFFFFFFF)
s.add(cs >= 0, cs <= 0xFFFF)
jw, jh = xs - xo, ys - yo
s.add(Not(Or(jw <= 0, jh <= 0, cs <= 0)), Not(Or(jw > MAX_EDGE, jh > MAX_EDGE)))
s.add(Or(add_ovf(xs, -xo), jw > MAX_EDGE, jh > MAX_EDGE, cs > 0xFFFF))
report("I1-07a jpx w, h, c ranges after the guards", s)
# Step b: on fresh 64-bit variables with exactly those ranges, the products do not wrap and the
# charged cost is positive. (Split in two because bit-blasting the products of the subtractions
# in one query does not finish in minutes; the split is sound: step a fixes the ranges step b
# assumes.)
jw, jh, jc = BitVec("w", L), BitVec("h", L), BitVec("c", L)
s = Solver()
s.add(jw >= 1, jw <= MAX_EDGE, jh >= 1, jh <= MAX_EDGE, jc >= 1, jc <= 0xFFFF)
m4 = If(jc < 4, jc, L_(4))
s.add(Or(mul_ovf(jw, jh), mul_ovf(jw * jh, jc), mul_ovf(jw * jh, m4), jw * jh * m4 <= 0))
report("I1-07b jpx samples and cost no overflow", s)

# ---------------------------------------------------------------------------------------------
# I1-08  RenderImageGate.decodeParms: the predictor row check is faithful: it refuses exactly when
#   the true row (columns * colors * bits + 7) / 8, in unbounded arithmetic, is over 1 MiB.
#   engine/ops/RenderImageGate.kt:586-593 (after the I1-08 fix)
#     val columns = maxOf(1, intOf(t, t.add(p.get("Columns")))).toLong()
#     val colors = maxOf(1, intOf(t, t.add(p.get("Colors")))).toLong()
#     val bits = intOf(t, t.add(p.get("BitsPerComponent"))).let { if (it <= 0) 8 else it }.toLong()
#     val pixels = columns * colors
#     if (pixels > MAX_PREDICTOR_ROW_BYTES * 8 || (pixels * bits + 7) / 8 > MAX_PREDICTOR_ROW_BYTES) refuse()
#   intOf returns any Int (asInteger / asFloat().toInt()), so each factor is in 1..Int.MAX_VALUE.
#   The old check `(columns * colors * bits + 7) / 8 > MAX_PREDICTOR_ROW_BYTES` had a counterexample
#   (columns 2^30, colors 2^30, bits 16: the product wraps to 0); it is not re-checked here.
#   Negation: the Kotlin verdict (64-bit, wrapping) differs from the verdict on the true row
#   (computed in 128 bits, where three 31-bit factors cannot wrap).
co, cl, bi = BitVec("columns", I), BitVec("colors", I), BitVec("bits", I)
s = Solver()
s.add(co >= 1, cl >= 1, bi >= 1)
MAXROW = 1 << 20
pixels = i2l(co) * i2l(cl)
refused = Or(pixels > L_(MAXROW * 8), (pixels * i2l(bi) + 7) / 8 > L_(MAXROW))
W = 128
wide = lambda x: SignExt(W - I, x)
true_row = (wide(co) * wide(cl) * wide(bi) + 7) / 8
s.add(refused != (true_row > BitVecVal(MAXROW, W)))
report("I1-08 predictor row check faithful", s)

# ---------------------------------------------------------------------------------------------
# I1-21  EngineLimits.memoryLimitFor: for a positive RAM size the limit is positive (a limit of 0
#   kills the engine on the first RSS sample) and never wraps.
#   engine/remote/EngineLimits.kt:164-166 (the coerceAtLeast(1) was added in G3)
#     fun memoryLimitFor(totalRamBytes: Long): Long =
#         if (totalRamBytes <= 0) MEMORY_CEILING_BYTES
#         else minOf(MEMORY_CEILING_BYTES, totalRamBytes / 100 * MEMORY_RAM_PERCENT).coerceAtLeast(1)
CEIL = 1536 * 1024 * 1024
tr = BitVec("totalRamBytes", L)
pct = If(L_(CEIL) < (tr / 100) * 40, L_(CEIL), (tr / 100) * 40)
res = If(tr <= 0, L_(CEIL), If(pct < 1, L_(1), pct))
s = Solver()
s.add(mul_ovf(tr / 100, L_(40)))
report("I1-21a memoryLimitFor no overflow", s)
s = Solver()
s.add(tr > 0, res <= 0)
report("I1-21b memoryLimitFor positive for positive RAM", s)
s = Solver()
s.add(tr >= 100, res <= 0)
report("I1-21c memoryLimitFor positive for RAM >= 100 bytes", s)

# ---------------------------------------------------------------------------------------------
# I1-22  DecryptCopyOp.maxOutputBytes: `2 * inputBytes.coerceAtLeast(0) + marginBytes` never wraps
#   for an input the engine accepts.
#   engine/ops/DecryptCopyOp.kt:147-148 (margin = OUTPUT_MARGIN_BYTES = 160L shl 20, :144)
#   ASSUMPTION: inputBytes <= ImageLimits.MAX_INPUT_PDF_BYTES (1 GiB), the input cap every
#   operation applies before opening (PdfInputs); not checked inside maxOutputBytes itself.
ib = BitVec("inputBytes", L)
ci = If(ib < 0, L_(0), ib)
s = Solver()
s.add(ib <= (1 << 30))
s.add(Or(mul_ovf(L_(2), ci), add_ovf(L_(2) * ci, L_(160 << 20))))
report("I1-22 maxOutputBytes no overflow (input <= 1 GiB)", s)
s = Solver()
s.add(Or(mul_ovf(L_(2), ci), add_ovf(L_(2) * ci, L_(160 << 20))))
report("I1-22' maxOutputBytes without the input cap (expect COUNTEREXAMPLE, shows the cap is load-bearing)", s)

# ---------------------------------------------------------------------------------------------
# I1-23  ObjStmScan: `budget = 2 * size + MAX_TOTAL_BYTES` never wraps.
#   engine/ObjStmScan.kt:417 `private val size = ch.size()`, :457
#     private var budget = 2 * size + MAX_TOTAL_BYTES      (MAX_TOTAL_BYTES = 64L shl 20, :99)
#   ASSUMPTION: size <= MAX_INPUT_PDF_BYTES (1 GiB) as for I1-22.
sz = BitVec("size", L)
s = Solver()
s.add(sz >= 0, sz <= (1 << 30))
s.add(Or(mul_ovf(L_(2), sz), add_ovf(L_(2) * sz, L_(64 << 20))))
report("I1-23 ObjStmScan budget no overflow (size <= 1 GiB)", s)

# ---------------------------------------------------------------------------------------------
# I1-22b  The UI-side output watch (remote/RemoteEngine.kt:363
#     val cap = DecryptCopyOp.maxOutputBytes(pdf.length(), limits.decryptOutputMarginBytes)
#   ) is computed BEFORE the engine's 1 GiB input check (engine/PdfInputs.kt:179), so A-INPUT does
#   not hold on that path. The arithmetic is still safe under the weaker, physical bound that a
#   file is shorter than 2^62 bytes (4 EiB; ext4 and f2fs cap a file at 16 TiB), with the default
#   margin (EngineLimits.decryptOutputMarginBytes = DecryptCopyOp.OUTPUT_MARGIN_BYTES = 160 MiB).
s = Solver()
s.add(ib < (1 << 62) - (160 << 20))
s.add(Or(mul_ovf(L_(2), ci), add_ovf(L_(2) * ci, L_(160 << 20))))
report("I1-22b maxOutputBytes no overflow for any file under 2^62 - 160 MiB bytes", s)
