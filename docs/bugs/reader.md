# Reader bug ledger (B3)

Every bug found fixed in the PDF reader area (`feature/reader/**`, `ui/reader/**`, the open-with
path in `MainActivity.kt` and `ui/nav`), with the property its fix establishes and the test that
covers it. Sources: `git log` of these paths (53 non-merge commits), `REVIEW.md` (sections "PDF
reader review (RDR, RF)", "Reader: open with and copy text (H1–H3)", "Reader: menu, go to page,
passwords, search, share, print (K1–K5)", the "read any PDF" round and the Z3/Z4/Z5 reviews) and
`HANDOFF.md`. Written at `e20bf18`.

Property tests live in `app/src/test/java/app/venkat/offkit/properties/reader/` (runner:
`PropSupport.kt`; fixed seed, override with `OFFKIT_PROP_SEED`). Run:
`./gradlew testDebugUnitTest --tests 'app.venkat.offkit.properties.reader.*'`.

Findings in this area's review sections that belong to the engine (RF-*, H5-1, H5-7, K7-1..3,
W1..W5, Z1-*, Z3-*, Z4-2..8) or to `core/` (RDR-6 size check, H5-9 folder-deletion race,
RDR-1's `PdfReader.sanePageDims`, Z5-2's process-scope copy) are other workers' ledgers and are
not repeated here. Z2-4 and Z2-6 are Result-screen bugs (job-flow UI), also not here.

Prefix `P:` = covered by a property test in `properties/reader`. `N:` = not property-testable
here; the reason and the existing example test are given. `UNCOVERED` = a property is possible but
was not written; the existing example test is named.

## Ledger

