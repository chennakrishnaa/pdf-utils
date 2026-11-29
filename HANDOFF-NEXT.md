# Handoff for the next session: donation link and next features

Written 2026-11-27. Nothing here is implemented. The owner asked for analysis and a handoff only, and will start a new session for the work. Read `HANDOFF.md` first for the state of the app, the invariants and the gates; `conductor.md` for how the owner wants work run.

State at the time of writing: `main` and `pdf-reader` at `d2a2316`, pushed. Signed 1.0.0 (versionCode 1) built from `4f542db`, in `dist/release/` and `s3://offkit-artifacts-656490711426/releases/1.0.0/`. Nothing has been uploaded to Play.

## Part 1: "Buy Me a Coffee" link in the app

### What exists today

- The link lives in `README.md` (`https://www.buymeacoffee.com/neelima`) and `.github/FUNDING.yml`.
- The app already has the plumbing. The Support page (`ui/support/SupportScreen.kt`) has a "Donate" row (`support_donate_title`, `support_donate_detail`) that is shown only when `support_donate_url` in `res/values/strings_support.xml` is not empty. It is empty today. Links open outside the app with a plain `ACTION_VIEW` (`openLink` in `ui/about/AboutScreen.kt`), so the app stays at zero permissions and makes no network request itself.
- So the code change is one string, plus tests and docs. The question is only whether Play allows it.

### What Google Play's rules say (read 2026-11-27)

- Payments policy, section 4: apps "may not lead users to a payment method other than Google Play's billing system", including through "in-app webviews, buttons, links". The exceptions are section 3 and the regional programmes in sections 8 and 9.
- Section 3 exception: Play billing must not be used for "peer-to-peer payments, online auctions, and tax exempt donations".
- FAQ ("Understanding Google Play's Payments policy"): a tip from a user to a creator counts as a peer-to-peer payment, with no Play billing needed, only when "100% of the tip or contribution from a user goes to the creator" and the payment "does not grant access to any digital content or services (including stickers, badges, special emojis etc.)". If either is not true, Play billing must be used.
- There is no FAQ entry that plainly covers a donation to an app's developer.
- "Tax exempt donations" has, in enforcement, meant validated charities (US 501(c)(3) or local equivalent). An individual developer does not qualify.

### How it has been enforced

- AnkiDroid, 2026: Google rejected updates over an Open Collective donation link, did not accept a 501(c)(6) letter, and scheduled removal from Play. AnkiDroid removed the link from its Play build and was back on Play on 2026-10-24.
- StreetComplete (2022) and a group of open-source apps (2019) had the same thing happen.
- Other small apps do ship a donation link on Play today without trouble. Enforcement is uneven and tends to arrive with an update review.

### Assessment

A Buy Me a Coffee link inside the Play build is a real risk, not a clear violation and not clearly allowed.

- **For it:** it is a voluntary tip, unlocks nothing, opens in the browser.
- **Against it:**
  - Buy Me a Coffee keeps a platform fee (5% at last knowledge; check), so "100% goes to the creator" is arguably false.
  - A Buy Me a Coffee page can sell memberships and extras. If the page offers any, the "no digital content" condition fails.
  - The account name on the page (`neelima`) differs from the Play developer name. A reviewer could read that as a payment to a third party. The owner should decide whether that matters.
  - Google's reviewers have treated developer donation links as "directing users to payment methods other than the Google Play billing system" regardless of the FAQ.
- **Cost if it goes wrong:** a rejected update or a removal notice with a deadline, on a brand-new developer account. Fixing it means shipping a build without the link.

### Options

| Option | Risk | Notes |
| --- | --- | --- |
| A. Keep the link out of the Play build; keep it in the README, the GitHub repo and the store listing's website/GitHub page | None | Recommended for 1.0.0. The Support page already links to the source code on GitHub, where the coffee link is. |
| B. Play build without the link; a second build flavour (GitHub releases, F-Droid) with it | None on Play | What AnkiDroid ended up doing. Needs a product flavour: Gradle files are frozen for workers, so the conductor or owner must unfreeze them for this task. |
| C. Ship the link in the Play build | Medium | Before doing it: ask Play Console support in writing; make sure the page has no memberships, extras or rewards; keep the wording to "tip", promise nothing in return; have option A ready as the fallback build. |
| D. Tips through Play Billing (one-time in-app products) | None on policy | Breaks the app's promises: needs the Play Billing library, the `com.android.vending.BILLING` permission and network use by Play services. Google keeps 15%. Not recommended for this app. |

