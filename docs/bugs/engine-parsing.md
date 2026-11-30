# Fixed bugs: engine parsing and gates

Scope: `app/src/main/java/app/venkat/offkit/engine/` (ObjStmScan, ObjectGraph, PdfInputs, ImageLimits,
ImagePages, PageText, PdfPageRenderer, MuPdfEngine) and `engine/ops/**`. Out of scope: engine/remote, core,
reader UI, OCR. Sources: `git log` on these files, REVIEW.md, security/engine-audit.md.

Property tests are in `app/src/test/java/app/venkat/offkit/properties/engine/`. Seed: `OFFKIT_PROP_SEED`
(default 1047575). A failure names the seed, the case index and the shrunk input.

Classes: `ObjStmScanPropertyTest` (OSP), `RenderImageGatePropertyTest` (RGP), `GateFunctionsPropertyTest`
(GFP), `PageTextPropertyTest` (PTP).

## Ledger

| ID | Defect | Fix commit | Property (over a class of inputs) | Covered by |
|---|---|---|---|---|
| SR3-1 | Object-stream bombs reached MuPDF before any size check | c785c4d | For any file, the scan refuses any object stream MuPDF decodes to more than the limit | OSP#scanNeverMeasuresLessThanMuPdfDecodes |
| K7-2 | The scan read only `/Filter`; MuPDF also accepts `/F`, so `/F /FlateDecode` bombs passed | ea6e81f | Same differential, over `/Filter`, `/F`, `/Fi#6cter`, `/#46` key spellings and name/array values | OSP#scanNeverMeasuresLessThanMuPdfDecodes |
| M2-2 | A nested `/Filter` or `/F` replaced the top-level filter, so a bomb was counted as raw | f2ce79c, 0c6b17a | Same differential, with random nested dictionaries, arrays, strings and comments in the dictionary | OSP#scanNeverMeasuresLessThanMuPdfDecodes. Accept side: OSP#scanAcceptsWhatMuPdfDecodesWithinTheLimit, which leaves out nested `/Filter` keys because M2-2 refuses them by design |
| Q1 | Pass 1 read binary stream data as syntax: false refusals, and a bomb could be hidden | 50afc84 | Adding an image stream of arbitrary bytes (with `(`, `<`, `[`, `%` and similar mixed in) before an object stream never changes the scan's verdict; no false refusal at MuPDF's own decoded size | OSP#binaryStreamDataNeverChangesTheVerdict, OSP#scanAcceptsWhatMuPdfDecodesWithinTheLimit |
| W1 | ASCII85/ASCIIHex object streams were not measured | 7cdfca5 | Differential over A85, AHx, A85+Fl and AHx+Fl encodings | OSP#scanNeverMeasuresLessThanMuPdfDecodes |
| W4 | Stream data start did not follow MuPDF (`stream(`, `stream%`, `stream \n`...), so a bomb was measured as about 0 bytes | 4321cae | Differential over 11 start spellings | OSP#scanNeverMeasuresLessThanMuPdfDecodes |
| W5 | `5 0 o#62j` is an object header to MuPDF; the scan looked only for a literal `obj` | cc51bf5 | Differential over random `#xx` spellings of `obj`, with classic, stream and repaired xref | OSP#scanNeverMeasuresLessThanMuPdfDecodes |
| Z1-3 | `lexName` decoded `#00` to NUL; MuPDF keeps it literal | 56882f1 | (`#00` spellings are not generated) | UNCOVERED by a property; example `ObjStmAsciiTest.nulEscapes_inKeywordsAndFilters` |
| (robustness) | — | — | The scan never throws anything but a size refusal on corrupted files | OSP#scanNeverCrashesOnCorruptedFiles |
| RDR-3 | Images on the render path were bounded only by the RSS watchdog | e58eb1c | A page that draws an oversized image by any resource-stack route is refused | RGP#anImageDrawnThroughTheResourceStackIsAlwaysChecked |
| H5-1 | An image reachable only through an ancestor's resources got past narrowing | c916176 | Over chains of 0 to 4 forms, with own or no `/Resources`, names placed at any ancestor level, and padding above and below the narrowing threshold of 32: the drawn bomb is refused | RGP#anImageDrawnThroughTheResourceStackIsAlwaysChecked |
| RF-2 | A form without `/Resources` was checked only under its first parent | 2428312 | Same generator (forms without resources, shared dictionaries) | RGP#anImageDrawnThroughTheResourceStackIsAlwaysChecked |
| Over-refusal (F4) | A large shared dictionary revisited by resource-less forms used up the visit budget | 2428312 | The same pages with the bomb made small always pass | RGP#theSamePageWithASmallImagePasses |
| K7-1 | One visited set for all roles: an object first seen as a soft mask was skipped when drawn | f1101ea | Generator sometimes also references a chain form as an ExtGState soft-mask group | RGP#anImageDrawnThroughTheResourceStackIsAlwaysChecked. **The mutation survived (see below), so this coverage is weak.** Example `RenderImageGateTest.k7_1_*` |
| M2-1 | Soft masks and appearances with an odd `/Subtype` were not walked as forms; `/Subtype2` was not checked | aa329a0, e67151c | — | UNCOVERED by a property; example `RenderImageGateTest.m2_1_*`. A drawn XObject with an odd subtype is not run by MuPDF, so the chain generator cannot vary it |
| RF-1 | Name narrowing did not tokenise like MuPDF (control bytes, non-ASCII, `#00`, long names) | 2428312 | For any plain keys and any content (keys spelled with random `#xx` escapes amid random bytes), `matchNames` finds every key that an independent MuPDF `lex_name` model produces; `plainKey` rejects control, non-ASCII, `#`-containing and over-127-character keys | GFP#nameNarrowingMatchesEveryNameMuPdfLexes |
| RF-3 | JPX size was read from the first SIZ anywhere in the stream | a8d8a70 | For any JP2 box sequence (8- or 16-byte headers, open last box) with decoy SIZ markers in earlier boxes and after the codestream, the size is that of the first `jp2c` box | GFP#jpxSizeIsTheFirstCodestreamsSiz |
| RF-5 | The name scan ran off the visit budget and could not be cancelled | 2428312 | — | Not property-testable: about timing and cancellation, not input classes. Example `RenderImageGateTest.rf5_duplicateContentStreamsAreScannedOnceAndCancelIsHonoured` |
| RF-6 | ICC profiles in `/ColorSpace` resources were not vetted (partly fixed) | 2428312 | — | UNCOVERED; example `RenderImageGateTest.rf6_iccProfileBombReachedThroughColorSpaceResources` |
| RF-7 | Flate predictor in front of DCT: the SOF was read without the predictor | 1d8d94c | A DCT bomb behind any chain of 0 to 3 prefix filters (full or abbreviated names; Fl, AHx, A85, LZW, RL; with or without predictor parameters) is never accepted | RGP#aDctBombBehindAnyFilterChainIsNeverAccepted |
| W2 | DCT header behind one ASCII layer could not be read (false refusal); the bomb must still be refused | 77dc750 | Same as RF-7, for the refusal side only | RGP#aDctBombBehindAnyFilterChainIsNeverAccepted (the benign side is UNCOVERED; example `RenderImageGateTest.w2_*`) |
| W3 | Nesting 32 and 20,000 visits refused real files | ab60f54 | — | UNCOVERED (testable: depth and visit counts around the limits); example `RenderImageGateTest.w3_*` |
| RDR-4 | Every tile re-ran the whole-file pre-scan | 8b5e371 | The memo key changes for any change of one byte in the first 64 KiB, or of the length (mtime held equal); the auth tag is 0 only for no password and differs between passwords | GFP#scanMemoKeyChangesWithTheFile |
| SA-1, SA-3, SF1 | JPEG/PNG decompression bombs (no declared-size cap) | 2d7531f, f0a57bf, ed3305f | `ImageLimits.png/jpeg` match an independent oracle over random sizes, bit depths, colour types, SOF markers and component counts; the verdict is monotone in size and in tRNS | GFP#imageLimitVerdictsMatchTheOracleAndAreMonotone |
| SF3 | tRNS was not counted as an alpha channel | bbfa7c6 | As above (with tRNS OK implies without tRNS OK; bytes per pixel include the tRNS alpha) | GFP#imageLimitVerdictsMatchTheOracleAndAreMonotone |
| SR-2 | Progressive and multi-scan JPEG budget did not count samples | c8155e5 | As above (buffered budget is pixels × components) | GFP#imageLimitVerdictsMatchTheOracleAndAreMonotone |
| SA-6 / SR-1 | Compress pixel cap bypass; `/DCT` abbreviation got past the filter gate | a70bee0 | For any filter list, `decide` does not change when names are canonicalised, and allows only exactly one Flate or one DCT | GFP#compressFilterDecisionIsAbbreviationInvariantAndStrict |
| SR-5 | Flate predictor `/Columns` × `/Colors` sized buffers independently of the image (332 MB from 759 bytes) | a70bee0 | An accepted predictor always describes exactly one image row | GFP#compressFilterDecisionIsAbbreviationInvariantAndStrict |
| SR-4 | Anything not positively JPEG/PNG reached MuPDF with no gate | f7280b3 | — | UNCOVERED (testable: random bytes with JPEG/PNG-like prefixes); example `ImageSniffTest` |
| SA-7 | JFIF/Adobe segment payloads were kept whole (metadata leak) | f0a57bf | — | UNCOVERED (testable: generated segment sequences); example `JpegMetadataTest` |
| SR2-1 | Compress had no default-deny colour-space gate before `loadImage` | 5c82468 | — | UNCOVERED; example `CompressColorSpaceGateTest` |
| SA-11 | A deep indirect-object chain overflowed MuPDF's recursive save | 37965f6 | — | UNCOVERED (testable but slow: random chain depths around the guard); example `DeepObjectGraphTest` |
| SR2-2/3/4 | No object cap; no reference or time budget on graph walks | 13e618d, 7a4f097, a96414a | — | UNCOVERED; examples `EngineSecurityTest`, `MergeBudgetTest` |
| SR3-3 | `/Annots` per page unbounded | b737ce2 (cap raised for the reader in ddba5d0) | — | UNCOVERED (testable: random array sizes and sharing against `maxPerPage`); example `AnnotsBoundTest` |
| SR3-4 | Merge dedup cost unbounded | 2400426 | — | Not property-testable at unit cost: a time and memory budget on large inputs. Example `MergeBudgetTest` |
| SR3-5 / SA-4 | Allocation failures and `/Parent` cycles were mapped to the wrong errors | b769c8f | — | UNCOVERED; example `ErrorMappingTest` |
| SA-5 | Compress reported success for an output that cannot be opened | 2d7531f | — | Not property-testable: depends on specific MuPDF repair behaviour on damaged inputs. Example `EngineSecurityTest.cyclePdf_compressIsNotOk` |
| K7-3 | Encrypted file repaired during object-stream pass 2 | 872e6a0 | — | Not property-testable here: needs damaged encrypted files with a repair triggered mid-pass; no generator. Example test not identified (not researched) |
| H5-6 | Copied selection ended in a lone high surrogate | b642401 | For any text with surrogate pairs and any range (including ends inside a pair or out of bounds), `string` never contains a lone surrogate; on one line it equals the text widened to whole code points | PTP#selectionNeverSplitsASupplementaryCharacter |
| H5-7 | The page-text parser accepted block -1 for line 0 | ad0f34e | After any change to one line-table entry, `read` accepts exactly when an independent statement of the line and block rules holds | PTP#lineTableValidationMatchesTheRules (also PTP#formatRoundTrips, PTP#readNeverThrows) |
| Z3-1, Z3-2, Z4-4 | Decrypted copy: unbounded output, output equal to the source, free space read once | bde5ed5, b31a17f, 72a2cf4 | — | Not property-testable here: the bound is enforced by the engine/remote watchdog (another worker's area) and by filesystem state. Examples `DecryptOutputBoundTest`, `DecryptCopyTest` |

## Mutation checks

Each fix was broken in main code, the property class was run, and main code was restored (`git checkout -- app/src/main`).

| Bug | Mutation | Result: first failure line |
|---|---|---|
| K7-2 | `val slot = filterSlot` (ignore `/F`) | killed: `property 'scan refuses below MuPDF's decoded size' falsified: OFFKIT_PROP_SEED=1047575 case=13 shrinks=28`; minimal `parts=[/#46[/Fl], /#4E 1]` |
| W4 | data start no longer skips spaces after `stream` | killed: `property 'scan refuses below MuPDF's decoded size' falsified: OFFKIT_PROP_SEED=1047575 case=8 shrinks=27`; minimal `start=stream  \r\n` |
| H5-6 | `clamp` no longer widens to whole code points | killed: `property 'selection keeps surrogate pairs whole' falsified: OFFKIT_PROP_SEED=1047575 case=9 shrinks=23` |
| H5-7 | the "first line is not in block 0" check removed | killed: `property 'line table validation' falsified: OFFKIT_PROP_SEED=1047575 case=43 shrinks=0` (line 0, block -1) |
| RF-1 | `plainKey` accepts `#` | killed: `property 'matchNames finds every lexed key' falsified: OFFKIT_PROP_SEED=1047575 case=4 shrinks=8` |
| RF-3 | `jpxSize` returns the first SIZ anywhere (the old behaviour) | killed: `property 'jpxSize reads the first jp2c box' falsified: OFFKIT_PROP_SEED=1047575 case=0 shrinks=2` |
| K7-1 | one visited set for all roles (`visited[0]`) | **survived**: RGP passed. The generator's soft-mask decoy does not reach the per-role path that K7-1 fixed. The K7-1 row stays covered only by the example tests |

## New counterexamples

- **NC-1 (low severity).** An unfiltered object stream that is the last object of a file with no xref
  (MuPDF repairs it): MuPDF's repaired entry reads the stream to the end of the file, past `/Length` and
  past `endstream`. `ObjStmScan.countRaw` stops at `endstream`, so it measures less than MuPDF decodes.
  Minimal case: `5 0 obj <</N 1/Length 12>>stream \n6 0\n[1 0 R ]\nendstream\nendobj\ntrailer\n<</Size 9/Root 1 0 R>>\n%%EOF`
  after ordinary objects 1 to 4 and 8: MuPDF decodes 67 bytes, and a scan limit of 66 passes. Because the
  data is unfiltered, the excess is at most the rest of the file (input is capped at 1 GiB), not a
  compression bomb. Test: `ObjStmScanPropertyTest#nc1_unfilteredLastObjectStreamInARepairedFile`
  (`@Ignore("counterexample: NC-1")`). The main differential property leaves out this class (repaired
  xref with no filter key).

## Not researched

- Commits in the area that are OCR or CTC work (A1, A2, E1, E2, F1, H3 and `CtcEvidence`): out of scope.
- SF6 (Merge link cap and per-page annotation refusal in MergeOp), SA-9 (job limits), SA-2 residual paths,
  U1 (passwords: no product change), P1-1 (decrypt copy feature).
- Open, unfixed findings (RF-4, RF-8, Z1-1, Z1-2, Z3-3) are not bugs that were fixed, so they have no row.
- REVIEW.md sections before line 500 were only skimmed for engine IDs.

## Totals

Ledger rows for fixed bugs: 40. Rows that hold several IDs (for example SA-1/SA-3/SF1) count once; the "(robustness)" row is not counted.
Covered by a property test: 24 (K7-1 only weakly; W2 on the refusal side only).
Not property-testable, with a reason: 5 rows (RF-5, SR3-4, SA-5, K7-3, Z3-1/Z3-2/Z4-4).
UNCOVERED: 11 rows (Z1-3, M2-1, RF-6, W3, SR-4, SA-7, SR2-1, SA-11, SR2-2/3/4, SR3-3, SR3-5/SA-4).
Mutation-checked: 7 (6 killed, 1 survived).
New counterexamples: 1 (NC-1).
