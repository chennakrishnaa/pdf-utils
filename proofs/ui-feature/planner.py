"""I2-04, I2-06, I2-08: ReaderPlanner float/Long facts.

Transcribed Kotlin (feature/reader/ReaderPlanner.kt, engine/PdfPageRenderer.kt):

  ReaderPlanner.kt:135-142 pageRect:
      val w = itemWidthPx.toDouble(); val f = fit(dims, itemWidthPx)
      val pw = (dims.widthPt * f).let { if (it.isNaN() || it > w) w else it.coerceAtLeast(0.0) }
      if (pw >= w) return ItemRect(0f, 0f, itemWidthPx.toFloat(), ph.toFloat())
      val left = (w - pw) / 2
      return ItemRect(left.toFloat(), 0f, (left + pw).toFloat(), ph.toFloat())
  ReaderPlanner.kt:248-254 detailPlan: val pw = pr.width (= right - left, Float)
      (visible.left - pr.left).coerceIn(0f, pw)   <- throws if pw < 0
  PdfPageRenderer.kt:213  scaled(pt, scale) = ceil(pt.toDouble() * scale.toDouble()).toLong()
  ReaderPlanner.kt:316-325 pixelRect: w = scaledWidth(dims, scale) ...
      PixelRect(left.toInt(), top.toInt(), right.toInt(), bottom.toInt())   <- Long -> Int
  ReaderPlanner.kt:330-341 fitPixels:
      while (pixels > maxPixels && scale > Float.MIN_VALUE) { scale *= 0.98f; pixels = pixelsAt(scale) }
Preconditions used: itemWidthPx in [1, MAX_ITEM_WIDTH_PX = 8191] (ReaderScreen.kt:648 coerceIn);
dims within PdfReader.sanePageDims: 0 < side <= 2,880,000 pt (finite); scale <= MAX_SCALE = 16
(argued in the doc: every planned scale is min(..., MAX_SCALE) and only lowered afterwards).
"""
from z3 import *
from kt import F32, F64, check

def finite(x): return And(Not(fpIsNaN(x)), Not(fpIsInf(x)))

# ---------- I2-04 pageRect width >= 0 and inside the item ----------
wi = BitVec("itemWidthPx", 32)
pw = FP("pw", F64)
w = fpSignedToFP(RNE(), wi, F64)
s = Solver()
s.add(wi >= 1, wi <= 8191)
s.add(Not(fpIsNaN(pw)), fpGEQ(pw, FPVal(0.0, F64)), fpLT(pw, w))   # the branch with pw < w
left = fpDiv(RNE(), fpSub(RNE(), w, pw), FPVal(2.0, F64))
l32 = fpFPToFP(RNE(), left, F32)
r32 = fpFPToFP(RNE(), fpAdd(RNE(), left, pw), F32)
width = fpSub(RNE(), r32, l32)                 # ItemRect.width
s.add(Or(fpLT(width, FPVal(0.0, F32)), fpIsNaN(width), fpLT(l32, FPVal(0.0, F32)),
         fpGT(r32, fpSignedToFP(RNE(), wi, F32))))
check("I2-04 pageRect: 0 <= left, width >= 0, right <= itemWidth (so detailPlan's coerceIn(0f, pw) cannot throw)", s)

# ---------- I2-06 scaled sizes fit in Int ----------
pt, sc = FP("pt", F32), FP("scale", F32)
s = Solver()
s.add(fpGT(pt, FPVal(0.0, F32)), fpLEQ(pt, FPVal(2880000.0, F32)))
s.add(fpGT(sc, FPVal(0.0, F32)), fpLEQ(sc, FPVal(16.0, F32)))
prod = fpMul(RNE(), fpFPToFP(RNE(), pt, F64), fpFPToFP(RNE(), sc, F64))
c = fpRoundToIntegral(RTP(), prod)
s.add(fpGT(c, FPVal(2147483647.0, F64)))
check("I2-06 ceil(pt*scale) <= Int.MAX_VALUE for sane dims, scale <= 16 (pixelRect toInt exact)", s)

# ---------- I2-08 fitPixels terminates with scale > 0 ----------
k = FPVal(0.98, F32)
minv = fpBVToFP(BitVecVal(1, 32), F32)            # Float.MIN_VALUE (smallest subnormal)
nxt = fpMul(RNE(), sc, k)
s = Solver(); s.add(fpGT(sc, minv), finite(sc), fpEQ(nxt, sc))
check("I2-08a witness: scale *= 0.98f has fixed points above Float.MIN_VALUE (the loop guard alone does not end it)", s, expect="sat")

s = Solver(); s.add(fpGT(sc, FPVal(0.0, F32)), finite(sc), Or(fpGT(nxt, sc), Not(fpGT(nxt, FPVal(0.0, F32)))))
check("I2-08b for scale > 0: 0 < scale*0.98f <= scale (never grows, never reaches 0)", s)

s = Solver()
s.add(fpGT(sc, FPVal(0.0, F32)), finite(sc), fpEQ(nxt, sc))
s.add(fpGT(pt, FPVal(0.0, F32)), fpLEQ(pt, FPVal(2880000.0, F32)))
prod = fpMul(RNE(), fpFPToFP(RNE(), pt, F64), fpFPToFP(RNE(), sc, F64))
s.add(Not(fpEQ(fpRoundToIntegral(RTP(), prod), FPVal(1.0, F64))))
check("I2-08c at every fixed point of *0.98f a sane side is 1 px (pixels = 1 <= maxPixels: the loop has exited)", s)
