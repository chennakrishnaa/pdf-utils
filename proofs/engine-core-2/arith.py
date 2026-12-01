"""
Z3 proofs of the arithmetic invariants of docs/invariants/engine-core-2.md:
I3-05, I3-06, I3-11, I3-12, I3-13, I3-19.

Each check asserts the NEGATION of the invariant under the preconditions the Kotlin code
establishes, and prints PROVED on unsat or the model on sat. Kotlin Int = 32-bit, Long = 64-bit
two's complement BitVecs (wrap-around; overflow detected with BVAddNoOverflow & co.); Double is
IEEE binary64 (Z3 FP theory, round-to-nearest-even as the JVM). `roundToInt()` on a non-negative
double is Math.round = floor(x + 1/2) computed exactly; `ceil` is exact.

The proof is only as good as the transcription of the Kotlin lines quoted above each check
(tree 1e9ec0a; paths relative to app/src/main/java/app/venkat/offkit/).
"""
from z3 import (BitVec, BitVecVal, BVAddNoOverflow, BVAddNoUnderflow, BVMulNoOverflow,
                BVMulNoUnderflow, If, Not, Or, And, Solver, sat, unsat, SignExt, ULE,
                FP, FPSort, Float64, Float32, RNE, fpToFP, fpSignedToFP, fpMul, fpDiv, fpToReal,
                fpIsNaN, fpIsInf, fpLEQ, fpGT, fpLT, fpMin, FPVal, ToInt, ToReal, Real, Int,
                IntVal, RealVal, fpGEQ, BoolVal, BV2Int, Extract, ZeroExt)

L, I = 64, 32


def report(name, s, timeout_ms=600_000):
    s.set("timeout", timeout_ms)
    r = s.check()
    if r == unsat:
        print(f"{name}: PROVED", flush=True)
    elif r == sat:
        print(f"{name}: COUNTEREXAMPLE {s.model()}", flush=True)
    else:
        print(f"{name}: UNKNOWN ({s.reason_unknown()})", flush=True)


def add_ovf(a, b):
    return Or(Not(BVAddNoOverflow(a, b, True)), Not(BVAddNoUnderflow(a, b)))


def mul_ovf(a, b):
    return Or(Not(BVMulNoOverflow(a, b, True)), Not(BVMulNoUnderflow(a, b)))


def i2l(x):
    return SignExt(L - I, x)


def LV(v):
    return BitVecVal(v, L)


def IV(v):
    return BitVecVal(v, I)


# ---------------------------------------------------------------------------------------------
# I3-05  ObjStmScan.refBefore / digits / pow10   (engine/ObjStmScan.kt:666-702)
#   val from = maxOf(0L, o - BACK)                          // BACK = 48
#   val n = maxOf(0, ch.read(back, from))                   // 0..48 (buffer of 48)
#   var i = minOf(n.toLong(), o - from).toInt() - 1
#   fun c(k: Int) = if (k >= 0) b[k].toInt() and 0xFF else -1
#   fun digits(): Long { var v = 0L; var count = 0
#       while (c(i) in '0'.code..'9'.code && count < 10) { v += (c(i) - '0'.code) * pow10(count); count++; i-- } ...
#   private fun pow10(k: Int): Long { var r = 1L; repeat(k) { r *= 10 }; return r }
#   i only decreases (i-- in digits, `while (isWhite(c(i))) i--`).
# (a) the first index is <= 47 (so every b[k] with 0 <= k <= i is in range):
o, n = BitVec("o", L), BitVec("n", L)
s = Solver()
frm = If(o - LV(48) > LV(0), o - LV(48), LV(0))
s.add(o >= 0, n >= 0, n <= 48)                       # ByteBuffer.allocate(48): read <= 48
d = o - frm
i0 = If(n < d, n, d) - 1                              # minOf(...).toInt() - 1 (value < 2^31: no truncation)
s.add(Or(i0 > LV(47), i0 < LV(-1)))
report("I3-05a refBefore: first index in [-1, 47]", s)

# (b) digits(): 10 unrolled steps of v += digit * pow10(count) never wrap; v <= 9_999_999_999.
s = Solver()
v = LV(0)
ovf = []
p = LV(1)
pows = []
for k in range(10):
    pows.append(p)
    if k < 9:
        ovf.append(mul_ovf(p, LV(10)))
        p = p * LV(10)
