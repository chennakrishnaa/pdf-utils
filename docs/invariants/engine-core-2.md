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

(filled in as entries are settled; see the end of the file)

## Assumptions the proofs rest on

- **A-CLAMP** (from I1): every `TextBox` that reaches `ReadingOrder` has finite corners; true for
  the only producer, `DbPostProcessor.boxes` (`coerceIn` to the page, finite moments). Not
  checked by `ReadingOrder`. Load-bearing for I3-16 (I3-17 shows it fails without it).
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
Relied on: ObjStmScan.kt:347-402 (`AsciiDecoder.decode`; writes at :354-357, :364, :369,
:373-374, :378-380, :394, :398). Established: nowhere explicitly; by the shape of each branch.
If false: `ArrayIndexOutOfBoundsException` inside the pre-scan of an attacker's file (the scan
would crash instead of measuring, i.e. the open fails, or the caller misreports it).

**I3-02 — `AsciiDecoder.decode` called with input left (`off < end`), room (`outOff <= out.size -
4`) and `!ended` consumes at least one byte; so `AsciiSource.read`'s loop terminates.**
Relied on: ObjStmScan.kt:254-264 (`AsciiSource.read`: `rpos += used`, loops while
`!dec.ended && n <= buf.size - 4`). Established: the `while` condition at :347 is true on entry.
If false: a hang of the scan on attacker data (no progress, `rpos` never advances).

