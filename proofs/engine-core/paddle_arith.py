"""
Z3 proofs for the Enhanced-OCR (PaddleOCR) pipeline: I1-12 (PilResize fixed-point accumulator),
I1-14 (BoxSampler box-average sum), I1-15 (BoxSampler page indices).
See docs/invariants/engine-core.md. Prints PROVED on unsat, the model on sat.

Floating-point is abstracted where noted (Reals with an explicit error allowance); each such
abstraction is stated next to the check. The proof is only as good as the transcription of the
quoted Kotlin lines (tree at commit 4760f04).
"""
from z3 import Int, Real, Ints, Solver, And, Or, Not, If, ToInt, sat, unsat

INT_MAX = 2**31 - 1


def report(name, s):
    r = s.check()
    if r == unsat:
        print(f"{name}: PROVED")
    elif r == sat:
        print(f"{name}: COUNTEREXAMPLE {s.model()}")
    else:
        print(f"{name}: UNKNOWN ({s.reason_unknown()})")


# ---------------------------------------------------------------------------------------------
# I1-12  PilResize: the Int accumulator `ss` never wraps and clip8 sees ss >= 0.
#   engine/ocr/paddle/PilResize.kt:15   PRECISION_BITS = 32 - 8 - 2   (= 22)
#   :40-45   w = 1 - |t| (>= 0), ww += w; w / ww;  kk = (0.5 + w * (1 shl 22)).toInt()   (w >= 0 branch)
#   :72      var ss = 1 shl (PRECISION_BITS - 1)
#   :73      for (x in 0 until xmax) ss += (src[..] and 0xFF) * c.k[ko + x]
#   (the vertical pass :89-90 is the same sum.)
# Abstraction: K = sum of the xmax coefficients. Each is (0.5 + w_i * 2^22).toInt() <= w_i*2^22 + 0.5
# with w_i >= 0, and sum(w_i / ww) <= 1 + 1e-9 (n <= 30001 terms, each division and addition with
# relative error 2^-53: the true bound is ~1 + 7e-12). So 0 <= K <= (1 + 1e-9) * 2^22 + n/2.
# All terms are >= 0, so every partial sum is <= the final one and only the final one is checked.
# n = xmax <= inSize (clamped at :33); ASSUMPTION inSize <= OcrLimits.MAX_SIDE = 30000 (the OCR
# render side cap, OcrPageOp.scaleFor; for upscaling, outSize <= 1600 < inSize anyway).
n, K, S = Int("n"), Real("K"), Real("pixelWeightedSum")
s = Solver()
s.add(n >= 0, n <= 30_000, K >= 0, K <= (1 + 1e-9) * 2**22 + n / 2)
s.add(S >= 0, S <= 255 * K)  # each pixel value 0..255 times a coefficient >= 0
acc = 2**21 + S
s.add(Or(acc > INT_MAX, acc < 0))
report("I1-12 PilResize accumulator fits in Int", s)

# ---------------------------------------------------------------------------------------------
# I1-14  BoxSampler.reg: the box-average sum `s` (Int) never wraps: 255 * f * f <= Int.MAX.
#   engine/ocr/paddle/BoxSampler.kt:39   val bh = hypot(dx - ax, dy - ay)
#   :44-46  regW = max(1, rx1 - rx0); regH = max(1, ry1 - ry0)
#           val f = max(1, min((bh / HEIGHT / 1.5).toInt(), min(regW, regH)))     (HEIGHT = 48)
#   :59     for (yy in by0 until by0 + f) { ... for (xx in bx0 until bx0 + f) s += gray[..] and 0xFF }
#   The quad corners are clamped to [0, pageW] x [0, pageH] (DbPostProcessor.kt:159-160), so
#   bh <= sqrt(pw^2 + ph^2); regW <= pw, regH <= ph (rx0 >= 0, rx1 <= pw).
# Abstraction: bh / 48 / 1.5 computed in doubles; f <= bh/72 * (1 + 1e-12) (truncation rounds down).
# ASSUMPTION A (load-bearing): pw, ph <= OcrLimits.MAX_SIDE = 30000 (OcrPageOp.scaleFor).
f, pw, ph = Ints("f pw ph")
bh = Real("bh")
base = [f >= 1, pw >= 1, ph >= 1, bh >= 0, bh * bh <= pw * pw + ph * ph,
        Or(f == 1, 72 * f <= bh * (1 + 1e-12)), f <= pw, f <= ph]