for k in range(10):
    dk = BitVec(f"d{k}", I)
    s.add(dk >= 0, dk <= 9)
    prod = i2l(dk) * pows[k]                          # Int * Long -> Long
    ovf.append(mul_ovf(i2l(dk), pows[k]))
    ovf.append(add_ovf(v, prod))
    v = v + prod
s.add(Or(Or(ovf), v > LV(9_999_999_999), v < 0))
report("I3-05b digits()/pow10: no Long wrap, v in [0, 10^10)", s)

# (c) refBefore's window path (ObjStmScan.kt:671-675) reads the same bytes as the plain path:
#   if (search.holds(from, o)) { b = search.bytes; base = (from - search.start).toInt(); i = (o - from).toInt() - 1 }
#   else { n = maxOf(0, ch.read(back, from)); b = back.array(); base = 0; i = minOf(n.toLong(), o - from).toInt() - 1 }
#   fun c(k: Int) = if (k >= 0) b[base + k].toInt() and 0xFF else -1
#   fun holds(from: Long, end: Long): Boolean = from >= start && end <= start + len   (:444)
#   The window holds file[start + j] at bytes[j] for j < len, len in 0..CHUNK (one positional read,
#   Window.at, :431-442). The rest of refBefore uses only i, c(k) for k <= i (i only decreases) and `from`.
#   So both paths give the same Ref if they start at the same i and c(k) reads the same file byte
#   for every 0 <= k <= i0, in range of its array. ASSUMPTION A-READ: the plain path's positional read
#   fills `back` up to the end of the file (n = min(48, size - from)), as FileChannel does on a
#   regular file; `o` (an `obj` start) is < size.
CH = 64 * 1024
o, start, ln, size, k = (BitVec(x, L) for x in ("o", "start", "len", "size", "k"))
s = Solver()
frm = If(o - LV(48) > LV(0), o - LV(48), LV(0))
s.add(o >= 0, o < size, size <= LV(1 << 62), start >= 0, ln >= 0, ln <= LV(CH), start + ln <= size)
s.add(frm >= start, o <= start + ln)                       # search.holds(from, o)
n_plain = If(size - frm < LV(48), size - frm, LV(48))      # A-READ
iw = o - frm - 1                                           # window path's i
ip = If(n_plain < o - frm, n_plain, o - frm) - 1           # plain path's i
base = frm - start
bad = Or(
    iw != ip,                                              # same start index
    base < 0, base > LV(CH),                               # base fits the window (and an Int)
    And(k >= 0, k <= iw, Or(base + k < 0, base + k >= ln,  # window read in range ...
                            start + base + k != frm + k,   # ... and is file[from + k]
                            k >= n_plain)),                # plain read in range (back[k] = file[from + k])
)
s.add(bad)
report("I3-05c refBefore window path: same i, same file bytes, indices in range", s)

# (d) nextObj's window skip (:532-536, skipInWindow :557-579) finds the same `obj` starts as stepping p one
# byte at a time: zeroBytes (:594) marks exactly the bytes of the little-endian word that are `o`
# or `#`, and every skipped byte makes objAt (:597-612) return -1 (mayStartObj, :583-590, false).
#   private inline fun zeroBytes(x: Long): Long = (((x and ALL_7F) + ALL_7F) or x or ALL_7F).inv()
#   var m = zeroBytes(v xor ALL_O) or zeroBytes(v xor ALL_HASH)
v = BitVec("v", 64)
ALL7F, ALLO, ALLH = (BitVecVal(x, 64) for x in (0x7f7f7f7f7f7f7f7f, 0x6f6f6f6f6f6f6f6f, 0x2323232323232323))
def zb(x):
    return ~(((x & ALL7F) + ALL7F) | x | ALL7F)
m = zb(v ^ ALLO) | zb(v ^ ALLH)
s = Solver()
conds = []
for j in range(8):
    byte = Extract(8 * j + 7, 8 * j, v)
    hit = Or(byte == 0x6f, byte == 0x23)
    conds.append(Extract(8 * j + 7, 8 * j, m) != If(hit, BitVecVal(0x80, 8), BitVecVal(0, 8)))
s.add(Or(conds))
report("I3-05d skipInWindow mask: 0x80 exactly in the bytes that are 'o' or '#'", s)

