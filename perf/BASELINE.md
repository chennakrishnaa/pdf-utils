# P0 performance baseline

The goal was "make it 100x faster". This file records what the app's own CPU-bound Kotlin code
costs today, how that compares with the native work around it (MuPDF, ONNX Runtime), and which
changes are worth making. No code under `app/src/main` was changed for this.

## Machine and JVM

- Host: AMD EPYC 9354P. The container sees 8 vCPUs, which other workers were using at the same
  time, and 31 GB RAM. Linux 7.0.
- JVM: OpenJDK 21.0.13 (HotSpot, C2). Gradle 9.6.1 test JVM with `maxHeapSize 1536m` and one fork.
- MuPDF: the host build of the MuPDF Java library (`$MUPDF_HOST_LIB_DIR`, 1.28.5), the same one the
  unit tests use.
- ONNX Runtime: the desktop `com.microsoft.onnxruntime:onnxruntime:1.32.0` (full build, x86-64). The
  app opens it with the same session options (`OrtPaddleModels.open`: min(4, cores) = 4 intra-op
  threads, CPU EP) on the shipped `.ort` models.
- Caveat: the numbers are host numbers. A mid-range arm64 phone running ART is typically 3-6x
  slower on the Kotlin paths, and ONNX Runtime's speed on arm64 is different again. Use the ratios
  (which share of the time is ours) more than the absolute times.

## How to rerun

```sh
export ANDROID_HOME=/root/Android/Sdk MUPDF_HOST_LIB_DIR=/root/mupdf-host JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
OFFKIT_BENCH=1 ./gradlew testDebugUnitTest --tests 'app.venkat.offkit.perf.*' --console=plain --rerun -i | grep BENCH
# every row is also appended to app/build/perf/bench.tsv
```

`--rerun` is needed because the environment variable is not a Gradle task input, so without it a
second run can be skipped as UP-TO-DATE. Without `OFFKIT_BENCH=1` all 14 benchmark tests report as
skipped (`Assume`). Checked: the XML reports show OcrTextBench 3/3 skipped, PaddleBench 4/4,
PdfBench 4/4, ReaderBench 3/3. A full run takes about 6 minutes, most of it the ONNX end-to-end
runs.

Method (`app/src/test/java/app/venkat/offkit/perf/Bench.kt`):

1. Warm-up of at least 3 calls and 1 s.
2. Calibration: fast operations are batched so that one sample lasts at least 20 ms.
3. At least 10 timed samples, reported as median and min per operation.
4. Every result is consumed through a volatile identity-hash sink, so the JIT cannot drop the work.

The end-to-end splits (ONNX, search scan) are timed per call with wrappers.

## Results

