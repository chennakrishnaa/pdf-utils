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
| HR-4 | Anchors of a page were added before the `MAX_TOTAL_CHARS` cap check, so text the user never sees could confirm corrections | e20bf18 | Anchors come only from text that was kept | **UNCOVERED** by a property (needs an OcrViewModel run per case; not done). Example tests not identified in this round |
| FR-2 | A correction could put a capital letter inside a lower-case word (`vlasker` -> `vlOsker`) | 42100e0 (E1) | For any correction, the replaced letter keeps the upper/lower case of the letter it replaces | `CorrectorPropertiesTest#correctionsEqual...` (**mutation-checked**) |
| FR-3 | A correct reading changed on weak evidence; a hyphen tail (`ment`) became an anchor | 42100e0 (E1), rule replaced by the CTC gap in 6f02648 (F1) | (a) Every correction has CTC gap <= `MAX_CTC_GAP`; (b) the first word of a line after a line ending in `-`, U+2010 or U+00AD is never an anchor; anchors are exactly the clear, kept, letters-only words | (a) `CorrectorPropertiesTest#correctionsEqual...`; (b) `FilterPropertiesTest#anchorsComeOnlyFromClearKeptWordsAndNeverFromAHyphenTail` |
| FR-1 | An OCR reply with candidates could exceed the Binder limit and be lost | 42100e0 (E1) | Any OCR reply parcel is <= `MAX_REPLY_BYTES`; texts and lengths always arrive | **UNCOVERED** by a property (needs `EngineWire.encodeOcr` + Robolectric Parcel per case; not done). Example: `OcrReplyBudgetTest` |
| FR-8a | "Dotted underline" note shown when the only doubtful marks are past the preview cut | 42100e0 (E1) | `OcrText.hasMarks` iff some DOUBTFUL mark ends within `capText(page, PREVIEW_PAGE_CHARS)` | `FilterPropertiesTest#theDottedUnderlineNoteNeedsADoubtfulMarkInsideThePreview` |
| FR-8b | An unsure comma made `quindle,` doubtful | 42100e0 (E1) | For any decoded line, a word's confidence is the minimum over its letters and digits (all characters only if it has none) | `FilterPropertiesTest#wordConfidenceCountsLettersAndDigitsOnly` |
| FR-8c | HANDOFF-NEXT quoted the note wrongly | 42100e0 | Not property-testable: documentation wording | none needed |
| FR-8d | Corrector ran on the main thread | 42100e0 | Not property-testable: thread placement (`withContext(Dispatchers.Default)`), not an input/output relation | example not identified |
| FR-4 | A load/crash failure after pages were read dropped those pages and switched the saved engine to Standard | 881ab4f (E2) | For any sequence of page outcomes, a "cannot run" failure after one Enhanced page succeeded ends as Done with the pages read and keeps the choice | **UNCOVERED** by a property (OcrViewModel model test not written). Examples: `ocr/OcrViewModelTest#enhancedFailureAfterAReadPageKeepsThePagesAndTheChoice`, `#aTextLayerPageDoesNotCountAsAnEnhancedPageRead` |
| FR-5 | Fallback classification matched LinkageError / UnsupportedOperationException / class names, also from the MuPDF render | 881ab4f (E2) | `enhancedCannotRun(e)` iff `EngineCrashed`, `NotImplemented`, or `Io` whose own cause is an `OcrEngineLoadException`, for any error/cause | `FilterPropertiesTest#onlyALoadFailureOrAnEngineDeathOffersTheOtherEngine` (**mutation-checked**). Wire path: example `ocr/OcrFallbackTest` |
| PD-7 | XY-cut stopped at depth 40, merging columns below it line by line | 7365839 | For 0..80 full-width rows above two columns (separated by a clear gap), reading order is header top-down, whole left column, whole right column; for any boxes the order is a deterministic permutation | `PaddleGeometryPropertiesTest#twoColumnsUnderAClearGapNeverInterleave` (**mutation-checked**), `#orderIsADeterministicPermutation` |
| PD-6 | Heading merged into its first paragraph (gap compared with the taller row) | 7365839 | A row much taller than its neighbour and the median starts a paragraph | **UNCOVERED** by a property. Example: `engine/ocr/paddle/PaddleUnitTest` heading tests |
| F2-rows | A handwritten word written above the baseline got its own row, read before its line's lead-in | 71b9ff8 | For any fill-in line where the raised word overlaps the lead-in by more than half the smaller height (height ratio <= 2), the two are one row, lead-in first | `PaddleGeometryPropertiesTest#aRaisedHandwrittenWordStaysInItsLineAfterTheLeadIn` |
| F2-heading / FR-7 (part) | One tall box (superscript, handwriting) in a line broke a sentence as a "heading" | 71b9ff8 | Lone-box rows need 1.5x and must not be narrow and off-centre | **UNCOVERED** by a property. Example: `PaddleUnitTest` lone-box tests |
| PA3-para | Every XY-cut block was a paragraph; breaks at every loose row | 4cfee4b | Evenly spaced rows of one column give no paragraph break | **UNCOVERED** by a property. Example: `PaddleUnitTest` |
| PD-9 | Line-level score dropped whole correct lines; words had no own confidence | 7f13d58 (A1) | Each word carries its own confidence (see FR-8b); the full view keeps every word | Partly: `FilterPropertiesTest#wordConfidenceCountsLettersAndDigitsOnly`, `#doubtfulWordsAreMarkedInKeptAndDroppedLines`. The line rule itself is unchanged by design |
| F1-marks | Words of dropped lines were not marked, so the corrector never saw the handwritten word | 6f02648 | Full view: every doubtful non-blank word of every line is marked, in order, over exactly its text; filtered view: those of kept lines; marked text == plain text | `FilterPropertiesTest#doubtfulWordsAreMarkedInKeptAndDroppedLines` |
| F1-ctc | Corrector never fired: the right letter was only a 3rd alternative at one step | 6f02648 | CTC forward score == ln(sum over all alignments); scores over all texts sum to 1; monotone in every emission; evidence gives the top-5 classes within 0.0181 nats and the floor otherwise; greedy decode == naive oracle | `CtcPropertiesTest#forwardScoreEqualsTheSumOverAllAlignments`, `#forwardScoreIsALogProbabilityOverAllTexts`, `#forwardScoreIsMonotoneInEveryEmission`, `#evidenceGivesTheTopClassesWithinTheQuantisationErrorAndTheFloorOtherwise`, `#greedyDecodingEqualsANaiveOracle` |
| OCR-11 | hOCR built and discarded on every page (undocumented) | 112c5fb | Not property-testable: KDoc only | none |
| PD-8 | Engine choice lost on process death | ac921fa / E2 (`ocr_engine` in SavedStateHandle) | Not property-testable here: process restore, one state value | example: `OcrViewModelTest` saved-state tests (not identified by name) |
| RD-1 | `Done.shared` set when the chooser launched, so a dismissed share sheet dropped the result without asking | 38ef96b (T21) | For every job state, leaving asks iff Running, saving, or never saved; a share never protects | `JobFlowPropertiesTest#onlyACompletedSaveProtectsAResultAndUnknownSizesNeverShowNoGain`, and the end check of `#anyTapSequenceSavesEachStartedDestinationOnceAndNeverGuessesAName`. Example: `ui/JobFlowTest#shareTapOnUnsavedResultStillAsksBeforeLeaving` |
| RD-2 | Share name capped in code points, not bytes: ENAMETOOLONG for long CJK/emoji names | RD follow-up (hash not researched) | For any name, the PDF share name and the text-export share name are <= 200 UTF-8 bytes, one path segment, keep the extension, split no surrogate | `TextExportPropertiesTest#shareNamesFitTheFileNameLimitAndKeepTheirExtension` |
| RD-3 | Every Share tap made a new full copy | RD follow-up (hash not researched) | Repeated shares of one output reuse one copy | **UNCOVERED** by a property. Examples: `core/JobViewModelTest#repeatedShareReusesOneCopyAndRecreatesItIfDeleted`, `core/PdfJobsTest#prepareShareReusesOneCopyPerOutputWhileItExists` |
| RD-4 | A second save dialog's destination was ignored and left as an empty document; Save could open two dialogs | f5c4a85 (UI) + RD follow-up (ViewModel) | For any sequence of save(new)/save(null)/save(same)/share/settle events, a save starts only when not saving; each started destination gets the output exactly once and every other destination nothing | `JobFlowPropertiesTest#anyTapSequenceSavesEachStartedDestinationOnceAndNeverGuessesAName` (**mutation-checked**, ViewModel guard). UI dialog guard (`saverOpen` in `OffkitJobFlow`): example `compress/CompressScreenTest#doubleTapOnSaveOpensOneDialogUntilItReturns` |
| RD-7 / PR-1 | Saved row guessed a name (`suggestedName`, then the Uri's last segment) when the provider reported none | 9163812, PR-1 in T16 | After any event sequence, `savedName` is the provider's DISPLAY_NAME of the last started destination, or null | `JobFlowPropertiesTest#anyTapSequence...` (not separately mutation-checked). Examples: `ui/JobFlowTest#savedWithoutNameDoesNotGuessIt`, `core/JobViewModelTest#savedNameIsNullWhenProviderReportsNoName` |
| PR-4 | A stale shared copy's folder stayed until the next wipe | T16 (hash not researched) | Recreating a copy deletes the old folder | **UNCOVERED**; example not identified |
| T10-2 | `originalBytes <= 0` was not treated as unknown; save errors not shown on every screen | 10e5e87 | For any Done, NoGain only when `noGainAsError` and `originalBytes > 0` and `bytes >= originalBytes`; `savingPercent` in 0..100, 0 iff not smaller, never overstated | `JobFlowPropertiesTest#onlyACompletedSaveProtects...`, `#savingPercentIsBoundedAndHonest`. Error snackbar on every screen: UI, example `ui/JobFlowTest` |
| T7 | Merge: the moved file lost its selection; order on screen not checked | 49635de | For any moveUp/moveDown/remove sequence (any index, out of range too) the list equals a list model and keys stay unique | `JobFlowPropertiesTest#anyMoveAndRemoveSequenceKeepsTheMergeListAPermutationOfTheModel` (ViewModel list). Selection-by-key is Compose state: example `merge/MergeScreenTest` |
| RD-5 | "Files you save or share show up here" did not match behaviour | 5c79fd2 | Not property-testable: wording | `ui/HomeRecentsTest#emptyStoreShowsHint` |
| RD-8 / T15 | Share test flake (FileProvider static cache across Robolectric tests); save-failure and no-app wording | bd6765a | Not property-testable: test-harness fix and wording | `core/CoreTestSupport.clearFileProviderCache` used in set-up |
| T13b-3 | Image hints hidden with no images | 7823fbb | Not property-testable: layout | Images to PDF / Add images screen tests |
| T13b-4 | Disabled primary buttons showed an icon | 6bc3832 | Not property-testable: icon rendering | none (PR-7 notes no test) |
| Z2-4 | Open on a saved result left a share being prepared, which popped up on return | 7cd279b | Open cancels any share in preparation | **UNCOVERED** by a property (Compose flow). Example not identified |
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

`git diff e20bf18 -- app/src/main` is empty after the checks.

## New counterexamples (found on current code; not fixed; tests marked @Ignore)

- **NC-1** (`TextExportPropertiesTest#txtIsTheJoinedPagesInUtf8`): `writeTxt` does not equal the UTF-8 of `TextExport.joinPages` for every string with unpaired surrogates, although its KDoc says an unpaired surrogate is written as `?`. Observed input (one page, UTF-16 units): `3d96 0000 12e9 da23 dd4b ce34 da21 dc15 007f feff 1cd1 d838 ddc0 d83d` (ends in a lone high surrogate). Cause not confirmed; probably the streaming encoder handles a trailing lone high surrogate differently from `String.toByteArray`. Not reachable from OCR text (`OcrLimits.clean` drops lone surrogates); the passing variant `#txtIsTheJoinedPagesInUtf8ForWellFormedText` covers text without them.
- **NC-2** (`PaddleGeometryPropertiesTest#twoColumnsNeverInterleaveWhateverIsAboveThem`): full-width rows above two columns read the columns interleaved in chunks when a row gap inside the columns is wider than the gap under the last full-width row: the XY-cut takes the widest horizontal gap of the whole region first, which cuts both columns. Observed: 4 header rows (gaps 13-15 px, last one 12 px to the columns), columns of 30 and 36 rows with gaps 9-21 px; order `0,1,2,3,4,34,5,6,7,8,35,...`. Minimal shape (by reasoning, not run): one full-width row at y 50-80, two columns with rows at y 95-125 and 150-180: the 25 px gap is cut before the 15 px one, so the order is header, L1, R1, L2, R2. The passing variant `#twoColumnsUnderAClearGapNeverInterleave` keeps a wider gap under the header.

## Open (reported, never fixed: not in the table)

OCR-1 to OCR-10, OCR-12, OCR-13 (T6 review), HR-3, FR-7 (multi-box rows), PD-4, PD-10 to PD-13, RD-6 (redesign), the PD-6 indentation part, the XY-cut across a fill-in gap (F2 note).

## Not researched

- Fixed findings outside this area or in scripts/build/docs: PD-1, PD-2, PD-3, PD-5 (ONNX Runtime build, notices, verify.sh), second-review RD-3 to RD-8 and FR-6 (verify.sh, build script), PR-2/PR-3 (licence reflow, `ui/about`).
- Exact fixing hashes of RD-2, RD-3, the ViewModel half of RD-4, PR-4 (T16/RD follow-up): not looked up.
- `git log` diffs of the A*/PA*/T* commits were read by subject only; fixes made inside feature commits without a review finding or a "fix" subject may be missing.
- `feature/compress`, `feature/imagestopdf`, `feature/addimages` ViewModels (e.g. ImagesToPdf `move`) have no property test.

## Totals

Rows in the fixed-bug table: 40. Covered by a property test (fully or in their testable part): 18 (HR-1, HR-2, FR-2, FR-3, FR-5, FR-8a, FR-8b, PD-7, F2-rows, PD-9, F1-marks, F1-ctc, RD-1, RD-2, RD-4, RD-7/PR-1, T10-2, T7). Not property-testable: 13. UNCOVERED by a property: 9 (HR-4, FR-1, FR-4, PD-6, F2-heading, PA3-para, RD-3, PR-4, Z2-4). Mutation-checked: 5 (HR-2, FR-2, PD-7, FR-5, RD-4). New counterexamples: 2 (NC-1, NC-2).