# (e) a byte where mayStartObj is false (inside the window, next byte known) cannot start objAt's
# match: objAt's first letter needs x == 'o' then (second letter) next == 'b' or '#';
# or x == '#' then hexDigit(next) * 16 + l == 'o' (0x6f), so hexDigit(next) == 6, so next == '6'.
x, nx, lo = BitVec("x", 8), BitVec("next", 8), BitVec("l", 32)
def hexd(c):
    c32 = ZeroExt(24, c)
    return If(And(c >= 0x30, c <= 0x39), c32 - 0x30,
              If(And(c >= 0x61, c <= 0x66), c32 - 0x61 + 10,
                 If(And(c >= 0x41, c <= 0x46), c32 - 0x41 + 10, BitVecVal(-1, 32))))
may = If(x == 0x6f, Or(nx == 0x62, nx == 0x23), And(x == 0x23, nx == 0x36))
first_ok_then_second = Or(
    And(x == 0x6f, Or(nx == 0x62, nx == 0x23)),            # 'o' literal, then 'b' literal or '#'
    And(x == 0x23, hexd(nx) >= 0, lo >= 0, lo <= 15, hexd(nx) * 16 + lo == 0x6f),  # '#6f' / '#6F'
)
s = Solver()
s.add(Not(may), first_ok_then_second)
report("I3-05e bytes skipInWindow skips cannot start an `obj` (objAt would return -1)", s)

# ---------------------------------------------------------------------------------------------
# I3-06  ObjStmScan byte counters (engine/ObjStmScan.kt:863-871 countRaw, :883-900 decode)
#   countRaw: val limit = minOf(size, d + maxStream + 1); var p = d; while (p < limit && ...) p++
#             val n = p - d; if (n > maxStream || totalOut + n > maxTotal) tooLarge()
#             totalOut += n; rawTotal += n
#   decode:   measure(...) { out, read -> if (out > maxStream || read > maxStream) tooLarge()
#                 if (totalOut + out > maxTotal || totalIn + read > maxTotal) tooLarge() }
#             totalOut += m[0]; totalIn += m[1]
#   measure returns the last checked `out` (it is checked right after every `out += got` / `out += r`),
#   and inflater input `bytesRead` that may have grown by at most 2 * CHUNK past the last checked
#   value (one setInput of <= CHUNK bytes plus <= CHUNK left over) when it breaks on a
#   DataFormatException. Defaults: maxStream = 16 MiB, maxTotal = 64 MiB; size <= 1 GiB (A-INPUT, I1).
#   Inductive invariant: 0 <= totalOut <= maxTotal, 0 <= rawTotal <= totalOut, 0 <= totalIn <= maxTotal + 2*CHUNK.
MS, MT, CH = 16 << 20, 64 << 20, 64 * 1024
tO, tI, rT, size, dd, pp = (BitVec(x, L) for x in ("tO", "tI", "rT", "size", "dd", "pp"))
inv = And(tO >= 0, tO <= MT, rT >= 0, rT <= tO, tI >= 0, tI <= MT + 2 * CH)
s = Solver()
s.add(inv, size >= 0, size <= (1 << 30), dd >= 0, dd <= size + 2)
lim = If(size < dd + MS + 1, size, dd + MS + 1)
s.add(pp >= dd, Or(pp == dd, pp <= lim))            # loop exits with d <= p <= max(d, limit)
nn = pp - dd
passed = Not(Or(nn > MS, tO + nn > MT))
tO2, rT2 = tO + nn, rT + nn
s.add(passed)
s.add(Or(add_ovf(tO, nn), add_ovf(dd, LV(MS + 1)),
         Not(And(tO2 >= 0, tO2 <= MT, rT2 >= 0, rT2 <= tO2, tI >= 0, tI <= MT + 2 * CH))))
report("I3-06a countRaw keeps the counters in range, no wrap", s)

out, rd, rdRet = BitVec("out", L), BitVec("rd", L), BitVec("rdRet", L)
s = Solver()
s.add(inv, out >= 0, rd >= 0, rdRet >= rd, rdRet <= rd + 2 * CH)
s.add(Not(Or(out > MS, rd > MS)), Not(Or(tO + out > MT, tI + rd > MT)))  # the last check passed
tO3, tI3 = tO + out, tI + rdRet
s.add(Or(add_ovf(tO, out), add_ovf(tI, rdRet),
         Not(And(tO3 >= 0, tO3 <= MT, rT >= 0, rT <= tO3, tI3 >= 0, tI3 <= MT + 2 * CH))))