| benchmark | input | median | min |
|---|---|---|---|
| **Enhanced OCR, one page, real models** | | | |
| paddle.e2e.total | paras-300 (2480x3509), 21 lines | 1.72 s | 1.52 s |
| — det inference (ORT, native) | same | 282 ms | 229 ms |
| — rec inference (ORT, native), 4 batches | same | 1.35 s | 1.19 s |
| — our Kotlin (total minus inference) | same | 92 ms (5.4%) | 80 ms |
| paddle.e2e.total | twocol-300, 124 lines | 5.26 s | 4.78 s |
| — det inference (ORT, native) | same | 255 ms | 244 ms |
| — rec inference (ORT, native), 21 batches | same | 4.83 s | 4.37 s |
| — our Kotlin (total minus inference) | same | 173 ms (3.3%) | 163 ms |
| **Paddle Kotlin stages (replayed model outputs)** | | | |
| paddle.kotlin.recognize (whole pipeline, no inference) | paras / twocol / symbols | 101 / 168 / 106 ms | 86 / 155 / 93 ms |
| paddle.PilResize.resize | 2480x3509 -> 1120x1600 | 39-47 ms | 34-42 ms |
| paddle.PilResize.resize | 4000x3000 -> 1600x1216 | 54 ms | 48 ms |
| paddle.detect (resize + normalise + DB) | 2480x3509 | 60-74 ms | 56-61 ms |
| paddle.DbPostProcessor.boxes | map 1120x1600 | 9.6-11.8 ms | 8.7-11.0 ms |
| paddle.DbPostProcessor.label | map 1120x1600 | 4.8-7.4 ms | 4.0-5.6 ms |
| paddle.BoxSampler.sample (all boxes) | twocol: 124 boxes, width sum 106,196 | 70.6 ms | 64.2 ms |
| paddle.BoxSampler.sample (all boxes) | paras: 21 boxes, width sum 28,198 | 19.7 ms | 17.4 ms |
| paddle.recognizeBoxes (sample + copy + decode) | twocol: 124 boxes, 21 batches | 96.8 ms | 89.7 ms |
| paddle.CtcDecoder.decode (all crops) | twocol: 13,494 steps x 438 classes | 20.9 ms | 18.2 ms |
| paddle.ReadingOrder.order + paragraphStarts | 124 real boxes | 127 us | 122 us |
| paddle.ReadingOrder.order + paragraphStarts | synthetic 1,320 boxes, 3 columns | 1.13 ms | 1.04 ms |
| paddle.ReadingOrder.order + paragraphStarts | synthetic 4,000 rows, 1 column (budget cap) | 107 ms | 101 ms |
| **OCR text** | | | |
| ocr.PaddleConfidenceFilter full+filtered+anchors+clean | 21 lines, 288 words | 52 us | 48 us |
| ocr.CtcForward.logProb | 9 letters, 18 steps | 11.9 us | 11.8 us |
| ocr.OcrCorrector.correctPages | 200 pages, 6,000 doubtful, 3,000 anchors | 24.4 ms | 22.3 ms |
| ocr.OcrCorrector.correctPage | 18,000 doubtful, 50,000 anchors (HR-1 stress) | 147 ms | 83 ms |
| **PDF engine side (host MuPDF)** | | | |
| pdf.ObjStmScan.check | photo PDF, 67.1 MB, 32 raw image streams | 494 ms (136 MB/s) | 481 ms |
| pdf.ObjStmScan.check | 500-page text PDF, 0.1 MB, 10 object streams | 1.94 ms (74 MB/s) | 1.82 ms |
| pdf.PdfInputs.open (scan + MuPDF open + countPages) | 500-page text PDF | 3.07 ms | 2.69 ms |
| pdf.PdfInputs.openForReader (scan memo hit) | same | 385 us | 360 us |
| pdf.ScanMemo.keyOf | same | 39 us | 37 us |
| pdf.ObjectGraph.checkObjects (Compress) | 1,531 objects | 8.36 ms | 6.52 ms |
| pdf.ObjectGraph.checkPages (Merge) | 500 pages | 8.28 ms | 7.36 ms |
| pdf.ObjectGraph.checkAnnots | 500 pages | 368 us | 208 us |
| pdf.RenderImageGate.checkPage | text page | 5.9 us | 5.1 us |
| pdf.RenderImageGate.checkPage | photo page (2 MiB DCT read for its header) | 2.04 ms | 1.92 ms |
| pdf.RenderImageGate.forEachName | 4 MiB content, ~137k names | 11.0 ms | 10.3 ms |
| **Reader search scan, per page (200 pages of the 500-page PDF)** | | | |
| pdf.search-scan engine.pageText (whole op) | 4,673 units/page | 13.8 ms | 8.7 ms |
| — of which MuPDF loadPage + toStructuredText (native, measured alone) | 1 page | 1.05 ms | 0.90 ms |
| pdf.search-scan PageTextFormat.read | 4,673 units | 736 us | 469 us |
| pdf.search-scan SearchMath.find | 4,673 units | 54 us | 35 us |
| **Reader UI-side Kotlin** | | | |
| reader.SearchMath.find('lazy dog') x200 pages | 944,600 units | 5.95 ms | 5.30 ms |
| reader.SearchMath.find('e') x200 pages | capped at 10,000 hits | 1.38 ms | 1.27 ms |
| reader.SearchMath.fold x200 pages | 944,600 units | 4.63 ms | 3.27 ms |
| reader.SearchMath.rectsOf (all hits of a page) | 350 hits | 14 us | 13 us |
| reader.PageTextFormat.read | 4,650 units, 84 KB | 760 us | 692 us |
| reader.PageTextFormat.read | 186,000 units, 3.4 MB | 23.2 ms | 19.4 ms |
| reader.PageTextFormat.write | 4,650 units | 367 us | 336 us |
| reader.SelectionMath.selectWord (one touch) | 4,650 units, 50 lines | 18.5 us | 13.3 us |
| reader.PageText.string (whole page) | 4,650 units | 3.1 us | 2.8 us |
| reader.ReaderPlanner.plan (one frame) | 500 pages, 2 visible | 0.7 us | 0.6 us |

