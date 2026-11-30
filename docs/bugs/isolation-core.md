# Bug ledger: process isolation and core (B2)

Area: `engine/remote/**`, `engine/EngineStack.kt`, `engine/PdfEngine.kt`, `core/**` (not `core/textexport`).
Property tests: `app/src/test/java/app/venkat/offkit/properties/core/` (runner `PropSupport.kt`; seed
`OFFKIT_PROP_SEED`, default 16761054). Built at `e20bf18`.

Sources read: `git log` of the area (68 commits), REVIEW.md sections FQ, FH, FR, PI4R, RD, PR, T22R,
RDR, H5, Z2–Z5; security/platform-audit.md finding tables; HANDOFF.md (skimmed for fixed bugs; it
added no new row: its "share-sheet fix" and "engine watchdog fix" are RD-1/RD-3 and PI4R-1/T22R-1
below). See "Not researched" for what was skipped.

Status column: **P** = covered by a property test; **E** = not property-testable, reason given and the
example test named; **O** = belongs to another worker's area, reason and example test given.

| ID | Defect (as fixed) | Fix commit | Property the fix establishes | Status / test |
|---|---|---|---|---|
| PI4R-1 | A 2–10 s scheduling gap in the foreground turned an engine crash into `EngineUnavailable`. | a221fd8 | For any sequence of gaps all under `FROZEN_DEATH_GAP_MS` with the app never cached, a death is always `EngineCrashed`. | **P** `DeathClassificationPropTest#aForegroundAppWithGapsUnderTheFrozenDeathGapAlwaysSeesEngineCrashed`, `#deathIsClassifiedByTheDocumentedRuleForAnyGapInterleaving`. Mutation-checked. |
| T22R-1 | A short freeze that began while the app was cached, ending in the foreground, was shown as `EngineCrashed`. | f55ccfa | For any interleaving of cached/foreground changes and gaps, the classification equals the documented rule (gap > 2 s that began while cached as sampled, or gap ≥ 10 s, then a death within 5 s ⇒ `EngineUnavailable`). | **P** `DeathClassificationPropTest#deathIsClassifiedByTheDocumentedRuleForAnyGapInterleaving` (model-based oracle). Mutation-checked. |
| FR-3 | Every engine death was blamed on the file (`EngineCrashed`), including system kills of a cached engine. | 675ca04 | Cached at death, or a long freeze ending < 5 s before the death ⇒ `EngineUnavailable`. | **P** `DeathClassificationPropTest#aCachedAppAtDeathOrARecentLongFreezeAlwaysSeesEngineUnavailable` |
| FR-1 | Time spent frozen in the background counted toward the stall/total limits, killing jobs as "too slow". | 675ca04 | For any sequence of gaps, a gap over 2 s counts as one poll (100 ms) until the frozen-time budget is spent and in full after; the job times out exactly when the counted time reaches the stall or total limit. | **P** `RemoteEnginePropTest#frozenTimeIsDiscountedFromTheLimitsExactlyWithinTheBudget` (model over a virtual clock). Mutation-checked. |
| FR-9 | A call waiting for the request lock could not be cancelled. | 675ca04 | For any cancel time while another call holds the engine, the waiting call returns `Cancelled` within a few polls; the holder is unaffected until its own cancel. | **P** `RemoteEnginePropTest#aCallWaitingForTheLockReturnsCancelledSoonAfterItsJobIsCancelled` (25 real-time cases). Mutation-checked. |
| FR-2 | The engine kept running after the UI process died. | a1726e7 | — | **E**: needs real binder death of the client process; Robolectric binders never die. Example: `EngineServerTest` (client-death tests) and the on-device unbind test. |
| FR-4 | The death recipient was never unlinked; each bind leaked a `Session`. | bd0551e | — | **E**: `BoundServiceConnector` needs a real bound service (`linkToDeath`); no JVM seam. Covered only on device. |
| PI2-B | A request that never reached a dead engine was not resent. | 0785c91 | For any request and 0, 1 or 2 dead bindings before a healthy one: with < 2 it gives the healthy result and runs exactly once; with 2 it is `EngineUnavailable`, never runs and leaves no output. | **P** `RemoteEnginePropTest#aRequestThatNeverReachedTheEngineIsResentOnceAndNeverRunsTwice`. Mutation-checked. |
| PI1-est | A rejected estimate request replied with a plain result error that the client could not decode as an estimate. | 80120f9 | Any malformed request yields the declared refusal (`IllegalArgumentException`), never another exception; decoders of every reply kind are total. | **P** (decode side) `WirePropTest#corruptedRequestsAreRefusedOnlyWithIllegalArgumentException`, `#corruptedRepliesNeverThrowAndDecodedRepliesStayInsideTheirLimits`, round trips `#everyRequestRoundTrips`, `#everyReplyRoundTrips`. Server reply-kind choice itself: example `EngineServerTest`. |
| PI1-paths | (Design invariant of the isolation fix, PI1 2afd50e; FR-7 TOCTOU left open.) Paths outside `cacheDir/jobs` must be refused. | 2afd50e | For any path built from `..`, `.`, symlinks into and out of the root: accepted ⇒ the kernel would open it inside the root; any openable path inside is accepted. | **P** `NamesAndPathsPropTest#checkPathsAcceptsExactlyThePathsThatResolveInsideTheJobsRoot`. Mutation-checked. |
| Z3-2 | `checkReaderPair` accepted `out == pdf`, a folder or a link (the op deletes `out` first: source lost). | b31a17f | For any pair of names in reader folders, accepted ⇔ same `reader-*` folder directly in the root, distinct files, `out` absent or a plain file. | **P** `NamesAndPathsPropTest#readerPairsAreAcceptedOnlyForTwoDistinctPlainFilesInOneReaderFolder`. Mutation-checked. |
| Z3-1 | The decrypted print copy could grow without bound. | bde5ed5 | — | **E**: the watch samples a file growing in real time from another thread; a virtual clock cannot drive the file size. Examples: `RemoteEngineTest#decryptOutputWatchKillsTheEngineSoonAfterTheCapAndLeavesNoFile`, `#decryptOutputWatchLetsAnOrdinaryCopyThroughAndChecksTheReply`. |
| Z4-4 | Free space was measured once; a filling disk was not noticed. | 72a2cf4 | — | **E** (same reason). Examples: `RemoteEngineTest#decryptOutputWatchKillsTheEngineWhenFreeSpaceDropsUnderTheReserveMidWrite`, `#decryptOutputWatchSkipsTheSpaceCheckWhenFreeSpaceIsUnknownButKeepsTheReserveOtherwise`. |
| RD-1 | Sharing marked a result as kept, so leaving lost an unsaved result without asking. | 38ef96b | For any event sequence, `Done.savedUri` is set only to a destination that received the full output; every other `Done` reports unsaved work. | **P** `JobStatePropTest#anyEventSequenceKeepsTheJobStateMachineLegal`. Mutation-checked. |
| H1 (FH) | Save could be interrupted by reset/cancel/new job; failed save left a partial destination. | pre-rename history (before 585ec4b; not pinned) | Nothing runs, resets or is cancelled while saving; any sequence ends with no job files once the tool is left. | **P** (state part) `JobStatePropTest#anyEventSequenceKeepsTheJobStateMachineLegal`. Destination deletion: example `PdfJobsTest` failure-mid-write tests. |
| M3 (FH) | Process death with the save dialog open left an empty destination and no explanation. | pre-rename history | For any state without a result (Idle, Running, Failed), a save changes no state and reports "result no longer available". The empty destination's deletion is **E** (see RD-4). | **P** `JobStatePropTest#anyEventSequenceKeepsTheJobStateMachineLegal` (SAVE in any non-Done state). Deletion: example `JobViewModelTest#saveWithoutPendingOutputDeletesDestinationAndExplains`. |
| RD-2 | The share file name was capped in code points; CJK names exceeded the 255-byte file-name limit. | d19aec0 | For any name: ≤ 200 UTF-8 bytes, valid UTF-16 (code-point boundary), ends in `.pdf`, one path segment that stays in its folder and can be created. | **P** `NamesAndPathsPropTest#shareFileNamesAreOneBoundedSegmentInsideTheirFolder`. Mutation-checked. |
| RD-3 | Every Share tap made a new full copy. | d258707 | For any event sequence, every share request of one result names the same copy. | **P** `JobStatePropTest#anyEventSequenceKeepsTheJobStateMachineLegal`. Mutation-checked. |
| PR-4 | A stale shared copy's folder stayed when a copy was recreated. | f02083f | At rest, `shared/` holds at most one copy per result that a share was attempted for since the last wipe. | **P** `JobStatePropTest#anyEventSequenceKeepsTheJobStateMachineLegal` (SETTLE and final checks). Not separately mutation-checked; the RD-3 mutation trips the same check. |
| RD-4 | A destination arriving while saving was ignored and left as an empty document. | c2fb457 | — | **E**: deletion goes through `DocumentsContract.deleteDocument`, which Robolectric's content resolver does not record for arbitrary Uris. Example: `JobViewModelTest` (extra destination while saving). |
| Z2-4 | Open on a result did not drop a share still being prepared, so the chooser popped up unasked later. | 7cd279b | For any event sequence, once a share is handled (`onShareHandled`, which Open calls) no share request appears until the next Share. | **P** `JobStatePropTest#anyEventSequenceKeepsTheJobStateMachineLegal` (SHARE_THEN_HANDLED). Mutation-checked. |
| Z5-3 | A job started over a live reader wiped that reader's share copy. | 6a9ef52 | For any event sequence, `shared/` is wiped only by a job that has no reader-copy input. | **P** `JobStatePropTest#anyEventSequenceKeepsTheJobStateMachineLegal` (RUN_READER plus a reader share copy). Mutation-checked. The UI half (Compress disabled while a share is prepared) is reader UI: `ReaderTopBarTest`. |
| PR-1 | `savedName` fell back to the Uri's last segment when the provider reported no name. | e06dc69 | For any provider answers, `nameReported` is true exactly when a query gave a non-blank sanitised name; otherwise the shown name comes from the Uri and is not reported. | **P** `UriIoPropTest#describeReportsANameOnlyWhenAProviderQueryGaveOne`. Mutation-checked. |
| W7-1 | `describe` gave no name when the name-and-size query returned no row. | cd31687 | For any mix of throwing, null, empty and partial answers, `describe` asks (name, size), then (name), then the provider's columns, stops at the first non-blank name, never throws, and keeps the first valid size. | **P** `UriIoPropTest#describeReportsANameOnlyWhenAProviderQueryGaveOne` (model of the three queries). Mutation-checked. |
| SB-2 | Provider display names were untrusted yet stored and shown unfiltered (separators, controls). | 57d4f91 | For any string: result non-blank, no `/ \ :`, ≤ 120 code points, no double or leading space. Stored names are re-sanitised on load. | **P** `NamesAndPathsPropTest#sanitisedDisplayNamesAreSafeForAnyInput`, `RecentsPropTest#storedDataNeverDecodesToTooManyDuplicateOrUnsafeEntries`. Mutation-checked. |
| SR-6 | Only a fixed list of invisible characters was removed. | 03ca0f9 | For any string: no Cc/Cf/Cs/Co/Cn code point survives; at most 3 consecutive combining marks. | **P** `NamesAndPathsPropTest#sanitisedDisplayNamesAreSafeForAnyInput` |
| SB-14 | Non-`content:` picker Uris reached `file:` branches. | 57d4f91 | For any Uri string, the gate passes it exactly when its scheme is `content` (case-sensitive, as Android compares it); null never passes. | **P** `UriIoPropTest#onlyContentSchemeUrisPassTheGate`. The pickers' use of the gate is UI: `PickerSchemeGateTest`. |
| FH-recents | Saving the same Uri twice must move it to the top without duplicating; list bounded at 20 (checked correct in FH; L14/L16 left open). | (behaviour kept since RecentFiles was added) | Any sequence of add/remove/clear/reload equals a list model: newest first, unique Uris, ≤ 20, names sanitised, survives a reload. Share intent is a read-only SEND chooser. | **P** `RecentsPropTest#anySequenceOfOperationsMatchesTheListModel`, `#anyRecentIsSharedReadOnlyAndNeverAsAView` |
| H5-4 | Reopening from Recents replayed the original VIEW. | 0d6b914 / 091ac85 (J2) | — | **E** for this area: the fix lives in `MainActivity.documentUri` (UI, not core). Example: `OpenWithIntentTest#aViewRelaunchedFromRecentsIsNotOpenedAgain`. The store side (never builds a VIEW) is in `RecentsPropTest#anyRecentIsSharedReadOnlyAndNeverAsAView`. |
| H5-3 | An untyped VIEW queried the provider's type on the main thread. | 091ac85 | — | **E**: a single threading fact, not a class of inputs. Example: `PdfReaderTest#everyEngineCallRunsOnTheEngineThread` and the type-check tests. |
| H5-9 | A reader folder could be deleted while the engine was using it (racy flake). | 0d6b914 | — | **E**: a real-thread race; no virtual-time seam. Example: `PdfReaderTest#closingDuringARenderAndATextCallNeverRacesTheFolderDeletion`. |
| RDR-1 | Extreme page sizes from the engine crashed the UI. | 804cf74 | For any float pair, `sanePageDims` is null ⇔ a side is not finite or ≤ 0; otherwise both sides are in [1, 2.88 M] pt. Decoded page info is always finite and > 0. | **P** `NamesAndPathsPropTest#sanePageDimsIsNullExactlyForUnusableSidesAndOtherwiseBounded`, `WirePropTest#corruptedRepliesNeverThrowAndDecodedRepliesStayInsideTheirLimits` |
| RDR-6 | No size check before copying a picked PDF. | efc0f16 | For any source length and limit (chunk boundaries included), the copy fails with `InputTooLargeException` exactly when length > limit and then leaves no file; otherwise it copies every byte. | **P** `UriIoPropTest#aCopyIsRefusedExactlyWhenTheSourceExceedsTheLimitAndThenLeavesNothing`. Mutation-checked. Pre-copy refusal on a reported size: example `PdfReaderTest#fileOverTheInputLimitIsOutOfMemoryAndLeavesNothing`. |
| SA-9 | No input-size or image-count limits on jobs. | 2d7531f | — | **O**: the limits are enforced in `engine/ops/ImagesToPdfOp`, `AppendImagesOp` and `engine/PdfInputs` (engine parsing area). The core copy limit is RDR-6 above. Examples: the ops' limit tests. |
| SA-11 | Deep object graphs overflowed the engine thread's stack. | 37965f6 (`EngineStack`) | — | **E**: native stack depth; JVM tests cannot measure it. Example: engine op tests on the large-stack thread. |
| PI3 | Memory watchdog limit and statm parsing (fixed with the watchdog). | 3a5d9da | For any RAM size the limit is in (0, ceiling] and ≤ 40 %; statm parsing never throws. | **P** `NamesAndPathsPropTest#memoryLimitAndStatmParsingAreTotalAndBounded` |
| Z5-2 | Back during "Save a copy" cancelled the write silently. | 4756c24 | — | **E**: the defect is a race between the reader screen leaving (`ReaderShare`, UI) and a copy on the process scope; the core change only opens the stream early. There is no class of inputs, only one ordering, which the example forces. Example: `ReaderShareTest` (the Z5-2 test added in 4756c24). |
| Z5-6 | Restored readers lost the encrypted flag. | 6b6fdc9 | — | **O**: the fix is in `ReaderScreen` saved state and the manifest (reader UI); the `PdfReader` change in that commit is comments only. Example: reader screen restore tests. |

