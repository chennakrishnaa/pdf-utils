# X2: the reader's per-page text request (search scan)

Same host and harness as `perf/BASELINE.md`. Other workers were using the 8 cores at the same time, so
single medians move by 10-70% between runs. Compare mins and the run-to-run spread, not one number.

## Where the "unexplained ~12 ms" goes (profile, before any change)

I timed each phase of `PageTextOp.extract` in a throwaway copy of the op. It ran on the 500-page bench
PDF, pages 0-199, second pass (memo warm), one sample per page. A whole `PageTextOp.run` measured in
the same loop: median 11.4 ms, min 7.7 ms.

| phase | median | min | what it is |
|---|---|---|---|
| `StructuredText.walk` with our `Collector` | **4.08 ms** | 2.67 ms | JNI walker: native creates a `Point`, a `Quad` and a `Font` (a class with a finalizer) per char, then calls `onChar` |
| — same walk with an empty walker (no Kotlin work) | 3.80-3.95 ms | 2.50 ms | the binding's cost: about 0.8 us per char, outside our code |
| — empty walker that only calls `font.destroy()` | 4.08-4.24 ms | 2.67 ms | `destroy` is about 0.3 ms of it |
| `checkPageAnnots` (`doc.findPage`) | **2.4-2.8 ms** | 1.5 ms | on a freshly opened document this builds MuPDF's page-tree map (`pdf_load_page_tree`): all 500 page objects are resolved and every object stream is inflated. The later `loadPage` then takes 20 us |
| `page.run` into the display list | 1.5 ms | 1.0 ms | includes reloading the page's fonts/resources into the new document |
| `DisplayList.toStructuredText` | 0.68-0.75 ms | 0.44 ms | native |
| `EngineStack.run` thread (128 MB stack), create + join | ~0.54 ms | 0.30 ms | per request |
| `PdfInputs.openForReader` (memo hit) | 0.49-0.53 ms | 0.29 ms | `Document.openDocument`, `countPages`, `countObjects` |
| destroy list + page + document | 0.47-0.63 ms | 0.28 ms | mostly freeing the reopened document |
| `PageTextFormat.write` | 0.54-0.60 ms | 0.35 ms | file create + one stream call per value |
| `CancelWatcher` start + stop/join | 0.39-0.52 ms | 0.20 ms | one thread per request |
| `ScanMemo.keyOf` | 0.12-0.13 ms | 0.06 ms | 128 KiB read + CRC |
| image gate (memo hit), loadPage + bounds | 0.02 ms | | |

So the ~12 ms that BASELINE.md could not attribute is:

- the per-char JNI walker, ~4 ms, 90% of it inside the binding;
- reopening the document for every page, ~3.5-4 ms: page-tree map 2.5 ms, open 0.5, destroy 0.5, keyOf 0.1, plus the font reload inside `page.run`;
- running through a display list rather than straight to text, ~1 ms. BASELINE's 1.05 ms "native" figure was measured on a warm document;
- two thread creations, ~1 ms;
- the file write, ~0.5 ms.

The search itself takes 0.06 ms.

## What changed (commit 283048a)

`PageTextFormat.write`/`read` (`engine/PageText.kt`): `DataOutputStream`/`DataInputStream` over a
`Buffered*Stream` made one synchronized call per value. They are replaced by a fixed 64 KiB buffer that
packs and unpacks big-endian values by hand (`PackedOut`/`PackedIn`). The behaviour is unchanged:

- the bytes are the same, with `floatToIntBits` as in `writeFloat`;
- `DataInputStream`'s EOF semantics are kept, so the error strings are the same;
- validation order, caps and memory stay as they were (the buffer is the same size, and nothing is allocated before the counts are checked).

`PageText.boxes` went from `private` to `internal` so the writer can skip a `TextRect` per char. The
op, the gates, the limits and cancellation are untouched.

**Identity check.** A throwaway test compared the new code with a frozen copy of the 474ab91
writer and reader. It is not committed; a copy is in the worker's scratchpad as `x2-throwaway/`.

- 3,000 random page texts, covering:
  - paired and lone surrogates, U+0000, U+FFFF;
  - empty pages;
  - pages exactly at and just under `MAX_UNITS` (200,000);
  - `-0f`, `MAX_COORD`, denormals;
  - lines of up to 2,000 units;
  - the truncated flag.
- For each text, the old and new writers gave identical bytes, and the old and new readers gave identical objects (text, every box bit pattern, lines, blocks, flag).
- 12,000 damaged files were derived from these: truncated, trailing bytes, flipped header counts, random byte corruption, corrupted tail. Plus one missing file.
- Old and new readers gave the same `Ok` object or the same `Err` reason on all 15,001 reads (5,545 Ok, 9,455 Err).
- **0 differences.**

## Before / after (same session, `PdfBench.searchScanPerPage` + `ReaderBench.pageTextFile`)

Runs in order: after #1, before (474ab91's `PageText.kt` checked out), after #2. After #2 ran while the
machine was busy: see its op median.

