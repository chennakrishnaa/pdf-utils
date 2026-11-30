# Bug ledger: process isolation and core (B2)

Area: `engine/remote/**`, `engine/EngineStack.kt`, `engine/PdfEngine.kt`, `core/**` (not `core/textexport`).
Property tests: `app/src/test/java/app/venkat/offkit/properties/core/` (runner `PropSupport.kt`; seed
`OFFKIT_PROP_SEED`, default 16761054). Built at `e20bf18`.

Sources read: `git log` of the area (68 commits), REVIEW.md sections FQ, FH, FR, PI4R, RD, PR, T22R,
RDR, H5, Z2–Z5; security/platform-audit.md finding tables. See "Not researched" for what was skipped.

Status column: **P** = covered by a property test; **E** = not property-testable, reason given and the
example test named; **U** = property-testable but UNCOVERED (not reached in this task).

| ID | Defect (as fixed) | Fix commit | Property the fix establishes | Status / test |
|---|---|---|---|---|
| PI4R-1 | A 2–10 s scheduling gap in the foreground turned an engine crash into `EngineUnavailable`. | a221fd8 | For any sequence of gaps all under `FROZEN_DEATH_GAP_MS` with the app never cached, a death is always `EngineCrashed`. | **P** `DeathClassificationPropTest#aForegroundAppWithGapsUnderTheFrozenDeathGapAlwaysSeesEngineCrashed`, `#deathIsClassifiedByTheDocumentedRuleForAnyGapInterleaving`. Mutation-checked. |
| T22R-1 | A short freeze that began while the app was cached, ending in the foreground, was shown as `EngineCrashed`. | f55ccfa | For any interleaving of cached/foreground changes and gaps, the classification equals the documented rule (gap > 2 s that began while cached as sampled, or gap ≥ 10 s, then a death within 5 s ⇒ `EngineUnavailable`). | **P** `DeathClassificationPropTest#deathIsClassifiedByTheDocumentedRuleForAnyGapInterleaving` (model-based oracle). Mutation-checked. |
| FR-3 | Every engine death was blamed on the file (`EngineCrashed`), including system kills of a cached engine. | 675ca04 | Cached at death, or a long freeze ending < 5 s before the death ⇒ `EngineUnavailable`. | **P** `DeathClassificationPropTest#aCachedAppAtDeathOrARecentLongFreezeAlwaysSeesEngineUnavailable` |
| FR-1 | Time spent frozen in the background counted toward the stall/total limits, killing jobs as "too slow". | 675ca04 | Frozen time (gaps > 2 s) is discounted from every deadline up to `maxFrozenMs` per call; never beyond. | **U** (property-testable with the same virtual clock). Examples: `RemoteEngineTest#tenMinuteFreezeBetweenIterationsIsNotCountedTowardTheLimits`, `#repeatedFreezesCannotPostponeTheLimitsBeyondTheDiscountBudget`. |
| FR-9 | A call waiting for the request lock could not be cancelled. | 675ca04 | For any cancel time, a waiting call returns `Cancelled` within one poll. | **U**. Example: `RemoteEngineTest` (lock tests). |
| FR-2 | The engine kept running after the UI process died. | a1726e7 | — | **E**: needs real binder death of the client process; Robolectric binders never die. Example: `EngineServerTest` (client-death tests) and the on-device unbind test. |
| FR-4 | The death recipient was never unlinked; each bind leaked a `Session`. | bd0551e | — | **E**: `BoundServiceConnector` needs a real bound service (`linkToDeath`); no JVM seam. Covered only on device. |
| PI2-B | A request that never reached a dead engine was not resent. | 0785c91 | For any death before delivery, the request is resent once and gives the same result. | **U**. Example: `RemoteEngineTest#deathMidCallReturnsEngineCrashedPromptlyDeletesOutAndNextCallWorks` and resend tests. |
| PI1-est | A rejected estimate request replied with a plain result error that the client could not decode as an estimate. | 80120f9 | Any malformed request yields the declared refusal (`IllegalArgumentException`), never another exception; decoders of every reply kind are total. | **P** (decode side) `WirePropTest#corruptedRequestsAreRefusedOnlyWithIllegalArgumentException`, `#corruptedRepliesNeverThrowAndDecodedRepliesStayInsideTheirLimits`, round trips `#everyRequestRoundTrips`, `#everyReplyRoundTrips`. Server reply-kind choice itself: example `EngineServerTest`. |
| PI1-paths | (Design invariant of the isolation fix, PI1 2afd50e; FR-7 TOCTOU left open.) Paths outside `cacheDir/jobs` must be refused. | 2afd50e | For any path built from `..`, `.`, symlinks into and out of the root: accepted ⇒ the kernel would open it inside the root; any openable path inside is accepted. | **P** `NamesAndPathsPropTest#checkPathsAcceptsExactlyThePathsThatResolveInsideTheJobsRoot`. Mutation-checked. |
| Z3-2 | `checkReaderPair` accepted `out == pdf`, a folder or a link (the op deletes `out` first: source lost). | b31a17f | For any pair of names in reader folders, accepted ⇔ same `reader-*` folder directly in the root, distinct files, `out` absent or a plain file. | **P** `NamesAndPathsPropTest#readerPairsAreAcceptedOnlyForTwoDistinctPlainFilesInOneReaderFolder`. Mutation-checked. |
| Z3-1 | The decrypted print copy could grow without bound. | bde5ed5 | — | **E**: the watch samples a file growing in real time from another thread; a virtual clock cannot drive the file size. Examples: `RemoteEngineTest#decryptOutputWatchKillsTheEngineSoonAfterTheCapAndLeavesNoFile`, `#decryptOutputWatchLetsAnOrdinaryCopyThroughAndChecksTheReply`. |
| Z4-4 | Free space was measured once; a filling disk was not noticed. | 72a2cf4 | — | **E** (same reason). Examples: `RemoteEngineTest#decryptOutputWatchKillsTheEngineWhenFreeSpaceDropsUnderTheReserveMidWrite`, `#decryptOutputWatchSkipsTheSpaceCheckWhenFreeSpaceIsUnknownButKeepsTheReserveOtherwise`. |
| RD-1 | Sharing marked a result as kept, so leaving lost an unsaved result without asking. | 38ef96b | For any event sequence, `Done.savedUri` is set only to a destination that received the full output; every other `Done` reports unsaved work. | **P** `JobStatePropTest#anyEventSequenceKeepsTheJobStateMachineLegal`. Mutation-checked. |
| H1 (FH) | Save could be interrupted by reset/cancel/new job; failed save left a partial destination. | pre-rename history (before 585ec4b; not pinned) | Nothing runs, resets or is cancelled while saving; any sequence ends with no job files once the tool is left. | **P** (state part) `JobStatePropTest#anyEventSequenceKeepsTheJobStateMachineLegal`. Destination deletion: example `PdfJobsTest` failure-mid-write tests. |
| RD-2 | The share file name was capped in code points; CJK names exceeded the 255-byte file-name limit. | d19aec0 | For any name: ≤ 200 UTF-8 bytes, valid UTF-16 (code-point boundary), ends in `.pdf`, one path segment that stays in its folder and can be created. | **P** `NamesAndPathsPropTest#shareFileNamesAreOneBoundedSegmentInsideTheirFolder`. Mutation-checked. |
| RD-3 | Every Share tap made a new full copy. | d258707 | Repeated shares of one result reuse one copy while it exists. | **U**. Example: `JobViewModelTest` share tests. |
| PR-4 | A stale shared copy's folder stayed when a copy was recreated. | f02083f | — | **U**. Example: `PdfJobsTest` prepareShare tests. |
| RD-4 | A destination arriving while saving was ignored and left as an empty document. | c2fb457 | — | **E**: deletion goes through `DocumentsContract.deleteDocument`, which Robolectric's content resolver does not record for arbitrary Uris. Example: `JobViewModelTest` (extra destination while saving). |
| PR-1 | `savedName` fell back to the Uri's last segment when the provider reported no name. | e06dc69 | For any provider answer without `DISPLAY_NAME`, `savedName` is null. | **U**. Example: `JobViewModelTest` saved-name tests. |
| SB-2 | Provider display names were untrusted yet stored and shown unfiltered (separators, controls). | 57d4f91 | For any string: result non-blank, no `/ \ :`, ≤ 120 code points, no double or leading space. Stored names are re-sanitised on load. | **P** `NamesAndPathsPropTest#sanitisedDisplayNamesAreSafeForAnyInput`, `RecentsPropTest#storedDataNeverDecodesToTooManyDuplicateOrUnsafeEntries`. Mutation-checked. |
| SR-6 | Only a fixed list of invisible characters was removed. | 03ca0f9 | For any string: no Cc/Cf/Cs/Co/Cn code point survives; at most 3 consecutive combining marks. | **P** `NamesAndPathsPropTest#sanitisedDisplayNamesAreSafeForAnyInput` |
| SB-14 | Non-`content:` picker Uris reached `file:` branches. | 57d4f91 | Only `content:` Uris pass the gate. | **U** (trivially property-testable). Example: `PickerSchemeGateTest`. |
| FH-recents | Saving the same Uri twice must move it to the top without duplicating; list bounded at 20 (checked correct in FH; L14/L16 left open). | (behaviour kept since RecentFiles was added) | Any sequence of add/remove/clear/reload equals a list model: newest first, unique Uris, ≤ 20, names sanitised, survives a reload. Share intent is a read-only SEND chooser. | **P** `RecentsPropTest#anySequenceOfOperationsMatchesTheListModel`, `#anyRecentIsSharedReadOnlyAndNeverAsAView` |
| H5-4 | Reopening from Recents replayed the original VIEW. | 0d6b914 / 091ac85 (J2) | — | **E** for this area: the fix lives in `MainActivity.documentUri` (UI, not core). Example: `OpenWithIntentTest#aViewRelaunchedFromRecentsIsNotOpenedAgain`. The store side (never builds a VIEW) is in `RecentsPropTest#anyRecentIsSharedReadOnlyAndNeverAsAView`. |
| H5-3 | An untyped VIEW queried the provider's type on the main thread. | 091ac85 | — | **E**: a single threading fact, not a class of inputs. Example: `PdfReaderTest#everyEngineCallRunsOnTheEngineThread` and the type-check tests. |
| H5-9 | A reader folder could be deleted while the engine was using it (racy flake). | 0d6b914 | — | **E**: a real-thread race; no virtual-time seam. Example: `PdfReaderTest#closingDuringARenderAndATextCallNeverRacesTheFolderDeletion`. |
| RDR-1 | Extreme page sizes from the engine crashed the UI. | 804cf74 | For any float pair, `sanePageDims` is null ⇔ a side is not finite or ≤ 0; otherwise both sides are in [1, 2.88 M] pt. Decoded page info is always finite and > 0. | **P** `NamesAndPathsPropTest#sanePageDimsIsNullExactlyForUnusableSidesAndOtherwiseBounded`, `WirePropTest#corruptedRepliesNeverThrowAndDecodedRepliesStayInsideTheirLimits` |
| RDR-6 | No size check before copying a picked PDF. | efc0f16 | For any stream length and limit, the copy fails with `InputTooLargeException` iff length > limit, and leaves no file. | **U**. Example: `PdfReaderTest#fileOverTheInputLimitIsOutOfMemoryAndLeavesNothing`. |
| SA-9 | No input-size or image-count limits on jobs. | 2d7531f | — | **U**. Examples: `PdfJobsTest` limit tests. |
| SA-11 | Deep object graphs overflowed the engine thread's stack. | 37965f6 (`EngineStack`) | — | **E**: native stack depth; JVM tests cannot measure it. Example: engine op tests on the large-stack thread. |
| PI3 | Memory watchdog limit and statm parsing (fixed with the watchdog). | 3a5d9da | For any RAM size the limit is in (0, ceiling] and ≤ 40 %; statm parsing never throws. | **P** `NamesAndPathsPropTest#memoryLimitAndStatmParsingAreTotalAndBounded` |
| Z5-2 | Back during "Save a copy" cancelled the write silently. | 4756c24 | — | **U** (reader path, not reached). |
| Z5-3 | A job started over a live reader wiped that reader's share copy. | 6a9ef52 | — | **U**. |
| Z5-6 | Restored readers lost the encrypted flag. | 6b6fdc9 | — | **U**. |
| W7-1 | `describe` gave no name when the name-and-size query returned no row. | cd31687 | — | **U**. Example: `UriIoTest`. |
| Z2-4 | Open on a result did not drop a share still being prepared. | 7cd279b | — | **U** (could be added as a JobStatePropTest op). |
| M3 (FH) | Process death with the save dialog open left an empty destination. | pre-rename history | — | **U**. Example: `JobViewModelTest#saveWithoutPendingOutputDeletesDestinationAndExplains`. |