Recommendation: A now, B if the owner wants in-app tips for people who install from GitHub, and C only after a written answer from Play support.

### If the owner chooses C (or B's non-Play flavour)

- Set `support_donate_url`; check the row's wording; add or adjust the Support screen test that asserts the row appears and opens the link through `ACTION_VIEW`.
- `PRIVACY.md`, its asset copy and `docs/privacy/index.html`: say the app has a link that opens a third-party page in the browser, and that the app itself sends nothing.
- `docs/play-listing.md`: do not mention donations in the listing text (section 4 also covers the listing).
- Do not put the link on the home screen card (`HomeSupportCards.kt`) in the first version; keep it on the Support page only.
- Invariants unchanged: zero permissions, no network, only `MainActivity` exported.

## Part 2: features users want that other apps lock or do badly

### Evidence and its limits

No ranked survey of mobile PDF needs was found. The picture below comes from store reviews of the big apps, review sites, the feature lists of the few apps that advertise "offline, no subscription", and one office survey (ABBYY, 500+ employees: adding, deleting and reordering pages was among the five most common PDF tasks). Treat the ranking as informed judgement. The Reddit searches returned nothing usable.

What reviewers complain about most in iLovePDF, Adobe Acrobat, Xodo and similar:

- Features that were free moved behind a subscription after an update (merge, images to PDF, batch work).
- Daily limits, watermarks on exported files, account required to export.
- Files uploaded to a server to be processed.
- Ads, and requests for full storage access.

Offkit already answers the second half of that list by design. The gap is the tool list: today it has Images to PDF, Compress, Merge, Add images and the reader.

### Candidates, ranked

Fit means how well it sits with the existing design: MuPDF 1.28.5 in the `:engine` process, system file picker only, zero permissions, no network.

