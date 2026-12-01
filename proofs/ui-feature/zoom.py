"""I2-01, I2-02, I2-03: ZoomMath / ZoomableListState float facts.

Transcribed Kotlin (ui/reader/ZoomMath.kt, ui/reader/ZoomableList.kt); the proof is only as
good as this transcription:

  ZoomMath.kt:28  fun clampScale(scale, minScale, maxScale) = scale.coerceIn(minScale, maxScale)
  ZoomMath.kt:32  fun maxOffsetX(scale, viewportWidth) = (viewportWidth * (scale - 1f)).coerceAtLeast(0f)
  ZoomMath.kt:36  fun clampOffsetX(offsetX, scale, minScale, viewportWidth) =
                      if (scale <= minScale) 0f else offsetX.coerceIn(0f, maxOffsetX(scale, viewportWidth))
  ZoomMath.kt:55  val newScale = clampScale(targetScale, minScale, maxScale)
  ZoomMath.kt:56  val contentX = (from.x + offsetX) / scale
  ZoomMath.kt:57  val newOffsetX = clampOffsetX(contentX * newScale - to.x, newScale, minScale, viewportWidth)
  ZoomMath.kt:58  val scrollDelta = from.y / scale - to.y / newScale
  ZoomMath.kt:91  val n = kotlin.math.ceil(viewportHeight / scale).toInt().coerceAtLeast(1)
  ZoomMath.kt:92  return if (n.toDouble() * scale < viewportHeight) n + 1 else n
                  (not modelled as one query; see the I2-03 section below)
  ZoomableList.kt:62-63  require(minScale >= 1f); require(maxScale >= minScale)
  ZoomableList.kt:230    Constraints.fixed(width, ZoomMath.listHeight(height, state.scale)) drawn with scaleY = state.scale

coerceAtLeast(0f) on Float: `if (this < 0f) 0f else this` (NaN passes through).
Float.toInt() on a finite in-range value truncates toward zero (fpToSBV RTZ).
"""
from z3 import *
from kt import F32, coerce_in_f, check

def fp(name): return FP(name, F32)
one = FPVal(1.0, F32); zero = FPVal(0.0, F32)

def finite(x): return And(Not(fpIsNaN(x)), Not(fpIsInf(x)))

# ---------- I2-01: clampScale keeps scale in [minScale, maxScale], never NaN, never throws ----------
mn, mx, target = fp("minScale"), fp("maxScale"), fp("target")
s = Solver()
s.add(fpGEQ(mn, one), fpGEQ(mx, mn), finite(mx))      # require(...) + assumption A1: maxScale finite
s.add(Not(fpIsNaN(target)))                            # assumption A2: no NaN target (see doc)
v, throws = coerce_in_f(target, mn, mx)
s.add(Or(throws, fpIsNaN(v), fpLT(v, mn), fpGT(v, mx)))
check("I2-01 clampScale in [min,max], no throw, not NaN (target not NaN)", s)

s = Solver(); s.add(fpGEQ(mn, one), fpGEQ(mx, mn), finite(mx), fpIsNaN(target))
v, _ = coerce_in_f(target, mn, mx); s.add(fpIsNaN(v))
check("I2-01b witness: a NaN target survives clampScale", s, expect="sat")

# ---------- I2-02: after zoom(), offsetX in [0, maxOffsetX(newScale, w)], offset and scroll not NaN ----------
# One chained FP query over div/mul/sub did not finish in 8 minutes, so the proof is split into
# steps; each step is proved for ALL values allowed by the previous step's postcondition (a free
# variable stands for the intermediate), which is a sound over-approximation of the chain.
sc, off, w = fp("scale"), fp("offsetX"), fp("viewportWidth")
fx, tx, fy, ty = fp("from_x"), fp("to_x"), fp("from_y"), fp("to_y")
ns, cx, raw = fp("newScale"), fp("contentX"), fp("raw")
pos_scale = lambda x: And(fpGEQ(x, one), finite(x))          # I2-01: scales are in [1, max], finite
nonan = lambda x: Not(fpIsNaN(x))
def maxOff(scale):
    t = fpMul(RNE(), w, fpSub(RNE(), scale, one))
    return If(fpLT(t, zero), zero, t)