report("I3-06b decode keeps the counters in range, no wrap", s)

# ---------------------------------------------------------------------------------------------
# I3-11  resample size (engine/ImagePages.kt:481-501 encodeJpeg; engine/ops/CompressOp.kt:139-141)
#   val scale = minOf(1.0, level.maxLongEdgePx.toDouble() / max(img.width, img.height))
#   val nw = max(1, (img.width * scale).roundToInt())
#   val nh = max(1, (img.height * scale).roundToInt())
#   `img.width * scale` is Int * Double: the Int is widened exactly (< 2^53).
#   Preconditions: 1 <= w, h <= 40_000_000 (A-GATE: 65,500 for ImagePages; w*h <= 40M for
#   CompressOp, so each side <= 40M); maxLongEdgePx in {2000, 1500, 1000} (CompressionLevel),
#   checked here for any M in 1..100_000.
#   Claim: nw <= w and nw <= M when w is the long side (likewise nh); nw >= 1 by max(1, ..).
#   Floating point is modelled by the standard error bound (A-FP): every IEEE double operation in
#   round-to-nearest returns exact * (1 + e) with |e| <= 2^-53, valid here because every operand
#   and result is a normal double (ints < 2^53 are exact; M / L >= 1/40e6, far above 2^-1022).
#   A bit-precise FP query of the same lines did not finish in 10 minutes.
U = RealVal(2) ** -53
w_, L_, M_ = Int("w"), Int("L"), Int("M")
e1, e2 = Real("e1"), Real("e2")
s = Solver()
s.add(w_ >= 1, w_ <= 40_000_000, L_ >= w_, L_ <= 40_000_000, M_ >= 1, M_ <= 100_000)
s.add(e1 >= -U, e1 <= U, e2 >= -U, e2 <= U)
q = ToReal(M_) / ToReal(L_) * (1 + e1)                # M.toDouble() / L   (one rounding)
scale = If(q < 1, q, RealVal(1))                       # minOf(1.0, q): exact selection
x = ToReal(w_) * scale * (1 + e2)                      # w * scale          (one rounding)
r = ToInt(x + RealVal("1/2"))                          # Math.round(x) = floor(x + 1/2), x >= 0
nw = If(r < 1, IntVal(1), r)                           # max(1, ..)
s.add(Or(nw > w_, nw > M_, nw < 1))
report("I3-11 resample: 1 <= nw <= w and nw <= maxLongEdgePx (never upscales)", s)

# ---------------------------------------------------------------------------------------------
# I3-12  core/ImageNormalizer.kt:150-151 (decodeWithBitmapFactory)
#   var sample = 1
#   while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_LONG_EDGE_PX) sample *= 2   // 4096
#   Precondition: outWidth, outHeight > 0 (checked at :148), so m = max(..) in 1..Int.MAX_VALUE.
#   Unrolled 32 times (more than an Int can double); claim: the loop has exited after at most 19
#   doublings, sample never wrapped, and the exit value satisfies m / sample <= 4096.
mI = BitVec("m", I)
s = Solver()
s.add(mI >= 1)
smp = IV(1)
running = BoolVal(True)
bad = []
for k in range(32):
    cond = And(running, mI / smp > IV(4096))         # bvsdiv: truncating, as Kotlin Int `/`
    bad.append(And(cond, mul_ovf(smp, IV(2))))
    bad.append(And(cond, IV(k) >= IV(19)))           # a 20th doubling would be needed
    smp = If(cond, smp * IV(2), smp)
    running = cond
s.add(Or(Or(bad), mI / smp > IV(4096), smp > IV(1 << 19), smp < IV(1)))
report("I3-12 sample loop: <= 19 doublings, no wrap, m / sample <= 4096", s)

