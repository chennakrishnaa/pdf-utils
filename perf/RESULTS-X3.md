# X3: Enhanced OCR Kotlin pre/post-processing, bit-identical speed-ups

Kept: 67991a1 (BoxSampler, 1.37x) and 3ea5981 (CtcDecoder, 1.34x). Their outputs are the same as
before, bit for bit.

**Not kept: PilResize (c42a7cd) and DbPostProcessor (05a648c).** Both changes were bit-identical
too. Measured on twocol they gave 1.02x (PilResize) and 0.99x (DbPostProcessor), which is within
noise, so they were reverted (5a39e39) rather than merged as added complexity. Their measurements
stay below as the record.

## Method

- **Old against new, in one JVM.** Each original file was frozen as a throwaway test source
  (`X3Old*`, not committed). A throwaway A/B bench ran old then new in turn on the three fixture
  pages: paras, twocol and symbols at 300 dpi, 2480x3509, with replayed model outputs. Each side
  had 5 warm-up rounds, then 30 interleaved rounds (A, B, A, B, ...).
- **Machine.** 8 cores, shared with other workers. The load average was 4.7 to 8.3 during the
  runs, so the absolute times are noisy. The final run's numbers are below. An earlier run with
  the other OCR suites running in parallel gave lower BoxSampler factors (1.09-1.24); that run is
  not used.
- **Factors.** Factor = old / new, from the median and from the minimum. The figures are not
  rounded up.

## Before / after (final interleaved run)

| function | page | old median / min (ms) | new median / min (ms) | factor median / min |
|---|---|---|---|---|
| BoxSampler.sample (all boxes) | twocol, 124 boxes | 70.00 / 65.68 | 50.99 / 45.33 | **1.37 / 1.45** |
| | paras, 21 boxes | 18.00 / 16.29 | 13.46 / 11.01 | 1.34 / 1.48 |
| | symbols, 44 boxes | 29.95 / 26.82 | 20.77 / 17.78 | 1.44 / 1.51 |
| PilResize.resize 2480x3509 -> 1120x1600 | twocol | 42.15 / 38.66 | 41.18 / 36.83 | **1.02 / 1.05** |
| | paras | 40.74 / 35.34 | 39.08 / 33.63 | 1.04 / 1.05 |
| | symbols | 39.46 / 35.81 | 36.98 / 33.02 | 1.07 / 1.08 |
| CtcDecoder.decode (all crops) | twocol, 13,494 steps x 438 | 21.52 / 18.29 | 16.00 / 13.80 | **1.34 / 1.32** |
| | paras, 3,897 steps | 5.27 / 4.69 | 3.76 / 3.38 | 1.40 / 1.39 |
| | symbols, 6,066 steps | 7.03 / 6.52 | 5.34 / 5.02 | 1.32 / 1.30 |
| DbPostProcessor.boxes, map 1120x1600 | twocol | 12.35 / 11.56 | 12.46 / 10.90 | **0.99 / 1.06** |
| | paras | 8.98 / 8.08 | 8.22 / 7.57 | 1.09 / 1.07 |
| | symbols | 9.66 / 8.82 | 9.34 / 8.45 | 1.03 / 1.04 |

## Whole OCR page

On twocol, the kept changes save about 19 ms (BoxSampler) and 5.5 ms (CtcDecoder) by their
medians: about 24.5 ms in all. The page takes 5.26 s end to end (BASELINE), so the saving is
about **0.5% of the page**. On paras (1.72 s) the saving is about 6 ms, or 0.35%. The reverted
PilResize and DbPostProcessor changes would have added about 1-2 ms on twocol, which is within
noise. ONNX Runtime
inference is the rest, as expected. The estimates in BASELINE.md (#4: 3-6x, #5: 2-4x, #6: 2-3x,
#8: about 2x) assumed changes to the arithmetic, which the bit-identical bar rules out.

## What changed

- **BoxSampler**
  - Box averages (f >= 2) are cached per region cell. The cache is used only when it has no more
    cells than 4 x 48 x width reads. Each cached value is the same `s * inv`.
  - The per-column terms `ax + gu*ux` and `ay + gu*uy` are precomputed. They are the left
    operands of the same left-to-right sums.
  - When f == 1 the division by f is skipped. `v / 1.0 == v` exactly, NaN included.
  - The pixels are read directly when f == 1.
  - `/ 0.5f` became `* 2f`. Dividing by a power of two is exact, so the result is the same.
  - When vx (or uy) is exactly ±0, a column's x (or a row's y) is computed once, because
    `gv * vx` is then the same signed zero in every row. In practice DB boxes are rarely exactly
    axis-aligned, so this path seldom applies.