| # | Feature | Demand | Elsewhere | Fit and effort |
| --- | --- | --- | --- | --- |
| 1 | Organise pages: split, extract a range, delete, rotate, reorder | High | Often paywalled or limited on mobile | Good. Page operations are native to MuPDF; the reader already renders pages for thumbnails. Medium. One new engine op plus a page-grid screen. |
| 2 | Sign: draw a signature and place it on a page | High | Free in Adobe with an account push; watermarked or capped in others | Good. Stamp an image or ink onto a page. Medium. The owner has a document "Drawn Signatures: Requirements Spec" (2026-11-23) in their artifacts: read it first, it may be for this. Call it "sign by drawing", never a digital or certified signature. |
| 3 | Protect with a password, and remove a password you know | Medium to high | Commonly paywalled | Very good. Removing is already built (`DecryptCopyOp`, used for printing); adding is a MuPDF save option. Small to medium. The other tools still refuse encrypted PDFs; this gives users the way through. |
| 4 | PDF to images (JPG or PNG per page) | Medium | Usually free but capped or watermarked | Very good. Rendering exists. Small. Needs output limits like the other ops. |
| 5 | Scan to PDF with the camera | High | Core of CamScanner-type apps, with watermarks and subscriptions | Mixed. The `CAMERA` permission breaks "zero permissions". `ACTION_IMAGE_CAPTURE` needs none and feeds the existing Images to PDF, but gives no edge detection or perspective fix, which is the "sloppy" version users complain about. Google's ML Kit document scanner needs Play services and is closed source. Decide the trade-off before building. |
| 6 | Fill in forms | Medium to high | Free in Adobe; uneven elsewhere | MuPDF supports form widgets, but a good editing UI is large. Large. Do after 1 to 3. |
| 7 | Reader comforts: remember the last page, night mode, outline/bookmarks, page thumbnails | Medium | Free everywhere; Offkit's reader lacks them | Good. Small each. Makes the reader worth choosing as the default PDF app. |
| 8 | Highlight and annotate | Medium | Free in Xodo and Adobe | Large: editing model, undo, saving back into the file. Later. |
| 9 | Page numbers, text watermark | Low to medium | Often paywalled | Small to medium. Later. |
| 10 | OCR (searchable scans) | Medium | Paywalled almost everywhere | Poor for now: needs a bundled recognition model (large APK) and heavy processing. Not without a clear plan. **Update 2026-11-27:** OCR to plain text (English, Tesseract in `:engine`), with copy, share and a Word (.docx) export of the text, was built on branch `ocr` at the owner's request; not merged into `main`. Searchable PDFs (a text layer added to the scan) were not built. |
| 11 | PDF to Word, edit existing text | High in reviews | Done badly by nearly everyone | Do not attempt. No offline engine does this well; a poor result costs more trust than it earns. **Update 2026-11-27:** the OCR work on branch `ocr` (owner's request) saves extracted text as a plain Word file; layout-preserving PDF to Word and editing existing text are still not attempted. |

### Suggested order

1. **Organise pages** (1). Largest gap, best fit.
2. **Password protect / remove** (3) and **PDF to images** (4). Cheap, reuse what exists.
3. **Sign by drawing** (2).
4. Reader comforts (7) as fillers between the larger items.
5. Decide scanning (5) and forms (6) after those ship.

### Release question for the owner

Either ship 1.0.0 as built and add features in 1.1, or hold 1.0.0 for item 1. Shipping first is recommended: the signed build is tested, a new developer account benefits from an early clean review, and every item above is an addition that changes no existing behaviour.

### Notes for whoever builds these

- Every new tool is a new `EngineRequest` and op under `engine/ops/`, checked by `EngineServer.checkPaths`, with limits in `EngineLimits` and a watchdog time. Follow `MergeOp` and `DecryptCopyOp` (including the output size watch from P2/Y2).
- New ops that write a PDF from an untrusted one need the same refusals the existing tools apply, or a stated reason why not. "Remove password" is the one tool that must accept encrypted input.
- Every new `PdfError` needs a title and body in `ui/components/Format.kt`.
- New icons: the owner draws them in their design tool; do not add Material icons (see `THIRD_PARTY_NOTICES.md` section 3).
- Home screen: the tool grid is 2 columns of 4 cards plus the reader. Seven or more tools needs a layout decision from the owner's design.
- The privacy policy and the store listing must be updated for each feature that changes what the app does with files (for example an unprotected copy from "remove password").
- Gates before any merge to `main`: `./scripts/verify.sh`, `sg kvm -c './scripts/emulator-smoke.sh'`, `sg kvm -c './scripts/isolation-smoke.sh'`; for a release also `release.sh` and `release-smoke.sh`. Bump `versionCode` once 1.0.0 is on Play.

## Enhanced engine (branch ocr-paddle)

**What it is.** The OCR screen's "Enhanced" choice now runs PaddleOCR PP-OCRv5 (mobile text detection + English recognition, the RapidOCR 3.10.0 ONNX conversions converted to ORT format, Apache-2.0) on a minimal from-source build of ONNX Runtime 1.32.0 (MIT), in the `:engine` process only. Code: `engine/ocr/PaddleRecognizer.kt` (lazy: first Enhanced request memory-maps both models straight from the APK, where they are stored uncompressed, creates the sessions and keeps them for the life of the process; a load failure is the per-page error and is retried on the next page) and `engine/ocr/paddle/OrtInference.kt` (the only file that imports `ai.onnxruntime`). Sessions: CPU only, intra-op threads min(4, cores), inter-op 1, sequential, all graph optimisations; no NNAPI/XNNPACK. Paragraph breaks come only from a real gap (row pitch over 1.4x the page median), a column change, or a clear change of line height between two rows of one column (the taller at least 1.3x the shorter and 1.3x the page's median row height, `HEADING_HEIGHT_RATIO`: a big heading with a small gap; since F2 a row of one box needs 1.5x, `LONE_BOX_HEADING_RATIO`, because one box's height is not a median and a superscript or a handwritten word inflates it, and a lone box narrower than half the other row and off its centre never counts, `LONE_BOX_WIDTH`) (`ReadingOrder.paragraphStarts`). The XY-cut has no depth limit; its cost is bounded by `ReadingOrder.MAX_CUT_WORK`, after which uncut regions are read top to bottom as they stand. **Rows (F2).** Inside a block a box joins the row whose reference box (its member of median height, lower median) it overlaps vertically by more than half the smaller height (`ROW_OVERLAP`), provided the larger height is at most twice the smaller (`ROW_HEIGHT_RATIO`; otherwise only the prototype's rule, centres within half the smaller height); the best-overlapping row wins, ties to the earlier. Overlap is measured after moving the reference along the block's median slope of its line-like boxes (width >= 2x height), not a single box's slope, since a short handwritten box's angle is noise. Rows are ordered top to bottom by their reference box's centre at the block's mean x, boxes left to right. Before F2 the reference was the row's first box and the tolerance half the smaller height, so on fill-in forms a handwritten word written above the printed baseline started its own row before its lead-in. Known limit: when a printed lead-in and a handwritten word on its line are separated by a horizontal gap of more than a line height and both sides are line-like, the XY-cut puts them in different blocks (one scanned page; not changed).

