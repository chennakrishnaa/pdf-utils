# Implicit invariants of `engine/**` and `core/**`, second part (task I3)

Tree: `overhaul` at 1e9ec0a. Paths are relative to `app/src/main/java/app/venkat/offkit/`.
This continues `docs/invariants/engine-core.md` (I1-01..I1-29) and does not repeat its entries.
It settles two of I1's OPEN entries: I1-26 (as I3-07) and I1-27 (as I3-01); I1-28 as I3-19.
Proof scripts: `proofs/engine-core-2/*.py` (run as described in `proofs/README.md`). Tests:
`app/src/test/java/app/venkat/offkit/invariants/engine2/`.

Line numbers are those of 1e9ec0a; the function name is given too, because `ObjStmScan.kt` is
being optimised concurrently (same behaviour, lines may move).

A Z3 proof holds only if the Kotlin lines quoted in its script were transcribed correctly; every
script quotes them with file:line for review.

## Status totals

| Status | Count | Entries |
|---|---|---|
| PROVED (SMT) | 6 | 05, 06, 11, 12, 13, 19 |
| PROVED (exhaustive) | 4 | 01, 02, 08, 09 |
| PROVED (argument) | 8 | 03, 04, 07, 14, 15, 16, 18, 21 |
| HOLDS (fixed; argument + exhaustive/property test) | 3 | 10, 17, 20 |
| COUNTEREXAMPLE | 0 | |
| TESTED ONLY / OPEN | 0 | |
| **Total** | **21** | |

Proof script: `proofs/engine-core-2/arith.py` (every check prints PROVED; the two checks
labelled "control" print the expected COUNTEREXAMPLE showing an assumption is load-bearing).
Tests (`app/src/test/java/app/venkat/offkit/invariants/engine2/`): `ObjStmScanInvariantsTest`,
`ImagePagesInvariantsTest`, `ReadingOrderGraphInvariantsTest`, `CoreInvariantsTest`. Each of the
three `@Ignore("counterexample: I3-nn")` tests was run un-ignored and failed on the real code.
I3-10 has since been fixed (task F3), I3-20 since then and I3-17 in G3: no `@Ignore` test
remains.
Statuses and proofs: "Settlement" below.

## Assumptions the proofs rest on

- **A-FP** (I3-11): each IEEE double operation is modelled as exact * (1 + e), |e| <= 2^-53
  (all operands are normal doubles). A bit-precise FP query of the same lines did not finish in
  10 minutes.
- **A-ORIENT** (I3-09): MuPDF's `Image.getOrientation()` returns 0..8 (load-jpeg.c maps EXIF
  1..8, anything else to 0). `ImagePages` doesn't check this. Outside 0..8 `isQuarterTurn` and
  `uprightCm` disagree for even values (the test shows this).
- **A-DECODE** (part of I3-12, not settled): BitmapFactory's decoded side for `inSampleSize = s`
  may be `ceil(side / s)`. The loop tests `floor(side / s) > 4096`, so the decoded long edge can
  then be 4097 (side = 8193, s = 2). Settling it needs the real decoder, which JVM tests don't
  have. The difference is one pixel and harmless.
- **A-SKEW** (I3-06): the inflater's `bytesRead` grows by at most 2 x 64 KiB between the last
  `check` and `measure`'s return (one `setInput` of <= 64 KiB plus <= 64 KiB left over).
- **A-INPUT** (from I1): input PDFs are <= 1 GiB (`PdfInputs`); used by I3-06.

- **A-CLAMP** (from I1): every `TextBox` that reaches `ReadingOrder` has finite corners; true for
  the only producer, `DbPostProcessor.boxes` (`coerceIn` to the page, finite moments). Not
  checked by `ReadingOrder`. No longer load-bearing for the partition (I3-17 fixed in G3:
  `order` sets non-finite boxes aside).
- **A-ZLIB**: `java.util.zip.Inflater.inflate` into a non-empty buffer, with input remaining,
  either consumes input, produces output, or reports `finished()` / `needsDictionary()` / a
  `DataFormatException` (zlib's `inflate()` returns `Z_BUF_ERROR` only when no progress is
  possible, which with `avail_in > 0` and `avail_out > 0` means the stream ended or is broken).
  Not checked anywhere; load-bearing for I3-15.