## Totals

- Rows: 38 (36 fixed bugs plus 2 design invariants, PI1-paths and FH-recents).
- Covered by a property test (**P**): 14 rows (PI4R-1, T22R-1, FR-3, PI1-est, PI1-paths, Z3-2, RD-1, H1, RD-2, SB-2, SR-6, FH-recents, RDR-1, PI3), 12 of them fixed bugs.
- Not property-testable (**E**): 9 (FR-2, FR-4, Z3-1, Z4-4, RD-4, H5-4, H5-3, H5-9, SA-11).
- Uncovered (**U**): 15 (FR-1, FR-9, PI2-B, RD-3, PR-4, PR-1, SB-14, RDR-6, SA-9, Z5-2, Z5-3, Z5-6, W7-1, Z2-4, M3).
- Mutation-checked: 7. Each fix was broken in main code, the property test failed, and `git checkout -- app/src/main` restored it. First lines of the failures:
  - PI4R-1 (`gap >= frozenDeathGapNs` changed to `gap > gapNs`): `property 'foreground crash is EngineCrashed' failed ... minimal input: Scenario(startCached=false, steps=[Step(setCached=null, gapMs=7743)])`
  - T22R-1 (cached-before-gap thaw removed): `property 'death classification == model' failed ... Scenario(startCached=false, steps=[Step(setCached=true, gapMs=3973), ...`
  - RD-1 (share sets `savedUri`): `property 'job state machine' failed ... minimal input: [RUN, SETTLE, SHARE] ... savedUri content://app.venkat.offkit.share/shared/... was never a save destination`
  - Z3-2 (`outRefusal` call removed): `property 'checkReaderPair' failed ... minimal input: (../reader-a/doc.pdf, sub)`
  - RD-2 (cut counted in code points): `property 'shareFileName' failed ... minimal input: 1F600 00E9 4E2D ...` (too many UTF-8 bytes)
  - SB-2 (separators kept): `property 'sanitizeDisplayName safety' failed ... minimal input: 005C ... separator in '\'`
  - PI1-paths (canonical check replaced by absolute path): `property 'checkPaths ...' failed ... minimal input: .../cache/jobs/.`
- New counterexamples: 0.

## New counterexamples

None found on `e20bf18`.

## Not researched

- HANDOFF.md: not read.
- REVIEW.md: K1–K7 review tables (`Reader: menu, go to page, passwords ...` and the K7 follow-up), the OCR review (`Review (OCR: Extract text)`), T1/U1/V1/W1–W5 "Fixes" and Z1. Core and reader-copy findings in those sections are not in the ledger.
- REVIEW.md FQ/FH Low items L11–L19, N3, and the FR Info items FR-5..FR-8 and PI4R-2..4. These were recorded as open, not fixed, so they are not ledger rows.
- security/engine-audit.md: SA-*/SR*-* findings belong to engine parsing (other worker). Only SA-9 and SA-11 touch this area; they are listed above.
- security/platform-audit.md RA-1/RA-2 (docs or accepted risk).
- The full diff of every area commit was not read: rows come from commit messages and review tables.
