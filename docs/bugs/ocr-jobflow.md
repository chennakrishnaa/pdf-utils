# Bug ledger: OCR, text export, tool screens and job flow (B4)

Scope: `engine/ocr/**`, `engine/CtcEvidence.kt`, `engine/ops/OcrPageOp.kt`, `feature/ocr/**`,
`core/textexport/**`, `feature/{merge,compress,imagestopdf,addimages}/**`, `ui/components/**`,
`ui/home/**`, and the job flow they share (`core/JobViewModel.kt`, share names in `core/PdfJobs.kt`).
Sources: `git log` of these paths, REVIEW.md (RD redesign review and follow-up, OCR review T6,
Enhanced engine review PD, fix round FR, H2/H3), HANDOFF.md.

Property tests: `app/src/test/java/app/venkat/offkit/properties/ocr/` (runner `PropSupport.kt`,
seed `0x0FFC17B4`, override with `OFFKIT_PROP_SEED`). All class names below are in that package.

## Fixed bugs

| ID | Defect | Fix | Property the fix establishes | Covering test |
|---|---|---|---|---|
| HR-2 | A "correction" equal to the reading (anchor "kırk" for "KIRK") was shown as CORRECTED "KIRK -> KIRK" and blocked real corrections | e20bf18 | For any run, every CORRECTED mark's text differs from its `original` in exactly one position, and the output equals a naive scan oracle of rules a-e | `CorrectorPropertiesTest#correctionsEqualTheOracleAndAreSingleLetterSubstitutionsFromAnchors` (**mutation-checked**) |
| HR-1 | Corrector scanned every anchor for every doubtful mark (18 s), the run's anchor set had no cap, and it never checked for cancellation | e20bf18 | (a) Indexed lookup == plain scan for any run; (b) `addAnchors` never grows past `MAX_RUN_ANCHORS` and keeps the first distinct words; (c) a cancel at any `checkActive` call throws and leaves the input unchanged; a cancel at call 1 always stops it | `CorrectorPropertiesTest#correctionsEqual...` (a), `#theRunAnchorSetIsCappedAndFirstPagesWin` (b), `#cancellationAtAnyPointLeavesNoPartialState` (c). The speed itself: example `ocr/OcrCorrectorSpeedTest` |
| HR-4 | Anchors of a page were added before the `MAX_TOTAL_CHARS` cap check, so text the user never sees could confirm corrections | e20bf18 | Anchors come only from text that was kept | **UNCOVERED**. Reason: every case needs a run past `ExtractLimits.MAX_TOTAL_CHARS` (5,000,000 chars) through `OcrViewModel`, with hand-built CTC evidence on a doubtful word whose only anchor lies in the cut-off part. That fits a few example cases, not a many-case property under ~20 s. No existing test checks it; `ocr/OcrViewModelTest#readerRunCorrectsFromAnchorsOfItsOwnPagesOnly` checks a different rule. The fix is the one-line filter `pageAnchors.filter { kept.contains(it) }` in `OcrViewModel` |
| FR-2 | A correction could put a capital letter inside a lower-case word (`vlasker` -> `vlOsker`) | 42100e0 (E1) | For any correction, the replaced letter keeps the upper/lower case of the letter it replaces | `CorrectorPropertiesTest#correctionsEqual...` (**mutation-checked**) |
| FR-3 | A correct reading changed on weak evidence; a hyphen tail (`ment`) became an anchor | 42100e0 (E1), rule replaced by the CTC gap in 6f02648 (F1) | (a) Every correction has CTC gap <= `MAX_CTC_GAP`; (b) the first word of a line after a line ending in `-`, U+2010 or U+00AD is never an anchor; anchors are exactly the clear, kept, letters-only words | (a) `CorrectorPropertiesTest#correctionsEqual...`; (b) `FilterPropertiesTest#anchorsComeOnlyFromClearKeptWordsAndNeverFromAHyphenTail` |
| FR-1 | An OCR reply with candidates could exceed the Binder limit and be lost | 42100e0 (E1); evidence pool 6f02648 | Any OCR reply (up to 2,000 marks per view, evidence up to 512 steps, up to 3,000 anchors) is a parcel of at most `MAX_REPLY_BYTES`; units and `truncated` arrive exactly; marks, evidence and anchors are only dropped (anchors as a prefix), never changed | `OcrReplyPropertiesTest#everyReplyFitsTheBudgetAndOnlyDropsAdvisoryData` (60 cases, **mutation-checked**). Example: `engine/remote/OcrReplyBudgetTest` |
| FR-8a | "Dotted underline" note shown when the only doubtful marks are past the preview cut | 42100e0 (E1) | `OcrText.hasMarks` iff some DOUBTFUL mark ends within `capText(page, PREVIEW_PAGE_CHARS)` | `FilterPropertiesTest#theDottedUnderlineNoteNeedsADoubtfulMarkInsideThePreview` |
| FR-8b | An unsure comma made `quindle,` doubtful | 42100e0 (E1) | For any decoded line, a word's confidence is the minimum over its letters and digits (all characters only if it has none) | `FilterPropertiesTest#wordConfidenceCountsLettersAndDigitsOnly` |
| FR-8c | HANDOFF-NEXT quoted the note wrongly | 42100e0 | Not property-testable: documentation wording | none needed |
| FR-8d | Corrector ran on the main thread | 42100e0 | Not property-testable: thread placement (`withContext(Dispatchers.Default)`), not an input/output relation | example not identified |
| FR-4 | A load/crash failure after pages were read dropped those pages and switched the saved engine to Standard | 881ab4f (E2) | For any page outcomes (text layer / read / ordinary failure / "cannot run" of each kind): before any recognised page -> Failed with the offer, choice Standard; after one -> Done with the pages up to it, choice kept, nothing recognised past it, `textLeftOut` iff pages remain | `OcrReplyPropertiesTest#aCannotRunFailureOffersStandardOnlyBeforeAnEnhancedPageWasRead` (40 runs, **mutation-checked**). Examples: `ocr/OcrViewModelTest#enhancedFailureAfterAReadPageKeepsThePagesAndTheChoice`, `#aTextLayerPageDoesNotCountAsAnEnhancedPageRead` |
| FR-5 | Fallback classification matched LinkageError / UnsupportedOperationException / class names, also from the MuPDF render | 881ab4f (E2) | `enhancedCannotRun(e)` iff `EngineCrashed`, `NotImplemented`, or `Io` whose own cause is an `OcrEngineLoadException`, for any error/cause | `FilterPropertiesTest#onlyALoadFailureOrAnEngineDeathOffersTheOtherEngine` (**mutation-checked**). Wire path: example `ocr/OcrFallbackTest` |
| PD-7 | XY-cut stopped at depth 40, merging columns below it line by line | 7365839 | For 0..80 full-width rows above two columns (separated by a clear gap), reading order is header top-down, whole left column, whole right column; for any boxes the order is a deterministic permutation | `PaddleGeometryPropertiesTest#twoColumnsUnderAClearGapNeverInterleave` (**mutation-checked**), `#orderIsADeterministicPermutation` |
| PD-6 | Heading merged into its first paragraph (gap compared with the taller row) | 7365839 | In an evenly spaced column, a full-width heading 1.6 to 2.4 times the body height starts a paragraph (unless it is the first line), and so does the line after it | `ParagraphPropertiesTest#aFullWidthHeadingStartsAParagraphAndSoDoesTheBodyAfterIt` (**mutation-checked**) |
| F2-rows | A handwritten word written above the baseline got its own row, read before its line's lead-in | 71b9ff8 | For any fill-in line where the raised word overlaps the lead-in by more than half the smaller height (height ratio <= 2), the two are one row, lead-in first | `PaddleGeometryPropertiesTest#aRaisedHandwrittenWordStaysInItsLineAfterTheLeadIn` |
| F2-heading / FR-7 (part) | One tall box (superscript, handwriting) in a line broke a sentence as a "heading" | 71b9ff8 | In an evenly spaced column, a full-width single-box line up to 1.4 times the shortest body line adds no break | `ParagraphPropertiesTest#aSingleBoxLineUnderTheLoneBoxRatioBreaksNothing` (**mutation-checked**: ratio 1.5 -> 1.3). The narrow off-centre case: example `PaddleUnitTest` |
| PA3-para | Every XY-cut block was a paragraph; breaks at every loose row | 4cfee4b | A column of 2 to 30 evenly spaced body lines (2 to 5 words each) has no break after its first line | `ParagraphPropertiesTest#evenlySpacedLinesOfOneColumnAreOneParagraph` |
| PD-9 | Line-level score dropped whole correct lines; words had no own confidence | 7f13d58 (A1) | Each word carries its own confidence (see FR-8b); the full view keeps every word | Partly: `FilterPropertiesTest#wordConfidenceCountsLettersAndDigitsOnly`, `#doubtfulWordsAreMarkedInKeptAndDroppedLines`. The line rule itself is unchanged by design |
| F1-marks | Words of dropped lines were not marked, so the corrector never saw the handwritten word | 6f02648 | Full view: every doubtful non-blank word of every line is marked, in order, over exactly its text; filtered view: those of kept lines; marked text == plain text | `FilterPropertiesTest#doubtfulWordsAreMarkedInKeptAndDroppedLines` |
| F1-ctc | Corrector never fired: the right letter was only a 3rd alternative at one step | 6f02648 | CTC forward score == ln(sum over all alignments); scores over all texts sum to 1; monotone in every emission; evidence gives the top-5 classes within 0.0181 nats and the floor otherwise; greedy decode == naive oracle | `CtcPropertiesTest#forwardScoreEqualsTheSumOverAllAlignments`, `#forwardScoreIsALogProbabilityOverAllTexts`, `#forwardScoreIsMonotoneInEveryEmission`, `#evidenceGivesTheTopClassesWithinTheQuantisationErrorAndTheFloorOtherwise`, `#greedyDecodingEqualsANaiveOracle` |
| OCR-11 | hOCR built and discarded on every page (undocumented) | 112c5fb | Not property-testable: KDoc only | none |
| PD-8 | Engine choice lost on process death | ac921fa / E2 (`ocr_engine` in SavedStateHandle) | Not property-testable here: process restore, one state value | example: `OcrViewModelTest` saved-state tests (not identified by name) |
| RD-1 | `Done.shared` set when the chooser launched, so a dismissed share sheet dropped the result without asking | 38ef96b (T21) | For every job state, leaving asks iff Running, saving, or never saved; a share never protects | `JobFlowPropertiesTest#onlyACompletedSaveProtectsAResultAndUnknownSizesNeverShowNoGain`, and the end check of `#anyTapSequenceSavesEachStartedDestinationOnceAndNeverGuessesAName`. Example: `ui/JobFlowTest#shareTapOnUnsavedResultStillAsksBeforeLeaving` |
| RD-2 | Share name capped in code points, not bytes: ENAMETOOLONG for long CJK/emoji names | d19aec0 | For any name, the PDF share name and the text-export share name are <= 200 UTF-8 bytes, one path segment, keep the extension, split no surrogate | `TextExportPropertiesTest#shareNamesFitTheFileNameLimitAndKeepTheirExtension` |
| RD-3 | Every Share tap made a new full copy | d258707 | For any share / handled / open / copy-deleted sequence, sharing again gives the same Uri while the copy exists, and there is at most one shared folder | `ShareFlowPropertiesTest#oneCopyPerResultAndNoShareSheetAfterOpen` (**mutation-checked**: reuse disabled -> two folders). Examples: `core/JobViewModelTest#repeatedShareReusesOneCopyAndRecreatesItIfDeleted`, `core/PdfJobsTest#prepareShareReusesOneCopyPerOutputWhileItExists` |
| RD-4 | A second save dialog's destination was ignored and left as an empty document; Save could open two dialogs | f5c4a85 (UI) + c2fb457 (ViewModel) | For any sequence of save(new)/save(null)/save(same)/share/settle events, a save starts only when not saving; each started destination gets the output exactly once and every other destination nothing | `JobFlowPropertiesTest#anyTapSequenceSavesEachStartedDestinationOnceAndNeverGuessesAName` (**mutation-checked**, ViewModel guard). UI dialog guard (`saverOpen` in `OffkitJobFlow`): example `compress/CompressScreenTest#doubleTapOnSaveOpensOneDialogUntilItReturns` |
| RD-7 / PR-1 | Saved row guessed a name (`suggestedName`, then the Uri's last segment) when the provider reported none | 9163812, PR-1 in T16 | After any event sequence, `savedName` is the provider's DISPLAY_NAME of the last started destination, or null | `JobFlowPropertiesTest#anyTapSequence...` (not separately mutation-checked). Examples: `ui/JobFlowTest#savedWithoutNameDoesNotGuessIt`, `core/JobViewModelTest#savedNameIsNullWhenProviderReportsNoName` |
| PR-4 | A stale shared copy's folder stayed until the next wipe | f02083f | After the copy is deleted, the next share gives a new Uri and the old folder is gone (at most one shared folder at any time) | `ShareFlowPropertiesTest#oneCopyPerResultAndNoShareSheetAfterOpen` |
| T10-2 | `originalBytes <= 0` was not treated as unknown; save errors not shown on every screen | 10e5e87 | For any Done, NoGain only when `noGainAsError` and `originalBytes > 0` and `bytes >= originalBytes`; `savingPercent` in 0..100, 0 iff not smaller, never overstated | `JobFlowPropertiesTest#onlyACompletedSaveProtects...`, `#savingPercentIsBoundedAndHonest`. Error snackbar on every screen: UI, example `ui/JobFlowTest` |
| T7 | Merge: the moved file lost its selection; order on screen not checked | 49635de | For any moveUp/moveDown/remove sequence (any index, out of range too) the list equals a list model and keys stay unique | `JobFlowPropertiesTest#anyMoveAndRemoveSequenceKeepsTheMergeListAPermutationOfTheModel` (ViewModel list). Selection-by-key is Compose state: example `merge/MergeScreenTest` |
| RD-5 | "Files you save or share show up here" did not match behaviour | 5c79fd2 | Not property-testable: wording | `ui/HomeRecentsTest#emptyStoreShowsHint` |
| RD-8 / T15 | Share test flake (FileProvider static cache across Robolectric tests); save-failure and no-app wording | bd6765a | Not property-testable: test-harness fix and wording | `core/CoreTestSupport.clearFileProviderCache` used in set-up |
| T13b-3 | Image hints hidden with no images | 7823fbb | Not property-testable: layout | Images to PDF / Add images screen tests |
| T13b-4 | Disabled primary buttons showed an icon | 6bc3832 | Not property-testable: icon rendering | none (PR-7 notes no test) |
| Z2-4 | Open on a saved result left a share being prepared, which popped up on return | 7cd279b | After Open (`onShareHandled`), including straight after a Share tap, no share request appears until the next Share | `ShareFlowPropertiesTest#oneCopyPerResultAndNoShareSheetAfterOpen` (the ViewModel half; the screen calls `onShareHandled` before `onOpen`) |
| Z2-6 | Open stayed enabled while saving again | 8121c6f | Not property-testable beyond a UI state check | `ui/JobFlowTest#openIsDisabledWhileSavingAgain` |
| 1c4eb31 | Share label used a removed string | 1c4eb31 | Not property-testable: resource name | compile + screen tests |
| T4 | Recent header too tall without Clear | 4894066 | Not property-testable: layout | `ui/HomeRecentsTest` |
| T3a | File-row toolbar clipped at large font scales | a68c548 | Not property-testable: layout | `ui/ComponentsTest` |
| E2-doc / lint | OcrFallback KDoc named engine classes (verify.sh rule); message strings read outside LocalResources (lint) | e5e60a2, 93bf1c7 | Not property-testable: static rules | verify.sh, lint |

## Mutation checks (fix broken in main code, covering property run, `git checkout -- app/src/main`)

| Bug | Mutation | First failure line |
|---|---|---|
| HR-2 | removed `if (candidate == word) return true` in `OcrCorrector` | `property 'corrector == naive oracle; ...' failed (seed=268179380, case=4, ...)`: mark of `AoiIab` changed to CORRECTED with anchor `aoiıab` |
| FR-2 | `inCaseOf` returns the anchor's letter as given | `... failed (seed=268179380, case=74, ...)`: `'ibaA' -> 'ibai' changed the letter case` |
| PD-7 | `MAX_CUT_WORK = 40L` | `property '0..80 full-width rows, a 35 px gap, then two columns: ...' failed (seed=268179380, case=0, ...)` |
| FR-5 | `Io` also matches `LinkageError` / `UnsupportedOperationException` | `property 'enhancedCannotRun iff ...' failed ...`: `enhancedCannotRun(Io(cause=java.lang.UnsatisfiedLinkError: OcrEngineLoadException)) = true` |
| RD-4 | `JobViewModel.save`: `if (isSaving)` -> `if (false)` | `property 'save/share/dialog-result sequences: ...' failed (seed=268179380, case=3, ...)`: minimal input `[SaveNew(named=false), SaveNew(named=true)]`, `named1.pdf was written (15 bytes) though no save started for it` |

| FR-1 | `encodeOcr` fits to `Int.MAX_VALUE` instead of `MAX_REPLY_BYTES` | `... failed (seed=268179380, case=2, ...)`: minimal input `Ok(units=53269, fullUnits=119498, marks=0, fullMarks=1952, evidence=522790 B, anchors=2875)`, `reply of 872400 bytes` |
| FR-4 | `if (cannotRun && enhancedRead)` -> `if (cannotRun && false)` | `... failed (seed=268179380, case=10, ...)`: minimal input `([OK, CANNOT_RUN], 2)`, state `Failed(error=Io(OcrEngineLoadException: load), ...)` |
| PD-6 | `LONE_BOX_HEADING_RATIO = 100.0` | `property 'a full-width heading 1.6..2.4x the body height, ...' failed (seed=268179380, case=0, ...)` |
| F2-heading | `LONE_BOX_HEADING_RATIO = 1.3` | `property 'one full-width single-box line up to 1.4x ...' failed (seed=268179380, case=8, ...)` |
| RD-3 | `PdfJobs.prepareShare` never reuses `sharedCopy` | `property 'any share/handled/open/delete sequence: ...' failed (seed=268179380, case=2, ...)`: minimal input `[SHARE_THEN_OPEN, SHARE_THEN_OPEN]`, `step 1: shared folders [8cb012a0-..., 0c7ca5...]` |

`git diff e20bf18 -- app/src/main` is empty after the checks.

## New counterexamples (found on current code; not fixed; tests marked @Ignore)

- **NC-1, fixed: `writeTxt` dropped a trailing lone high surrogate.** The KDoc says "An unpaired surrogate is written as `?`", but `writeTxt(listOf("a\uD83D"))` gave `a`, not `a?`. Cause: `writeTxt` writes through an `OutputStreamWriter`, whose encoder holds a high surrogate back until the next character arrives, and `writeTxt` only flushes (it must not close `out`), so the held surrogate was never encoded. Mid-text the same surrogate already became `?` (`writeTxt(listOf("a\uD83D", "b"))` gives `a?\n\nb`). Fix (core/textexport/TextExport.kt, `writeTxt`): when the last page ends with a high surrogate, the page is written without it and then `?`, the encoder's own replacement, so the output equals `TextExport.joinPages(pages).toByteArray(UTF_8)` for every input. Text without unpaired surrogates is written byte for byte as before. OCR text could not reach this (`OcrLimits.clean` drops unpaired surrogates). Tests, now un-ignored and passing: `CounterexamplesTest#nc1TrailingLoneHighSurrogateOfTheLastPage` and the property `TextExportPropertiesTest#txtIsTheJoinedPagesInUtf8` (default seed and seeds 1, 2, 3); `#nc1LoneHighSurrogateBeforeThePageSeparator` and `#txtIsTheJoinedPagesInUtf8ForWellFormedText` still pass. Mutation check: without the fix both un-ignored tests fail.
- **NC-2, confirmed: reading order interleaves two columns under a full-width row when a row gap in the columns is wider than the gap under that row.** Pinned by `CounterexamplesTest#nc2ColumnsUnderAFullWidthRowWithAWiderRowGap`. When run un-ignored it fails as `expected:<[0, 1, 3, 2, 4]> but was:<[0, 1, 2, 3, 4]>`. The boxes (x0, y0, x1, y1):
  - 0, header: (50, 50, 1100, 80)
  - 1, left row 1: (50, 95, 500, 125)
  - 2, right row 1: (620, 95, 1050, 125)
  - 3, left row 2: (50, 150, 500, 180)
  - 4, right row 2: (620, 150, 1050, 180)

  The gap under the header is 15 px, the row gap in the columns 25 px, the gutter 120 px. Expected order: header, the left column, then the right: 0, 1, 3, 2, 4. Observed: 0, 1, 2, 3, 4, which reads L1 R1 L2 R2. Cause: the XY-cut takes the widest horizontal gap of the whole region first. The 25 px gap runs across both columns and is wider than the 15 px gap under the header, so both columns are cut before the vertical gutter is considered. A real page can plausibly produce this: a title or full-width line set close above two columns whose rows are aligned and whose leading or paragraph gaps are wider than the space under the title. The twocol-300 fixture does not trigger it. The property version is `PaddleGeometryPropertiesTest#twoColumnsNeverInterleaveWhateverIsAboveThem` (ignored). `#twoColumnsUnderAClearGapNeverInterleave` passes.

## Open (reported, never fixed: not in the table)

OCR-1 to OCR-10, OCR-12, OCR-13 (T6 review), HR-3, FR-7 (multi-box rows), PD-4, PD-10 to PD-13, RD-6 (redesign), the PD-6 indentation part, the XY-cut across a fill-in gap (F2 note).

## Not researched

- Fixed findings outside this area or in scripts/build/docs: PD-1, PD-2, PD-3, PD-5 (ONNX Runtime build, notices, verify.sh), second-review RD-3 to RD-8 and FR-6 (verify.sh, build script), PR-2/PR-3 (licence reflow, `ui/about`).
- `git log` diffs of the A*/PA*/T* commits were read by subject only; fixes made inside feature commits without a review finding or a "fix" subject may be missing.
- `feature/compress`, `feature/imagestopdf`, `feature/addimages` ViewModels (e.g. ImagesToPdf `move`) have no property test.

## Totals

Rows in the fixed-bug table: 40.

- Covered by a property test (fully or in their testable part): 26. These are HR-1, HR-2, FR-1, FR-2, FR-3, FR-4, FR-5, FR-8a, FR-8b, PD-6, PD-7, F2-rows, F2-heading, PA3-para, PD-9, F1-marks, F1-ctc, RD-1, RD-2, RD-3, RD-4, RD-7/PR-1, PR-4, T10-2, T7 and Z2-4.
- Not property-testable: 13.
- UNCOVERED: 1 (HR-4, with the reason in its row).
- Mutation-checked: 10. These are HR-2, FR-2, PD-7, FR-5, RD-4, FR-1, FR-4, PD-6, F2-heading and RD-3.
- New counterexamples: 2 (NC-1 and NC-2), both confirmed by fixed example tests.
- Test run: 39 tests in 10 classes, 4 of them ignored (the 2 counterexample properties and their 2 pinned examples). The slowest class is `JobFlowPropertiesTest` at about 8 s.