- **A-NANO**: `System.nanoTime()` stays below `Long.MAX_VALUE - 3e9` (it counts from boot on
  Android and on HotSpot/Linux). Not checked; load-bearing for I3-13 (the script shows a wrapped
  deadline without it).
- **A-SANE**: the reader computes `RenderLimits.scaledWidth/Height` only for dims that went
  through `PdfReader.sanePageDims` (sides in [1, 2,880,000] pt) and the engine only for real
  MuPDF page bounds; load-bearing for the "fits an Int" half of I3-19.
- **A-GATE**: images reaching `ImagePages.encodeJpeg` passed `ImageLimits` (sides 1..65,500);
  images reaching `CompressOp.recompress`'s resample have `w, h >= 1` and `w * h <= 40,000,000`
  (CompressOp.kt:119, explicit). Load-bearing for I3-11.

## Inventory

### ObjStmScan (object-stream pre-scan; security: memory bomb gate)

**I3-01 — `AsciiDecoder.decode` writes at most 4 bytes per loop iteration, so the loop guard
`o <= out.size - 4` keeps every write in range (settles I1-27).**
Relied on: ObjStmScan.kt:345-408 (`AsciiDecoder.decode`; writes at :354-357, :364, :369,
:373-374, :378-380, :394, :398). Established: nowhere explicitly; by the shape of each branch.
If false: `ArrayIndexOutOfBoundsException` inside the pre-scan of an attacker's file (the scan
would crash instead of measuring, i.e. the open fails, or the caller misreports it).

**I3-02 — `AsciiDecoder.decode` called with input left (`off < end`), room (`outOff <= out.size -
4`) and `!ended` consumes at least one byte; so `AsciiSource.read`'s loop terminates.**
Relied on: ObjStmScan.kt:253-267 (`AsciiSource.read`: `rpos += used`, loops while
`!dec.ended && n <= buf.size - 4`). Established: the `while` condition at :347 is true on entry.
If false: a hang of the scan on attacker data (no progress, `rpos` never advances).

**I3-03 — the whole scan terminates on any file and every per-object parse advances.**
`run` (:505-514) calls `nextObj(p)` with `p = objEnd`, and `objEnd > o >= p`; `parseObject`'s
token loop (:635-659) advances `p` by at least 1 in every branch (`readWord` is reached only at a
byte that is neither white space nor a delimiter, so `lexName` consumes it). Relied on: the
termination of the pre-scan on hostile input. Established: by case analysis only. If false: the
engine hangs on open (the watchdog kills it, so: a denial of service on one file).

**I3-04 — parser state is reset between objects: nothing read during one object's parse
depends on an earlier object's parse.**
`reset()` (:748-759) clears `candidate`, both filter slots, `filterState`, `dictDepth`,
`arrayDepth`, `cut`, `odd`, `done`, `objRef`. It does NOT reset `cur` and `filterArrayDepth`;
they are read only while `filterState != 0` (`otherValue` :634-639, `onName` :726-727, `]` at
:593), and `filterState` leaves 0 only in `startFilter` (which assigns `cur`) and at `[` with
`filterState == 1` (which assigns `filterArrayDepth`). `word` is cleared by `lexName`.
Relied on: the class comment's "Each one starts a fresh parse ... nothing before its `obj`
... can change its state" (Q1): an attacker must not be able to hide a candidate's `/Filter` by
leaving an earlier parse in a nested or filter-reading state. If false: a bomb behind a crafted
prefix is mis-measured.

**I3-05 — `refBefore`: every index into the 48-byte `back` buffer (or the search window) is in
range and `digits()` cannot overflow; `num.toInt()` is exact. The windowed search (`nextObj`'s
8-bytes-at-a-time `skipInWindow`, and `refBefore` served from the search window when
`search.holds(from, o)`) returns exactly what the plain byte-by-byte search returned: the same
`obj` starts and the same `refBefore` result.**
Relied on: ObjStmScan.kt:527-549 (`nextObj`), :557-590 (`skipInWindow`, `mayStartObj`), :594
(`zeroBytes`), :666-700 (`refBefore`, `digits`). Established: `i` starts at
`min(n, o - from) - 1 <= 47` and only decreases, `c(k)` returns -1 for `k < 0`; at most 10 digits
(`count < 10`). If false: an exception on a crafted header, or a wrong `Ref` recorded for pass 2
(`checkDecrypted` would measure a different object).