**I3-03 — the whole scan terminates on any file and every per-object parse advances.**
`run` (:496-505) calls `nextObj(p)` with `p = objEnd`, and `objEnd > o >= p`; `parseObject`'s
token loop (:576-600) advances `p` by at least 1 in every branch (`readWord` is reached only at a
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

**I3-05 — `refBefore`: every index into the 48-byte `back` buffer is in range and `digits()`
cannot overflow; `num.toInt()` is exact.**
Relied on: ObjStmScan.kt:607-630 (`refBefore`, `digits`). Established: `i` starts at
`min(n, o - from) - 1 <= 47` and only decreases, `c(k)` returns -1 for `k < 0`; at most 10 digits
(`count < 10`). If false: an exception on a crafted header, or a wrong `Ref` recorded for pass 2
(`checkDecrypted` would measure a different object).

**I3-06 — the scan's byte counters never wrap: `totalOut`, `totalIn`, `rawTotal` stay <=
`maxTotal`, and `out`/`read` in `measure` stay below `maxStream + CHUNK` between checks.**
Relied on: ObjStmScan.kt:793-801 (`countRaw`), :825-830 (`decode`), :275-311 (`measure`).
Established: the checks after every step, given the defaults `maxStream = 16 MiB`, `maxTotal =
64 MiB` (`check`'s callers pass no other values). If false: a wrapped total passes the 64 MiB
gate.

### ImagePages (Images to PDF, Add images: geometry and JPEG edit spans)

**I3-07 — `jpegScan`'s edit spans (metadata + rewrites), sorted by start, are pairwise disjoint,
ascending and inside `[0, end]`; so `readKept`'s `k = span.start - pos >= 0` and every read stays
in `[0, end)` (settles I1-26).**
Relied on: ImagePages.kt:146-164 (`readKept`), :106-107 and :130 (`open`: `dataLength`).
Established: by `jpegScan`'s single forward pass (:307-377): a span is `[markerStart, r.pos +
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
Relied on: ImagePages.kt:636-673 (`appendImagePage`), :709, :725-740. Established: the two
tables are written separately (`isQuarterTurn` by parity, the matrix by a literal table).
If false: an image drawn off the page or stretched to the wrong aspect.

**I3-10 — FIT_IMAGE pages are at least 1 pt a side (the reader's `MIN_PAGE_PT`; PDF viewers
expect >= 3 pt).** Relied on: ImagePages.kt:650-655; the reader treats sub-1-pt sides as broken
(`PdfReader.sanePageDims` clamps, PdfReader.kt:733-754). Established: nowhere.
If false: an app-made PDF whose page the app's own reader treats as degenerate.

**I3-11 — the resample size never upscales and respects the level: `1 <= nw <= w`, `1 <= nh <=
h`, `max(nw, nh) <= maxLongEdgePx`; so the `Pixmap` is no larger than what the gate admitted.**
Relied on: ImagePages.kt:475-480 (`encodeJpeg`), ops/CompressOp.kt:139-143 (`recompress`).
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
Relied on: ops/ColorSpaceGate.kt:146-166, ObjStmScan.kt:287-310. Established: only by A-ZLIB.
If false: a hang on a crafted ICC profile (Compress) or object stream (every open).

### ReadingOrder (Enhanced OCR text order: data loss)

**I3-16 — `ReadingOrder.order` returns every input index exactly once and terminates, for boxes
with finite coordinates.** Relied on: ocr/paddle/ReadingOrder.kt:64-70, :223-277 (`xycut`),
:316-350 (`rows`); a lost index is a lost line of recognised text. Established: the split into
`a`/`b` (:251-252) is by complementary predicates `< bestCut` / `>= bestCut`; the guard at :254.

**I3-17 — the same for any `TextBox` the type admits (a NaN coordinate).** Relied on: as I3-16.
Established: only A-CLAMP.

**I3-18 — `median`, `Row.ref` and `paragraphStarts` are never given an empty list.**
Relied on: ReadingOrder.kt:217-221 (`median`: `v[n / 2 - 1]` with n = 0 throws), :319
(`Row.ref`), :161-171 (`paragraphStarts`: `r.size` division, `minOf`/`maxOf`). Established: by
the call sites only.

### RenderLimits (reader tile geometry)

**I3-19 — `RenderLimits.scaled`: `ceil(pt * scale).toLong()` never wraps, and for sane dims
(A-SANE) and valid scales it is exact and in [1, 46,080,000], so it fits an Int; `left.toLong() +
width` cannot wrap (settles I1-28).** Relied on: engine/PdfPageRenderer.kt:208-232
(`scaledWidth`, `scaledHeight`, `check`). If false: a tile outside the page passes the check.

### core: recent files and job files (data loss, grant leaks)

**I3-20 — every list `RecentFilesStore` commits decodes back to itself: `decode(encode(l)) == l`
(so "survives a reload" and "eviction releases the grant" hold).** Relied on: core/RecentFiles.kt
:58-75 (`add`, no Uri length check), :119-126 (`commit`), :186-220 (`decode`: drops Uris over
4096 chars, JSON over 256 KiB). Established: nowhere for the Uri. If false: an entry vanishes on
the next start and its persisted read grant is never released.

**I3-21 — `ImageNormalizer.normalizeFile` never deletes its own output and never leaves the raw
copy: `rawFile(d, i) != normalizedFile(d, i, kind)` for every index and kind, and job input names
(`in_%03d.pdf`, `img_%03d.*`) never collide within one job.** Relied on:
core/ImageNormalizer.kt (`normalizeFile`: `finally { raw.delete() }` after `raw.renameTo(dest)`),
core/PdfJobs.kt:205-226 (`prepareInputs`). Established: only by the names.
If false: the `finally` would delete the prepared image, or one input would overwrite another.

## Left out

Not inventoried (lower impact, or covered elsewhere): `PdfReader` beyond `sanePageDims`
(its folder lifecycle is property-tested by the reader suites), `PdfJobs.prepareShare` /
`shareFileName` (property-tested: `NamesAndPathsPropTest`), `UriIo` (`UriIoPropTest`),
`sanitizeDisplayName` idempotence (asserted by `RecentsPropTest`), `ColorSpaceGate.classify`'s
default-deny case analysis, `CompressOp`'s mask-target set (`scanImages`) and its use of
generation 0 in `newIndirect`, `OcrLimits.cleanMarked` (its guards are explicit), the
`ImagePages.pngScan` walk (`next = pos + 12 + len` is Long and checked against the file length),
`ReadingOrder.paragraphStarts`'s numeric rules, and `ReaderPassword.check` (explicit).
