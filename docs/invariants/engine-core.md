# Implicit invariants of `engine/**` and `core/**` (task I1)

Tree: `overhaul` at 4760f04. Paths are relative to `app/src/main/java/app/venkat/offkit/`.
Proof scripts: `proofs/engine-core/*.py` (how to run them: `proofs/README.md`). Tests:
`app/src/test/java/app/venkat/offkit/invariants/engine/` (`ExhaustiveInvariantsTest`,
`RandomizedInvariantsTest`, `CounterexamplesTest`).

A Z3 proof holds only if the Kotlin lines quoted in its script were transcribed correctly; every
script quotes them with file:line for review. Floating-point steps that Z3 does not model are
abstracted to Reals with a stated error allowance, noted in the entry.

## Status totals

| Status | Count | Entries |
|---|---|---|
| PROVED (SMT) | 14 | 01, 03, 04, 05, 06, 07, 08, 09, 12, 14, 15, 21, 22, 23 |
| PROVED (exhaustive) | 7 | 02, 13, 20, 27 (real code over the whole domain); 33, 34, 35 (explicit-state model explored exhaustively, tied to the real code by tests) |
| PROVED (argument) | 14 | 10, 11, 16, 17, 18, 19, 24, 25, 26, 28, 29, 30, 31, 32 (each with a test of the real code) |
| COUNTEREXAMPLE | 0 | |
| TESTED ONLY | 0 | |
| OPEN | 0 | |
| **Total** | **35** | |

Also a path-level counterexample to the assumption A-INPUT: the UI-side output watch
(remote/RemoteEngine.kt:363) does not pass through the 1 GiB cap. It is harmless; see A-INPUT
below.

To run everything: `proofs/README.md` (Z3 scripts and the Python models) and
`./gradlew testDebugUnitTest --tests 'app.venkat.offkit.invariants.engine.*'`.

## Assumptions the proofs rest on

- **A-SIDE**: the gray page given to `PaddlePipeline.recognize` has sides <= `OcrLimits.MAX_SIDE`
  (30000). Established by `OcrPageOp.scaleFor` (ops/OcrPageOp.kt:250-264), which is itself only
  TESTED (I1-24); `PaddlePipeline.recognize` checks only `gray.size >= width * height`
  (ocr/paddle/PaddlePipeline.kt:47). Load-bearing for I1-12, I1-14 (the script shows I1-14 fails
  without it) and I1-13.
