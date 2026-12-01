# Fixed bugs: engine parsing and gates

Scope: `app/src/main/java/app/venkat/offkit/engine/` (ObjStmScan, ObjectGraph, PdfInputs, ImageLimits,
ImagePages, PageText, PdfPageRenderer, MuPdfEngine) and `engine/ops/**`. Out of scope: engine/remote, core,
reader UI, OCR. Sources: `git log` on these files, REVIEW.md, security/engine-audit.md.

Property tests are in `app/src/test/java/app/venkat/offkit/properties/engine/`. Seed: `OFFKIT_PROP_SEED`
(default 1047575). A failure names the seed, the case index and the shrunk input.

Classes: `ObjStmScanPropertyTest` (OSP), `RenderImageGatePropertyTest` (RGP), `GateFunctionsPropertyTest`
(GFP), `PageTextPropertyTest` (PTP), `EngineLimitsPropertyTest` (ELP), `ImagePagesPropertyTest` (IPP).

## Ledger

| ID | Defect | Fix commit | Property (over a class of inputs) | Covered by |
|---|---|---|---|---|
| SR3-1 | Object-stream bombs reached MuPDF before any size check | c785c4d | For any file, the scan refuses any object stream MuPDF decodes to more than the limit | OSP#scanNeverMeasuresLessThanMuPdfDecodes |
| K7-2 | The scan read only `/Filter`; MuPDF also accepts `/F`, so `/F /FlateDecode` bombs passed | ea6e81f | Same differential, over `/Filter`, `/F`, `/Fi#6cter`, `/#46` key spellings and name/array values | OSP#scanNeverMeasuresLessThanMuPdfDecodes |
| M2-2 | A nested `/Filter` or `/F` replaced the top-level filter, so a bomb was counted as raw | f2ce79c, 0c6b17a | Same differential, with random nested dictionaries, arrays, strings and comments in the dictionary | OSP#scanNeverMeasuresLessThanMuPdfDecodes. Accept side: OSP#scanAcceptsWhatMuPdfDecodesWithinTheLimit, which leaves out nested `/Filter` keys because M2-2 refuses them by design |
| Q1 | Pass 1 read binary stream data as syntax: false refusals, and a bomb could be hidden | 50afc84 | Adding an image stream of arbitrary bytes (with `(`, `<`, `[`, `%` and similar mixed in) before an object stream never changes the scan's verdict; no false refusal at MuPDF's own decoded size | OSP#binaryStreamDataNeverChangesTheVerdict, OSP#scanAcceptsWhatMuPdfDecodesWithinTheLimit |
| W1 | ASCII85/ASCIIHex object streams were not measured | 7cdfca5 | Differential over A85, AHx, A85+Fl and AHx+Fl encodings; in half the cases the payload ends with 8 to 127 NUL bytes, so A85 data holds `z` groups | OSP#scanNeverMeasuresLessThanMuPdfDecodes. Mutation-checked (G2): `z` branch of the A85 decoder disabled (`ObjStmScan.kt:365`, `false && c == 'z'.code ...`) fails on the default seed and seeds 1, 2, 3 (seed 3: minimal `enc=a85, units=1, zeros=8`, "MuPDF decoded 20 bytes but a limit of 19 passed") |
| W4 | Stream data start did not follow MuPDF (`stream(`, `stream%`, `stream \n`...), so a bomb was measured as about 0 bytes | 4321cae | Differential over 11 start spellings | OSP#scanNeverMeasuresLessThanMuPdfDecodes |
| W5 | `5 0 o#62j` is an object header to MuPDF; the scan looked only for a literal `obj` | cc51bf5 | Differential over random `#xx` spellings of `obj`, with classic, stream and repaired xref | OSP#scanNeverMeasuresLessThanMuPdfDecodes |
| Z1-3 | `lexName` decoded `#00` to NUL; MuPDF keeps it literal | 56882f1 | Same differential, with `#00` in filter keys (`/F#00`) and filter names (`/Fl#00`, `/Fl#00ateDecode`) | OSP#nameLexingMatchesMuPdf (G2: the scan's `lexToken` against MuPDF's `asName` over generated names built from `#00`, `#000`, `#0`/`#` before a non-hex character or the end, `#6F`/`#6f` and `#xx` of printable ASCII; 200 cases). Mutation-checked: `!(h == 0 && n == '0'.code)` removed at `ObjStmScan.kt:772` fails on the default seed and seeds 1, 2, 3, all at case 0 (seed 2 minimal `Fl#00#6f`). The differential OSP#scanNeverMeasuresLessThanMuPdfDecodes cannot catch it: `F#00` and `F\0` are both unknown names. Example `ObjStmAsciiTest.nulEscapes_inKeywordsAndFilters` |
| (robustness) | — | — | The scan never throws anything but a size refusal on corrupted files | OSP#scanNeverCrashesOnCorruptedFiles |
| RDR-3 | Images on the render path were bounded only by the RSS watchdog | e58eb1c | A page that draws an oversized image by any resource-stack route is refused | RGP#anImageDrawnThroughTheResourceStackIsAlwaysChecked |
| H5-1 | An image reachable only through an ancestor's resources got past narrowing | c916176 | Over chains of 0 to 4 forms, with own or no `/Resources`, names placed at any ancestor level, and padding above and below the narrowing threshold of 32: the drawn bomb is refused | RGP#anImageDrawnThroughTheResourceStackIsAlwaysChecked |
| RF-2 | A form without `/Resources` was checked only under its first parent | 2428312 | Same generator (forms without resources, shared dictionaries) | RGP#anImageDrawnThroughTheResourceStackIsAlwaysChecked |
| Over-refusal (F4) | A large shared dictionary revisited by resource-less forms used up the visit budget | 2428312 | The same pages with the bomb made small always pass | RGP#theSamePageWithASmallImagePasses |
| K7-1 | One visited set for all roles: an object first seen as a soft mask was skipped when drawn | f1101ea | Generator sometimes also references a chain form as an ExtGState soft-mask group | RGP#anObjectFirstReachedInAnotherRoleIsCheckedWhenDrawn. T, an oversized image or a form drawing one, is first reached as an image's /SMask, an ICC profile, an /Annots entry or an ExtGState soft-mask group, in every order, and is then drawn. The collapsed-visited-set mutant is caught (see below) |
| M2-1 | Soft masks and appearances with an odd `/Subtype` were not walked as forms; `/Subtype2` was not checked | aa329a0, e67151c | — | Not property-testable with the chain generator: MuPDF's `Do` does not run an XObject whose subtype is not `/Form`, so varying the subtype of drawn forms has no oracle. The fix concerns soft-mask groups and annotation appearances, a small fixed set of shapes. Example `RenderImageGateTest.m2_1_*` |
| RF-1 | Name narrowing did not tokenise like MuPDF (control bytes, non-ASCII, `#00`, long names) | 2428312 | For any plain keys and any content (keys spelled with random `#xx` escapes amid random bytes), `forEachName` (formerly `matchNames`) finds every key that an independent MuPDF `lex_name` model produces; `plainKey` rejects control, non-ASCII, `#`-containing and over-127-character keys | GFP#nameNarrowingMatchesEveryNameMuPdfLexes |
| RF-3 | JPX size was read from the first SIZ anywhere in the stream | a8d8a70 | For any JP2 box sequence (8- or 16-byte headers, open last box) with decoy SIZ markers in earlier boxes and after the codestream, the size is that of the first `jp2c` box | GFP#jpxSizeIsTheFirstCodestreamsSiz |
| RF-5 | The name scan ran off the visit budget and could not be cancelled | 2428312 | — | Not property-testable: about timing and cancellation, not input classes. Example `RenderImageGateTest.rf5_duplicateContentStreamsAreScannedOnceAndCancelIsHonoured` |
| RF-6 | ICC profiles in `/ColorSpace` resources were not vetted (partly fixed) | 2428312 | The fixed part: an ICC profile named by a `/ColorSpace` resource (direct or indirect array, Indexed base, or an indirect `/ColorSpace` dictionary, among benign entries, in page or drawn-form resources, used by the content or not) is refused when its decoded size is 8 MiB and passes at 3 KB | RGP#iccProfilesOfColourSpaceResourcesAreVetted. The documented gaps (`/Shading`, `/Group /CS`, DeviceN/Separation alternates, an ICC stream's own `/Alternate`) are not fixed, so they are not tested |
| RF-7 | Flate predictor in front of DCT: the SOF was read without the predictor | 1d8d94c | A DCT bomb behind any chain of 0 to 3 prefix filters (full or abbreviated names; Fl, AHx, A85, LZW, RL; with or without predictor parameters) is never accepted | RGP#aDctBombBehindAnyFilterChainIsNeverAccepted |
| W2 | DCT header behind one ASCII layer could not be read (false refusal); the bomb must still be refused | 77dc750 | Same as RF-7, for the refusal side only | RGP#aDctBombBehindAnyFilterChainIsNeverAccepted (the benign side is UNCOVERED; example `RenderImageGateTest.w2_*`) |
| W3 | Nesting 32 and 20,000 visits refused real files | ab60f54 | Over form-chain depths in MAX_NESTING ± 20: chains 9 or more levels under the limit pass, chains 9 or more levels over it are refused, and refusal is monotone in depth | RGP#nestingRefusalIsAMonotoneThreshold (nesting only; the 100,000-visit budget is not property-tested, example `RenderImageGateTest.w3_*`) |
| RDR-4 | Every tile re-ran the whole-file pre-scan | 8b5e371 | The memo key changes for any change of one byte in the first 64 KiB, or of the length (mtime held equal); the auth tag is 0 only for no password and differs between passwords | GFP#scanMemoKeyChangesWithTheFile |
| SA-1, SA-3, SF1 | JPEG/PNG decompression bombs (no declared-size cap) | 2d7531f, f0a57bf, ed3305f | `ImageLimits.png/jpeg` match an independent oracle over random sizes, bit depths, colour types, SOF markers and component counts; the verdict is monotone in size and in tRNS | GFP#imageLimitVerdictsMatchTheOracleAndAreMonotone |
| SF3 | tRNS was not counted as an alpha channel | bbfa7c6 | As above (with tRNS OK implies without tRNS OK; bytes per pixel include the tRNS alpha) | GFP#imageLimitVerdictsMatchTheOracleAndAreMonotone |
| SR-2 | Progressive and multi-scan JPEG budget did not count samples | c8155e5 | As above (buffered budget is pixels × components) | GFP#imageLimitVerdictsMatchTheOracleAndAreMonotone |
| SA-6 / SR-1 | Compress pixel cap bypass; `/DCT` abbreviation got past the filter gate | a70bee0 | For any filter list, `decide` does not change when names are canonicalised, and allows only exactly one Flate or one DCT | GFP#compressFilterDecisionIsAbbreviationInvariantAndStrict |
| SR-5 | Flate predictor `/Columns` × `/Colors` sized buffers independently of the image (332 MB from 759 bytes) | a70bee0 | An accepted predictor always describes exactly one image row | GFP#compressFilterDecisionIsAbbreviationInvariantAndStrict |
| SR-4 | Anything not positively JPEG/PNG reached MuPDF with no gate | f7280b3 | For any bytes behind signature-like prefixes (`FF D8`, `FF D8 00`, the PNG signature and its truncation, GIF, BMP, TIFF, PDF, WEBP, and complete decodable 1×1 BMP and GIF files), an image opens only if it is a JPEG or PNG that passed the structural scan; anything else fails as unsupported | ELP#onlyPositivelyIdentifiedImagesAreOpened. The mutant built from f7280b3's own diff (all three edits reverted) is caught (see below). Example `ImageSniffTest` |
| SA-7 | JFIF/Adobe segment payloads were kept whole (metadata leak) | f0a57bf | For any sequence of APPn and COM segments (JFIF and Adobe with extra bytes, JFXX, EXIF, ICC, unknown APPn, comments), applying the scan's edits leaves no metadata payload, keeps ICC whole, and keeps everything from SOF on byte for byte | IPP#jpegMetadataIsRemovedAndImageDataKept |
| SR2-1 | Compress had no default-deny colour-space gate before `loadImage` | 5c82468 | For any generated colour space (device names and abbreviations, Cal* with direct or indirect dictionaries, ICCBased with N 0/1/3/4, six filter shapes, DecodeParms, Metadata, five alternates, a 5 MiB decoded profile, and Indexed/Separation/DeviceN/Lab/odd-length arrays), `classify` equals an independent default-deny oracle | ELP#colourSpaceGateAcceptsExactlyTheAllowedShapes |
| SA-11 | A deep indirect-object chain overflowed MuPDF's recursive save | 37965f6 | — | Not property-testable at unit cost: each case is a full Compress or Add-images save of a document with a chain of about 20,000 objects (seconds per case), and the unfixed failure is a native stack overflow that kills the test JVM rather than failing a test. Example `DeepObjectGraphTest` |
| SR2-2/3/4 | No object cap; no reference or time budget on graph walks | 13e618d, 7a4f097, a96414a | For any document of objects with random direct nesting, `checkObjects` charges at least one unit per object plus one per direct entry, and its budget is an exact threshold (spent − 1 is refused, spent passes) | ELP#objectWalkChargesEveryDirectEntry. The 200,000-object constant and the Merge graft walk (`checkPages`) are not property-tested: examples `EngineSecurityTest`, `MergeBudgetTest` |
| SR3-3 | `/Annots` per page unbounded | b737ce2 (cap raised for the reader in ddba5d0) | For pages whose `/Annots` are absent, direct, indirect, shared or inside an object stream, `checkAnnots` refuses exactly when some page is over the cap | ELP#annotationCapRefusesExactlyThePagesOverIt |
| W1 | `z` branch of the A85 decoder disabled (`ObjStmScan.kt:365`, `false && c == 'z'.code ...`) | killed (G2): `OSP#scanNeverMeasuresLessThanMuPdfDecodes` fails on the default seed and seeds 1, 2, 3; seed 3 minimal `enc=a85, units=1, zeros=8`, "MuPDF decoded 20 bytes but a limit of 19 passed" |
| Z1-3 | `!(h == 0 && n == '0'.code)` removed (`ObjStmScan.kt:772`) | killed (G2): `OSP#nameLexingMatchesMuPdf` fails on the default seed and seeds 1, 2, 3, all at case 0; seed 2 minimal `Fl#00#6f` (the differential `scanNeverMeasuresLessThanMuPdfDecodes` cannot catch it) |
| SF6 link cap | Merge copied every external link of a page (quadratic `createLink`) | b737ce2 | For 1 or 2 inputs, each with a link count that is small or within the cap ± 5, merged page i carries exactly min(links of input i, MAX_LINKS_PER_PAGE) links: never more than the cap, and every link under the cap is kept | ELP#mergeCopiesLinksUpToTheCap. Example `AnnotsBoundTest.merge_copiesAtMostTheLinkCap_perPage` |
| SR3-4 | Merge dedup cost unbounded | 2400426 | — | Not property-testable at unit cost: a time and memory budget on large inputs. Example `MergeBudgetTest` |
| SR3-5 / SA-4 | Allocation failures and `/Parent` cycles were mapped to the wrong errors | b769c8f | For any message, `classifyOpenFailure` gives OutOfMemory exactly for allocation failures (malloc/calloc/realloc prefixes, OutOfMemoryError), Io for other "cannot open" messages, and Corrupt otherwise | IPP#openFailuresMapByCause (open-failure mapping only; the `/Parent`-cycle and page-tree mapping in MuPdfEngine is not property-tested, example `ErrorMappingTest`) |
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
| RF-1 | `plainKey` accepts `#` | killed: `property 'matchNames finds every lexed key' (now 'forEachName finds every lexed key') falsified: OFFKIT_PROP_SEED=1047575 case=4 shrinks=8` |
| RF-3 | `jpxSize` returns the first SIZ anywhere (the old behaviour) | killed: `property 'jpxSize reads the first jp2c box' falsified: OFFKIT_PROP_SEED=1047575 case=0 shrinks=2` |
| K7-1 | one visited set for all roles (`visited[0]`) | Round 1: survived (the chain generator's soft-mask decoy did not reach the path). Round 2, with RGP#anObjectFirstReachedInAnotherRoleIsCheckedWhenDrawn: killed: `property 'an object drawn after another role is checked' falsified: OFFKIT_PROP_SEED=1047575 case=0`; minimal `K(tIsForm=false, decoys=[annots], drawDecoyFirst=false, bigBomb=true)` |
| SR2-1 | `DeviceCMYK` accepted as RGB | killed: `property 'colour-space gate' falsified: OFFKIT_PROP_SEED=1047575 case=11 shrinks=0` |
| SR3-3 | cap check `n > max + 1` | killed: `property 'annotation cap' falsified: OFFKIT_PROP_SEED=1047575 case=25 shrinks=2`; minimal `A(cap=3, pages=[(indirect, 4)])` |
| SR2-3 | the walk skips all but the first entry of each container | killed: `property 'object walk charges every entry' falsified: OFFKIT_PROP_SEED=1047575 case=1 shrinks=4` |
| SA-7 | comments (`FE`) no longer treated as metadata | killed: `property 'JPEG metadata removed' falsified: OFFKIT_PROP_SEED=1047575 case=3 shrinks=2`; minimal `FE:SECRET-GPS...` |
| SR3-5 | allocation failures mapped to Corrupt | killed: `property 'open failure mapping' falsified: OFFKIT_PROP_SEED=1047575 case=0 shrinks=0`; minimal `calloc (dmoyig` |
| W3 | nesting limit checked at 4 × MAX_NESTING | killed: `property 'nesting threshold' falsified: OFFKIT_PROP_SEED=1047575 case=2 shrinks=1`; minimal `521` |
| SR-4 | Round 2: two of f7280b3's three edits reverted (OTHER routed on, verdict OK) | survived: the third, later check (MuPDF's size must equal the declared size, which OTHER does not have) still rejected every input. Not a reproduction of the bypass |
| SR-4 | Round 3: f7280b3's diff fully reverted in `open` (OTHER -> `length`, verdict OK, size check skipped for OTHER) | killed: `property 'only sniffed images are opened' falsified: OFFKIT_PROP_SEED=1047575 case=18 shrinks=6`; minimal `GIF89a\xd8:l\x81\xb6\xb3d` (MuPDF opens a GIF header with no gate) |
| RF-6 | the `/ColorSpace` resource walk disabled (`if (false && cs.isDictionary)`) | killed: `property 'ICC profiles of colour-space resources are vetted' falsified: OFFKIT_PROP_SEED=1047575 case=0 shrinks=2`; minimal `Cs(shape=indirect, before=0, after=0, inForm=false, use=none, n=1)` |
| SF6 link cap | copy loop stops at cap + 2 | killed: `property 'merge link cap' falsified: OFFKIT_PROP_SEED=1047575 case=5 shrinks=1`; minimal `[1002]` |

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
  **Root cause (F6, still open).** The minimal case's data is 12 bytes (`6 0\n[1 0 R ]`, `/Length 12`)
  after `stream \n`. `pdf_repair_obj` starts the data one byte after `stream` (no space skip), so its
  lexer at start + 12 finds `]`, not `endstream`; it scans to the first `endstream` and rewrites
  `/Length` to 14. MuPDF's reader (`pdf_parse_ind_obj`) starts one byte later, so 14 bytes run into
  `endstream`, and `fz_open_endstream_filter` then reads on to the next `endstream` bytes, here the
  end of the file. The same filter also makes a plain, unrepaired file read past the first
  `endstream` when its `/Length` (direct or indirect) is larger than the data; the scan never reads
  `/Length`. A contained fix (read a direct `/Length`, also measure the repair's length, and count to
  the end for an unreadable one; about 50 lines, kept outside the repo) makes this test pass, but
  `scanAcceptsWhatMuPdfDecodesWithinTheLimit` then fails (`stream  \r\n`, classic xref: MuPDF decodes
  20 bytes, the scan refuses at 28), because the scan cannot know whether MuPDF will repair the file.
  Options: (a) that fix, accepting over-counting up to the next `endstream` for unfiltered candidates
  with spaces after `stream`, and narrowing the acceptance property; (b) refuse unfiltered candidates
  whose `/Length` is unreadable or whose `stream` is followed by spaces; (c) leave it: unfiltered data
  is not a bomb and the excess is bounded by the file (1 GiB cap). Left ignored for the owner.