| benchmark | before median / min | after #1 median / min | after #2 median / min |
|---|---|---|---|
| search-scan `engine.pageText` (whole op, per page) | 13.36 ms / 9.00 ms | 12.26 ms / 8.09 ms | 23.15 ms / 9.28 ms (noisy) |
| search-scan `PageTextFormat.read` (per page, UI side) | 769 us / 487 us | 330 us / 148 us | 302 us / 154 us |
| search-scan engine op + read, per page | 14.13 ms / 9.49 ms | 12.59 ms / 8.24 ms | — |
| `reader.PageTextFormat.read`, 4,650 units | 549 us / 482 us | 106 us / 88 us | 91 us / 89 us |
| `reader.PageTextFormat.write`, 4,650 units | 346 us / 289 us | 128 us / 114 us | 127 us / 115 us |
| `reader.PageTextFormat.read`, 186,000 units (cap-sized) | 24.45 ms / 19.83 ms | 3.46 ms / 3.09 ms | 6.19 ms / 3.00 ms |

Measured factors:

- **file read: 5.2x (median), 5.5x (min)** on a dense page; 7.1x / 6.4x on a cap-sized page;
- **write: 2.7x / 2.5x**;
- **per-page search scan (engine op + UI parse): 1.12x median, 1.15x min** (14.13 → 12.59 ms; 9.49 → 8.24 ms).

The whole-document search is still bound by the engine op. A 500-page scan goes from ~7.1 s to
~6.3 s on this host. This is not the 3-10x that BASELINE hoped for. The remaining cost is not in Kotlin
I can change within this task's scope.

## What bounds it now (per page, ~11-12 ms median)

- **JNI walker, ~4 ms.** About 3.8 ms of it is the binding allocating `Point`, `Quad` and a
  finalizable `Font` per char. No other 1.28.5 Java API gives per-char boxes:
  - `asJSON` has integer, per-line coordinates only;
  - `getBlocks` uses the same walker;
  - `highlight`/`search` merge quads.

  Only a binding change (a bulk "chars + quads into arrays" JNI call) would remove it. The Kotlin
  `Collector` costs ~0.3 ms over an empty walker, and `font.destroy()` another ~0.3 ms. Dropping the
  destroy would change native ref lifetimes (finalizer thread), so I did not.
- **Reopening the document, ~3.5-4 ms:** page-tree map, open, destroy, keyOf, font reload.
- **Per-request overhead, ~1 ms:** the engine thread and the cancel-watcher thread.
- **Native page run + structured text, ~2.2 ms.**

## Tried, not kept

- **One shared poller thread for `CancelWatcher` (RenderPageOp.kt).**
  - What it does: same API and guarantees. The immediate first check, the 50 ms period and "no
    `abort()` after `stopAndJoin` returns" all hold, because checks run under a lock that `remove` takes.
  - What it saves: the 0.4-0.5 ms per request that the profile attributes to the watcher thread.
  - Why it was reverted: per-op thread names would go (renders, text and OCR would share one poller
    named after whichever op started it), and the conductor required the names to stay. It is a
    proposal for the owner. It would need either accepting one name such as `offkit-cancel-watch`, or
    the op passing its name into thread dumps some other way.
  - Status: not run against the render/OCR/cancellation tests.
- **Skipping `font.destroy()` in `onChar`:** ~0.3 ms. Not done (see above).
- **No alternative to the walker** exists in the 1.28.5 Java API (see above).

## Proposal for the owner: a batch page-text request (not implemented: wire + ViewModel change)

`pageText(pdf, pages: IntRange or IntArray, outDir, job)` returning one `PdfPageText` per page.
Inside, on one `EngineStack` thread:

1. `ScanMemo.keyOf` and `openForReader` once.
2. For each page, in order:
   - `job.isCancelled()`;
   - `checkPageAnnots`;
   - the image gate (memoised as now);
   - `loadPage`;
   - display list with one cookie, and one `CancelWatcher` for the whole batch;
   - `toStructuredText`;
   - walk;
   - write `out_i`;
   - destroy page, list and stext before the next page.

   One page's objects are alive at a time, as now.
3. Destroy the document at the end.

The batch should be capped (e.g. 16-32 pages) so that:

- a cancel or a corrupt page costs at most one batch;
- results stream to the UI at about today's granularity;
- the document's cached objects and fonts stay bounded by one document open for one batch, which is what an open already costs today.

Errors stay per page (Corrupt / OutOfMemory for that page; Cancelled ends the batch, and pages
already written stay Ok).

Expected gain per page: page-tree map 2.5 + open/destroy 1.0 + keyOf 0.1 + font reload in `page.run`
(not separated; part of 1.5) + two threads 1.0 ≈ **4.5-5 ms of ~12 ms**. That gives ~6.5-7 ms per page,
**~1.7-1.9x** on a full-document scan (500 pages: ~6.3 s → ~3.5 s). Beyond that, the per-char walker
(~4 ms) needs a MuPDF binding change.

Note: the page-tree cost grows with the document's page count, because the map covers all pages.
For a 2,000-page PDF it is several ms per request today, and a batch pays it once.