- **A-INPUT**: the PDF lengths used by `DecryptCopyOp.maxOutputBytes` and the `ObjStmScan`
  budget are <= 1 GiB (`ImageLimits.MAX_INPUT_PDF_BYTES`). Where the cap is enforced, path by path:
  - `ObjStmScan.check` (the budget's `size`, ObjStmScan.kt:424/456) is called only from
    `PdfInputs.openImpl` (engine/PdfInputs.kt:185), right after the cap at :179
    (`file.length() > MAX_INPUT_PDF_BYTES` -> OutOfMemory). Every engine open goes through
    `openImpl` (`open`, `openForReader`, :153/:171). The other entry, `lexToken` (:110-111), is a
    test hook with no caller in app/src/main. **Holds** (I1-23).
  - Engine side `DecryptCopyOp.kt:93`: the document was opened by `PdfInputs.openForReader`
    (DecryptCopyOp.kt:75), so the cap was checked on the same file. **Holds** (I1-22).
  - UI side `RemoteEngine.kt:363` (`outputWatch`, called at :339 before the request is sent):
    **does not pass through the cap**; the engine checks it only later. As a "every path passes
    the cap" claim this is a counterexample. It is harmless for the arithmetic: `I1-22b` proves
    no overflow for any length < 2^62 - 160 MiB, and no Android file system allows such a file
    (ext4: 16 TiB). An over-cap file is then refused by the engine (OutOfMemory) before any
    output is written. Severity: none.
  - Both checks read `length()` again later (ObjStmScan via `ch.size()`, DecryptCopyOp via
    `pdf.length()`): a file that grows between the check and the use would escape the cap. The
    inputs are app-private copies in `cache/jobs` that only the app writes, so this is not
    reachable from a file's content.
- **A-CLAMP**: every `TextBox` that reaches `BoxSampler.sample` has its corners in
  `[0, pageW] x [0, pageH]`: true for the only producer, `DbPostProcessor.boxes`
  (ocr/paddle/DbPostProcessor.kt:159-160, `coerceIn`; the corners are finite because
  `rx, ry > 0` and the moments are finite). `TextBox` is `internal`, so nothing else in the app
  builds one. Since G3 (I1-29) the sampler's region is in the page without it too; A-CLAMP
  is still needed for I1-14/I1-15 as proved.
- **A-KILL** (I1-34): `connector.kill(pid)` (Process.killProcess, same UID) really ends the
  engine process, so a call that gave up never shares a process with the next call. The model
  shows that without it a cancelled request can stop seeing its cancel (the next call's cancel
  overwrites `cancelledId`) and run on.
- **A-FP** (I1-12, I1-14): IEEE double rounding in a few sums and divisions is covered by a
  stated relative allowance (1e-9 and 1e-12) far above the real error bound.

## Inventory

### Image declared-size limits and the render gate (security limits, memory)

**I1-01 — `ImageLimits.dimensions`: `width * height` does not wrap.** PROVED (SMT),
`limits_arith.py`.
Relied on: engine/ImageLimits.kt:93. Established: the earlier `when` branches (:91-92) leave
only 1..MAX_EDGE (65500) for both. If false: a wrapped product could pass a pixel cap, i.e. a
decompression bomb gets past the gate.

**I1-02 — `ImageLimits.pngBytesPerPixel` is null or in 1..8 and equals the PNG table.**
PROVED (exhaustive), `ExhaustiveInvariantsTest.i1_02`: all colour types -1..300 and bit depths
-1..300 plus Int extremes, with and without tRNS (outside those ranges the `when`/`in` tests
return null by construction). Relied on: ImageLimits.kt:127 (multiplier of the sample-byte cap).
Established: ImageLimits.kt:136-147. If false: the 60 MB PNG sample cap would mis-measure.

**I1-03 — `ImageLimits.jpeg`: `width * height * components` does not wrap.** PROVED (SMT).
Relied on: ImageLimits.kt:113. Established: dimensions() OK (I1-01 guard), components in
{1,3,4} (:105, :149).

**I1-04 — `ImageLimits.png`: `width * height * bytesPerPixel` does not wrap.** PROVED (SMT),
using I1-02 for the 1..8 range. Relied on: ImageLimits.kt:127. Established: :123-126.

**I1-05 — `RenderImageGate.charge`: `pageCost += cost` does not wrap; between calls pageCost is
in [0, 1 GiB].** PROVED (SMT, inductive step; base pageCost = 0). Relied on:
ops/RenderImageGate.kt:518-522. Established: the per-image cap at :519, the page cap at :521
(`refuse()` throws), and cost >= 0 (I1-06, I1-07). If false: a page of many images could wrap
the page budget and render.

**I1-06 — `checkImage`: `w.toLong() * h * n * (bpc > 8 ? 2 : 1)` is positive and does not
wrap.** PROVED (SMT) given n in 1..32; n's range by case analysis of `components()`
(RenderImageGate.kt:599-626): every branch returns 1, 3 or 4, an ICC `N` only when in 1..32, a
DeviceN count `coerceIn(1, 32)`, or for Indexed `maxOf(1, components(base))` at depth < 2,
which by induction on depth is in 1..32. Relied on: :512. Established: :509-511.

**I1-07 — `jpx`: `w * h * c` and `w * h * minOf(c, 4)` do not wrap; the cost is positive.**
PROVED (SMT, in two steps: ranges after the guards on BitVecs, then the products). Relied on:
RenderImageGate.kt:565-567. Established: :562-563 and `sizAt` (:852-861: two u32 differences
and a 16-bit component count).

**I1-08 — predictor row check on `/Columns × /Colors × /BitsPerComponent` is faithful (it refuses
exactly when the true row is over 1 MiB).** **PROVED (SMT)** (was COUNTEREXAMPLE; fixed in F6).
Relied on: RenderImageGate.kt:589-593. Not established by the caller: `intOf` (:693-697) gives any
Int, so each factor is up to 2^31-1 and the product up to 2^93. The old check
`(columns * colors * bits + 7) / 8 > 1 MiB` wrapped: `/Columns 1073741824 /Colors 1073741824
/BitsPerComponent 16` (2^64 wraps to 0) passed the gate. Fix: `pixels = columns * colors` (< 2^62,
cannot wrap) is refused when over 2^23 (the limit in bits; bits >= 1) before it is multiplied by
`bits`, and below that the product is < 2^54. `limits_arith.py` proves the Kotlin verdict equals
the verdict on the 128-bit true row for every factor in 1..2^31-1 (re-run with z3 4.x/5.4: PROVED;
the old check modelled the same way gives a COUNTEREXAMPLE). Tests:
`CounterexamplesTest.i1_08_wrappedRowIsRefusedToo` (un-ignored, passes) and
`i1_08_control_largeRowIsRefused`. Severity was low: MuPDF refuses more than 32 colours when it
opens the predictor, so the gap only reached parameters MuPDF itself rejects.

**I1-09 — the Kotlin ASCII85 decoders (`Ascii85Input`, ObjStmScan's) give MuPDF's bytes although
their Int arithmetic wraps.** PROVED (SMT), `ascii85.py`, for full groups and partial groups of
2, 3, 4 digits. Relied on: RenderImageGate.kt:951-962, ObjStmScan.kt:352-380 (the gate reads the
JPEG header from these bytes; a different decode would vet a different header than MuPDF
decodes). Established: by being the same mod-2^32 operations as MuPDF's `unsigned int` code
(transcribed from filter-basic.c `next_a85d`; MuPDF's source is not in this repo, so that side
is from the 1.28 source as quoted in the script).

**I1-10 — `jpxSize` walks JP2 boxes forward only and its offsets do not wrap (it reads the SIZ
openjpeg would read, or returns null).** **PROVED (argument)** (was COUNTEREXAMPLE; fixed in
task F4). Relied on: RenderImageGate.kt `jpxSize` (`off += length`, loop test `off + 8 <= raw.size`).
Established: before `off += length` the walk returns null when `length > raw.size - off`. Loop
invariant `0 <= off <= raw.size` (both Longs, raw.size < 2^31): it holds at 0; a box is entered
only with `off + 8 <= raw.size`; `length >= header >= 8 > 0` (an XLBox >= 2^63 is negative as a
signed Long and already fails `length < header`), and after the new check `off + length <=
raw.size`, so the sum cannot wrap and `off` only grows. Hence `off.toInt()` is exact and every
read (`u32` at `o`, `o + 4`, the XL fields under `o + 16 <= raw.size`) is in bounds, and no box
behind the walk is read. The new check refuses only boxes that run past the end, after which the
old loop also ended with null, so results on every input whose arithmetic did not wrap are
unchanged; a wrapping input (an XL box past the end of the stream) now gives null, which the gate
treats like any malformed JPX: `jpx()` refuses the image (`jpxSize(raw) ?: refuse()`), the safe
side, and the page is refused rather than failing with an exception. openjpeg refuses such box
lengths too ("Cannot handle box sizes higher than 2^32"). Tests: `CounterexamplesTest.i1_10a_jpxSize_neverThrows`,
`CounterexamplesTest.i1_10b_jpxSize_readsOnlyForward` (were the counterexamples; pass),
`GateFunctionsPropertyTest.jpxSizeNeverThrowsOnAdversarialBoxLengths` (3000 seeded cases: LBox
0/1/small/near Int.MAX/0xFFFFFFFF, XLBox near Int.MAX/near Long.MAX/negative as signed/random,
hidden `jp2c` boxes, truncated buffers; never throws, equals an unbounded BigInteger reference
walk, and returns the generated size when a well-formed `jp2c` box comes first) and
`GateFunctionsPropertyTest.jpxSizeIsTheFirstCodestreamsSiz` (unchanged). No proof script models
this entry.

### Enhanced OCR (PaddleOCR) pipeline: arithmetic and indices

**I1-11 — `PilResize.coeffs`: each output position's window has at most `ksize` taps and lies
inside the input.** PROVED (argument), backed by `RandomizedInvariantsTest.i1_11` (3000 random
plus edge (in, out) pairs, read through reflection).
Relied on: ocr/paddle/PilResize.kt:45 (`kk[xx * ksize + x]`: a longer window would overwrite the
next position's coefficients, silently) and :73/:90. Established: :23-33.
*Proof.* Let s = support >= 1, c = center, a = c - s + 0.5, b = c + s + 0.5 (as computed).
xmin = max(0, trunc(a)), n = min(trunc(b), in) - xmin. If a >= 0, trunc = floor on both ends and
n <= floor(b) - floor(a) <= floor(b - a) + 1. If a < 0, xmin = 0 >= a and n <= floor(b) <= b - a
< floor(b - a) + 1. b - a = 2s up to one rounding of each sum, so b - a <= 2s(1 + 2^-52) and
floor(b - a) <= floor(2s) except when 2s is within 2^-50 below an integer, where floor(2s) is that
integer minus 1 and the bound gains 1. In every case n <= floor(2s) + 2 when 2s is non-integer
(floor(2s) + 2 <= 2 ceil(s) + 1 = ksize because 2 ceil(s) >= floor(2s) + 1), and n <= 2s + 1 =
ksize when s is an integer. xmin + n <= in by the clamp at :33, xmin >= 0 by :31. ∎

**I1-12 — PilResize's Int accumulator `ss` does not wrap and is >= 0 at `clip8`.** PROVED (SMT),
`paddle_arith.py`, under A-SIDE and A-FP. Relied on: PilResize.kt:72-73, :89-90, `clip8`.
Established: non-negative triangle weights normalised to sum 1, 22-bit fixed point, n <= 30000
taps (I1-11 and the clamp). Bound: 2^21 + 255 (2^22 + n/2) < 1.08e9.

**I1-13 — `PaddlePipeline.detSize`: both sides in 32..1600, multiples of 32.** PROVED
(exhaustive), `ExhaustiveInvariantsTest.i1_13`: every long side 1..30000 at its maximum (the
formula is monotone in the side for a fixed long side, argued in the test's KDoc), plus the
full grid up to 1700 x 1700. Relied on: PaddlePipeline.kt (detect: `FloatArray(3 * plane)`, the
det model's input shape, `PilResize` division by outSize). Under A-SIDE.

**I1-14 — `BoxSampler.reg`'s box-average sum (`Int`, 255 f^2) does not wrap.** PROVED (SMT)
under A-SIDE and A-CLAMP: f <= bh / 72, bh <= page diagonal, f <= the shorter side. Relied on:
ocr/paddle/BoxSampler.kt:59. Established: :46 and DbPostProcessor.kt:159-160. Without A-SIDE (only
`width * height <= Int.MAX`) Z3 finds a counterexample (page 208925 x 2903, f = 2902), so the
side cap is load-bearing. The OCR render never produces such a page (A-SIDE).

**I1-15 — every `gray[]` read in `BoxSampler.sample` is inside the page.** PROVED (SMT) under
A-CLAMP. Relied on: BoxSampler.kt:54, :59, :115-122. Established: :41-46 (coerceIn, min with pw,
max(1, ..), f <= region side) and the clamp of x/y at :64-65, :76-85, :95, :103, :107, :111 (NaN gives index 0).

**I1-16 — `BoxSampler.width` is in 1..3200 for any quad (NaN, infinities); a batch input is
bounded (6 x 3 x 48 x 3200 floats).** PROVED (argument): `min(MAX_WIDTH, max(1, v))` with
`NaN.toInt() = 0` and `±Inf.toInt()` saturating; the batch width is the max of these (or 320).
Backed by `RandomizedInvariantsTest.i1_16`. Relied on: PaddlePipeline.kt:107 (`chw`, the
`FloatArray` of a batch) and BoxSampler.kt:98-127 (writes `48 x stride`).

**I1-17 — `CtcDecoder.evidence`: a label's slot byte is in 1..254, never `EMPTY` (255); so its own
encoding is always accepted by `CtcEvidence.of` (it returns null only for the documented
reasons).** PROVED (argument): a label index i is appended only while the table has < 254
entries (CtcDecoder.kt:164), so i <= 253 and v = i + 1 <= 254 = table length bound, and
`v.toByte() and 0xFF == v`. The blank is 0, the empty slot 255. `CtcEvidence.of` (:100) accepts
v <= labels.length or v == EMPTY. Backed by `RandomizedInvariantsTest.i1_17_*` (random blocks,
and a 400-label span giving null, a 250-label span non-null).

**I1-18 — `CtcDecoder.topK` returns the K most probable classes, ties to the lower index.**
PROVED (argument): loop invariant over c: `p[0..filled)` is sorted descending and holds the
top-`filled` values of classes < c, with ties in index order (a later class is inserted only
past entries it strictly exceeds, `v > p[j-1]`, so an equal earlier class stays first; a full
list is entered only when `v > p[k-1]`, so an equal later class never displaces). Backed by
`RandomizedInvariantsTest.i1_17_18` against a full sort with frequent ties. Relied on: the
evidence the corrector scores (CtcDecoder.kt:98-119, `evidence` :147).

**I1-29 — `BoxSampler.sample` is total over every `TextBox` the type admits.**
**PROVED (argument)** (was COUNTEREXAMPLE; fixed in G3), `CounterexamplesTest.i1_29`.
It used to fail: a corner at +Infinity (or >= 2^31) made `ceil(..).toInt() + 1` wrap to
Int.MIN_VALUE, `rx1 - rx0` wrapped to a huge width and the read went far past the page. Now
the region end is clamped in Double before `toInt` (BoxSampler.kt:43-47:
`min(pw.toDouble(), ceil(..) + 1).toInt()`), the same value for every corner in Int range.
*Argument.* rx0 is in [0, pw - 1] (coerceIn). rx1 <= pw, and NaN gives 0. If rx0 >= 1 then no
corner is NaN (Kotlin `min` propagates NaN, giving rx0 = 0) and the largest corner is >= 1, so
rx1 >= 2: `rx1 - rx0` does not wrap, and regW = max(1, rx1 - rx0) has rx0 + regW <= pw (the
same for y). f <= min(regW, regH) as before, so box-average reads stay in the region, and the
bilinear indices are clamped to the region (a NaN coordinate gives index 0, I1-15). The test
runs 20,000 quads with corners drawn from infinities, NaN, +-2^31, 1e300 and in-page values on
three page sizes. Mutation: with the old `ceil(..).toInt() + 1` it fails on the first quad.
User-visible effect: none (A-CLAMP holds for the only producer).

### OCR file, wire and process limits

**I1-19 — the reply's evidence pool never exceeds `2 * OcrLimits.MAX_MARKS` entries (the
decoder drops the whole pool above that, EngineWire.kt:691).** PROVED (argument + test).
*Proof.* The only `PdfOcrText.Ok` the engine builds is at ops/OcrPageOp.kt:112 (grep of
app/src/main: the other construction is the decoder, EngineWire.kt:765). Its `marks` and
`fullMarks` are the third components of `OcrLimits.cleanMarked` (OcrPageOp.kt:108-109), which
stops adding at `out.size >= MAX_MARKS` (PdfPageRenderer.kt:420). The pool built by
`ocrBundle`/`encodeMarks` (EngineWire.kt:650-680) gets at most one new entry per mark
(`pool.getOrPut`), over the two lists, so it has at most 2 x MAX_MARKS = 4000 entries, which is
exactly what `decodePool` accepts. ∎ Tests (`WireBudgetTest.i1_19_*`, Robolectric Parcel):
cleanMarked caps 5000 marks to 2000; a reply with 2000 + 2000 distinct entries decodes with every
mark's evidence; one more entry (possible only by building `Ok` by hand) loses the whole pool, so
the cap is load-bearing.

**I1-20 — the OCR output file is at most `OcrLimits.MAX_FILE_BYTES`.** PROVED (exhaustive) +
argument: `ExhaustiveInvariantsTest.i1_20` runs the real UTF-8 encoder over all 0x110000 code
points that `OcrLimits.isAllowed` keeps: <= 3 bytes per UTF-16 unit. The file is
`filtered + full` (ops/OcrPageOp.kt:112), each cleaned to <= MAX_UNITS units (`OcrLimits.clean`)
and made only of allowed code points, hence <= 2 x MAX_UNITS x 3 = MAX_FILE_BYTES
(PdfPageRenderer.kt:374), the size RemoteEngine checks before reading.

**I1-21 — `EngineLimits.memoryLimitFor(total)` is positive for a positive RAM size.**
**PROVED (SMT)** (was COUNTEREXAMPLE; fixed in G3), `limits_arith.py` I1-21a-c,
`CounterexamplesTest.i1_21`. It used to give `memoryLimitFor(64) == 0` (`total / 100 * 40`
truncates); the result is now `coerceAtLeast(1)` (remote/EngineLimits.kt:166), which changes
nothing for total >= 100 (already positive and never wraps). Relied on: PdfUtilApp.kt:54 →
RemoteEngine's RSS watch (a 0 limit kills the engine on its first sample). User-visible effect:
none (`ActivityManager.MemoryInfo.totalMem` is never under 100 bytes on a real device).

**I1-22 — `DecryptCopyOp.maxOutputBytes` does not wrap.** PROVED (SMT) under A-INPUT; Z3 shows
the input cap is load-bearing (input 4.6e18 wraps). Relied on: ops/DecryptCopyOp.kt:93,
remote/RemoteEngine.kt:363 (output watch cap).

**I1-23 — `ObjStmScan` budget `2 * size + 64 MiB` does not wrap.** PROVED (SMT) under A-INPUT.
Relied on: ObjStmScan.kt:456.

**I1-24 — `OcrPageOp.scaleFor` returns a positive scale whose render is within MAX_PIXELS (12 M)
and MAX_SIDE (30000); in particular its unchecked exit after 64 shrink steps
(ops/OcrPageOp.kt:258-263) is never reached.** PROVED (argument), backed by
`ScaleForBoundaryTest` (deliberate boundary search: every Float exponent including subnormals
x 5 mantissas, paired with each other and with page sizes; sides within ulps of 7200 pt where
`w * 300/72` meets 30000; sizes within ulps of the 12 M pixel bound at 41 aspect ratios
2^-20..2^20; extreme ratios down to Float.MIN_VALUE x Float.MAX_VALUE; 200k random Float bit
patterns. It checks the caps AND that at most 2 shrink steps were used), and
`RandomizedInvariantsTest.i1_24`.
Relied on: A-SIDE (I1-12/13/14), OcrPageOp.kt:139-141 (`.toInt()` of the sizes).
Input bound: w, h are finite positive Floats, enforced by `pageDimsOf` (ops/RenderPageOp.kt:34),
the only source of `dims` at OcrPageOp.kt:137.
*Proof.* Let d0 = min(300/72, sqrt(12e6/(wh)), 30000/w, 30000/h) (exact reals). (1) Every term
is positive and >= 3.2e-35 because w, h <= 3.41e38 (so wh <= 1.17e77 in double, no overflow,
and wh >= 2e-90, no underflow to 0), hence above the smallest normal Float (1.18e-38): s0 and
every shrink step stay normal Floats, so each Float rounding has relative error <= 2^-24. (2) The
double evaluation of the terms (one division, one division + sqrt) and `toFloat` give
s0 <= d0 (1 + 6e-8). The step `s *= 0.999f` multiplies by 0.999f = 0.99900001287 and rounds, so
after k steps s_k <= d0 (1 + 6e-8) c^k with c = 0.99900001287 (1 + 2^-24) < 0.9990000725.
(3) `scaled` = ceil(pt.toDouble() * s.toDouble()): a product of two 24-bit significands is exact
in a double, so x = w s_k and y = h s_k are exact and pw = ceil(x), ph = ceil(y).
(4) Sides: x <= 30000 (1 + 6e-8) c^k; for k >= 1 this is <= 29970.003 < 30000, so pw, ph <= 30000;
for all k, x, y <= X = 30000.002. (5) Pixels: xy <= 12e6 (1 + 6e-8)^2 c^(2k) = P_k, and
pw ph < (x + 1)(y + 1) = xy + x + y + 1 with x + y <= X + P_k / X <= 30400.01 (for a fixed
product the sum is largest at the extreme side). For k = 2: P_2 <= 12e6 * 0.9960063 = 11,952,076,
so pw ph < 11,952,076 + 30,401.01 < 12,000,000. (6) pw, ph >= 1 because x, y > 0. So the loop
returns at the latest at its 3rd iteration (k = 2); the 64-iteration exit is unreachable. ∎

**I1-25 — `EngineWire.fitOcr`'s final fallback (EngineWire.kt:614, returned without measuring)
is within `MAX_REPLY_BYTES`.** PROVED (argument + test). `ocrBundle(r, [], {}, false, false)`
puts exactly the keys `kind` (the constant "ocrOk"), `units`, `fullUnits`, `truncated` (three
Ints): its parcel size does not depend on `r`. `WireBudgetTest.i1_25_fallbackIsSmall` measures
it with a real Parcel (<= 1024 bytes, key set exactly those four).

**I1-30 — every `encodeOcr` of an `Ok` reply is at most `MAX_REPLY_BYTES` when written to a
Parcel.** PROVED (argument + test). *Proof by the return paths of `fitOcr`
(EngineWire.kt:581-615):* `whole` is returned only if measured <= budget; in step 1 `bare` was
measured <= budget before the branch that can return it, and each prefix bundle is returned only
if measured <= budget; in step 2 a bundle is returned only if measured <= budget; step 3 is
measured; the only unmeasured return is the step-4 fallback, I1-25. ∎ Tests
(`WireBudgetTest.i1_30_*`): the worst case the engine can produce (2000 + 2000 marks each with a
distinct 512-step evidence entry, 3000 anchors of 64 units: about 20 MB of advisory data) and 60
random replies, all measured <= 256 KiB.

**I1-31 — what the encoder keeps is decoded as sent: units, fullUnits and truncated always; the
marks of each text either all (positions and kinds) or none, the full text's dropped before the
filtered text's; the anchors as a prefix; each surviving evidence entry equal.** PROVED (argument
+ test). The engine's marks satisfy every decoder condition (EngineWire.kt:722-748): cleanMarked
keeps them in order, non-overlapping, non-empty and within the cleaned text (PdfPageRenderer.kt:
418-426), the engine never sets `original` (only the UI makes CORRECTED marks), and its kinds are
known names. Its anchors satisfy `decodeAnchors`: `anchorWords` keeps only letters-only words
of MIN_ANCHOR_LENGTH..MAX_ANCHOR_UNITS units, at most MAX_ANCHORS (ocr/PaddleConfidenceFilter.kt:
84-100). Tested by `checkReply` in the I1-30 tests.

**I1-32 — `fitOcr` terminates.** PROVED (argument). Step 1: `n = n * 3 / 4` < n for n >= 1. Step
2: the outer loop is entered only with size > budget (else it has returned), so the inner loop
drops at least one entry per outer iteration, and `dropped` is bounded by `order.size`.

**I1-26 — `ImagePages.readKept`: the edit spans (metadata spans and rewrite spans, merged and sorted
at ImagePages.kt:106-107) are disjoint and within [2, end], so `k = span.start - pos >= 0`
(ImagePages.kt:154) and the final `end - pos >= 0`.** PROVED (argument + test).
*Proof.* `jpegScan` (ImagePages.kt:307-375) reads forward only. A span is recorded only for the
segment being read, as `[markerStart, r.pos + payload)`, where markerStart is the position of
that segment's first `FF`, and at most one span per segment (`if` / `else if`); the segment is
then skipped to exactly that span end (`r.skip(payload)`, or the scan returns null). So the next
markerStart is >= the previous span's end: spans are produced in strictly increasing,
non-overlapping order, the first at >= 2 (after SOI), and `end` = r.pos after the EOI marker,
which is past every span. Sorting the union of two sub-sequences of one ascending disjoint
sequence keeps it ascending and disjoint. ∎ Test: `ScannerInvariantsTest.i1_26` (20,000 random
JPEGs with JFIF/Exif/ICC/Adobe/Photoshop/COM/APPn/DQT/DHT segments, fill bytes, garbage between
segments, stuffed entropy data; over 10,000 of them with edits).

**I1-27 — ObjStmScan's ASCII decoder (`ObjStmScan.AsciiDecoder.decode`, ObjStmScan.kt:344-407)
writes at most 4 bytes per loop iteration, so the loop guard `o <= out.size - 4` (:347) keeps
every write inside `out`.** PROVED (exhaustive + argument).
*Argument.* One iteration consumes one input byte c and, by branch: a85 digit: 4 bytes when it
completes a group (count == 4), else 0; `z` at count 0: 4; `~`: 1, 2 or 3 bytes for count 2, 3,
4, else 0; other: 0 (white space, or `ended`). Hex: a second digit 1 byte, `>` with an odd digit
pending 1 byte, else 0. The count of bytes depends only on (mode, count, c), never on `word`, and
count is in 0..4 (a85) or 0..1 (hex) because each branch that increments it resets it at the
bound. With o <= out.size - 4 at the start of the iteration, at most 4 writes end at
o + 4 <= out.size. ∎ Exhaustive test (`ScannerInvariantsTest.i1_27_asciiDecoderWritesAtMostFourPerStep`)
over all (mode, reachable count, byte 0..255), with and without white space in the prefix, into
a 4-byte buffer: no out-of-range write, `produced` <= 4. Plus 20,000 random streams with random
chunking and buffer room.

**I1-28 — `RenderLimits.check`: `left.toLong() + width` and `ceil(pt * scale).toLong()` cannot
wrap; the comparison is right for every request and page.** PROVED (argument + test).
`left`, `top`, `width`, `height` are Ints, so the Long sums are < 2^32 (no wrap). `scaled`
(PdfPageRenderer.kt:213) multiplies two Floats as doubles (exact) and takes `ceil`; for finite
positive pt and scale in (0, 16] the product is <= 5.5e39, and Kotlin's `Double.toLong()`
saturates at Long.MAX_VALUE instead of wrapping, so a huge page compares as larger than any
request: the check never refuses wrongly nor accepts past a real edge. The pixel product is a
Long product of two Ints (< 2^62). Test: `ScannerInvariantsTest.i1_28` at the Int and Float
extremes (Float.MAX_VALUE and Float.MIN_VALUE pages, Int.MAX_VALUE offsets).

### Engine process ordering (RemoteEngine / EngineServer)

Model: `proofs/engine-core/remote_ordering.py` (plain Python, explicit states, breadth-first over
every interleaving). Each model also runs a broken variant of the mechanism, which must and does
give a counterexample; this shows the mechanism is load-bearing and the checker can find
violations. Tie to the real code: `RemoteOrderingTest` (Robolectric, real RemoteEngine and
EngineServer).

**I1-33 — a call accepts only the result of its own request, and request ids strictly increase
for the life of a RemoteEngine (across rebinds and kills).** PROVED (exhaustive model, 3 calls,
2946 states). Relied on: the caller of every `call()` decodes the bundle as the reply to its
request. Established: `nextId` is a RemoteEngine field incremented under `lock`
(remote/RemoteEngine.kt:168, :464), each attempt has its own queue and callback object
(:465-478), and the callback keeps an event only `if (requestId == id)`. The adversary in the
model delivers late results to old callbacks and invokes any callback with any issued id.
Variants: a session-wide queue with the filter, or a per-call queue without it, each fails under
that adversary (with the real server, which always answers on the request's own callback with
its own id, EngineServer.kt `handle`, either alone would do: the two are a double defence).
Test: `i1_33_eachCallGetsItsOwnResult_idsIncrease` (a service that sends a stale id on the new
callback and late results on every old callback before the right one; ids increase across
`release()`).

**I1-34 — on the server a request observes cancellation only through a cancel of its own id, and
while it runs a cancel it received is never overwritten.** PROVED (exhaustive model, 126 states)
under A-KILL. Relied on: ops return `Cancelled` and stop at the first `isCancelled()`
(EngineServer.kt `isCancelled() = clientGone || cancelledId.get() == id`). Established: run and
cancel are `oneway` on one binder (IEngineService.aidl), so they arrive in the order sent. One
worker thread runs requests in order (EngineServer.kt:64). The client cancels only its current
request (RemoteEngine.kt:596-603) and then either receives the result or kills the process.
Variant "kill fails": request 0 is cancelled, the next call sends run(1), cancel(1) to the same
process, and request 0 runs on with `cancelledId = 1`. Test: `i1_34_onlyOwnCancelStopsARequest`
(cancels of ids 4, 6 and Long.MIN_VALUE + 1 during request 5 do not stop it; cancel(7) stops 7).

**I1-35 — a death of the engine during a call is never missed: the call either sees `lost` when
it starts (and retries on a new binding) or finds `Event.Lost` in its own queue.** PROVED
(exhaustive model of the four @Volatile accesses under sequential consistency, JLS 17.4.4).
Relied on: the wait loop ends on Lost instead of running to its time limit. Established: the
attempt publishes its queue BEFORE reading `lost` (RemoteEngine.kt:465-470); `markLost` writes
`lost` BEFORE reading `events` (:143-146). Variant (read `lost` first): the death is missed (trace
in the script output). Test: `i1_35_deathAroundCallStartIsNeverMissed` (150 calls, each racing a
death 0-2 ms after the bind; every call ends EngineCrashed/EngineUnavailable in < 5 s against a
60 s limit).

## Left out

Assigned to another worker: the rest of `core/` (`RecentFiles`, `DisplayNames`, `UriIo`,
`JobViewModel`, `PdfJobs`, `TextExport`/`DocxWriter`, `PdfReader`). Not inventoried here: the
`ObjStmScan` tokenizer state machine, `ObjectGraph` budgets, `ColorSpaceGate`, `ReadingOrder`,
`CompressOp` resample sizes, `ImagePages` page geometry (Float layout), and the wait loop's time
accounting in RemoteEngine (freeze discounts, `FROZEN_DEATH_GAP_MS` classification), which
would need a timed model.