## Not researched

- Commits in the area that are OCR or CTC work (A1, A2, E1, E2, F1, H3 and `CtcEvidence`): out of scope.
- Skimmed in round 2. SF6's fixes are the SR3-1/3/4/5 rows plus the Merge link-cap row. SA-9 (job
  limits: 500 images, 1 GiB input) is a constant check in the job layer, not a parsing bug, so it has no
  row. U1 made no product change. P1-1 is a feature, and its fixes are the Z3/Z4 rows. SR3-2 (quadratic
  dictionary parse) is still open.
- Open, unfixed findings (RF-4, RF-8, Z1-1, Z1-2, Z3-3, SR3-2) are not bugs that were fixed, so they have no row.
- REVIEW.md before line 500 was searched only for engine finding IDs (SR*, SA-*, SF*), not read in full.

## Totals

Ledger rows for fixed bugs: 41. Rows that hold several IDs (for example SA-1/SA-3/SF1) count once; the "(robustness)" row is not counted.
Covered by a property test: 34. Partial, as stated in each row: W2 (refusal side only); W3 (nesting only);
SR2-2/3/4 (walk budget only); SR3-5 (open-failure mapping only); RF-6 (the fixed part only).
Not property-testable, with a reason: 7 rows (RF-5, SR3-4, SA-5, K7-3, Z3-1/Z3-2/Z4-4, M2-1, SA-11).
UNCOVERED: 0.
Mutation-checked: 18 bugs (W1, Z1-3, K7-2, W4, H5-6, H5-7, RF-1, RF-3, K7-1, SR2-1, SR3-3, SR2-3, SA-7, SR3-5,
W3, SR-4, RF-6, SF6 link cap). All 18 caught in the end. Four needed a second attempt: K7-1, W1 and
Z1-3 needed a new generator (G2 for the last two), and SR-4 needed the full revert of its fixing diff.
New counterexamples: 1 (NC-1).