Note on the 500-page book: its repeated text compresses to 0.1 MB, so it is small as a file
although it has 500 pages, 1,531 objects and 10 object streams.

## What the numbers say

- **Enhanced OCR is 95-97% ONNX Runtime**, and recognition inference alone is 79-92% of a page.
  Our Kotlin is 92-173 ms of a 1.7-5.3 s page. Even if all of our Kotlin cost nothing, a page
  would get only 3-5% faster. A 100x OCR speedup from Kotlin is impossible; real gains on OCR
  come from what we feed the model and how we configure it (see #1).
- **The reader's search scan is about 14 ms per page in the engine op, and almost none of that is
  search.** The Kotlin search itself takes 0.05 ms per page and the file parse 0.7 ms. MuPDF's own
  text extraction is about 1 ms, and reopening the document with the memo costs 0.4 ms. That
  leaves roughly 11-12 ms per page in the op that these measurements do not attribute. Candidates
  are the per-character JNI walker callbacks (each `onChar` gets fresh `Quad`/`Point`/`Font`
  wrappers and destroys the font), two thread creations per request (`EngineStack.run`, the
  `CancelWatcher`), the per-request display list, and the file write. This is the one place
  where a large factor (5-10x on a 500-page scan) looks plausible. It needs a profile before
  anyone promises a number.
- **ObjStmScan runs at 74-136 MB/s on the host** (`PdfInputs.kt:21` measured about 100 MB/s too). On
  a phone, a 200 MB photo PDF costs several seconds before Compress, Merge or the first reader
  open. This is pure Kotlin over bytes and can realistically be made 5-15x faster.
- Everything per keystroke or per frame is already in microseconds: planning 0.7 us, selection
  18 us, filtering an OCR page 52 us. A 200-page search is 6 ms in Kotlin. Making these 100x faster
  would make no difference anyone could see.

## Ranked optimisation opportunities

Estimates are for the named function or path, measured as above. "Path" says how much of the time
the user waits that function covers.

1. **OCR recognition: feed less to the native model.** Where: `PaddlePipeline.recognizeBoxes`
   (`engine/ocr/paddle/PaddlePipeline.kt:93-124`). Recognition inference is 4.83 s of 5.26 s on
   twocol. Each batch of 6 crops is padded to its widest crop (`w = max(REC_MIN_WIDTH, max width)`,
   line 104), and the rec cost grows with batch x width. Changes:
   - measure padding waste (padded area / real area);
   - try smaller or width-bucketed batches;
   - check the ORT thread count (4) against the phone's big cores;
   - longer term, use an int8-quantised rec model or the XNNPACK EP.

   These change native work (ORT) and may change results, so each needs the accuracy fixtures
   re-run. Estimate: 1.2-2x on OCR pages. That is not 100x and it is not "our Kotlin". The ORT time
   itself stays bound by native code.
2. **Reader per-page engine request (search scan, text, render).** Where:
   `engine/ops/PageTextOp.kt:50-121` (open per request, walker `Collector.onChar` around line 155,
   `CancelWatcher` thread), `EngineStack.kt:28` (a new large-stack thread per op). The op takes
   13.8 ms per page, of which native extraction is ~1 ms. Change:
   - first profile the op (async-profiler or JFR) to attribute the ~12 ms;
   - then add a batch request: one open, one gate pass and one walker for N pages, plus a reused
     worker thread and a cancel watcher per batch;
   - or use `StructuredText.asText`/`getBlocks` instead of a JNI callback per character.

   Estimate: 3-10x on a full-document search scan (500 pages: ~7 s to ~1-2 s). Plausibly more if
   the walker turns out to be the bulk. It is bounded below by MuPDF's ~1 ms/page of extraction.
3. **ObjStmScan byte scan.** Where: `engine/ObjStmScan.kt:433-444` (`Window.at`: bounds checks,
   window test and `ByteBuffer.get` for every byte) and `nextObj` (`:526-543`, which calls it per
   byte). It reaches 136 MB/s on host. The same applies to `refBefore` (`:615`): one positional
   `FileChannel.read` syscall per `obj` keyword. Change:
   - scan the 64 KiB `ByteArray` directly in a tight loop that looks only for `o`/`#`, with no
     per-byte call or bounds work;
   - serve `refBefore` from the current window when it covers the bytes.

   Estimate: 5-15x for this function (target over 1 GB/s on host). On a 200 MB file that is
   seconds saved per tool run on a phone. The scan is O(file size), so it can never reach 0, but
   the I/O itself (page cache) is far faster than 136 MB/s.
4. **BoxSampler.sample.** Where: `engine/ocr/paddle/BoxSampler.kt:44-75`. For every output pixel
   it makes 4 calls to the local `reg()`. When the box is tall enough that `f >= 2`, each call sums
   `f x f` page pixels, so the average is recomputed up to 4x per output and again for neighbours.
   Everything is in double precision. Change:
   - box-average the region once into a small float buffer of rw x rh;
   - then do the bilinear pass in float with precomputed per-column x weights.

   Estimate: 3-6x (70 ms to ~15 ms on twocol). Path: about 1.5% of an OCR page.
5. **PilResize vertical pass and the detection input.** Where: `engine/ocr/paddle/PilResize.kt:77-90`
   (the inner loop strides `cw` bytes per tap, column by column, which is cache-hostile) and
   `PaddlePipeline.kt:77-84`. The detection input loop fills 3 identical gray planes (21 MB of
   floats) with a division per value. Change:
   - in the vertical pass, loop rows outer and accumulate a whole output row into an IntArray
     (same integer arithmetic, bit-identical output);
   - normalise via a 256-entry lookup table per channel and fill the planes with `arraycopy`-style
     writes.

   Estimate: resize 2-4x (45 ms to 12-20 ms) and normalisation 3-5x. Together they cover
   detect's ~60-70 ms minus DB. Path: about 1% of an OCR page.
6. **CtcDecoder.decode.** Where: `engine/ocr/paddle/CtcDecoder.kt:43-80`. Each time step reads its
   438 classes 3 times: `topK` (5 entries, with an insertion check per class), a separate argmax
   pass, and `alternatives()` for emitted characters. Change: fuse argmax into `topK` (the top-1
   is the argmax) and derive the alternatives from the same top-k when possible. Estimate: 2-3x
   (21 ms to 7-10 ms). Path: well under 1% of an OCR page.
7. **PageTextFormat.read / write.** Where: `engine/PageText.kt:290-327`. It reads with
   `DataInputStream` one value at a time (`readChar`/`readFloat`/`readInt` per unit, each a locked
   buffered-stream call; on Android each `readInt` is 4 `read()` calls). Change: `readFully` the
   exactly sized file into a `ByteArray` and decode with `ByteBuffer.asCharBuffer().get(chars)` /
   `asFloatBuffer().get(boxes)`, keeping the same validation loop. `write` can do the same in
   reverse. Estimate: 5-15x (0.76 ms to ~0.05-0.15 ms per page; 23 ms to ~2-4 ms at the 200k cap).
   Path: about 5% of the per-page search scan today, more once #2 is done.
8. **DbPostProcessor.boxes.** Where: `engine/ocr/paddle/DbPostProcessor.kt:96-160`. It makes 5 full
   passes over the 1.8 M-pixel map:
   - labelling, 2 passes;
   - moments, 2 more;
   - extents, 1 more.

   Each pass reloads labels and recomputes `y * w + x`. Change: accumulate count, sum and first
   moments during the labelling's second pass, and compute the second moments from the raw sums
   (`sxx = Σx² - n·mx²`) so one pass is enough before the extent pass. Estimate: about 2x
   (10 ms to ~5 ms). Path: about 0.2% of an OCR page.

Smaller items, measured but not worth doing for speed:

- `SearchMath.fold`: 4.6 of the 6 ms for a 200-page search; an ASCII fast path would make it
  3-5x faster.
- `CtcForward.logProb`: the `emit` lambda does `labels.indexOf` for every (t, s) cell; precomputing
  the emission table would make it 3-5x faster. The corrector already takes only 24 ms for a
  200-page run.
- `RenderImageGate.forEachName`: `c in WHITE || c in DELIMITERS` checks two `Set<Int>` for every
  name byte (`ops/RenderImageGate.kt:775`, sets at `:809-810`); a 256-entry `BooleanArray` would
  make it 3-5x faster. It costs 11 ms per 4 MiB of content.
- `ReadingOrder` worst case: 107 ms at the 4,000-box budget cap, 1 ms on a dense real layout.
- ObjectGraph walks: 8 ms per 1,500 objects, made of many small JNI calls.

## Which paths can plausibly reach 100x, 2-10x, or neither

- **100x: none of the paths a user waits on.** The only 100x-type factors would be on functions
  that are already microseconds (planning, selection, per-keystroke search) or that are a small
  part of their path. The owner's "100x" cannot come from rewriting our Kotlin. On the paths
  measured, the wall time is dominated by ONNX Runtime (OCR) or by the per-request engine round
  trip (reader text and search).
- **2-10x on a user-visible path:**
  - the full-document reader search or text extraction scan (#2, after profiling);
  - ObjStmScan on large files (#3: Compress, Merge, Add images and the first reader open of a big
    PDF);
  - parsing page-text files (#7).
- **2-6x on a function, but only 1-5% of its path:** BoxSampler, PilResize and normalisation,
  CtcDecoder, DbPostProcessor (#4-#6, #8). Together they would take an OCR page's Kotlin from
  ~170 ms to ~50 ms, which is 2-3% of the page.
- **Bound by native code or I/O, not ours to speed up from Kotlin:**
  - ONNX Runtime inference: 95-97% of an Enhanced OCR page. Only model, batching and EP choices
    help (#1).
  - Tesseract (Standard OCR): not measured here.
  - MuPDF: open, page rendering, `toStructuredText`, saving in Compress/Merge, zlib inflate
    (`Inflater`) in ObjStmScan and the gates.
  - Android Bitmap decode and encode in `ImageNormalizer`.

## Not measured, and why

- **DocxWriter / TextExport, EngineWire (OCR reply encode/decode), ImageNormalizer**: no
  benchmarks were written.
  - DocxWriter and TextExport are pure and could be added easily (the per-char
    `BufferedWriter.write(int)` is the suspect).
  - EngineWire's cost is Android `Parcel`/`Bundle`, which on the JVM is a Robolectric shadow and
    would not be representative.
  - ImageNormalizer is Android Bitmap, which is native (Skia) on a device and shadowed on the JVM.
- **Tesseract (Standard engine)**: native. No host build is in the test setup.
- **MuPDF page render at 300 dpi for OCR, and the reader's tile renders**: native work. They were
  not benchmarked separately.
- **The ~12 ms per page unattributed inside `engine.pageText`** (#2): it needs a profiler. The
  benchmark only times the op's parts that can be called from outside.
- **ColorSpaceGate.classify**: a handful of JNI calls per image, too small to matter. Its
  `decodedSizeWithin` is zlib (native).
- **Device numbers**: everything here ran on an x86 host JVM. Nothing ran on ART or arm64.