# step 1: contentX = (from.x + offsetX) / scale is not NaN
s = Solver(); s.add(finite(fx), nonan(off), fpGEQ(off, zero), Not(fpIsInf(off)), pos_scale(sc))
s.add(fpIsNaN(fpDiv(RNE(), fpAdd(RNE(), fx, off), sc)))
check("I2-02a contentX not NaN (from.x finite, offsetX finite >= 0, scale >= 1 finite)", s)
# step 2: raw = contentX * newScale - to.x is not NaN
s = Solver(); s.add(nonan(cx), pos_scale(ns), finite(tx))
s.add(fpIsNaN(fpSub(RNE(), fpMul(RNE(), cx, ns), tx)))
check("I2-02b contentX*newScale - to.x not NaN", s)
# step 3: maxOffsetX(newScale) >= 0 (not NaN), so coerceIn(0f, it) cannot throw; the result is in range
s = Solver(); s.add(finite(w), fpGEQ(w, zero), pos_scale(ns), nonan(raw))
mo = maxOff(ns)
v, thr = coerce_in_f(raw, zero, mo)
s.add(Or(fpIsNaN(mo), thr, fpIsNaN(v), fpLT(v, zero), fpGT(v, mo)))
check("I2-02c clampOffsetX: no throw, result in [0, maxOffsetX], not NaN (and may be +inf only if w*(s-1) is)", s)
s = Solver(); s.add(finite(w), fpGEQ(w, zero), pos_scale(ns), fpLEQ(ns, FPVal(5.0, F32)), fpIsInf(maxOff(ns)))
check("I2-02d witness: maxOffsetX is +inf for a finite but huge viewport", s, expect="sat")
# step 4: scrollDelta = from.y/scale - to.y/newScale not NaN
s = Solver(); s.add(finite(fy), finite(ty), pos_scale(sc), pos_scale(ns))
s.add(fpIsNaN(fpSub(RNE(), fpDiv(RNE(), fy, sc), fpDiv(RNE(), ty, ns))))
check("I2-02e scrollDelta not NaN", s)

# ---------- I2-03: listHeight ----------
# n = the uncorrected height (ZoomMath.kt:91); the fix (ZoomMath.kt:92) returns n + 1 when the
# Double product n * scale < viewportHeight. One query over the FP64 product did not finish in
# 36 min, so the proof is split: SMT lemmas on n below, the rest by the argument in
# docs/invariants/ui-feature.md I2-03:
#   (1) n <= 2^17 (I2-03n), so n.toDouble() * scale (17 + 24 significant bits) is exact and the
#       Double comparison is the exact real one;
#   (2) fl(h / s) >= h/s - 2^-8 (RNE error <= 2^-24 relative, h/s <= 2^16), so n >= h/s - 2^-8 and
#       n + 1 > h/s: the corrected height always covers h (exact); h <= 2^24 is a Float, so by
#       monotonicity of rounding the Float product covers it too;
#   (3) n + 1 is taken only when n * s < h with s >= 1, so n < h and n + 1 <= h: I2-03a carries over.
h = BitVec("viewportHeight", 32)
sc = fp("scale")
def list_height(h, sc):     # uncorrected n
    q = fpDiv(RNE(), fpSignedToFP(RNE(), h, F32), sc)
    c = fpRoundToIntegral(RTP(), q)
    i = fpToSBV(RTZ(), c, BitVecSort(32))
    return If(i < 1, BitVecVal(1, 32), i)
LH_MAX = 1 << 16   # A5: viewport heights up to 65,536 px
base = [h >= 0, h <= LH_MAX, fpGEQ(sc, one), fpLEQ(sc, FPVal(5.0, F32))]   # default range [1, 5]
s = Solver(); s.add(*base)
lh = list_height(h, sc)
s.add(Or(lh < 1, And(h >= 1, lh > h)))
check("I2-03a n in [1, max(1,h)] (no overflow, no 0 height; the fix keeps it, argument (3))", s)

s = Solver(); s.add(*base); s.add(list_height(h, sc) > (1 << 17))
check("I2-03n n <= 2^17 (so the fix's Double product is exact, argument (1))", s)

s = Solver(); s.add(*base, h >= 1)
lh = list_height(h, sc)
drawn = fpMul(RNE(), fpSignedToFP(RNE(), lh, F32), sc)      # height after the layer's scaleY
s.add(fpLT(drawn, fpSignedToFP(RNE(), h, F32)))
check("I2-03b witness: uncorrected n * scale < viewportHeight (float; why the fix adds a row)", s, expect="sat")

s = Solver(); s.add(*base, h >= 1)
lh = list_height(h, sc)
s.add(BV2Int(lh, is_signed=True) * fpToReal(sc) < BV2Int(h, is_signed=True))
check("I2-03c witness: uncorrected n * scale < viewportHeight (exact real)", s, expect="sat")