# ---------------------------------------------------------------------------------------------
# I3-13  engine/ObjectGraph.kt:66-92 (Budget)
#   class Budget(private val maxRefs: Int = MAX_REFERENCES, private val maxMillis: Long = MAX_WALK_MILLIS)
#   private var deadline = System.nanoTime() + maxMillis * 1_000_000
#   fun spend() { spent++; if (spent > maxRefs) throw ...; ... }
#   fun spend(n: Int) { require(n >= 0); if (n.toLong() + spent > maxRefs) throw ...; spent += n; ... }
#   Constructed with (2_000_000, 3_000) everywhere except RenderImageGate (100_000, 2_000).
#   Inductive invariant: 0 <= spent <= maxRefs after every call that returns normally.
mR, sp, nI = BitVec("maxRefs", I), BitVec("spent", I), BitVec("n", I)
s = Solver()
s.add(Or(mR == 2_000_000, mR == 100_000), sp >= 0, sp <= mR)
sp1 = sp + 1
ok1 = Not(sp1 > mR)                                   # spend() returns normally
s.add(Or(add_ovf(sp, IV(1)), And(ok1, Or(sp1 < 0, sp1 > mR))))
report("I3-13a spend(): no wrap, spent stays in [0, maxRefs]", s)

s = Solver()
s.add(Or(mR == 2_000_000, mR == 100_000), sp >= 0, sp <= mR, nI >= 0)
ok2 = Not(i2l(nI) + i2l(sp) > i2l(mR))
spn = sp + nI
s.add(ok2, Or(add_ovf(sp, nI), spn < 0, spn > mR))
report("I3-13b spend(n): no wrap, spent stays in [0, maxRefs]", s)

# spend() with maxRefs = Int.MAX_VALUE would wrap (the bound matters only for a caller passing it):
s = Solver()
s.add(mR == 2**31 - 1, sp >= 0, sp <= mR, Not(sp + 1 > mR), (sp + 1) < 0)
report("I3-13c (control, expect COUNTEREXAMPLE) spend() with maxRefs = Int.MAX_VALUE wraps", s)

nano, mm = BitVec("nanoTime", L), BitVec("maxMillis", L)
s = Solver()
s.add(Or(mm == 3_000, mm == 2_000), nano <= LV(2**63 - 1 - 3_000_000_000))   # A-NANO
s.add(Or(mul_ovf(mm, LV(1_000_000)), add_ovf(nano, mm * LV(1_000_000))))
report("I3-13d deadline = nanoTime() + maxMillis * 1e6 does not wrap under A-NANO", s)

s = Solver()
s.add(Or(mm == 3_000, mm == 2_000))
s.add(Or(mul_ovf(mm, LV(1_000_000)), add_ovf(nano, mm * LV(1_000_000))))
report("I3-13e (control, expect COUNTEREXAMPLE) the deadline wraps without A-NANO", s)

# ---------------------------------------------------------------------------------------------
# I3-19  engine/PdfPageRenderer.kt:213 and :228-231 (RenderLimits.scaled, check)
#   private fun scaled(pt: Float, scale: Float): Long = ceil(pt.toDouble() * scale.toDouble()).toLong()
#   r.left.toLong() + r.width > scaledWidth(dims, r.scale)        // left, width: Int
#   Preconditions: check() reaches the dims test only with scale finite in (0, 16] (:225);
#   A-SANE: pt in [1, 2_880_000] (PdfReader.sanePageDims, core/PdfReader.kt:750-754).
#   (a) the double product of two floats is exact (24 + 24 bits < 53), so ceil sees the real product;
#   (b) the result is in [1, 46_080_000], so it fits an Int and `toLong()` is exact.
#   (a) exactness, by argument (a bit-precise FP query did not finish in 10 minutes): a finite
#   Float is m * 2^e with |m| < 2^24, so the product of two is m1*m2 * 2^(e1+e2) with |m1*m2| < 2^48
#   <= 2^53 and exponent >= -298 > -1074: representable exactly as a double, so the Double
#   multiplication does not round and ceil sees the real product.
#   (b) range, in Z3 over the reals (the product is exact by (a)):
pt, sc, pr = Real("pt"), Real("scale"), Real("pr")
s = Solver()
s.add(pt >= 1, pt <= 2_880_000, sc > 0, sc <= 16, pr == pt * sc)
c = -ToInt(-pr)                                       # ceil
s.add(Or(c < 1, c > 46_080_000))
report("I3-19a scaled(): ceil(pt * scale) in [1, 46_080_000] for sane dims (fits an Int)", s)

lf, wd = BitVec("left", I), BitVec("width", I)
s = Solver()
s.add(add_ovf(i2l(lf), i2l(wd)))
report("I3-19b left.toLong() + width never wraps", s)