## Totals

- Rows: 38 (36 fixed bugs plus 2 design invariants, PI1-paths and FH-recents).
- Covered by a property test (**P**): 26 rows (24 fixed bugs plus the 2 invariants).
- Not property-testable (**E**): 10 (FR-2, FR-4, Z3-1, Z4-4, RD-4, H5-4, H5-3, H5-9, SA-11, Z5-2).
- Another area (**O**): 2 (SA-9 engine ops, Z5-6 reader UI).
- Uncovered: 0.
- Mutation-checked: 16. Each fix was broken in main code, the property test failed, and `git checkout -- app/src/main` restored it. First lines of the failures:
  - PI4R-1 (`gap >= frozenDeathGapNs` changed to `gap > gapNs`): `property 'foreground crash is EngineCrashed' failed ... minimal input: Scenario(startCached=false, steps=[Step(setCached=null, gapMs=7743)])`
  - T22R-1 (cached-before-gap thaw removed): `property 'death classification == model' failed ... Scenario(startCached=false, steps=[Step(setCached=true, gapMs=3973), ...`
  - RD-1 (share sets `savedUri`): `property 'job state machine' failed ... minimal input: [RUN, SETTLE, SHARE] ... savedUri content://app.venkat.offkit.share/shared/... was never a save destination`
  - Z3-2 (`outRefusal` call removed): `property 'checkReaderPair' failed ... minimal input: (../reader-a/doc.pdf, sub)`
  - RD-2 (cut counted in code points): `property 'shareFileName' failed ... minimal input: 1F600 00E9 4E2D ...` (too many UTF-8 bytes)
  - SB-2 (separators kept): `property 'sanitizeDisplayName safety' failed ... minimal input: 005C ... separator in '\'`
  - PI1-paths (canonical check replaced by absolute path): `property 'checkPaths ...' failed ... minimal input: .../cache/jobs/.`
  - FR-1 (discount set to 0): `property 'FR-1 discount' failed ... minimal input: Gaps(gapsMs=[18912]) ... expected Ok(pages=1, bytes=1) but was Err(TimedOut)`
  - PI2-B (no second attempt): `property 'PI2-B resend' failed ... minimal input: Delivery(deadFirst=1, merge=true, level=MEDIUM, inputs=3)`
  - FR-9 (`tryLock(pollMs)` replaced by `lock()`): `property 'FR-9 cancellable lock wait' failed ... minimal input: 82 ... expected Err(Cancelled) but was null`
  - W7-1 (only the first query): `property 'W7-1/PR-1 describe' failed ... Case(answers=[Throws, NoCursor, NoCursor], segment=a.pdf) ... queries for ...`
  - RDR-6 (byte limit removed): `property 'RDR-6 bounded copy' failed ... minimal input: (14248, 14247) ... copied 14248 over limit 14247`
  - PR-1 (`nameReported` from the final name): `property 'W7-1/PR-1 describe' failed ... Case(answers=[Throws, NoCursor, NoCursor], segment=a.pdf) ... nameReported for ...`
  - Z5-3 (every job wipes `shared/`): `property 'job state machine' failed ... minimal input: [RUN_READER] ... a reader's share copy was wiped`
  - RD-3 (copy never reused): `property 'job state machine' failed ... minimal input: [RUN, SETTLE, SHARE, SHARE] ... result 1 shared through 2 copies`
  - Z2-4 (`onShareHandled` no longer cancels the share job): `property 'job state machine' failed ... minimal input: [RUN_READER, SETTLE, SHARE_THEN_HANDLED] ... share request appeared after it was handled`
- New counterexamples: 0.

## New counterexamples

None found on `e20bf18`.

## Not researched

- REVIEW.md: K1–K7 review tables, the OCR review, T1/U1/V1/W1–W5 "Fixes" and Z1. The conductor assigned these sections to other workers' areas (reader UI, OCR, engine parsing).
- REVIEW.md FQ/FH Low items L11–L19, N3, and the FR Info items FR-5..FR-8 and PI4R-2..4. These were recorded as open, not fixed, so they are not ledger rows.
- security/engine-audit.md: SA-*/SR*-* findings belong to engine parsing (other worker). Only SA-9 and SA-11 touch this area; they are listed above.
- security/platform-audit.md RA-1/RA-2 (docs or accepted risk).
- The full diff of every area commit was not read: rows come from commit messages, the review tables and, for the retry rows, the fixing code.