| ID | Defect (one line) | Fix | Property the fix establishes | Test |
|---|---|---|---|---|
| RDR-1 | A page with an extreme aspect ratio (10 x 14,400 pt) crashed the UI in `Constraints.fixed`. | `804cf74` | For any page size in [1, 2,880,000] pt and item width in [1, 8,191] px: item height in [1, 60,000], the page rect is finite, inside the item, keeps the page's aspect ratio, and the base render fits its pixel cap and its rect. | P: `ReaderPlannerPropertiesTest#everyPageGetsABoundedItemThatContainsItsRect` |
| RDR-2 | Text soft at zoom 1 on wide items (base capped at 2.5 MP: 0.52 px per screen px). | `74d1891` | For any page, width and visible part small enough for one detail render, at zoom 1 the best layer (base or detail) is at least 0.9 as sharp as the screen needs; at any zoom a detail covers the visible part and fits the detail budget. | P: `ReaderPlannerPropertiesTest#visibleTextIsSharpAndDetailCoversTheVisibleRect` |
| RDR-4 (UI part) | The viewport was reported every frame while panning zoomed. | `3be6bec` | Viewport reports are debounced by 120 ms (`VIEWPORT_SETTLE_MS`). | N: a timing property of a Compose `snapshotFlow` in `ReaderScreen`; no pure seam to generate event timings against without a frame clock. Example: `ReaderViewModelTest#staleViewportsAreCoalescedAndTheInFlightRenderIsNotCancelled` (the VM side). |
| RDR-5 | A failed page gave no reason. | `ea12ebd` | (wording) | N: UI text, not a property. Example: `ReaderScreenTest` (page error tests), `ErrorTextTest#everyPdfErrorHasTitleAndBody`. |
| RDR-7a | `ReaderScreenTest.rendered(index)` did not match the page it named. | `9758246` | (test bug, no product change) | N: test-only defect. |
| D1-flow | `page(i)` returned a new flow per call, restarting collectors. | `8fb8484` | Same `StateFlow` instance per (document, page). | N: identity of one object for one document; a property adds nothing over the example. Example: `ReaderViewModelTest` (D1 tests, `openReportsNameAndPages…`). |
| D2-indicator | The page indicator recomposed the screen every frame. | `8bcb358` | (performance) | N: recomposition count, visual/perf only. Example: `ReaderScreenTest`. |
| K4-order | The render worker was launched (Main.immediate) before fields it uses were initialised; search count semantics. | `2f32ca8` | (declaration order) | N: initialisation-order bug, hit by every construction; covered by every `ReaderViewModelTest` test. |
| H3-10 | A reader restored after process death without its document launched the picker. | `1d47958` | (navigation) | N: one process-death path through `SavedStateHandle` and nav; example: `ReaderScreenTest` / `OpenWithIntentTest#afterProcessDeathTheRedeliveredViewIsNotReused`. |
| H5-2a | Copying a crafted page (~600,000 chars) crashed: `setPrimaryClip` threw on the main thread. | `94024e4` | For any text and cap: the clip is a prefix, at most the cap, at least cap-1 long, never ends in half a surrogate pair; a clipboard that throws gives `FAILED`, never an exception. | P: `ReaderSelectionPropertiesTest#theClipboardGetsABoundedWholeCharacterPrefix` |
| H5-2b | Select all on a page of very many lines drew one rectangle per line each frame. | `94024e4` | For any list of line rectangles: at most `max` are drawn and together they cover every line. | P: `ReaderSelectionPropertiesTest#highlightsAreBoundedAndCoverEverySelectedLine` |
| H5-3 | An untyped `VIEW` made `MainActivity` call `ContentResolver.getType` on the main thread (ANR). | `091ac85` | For any intent: no provider call on the main looper. | UNCOVERED (property-testable, not written in this round): property-testable in principle over random intents with Robolectric, not written in this round. Example: `OpenWithIntentTest#noIntentType…` (4 tests). |
| H5-4 | A `VIEW` relaunched from Recents was opened again. | `06f98ce` | Any intent with `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY` is never a request. | UNCOVERED (property-testable, not written in this round): `documentUri` is private to the Activity; property needs an Activity per case. Example: `OpenWithIntentTest#aViewRelaunchedFromRecentsIsNotOpenedAgain`. |
| H5-6 | A supplementary character at the end of a selection was copied as a lone high surrogate. | `b642401` | For any text (with surrogate pairs) and any long press and handle drags (also off the page): the selection is one range inside the text, the copy text is exactly each touched line's substring (trailing blanks dropped, "\n" between rows), and has no lone surrogate. | P: `ReaderSelectionPropertiesTest#anyDragKeepsAContiguousRangeAndCopiesExactlyItsText` |
| K2-focus | Go to page field did not take focus (dialog composition). | `714c4af` | (focus) | N: UI focus. Example: `GoToPageTest`. Go to page parsing has a property anyway: `ReaderSelectionPropertiesTest#goToPageAcceptsExactlyTheInRangeNumbers` (any string maps to a page in 1..n exactly as a BigInteger oracle says, or to a refusal). |
| K4-close | Search stayed open when another PDF was opened (also one waiting for its password). | `612d302` | Any open of another document ends the search. | UNCOVERED (property-testable, not written in this round): model-based over VM events is possible but not written. Example: `ReaderViewModelTest#anotherDocumentCancelsTheScan`. |
| K7-6 (V1) | Search matching ran on the main thread. | `895b160` | For any pages and query, the scan with matching on `Dispatchers.Default` gives exactly the same results as inline (metamorphic); the thread placement itself is an example test. | P: `ReaderSearchPropertiesTest#matchingOnTheComputeDispatcherGivesTheSameResultsAsInline`; plus `ReaderSearchPropertiesTest#hitsEqualANaiveOracleAndAreOrderedDisjointAndWhole` (matching vs a naive oracle). Example: `ReaderSearchTest#matchingAndRectanglesRunOnTheComputeDispatcherAndResultsOnTheCaller`. |
| V1-apply | A page's hits could be seen (or left, on cancellation) without their current hit: the scan suspended between adding hits and setting `current`. | `a179c55` | For any pages, query, start page and a cancellation at any callback: at every observation point hits are in document order, each page's hits are all there or none, `current` exists as soon as any hit does; an uncancelled scan finds exactly the oracle's hits, counts unreadable pages, and its first hit is the first from the start page. | P: `ReaderSearchPropertiesTest#aScanCancelledAnywhereLeavesConsistentResults` |
| Z2-1 | Next/Previous onto a hit whose page's rectangles were being fetched revealed the page top only. | `9831764` | (VM timing) | UNCOVERED (property-testable, not written in this round): needs the VM with a gated fake engine; example `ReaderViewModelTest#nextOntoAHitWhosePageRectanglesAreInFlightRevealsItsRectangleWhenTheyArrive`. |
| Z2-2 | Rectangles were stored for a page that left the viewport during the fetch. | `1e44662` | Rectangles are kept only for pages near the viewport when they arrive. | UNCOVERED (property-testable, not written in this round): the scan-level half (`keepRects`) is exercised by the cancel property only for "rects only for pages with hits". Example: `ReaderViewModelTest#rectanglesThatArriveAfterTheirPageLeftTheViewportAreNotKept`. |
| Z2-3 | A page whose text read failed was fetched again on every viewport report. | `92b47ee` | (VM) | UNCOVERED (property-testable, not written in this round): example `ReaderViewModelTest#aPageWhoseRectanglesCannotBeReadIsNotFetchedAgainOnEveryViewport`. |
| Z4-1 | Rectangles that failed with `EngineUnavailable` never came back for that query. | `1295e58` | Only `EngineUnavailable` is transient; such pages are read again. | UNCOVERED (property-testable, not written in this round): examples `ReaderViewModelTest#rectanglesThatFailedWithAnUnreachableEngine…` (2 tests) and `…FailedForGoodAreNotReadAgainByScrollingOrNext`. |
| P1-3 | Print of an encrypted PDF (needs the decrypted copy; no double start; nothing printed after the document was closed or replaced). | `e6b6f27` | For any sequence of open (plain/protected), close, Print, cancel print, Share and waits: every Print handed over is for the document open at that moment and carries its readable bytes (decrypted copy for a protected one), every Share is for the open document, and no protected document is decrypted more than once. | P: `ReaderActionsPropertiesTest#printAndShareOnlyEverHandOverTheOpenDocumentsReadableBytes` |
| W6 | Back from a reader opened by another app did not return to that app (also during the enter transition). | `0a43faa`, `cc30e87` | (navigation) | N: nav/task behaviour over a few fixed paths. Examples: `OpenWithIntentTest#coldViewOpensTheReaderOnTheDocumentAndBackReturnsToTheCaller`, `#backOnTheErrorScreenOfAnotherAppsDocumentReturnsToIt`. |
| Z5-1 | Back in a second reader over Compress popped two readers and the unsaved result. | `eaa5c1b` | A leaving reader pops only its own entry, once. | N: Compose navigation; a back-stack model test would need the whole NavHost per case. Example: `ReaderCompressTest#backFromAReaderOfAnotherAppOverAnUnsavedResultPopsOnlyThatReader`. |
| Z5-2 | Back during Save a copy cancelled the write silently. | `4756c24` | (lifetime) | N: the copy runs in `core` (process scope), not in this area. Example: `ReaderShareTest#saveACopyWritesThePrivateCopyByteForByteAndSaysSaved`. |
| Z5-3 | A job started over a live reader wiped that reader's share copy. | `6a9ef52` | Compress is disabled while a share copy is prepared; a job from a reader copy keeps `cache/shared/`. | N: the wipe is in `core/PdfJobs`, outside this area; examples `ReaderCompressTest#compressIsDisabledWhileAShareCopyIsPrepared`, `PdfJobsTest#aJobFromAReadersCopyKeepsTheShareCopiesAndAJobFromAFileWipesThem`. |
| Z5-4 | Cancelling the password prompt of another app's PDF over an in-app document left Back pointing out of the app. | `c014690` | (origin flag) | UNCOVERED (property-testable, not written in this round): example `OpenWithIntentTest#cancellingThePasswordOfAnotherAppsDocumentOverAnInAppReaderKeepsBackInOffkit`. |
| Z5-5 | A leaving reader could take a view request meant for a new one. | `1b66323` | Only the top entry's reader receives a request. | N: no test exists (REVIEW: "No test"); nav composition only. |
| Z5-6 | The "opened from another app" flag was lost after process death. | `6b6fdc9` | (saved state) | N: one restore path; example `OpenWithIntentTest` restore tests. |
| Z5-7 | Save a copy said "check free space" when the PDF had been closed. | `3efb7af` | (wording) | N: message choice; example `ReaderShareTest` (closed-document tests). |
| Z5-9 | Stale comments. | `6b6fdc9` | — | N: comments only. |

