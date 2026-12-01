# Implicit invariants: UI and feature logic (I2)

Area: `feature/**` (reader, ocr, tool ViewModels), `ui/reader/{ZoomMath,ZoomableList}`,
`ui/components/{Reorder,Selection,JobFlow,JobState,Format}`, `core/JobViewModel`, `core/textexport`.
Baseline: `overhaul` at 6dd5126. Line numbers refer to that tree. Paths are relative to
`app/src/main/java/app/venkat/offkit/`.

Proof scripts: `proofs/ui-feature/` (see its README; `run_all.sh`). JUnit:
`app/src/test/java/app/venkat/offkit/invariants/ui/` (`PureInvariantsTest`, `JobViewModelInvariantsTest`).
Already-fixed bugs with property tests (docs/bugs/*.md: RDR-1/2, H5-6, Z2-x, Z4-1, Z5-x, RD-x, …)
were not redone.

## Totals

| Status | Count | Entries |
|---|---|---|
| PROVED (SMT) | 12 | I2-01, 02, 04, 06, 08, 09, 10, 11, 12, 13, 20, 21 |
| PROVED (model-checked) | 4 | I2-22 (11 states), I2-23 (same model), I2-26 (48 states), I2-27 (15 states) |
| PROVED (exhaustive) | 5 | I2-15, 16, 17, 19, 24 |
| PROVED (argument) | 7 | I2-03 (fixed; SMT lemmas + argument), 05, 14, 18, 25, 28, 29 |
| COUNTEREXAMPLE | 0 | |
| TESTED ONLY / OPEN | 0 | |

28 entries (I2-07 was withdrawn). Each argument entry is backed by a test of the real code named
in the entry.

Global assumptions the proofs rest on (each entry repeats the ones it uses):
- **A1** `ZoomableListState` is built with finite `minScale`/`maxScale` (all call sites use the
  defaults 1f / 5f; `require` at ZoomableList.kt:62-63 admits `+Inf`, so this is not enforced).
- **A2** No NaN zoom target reaches `ZoomMath.zoom`. Settled as I2-29 (PROVED, argument + test),
  given A4. The clamp itself would let a NaN through (witness I2-01b).
- **A3** Compose reports finite, non-negative viewport sizes and finite pointer positions (A4).
- **A5** Viewport heights are at most 65,536 px (only for I2-03's search domain).
- **A8** (now settled as I2-28, PROVED) In OCR the full text of a page is never shorter than the
  filtered text. The client enforces it for every reply (`OcrLimits.readTexts`, PdfPageRenderer.kt:475).
- **A9** Every `JobViewModel` handler and coroutine continuation runs on the main thread
  (viewModelScope = Main.immediate; `save`'s continuation runs on `jobs.processScope`, which the
  tests construct with `Dispatchers.Main`).
- JVM semantics: `java.lang.Character` case mapping of the HOST JDK (21) for I2-15/16; Android's
  ICU-based tables may differ (see I2-16).

## Entries

### I2-01 Zoom scale stays in [minScale, maxScale] and is never NaN — PROVED (SMT)
- Statement: for minScale >= 1, maxScale >= minScale, maxScale finite and any non-NaN target
  (including +-Inf), `clampScale` never throws and returns a value in [min, max]; hence every
  division by `scale` in ZoomMath (zoom, pan, contentPoint, listHeight) and in
  `flingVertically` (ZoomableList.kt:288) divides by a finite value >= 1.
- Relied on: ZoomMath.kt:56,58,69,81,86; ZoomableList.kt:288. Established: ZoomableList.kt:62-63,104-106,135.
- If false: NaN/Inf offsets, zero-size list, IllegalArgumentException from `coerceIn`.
- Proof: `zoom.py` I2-01 (FP32). Rests on A1, A2; witness I2-01b shows a NaN target passes through.

### I2-02 Horizontal pan stays in [0, maxOffsetX] and nothing becomes NaN — PROVED (SMT)
- Statement: after `zoom()` (and `pan()`, the same clamp), `offsetX` is not NaN, in
  [0, maxOffsetX(newScale, w)], `clampOffsetX` never throws (its max is never NaN/negative) and the
  scroll delta is not NaN.
- Relied on: ZoomableList.kt:229-236 (translationX), ZoomMath.kt:57-58. Established: ZoomMath.kt:32-37.
- Proof: `zoom.py` I2-02a..e, split per step (one chained FP query timed out after 8 min); each step
  is proved for all values the previous step allows, a sound over-approximation. Rests on A1-A4 and
  I2-01. Note (I2-02d): `maxOffsetX` is +Inf for a finite but absurd viewport (~1.7e38 px); harmless.
  The existing `zoom-bounds` random test covers the range, not NaN-freedom or the no-throw fact.

### I2-03 The scaled list fills the viewport: listHeight(h, s) * s >= h — PROVED (argument + SMT lemmas; fixed)
- Statement (ZoomMath.listHeight doc; ZoomableList.kt class doc): the list measured `listHeight(h, s)`
  tall and drawn `s` times larger covers all `h` viewport pixels, and listHeight is in [1, max(1, h)].
- Relied on: ZoomableList.kt:230 (`Constraints.fixed(width, listHeight(height, scale))`, scaleY = scale).
- Was a COUNTEREXAMPLE (cosmetic): listHeight was `ceil(h / s)` in Float. For h = 61,
  s = 3.5882351f, `61f / s` rounds to exactly 17.0f, so listHeight was 17 and 17 * s = 60.9999967 < 61
  (float product 60.999996). Also h = 32800, s = 2.0017087f (exact real product short). The float
  quotient rounded down onto an integer although the true quotient is just above it.
- Fix: ZoomMath.listHeight adds one row when `n.toDouble() * scale < viewportHeight` (n = the old
  value; the Double product is exact for n < 2^29). Nothing visible changes: the gap was < 0.0001 px;
  for such scales the list is now measured one row (1 px) taller, the extra row is clipped.
- Proof (h in [0, 65,536] by A5, s in [1, 5]; n = the uncorrected ceil(h / s)): (1) n <= 2^17
  (`zoom.py` I2-03n, SMT), so `n.toDouble() * scale` (17 + 24 significant bits) is exact and the
  test is the exact comparison n * s < h. (2) The Float quotient has relative error <= 2^-24 and
  h / s <= 2^16, so n >= fl(h / s) >= h / s - 2^-8 and n + 1 > h / s: whenever n falls short, n + 1
  covers h exactly; since h <= 2^24 is a Float, rounding the product is monotone and the Float
  product covers it too. (3) n + 1 is taken only when n * s < h with s >= 1, so n + 1 <= h, and
  I2-03a (n in [1, max(1, h)], SMT) carries over. A single SMT query over the FP64 product did
  not finish in 36 min. I2-03b/c are kept as witnesses that the uncorrected n falls short.
  Test: `PureInvariantsTest.i2_03_scaledListFillsViewport` (the two former counterexamples, and
  minimality: one row less falls short).

### I2-04 pageRect never has a negative width — PROVED (SMT)
- Statement: for itemWidthPx in [1, 8191] and any double page width pw in [0, w), the Float rect
  `(left.toFloat(), (left + pw).toFloat())` has 0 <= left, right <= itemWidth and width >= 0, so
  `detailPlan`'s `coerceIn(0f, pw)` / `coerceIn(0f, ph)` (min <= max) can never throw.
- Relied on: ReaderPlanner.kt:248-254. Established: ReaderPlanner.kt:135-142 (only by the
  monotonicity of rounding; nothing states it). itemWidthPx bound: ReaderScreen.kt:648.
- Proof: `planner.py` I2-04 (FP64 -> FP32 conversion modelled). ph >= 0 is explicit (`coerceIn(0.0, …)`).

### I2-05 visibleRect's clamps are ordered — PROVED (argument)
- Statement: `visibleRect`'s `coerceIn(0f, w)` / `coerceIn(0f, h)` need itemWidthPx >= 0 and
  itemHeightPx >= 0. Callers pass `PageGeometry.itemWidthPx` (from ReaderScreen.kt:648,
  `coerceIn(1, MAX_ITEM_WIDTH_PX)`, so >= 1) and heights from `itemHeightPx` (ReaderPlanner.kt:125-128,
  `coerceIn(1.0, …)` or 1 for NaN, so >= 1). NaN offsets: `coerceIn` passes NaN through and
  `ItemRect.isEmpty` (`!(right > left && …)`) is true for NaN, so the result is null, not garbage.
- Backed by the existing random `planner-plan` / `planner-item` properties (RDR-1).

### I2-06 Scaled page sizes fit in Int (pixelRect's Long -> Int is exact) — PROVED (SMT)
- Statement: for sides in (0, 2,880,000] pt (`sanePageDims`) and scale in (0, 16], `ceil(pt * scale)`
  <= Int.MAX_VALUE, so `PixelRect(left.toInt(), …)` and `RenderRequest(…, right - left, …)` never
  truncate. Every planned scale is `min(…, MAX_SCALE)` (ReaderPlanner.kt:207, 243) and only lowered
  after (`nextDown`, `fitPixels`: I2-08b).
- Relied on: ReaderPlanner.kt:316-325, 275. Established: PdfReader.sanePageDims (engine side), MAX_SCALE.
- Proof: `planner.py` I2-06.

### I2-08 fitPixels terminates with scale > 0 — PROVED (SMT)
- Statement: the loop `while (pixels > maxPixels && scale > Float.MIN_VALUE) scale *= 0.98f` ends,
  and the result is > 0 (the KDoc says "always > 0").
- Subtlety: the guard alone does not end it: `s * 0.98f == s` for subnormal s up to ~25 ulps above
  `Float.MIN_VALUE` (witness I2-08a). It ends because (I2-08b) for s > 0, 0 < s*0.98f <= s (so the
  sequence is non-increasing and never reaches 0), and (I2-08c) at every fixed point a sane side
  is 1 px, so `pixels` is 1 (base: 1 x 1; detail: pixelRect clamps to [left+1, max(left+1, w)] = 1 x 1)
  <= maxPixels (>= 1 by `ReaderLimits.init`), and the loop has exited.
- Relied on: ReaderPlanner.kt:211, 266, 330-341. Proof: `planner.py` I2-08a..c.

### I2-09 savingPercent is the true percentage — PROVED (SMT)
- Statement: for 0 <= new < orig <= 2^56, `(orig - new) * 100` does not wrap and the quotient is in
  [0, 100], so `.toInt().coerceIn(1, 100)` only lifts 0 to 1.
- Relied on: Format.kt:73-75 (shown on Compress results). Witness I2-09b: above ~9.2e16 bytes the
  Long product wraps (unreachable: no 92 PB file).

### I2-10 SearchMath.step stays in [0, size) — PROVED (SMT)
- Statement: for 0 < size <= 2^30 and any current, step(size, current, forward) is in [0, size).
  Callers pass `hits.size` <= MAX_HITS (I2-20).
- Witness I2-10b, confirmed on the real code (`PureInvariantsTest.i2_10_…`, a passing test that
  documents the bound): step(1,317,555,636, 1,270,279,245, false) < 0 because `current - 1 + size`
  wraps. Unreachable (size <= 10,000).

### I2-11 CtcForward's indices are in range — PROVED (SMT)
- Statement: n = 2·len + 1 > 0 and text[s/2] (odd s), text[s/2 - 1] (odd s >= 2), a[s-1], a[s-2],
  a[n-2] are all in range, for len < 2^30 - 1. Witness I2-11b: len >= 2^30 makes n wrap negative
  (unreachable: candidate words are short; `MAX_STEPS` = 512 bounds the evidence, not the text).
- Relied on: CtcForward.kt:22-37. Proof: `intmath.py` I2-11.

### I2-12 CtcForward.logAdd is never NaN and never below its inputs — PROVED (SMT)
- Statement: for x, y not NaN and not +Inf, logAdd(x, y) is not NaN, >= max(x, y), and finite for
  finite inputs. Relied on by the corrector's comparison `!(gap <= MAX_CTC_GAP)` (OcrCorrector.kt:216):
  a NaN would silently reject every candidate.
- Proof: `logadd.py` with exp/ln1p abstracted by their java.lang.Math contracts (exp(-d) in [0,1],
  ln1p in [0, 0.7]). Precondition holds when emissions are log probabilities: CtcEvidence.logProb
  returns ln of probabilities or `LN_FLOOR` (engine area, not proved here). Witness I2-12c: +Inf, +Inf -> NaN.

### I2-13 boundedHighlights returns at most 500 rectangles — PROVED (SMT)
- Statement: for 500 < size <= Int.MAX - 499, run = (size + 499) / 500 > 0 and ceil(size / run) <= 500.
  The existing `selection-highlights` test samples this; the proof covers all sizes and the hidden
  overflow bound (witness I2-13b: size + 499 wraps; unreachable).

### I2-14 GoToPage.parse never overflows — PROVED (argument)
- `clean` keeps at most MAX_DIGITS = 9 ASCII digits and `parse` rejects more after trimming zeros, so
  `toInt()` sees at most 999,999,999 < 2^31 - 1. Backed by the existing `go-to-page` property.

### I2-15 fold keeps UTF-16 length (search offsets map back to the original text) — PROVED (exhaustive)
- Statement: `fold(s).length == s.length` for every s, and fold(a + b) = fold(a) + fold(b) when a does
  not end inside a pair. `find` reports offsets in the folded text and they are used on the original
  (`text.rects(start until end)`, ReaderSearch.kt `rectsOf`, scanPages); `parse` relies on it for
  non-empty words (`query.words[0][0]`).
- Proof: fold works code point by code point and keeps a mapping only when `charCount` is equal
  (else the original code point is kept), so the length claim reduces to single code points:
  `PureInvariantsTest.i2_15_foldKeepsLengthOfEveryCodePoint` runs every code point 0..0x10FFFF
  (lone surrogates included); `…HomomorphicAwayFromPairs` checks the concatenation on all triples
  of a class-covering alphabet. Assumption: host JDK case tables.

### I2-16 fold is idempotent (a query typed in folded form finds the text) — PROVED (exhaustive)
- `fold(fold(c)) == fold(c)` for every code point (`i2_16_foldIsIdempotent`, host JDK 21 tables).
  Android's tables (ICU) are not checked; a device with different data could differ.

### I2-17 scanOrder is a permutation — PROVED (exhaustive)
- For every pageCount 0..200 and start -3..203 plus Int.MIN/MAX: the order is a permutation of the
  pages starting at the clamped start. Every page is scanned once, which I2-19 needs. The function
  is a sum of two ranges, so larger counts behave the same (argument).

### I2-18 Reader/OCR job tokens are monotone — PROVED (argument)
- `generation` (ReaderViewModel.kt:252, OcrViewModel) is only ever incremented, on the main thread,
  so `gen != generation` rejects every stale completion. It would wrap after 2^31 opens; unreachable.

### I2-19 Search hits stay sorted and hitsOn finds a page's hits — PROVED (exhaustive)
- Statement: `SearchResults.addPage` inserts a page's hits at the binary-search position of its first
  hit; that keeps `hits` strictly sorted only if no hit of that page is already present and the page's
  hits are sorted (find returns them in increasing start). `hitsOn` uses `-it - 1`, assuming
  `SearchHit(page, -1, -1)` is never found (no start is -1).
- Proof: all 720 scan orders of 6 pages with 0-2 hits each (`i2_19_…`), plus I2-17 (each page once).
  The real scan uses `scanOrder` so pages never repeat.

### I2-20 Search hit cap holds after concatenation — PROVED (SMT)
- Statement: `results.hits.size <= MAX_HITS` after every page and `limit > 0` at every page start
  (so `find`'s `limit <= 0` early return never fires). Inductive step in `intmath.py`.

### I2-21 OCR text cap holds for both variants; room.toInt() exact — PROVED (SMT, with I2-28)
- Statement: total characters of the full and of the filtered variant stay <= MAX_TOTAL_CHARS and
  `room` fits in Int. `total` counts only the full variant (OcrViewModel.kt:391): the filtered total is
  bounded only because filtered <= full per page (A8 = I2-28). Witness I2-21b: without it the
  filtered total could pass the cap. I2-28 proves it holds on every path.

### I2-22 JobViewModel couples result, share and running state — PROVED (model-checked)
- J1 pending != null ⇔ lastResult != null ⇔ state is Done; J2 shareRequest ⇒ Done; J3 Running ⇔
  isRunning; J4 saving ⇒ Done ∧ pending ∧ ¬running; J5 a share in flight ⇒ Done.
- Relied on: `save()` reads `pending` after checking Done; screens show the result only in Done; Back
  asks only when Done (`hasUnsavedWork`).
- Model: `jobvm_model.py`, 11 reachable states (14 before the I2-23 fix), all checked. Tie to the code:
  `JobViewModelInvariantsTest.i2_22_…` drives the real ViewModel (fake engine) through all 110
  sequences (every single event, every RUN, a, b) with checks after each event, after idling and
  after settling; every observed (phase, saving, lastResult != null, isRunning, shareRequest != null)
  must be in the model's projection. Rests on A9.

### I2-23 No share is prepared while a save runs — PROVED (model-checked; fixed)
- Statement (implied by `share()` refusing when `done.saving`, JobViewModel.kt share): save and
  share never overlap: while `Done.saving`, no share is being prepared (`shareJob == null`) and no
  share request is pending (`shareRequest == null`).
- Was a COUNTEREXAMPLE: `save()` did not look at `shareJob`, so run → done → share → save (before
  the copy was ready) had both running, and the chooser arrived over the "Saving…" screen.
- Fix: `save()` (JobViewModel.kt, after the `Done` check) cancels a share still being prepared and
  clears a `shareRequest` not yet handled before it sets `saving = true`, as Open already does
  (`onShareHandled`). `prepareShare` deletes its partial copy on cancellation. The user sees the
  save run; the share sheet does not open; Share works again once the save ends. Share during a
  save stays ignored as before. Share alone, save alone, or share (handled) then save: unchanged.
- Model: `jobvm_model.py` (save transition clears share_job and share_req); the invariant holds
  in all 11 reachable states, and the state (Done, saving, shareRequest != null) is no longer
  reachable, so it was removed from the projection `JobViewModelInvariantsTest` checks.
- Test: `JobViewModelInvariantsTest.i2_23_noShareWhileSaving` (share, then save held on a latch:
  no share request while saving). Rests on A9.

### I2-24 capText keeps a prefix, never splits a pair it cut — PROVED (exhaustive)
- `capText(s, max)` (OcrModel.kt:230-235, used at OcrViewModel.kt:379-380): prefix of s, length in
  [max - 1, max] when cut, never ends on a high surrogate whose low half was cut. Exhaustive over all
  strings of length <= 6 over {a, high, low} and max in -2..7 (`i2_24_…`). The reader's twin
  `capForClipboard` is covered by the existing `selection-copy-cap` property.

### I2-25 ZoomableListState.isZooming is false at rest — PROVED (argument)
- Statement: when no gesture and no zoom animation is in progress, `pinchActive == false` and
  `animations == 0`. Relied on: `ReaderViewport` is passed to the planner only while `!isZooming`
  (ReaderPlanner.kt `ReaderViewport` KDoc); a stuck counter would freeze detail renders.
- Argument. (1) `animations`: the only increment is `animationStarted()`, the first statement of
  the coroutine launched by `animateZoomTo` (ZoomableList.kt:270-277). It is followed, with no
  suspension point in between, by `try { animate(…) } finally { animationEnded() }`. A coroutine
  either never starts its body (cancelled before its first dispatch: neither call runs) or runs
  the increment and then exactly one `finally`, on normal end, on `cancelMotion()` and on scope
  cancellation (composition left). All calls are on the UI thread, so `++`/`--` do not race. Each
  increment therefore has exactly one matching decrement once the coroutine ends.
  (2) `pinchActive`: it is set true only inside the gesture loop. It is set false on the first
  one-finger event, and the `finally` of the same `awaitEachGesture` block resets it when the
  gesture ends or the pointer-input coroutine is cancelled (`if (pinching) state.setPinching(false)`,
  ZoomableList.kt:363-365). `pinching` mirrors the last value set.
- Test: `ZoomGestureInvariantsTest.i2_25_i2_29_randomGesturesKeepZoomFiniteAndSettle` (real
  ZoomableList, 60 seeded random gestures including double taps interrupted at once by a pinch):
  `isZooming` is false after each one settles. Randomized, backing the argument.

### I2-26 OCR run state machine — PROVED (model-checked)
- Invariants (OcrViewModel.kt:211-271, 281-397, 409-427):
  - O1: Failed(offerStandard) ⇒ the stopped run used Enhanced and read no Enhanced page (the
    fallback is offered only before an Enhanced page was read; FR-4).
  - O2: the transition into Failed(offerStandard) makes Standard the chosen engine. `setEngine` may
    change it afterwards, so this is a property of the transition, not of the state.
  - O3: Done.engine is the engine of the run that produced it.
  - O4: a cancelled (or superseded) run never applies a result; the `generation` check drops it.
  - O5: Running ⇔ one run in flight.
- Model: `proofs/ui-feature/ocr_model.py`, a 2-page document under 6 fake-engine scenarios
  (Enhanced loads or not × no page error / EngineCrashed on page 2 / TimedOut on both pages).
  **48 states explored**; O1-O5 hold. The fallback is offered in exactly the 3 can't-load scenarios.
  EngineCrashed on page 2 after an Enhanced page was read ends as Done with 1 failed page, not as an offer.
- Tie to the code: `OcrRunInvariantsTest` + `OcrRunInvariantsUnsupportedTest` (one class per 3
  scenarios, to stay under ~20 s each). They drive the real OcrViewModel + PdfReader with the fake
  engine. A Kotlin port of the model's transition function predicts (phase, chosen engine, offer,
  Done.engine, failed pages) after every event, and the real ViewModel must match it.
  - Real runs can end before the next event (the fake engine is fast). The tie then lets the model
    take its completion step first; the model allows both orders.
  - Exhaustive part: RUN, SETTLE, then every pair of the 8 events, for all 6 scenarios (384 sequences).
  - Sampled part: 2 × 30 seeded random sequences of length 6.
  - At the end the test waits and checks that no late result of a cancelled run appears (O4).
- Not covered: "corrections never refer to dropped text". Marks are clipped to the kept length
  (`clipMarks`, OcrViewModel.kt:383-384) and corrections keep lengths (I2-28 step 4), but no
  dedicated test was written for that.

### I2-27 Reader document life cycle (open / lock / unlock / cancel / close) — PROVED (model-checked)
- Invariants (ReaderViewModel.kt:252-361, 471-482):
  - R1: Open ⇒ a session and no waiting private copy.
  - R2: Locked ⇔ a private copy waits for its password.
  - R3: Idle/Failed ⇒ nothing live, nothing in flight.
  - R4: an unlock in flight only for the waiting copy.
  - R5: an open in flight only while Opening, and alone.
  - R6: at most 2 live document copies, and 2 only while Locked over a shown document (by
    design, the shown document stays open until the new one opens).
  - The model also covers "no completion is applied for a request that is no longer current".
    Each superseding event (open, cancelPassword, close) bumps `generation`, and a stale
    completion only closes or discards its own result. The test checks that this leaves no copy
    on disk.
- Model: `proofs/ui-feature/reader_model.py`: **15 states explored**, R1-R6 hold in all. Rest
  projections (phase, copies): Failed/0, Idle/0, Locked/1, Locked/2, Open/1.
- Tie to the code: `ReaderLifecycleInvariantsTest`. Events are sent without waiting, so a
  completion can land before or after the next event. The test keeps the set of model states the
  real ViewModel may be in. At each SETTLE and at the end it checks the real (phase,
  `reader-*` folders on disk) against the model's possible rest states.
  - Exhaustive part: all 144 sequences of length <= 2 over 8 events, from a fresh reader and from
    one with a document open; every one of the 5 rest projections is reached.
  - Sampled part: 40 seeded random sequences of length 7.
- Not covered here: print and share of the open document. "A password-opened document is never
  printed as encrypted bytes" is the fixed bug P1-3, with its own property in
  `properties/reader/ReaderActionsPropertiesTest`; it was not redone.

### I2-28 An OCR page's filtered text is never longer than its full text — PROVED (argument)
- Relied on: OcrViewModel.kt:377-394 (the cap counts only the full text, I2-21).
- Producers traced:
  1. Text layer (OcrViewModel.kt:315-319): `full` stays null, `whole = text`: equal.
  2. OCR reply: `PdfReader.ocr` (PdfReader.kt:436) takes both texts only from
     `OcrLimits.readTexts(out, units, fullUnits)`. That function returns null unless
     `units in 0..fullUnits` (PdfPageRenderer.kt:475), and the two strings are exactly `units` and
     `fullUnits` chars (`text.length == units + fullUnits`, then substring). A null becomes
     `ReaderOcr.Err` (the page is not read). So **no engine reply, hostile or not**, gives a page
     with filtered longer than full. This is an explicit check, but nothing says the cap depends on it.
  3. The rules behind the reply: `filteredText` keeps a subset of each line's non-blank words
     (Tesseract `keptWords` filters them, Paddle keeps all or none), laid out by the same
     `OcrConfidenceFilter.build`. Per line the filtered part has no more words, the same trimmed
     words and fewer spaces. Each paragraph '\n' in the filtered text maps injectively to one in
     the full text: a break carried from dropped lines lands on the first line the full text keeps
     at or after the flag, and the full builder is non-empty whenever the filtered one is.
  4. Corrector (OcrCorrector.kt:207-209, 248-249): it replaces one UTF-16 unit by a `letter` of
     length 1 (`if (letter.length != 1)` skips it), so corrected texts keep their length.
  5. Show/hide doubtful only picks which of the two stored texts is shown.
  So a real page cannot break it, and neither can a hostile reply.
- Tests: `OcrTextInvariantsTest.i2_28_rulesNeverMakeFilteredLongerThanFull` (20,000 random pages,
  both rules; randomized, backing step 3) and `…replyCheckRefusesFilteredLongerThanFull` (exhaustive
  over units, fullUnits in 0..6 on the real `readTexts`, step 2).

### I2-29 No real pinch produces a NaN zoom target (assumption A2) — PROVED (argument)
- Statement: the targets `ZoomMath.zoom` receives are never NaN, so I2-01's precondition holds.
- Call sites: `animateZoomTo` (ZoomableList.kt:270) animates between `state.scale` (I2-01: finite)
  and a target from `doubleTapTarget` or `step` (`clampScale(scale * 1.5f or / 1.5f)`, finite).
  The pinch (ZoomableList.kt:336-341) uses `state.scale * event.calculateZoom()`.
  Compose's `calculateZoom` (disassembled from foundation's `TransformGestureDetectorKt`)
  returns `1f` when either centroid size is 0 (zero span, one finger, unspecified centroid)
  and otherwise `current / previous`. Both sizes are mean distances from the finite pointer
  positions (A4), so the ratio is positive, or +Inf in the absurd case, and +Inf clamps to max.
  NaN would need both sizes infinite: pointer coordinates above about 1e19 px, which no
  MotionEvent reports. The saved-state restore clamps a value that was already in range.
- Test: the same `ZoomGestureInvariantsTest`, with zero-span pinches (two fingers on one point,
  one moving away and back; two fingers moving together) among the gestures. Scale and offset stay
  finite and in range.

## Left out
I2-07 (baseRequest width/height in Int) was withdrawn: it is an explicit `coerceIn(1, Int.MAX_VALUE)`.
Explicitly guarded code (tool ViewModels' move/remove index checks, `require` in `ReaderLimits`),
properties already covered by fixed-bug property tests (planner item size/detail coverage RDR-1/2,
selection surrogate clamp H5-6, search rect fetching Z2/Z4, share naming RD-2), `Reorder.kt` (UI
only; indices are checked in the ViewModels), `TextExport` share-name truncation (RD-2 property),
`DocxWriter`, and UI composition code.