**Default.** By the owner's decision (2026-11-29) Enhanced is the default engine on the Extract text tool (listed first, selected in every new ViewModel, no longer labelled experimental) and Standard is the alternative; only the UI default changed, the lower layers still treat a missing engine as Tesseract and the UI always passes the engine explicitly.

**Doubtful words (A1).** `CtcDecoder` keeps, for each emitted character, its probability and its 3 most probable other characters at the step that emitted it (`OcrChar`, `OcrAlternative` in `engine/ocr/OcrConfidenceFilter.kt`). Each Enhanced word's `OcrWord.confidence` is now the lowest probability x 100 among its letters and digits (decided in E1: punctuation does not count, so an unsure comma does not make `quindle,` doubtful; a word with no letter or digit keeps its lowest character's and is never marked, `PaddlePipeline.addWords`); the box score (unchanged mean) is `OcrWord.lineConfidence`, and `PaddleConfidenceFilter` still keeps or drops lines on it alone (`PaddleOrtEndToEndTest.keptLinesAreUnchangedAndFewWordsAreDoubtfulOnCleanPrint` proves the texts are the same as with the old rule on the recorded page and the three A4 pages). In kept lines a word with a letter or digit below `DOUBTFUL_WORD_CONFIDENCE = 50` is marked `OcrMark(start, end, DOUBTFUL)`; on the three clean A4 pages that is 3 of 1551 kept words since E1 (0.19 %; 4, 0.26 %, when punctuation counted; all long URLs or similar). Which lines are kept is unchanged (the line rule uses `lineConfidence` only; the kept-lines test still passes). Marks travel beside the texts in the OCR reply (`PdfOcrText.Ok.marks` / `fullMarks`, `EngineWire` keys `markRanges`, `markKinds`, `markOriginals`, `full:` prefix for the full text; unknown kind or bad mark ignored, missing = none, at most `OcrLimits.MAX_MARKS` = 2000 per text), are moved through cleaning by `OcrLimits.cleanMarked`, and the result screen draws a dotted underline (error colour) under them with the line "Words with a dotted underline may be misread. Please check them." (`ocr_marks_note`), shown only when a doubtful word is underlined in the shown part of a page (`OcrText.hasMarks` counts marks within the `PREVIEW_PAGE_CHARS` preview, since E1). Copy, share and Word export are plain text. Since A2 the alternatives of doubtful words do leave `:engine` (since E1 only those of their uncertain characters, see below); the alternatives of other words stay there.