Contract properties without a past bug (written because the task asks for these shapes):
`ZoomMathPropertiesTest#scaleAndPanStayInBoundsForAnyGestureSequence` (any pinch/pan/double-tap/step
sequence keeps scale in [min, max], pan in [0, maxOffsetX], no pan when not zoomed, the list fills
the viewport), `ZoomMathPropertiesTest#aPinchKeepsTheFocalPointUnderTheFingers`,
`ReaderPlannerPropertiesTest#thePlanCoversTheVisiblePagesWithinBudgetAndIsStable` (every visible
page's base first, neighbours only within the base budget and distance, no duplicates,
deterministic and independent of the visible list's order),
`ReaderSearchPropertiesTest#resultsStayInDocumentOrderWhateverOrderPagesArriveIn`,
`ReaderSelectionPropertiesTest#suggestedNamesAreSafeFileNames` (Share / Save a copy names).

## Totals

- Bugs in the ledger: 32.
- Covered by a property test: 8 (RDR-1, RDR-2, H5-2a, H5-2b, H5-6, K7-6, V1-apply, P1-3).
- Not covered by a property test: 24. Of these, 16 are not property-testable (wording, focus,
  performance, test-only, single navigation/restore paths, or code outside this area), and 8 could
  be tested as properties but were left out of this round to stay within budget: H5-3, H5-4, K4-close,
  Z2-1, Z2-2, Z2-3, Z4-1 and Z5-4. Each of the 8 has the example test named in its row.
- Mutation-checked: 7 bugs (8 mutants; 7 killed, 1 survived; see below).
- New counterexamples: 0.

## Mutation checks

Each fix below was broken by hand in `app/src/main` (then restored with
`git checkout -- app/src/main`) and only the covering test class was run.

| Bug | Mutation | Result: first failure line |
|---|---|---|
| P1-3 | `ReaderShare.print`: protected document prints `reader.openSource(doc)` (the encrypted file) instead of the decrypted copy | Killed. `Property 'reader-actions' failed (seed=1047575, case=2 of 60, shrink steps=15)`; minimal input `[OPEN_PROTECTED, PRINT]`; `print of doc1.pdf (encrypted=true) hands over %PDF-1.7` |
| P1-3 (second half) | `ReaderShare.print`: `if (current() !== doc) return@launch` removed | **Survived.** `PdfReader.close` already makes the pending `preparePrint` return `Err(Cancelled)`, so with the fake engine no stale print reaches the screen; this guard is a second line of defence that the model cannot reach. Example `ReaderPrintTest#leavingOrOpeningAnotherDocumentDuringPreparationPrintsNothing` covers the path. |
| RDR-1 | `ReaderPlanner.fit` back to `itemWidthPx / widthPt` (no height cap) | Killed. `Property 'planner-item' failed (seed=1047575, case=4 of 5000, shrink steps=0)`; input `(PageDims(widthPt=1.0132966, heightPt=2880000.0), 320)`; `aspect 0.0053…, page 3.5E-7, rect ItemRect(0, 0, 320, 60000)` |
| RDR-2 | `detailPlan`: no detail at zoom 1 (`if (zoom <= NO_DETAIL_ZOOM) return null`) | Killed. `Property 'planner-detail' failed (seed=1047575, case=6 of 3000, shrink steps=0)`; `sharpness 0.7446107 at zoom 1 (base 7.37E-4, detail null)` |
| H5-2a | `capForClipboard`: surrogate check removed | Killed. `Property 'selection-copy-cap' failed (seed=1047575, case=1 of 2000, shrink steps=0)`; `split pair in '…'` |
| H5-2b | `boundedHighlights` returns every rectangle | Killed. `Property 'selection-highlights' failed (seed=1047575, case=0 of 500, shrink steps=0)`; `216 rectangles for max 11` |
| H5-6 | `PageText.clamp`: no extension over the low surrogate at the end | Killed. `Property 'selection-drags' failed (seed=1047575, case=2 of 2000, shrink steps=4)`; minimal: 2 lines, one anchor drag; `copied '…' expected '…'` (lone high surrogate) |
| V1-apply | `scanPages`: `yield()` between `results.addPage(found)` and setting `current` | Killed. `Property 'search-scan-cancel' failed (seed=1047575, case=65 of 600, shrink steps=0)`; `end: hits [SearchHit(page=6, …), …] but current null` |

## Not researched

- `HANDOFF.md` and `HANDOFF-NEXT.md` were not read line by line for reader bugs; the ledger rests on
  `git log` of the area and `REVIEW.md`.
- Commits that touch the area only as part of other features (`923d01b`, `96709bc` OCR entry;
  `a15bcc0`, `6aea74b` R1 open in reader; `604a4b1`, `805d21d`, `5c497f9` W8 features;
  `137298b`, `377d66b`, `da8a6e0`, `9dd9262`, `585ec4b`) were read by message only, not by diff.
- `ui/nav` beyond the Z5 and W6 commits (e.g. `AppNavHost` history before the reader existed).

## New counterexamples

None. Every property passes on `e20bf18` with the default seed.