**I3-06 — the scan's byte counters never wrap: `totalOut`, `totalIn`, `rawTotal` stay <=
`maxTotal`, and `out`/`read` in `measure` stay below `maxStream + CHUNK` between checks.**
Relied on: ObjStmScan.kt:863-871 (`countRaw`), :883-900 (`decode`), :276-312 (`measure`).
Established: the checks after every step, given the defaults `maxStream = 16 MiB`, `maxTotal =
64 MiB` (`check`'s callers pass no other values). If false: a wrapped total passes the 64 MiB
gate.

### ImagePages (Images to PDF, Add images: geometry and JPEG edit spans)

**I3-07 — `jpegScan`'s edit spans (metadata + rewrites), sorted by start, are pairwise disjoint,
ascending and inside `[0, end]`; so `readKept`'s `k = span.start - pos >= 0` and every read stays
in `[0, end)` (settles I1-26).**
Relied on: ImagePages.kt:153-171 (`readKept`), :113-114 and :137 (`open`: `dataLength`).
Established: by `jpegScan`'s single forward pass (:314-384): a span is `[markerStart, r.pos +
payload)` and the segment is skipped by exactly `payload` right after; one segment is either
metadata or a rewrite (`else if`), never both; `end = r.pos` at `FF D9` comes later. Nothing
checks it in `readKept`. If false: a negative `k` (exception: the image is refused) or, worse,
overlapping spans duplicating or dropping image bytes silently.

**I3-08 — a rewritten JFIF/Adobe segment is self-consistent: its declared length equals its
byte count minus 2, and it fits one length byte.**
Relied on: ImagePages.kt:344-346 (`jpegScan`, `(2 + k + tail.size).toByte()` written as the low
length byte, high byte 0). Established: `k == META_PEEK == 12` on that branch. If false: the
embedded JPEG is structurally broken (MuPDF/libjpeg misparse the header).

**I3-09 — `uprightCm(orientation, x, y, w, h)` maps the unit square exactly onto the box `[x, x
+ w] x [y, y + h]` for every orientation value, and it swaps the image axes exactly when
`isQuarterTurn(orientation)` (so the displayed size `dw x dh` computed at :637-638 is the size
the matrix draws).**
Relied on: ImagePages.kt:633-703 (`appendImagePage`), :709, :725-740. Established: the two
tables are written separately (`isQuarterTurn` by parity, the matrix by a literal table).
If false: an image drawn off the page or stretched to the wrong aspect.

**I3-10 — FIT_IMAGE pages are at least 1 pt a side (the reader's `MIN_PAGE_PT`; PDF viewers
expect >= 3 pt).** Relied on: ImagePages.kt:659 and :712 (now `fitImagePageSize`); the reader treats
sub-1-pt sides as broken (`PdfReader.sanePageDims` clamps, PdfReader.kt:733-754). Established
(since F3): `fitImagePageSize` raises each side to `MIN_PAGE_EDGE` = 1 pt.
If false: an app-made PDF whose page the app's own reader treats as degenerate.

**I3-11 — the resample size never upscales and respects the level: `1 <= nw <= w`, `1 <= nh <=
h`, `max(nw, nh) <= maxLongEdgePx`; so the `Pixmap` is no larger than what the gate admitted.**
Relied on: ImagePages.kt:481-501 (`encodeJpeg`), ops/CompressOp.kt:139-143 (`recompress`).
Established: `scale = minOf(1.0, M / max(w, h))` and `roundToInt` in IEEE double, unchecked.
If false: a Pixmap larger than the gated image (memory) or a re-encode that is not smaller.

### core: image preparation

**I3-12 — `decodeWithBitmapFactory`'s `sample *= 2` loop terminates without Int overflow for
every positive size, with `sample <= 2^19` and `max(w, h) / sample <= 4096` (Int division).**
Relied on: core/ImageNormalizer.kt (`decodeWithBitmapFactory`, `while (max(...) / sample >
MAX_LONG_EDGE_PX) sample *= 2`). Established: `outWidth, outHeight > 0` checked just before.
If false: a hang or `inSampleSize` wrapped to 0/negative (decode at full size: memory) on API
26-27.

### ObjectGraph (walk budgets: memory and time limits)

**I3-13 — `Budget`: `spent` never wraps, `spent <= maxRefs` after every non-throwing `spend`,
and the deadline arithmetic `nanoTime() + maxMillis * 1_000_000` does not wrap.**
Relied on: ObjectGraph.kt:66-92 (`Budget`), shared by all inputs of a Merge. Established:
`spend()` throws once `spent > maxRefs`; `spend(n)` checks in Long. The deadline: only A-NANO.
If false: a wrapped deadline makes every walk "too large" at once, or a wrapped count passes a
huge graph.

**I3-14 — `checkPages`/`checkObjects` terminate on any object graph (cycles included) and enter
each object number at most once per document in `checkPages`.**
Relied on: ObjectGraph.kt:182-251. Established: `visited` BitSet (:235-239) and the explicit
stack; direct objects form finite trees (MuPDF's parser builds no direct cycles). If false: a
hang or unbounded memory before Merge (the budget also stops it, but only by refusing).

**I3-15 — the bounded-inflate loops terminate on any input: `ColorSpaceGate.decodedSizeWithin`
and `ObjStmScan.measure` (flate branch).**
Relied on: ops/ColorSpaceGate.kt:146-166, ObjStmScan.kt:276-312. Established: only by A-ZLIB.
If false: a hang on a crafted ICC profile (Compress) or object stream (every open).

### ReadingOrder (Enhanced OCR text order: data loss)

**I3-16 — `ReadingOrder.order` returns every input index exactly once and terminates, for boxes
with finite coordinates.** Relied on: ocr/paddle/ReadingOrder.kt:59-66, :233-289 (`xycut`),
:465-499 (`rows`); a lost index is a lost line of recognised text. Established: the split into
`a`/`b` (:263-264) is by complementary predicates `< bestCut` / `>= bestCut`; the guard at :266.

**I3-17 — the same for any `TextBox` the type admits (a NaN coordinate).** Relied on: as I3-16.
Established: `order` (ReadingOrder.kt:69-76) cuts only the boxes whose corners are all finite
(I3-16) and appends the others as a last block, one row each.

**I3-18 — `median`, `Row.ref` and `paragraphStarts` are never given an empty list.**
Relied on: ReadingOrder.kt:227-231 (`median`: `v[n / 2 - 1]` with n = 0 throws), :468
(`Row.ref`), :167-222 (`paragraphStarts`: `r.size` division, `minOf`/`maxOf`). Established: by
the call sites only.

### RenderLimits (reader tile geometry)

**I3-19 — `RenderLimits.scaled`: `ceil(pt * scale).toLong()` never wraps, and for sane dims
(A-SANE) and valid scales it is exact and in [1, 46,080,000], so it fits an Int; `left.toLong() +
width` cannot wrap (settles I1-28).** Relied on: engine/PdfPageRenderer.kt:208-232
(`scaledWidth`, `scaledHeight`, `check`). If false: a tile outside the page passes the check.

### core: recent files and job files (data loss, grant leaks)

**I3-20 — every list `RecentFilesStore` commits decodes back to itself: `decode(encode(l)) == l`
(so "survives a reload" and "eviction releases the grant" hold).** Relied on: core/RecentFiles.kt
:59-77 (`add`: `isStorable` before the grant), :121-128 (`commit`), :205-239 (`decode`: drops Uris over
4096 chars, JSON over 256 KiB). Established: by `add` (`isStorable`, since the I3-20 fix). If false: an entry vanishes on
the next start and its persisted read grant is never released.

**I3-21 — `ImageNormalizer.normalizeFile` never deletes its own output and never leaves the raw
copy: `rawFile(d, i) != normalizedFile(d, i, kind)` for every index and kind, and job input names
(`in_%03d.pdf`, `img_%03d.*`) never collide within one job.** Relied on:
core/ImageNormalizer.kt (`normalizeFile`: `finally { raw.delete() }` after `raw.renameTo(dest)`),
core/PdfJobs.kt:205-226 (`prepareInputs`). Established: only by the names.
If false: the `finally` would delete the prepared image, or one input would overwrite another.

## Settlement

**I3-01 — PROVED (exhaustive).** `ObjStmScanInvariantsTest.i3_01_02_everyStateAndByteWritesAtMostFourAndConsumesOne`.
The decoder state that decides branches and write counts is (mode, `count`, `ended`); `word`
changes only the byte values. The test covers all 7 reachable (mode, count) states x 256 bytes x
4 output offsets x 2 prefixes (14,336 cases), each with exactly 4 bytes of room. Results: no
exception; at most 4 bytes produced, and 4 is reached; with 3 bytes of room nothing is consumed.
That is the inductive step of the loop at :347, because the guard is re-tested before every
iteration. `i3_01_randomLongInputsNeverWritePastTheBuffer` adds 20,000 random long inputs.

**I3-02 — PROVED (exhaustive).** Same test: in every state, with room and input, each iteration
consumes exactly one byte. So `decode` returns >= 1, and `AsciiSource.read` advances `rpos`,
refills, or stops on `rlen == 0`. Its loop re-enters only with `n <= buf.size - 4` and `!ended`.

**I3-03 — PROVED (argument).** The measure is (size - p).
- `parseObject` token loop (:635-659), case by case:
  - white space: +1;
  - `%`, `(` and a single `<` call `skipUntil`/`skipString` from p + 1, which return >= p + 1;
  - `<<`, `>>`: +2;
  - `[`, `]` and other delimiters: +1;
  - `/` calls `lexName(p + 1)`, which returns >= p + 1;
  - `else` calls `readWord(p)`. There `c` is neither white space nor a delimiter, so `lexName`
    consumes it (>= p + 1).
- `at(p) < 0` for p >= size ends the loop.
- `skipUntil`, `skipString` and `lexName` each either advance or stop at `at() < 0`.
- `nextObj` steps p one byte at a time until -1, and `run` resumes at `objEnd > o`.
- The other loops:
  - `countRaw`'s loop is bounded by `limit`;
  - `decode`'s source either advances `pos` by `r > 0` or returns -1 at `pos >= size`;
  - the ASCII path ends by I3-02, the inflate path by I3-15.

Backed by `i3_03_scanTerminatesOnArbitraryFiles` (3,000 random and token-soup files).

**I3-04 — PROVED (argument).** Every field a parse reads is written earlier in that same parse:
- `reset()` writes every field listed in the entry at the start of `parseObject`.
- `lexName` clears `word` when it starts.
- `cur` is read only by `otherValue` and `onName`, and only when `filterState != 0`.
  `filterState` becomes non-zero only in `startFilter`, which assigns `cur` first.
- `filterArrayDepth` is read only when `filterState == 2`. That state is set only together with
  `filterArrayDepth = arrayDepth`.

The counters `budget`, `totalOut`, `totalIn`, `rawTotal` and `flate` are shared across objects
by design. Backed by `i3_04_anEarlierParseNeverChangesTheVerdictOnALaterObject`: 1,500 random
prefixes that leave open dictionaries, open arrays and pending `/Filter`/`/F` reads; the verdict
on the target object always equals its verdict alone.

**I3-05 — PROVED (SMT).** `arith.py` I3-05a: the first index is in [-1, 47]. I3-05b: 10 unrolled
digit steps never wrap a Long and give v < 10^10, so `num in 1..Int.MAX_VALUE` makes `toInt()`
exact. I3-05c (window path of `refBefore`): under `search.holds(from, o)` both paths start
at the same `i`, every `c(k)` for 0 <= k <= i reads `file[from + k]` in range of its array, so the
rest of `refBefore` (which uses only `i`, `c(k)` and `from`) returns the same `Ref`; this assumes
the plain path's positional read fills `back` to the end of the file (A-READ, as FileChannel does
on a regular file). I3-05d: `zeroBytes(v xor ALL_O) or zeroBytes(v xor ALL_HASH)` has 0x80 in
exactly the bytes of the word that are `o` or `#` (all 2^64 words). I3-05e: a byte for which
`mayStartObj` is false makes `objAt` return -1 (its first two letter tests cannot both pass), so
skipping it changes no result of `nextObj`; the window's last byte is never skipped
(`j + 1 >= n`), and `nextObj` re-reads across window ends through `search.at`. The transcribed
`skipInWindow` loop structure (lowest set bit first, `m and (m - 1)`, tail loop) is checked by
review, not by the script.

**I3-06 — PROVED (SMT)** under A-INPUT, A-SKEW and the default limits: `arith.py` I3-06a/b. The
inductive invariant: totalOut <= maxTotal, rawTotal <= totalOut, totalIn <= maxTotal + 128 KiB,
and nothing wraps.

**I3-07 — PROVED (argument)** (settles I1-26).
- In `jpegScan` the reader position only grows.
- A span is added at the segment start `markerStart`, with end `r.pos + payload` (the payload
  still unread). `r.skip(payload)` follows, and nothing is read in between because APPn and COM
  are neither SOF nor SOS. So the next `markerStart >= span.end`.
- A segment adds at most one span (`if` / `else if`).
- Spans are added only while `scanStart < 0`, and `end` is `r.pos` at `FF D9`, later.

So the spans in insertion order (which is also sorted order) are disjoint, ascending and
`<= scanStart < end`. Then `k >= 0` and every read stays inside `[0, end)`. Backed by
`i3_07_editSpansAreDisjointAscendingAndInsideTheImage`: 6,000 random JPEG layouts; it also
calls the real private `readKept` and compares its bytes with the expected ones.

**I3-08 — PROVED (exhaustive).** The branch requires `k == META_PEEK`, so the result depends only
on the marker. `i3_08_rewrittenSegmentsDeclareTheirOwnLength` covers both markers and every
payload length 13..1000.

**I3-09 — PROVED (exhaustive)** over orientations 0..8 (A-ORIENT):
`i3_09_cmMatrixCoversTheBoxAndAgreesWithQuarterTurn`. The boxes are dyadic, so the arithmetic is
exact.

**I3-10 — HOLDS (fixed in F3; was COUNTEREXAMPLE).**
- Original counterexample: a 65,500 x 1 PNG in Images to PDF with "fit image" passes
  `ImageLimits` (65,500 pixels); `appendImagePage` wrote a 14,400 x 0.2198 pt MediaBox, which
  MuPDF replaces by the unit square, so the app's own engine saw a 1 x 1 pt page. Severity low,
  reachable by any user picking such an image.
- Fix: the FIT_IMAGE page size is computed by `ImagePages.fitImagePageSize(dw, dh)`: the old
  formula (`s = min(1, 14400 / max(dw, dh))`, sides `dw * s`, `dh * s`), then each side raised to
  at least `MIN_PAGE_EDGE` = 1 pt. The existing fit-and-centre step of `appendImagePage` then
  draws the image with its aspect kept, filling the long side and centred (letterboxed) across
  the 1 pt side. So the 65,500 x 1 image gets a 14,400 x 1 pt page (like the 14,400 x 1 control)
  with the image drawn 14,400 x 0.22 pt in its middle. Rejecting the image instead was not chosen:
  the clamp is the smaller change, keeps every image the gate admits usable, and the invariant
  asks only for >= 1 pt sides.
- Why it holds: the gate bounds each edge to 1..65,500 px (`ImageLimits.MAX_EDGE`), so the long
  side is `min(L, 14400)` in [1, 14400] and the short side is `max(1, S * s)` in [1, 14400]. The
  clamp changes a side only if `S * s < 1`, i.e. aspect > 14,400:1 (up to float rounding at the
  boundary), so ordinary pages are unchanged.
- Tests (`ImagePagesInvariantsTest`): `i3_10_fitImagePagesAreAtLeastOnePoint` (un-ignored;
  65,500 x 1 and 1 x 65,500 through MuPDF read back as 14,400 x 1 and 1 x 14,400);
  `i3_10_panoramaPageMatchesTheControl` (replaces `i3_10_counterexample_panoramaGivesSubPointPage`,
  which asserted the 1 x 1 read-back); `i3_10_property_fitPageSidesAreAtLeastOnePointAndOrdinarySizesUnchanged`
  (exhaustive over one edge 1 or 2 px and the other 1..65,500, plus 2,000,000 seeded random sizes:
  sides >= 1 and <= 14400 exactly (the scale-down alone rounded e.g. 16,559 x 1 to a
  14,400.001 pt long side; since G3 each side is also capped with `minOf(MAX_PAGE_EDGE, ..)`,
  `fitPageLongSideIsCappedExactly`), the fitted image inside the page filling its long side, equal to the pre-fix
  formula (capped at 14400) below 14,000:1; and exhaustive bit-identity with the pre-fix formula for both edges in
  1..10,000 with aspect <= 100:1). With the clamp removed, `i3_10_fitImagePagesAreAtLeastOnePoint`
  fails again.
- Proof script: `arith.py` never modelled I3-10, so it is unchanged.

**I3-11 — PROVED (SMT)** under A-GATE and A-FP: `arith.py` I3-11.

**I3-12 — PROVED (SMT)**: `arith.py` I3-12. The loop needs at most 19 doublings, never wraps,
and ends with `m / sample <= 4096`. The bound on the decoded size itself rests on A-DECODE, which
is not settled (at most 4097 px).

**I3-13 — PROVED (SMT)** under A-NANO: `arith.py` I3-13a/b/d. Two control checks print
counterexamples:
- I3-13c: a `Budget` built with `maxRefs = Int.MAX_VALUE` would wrap in `spend()`. No caller does
  this; every `Budget` is built with 2,000,000 or 100,000.
- I3-13e: the deadline wraps without A-NANO.

**I3-14 — PROVED (argument).**
- `checkPages`: before resolving, each `enter` hop marks a new object number in `visited`. A
  number that is already marked or out of range is refused. So a document allows at most
  `count - 1` hops in total.
- A container frame is created only from a fresh hop's result or from a direct value.
- Direct values form finite trees: MuPDF builds direct objects by parsing, with no
  back-pointers. So each frame has finitely many children, and each container reached through a
  reference is framed once.
- So the work is at most 9 keys x pages + hops + entries of entered containers, which is finite.
- `checkObjects` never follows references and walks finite direct trees.

Backed by `ReadingOrderGraphInvariantsTest.i3_14_graphWalksEndAndEnterEachObjectOnce`: 150
random graphs with cycles; `spent` stays within the bound.

**I3-15 — PROVED (argument)** under A-ZLIB.
- `decodedSizeWithin` sets the input once. While the inflater is not finished, each iteration
  does one of the following:
  - `got > 0` is added to `total`, which is bounded by `limit` + 64 KiB, then it returns;
  - `got == 0`: by A-ZLIB the inflater then needs input (all input consumed: break), needs a
    dictionary (break), consumed input (finitely often), or threw (return).
- `measure` works the same way, with `dry` set once the source is exhausted; the next
  `got == 0` then breaks.

Backed by `ObjStmScanInvariantsTest.i3_15_boundedInflateLoopsTerminateOnAnyInput`: random,
truncated, corrupted, trailing-junk and preset-dictionary streams, each under a 5 s watchdog.

**I3-16 — PROVED (argument)** under A-CLAMP.
- Partition: for finite boxes every centre is finite, and so is `bestCut` (a midpoint of finite
  values). So `< bestCut` and `>= bestCut` partition `items`.
  - The row-only branch puts each item into exactly one group, because `cuts.count { c > it }`
    is in 0..cuts.size.
  - Leaves call `rows`, which adds each item to exactly one row.
- Termination: a cut is taken only for a gap > 0 between sorted extents. Items whose extent ends
  at or before `end` have centre < cut, and the item starting at `a` has centre >= cut. So both
  sides are non-empty and strictly smaller; the guard at :266 also ensures this. Each pushed
  region is a proper subset of its parent, so the tree of regions is finite.

Backed by `i3_16_18_orderIsAPartitionWithNoEmptyRowsForFiniteBoxes`: 4,000 layouts with many
ties, with and without the budget cut-off.

**I3-17 — HOLDS (fixed in G3; argument + property test).** Was COUNTEREXAMPLE (unreachable):
boxes `[0,0,10,10]`, `[0,20,10,30]`, `[0,NaN,10,40]` gave indices `[0, 1]`, since the cut at
y = 15 put the NaN box on neither side.
- Fix: `order` partitions the indices by "all 8 corners finite" (complementary, so each index is
  in exactly one part). The finite part goes through `xycut` exactly as before (I3-16 applies:
  every box it sees is finite); the rest is appended as one block of one-box rows in input
  order. With all corners finite the second part is empty and the call is the old one, so the
  order is unchanged.
- Tests: `ReadingOrderGraphInvariantsTest.i3_17_orderIsAPartitionForAnyTextBox` (the old input,
  then 3,000 random layouts with a quarter of the boxes given NaN/infinite/huge corners, with
  and without the budget cut-off; also every block feeds `paragraphStarts`).
- User-visible effect: none (A-CLAMP: the only producer never makes non-finite boxes).

**I3-18 — PROVED (argument).** `xycut` calls `rows` in three ways:
- with a popped region of `items.size <= 1`. Every pushed region is non-empty: the initial `all`
  is non-empty because `order` returns early on empty input, and `a`, `b` are non-empty by the
  guard;
- with a non-empty `grp`;
- with a region of >= 2 items.

So `items` is never empty. Then `lines` is non-empty (`ifEmpty { items }`), every `Row` is created
with one member, and `median` gets n >= 1. `paragraphStarts` gets its rows from `rows`, and they
are all non-empty. Backed by the I3-16 test, which asserts there is no empty block or row and
runs `paragraphStarts` on every block.

**I3-19 — PROVED (SMT + argument)** (settles I1-28).
- Exactness: the Float x Float product is exact in double, by the mantissa argument in
  `arith.py`.
- Range: [1, 46,080,000] under A-SANE (`I3-19a`).
- `left.toLong() + width` never wraps (`I3-19b`).

Without A-SANE, `toLong()` saturates (Kotlin's Double to Long conversion clamps), so it never
wraps, but the result may not fit an Int.

**I3-20 — FIXED, HOLDS (argument + test).** Was a counterexample: a content Uri longer than
4,096 characters (e.g. `content://com.example.cloud.documents/document/` + `dir%2F` x 700 +
`report.pdf`, 4,258 chars) was listed by `add`, which also took a persistable grant, and dropped by
`decode` on the next start, so no `remove`, `clear` or eviction could release the grant.
- Fix: `add` now returns before taking the grant unless `RecentFilesStore.isStorable(file)`
  (core/RecentFiles.kt): the Uri string is not blank, is at most `MAX_URI_LENGTH` (4,096) chars
  (the same tests `decode` applies), and the single-entry JSON is at most
  `MAX_JSON_LENGTH / MAX_ENTRIES` chars, so a full list of 20 entries (plus 19 commas, and one
  pair of brackets counted 20 times) never exceeds the 256 KiB `decode` accepts.
- Why it holds: every other field `decode` checks is already normalised by `add` (`tool` cut to
  32 chars, the name re-sanitised idempotently), and `Uri.parse(u.toString()) == u` since `Uri`
  equality is by string. So every committed entry decodes back, and a grant is taken only for an
  entry that is committed. Unchanged: Uris within the limits (every ordinary one) behave as
  before. Visible effect: a document with a Uri over the limit is saved but not listed in recents.
- Tests: `CoreInvariantsTest.i3_20_everyCommittedListSurvivesAReload` (un-ignored; also checks the
  held grants equal the listed Uris) and `i3_20_longUriIsNotListedAndHoldsNoGrant` (replaces the
  exhibit; also a 4,096-char Uri is kept with its grant). Mutation check: removing the
  `isStorable` guard makes both fail.

**I3-21 — PROVED (argument).** `rawFile` and `normalizedFile` share `baseName(index)` and differ
only in the extension (`raw` vs `jpg`/`png`), so they never coincide. PDF inputs use the prefix
`in_` and images `img_`, and `%03d` (Locale.ROOT) is injective on Int, so all names of one job
are distinct. Every file is `File(destDir, name)` with no separator in `name`. Backed by
`CoreInvariantsTest.i3_21_jobFileNamesNeverCollide` (indices -1000..200,000 and the Int extremes)
and `i3_21_normalizeFileKeepsItsOutputAndRemovesTheRawCopy` (the real function).

## Left out

Not inventoried (lower impact, or covered elsewhere): `PdfReader` beyond `sanePageDims`
(its folder lifecycle is property-tested by the reader suites), `PdfJobs.prepareShare` /
`shareFileName` (property-tested: `NamesAndPathsPropTest`), `UriIo` (`UriIoPropTest`),
`sanitizeDisplayName` idempotence (asserted by `RecentsPropTest`), `ColorSpaceGate.classify`'s
default-deny case analysis, `CompressOp`'s mask-target set (`scanImages`) and its use of
generation 0 in `newIndirect`, `OcrLimits.cleanMarked` (its guards are explicit), the
`ImagePages.pngScan` walk (`next = pos + 12 + len` is Long and checked against the file length),
`ReadingOrder.paragraphStarts`'s numeric rules, and `ReaderPassword.check` (explicit).