**Corrections (A2).** A doubtful word read with one wrong letter is corrected automatically when the same word was read confidently elsewhere in the run, and the correction is shown. Each page is its own engine request, so the correction runs in the UI process, over the whole run, after every page is read: `feature/ocr/OcrCorrector.kt` (pure Kotlin), called by `OcrViewModel.extract`, the one path of both the Extract text tool and the reader's entry (the reader's run covers the pages of its range only; a one-page run corrects from that page only). Per page the engine sends, Enhanced only: (1) since E1, with each DOUBTFUL mark the candidates of its uncertain characters only (`OcrMark.candidates`, `OcrCandidate(at, text, probability, alternatives)`: only characters below `DOUBTFUL_WORD_CONFIDENCE` / 100, the only ones rule d lets the corrector replace, and only alternatives >= `PaddleConfidenceFilter.ALTERNATIVE_FLOOR` = 0.02 and >= `MIN_ALTERNATIVE_RATIO` x the character's probability, same length, at most 3; a character with none usable has no entry; words the corrector never looks at (not letters only, under 4 or over `OcrLimits.MAX_CANDIDATE_CHARS` = 64 units) carry none), wire key `markCands`, one string per mark (null for none): `at US text US percent (US alt US percent)*`, candidates joined by RS, percents whole numbers (the reading's rounded down so "below 0.5" holds after decoding, an alternative's rounded). The full view's candidates are not sent again when they equal the filtered view's index by index (always, since both views mark the same words of the same lines): `full:markCandsSame` = 1 instead, and the reader takes the filtered entries by wire index, checked against the full mark's length. A2's `markChars` (every character, full floats) is neither written nor read (one APK; missing = no candidates). (2) the page's anchor words (`PdfOcrText.Ok.anchors`, key `ocrAnchors`): distinct (case ignored) words of kept lines that are letters only (every code point `Character.isLetter`; so a word with trailing punctuation, and a hyphen-ended `docu-`, is not an anchor), 4 to `OcrLimits.MAX_ANCHOR_UNITS` = 64 units, own confidence >= `ANCHOR_WORD_CONFIDENCE` = 90 and not doubtful, and (since E1) not the first word of a line that follows a line ending in `-`, U+2010 or U+00AD (a possible hyphenation tail such as `ment`; checked against the line before in reading order, also across a paragraph or column break); at most `OcrLimits.MAX_ANCHORS` = 3000 per page, the rest dropped. Both are advisory on the wire: missing gives none, a malformed candidate string (bad offset or percent, wrong field count, out of the word, out of order) gives that mark none, a bad anchor is dropped; the reply never fails for them, and an A1 reply parses as before. **Reply budget (E1, FR-1).** The whole OCR reply bundle, as written to a Parcel, is at most `OcrLimits.MAX_REPLY_BYTES` = 256 KB (the callback is oneway: about 500 KB at most, shared with other transactions in flight). `EngineWire.encodeOcr` measures the real `Parcel` size and, when over, drops advisory data in this order until it fits: anchors (the later ones; a prefix is kept), then all candidates, then the full view's marks, then all marks; never the units or `truncated`, and silently (fewer corrections or underlines). The texts themselves do not travel in the reply (they are in the output file, at most `MAX_FILE_BYTES`), so text at its cap adds nothing; the bare reply is about 140 bytes. Measured (`OcrReplyBudgetTest`, Robolectric `Parcel`): 600 doubtful 7-letter words with 4 uncertain characters of 3 alternatives in both views plus 300 anchors: 145 KB, nothing dropped (A2: 636 KB); 1,200 such words: 75 KB after dropping anchors and candidates (whole over 256 KB; A2: 1.27 MB); 3,000 anchors of 64 letters: 255 KB, a prefix kept (A2: 408 KB); everything at the caps: 125 KB, marks kept without candidates or anchors (A2: 27.2 MB). A doubtful word is corrected only when all hold: (a) it is letters only and at least 4 long (digits are never touched); (b) it is not itself an anchor (case ignored); (c) replacing exactly one character by one of that character's sent alternatives (same length; no insertion or deletion) gives an anchor, case ignored; (d) that character's own probability is below `DOUBTFUL_WORD_CONFIDENCE` / 100 = 0.5; (d2, E1) the alternative's probability is at least `PaddleConfidenceFilter.MIN_ALTERNATIVE_RATIO` = 0.15 x that character's (so a reading at 0.49 is not overruled by an alternative at 0.021, while 0.40 against 0.30 is corrected); (e) exactly one distinct anchor is reachable over all positions and alternatives; (f) anchors come from all pages of the run and never from doubtful words or hyphenation tails. The corrected word keeps the reading's other characters; since E1 the replacing letter takes the case of the character it replaces (upper or lower), not the case the model gave the alternative (`vlasker` with alternative `O` and anchor `vlosker` gives `vlosker`; `VLASKER` gives `VLOSKER`); a replaced character without case takes the alternative as given; guard c stays case-insensitive. The corrector runs on `Dispatchers.Default` (`OcrViewModel`'s `compute` parameter, `withContext`, so a cancelled run still ends with cancellation); its mark becomes `OcrMarkKind.CORRECTED` (wire name `corrected`) with `original` = the first reading. Text length does not change, so no other mark moves. Both views (filtered and "Show uncertain text") are corrected with the same anchors; a page equal in both stays one String. The corrector is idempotent. On screen a corrected word has a solid underline (primary colour) and a doubtful one a dotted underline (error colour); when there is a correction a block (`ocr_corrections`) says "Corrected to match the same word read clearly elsewhere in this document (solid underline):" and lists "first reading → corrected" (`ocr_correction_N`, at most 20, then "and N more"); TalkBack reads "Corrected: quindle, first read as quimdle" for the page. Copy, share and Word export give the corrected plain text. Tesseract sends no candidates and no anchors, so nothing changes for Standard. Nothing of this is saved state. On the three clean A4 fixture pages, read as one run, the corrector made 0 corrections (A2: 4 doubtful words, all with candidates, 293 anchors; after E1: 3 doubtful words, none with candidates because none is a letters-only word with an uncertain character and a usable alternative, and 86 + 204 + 3 = 293 anchors) and no page's CER changed (`PaddleOrtEndToEndTest.correctorDoesNoHarmOnCleanPrint`). No handwriting fixture exists, so the owner's case (handwritten word, printed copy elsewhere) is covered only by the invented-word unit tests, not measured on a real model output.

**The runtime (R1a, R1b).** `app/libs/onnxruntime-android-offkit-1.32.0.aar` (2.9 MB, SHA-256 pinned in `verify.sh`) replaces the Maven `com.microsoft.onnxruntime:onnxruntime-android` AAR. It was built from source at commit `fab30a46491a40f5e4c968b80e8a59acbbb91b53` (v1.32.0) by `scripts/build-onnxruntime.sh`: `--minimal_build --no_telemetry --include_ops_by_config scripts/onnxruntime/required_operators_and_types.config --enable_reduced_operator_type_support --disable_ml_ops --disable_rtti --disable_types float4 float8 optional --enable_lto`, MinSizeRel, NDK r28 (28.0.13004108), API 26, arm64-v8a and x86_64. No telemetry code is compiled in: the AAR has no `TelemetryInitializer` or `ai.onnxruntime.telemetry` class (71 classes, the stock 84 minus those 13), its manifest has only `uses-sdk` (no permission, no provider), and the `.so` files hold no Microsoft endpoint. `verify.sh` checks the AAR hash, that no Maven ONNX Runtime Android coordinate is used, that no class in either APK's dex is named like `telemetry`, that no `.so` of either ABI holds an `events.data.microsoft.com`/`OneCollector` string (7-bit or 16-bit little-endian; a `strings` failure fails the check), and that every `.so` has its LOAD segments aligned to at least 16 KB and the APK passes `zipalign -c -P 16 -v 4` (SKIPPED, said so, without build-tools' zipalign); each of these checks is shown to fail on built negative cases by a self-test at the start of every run (`VERIFY_SELFTEST=1` runs only that); it still fails on any permission and on any component outside the four expected. The manifest's old `tools:node="remove"` lines for INTERNET, ACCESS_NETWORK_STATE and the provider are gone (the merger warned that nothing was left to remove).

**Sizes.** `libonnxruntime.so` 3,099,384 B (arm64-v8a) and 2,975,104 B (x86_64), JNI 119,256 B and 100,304 B (stock: 36.3 MB and 45.0 MB). Models `ch_PP-OCRv5_det_mobile.ort` 4,987,536 B and `en_PP-OCRv5_rec_mobile.ort` 8,032,232 B, stored uncompressed (`noCompress += "ort"`), plus the 1.4 KB character list. Debug APK 74,381,364 B (was 149,059,181 with the stock AAR), unsigned release 69,670,697 B (was 144,540,077); before Enhanced the release was 50,210,568 B, so Enhanced now adds about 19.5 MB for both ABIs.

**The models are tied to this build.** A minimal runtime reads only ORT-format models and contains only the kernels (and types) listed in `scripts/onnxruntime/required_operators_and_types.config`, generated from these two models. Any model change means: run the script's `models` step, commit the regenerated config (the step stops if it differs), rebuild the runtime, then `install` and update the hashes in `verify.sh` and `app/src/test/resources/paddle/README.md` (which also keeps the source `.onnx` hashes and the conversion command).

**Rebuilding.** `scripts/build-onnxruntime.sh [WORK_DIR] [STEP ...]` (default work dir `build/onnxruntime`; about 30 minutes on 8 cores; `install` copies the results into the repo). It needs JDK 17 (the tree's Android Gradle Plugin 7.4.2 fails under JDK 21), the NDK above, and a Python 3.12 venv with pinned packages (in the script). The full commit hash is checked after fetching, whatever the remote.

**Provenance caveat.** `github.com/microsoft/onnxruntime` answered HTTP 404 from the build machine, so the source was fetched by full commit hash from the `intel/onnxruntime` fork (same fork network; the hash pins the content, and the stock AAR's build info names the same commit). Before a release, repeat the build from the official repository (the script's default remote) on a network that reaches it, and compare the outputs. Byte-identical rebuilds have not been tested. The committed AAR cannot be reproduced bit for bit: its zip entries carry the build time (2026-11-28 18:06), so its pinned SHA-256 is not a rebuild target; only its contents are. Compare a rebuild with `scripts/build-onnxruntime.sh WORK_DIR contents` (offline): it diffs the SHA-256 of every AAR entry (the four `.so` files, headers, manifest) and of every class in `classes.jar`. Since the RD round the `aar` step re-packs the AAR deterministically (sorted entries, fixed permissions, every date `SOURCE_DATE_EPOCH`), but the script has not been re-run since its edits; how the Java telemetry classes and provider are left out (no `-DtelemetryJavaSrcDir`/`-DtelemetryResourceDir` given to `build-android.gradle`) is set out in its header.

**Host checks.** `PaddleOrtEndToEndTest` runs the shipped `.ort` files through `OrtInference` on the desktop `onnxruntime:1.32.0` (a full build, not the app's runtime): CER and the exact text are the same as with the `.onnx` files. R1a ran a linux x86_64 build with the app's minimal configuration against the full runtime: largest output difference about 1e-4, identical text on 95 of 95 crops.

**Measured on the host only** (8-core x86-64, 4 threads; `PaddleOrtEndToEndTest`): an A4 page at 300 dpi takes about 1.6 to 1.9 s, a 12 MP page 1.8 to 3.4 s (detection always runs at 1600 px on the long side); the Java heap rises by about 75 to 80 MB during a page; the longest single uninterruptible model call was 0.3 to 0.65 s (once 1.5 s on a loaded machine). Character error rate on the synthetic pages: 0.0 (paragraphs), 0.012 (two columns), 0.001 (digits and punctuation).

**Never run on a device.** No phone or emulator was available: the minimal AAR's native libraries (neither the arm64-v8a nor the x86_64 build has run anywhere; arm64 numerics, including the KleidiAI kernels, are unverified), the asset memory-mapping (`AssetManager.openFd`), native memory use in `:engine` (not measured; ONNX Runtime's arena and the 22 MB detection input tensor come on top of the Java heap), speed on a phone CPU (expect several times slower than the host; the per-page limit `EngineLimits.ocrTotalMs` is 180 s), and the new instrumented case `OcrOnDeviceTest.enhancedEngineInTheEngineProcessFindsTheWords` have not run. R8 is off for release builds, so the added `-keep class ai.onnxruntime.**` rule is untested.

## Decisions the owner needs to make

1. Donation link: option A, B, C or D above.
2. Ship 1.0.0 now, or hold it for "organise pages".
3. Which features, in which order.
4. Scanning: accept the `CAMERA` permission, use the no-permission camera intent, or leave scanning out.
5. Whether "Drawn Signatures: Requirements Spec" is the spec for the signing feature.

## Sources

- Google Play Payments policy: https://support.google.com/googleplay/android-developer/answer/9858738
- Understanding Google Play's Payments policy (FAQ): https://support.google.com/googleplay/android-developer/answer/10281818
- US policy update (external links, alternative billing): https://support.google.com/googleplay/android-developer/answer/15582165
- AnkiDroid donation link rejection: https://github.com/ankidroid/Anki-Android/issues/21656
- Open-source apps removed over donation links (2019): https://news.ycombinator.com/item?id=21268389
- iLovePDF review summaries: https://appgrooves.com/android/com.ilovepdf.www/ilovepdf-pdf-editor-and-reader/ilovepdf/negative and https://www.g2.com/products/ilovepdf/reviews?qs=pros-and-cons
- ABBYY survey on PDF use: https://pdf.abbyy.com/blog/who-uses-pdf-and-why/
- Adobe mobile research: https://www.adobe.com/acrobat/resources/mobile-tech-troubles-research.html
- Offline, no-subscription competitors: https://play.google.com/store/apps/details?id=com.noadspdf and https://f-droid.org/en/packages/org.fossify.documents/