s = Solver()
s.add(*base, pw <= 30_000, ph <= 30_000)
s.add(255 * f * f > INT_MAX)
report("I1-14 BoxSampler box sum fits in Int (sides <= 30000)", s)
# Without assumption A, with only what PaddlePipeline.recognize itself requires (gray.size >=
# width * height, so width * height <= Int.MAX): expect a counterexample, showing A is needed.
s = Solver()
s.add(*base, pw * ph <= INT_MAX)
s.add(255 * f * f > INT_MAX)
report("I1-14' without the side cap (expect COUNTEREXAMPLE: assumption A is load-bearing)", s)

# ---------------------------------------------------------------------------------------------
# I1-15  BoxSampler.sample/reg: every gray[] read is inside the page row it means to read:
#   0 <= column <= pw-1 and 0 <= row <= ph-1.
#   :41-46  rx0 = floor(..).toInt().coerceIn(0, pw - 1); rx1 = min(pw, ceil(..).toInt() + 1)
#           regW = max(1, rx1 - rx0); f = max(1, min(t, min(regW, regH)))   (t = any Int >= 0)
#           rw = regW / f; rh = regH / f
#   :54     if (f == 1) gray[(ry0 + yi) * pw + rx0 + xi]   (in reg; the f == 1 loop reads
#   :115-119        gray[r0 + xi], gray[r0 + xj], gray[r1 + ..] with r0 = (ry0 + yi) * pw + rx0)
#   :58-59  bx0 = rx0 + xi * f;  xx in bx0 until bx0 + f
#   :65, :76-85, :95, :107  maxX = rw - 1.001; x = min(x, maxX); if (x < 0) x = 0.0; xi = x.toInt()
#           xj = min(xi + 1, rw - 1)            (and the same for y)
# From the clamp, x is in [0, max(0, rw - 1.001)] or NaN (NaN.toInt() = 0), so xi is in
# [0, rw - 1]: modelled as an Int xi with 0 <= xi <= rw - 1 (and xi = 0 when rw = 1).
# Only the x axis is modelled; the y axis is the same code with ry0, ry1, ph, rh.
rx0, rx1, t, xi = Ints("rx0 rx1 t xi")
regW = If(rx1 - rx0 > 1, rx1 - rx0, 1)
regH = Int("regH")
mn = If(regW < regH, regW, regH)
fv = If(t < mn, t, mn)
fv = If(fv > 1, fv, 1)
rw = regW / fv  # Z3 Int div is floor; equals Kotlin truncation for the positive operands here
s = Solver()
# rx1 >= 1: the corners are in [0, pw] (DbPostProcessor clamp), so ceil(max corner) is in
# [0, pw] and `+ 1` cannot wrap; Z3 Ints do not wrap, so this precondition is what licenses
# modelling `rx1 - rx0` without wrap-around. For an UNCLAMPED corner >= 2^31 the Kotlin
# `ceil(..).toInt() + 1` wraps to Int.MIN_VALUE and the invariant fails: I1-29.
s.add(pw >= 1, rx0 >= 0, rx0 <= pw - 1, rx1 >= 1, rx1 <= pw, t >= 0, regH >= 1)
s.add(xi >= 0, xi <= rw - 1)
xj = If(xi + 1 < rw - 1, xi + 1, rw - 1)
lo = lambda c: rx0 + c * fv
hi = lambda c: rx0 + c * fv + fv - 1
s.add(Or(lo(xi) < 0, hi(xi) > pw - 1, lo(xj) < 0, hi(xj) > pw - 1, rw < 1))
report("I1-15 BoxSampler reads stay inside the page", s)