- **PilResize (reverted, within noise)**: the vertical pass ran rows outer, with an `IntArray` row accumulator. Each
  column still adds its taps in the same order, and the sums are Int sums, which cannot wrap
  (I1-12).
- **CtcDecoder**
  - The argmax is fused into the `topK` scan: one pass, with the same `>` test from class 0, so
    the first maximum still wins. Classes past the Short cap are scanned afterwards.
  - The alternatives are read off the step's top K, before quantisation, when two conditions
    hold: no NaN was seen, and at least 3 eligible entries are present. Both rankings are by
    value, ties to the lower index (I1-18). Otherwise the old full scan runs.
- **DbPostProcessor.boxes (reverted, within noise)**: count, probability sum and the x/y sums
  were accumulated in the
  labelling's second pass. It visits the pixels in the same raster order. The public `label` is
  unchanged.

## Differential checks (old vs new, zero differences)

- **Fixture pages, end to end:** 3 pages. Resize: 3 resizes. Boxes: 3 maps. Sampling: 189
  boxes. Decoding: 189 crops. 0 diffs.
- **BoxSampler:** 6,200 random cases, 0 diffs.
  - Sizes: 1xN, Nx1, 1x1 and up to 1200x1200 pages.
  - Quads: rotated, skewed and axis-aligned, with corners on the page edge. 1,280 cases are tall
    enough for f >= 2.
  - 500 cases have unclamped, Inf or NaN corners. 10 of them threw the same exception class at
    the same point; the destination was also compared after the throw.
  - Exception messages are not compared: the JIT's fast-throw makes the old code's message null
    after many throws.
- **PilResize:** 6,000 random cases, 0 diffs.
  - Sizes 1..400, both upscaling and downscaling, and same-size axes.
  - Contents: all 0, all 255 and random.
  - The cancellation checks compare the call sequences.
- **CtcDecoder:** 8,020 random cases, 0 diffs.
  - Shapes: 1..500 classes, 0..49 steps; label tables shorter, equal or longer than the class
    count; 20 cases above 32,767 classes.
  - Values: all-equal and heavy ties; extremes (±MAX, MIN_VALUE, ±Inf, -0.0).
  - 160 cases contain NaN.
- **DbPostProcessor.boxes and label:** 5,000 random maps, 3,440 boxes, 0 diffs.
  - Maps from 1x1 to 150x150, including 1xN and Nx1.
  - Contents: empty, full, checkerboard, noise and rotated line blobs.
  - Small `maxBoxes` limits; the cancellation sequences are compared.

## Skipped (not bit-identical, or proved arithmetic)

- **BoxSampler**
  - The float bilinear pass with precomputed weights from BASELINE #4 changes the rounding.
  - Products like `(1-fx)*(1-fy)` cannot be precomputed either, because `a*(1-fx)*(1-fy)`
    associates left to right.
  - The index and clamp arithmetic (I1-14, I1-15, I1-29) is untouched.
- **PilResize**
  - A fixed `ksize`-tap horizontal loop with zero-padded coefficients was identical, but measured
    slower (0.87x), so it was reverted.
  - `coeffs` is untouched (I1-11).
  - The detection normalisation lookup table belongs in `PaddlePipeline`, which is out of scope.
- **DbPostProcessor**: second moments from raw sums (`Σx² - n·mx²`) round differently. They stay
  in their own pass.
