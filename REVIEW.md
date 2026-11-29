# Release review — PaperPixel 1.0.0 (FQ)

Reviewed main at `2481a84` ("Merge FO"). Artifacts under test: `dist/release/app.venkat.paperpixel-1.0.0.apk` (31,884,298 B) and `.aab` (20,584,254 B), built from main. The AAB's `version-control-info.textproto` records revision `2481a84`. Nothing was rebuilt and `scripts/release.sh` was not run.

**Verdict: ready to upload: yes, with caveats.** The signed release APK ran real MuPDF work on an Android 14 emulator. Merge and Images to PDF both produced valid PDFs, checked on the host. There were no crashes during the session, and the static release checks all pass. Caveats: Compress and Add images were not run on the release build; the open findings below remain (none blocks upload); and an uncaught `ActivityNotFoundException` crashes the app on a device with no document picker (R1).

### On-device results (release APK, signed)
The ATD image `pdfutils-smoke` (Android 12) booted and launched the app, but it has no DocumentsUI. Tapping "Add PDFs" there crashed the app (R1, `scratchpad/fq/atd_picker_crash.log`). So all steps below were run on **`pdfutils-shots` (Android 14, google_apis, x86_64)**, booted headless the way `release-smoke.sh` does (`sg kvm`, port 5584, same flags). Screenshots are in the session scratchpad `fq/`. The emulator was shut down afterwards, and no qemu process remained.

| Step | Result | Evidence |
|---|---|---|
| Install signed APK | OK, `primaryCpuAbi=x86_64`, versionName 1.0.0, `pkgFlags=[HAS_CODE ALLOW_CLEAR_USER_DATA]` (no DEBUGGABLE) | `adb install`, `dumpsys package` |
| Test inputs | Host-generated `alpha_2p.pdf` (2 pages), `beta_3p.pdf` (3 pages), `photo_one.jpg` and `photo_two.png` (1600×1200), pushed to `/sdcard/Download/` and media-scanned | `content query` listed all four |
| (a) Merge alpha + beta → Save as `merged.pdf` | **Pass.** UI showed "5 pages · 1.2 KB", then "Saved". The pulled file is `%PDF-1.7`, 1,233 B, `/Count 5`, five page objects, page texts in order Alpha 1–2 then Beta 1–3 | `03_merge_done.png`, `05_merge_saved.png`, host check of the inflated streams |
| MuPDF loaded in the release process | **Pass.** `/proc/<pid>/maps` has an `r-xp` mapping of `base.apk` at offset `0x12fc000`, which is exactly where zipalign puts `lib/x86_64/libmupdf_java.so`. The library is loaded straight from the APK (`extractNativeLibs=false`), so the maps line names `base.apk`, not the `.so` | `adb root` and maps; `zipalign -c -P 16 -v` offsets |
| logcat after all steps | **Clean**: 0 matches for `FATAL`/`Fatal signal`/`UnsatisfiedLinkError`; crash buffer empty | `fq/shots_session.log` |
| (b) Images to PDF, photo_one.jpg, **High** compression → Save | **Pass.** "1 page · 160.3 KB", then "Saved" as `images (1).pdf` (an `images.pdf` from an earlier session already existed on the AVD). Pulled: valid PDF, `/Count 1`, one image of `/Width 1000 /Height 750` (downscaled from 1600×1200 as promised) | `07b_high_selected.png`, host check |
| (c) Compress, (d) Add images | **Not run** (turn budget) | — |
| Recent files on home | **Pass.** Lists `images (1).pdf` (Images to PDF · 160.3 KB · Just now) and `merged.pdf` (Merge PDFs · 1.2 KB · 2 min ago) | `08_home_recents.png` |
| About | **Pass.** "PaperPixel", "Version 1.0.0", AGPL text, MuPDF credit, source `https://github.com/chennakrishnaa/pdf-utils` | `09_about.png`, uiautomator dump |
| AGPL licence screen | Opens and scrolls (reached "1. Source Code.") | `10_agpl_scrolled.png` |
| Open-source licences screen | Opens (header names PaperPixel), scrolls (reached the hyphenation-pattern licences) | `11_notices_scrolled.png` |
| Requested permissions | **None**: `dumpsys package … \| grep -A3 "requested permissions"` prints nothing | — |
| `run-as app.venkat.paperpixel` | **Fails** as expected: `package not debuggable` | — |

### Static release checks
| Check | Result |
|---|---|
| Badging | `app.venkat.paperpixel`, versionCode 1, versionName 1.0.0, label `PaperPixel`, minSdk 26, **targetSdk 36**, compileSdk 37, launcher `MainActivity` |
| Permissions (`aapt2 dump permissions`) | none |
| Manifest (`apkanalyzer manifest print`) | no `debuggable`, no `testOnly`, `allowBackup=false` (plus `fullBackupContent`/`dataExtractionRules`), `usesCleartextTraffic=false`. Only `MainActivity` is exported; the androidx-startup provider has `exported=false`. No services or receivers |
| Signature (`apksigner verify --print-certs`) | Verifies; v2 **true**, v3 **true**, v1 false (fine at minSdk 26). One signer, `CN=PaperPixel, O=venkat.app`, RSA 4096, SHA-256 `f940420d…f13f895`, **matches** |
| AAB signature (`jarsigner -verify`, `keytool -printcert -jarfile`) | "jar verified", the same certificate SHA-256 (this is the upload key) |
| Native libs | `arm64-v8a` and `x86_64` only (no 32-bit); `libmupdf_java.so` and `libandroidx.graphics.path.so`; stored uncompressed |
| 16 KB pages | `zipalign -c -P 16` passes; every ELF `LOAD` segment is aligned to `0x4000` |
| AAB `base/manifest` | Read with `strings` on the proto (bundletool not used): the same package, version 1.0.0, components and `allowBackup` |
| AAB stray files | None: only dex/res/lib, `assets/LICENSE` and `THIRD_PARTY_NOTICES.md`, AndroidX/Kotlin metadata, baseline profile, `version-control-info.textproto` (a commit SHA only). No keystore, no `.properties` beyond AGP's `app-metadata.properties`, no fixtures |
| Secrets in git | `git ls-files`: no `.jks`/`.keystore`/`.p12`/`keystore.properties`; the only tracked `.properties` files are `gradle.properties` and the wrapper's. `.gitignore` covers `keystore.properties`, `*.jks`, `*.keystore`, `*.p12` and `dist/release/` (confirmed with `git check-ignore -v`) |
| Signing values logged? | `app/build.gradle.kts` only reads them into `signingConfigs`. The one message (`GradleException`) lists the *names* of missing keys, never values. No `println`/logger |
| Old identity | `git grep` finds no `com.offlinepdf`, `PDF Utils`, `example.invalid` or `0.1.0` (outside REVIEW.md). APK `aapt2 dump strings`/`resources` and the dex: 0 hits |
| Notices | `THIRD_PARTY_NOTICES.md` is byte-identical to its asset copy, inside the APK and inside the AAB. `assets/LICENSE` is identical to the repo `LICENSE`. The notice text names PaperPixel and `https://github.com/chennakrishnaa/pdf-utils`; the APK string table holds the same URL |
| Play facts | targetSdk 36. AAB 20.6 MB (the universal APK is 31.9 MB; R8 is off). Play App Signing will re-sign with Google's app-signing key, so the delivered certificate will **not** be `f940420d…`; keep this upload key safe. Nothing in the manifest needs a Play declaration: no permissions, no foreground services, no `QUERY_ALL_PACKAGES`, no accessibility, no ads ID |

### Status of earlier findings for a public release
- **B1: Fixed, verified.** The About screen and the string table show `https://github.com/chennakrishnaa/pdf-utils`; `example.invalid` appears nowhere.
- **M6: Fixed, verified.** An Open-source licences screen shows `THIRD_PARTY_NOTICES.md`; the asset copies are identical; it opens and scrolls on the device. The completeness of the notice content was not re-audited in this round (FO's work).
- **N3** (save cleanup on cloud providers; overwrite-then-fail loses the old file): stands; not exercised on a real provider. Worth a release note, not a blocker.
- **N4** (serial, all-or-nothing estimates): stands. One 1600×1200 JPEG estimated instantly; 50 photos not tried.
- **N5** (large PNG raw stream on the Java heap): stands; an OOM risk on big PNGs, not measured on a device.
- **N6–N10** (JPEG walker and metadata residuals for non-conforming files): stand, Low; only odd or damaged files are affected.
- **M3** (inputs and options lost on process death): stands; mild UX loss.
- **M5** (normalizer pass-through skips the size cap): stands; overlaps N5.
- **L11–L19**: stand, cosmetic or robustness only. L17 (dead icons) and L18 (border contrast) are polish.

### New findings (most severe first)
| # | Sev | Where | What is wrong | Failure scenario | Confidence |
|---|---|---|---|---|---|
| R1 | Low | `ui/components/Pickers.kt:37` (`many.launch`/`single.launch`); likewise `:73` (CreateDocument) | Launching `OPEN_DOCUMENT` / `CREATE_DOCUMENT` is not guarded. With no handler, `ActivityNotFoundException` is thrown on the main thread and the app dies. `HomeScreen`/`AboutScreen` catch it for their own intents; the pickers do not. | **This is an app robustness bug that the emulator image exposed.** `pdfutils-smoke` is an ATD image without DocumentsUI (`com.android.fakesystemapp` home). Tapping Add PDFs gave `FATAL EXCEPTION … No Activity found to handle Intent { act=android.intent.action.OPEN_DOCUMENT }` (`atd_picker_crash.log`). On a normal Play phone DocumentsUI is always present, so users are unlikely to hit this. It can happen where DocumentsUI is disabled or missing (some kiosk/managed devices, TV/Wear-like builds). Fix: catch it and show "No file picker available". | Confirmed by running (ATD image) |
| R2 | Low (cosmetic) | Images to PDF / Add images item names | With the Android 14 photo picker, the image row shows the media id (`1000000026.jpg`) instead of `photo_one.jpg`. The picker's provider exposes that display name. | The user cannot tell picked photos apart by name in the list. | Confirmed by running |
| R3 | Info | `app/build.gradle.kts` `isMinifyEnabled = false` | R8 shrinking is off, so the universal APK is 31.9 MB and the AAB 20.6 MB (the native MuPDF libs dominate; dex is unshrunk). | Bigger download only. Enabling R8 needs keep rules for the MuPDF JNI classes and a re-test, so not for 1.0.0. | Confirmed by reading |
| R4 | Info | AAB `META-INF/version-control-info.textproto` | AGP embeds the commit SHA (`2481a84`). `local_root_path` is the `$PROJECT_DIR` placeholder, so no host path leaks. | None, since the source is public. | Confirmed by reading |

### Not proven
- Compress PDF and Add images on the **release** build (only Merge and Images to PDF ran). MuPDF native code is proven loaded and working, but those two code paths were not exercised under release.
- Medium/Low compression output. For this 1600 px JPEG the estimate at Low and Medium equalled Original (332.9 KB); I ran High instead. I did not check whether Medium re-encodes or keeps the original bytes.
- Real arm64 hardware: only the x86_64 library ran. The arm64 library was checked statically only (present, 16 KB aligned).
- Android 12 behaviour of the release build beyond launch: the ATD image could not drive pickers (R1).
- AAB → device install via bundletool / Play: not done (no network, no bundletool run). AAB manifest checked through proto strings only.
- Real cloud providers (N3), large inputs (N4/N5), process death (M3).
- Note: the `pdfutils-shots` AVD also has an old "PDF Utils" app installed from earlier sessions. It is a different package, not in this APK, and does not affect the result.

---

# Independent review, round 2 (FH)

Reviewed commit `1f242ad` (main), compared with `7c23a9c` (the build the owner tested). Follow-up: the N1 fix and the new on-device tests were re-checked at `26ec5db`. Second follow-up (FK): the N2b fix (metadata stripping) was re-checked at `9f50538` ("Merge FJ"), diff `e9cd787..9f50538`.

## Verdict
1. **Private trial: yes.** The security posture still holds on both APKs: no permissions, only `MainActivity` exported, backups off, and no network code. H1, H2, M1 and M2 are fixed. N1 (valid photos with trailing data rejected) is fixed at `26ec5db`, and the trailing-data part of N2 with it.
2. **Remaining Mediums:** N2b is fixed at `9f50538`: EXIF/GPS, XMP, MPF, IPTC and comments are stripped from conforming JPEG headers at every quality level, losslessly, with orientation unchanged. Three Low residuals remain for non-conforming layouts (N7, N8, N9). Save cleanup on real providers is not proven (N3). Estimates are slow, and one failure blanks them all (N4). Large PNGs are copied onto the Java heap (N5).
3. **Wider distribution: still no.** B1 (placeholder AGPL source URL) and M6 (third-party notices) are not addressed, and the release build is unsigned and has never run. On-device coverage is now 16 instrumented tests plus one manual end-to-end run on an Android 14 emulator.

## Commands run
| Command | Outcome |
|---|---|
| `git merge --ff-only main` | First run: `7c23a9c` → `1f242ad`. Follow-up: → `26ec5db`. Both times HEAD equalled `main`. |
| `./scripts/verify.sh` (once per commit) | **VERIFY OK**, exit 0, at `1f242ad` and again at `26ec5db`. Build, unit tests, lint and the APK checks passed. |
| Unit test results (`app/build/test-results/testDebugUnitTest`) | **298 tests, 0 failures, 0 errors** at `26ec5db` (290 at `1f242ad`; round 1 had 185). |
| `aapt2 dump permissions`, debug and release | Only `package: com.offlinepdf.utils`. No `uses-permission`. |
| `apkanalyzer manifest print`, debug and release | `MainActivity` is the only exported component. The only provider is `InitializationProvider`, with `exported="false"`. `allowBackup="false"`, `usesCleartextTraffic="false"`. `fullBackupContent` and `dataExtractionRules` exclude every domain, including `sharedpref`, so the new recent-files preferences are not backed up. Nothing new was merged in. |
| Native libs | `libmupdf_java.so` and `libandroidx.graphics.path.so`, for arm64-v8a and x86_64 only. Unchanged. |
| Greps over `app/src/main` | No `java.net`, `Socket`, `okhttp`, `WebView`, `FileProvider`, `ProcessBuilder`, `Log.*`, `println`, `printStackTrace`, world-readable modes or external storage. `takePersistableUriPermission` and `releasePersistableUriPermission` appear only in `core/RecentFiles.kt:60,114`. |
| First probe at `1f242ad` (real MuPDF; created, run, deleted) | Controls: the plain JPEG and the JPEG plus a 1 KiB trailer were accepted. Rejected: a JPEG plus 70 KiB of padding, a JPEG plus 1 MB of random bytes, and a PNG plus 70 KiB of trailing data. The old 64 KiB tail check rejected them (N1). A JPEG plus 100 KiB ending in `FF D9` was accepted, and its trailer was embedded: the output grew by 102,401 bytes (N2a). |
| Follow-up probe at `26ec5db` (real MuPDF; created, run, deleted) | **Accepted, trailer not embedded:** JPEG + 70 KiB padding, JPEG + 1 MB random bytes, and PNG + 70 KiB trailer. Each gave output identical in size to the plain image (1,006,513 and 169,936 bytes), and the estimate's `original` equals the image length without the trailer. JPEG + 1 MB at High: 86,211 bytes. A 6000×4000 JPEG (22 MB) plus an 8 MB trailer was accepted and trimmed; walking the 22 MB took 60 ms. **Rejected:** truncation to 90 % and to length − 3; `FF D8` alone; `FF D8 FF D9`, where the walker returns 4 and MuPDF has no pixels; an APP1 length running past EOF; segment lengths 0 and 1; a non-image starting `FF D8 FF`; a PNG whose first chunk length is `0xFFFFFFFF`; a PNG cut by 20 bytes. **Accepted, wrongly:** the first half of a JPEG followed by a complete small JPEG (N6). |
| Contrast, computed from `ui/theme/Theme.kt` | Light: onSurface/surface 16.3, onSurfaceVariant/surfaceContainerLow 8.4, onPrimaryContainer/primaryContainer 7.2, onPrimary/primary 6.4, primary text on the selected ChoiceCard fill 5.5. Dark: 14.4, 10.0, 7.2, 7.7, 7.8. All text pairs pass AA. Unselected-card border (outlineVariant on surfaceContainerLow): 1.54 light, 1.84 dark (L18). |
| FK, at `9f50538`: `./gradlew testDebugUnitTest --tests` for `JpegMetadataTest` and `ImagePagesTest` | 12 + 21 tests, 0 failures. `verify.sh`, lint and the emulator were **not** run at `9f50538`, because another build and an emulator were running on this machine. |
| FK probe at `9f50538` (real MuPDF, plain JUnit; JPEGs built with `javax.imageio` plus my own TIFF/EXIF writer, independent of `Fixtures`; created, run, deleted) | 7 probe tests, all assertions passed. Findings N7 to N9 come from the print-outs. **(1)** EXIF APP1 (II and MM: IFD0 with Make, Model, Orientation 6 and a GPS pointer; GPS IFD with lat/long rationals; IFD1 thumbnail JPEG with its own COM), XMP APP1, MPF APP2, plus a trailer holding a second JPEG. At Original/Low/Medium/High and through `appendImages`, none of the planted strings or the 24-byte GPS rational block appear in the PDF (raw file plus every stream, raw and decoded). At Original the embedded stream is **byte-identical** to the ImageIO JPEG before insertion. The page is 80×120, upright, and the estimate's `original` equals that length (1336). **(2)** Two `ICC_PROFILE` chunks (sRGB, 6876 B) interleaved with EXIF, XMP and MPF, plus Adobe APP14: the embedded stream equals base + ICC1 + ICC2 + Adobe in order, and the render is pixel-identical to the ICC-only file. **(3)** Progressive (SOF2) and DRI with 8 RSTn types, with fill bytes before DQT, before the first RST and before the stripped APP1: accepted; embedded stream = base including its fill bytes; render pixel-identical to the unstripped file. **(4)** Segment length 0 and 1, APP1 running past EOF, SOI+EXIF+EOI only, a full header with no SOS, and metadata with no EOI: each gives `Err(UnsupportedImage)` and an estimate `Err`, no output file, 0–1 ms. Zero-length APP0/1/2/14 and COM: accepted, embedded == base. 130 metadata segments (8.4 MB): accepted in 84 ms, no leak, embedded == base. Metadata after the first SOS: **leaks (N7)**. Non-marker bytes between header segments: **leak (N8)**. JFIF APP0 thumbnail bytes: **kept (N9)**; JFXX dropped. Truncated JPEG + a JPEG with EXIF: accepted, **EXIF, GPS and thumbnail all leak** (N6, now also a privacy issue). **(5)** Orientation 1–8 × II/MM × with and without JFIF APP0 × {Original, Low}, plus `appendImages` into a 300×300 page: 96 cases, all upright, with the right page size. The corner colours match what the pre-change code produced (MuPDF orientation of the unmodified file, for example EXIF 6 → code 4). **(7)** PNG with `tEXt`, `eXIf` and `iTXt`: nothing leaks (pixels are re-encoded). PDF info: the only document metadata is `Producer(MuPDF 1.28.5)` (placed inside the Catalog) and the `% Written by MuPDF 1.28.5` comment. No dates, Creator, `/ID` or XMP. `appendImages` keeps the host PDF's own info. |
| `scripts/emulator-smoke.sh` | **Not run by me**, as instructed. The conductor reports SMOKE OK at `26ec5db` with 16 instrumented tests. 5 are new in `EngineOnDeviceTest`: High compression vs none, `estimateImage`, an owner-password merge, a truncated JPEG, and failed-save cleanup. The conductor also reports one manual run of the real photo picker, estimates, create-document dialog, save and Recent files on an Android 14 emulator (Medium estimate 169.3 KB, actual 169.4 KB). I did not observe that run. |

## Status of previous findings
| # | Status | Evidence |
|---|---|---|
| B1 | **Not addressed** | `res/values/strings.xml:53` is still `https://example.invalid/pdf-utils-source`. |
| H1 | **Fixed, host-tested** (one on-device test) | `core/PdfJobs.kt:254-283`: once the destination has been opened, any failure or cancel deletes it; before that, it is deleted only if empty. `core/JobViewModel.kt:140-178`: new `Saving` state, the save runs in `processScope`, and `reset`, `cancel` and `startJob` are ignored while saving. Tests: `PdfJobsTest.failureMidWriteDeletesDestinationKeepsOutputAndRetryWorks`, `closeFailureCountsAsFailedSave`, `failureBeforeOpeningKeepsNonEmptyExistingDestination`; `JobViewModelTest.savingStateIgnoresResetStartCancelAndSave`, `clearingDuringSaveStillCompletesTheFile`. These run under Robolectric with `file:` or fake streams. On device: `EngineOnDeviceTest.failedSaveRemovesEmptyDestination` covers only the failure before opening, with a `file:` Uri. `DocumentsContract.deleteDocument` has never run against a real provider. Residual risk: N3. |
| H2 | **Fixed** | `engine/PdfInputs.kt:41,59-72` rejects the file when MuPDF has a crypt handler or the trailer has `/Encrypt`. Proven with real MuPDF: `PdfInputsTest.ownerPasswordOnlyIsEncrypted`, `CompressOpTest.ownerPasswordOnly_isErrEncrypted_noOutput`, `MergeOpTest.ownerPasswordOnlyInputIsEncryptedAndLeavesNoOutput`, `AppendImagesOpTest.ownerPasswordOnlyPdfIsEncryptedAndLeavesNoOutput`. On device: `EngineOnDeviceTest.ownerPasswordPdfMergeFailsWithEncrypted`. Only one fixture type is covered (`Fixtures.ownerPasswordPdf`); RC4 and AES-128 owner-only files are not tested. |
| M1 | **Fixed** (minor residual, L12) | `invalidateResult()` (`JobViewModel.kt:232-243`) is called on every add, remove, move, choose, level, page-size and quality change in all four ViewModels. Asynchronous adds call it after `describe` completes. Tests use the Robolectric fake: `*ScreenTest.changing…DiscardsReadyResult`, `JobViewModelTest.invalidateResultFrom*`. |
| M2 | **Fixed** | `ui/components/ToolScaffold.kt:60-109` adds a `BackHandler` plus a dialog, with `rememberSaveable` so it survives rotation. `hasUnsavedWork()` covers Running, ReadyToSave and Saving (`JobPanel.kt:62`). All four screens pass it. Tests: `ComponentsTest.toolScaffoldConfirmVia*`, `*ScreenTest.backWithResultAsksBeforeLeaving`. The dialog text is wrong during Saving (L11). |
| M3 | **Partly fixed** | If the process dies while the save dialog is open, the empty destination is now deleted and "result no longer available" is shown (`JobViewModel.kt:144-153`; `JobViewModelTest.saveWithoutPendingOutputDeletesDestinationAndExplains`). Picked inputs, options and quality are still lost: no ViewModel uses `SavedStateHandle`. |
| M4 | **Fixed** (at `26ec5db`; N6 is a minor gap) | The structural walkers `jpegEnd` and `pngEnd` (`engine/ImagePages.kt:161-205`) reject truncated files, including a truncation past an EXIF thumbnail's own end marker (`ImagePagesTest.truncatedJpegWithExifThumbnailIsRejected`). Real MuPDF on the host. Also run on a device: `EngineOnDeviceTest.truncatedJpegFailsWithUnsupportedImage`. |
| M5 | **Not addressed, slightly worse** | The ImageNormalizer pass-through still skips the size cap. New this round: `ImagePages.savedStreamSize` (`ImagePages.kt:272`) copies each PNG's raw pixels onto the Java heap through `readRawStream()`, for every estimate and for every compressed job image (N5). |
| M6 | **Not addressed** | The About screen is unchanged. The new vector icons look like Material Symbols path data, which is Apache-2.0 and needs a notice (plausible). |
| L1–L10 | **Not addressed** | None of the files involved changed this round. `CompressOpTest` only gained an owner-password test, so L6 and L7 remain. |

## New findings (most severe first)
| # | Sev | Where | What is wrong | Failure scenario | Confidence |
|---|---|---|---|---|---|
| N1 | ~~High~~ **Fixed at `26ec5db`** | `engine/ImagePages.kt:60-90,161-205` | Was: valid JPEG/PNG files with more than 64 KiB after the end marker (motion photos) were rejected. Now a streaming marker walk (JPEG) or chunk walk (PNG) finds the real end of the image. Data after it is accepted, and MuPDF only ever sees bytes `[0, imageEnd)` (`Image(readPrefix(...))`, line 79). | Evidence: my follow-up probe (see Commands run), plus `ImagePagesTest.jpegWithLongTrailerIsAcceptedAndTrailerNotEmbedded`, `pngWithLongTrailerIsAcceptedAndTrailerNotEmbedded`, `motionPhotoTrailerIsAcceptedNotEmbeddedAndNotEstimated`, `exifOrientation6WithTrailerIsUpright`, `walkerHandlesRestartsFillStuffingAndMultipleScans`. Real motion-photo files from a phone are still untested. | Confirmed by running |
| N2a | ~~Medium~~ **Fixed at `26ec5db`** | `engine/ImagePages.kt:247-249` | Was: data after the end-of-image marker was embedded in the PDF. Now the JPEG is trimmed at its end marker before embedding, and the estimate's `original` is `imageEnd`. | Probe: 1 MB trailer → output identical to the plain image's. | Confirmed by running |
| N2b | ~~Medium~~ **Fixed at `9f50538`** (residuals N7–N9, and N6) | `engine/ImagePages.kt:69-109,244-305` | Now, before the first SOS, `jpegScan` drops APP1, non-ICC APP2, APP3–13, non-Adobe APP14, APP15, non-JFIF APP0 and COM. The kept bytes are copied once (`readKept`) and the orientation comes from the original header. Independently verified by the FK probe (see Commands run): byte-exact output, multi-chunk ICC kept in order, progressive and restart files, hostile lengths, 96 orientation cases, all levels and Add images. Was: at Original quality the JPEG is still embedded byte for byte up to its end marker. That includes the APPn segments: EXIF with GPS location, device model and time, plus the thumbnail and XMP. | A user shares a PDF of receipts made from phone photos; it carries the home location of every photo. Low/Medium/High re-encode the image and drop the metadata. | Confirmed by reading |
| N3 | Medium | `core/PdfJobs.kt:276,290-300` | Cleanup after a failed save is best effort: `deleteDocument` failures are swallowed. Some providers refuse deletion or are not document Uris (`isDocumentUri` false, which means no delete at all). The user gets the same "Could not save the file there" message. Separately, if the user picked an existing file to overwrite, it has already been truncated by `"wt"` and is then deleted. | A save to a cloud provider fails mid-copy and the provider refuses delete. A truncated PDF stays at the destination and the user is not warned. Overwriting `report.pdf` with a save that then fails loses the old `report.pdf` entirely. | Confirmed by reading. Real providers were not tested. |
| N4 | Medium | `feature/imagestopdf/ImagesToPdfViewModel.kt:59-63,217-244`; `core/PdfJobs.kt:194-211` | Estimates run serially: each image is copied, decoded and JPEG-encoded at three levels. Totals appear only when every image has finished, and one failure hides all of them. The engine call is not interruptible, so Run waits for the estimate in progress. Nothing bounds the work or skips duplicates. | With 50 camera photos, the cards show "Estimating…" for a long time (not measured), the CPU runs continuously, and each tap on Run waits for the image currently being estimated. A transient `Io` or `OutOfMemory` on one image leaves "—" on every card until that image is removed. | Plausible (timing not measured) |
| N5 | Medium | `engine/ImagePages.kt:247-289,323` | `originalEmbeddedSize` adds the image to a scratch document and copies its uncompressed raw stream onto the Java heap to deflate it. This happens for every PNG estimate and for every PNG in a compressed job. A 24 MP RGBA PNG needs about 96 MB of heap. Also new: when an image has a trailer, `readPrefix` holds the whole image on the Java heap while MuPDF copies it. | A large screenshot or scanned PNG gives `OutOfMemory`, so the estimate fails (N4) or the job fails with a generic error, at a quality level that should have made the file smaller. | Plausible |
| N6 | Low | `engine/ImagePages.kt:167,174` | The walker resyncs on any byte and treats a second `FF D8` as a standalone marker. A truncated JPEG followed by any complete JPEG is therefore accepted: the walk ends at the second image's end marker. MuPDF then decodes the damaged first image. | Probe: the first half of a 4 MB JPEG plus a 64×64 JPEG → `Ok`, 2 MB page with a partly broken image. This needs a damaged file with a second image after it (for example a botched concatenation or resumed download), not plain truncation, which is still rejected. **FK at `9f50538`:** this is now also a privacy gap. The second JPEG's EXIF sits after the first SOS, so it is not stripped: the probe found Make, Model, the GPS rationals and the thumbnail all in the PDF. | Confirmed by running |
| N7 | Low | `engine/ImagePages.kt:269` (`scanStart < 0 &&`) | APPn and COM segments after the first SOS are not classified, so they are embedded unchanged. This is by design ("bytes from the first SOS on are unchanged"), but it is a legal layout: libjpeg skips APPn between progressive scans, and MuPDF renders the file. | An editor or tool that writes an APP1/COM between scans (uncommon; not seen from phone cameras) ships its content. Probe: EXIF APP1 + COM inserted before the 2nd SOS of a progressive JPEG → `Ok`, `PROBEMAKE`, XMP text and `Exif\0\0` all present in the PDF. The new Original-quality string promises that location and camera details are removed, which is not true for these files. | Confirmed by running |
| N8 | Low | `engine/ImagePages.kt:253` | Non-marker bytes between header segments are skipped by the walker as "garbage", never dropped, so they are embedded. libjpeg only warns ("Corrupt JPEG data: N extraneous bytes before marker"). | A file with padding or text between segments (for example from a buggy metadata editor) keeps those bytes in the PDF. Probe: 34 ASCII bytes after the JFIF APP0, and again after an EXIF APP1 → `Ok`, the text is in the PDF (the EXIF itself was dropped). Fix: drop non-FF bytes outside a scan, or reject them. | Confirmed by running |
| N9 | Low | `engine/ImagePages.kt:296` | A JFIF APP0 is kept whole, including the optional uncompressed RGB thumbnail (Xthumb×Ythumb) and any bytes after the 14-byte JFIF header. Only the `JFIF\0` prefix is checked. | A JFIF thumbnail is a small copy of the same picture. That is not location data, but it is not the picture the user sees if an editor cropped the image and left the old thumbnail. Probe: bytes after the JFIF header were present in the PDF. Fix: rewrite APP0 as a bare 16-byte JFIF header (thumbnail 0×0). | Confirmed by running |
| N10 | Low | `engine/ImagePages.kt:80,93` (`Format.OTHER` → `Image(path)`); MuPDF `source/pdf/pdf-image.c:604` | Formats other than JPEG and PNG are not structurally checked or stripped. MuPDF embeds a JPX (JPEG 2000) compressed buffer as is (`case FZ_IMAGE_JPX`), including its XML and UUID boxes (EXIF/XMP). In the app this is unreachable: `core/ImageNormalizer.sniff` passes only the JPEG and PNG magic bytes, whatever the file name, and transcodes everything else (JPX, GIF, TIFF, BMP, HEIC, WebP) through `Bitmap.compress`, which writes no EXIF. | Only a future caller that passes files to `PdfEngine.imagesToPdf` or `appendImages` without the normalizer. Defence in depth: reject `Format.OTHER` in `open`, or route it through the re-encode. | Confirmed by reading (MuPDF source and the normalizer); not run |
| N5 (update) | — | `engine/ImagePages.kt:91,143` | Wider than reported: nearly every camera JPEG carries EXIF, so nearly every photo at every level now takes the in-memory path (`readKept`: one Java-heap copy of the stripped image). `Image(byte[])` then makes a native copy (`platform/java/jni/image.c:95`, `fz_new_buffer_from_copied_data`), so the peak is the Java array plus the native buffer, and with GetByteArrayElements possibly one more on a JVM. `jpegOrientation` adds two transient copies of the header (`readPrefix`, then `head + EOI`), which is at most a few MB even with maximal metadata (8.4 MB probe: 84 ms). One image at a time; all MuPDF objects are destroyed on every path, including the probe `Image` in `finally` and `img` when the size check fails. | A 20–30 MB JPEG costs about 20–30 MB of transient heap per image, which is acceptable on current devices but adds to the M5/N5 pressure. | Confirmed by reading; Android heap not measured |
| L11 | Low | `core/JobViewModel.kt:169-170`; `res/values/strings_core.xml:13` | While saving, the leave dialog says the unsaved result "will be lost", but the save actually continues. If that save then fails after the user has left, the output is discarded with no message. | The user leaves during a slow save and is never told the save failed. | Confirmed by reading |
| L12 | Low | `feature/merge/MergeViewModel.kt:44-49`, likewise `CompressViewModel.kt:146-151`, `AddImagesViewModel.kt:278-295`, `ImagesToPdfViewModel.kt:131-133` | If a job or save starts while `describe` is still running, the picked files are dropped silently. | Files picked from a slow provider disappear if Run is tapped meanwhile. | Confirmed by reading |
| L13 | Low | `ui/home/HomeViewModel.kt` `shareIntent` | Share does not check whether the document still exists. Open does. | The share target receives a dead Uri. | Confirmed by reading |
| L14 | Low | `core/RecentFiles.kt:121-134` | Persisted grants are never reconciled with `persistedUriPermissions`. If the preferences are corrupt or a commit fails, grants stay held with no entry left to release them. | Leaked read grants accumulate. The 20-entry cap keeps this far below the platform limit. | Confirmed by reading |
| L15 | Low | `core/RecentFiles.kt:106-110` | `isAvailable` opens the document to test it. | On a cloud provider, tapping a recent entry may trigger a download before the viewer opens. It runs on IO, so the UI does not freeze. | Plausible |
| L16 | Low | `core/RecentFiles.kt:59-63` | If the provider refuses a persistable grant, the entry is still recorded. | After a restart the entry is listed, and tapping it shows "unavailable" and removes it. | Confirmed by reading |
| L17 | Low | `ui/components/AppIcons.kt` (`delete`, `open`); `res/drawable/ic_delete.xml`, `ic_open.xml` | Dead icons and resources. | None. | Confirmed by reading |
| L18 | Low | `ui/components/Common.kt:141` | The unselected ChoiceCard border has 1.54:1 contrast in light mode and 1.84:1 in dark, below 3:1 for non-text UI. The selection indicator still differs. | Low-vision users may not see the card boundaries. | Confirmed by computing |
| L19 | Low | Tests | `estimateMatchesRealOutput` allows 5 %. `RecentFilesStoreTest.shareIntentContents` does not assert that no write flag is set (by reading, none is set). The 100-byte-trailer gap is closed by the N1 tests. | Regressions in these areas pass. | Confirmed by reading |

Checked and found correct:
- **Recent-files intents and actions:** `viewIntent` and `shareIntent` grant read access only, `clipData` is set on the share intent, and `createChooser` propagates it. "Clear" and "Remove" only edit the list and release grants; they never delete documents, and Clear asks for confirmation. Saving the same Uri twice moves its entry to the top without duplicating it.
- **Recent-files storage:** the store holds only Uri, name, size, time and tool id, in private preferences excluded from backup. Store access from `HomeViewModel` and `JobViewModel` runs on `Dispatchers.IO`. Corrupt JSON gives an empty list.
- **MuPDF object lifetimes:** `encodeJpeg` and `estimate` destroy every `Pixmap`, `DrawDevice`, `Buffer`, `Image` and `PDFObject`, and the colour-space singletons are never destroyed.
- **Estimates:** they run on the single engine dispatcher and delete their job directory in `finally`.
- **Image compression:** the "never larger" rule holds at the image level, and EXIF 6 stays upright at every level.
- **JPEG walker:** it streams through a 64 KiB buffer (a 22 MB file walks in 60 ms). Segment lengths below 2, lengths that run past EOF, and PNG chunks that run past EOF all give `null`. The "resync on non-FF" rule cannot accept a plainly truncated file, because a truncated walk never reaches an end marker.
- **Icon buttons:** they are 48 dp and have content descriptions.

## Proven vs not proven
| Feature | Proven with real MuPDF (host, and the device where noted) | Only with Robolectric and `FakePdfEngine` | Not tested |
|---|---|---|---|
| Images to PDF quality and estimates (new) | Each level shrinks the output, caps the long edge and keeps page sizes; no upscaling; alpha flattened onto white; gray stays gray; EXIF 6; estimate within 5 % of the real output; bad or truncated images give `UnsupportedImage`; synthetic trailers accepted and not embedded. **On device (x86_64 emulator):** `imagesToPdf_highCompressionIsSmallerWithSamePageSizes`, `estimateImage_levelsDecreaseAndJobsEmpty`. Conductor-reported manual run on Android 14 (real photo picker): Medium estimate 169.3 KB, actual 169.4 KB. | Quality cards, Estimating/totals/"—", pause and resume around a job, invalidation | Metadata stripping on real phone photos or on a device (host only, synthetic files); CMYK JPEG, 16-bit or huge PNG (N5), many images (N4), real motion photos, ARM, state restoration |
| Recent files (new) | — | Store add/cap/remove/clear/persist/corrupt data; home rows; open, share and remove; clear confirmation; recording after a save. Conductor-reported: a save appeared in Recent files during the manual Android 14 run. | Real persistable grants across a restart, a revoked grant, cloud providers, a deleted or moved document on a real device |
| Restyle (new) | — | Component semantics (`StyledComponentsTest`), JobPanel states, dark theme for Failed | TalkBack, font scaling, small screens and long names, visual review (beyond the manual run) |
| Save robustness (H1/M3) | On device: `failedSaveRemovesEmptyDestination`. This covers only the failure before opening, with a `file:` Uri, so `deleteDocument` is not exercised. | All paths, with `file:` Uris and fake streams | A real SAF provider's `deleteDocument` after a mid-copy failure, process death on a device |
| H2, M4 | Yes (see the status table). On device: `ownerPasswordPdfMergeFailsWithEncrypted`, `truncatedJpegFailsWithUnsupportedImage`. | — | Other encryption types; real camera files |

Never exercised by an automated test: real system pickers and the create-document flow. The conductor drove these by hand once on an Android 14 emulator; I did not observe it. Also never exercised: the release build (unsigned, R8 off), ARM hardware, Android versions other than 12 and 14, and real-world PDFs and photos.

## Not reviewed this round (time)
- The full restyle diffs of `JobPanel.kt`, `FileList.kt`, `Common.kt` beyond ChoiceCard, and the Compress, Merge and Add images screens. Hardcoded strings were left to lint, which passed.
- Whether the spike tests still assert behaviour that main no longer has. Unused string resources.
- `encodeJpeg` on CMYK, progressive or large inputs: reasoned about, not run.
- Concurrency of a double save or `onCleared` racing a save: reasoned from the code only.

## Risks and decisions for the owner
- **Appended data (N1/N2a):** now trimmed at the primary image's end marker. Motion photos become still images in the PDF. Confirm with one real motion photo from a phone.
- **Privacy:** N2b is fixed for conforming JPEG headers. Decide whether the residual layouts (N7 metadata between scans, N8 bytes between segments, N9 JFIF thumbnail, N6 concatenated files) need fixing before the Original card's "location and camera details are removed" promise is made. Not checked on real phone photos (Samsung/Pixel motion photos, Apple MPF) or on a device.
- **The request to "ask the compression level":** the screen preselects Original and does not prompt the user. Confirm that this is what you want.
- **Before distribution:** B1, M6 (including the icon licence), release signing, R8, and a device test pass covering the new features and real SAF providers.

## Final review: process isolation (FR)

Independent review of `main` at `b0a3ba4` ("Merge PI3"), which includes PI1, PI2, PI3 and SF6. I wrote none of this code. I changed no app source code and no scripts. The hostile-file test in Part C was a throwaway instrumented test and was not committed.

### A. Gates

I ran all three myself, one after another, with 60 s between the emulator scripts. All passed.

```
verify.sh:            aapt2 dump permissions (debug/release): package: app.venkat.offkit  (none)
                      exported components: app.venkat.offkit.MainActivity
                      EngineService process/exported (debug, release): :engine false
                      VERIFY OK
emulator-smoke.sh:    tests=30 failures=0 errors=0
                      SMOKE OK
isolation-smoke.sh:   :engine process not running
                      ISOLATION SMOKE OK
```

### B. Code review of `engine/remote/**` and its callers

Layering checks: no file in `engine/` outside `engine/remote/` imports `android.*`, and no file outside `engine/` imports `com.artifex`. Both confirmed with grep.

Things I checked and found sound:
- **Binder trust.** `EngineService` is `exported=false` and has no intent filter. `EngineServer.run` refuses any caller whose UID is not the app's own (`EngineServer.kt:51`). So another app can neither bind nor run a request.
- **Paths.** Every request path, including a `NormalizeImage` request's `raw` and `destDir`, is canonicalised and must lie strictly inside `cacheDir/jobs`. A normalised image's output name is built from an integer index (`0..MAX_IMAGE_INDEX`). The server checks it again (`checkPrepared`), and the client accepts only `img_NNN.jpg/png` (`EngineWire.kt:256-260`).
- **Request ids.** Each attempt has its own callback binder and filters on its own id (`RemoteEngine.kt:197-205`), so a late callback from an earlier request cannot reach a later one.
- **The one-time resend.** `run` is `oneway`, so `RemoteException` from it means the transaction was never delivered. The resend happens at most once (`call`, `RemoteEngine.kt:183`), so it cannot loop, and an operation cannot run twice.
- **Blocking.** `connect` waits at most 10 s. The wait loop always ends on result, loss, the cancel grace, the stall or total limit, or the memory limit. Binder death during bind makes `linkToDeath` throw, and that is handled.

Findings, most severe first:

| # | Severity | Where | Finding and failure scenario | Suggested fix |
|---|---|---|---|---|
| FR-1 | **Medium** | `RemoteEngine.kt:213-262` (`nanoTime` deadlines). No foreground service anywhere. | **A job that runs while the app is in the background can be killed as "taking too long" when the user returns.** The stall and total limits use `System.nanoTime()` (CLOCK_MONOTONIC). This clock keeps running while a process is frozen. Once the activity is stopped, the UI process is cached, and so is the `:engine` process, because a bound service takes its client's importance. On devices with the cached-apps freezer (on by default on many Android 13+/14+ devices), both processes are frozen within seconds. Scenario: the user starts a 3-minute Compress, switches to another app for 2 minutes, then comes back. Both processes thaw. The UI's poll returns and sees `now - lastActivity >= 90 s` before the engine has sent its next progress event. The engine is killed, and the user sees "This file is taking too long to process… It may be damaged or too complex" for a good file. Without the freezer, the low-memory killer can kill the cached engine instead. The user then sees `EngineCrashed` ("Offkit couldn't process this file. It may be damaged…"), which blames the file. Reasoned from the code and platform behaviour; **not reproduced** (see Not verified). | Run the stall clock only while the app is actually running. One way is to measure stall time as CPU or uptime of the waiting thread, or to restart `lastActivity` after a gap much longer than `pollMs` between two polls (a gap like that means this process was frozen). Or run jobs from a short foreground service (this needs the `FOREGROUND_SERVICE` permission, which conflicts with the "no permissions" claim). At least, say in the error text or docs that leaving the app during a long job may stop it. |
| FR-2 | **Medium** (Low if FR-1's backgrounding is rare) | `EngineServer.kt:36-38, 59-100`; `EngineService.kt` (no `onUnbind`/`onDestroy`) | **When the UI process dies mid-job, the engine keeps running the job with no watchdog, and a new UI can share that process with it.** The watchdog lives in the UI process. If the UI dies (for example the LMK kills it in the background, as in FR-1), the engine learns of it only when its next `callback.progress` throws (`clientGone`). A request stuck inside one MuPDF call (SR3-2 `bigdict`, an SR3-1-class parse, SR3-4's save) runs to the end with no limit. When the last binding goes away, the service is destroyed, but its daemon worker thread and the process stay alive (cached). When the user reopens the app, `PdfJobs.get` wipes `cacheDir/jobs` under the orphan. `bindService` then reaches the **same** process and creates a second `EngineServer` with a second worker and a second `MuPdfEngine`. Two MuPDF jobs then run at once in one process. The new job's RSS limit counts the orphan's memory, so the new job can fail with `OutOfMemory` (or `EngineCrashed` after an LMK kill) through no fault of its own. Reasoned from the code; not reproduced. | In `EngineService.onUnbind` (or `onDestroy`), if a request is still running, kill the process (`Process.killProcess(Process.myPid())`). The engine holds no state worth keeping. Alternatively, link to the death of the client's callback binder and kill there. |
| FR-3 | Low | `ui/components/Format.kt:18`, `strings.xml:40` | **`EngineCrashed` always blames the file.** The engine also dies from causes that have nothing to do with the file: the LMK in the background (FR-1), a system kill, or the 10 s bind timeout in `connect` (for example while the system delays restarting a service that keeps crashing). All of these show "Offkit couldn't process this file. It may be damaged or too complex." | Give a neutral message ("Processing stopped unexpectedly. Try again.") at least when the app was backgrounded or binding failed. Binding failure and death are both mapped to `EngineCrashed` today (`RemoteEngine.kt:188`). |
| FR-4 | Low | `EngineConnector.kt:373, 407`; `RemoteEngine.drop` | **The death recipient is never unlinked.** Each bind links a new `DeathRecipient` that captures the `Session`. `disconnect` unbinds but never calls `unlinkToDeath`. The proxy and recipient stay referenced until the binder proxy is collected, so there is a small leak per engine restart and no functional effect. `onLost` of an old session only marks that old session, so it is harmless. | Keep the binder and call `unlinkToDeath` in `disconnect`. |
| FR-5 | Info | `RemoteEngine.kt:183, 206-211` | **Resend and misclassification of a transaction that is too large.** A `RemoteException` from the oneway `run` can also be `TransactionTooLargeException` (a huge Bundle; not reachable with today's path lists). It is then retried once on a freshly bound engine (unbinding a healthy one) and reported as `EngineCrashed`. It is bounded and cannot loop. | None needed now; map it to `Io` if path lists ever grow. |
| FR-6 | Info | `EngineConnector.kt:424-426`, `RemoteEngine.killAndWait` | **Kill by a stale pid.** The pid is read once at bind time. The kernel allows `killProcess` only for the same UID, and the UI's own pid is excluded. The only same-UID process a stale or recycled pid could hit is another engine of this app. One cannot be bound while the call holds `RemoteEngine.lock`, but AMS can restart a crashed bound service on its own. Pid reuse within that window is practically impossible. A double kill (the cancel grace and the watchdog) cannot happen, because each path returns right after `killAndWait`. | None. |
| FR-7 | Info | `EngineServer.kt:47, 55, 126-143` | `pid()` and `cancel()` have no caller UID check, and `checkPaths` checks the canonical path but then opens the original string (a TOCTOU window). Neither is exploitable. The service is unexported, and only same-UID code can create symlinks in `cacheDir/jobs`, which is already fully trusted because the engine is not `isolatedProcess`. | None; noted for completeness. |
| FR-8 | Info | `PdfUtilApp.kt` | `PdfUtilApp` is created in both processes and is inert, as its KDoc requires. `engine` throws in the engine process, and `PdfJobs.get` refuses to run (and wipe) there. `engineLimits()` makes one binder call to `ActivityManager` on first use only. | None. |
| FR-9 | Low | `RemoteEngine.kt:182` (`synchronized(lock)` for the whole wait), `PdfJobs.kt:186-192` (image preparation on the IO dispatcher, not the engine dispatcher) | **Image preparation waits on the lock of a running job, and its cancel goes unseen while it waits.** `call` holds one lock for the whole request. Jobs run one at a time on the engine dispatcher, but `prepareImage` is called while inputs are copied, outside that dispatcher. A second job's image preparation, started from another screen while a first job runs, blocks on the lock for up to the first job's 15-minute limit, and its own cancel is not observed until it gets the lock. Reasoned only. | Prepare images on the engine dispatcher too, or use a lock that can be interrupted or cancelled. |

### D. Claims check (README, PRIVACY, Play listing, platform audit)

Holds, checked myself:
- **Zero permissions:** `aapt2 dump permissions` lists none for the debug or release APK (from the `verify.sh` output). The only exported component is `MainActivity`. `EngineService` is `:engine`, `exported=false`.
- **No network:** no `INTERNET` permission.
- **Photo metadata stripping:** unchanged by PI. Normalisation is the same code (`ImageNormalizer.normalizeFile`), now run in the engine.
- **"UI decodes no untrusted image":** the only `BitmapFactory`/`ImageDecoder`/`ExifInterface` user is `core/ImageNormalizer.kt`. Its only production caller is `InProcessImagePreparer`, and that is used only by `EngineServer`. `PdfJobs` hands raw bytes to the engine (`PdfJobs.kt:183-192`).

Sentences that are now inaccurate or incomplete:

| Where | Sentence | Correction |
|---|---|---|
| `docs/play-listing.md:37` | "Merging keeps page content and web links." | Since SF6, Merge copies at most 1,000 external links per page, and every operation refuses a page with more than 10,000 annotations as too large. Suggested wording: "Merging keeps page content and web links (up to 1,000 per page). Form fields, comments and bookmarks are not carried over." No real document is affected, so this is optional. |
| `docs/play-listing.md` "GOOD TO KNOW" | (missing) | Suggest adding: "Very large or unusually complex files are stopped after a time or memory limit." The watchdog (90 s stall, 15 min total, RSS limit) can now end a legitimate but huge job, and FR-1 makes this likelier when the app is left mid-job. |
| `security/platform-audit.md`, Process isolation, "What runs where" | "It also decodes no untrusted image: `scripts/isolation-smoke.sh` checks that the UI process maps no `libmupdf` after launch." | The cited check proves only that the UI process maps no MuPDF. Image decoding uses platform codecs, which a `libmupdf` check cannot see. Cite the code path instead: the only decoder caller is `ImageNormalizer`, reached only from `EngineServer` through `InProcessImagePreparer`. |
| `security/platform-audit.md`, "What it does not protect against" | (missing) | Add FR-1: the stall and total limits count time while the app is frozen in the background, so a good job can end as `TimedOut` (or `EngineCrashed` after an LMK kill) when the user leaves the app mid-job. Add FR-2: if the UI process dies, the engine continues the current call with no watchdog, and a newly started UI can share that process with the orphan job. |
| `security/platform-audit.md`, "Low-memory ordering" | "the engine is killed first" (with the activity in front) | This is correct as measured with the activity in front, but the text should say that in the background both processes are cached, and either may be killed or frozen (FR-1). |
| `security/platform-audit.md`, Watchdog | "(787 MiB on this 2 GB emulator)" | Correct: Part C logged `memoryBytes=825530760` (787 MiB). No change needed. |
| `README.md`, `PRIVACY.md` | none | No inaccurate sentence found. PRIVACY's "Metadata inside the pages of PDFs you give to Merge may also remain" is still true. |

### C. Hostile files through the real app path (FR retry, 2026-11-24)

**Setup.**
- Device: the `pdfutils-smoke` AVD, API 31, x86_64, 2 GB (`MemTotal` 2,015,456 kB). It was started the way the scripts start it (KVM; `sg kvm` fallback). `cached_apps_freezer`: `null` (not set).
- Test: the throwaway instrumented `FrHostileOnDeviceTest`, not committed and removed after the run. Each method was run with `am instrument -e class …#method`.
- Path: each file was copied in through `uiAutomation.executeShellCommand("cat …")`, then run through `PdfJobs.run` with the app's own engine. The log shows `engine=…remote.RemoteEngine` and `limits=EngineLimits(stallMs=90000, totalMs=900000, imageTotalMs=30000, memoryBytes=825530760, memorySampleMs=1000)`, which is 787 MiB and confirms the figure in `platform-audit.md`.
- Compress used HIGH. Merge used the file plus a one-page text PDF.

**Columns.**
- "Peak RSS" is the highest engine `VmHWM`, sampled every 250 ms by the test process. A short spike just before a kill could be missed.
- "UI survived": the test process (pid unchanged, test reported OK).
- "Next job": an ordinary one-page Merge right after the hostile job, with its time and engine pid. In every row `cacheDir/jobs` was empty afterwards.

| File (size) | Op | JobOutcome | Wall time | Peak RSS | UI survived | Next job |
|---|---|---|---|---|---|---|
| `bigarr-20m-1.pdf` (175 KB) | Compress | `Failed(OutOfMemory)` (refused before open; same engine pid) | 0.76 s | 125 MiB | yes | Ready, 61 ms, same engine |
| `bigarr-20m-1.pdf` | Merge | `Failed(OutOfMemory)` | 0.03 s | 138 MiB | yes | Ready, 12 ms |
| `annots-50k-1.pdf` (1.1 KB) | Compress | `Failed(OutOfMemory)` (page over 10,000 annotations refused) | 0.56 s | 137 MiB | yes | Ready, 26 ms |
| `annots-50k-1.pdf` | Merge | `Failed(OutOfMemory)` | 0.03 s | 142 MiB | yes | Ready, 11 ms |
| `wf-20k.pdf` (2.4 MB) | Compress | `Ready` | 3.8 s | 197 MiB | yes | Ready, 18 ms |
| `wf-20k.pdf` | Merge (with a 1-page PDF, **not** with itself as in SR3-4) | `Ready` | 4.2 s | 212 MiB | yes | Ready, 8 ms |
| `bigarr-60m-1.pdf` (525 KB) | Compress | `Failed(OutOfMemory)` (refused before open) | 0.45 s | 121 MiB | yes | Ready, 44 ms |
| `bigarr-60m-1.pdf` | Merge | `Failed(OutOfMemory)` | 0.02 s | 138 MiB | yes | Ready, 12 ms |
| `bigdict-400k.pdf` (945 KB) | Compress | **`Failed(TimedOut)`**: the stall watchdog killed `:engine` (pid 1800, "has died" in the ActivityManager log) | **90.5 s** | 162 MiB | yes | Ready, 427 ms, **new** engine (pid 1820) |
| `bigdict-400k.pdf` | Merge | `Ready` (the unreferenced dictionary is never parsed) | 0.1 s | 138 MiB | yes | Ready, 10 ms |

**Reading.**
- SR3-1 (`bigarr-*`) and SR3-3 (`annots-50k`) are now refused in under 1 s, at about the idle RSS of the engine, without any watchdog action. They are refused by SF6's pre-checks, not by process isolation.
- SR3-2 (`bigdict-400k`) is still uncapped inside the engine. The 90 s stall watchdog ended it exactly as designed, and the next job ran in a new engine.
- The refusals surface as `OutOfMemory` ("Not enough memory. Try fewer or smaller files."). That wording is slightly misleading for a 1 KB file, but it fails safe.
- I did not re-run SR3-4's worst case (`wf-20k` merged with itself, or `wf-50k`). The 4.2 s Merge above does not exercise the merged-save dedup the way SR3 did.

### Not verified
- **Part C limits:** only five SR3 inputs and only Compress and Merge (not Add images), on x86_64 with 2 GB. SR3-4's worst case (`wf-20k` merged with itself, `wf-50k`) was not run. Peak RSS was sampled every 250 ms.
- **FR-1 and FR-2:** reasoned from the code and platform behaviour. I did not reproduce the background freeze, the LMK kill or the orphan engine.
- **FR-9:** reasoned only.
- **Hardware and data:** no real phone, no ARM device, no Android version other than the API 31 emulator image used by the scripts, no real-world large PDFs or camera photos, no low-RAM (2-3 GB) phone under memory pressure.
- **Freezer settings:** whether the cached-apps freezer is on in the scripts' emulator image or on target devices.

### Verdict (FR)
All three gates pass. The process-isolation design is sound for binder trust, paths, request ids and the resend, and I found no High defect in `engine/remote/**`. The build is fit for a Play **closed** test. Before a **public** release, fix FR-1 (the watchdog counts frozen background time, so a good job can end as "taking too long" when the user leaves the app) and FR-2 (an orphan engine job runs with no limit after the UI dies, and shares its process with the next one). Part C on the emulator (done in the FR retry) found no new problem: every SR3 input either failed safely or completed, and in every case the UI survived and the next job succeeded. Repeat it on at least one real ARM phone. Apply the doc corrections in Part D.

### FR follow-up (PI4)

- **FR-1 fixed.** The wait loop discounts gaps of more than 2 s between wake-ups (a frozen app) from the stall, total, image and cancel deadlines, up to 1 hour per call; the clock stays `CLOCK_MONOTONIC` (stops in deep sleep), documented in `RemoteEngine`. JVM tests with an injected clock. Not reproduced with a real freezer.
- **FR-2 fixed.** The engine kills itself (after deleting pending outputs) when a request's callback binder dies or the service is unbound or destroyed while busy; one `EngineServer` per process. JVM tests and an on-device unbind test.
- **FR-3 fixed.** New `PdfError.EngineUnavailable` ("Processing was interrupted. Please try again.") for bind failure or timeout and for a death after a freeze or while the app is cached.
- **FR-4 fixed.** `BoundServiceConnector.disconnect` unlinks the death recipient.
- **FR-5, FR-6, FR-7, FR-8:** not changed (Info, no fix needed).
- **FR-9 fixed.** The request lock is taken with `tryLock(pollMs)`; a waiting call returns `Cancelled` when its job is cancelled.
- **Part D fixed:** Play listing bullets, platform-audit process-isolation text.

### PI4 review (PI4R)

An independent review of the PI4 fixes was done before the redesign review.

- **Verdict:** sound to ship. No Critical, High or Medium findings.
- **FR-1, FR-2, FR-3, FR-4, FR-9:** all confirmed fixed. FR-1 and the real client-death path of FR-2 were tested on the JVM only. Nothing was run against a real freezer.

| Id | Severity | Where | Finding |
|---|---|---|---|
| PI4R-1 | Low | `RemoteEngine.kt:300-316` | Any scheduling gap over 2 s is treated as a freeze. An engine death within 5 s of such a gap is therefore reported as `EngineUnavailable` instead of `EngineCrashed`, and the RSS sample is postponed. Inferred, not reproduced. Suggested fix: require corroboration, such as `inBackground()` or a gap of about 10 s, and do not postpone the RSS sample. |
| PI4R-2 | Info | `EngineServer.kt:136-139` | Any `RemoteException` from `callback.progress` kills the engine. |
| PI4R-3 | Info | `EngineServer.kt:76-87,103-106` | `out` is registered as pending before the path check. Not exploitable: the service is not exported. |
| PI4R-4 | Info | `EngineServer.kt:126-160` | An `Error` thrown before the inner `try` skips `finished(id)`. |

None of these is fixed. They await the owner's decision.

## Redesign review (RD)

**Scope.** `git diff main...redesign` (131 files, +7944/-3540): T1–T11 and one integration fix, fast-forwarded into this worktree. This is a review only; no code was changed. Read in full: `core/JobViewModel.kt`, the `PdfJobs.kt` diff, `ui/components/JobFlow.kt`, `JobState.kt`, `Pickers.kt`, `Selection.kt`, `MergeScreen.kt`, and the ImagesToPdf selection code. Read in part: `JobFlowScreens.kt`, `Reorder.kt`, `HomeScreen.kt`, `Format.kt`, `DisplayNames.kt`, and the About, Home, Support and Onboarding diffs. Also checked: the manifest, `share_paths.xml`, the notices, and strings (main vs redesign vs the pack's `strings.xml`).

### What was checked (evidence)

- **Untouched areas.** `git diff --stat main...redesign -- app/src/main/java/app/venkat/offkit/engine '*.gradle*' gradle/libs.versions.toml scripts` prints nothing.
- **Manifest.**
  - No `uses-permission` is added; the only one is the existing `tools:node="remove"`.
  - `MainActivity` is the only exported component.
  - The provider is `androidx.core.content.FileProvider`, authority `${applicationId}.share`, `exported="false"`, `grantUriPermissions="true"`.
  - `share_paths.xml` has a single `<cache-path name="shared" path="shared/"/>`.
- **Share path containment.**
  - `prepareShare` writes to `File(sharedRoot, UUID)/shareFileName(name)`.
  - `sanitizeDisplayName` (`DisplayNames.kt:58`) replaces `/`, `\` and `:`, and removes control and format characters.
  - `..` becomes `...pdf`, a plain file name.
  - `FileProvider.getUriForFile` refuses anything outside `shared/`; the `IllegalArgumentException` is mapped to `IOException`.
  - The grant is read only (`FLAG_GRANT_READ_URI_PERMISSION`), covers one URI in `EXTRA_STREAM` and `ClipData`, and goes to the app chosen in the chooser (`Pickers.kt:49-57`).
  - No path to a file outside `cacheDir/shared/` was found.
- **Code scans.**
  - No `com.artifex` import outside `engine/`.
  - No `BitmapFactory`, `ImageDecoder`, `ImageBitmap` or `loadThumbnail` in `ui/**` or `feature/**`.
  - The only `takePersistableUriPermission` is the existing one at `core/RecentFiles.kt:64`.
  - No network APIs.
  - No new native libraries: the Gradle files are unchanged and only `.ttf` fonts and XML were added.
- **About.**
  - It uses exactly the same set of string resources as `main`: AGPL text row, `about_mupdf`, `source_code_url`, notices, privacy.
  - The two `THIRD_PARTY_NOTICES.md` files are byte-identical (`cmp`), and both contain Manrope 4.505 under the OFL 1.1 with the full licence text.
- **Errors.** `Format.kt:11-53` is an exhaustive `when` (no `else`) for message, title and body, covering `EngineCrashed`, `TimedOut`, `EngineUnavailable` and `Io`. No string resource is empty except `support_donate_url`, which was already empty on `main`.
- **Defaults.** Compress `CompressionLevel.MEDIUM` (`CompressViewModel.kt:27`). Images `PageSize.FIT_IMAGE` and quality `null` = Original (`ImagesToPdfViewModel.kt:96,101`).
- **Strings.** All 93 pack strings the redesign added match the pack text exactly. None is missing. No existing string changed except to the pack's wording.
- **Links.** The support, home and onboarding diffs add no new intents or URLs. `privacy_policy_url`, `source_code_url` and `support_issues_url` are unchanged.
- **Accessibility.**
  - Icon-only buttons (About, recent Share and Remove) have content descriptions.
  - Tiles and rows are `selectable` and use `cd_selected`.
  - Reordering works through Move up/down/earlier/later buttons.
  - Buttons and chips use `heightIn(min = 48dp)` or larger.
  - Hard-coded colours appear only in `ui/theme`.
  - The only `fontSize` override is the dp-sized decorative onboarding pill (`OnboardingIllustrations.kt:351`).
- **Temp files.**
  - Output is discarded on reset, invalidate, a new job and `onCleared`. During a save, `onCleared` defers the discard to the save's end; this is tested in `JobViewModelTest.clearingDuringSaveStillCompletesTheFile` and `clearingDuringFailingSaveDiscardsOutput`.
  - Leftovers from process death are wiped by the first `PdfJobs.get`, which is lazy: it runs when a tool view model is first created, not at process start. A receiving app that opens a share URI after Offkit was killed therefore does not trigger a wipe.

### Findings (most severe first)

| Id | Severity | Where | What is wrong | Scenario | Confidence | Suggested fix |
|---|---|---|---|---|---|---|
| RD-1 | Medium | `Pickers.kt:83-86`, `JobViewModel.kt:238-241`, `JobState.kt:57` | `Done.shared` is set when the chooser **launches**, not when anything is shared. | Result screen, tap Share, back out of the share sheet without picking an app. The status line now reads `result_shared_only`, Discard has become Done, and Done/Close/Back leave without the SPEC §5 dialog, dropping the unsaved result. | High, from reading. `shareButtonRequestsShare` asserts exactly this (shared after launch only). | Owner decision: either learn the chosen target (`createChooser` with an `IntentSender` to a non-exported receiver, which needs a manifest edit), or keep asking until saved (only `savedUri` suppresses the dialog) and word the status as "Share sheet opened". |
| RD-2 | Low | `PdfJobs.kt` `prepareShare`/`shareFileName`, `DisplayNames.kt:4` | The share name is capped at 120 code points, not bytes. A name of more than about 85 CJK characters (3 bytes each in UTF-8), or of 4-byte emoji, exceeds the 255-byte file-name limit, so `FileOutputStream` fails (ENAMETOOLONG) and Share always shows `result_share_failed`. | Compress (or Add images) a PDF with a long Chinese or Japanese name, then tap Share. | Medium. Confirmed `errno 36 File name too long` for a 125-character CJK name (345 bytes) on the host's Linux filesystem. Not run on a device. | Cap `shareFileName` at about 200 UTF-8 bytes (keeping `.pdf`), or use a short fixed name in the UUID directory and put the display name in the `ClipData` label. |
| RD-3 | Low | `JobViewModel.kt:202-231`, `PdfJobs.prepareShare` | Every Share tap makes a new full copy in `shared/<uuid>/`. Copies are removed only by the next job or the next `PdfJobs.get` in a new process. | A 300 MB Merge result shared 5 times leaves 1.5 GB in the cache until the next job. | High, from reading. | Reuse one copy per output: remember the `ShareRequest` for the current `pending` and return it again. |
| RD-4 | Low | `JobViewModel.kt:157-158`, `JobFlow.kt:135` | A destination that arrives while saving is ignored and its newly created, empty document is not deleted. | Double-tap Save fast enough to start two create-document dialogs, then confirm both. The second one either leaves a 0-byte PDF (first save still running) or silently saves a second copy. | Low, inferred. Not reproduced. | In `save`, call `deleteDestinationIfEmpty(dest)` when ignoring a `dest`, and have the flow ignore Save taps while the saver is open. |
| RD-5 | Low | `strings_design.xml:16` (`recent_empty`) vs `JobViewModel.kt:181` | Pack wording "Files you save or share show up here." does not match the behaviour: only saves are recorded in Recent; shares are not. | Share a result without saving it. It never appears in Recent. | High. | Owner decision: change the wording (it was "Files you save will appear here" on `main`) or record shares. |
| RD-6 | Info | `JobViewModel.kt:111` | `shared/` is wiped at the start of every job (SPEC §5: "until the next launch or job"). A receiving app that reads the URI lazily (a background upload, a Bluetooth transfer) loses it if the user starts another job first. | Share to an uploader, return, run another job at once. | Inferred; matches SPEC. | Accept, or wipe only copies older than a few minutes. |
| RD-7 | Info | `JobFlowScreens.kt:296` | The saved row falls back to `suggestedName` when the provider reports no display name; SPEC §5 says not to guess. | A provider returns no `DISPLAY_NAME`. | High, from reading. | Show a generic `result_saved` line without a name. |
| RD-8 | Info | `ImagesToPdfScreenTest.shareButtonRequestsShare` | Relies on a 5 s wall-clock wait across a real IO copy and recomposition, so it can time out under load. | A loaded CI machine. | Inferred: 3 out of 3 reruns passed in 0.15 s. | Use an injected test dispatcher for `PdfJobs` IO in screen tests, or a longer timeout. |

No Critical or High findings.

### Strings added by the redesign that are not in the pack (owner approval needed)

`addimages_section_count` "Images · %1$d"; `imagestopdf_section_count` "Images · %1$d"; `merge_section_count` "PDFs · %1$d"; `cd_close` "Close"; `cd_list_separator` ", "; `error_engine_crashed_title` "Couldn't process this file"; `error_engine_unavailable_title` "Processing was interrupted"; `error_engine_unavailable_body` "Please try again."; `error_image_too_large_title` "Image is too large"; `error_out_of_memory_title` "Too large or too complex"; `error_out_of_memory_body` "Offkit ran out of memory on this file. Try fewer or smaller files."; `error_timed_out_title` "Taking too long"; `error_unsupported_image_title` "Image format not supported"; `home_wordmark_dot` "."; `processing_add_pages` "Adding pages…"; `recent_meta_two` "%1$s · %2$s"; `result_share_failed` "Could not prepare the file for sharing. Please try again."

### Checks run

- `./gradlew :app:testDebugUnitTest`: BUILD SUCCESSFUL in 3m 20s. 51 suites, 501 tests, 0 failures, 0 errors, 0 skipped (summed from the result XMLs).
- `./gradlew :app:lintDebug :app:compileDebugAndroidTestKotlin`: BUILD SUCCESSFUL in 1m 41s. Lint: 0 errors, 83 warnings (`lint-results-debug.xml`). The warnings were not compared with `main`.
- `./gradlew :app:testDebugUnitTest --tests '*ImagesToPdfScreenTest' --rerun-tasks`, three times: exit 0 each time. The last run had 26 tests, 0 failures, and `shareButtonRequestsShare` took 0.153 s. The test did not reproduce as flaky here. A plausible cause of the one reported timeout (inferred): Share copies the file on the real `Dispatchers.IO`, the first `FileProvider.getUriForFile` parses the provider XML, and the chooser launches from a `LaunchedEffect` after recomposition. All of this has to fit inside the 5 s wall-clock `idleUntil`, which a loaded machine (for example, several Gradle builds in parallel) can exceed.
- `./scripts/verify.sh`: `VERIFY OK`. The APK's native libraries are only `libmupdf_java.so` and `libandroidx.graphics.path.so` for arm64-v8a and x86_64.

### Test gaps

- No test of `shareFileName` with hostile or very long names (`..`, separators, long CJK).
- No test that dismissing the share sheet (as opposed to "no app") keeps the discard dialog (RD-1).
- No test of a second `save(dest)` arriving while saving (RD-4).
- No test of repeated Share disk use (RD-3).
- No rotation or recreation test on the Result screen with the discard dialog open.

### Not checked

- 200% font scale, TalkBack on a device, and comparison with `screens/*.png`.
- SPEC §2–4 and §6, and the bodies of the Compress and Add images screens (only defaults and string usage were checked).
- Onboarding and Support layouts beyond the string and intent diff.
- Nothing was run on the emulator (another worker was using it).
- `PdfJobs.run`'s cancel-versus-completion race was not re-reviewed; it was not changed by the redesign.

### Verdict (RD)

Fit to merge into `main`. The constraints all hold, the gates pass, and there is no Critical or High finding. RD-1 (a dismissed share sheet counts as shared and drops the result without asking) should be decided by the owner before release. RD-2 to RD-5 are small fixes.

## After the redesign review (RD follow-up, PR, T15–T19)

Written 2026-11-25 by the conductor from the workers' reports. This section records what changed after the RD review above; it is a record, not a new review.

### RD findings: what happened

| Id | Status | Note |
|---|---|---|
| RD-1 | Fixed (T21) | The `shared` flag is removed; only a save protects a result, so an unsaved result always asks before leaving. |
| RD-2 | Fixed | The share file name is capped at 200 UTF-8 bytes. |
| RD-3 | Fixed | One shared copy per result is reused. |
| RD-4 | Fixed | The flow ignores Save taps while the save dialog is open; an extra empty destination is deleted. |
| RD-5 | Fixed | `recent_empty` now reads "Files you save show up here." (owner decision, 2026-11-25). |
| RD-6 | **Open (accepted so far)** | Shared copies are deleted when the next job starts, as the spec says. |
| RD-7 | Fixed (see PR-1) | The saved row shows a name only when the provider reports one; otherwise "Saved". |
| RD-8 | Fixed | The flake was `FileProvider`'s static cache across Robolectric tests; tests now clear it in set-up. |

### Second review pass (PR)

A worker reviewed the RD fixes and the licence-text reflow. Findings:

| Id | Severity | What | Status |
|---|---|---|---|
| PR-1 | Medium | `savedName` fell back to the last path segment of the Uri ("Saved as 1234") when the provider reported no display name. | Fixed: `PickedFile.nameReported`; a name is shown only when `DISPLAY_NAME` was reported. |
| PR-2 | Low | The licence reflow joined section headings into the next paragraph. | Fixed: headings and numbered headings stay on their own line. |
| PR-3 | Low | The reflow joined copyright lines and C-comment blocks. | Fixed: lines starting with "Copyright"/"©" and comment blocks are kept line by line. |
| PR-4 | Low | A stale shared copy's folder stayed until the next wipe when a copy was recreated. | Fixed: the old folder is deleted first. |
| PR-5 | Info | Deleting an extra destination during a save would also delete an existing 0-byte file the user chose to overwrite. Nearly unreachable behind the UI guard. | Left. |
| PR-6 | Info | The 200-byte name cut is not grapheme-aware (can split a flag pair or Hangul jamo). The result is still a valid file name. | Left. |
| PR-7 | Info | Hints show with zero items and refer to items not yet there (matches design 07c). No test that a disabled button has no icon. | Left. |

### Changes that have had no independent review

These rest on their own tests and on the gates only:

| Task | Change |
|---|---|
| T15 | Pack wording for save failure; separate "no app" messages for Open and Share; share test flake fix. |
| T16 | The PR-1 to PR-4 fixes. |
| T17 | Screen tests save to a destination that reports a display name; a "no name → Saved" test. |
| T18 | Visible Add controls (owner request after a phone test): tonal header pill, a dashed Add tile after the last image, a dashed "Add PDFs" row after the last PDF, scroll to the new item. |
| T19 | Image Add opens the system file picker (`OpenMultipleDocuments`, `image/*`), not the photo picker (owner request). `PRIVACY.md`, its in-app copy, `docs/privacy/index.html` and `docs/play-listing.md` no longer mention the photo picker. |

### Gates on `main` at `c8e0f22` (2026-11-25)

`VERIFY OK`; emulator smoke `tests=31 failures=0 errors=0`, `SMOKE OK`; `ISOLATION SMOKE OK`; `RELEASE OK`; `RELEASE SMOKE OK`.

### Still not checked

- TalkBack on a real phone. The emulator's accessibility dump clips the bottom 126 px of every screen (root bounds 2274 of 2400 px), so focus on the bottom-bar buttons is unconfirmed.
- A receiving app actually reading a shared file.
- The real system save dialog (the test image has none; a stub app stood in for the screenshots).
- The Processing and Error screens as rendered pictures, and content behind the system bars.
- A real device freeze: the PI4R-1 fix (below) is tested on the JVM only.

### Later the same day (T20–T23 and wording)

| Item | Change | Review |
|---|---|---|
| T20 | `security/platform-audit.md` gained a redesign addendum (share provider, picker change, 14 out-of-date statements, RA-1, RA-2). | Docs only. |
| T21 | RD-1 fixed: `JobUiState.Done.shared` removed; `hasUnsavedWork()` is `saving || savedUri == null`. | Tests and gates only. |
| T22 | PI4R-1 fixed: a death counts as after a thaw only after a gap of at least 10 s (`EngineLimits.FROZEN_DEATH_GAP_MS`); the RSS sample is taken on the first wake-up after a gap, not postponed. | Independently reviewed: **sound to ship**, nothing above Low. |
| T23 | 69 unused resources removed (42 colours, 18 dimens, 7 drawables, 1 string, 1 plural). | Lint and a cross-check scan. |
| Conductor | `material-icons-core` removed from the Gradle files and notices; `recent_empty` (RD-5), `discard_body` and the privacy text (RA-1) reworded; privacy effective date 25 November 2026. | Gates only. |

Findings from the T22 review:

| Id | Severity | What | Status |
|---|---|---|---|
| T22R-1 | Low | A freeze of 2 to 10 s that ends with the app back in the foreground, with the engine killed in that window, is now shown as `EngineCrashed` (it was `EngineUnavailable`). `inBackground()` is read only when the death is handled. Suggested: remember the background state seen on each tick. | Fixed (T24): the watchdog samples the background state about once a second; a gap over 2 s that began while the app was cached counts as a thaw. |
| T22R-2 | Info (older) | An engine death during the cancel grace returns the death error, not `Cancelled`. | Open. |
| T22R-3 | Info | KDoc says RSS is sampled on the first wake-up after a gap; not during the cancel grace. | Fixed (T24). |
| T22R-4 | Info | `FROZEN_DEATH_GAP_MS` is a fixed constant, not a constructor parameter like `freezeGapMs`. Production is unaffected. | Open. |
| T22R-5 | Info | `rssIsSampledOnTheFirstTickAfterAGapAndTheCapStillKills` depends on real time and could fail on a heavily loaded machine. | Fixed (T24): the clock jump is driven by the first memory sample, with no timer thread and no wall-time assertion; the test still polls in real time. |
| T22R-6 | Info | Untested: a death more than 5 s after a long gap; deadline shifts for 2 to 10 s gaps; several short gaps in a row; the cancel-grace interaction. | Open. |

### Review of T24 (the T22R-1 fix)

Independent review of `git diff 0c7da77 deb6112`: **sound to ship**; T22R-1 is fixed and the PI4R-1 fix holds. Nothing above Low. Gates on `main` at `b345ce4`: `VERIFY OK`; `tests=31 failures=0 errors=0`, `SMOKE OK`; `ISOLATION SMOKE OK`.

| Id | Severity | What | Status |
|---|---|---|---|
| T24R-1 | Low | `wake()` stores `lastWake` before the `inBackground()` binder call and does not read the clock again, so a slow call (seconds, on a struggling system) looks like a freeze on the next wake-up and shifts the deadlines, up to the existing 1 h per-call budget. A file cannot cause it without already controlling the process. Suggested: read the clock again after sampling; sample before `sentAt` at attempt start. | Open. |
| T24R-2 | Info | The background sample can be about 1 s old: return to the app, a pause over 2 s within that second, then a real crash within 5 s gives `EngineUnavailable`. Costs one manual retry. | Accepted. |
| T24R-3 | Info | `backgrounded()` catches only `RuntimeException`; an `Error` would leave the engine unwatched (already true of other callbacks). | Open. |
| T24R-4 | Info | `nextCachedSample = now` after a gap has no effect with production values. | Open. |
| T24R-5 | Info | No test counts `inBackground` calls or covers a throwing or slow callback, or the stale-sample boundary. | Open. |
| T24R-6 | Info | One KDoc line is not wrapped; the cancel-grace clause omits an engine death. | Open. |

## PDF reader review (RDR, RF)

Written 2026-11-25 by a docs worker from the conductor's summary and the reviewers' findings, each statement checked by reading the code at `6adc734`. Test counts, timings, pixel ratios and gate lines are as reported; nothing was re-run for this section.

**Scope.** The in-app PDF reader, built on branch `pdf-reader`. **Not merged to `main`**; the signed 1.0.0 build does not contain it. Tasks:

| Task | Change |
|---|---|
| A | `PdfPageRenderer` contract and cross-process plumbing (`EngineWire`, `EngineServer`, `RemoteEngine`, `RenderLimits`). |
| B | `ZoomableList`: a pinch-to-zoom vertical list (1x to 5x) and its maths (`ZoomMath`). |
| C | MuPDF ops: `PageInfoOp` and `RenderPageOp` (`engine/ops/RenderPageOp.kt`). |
| D1 | `core/PdfReader.kt` (private copy, tiles to bitmaps) and `ReaderViewModel` with the render planner. |
| D2 | Reader screen, reader route and the Home "Read a PDF" card. |

**History.**
1. First independent review at `2990cd6` (657 unit tests passing): **not sound to merge as is**. Findings RDR-1 to RDR-9.
2. Fixes: F1 (UI side: RDR-1, 2, 4 in part, 5, 6, 7 in part), F2 (engine: RDR-3 image gate, RDR-4 scan memo), F3 (docs: RDR-8).
3. Second review, read-only, of the fixes at `db26898`: **can merge; fix RF-1 to RF-3 and the over-refusal before public release**. Findings RF-1 to RF-8.
4. F4: a rework of the `RenderImageGate` walk (RF-1, 2, 3, 5, 6 in part, 7 and the over-refusal).
5. Gates at `6adc734`: `VERIFY OK`; emulator smoke `tests=32 failures=0 errors=0`; `ISOLATION SMOKE OK`. Afterwards G1 added two on-device tests that drive the real `ReaderViewModel` and engine (a JPEG page with base and detail renders; a JPEG whose frame header lies is refused by the gate and the engine stays alive): emulator smoke `tests=34 failures=0 errors=0`.

**F4 itself has not been independently reviewed.** It rests on its own tests (`RenderImageGateTest`) and the gates only.

### Findings

| Id | Severity | What | Status |
|---|---|---|---|
| RDR-1 | Blocker | A page with an extreme aspect ratio (for example 10 x 14,400 pt) crashed the UI process in `Constraints.fixed`. | Fixed (F1): item height capped at 60,000 px (`ReaderPlanner.MAX_ITEM_HEIGHT_PX`) and width at 8,191 px (`MAX_ITEM_WIDTH_PX`); the page is fitted inside the item, keeping its aspect ratio. Page sizes are clamped to [1, 2,880,000] pt on open (`PdfReader.sanePageDims`). Overflow-safe arithmetic. |
| RDR-2 | Should fix | Text soft at zoom 1 on wide items: the base bitmap is capped at 2.5 M pixels (`ReaderLimits.basePagePixels`), which gives 0.52 bitmap px per screen px on a 2544 px tablet (reported). | Fixed (F1): a detail render at zoom 1 when sharpness is below 0.9 (`ZOOM1_MIN_SHARPNESS`). At 5x on a tablet the detail reaches `RenderLimits.MAX_SCALE` 16 (about 0.75, reported). Accepted. |
| RDR-3 | Should fix | Images on the render path were bounded only by the engine's RSS watchdog. | Fixed (F2, reworked in F4): `RenderImageGate` checks the images a page can draw before `Page.run`. Limits and what it does not cover: see below and the KDoc of `engine/ops/RenderImageGate.kt`. |
| RDR-4 | Should fix | Every tile re-ran the whole-file object-stream pre-scan (reported: about 2 s per open for a 200 MB photo PDF; 160-230 ms for a damaged 16 MB file that MuPDF repairs), and the viewport was reported every frame while panning zoomed. | Fixed: `ScanMemo` (F2) remembers one document: that its pre-scan passed and which pages passed the image gate (at most 4,096). A failed check is never remembered, so a refused page is walked again on every request. 120 ms viewport debounce (F1, `VIEWPORT_SETTLE_MS`). MuPDF's own repair cost per open cannot be avoided: documents are not kept open across ops. |
| RDR-5 | Minor | Page errors gave no reason. | Fixed (F1): a failed page shows "This page could not be shown." and the error's title. An `OutOfMemory` or `TimedOut` page shows "This page is too large or complex to show." with no reason line. |
| RDR-6 | Minor | No size check before copying the picked PDF. | Fixed (F1): over 1 GiB is refused before the copy when the provider reports a size, else during the copy once it passes 1 GiB. No copy progress UI: **open**. |
| RDR-7 | Minor (tests) | (a) `ReaderScreenTest.rendered(index)` did not match the page it named; (b) `Thread.sleep`-based "nothing happened" assertions in `ReaderViewModelTest`; (c) no pure geometry tests; (d) no check of detail placement by pixel. | (a) Fixed; (c) fixed (`ReaderGeometryTest`). (b) **Open** (two `Thread.sleep` calls remain). (d) **Open**: a fake that paints a gradient would allow it. |
| RDR-8 | Minor | Stale docs. | Fixed (F3). |
| RDR-9 | Note | A compromised engine (same UID) could substitute a tile file. It gains nothing it cannot already read, and the UI checks each tile's length (exactly `width x height x 4` bytes) before allocating. | Accepted. |
| RF-1 | Should fix | Name narrowing (dictionaries with more than 32 `/XObject` entries are narrowed to the names the content uses) did not tokenise like MuPDF: control bytes, non-ASCII, `#00`, names over 4,095 bytes. An image could be skipped. | Fixed (F4): narrowing applies only when every key is plain printable ASCII without `#` and at most 127 characters, and the content streams are raw or plain Flate within the scan caps; names are matched as MuPDF's lexer tokenises them. Otherwise every entry is checked. |
| RF-2 | Should fix | A form, pattern, soft-mask group or Type 3 font without its own `/Resources` was checked only under the first parent's resources. | Fixed (F4): visits are tracked per (object, parent dictionary) pair. |
| RF-3 | Should fix | The JPX size was read from the first SIZ marker anywhere in the stream. | Fixed (F4): SOC + SIZ at offset 0, or at the start of the first `jp2c` box. |
| Over-refusal | Should fix | A large shared resource dictionary revisited by resource-less forms exhausted the visit budget, refusing ordinary pages. | Fixed (F4): each dictionary is listed once per check and only entries actually checked are charged. |
| RF-4 | Minor | A stream whose real extent runs past `/Length` is read to `endstream` (`readRawStream`) before the gate's size check, as in Compress. | Documented only (gate KDoc). **Open.** |
| RF-5 | Minor | The name scan ran off the visit budget and could not be cancelled. | Fixed (F4). |
| RF-6 | Minor | ICC profiles outside image colour spaces were not vetted. | Partly fixed (F4): `/ColorSpace` resources. `/Shading`, `/Group /CS`, DeviceN/Separation alternates and an ICC stream's own `/Alternate`: documented only. **Open.** |
| RF-7 | Minor | A Flate predictor in front of DCT: the SOF was read without the predictor MuPDF applies. | Fixed (F4): a Flate or LZW predictor in a chain with DCT is refused. |
| RF-8 | Note, unverified | A MuPDF xref repair triggered during `Page.run`, after the gate passed, might re-point an image object to a later duplicate. | Not fixed, not tested. **Open.** |

### Known refusals a user can meet

All image-gate refusals are `OutOfMemory` and show "This page is too large or complex to show." A damaged object met during the walk is `Corrupt` and shows "This page could not be shown." with the reason. Other pages of the document still show. Limits from `RenderImageGate`:

- One image over 256 MiB decoded (`w x h x components`, doubled above 8 bits per component). At 300 dpi an A1 CMYK image (about 279 MB) and an A0 RGB or CMYK image are refused; A1 RGB (about 209 MB) passes. More than 1 GiB over the distinct images of one page.
- An image edge over 65,500 px (declared, or in the JPEG/JPX header).
- JPX over 64 M samples (for example a 600 dpi A4 colour scan, about 104 M samples); JPX with any other filter; JPX whose SIZ is not at offset 0 or at the start of the first `jp2c` box.
- DCT/JPX streams over 32 MiB, or over 256 MiB of such streams read on one page.
- DCT that is not the last filter, or behind anything but a single Flate (ASCII85, ASCIIHex, LZW, RunLength, two Flates...); a Flate or LZW predictor with DCT; a missing or unparsable JPEG header; a JPEG over the progressive/multi-scan limits of `ImageLimits.jpeg`.
- A predictor row over 1 MiB; CCITT `/Columns` over 65,500; a `/Filter` that is neither a name nor an array.
- An ICC profile over 1 MiB raw or 4 MiB inflated, or with any filter chain other than none or one Flate.
- A walk over 32 nested resource levels, 20,000 visits or 2 s.
- More than 10,000 annotations on the page (a separate check before `loadPage`); more than 50,000 pages in the document (on open).

### Not verified on any device

Never tried on a real phone: gesture feel, performance on large PDFs, low-memory behaviour when the engine nears its RSS cap, content behind the system bars, TalkBack, the real system picker, text without embedded fonts (base-14 and CJK). A tall-strip bitmap over the GPU texture limit may draw blank. None of the render path has been run against the hostile-file set of `security/engine-audit.md`; see its "Reader render path" addendum.

## Reader: open with and copy text (H1–H3)

Written 2026-11-26 by a docs worker from the code at `561c0e6` on branch `pdf-reader`. Not merged to `main`. Gate results for this state are pending with the conductor; none are stated here.

**Built.**

| Task | Change |
|---|---|
| H1 | "Open with": a second intent filter on `MainActivity` (`VIEW`, `DEFAULT`, `content`, `application/pdf`) and `launchMode="singleTask"`. The Uri is read before the SB-13 scrub, only for `VIEW` + `content` + PDF type, kept in memory in an activity-scoped `ViewModel`, never persisted, and copied into the private cache by `PdfReader.open` when the reader opens (after the introduction on a first run). Back from the reader goes to Offkit's previous screen. Offkit can answer its own Open. Tests: `ui/OpenWithIntentTest.kt`; on device `OpenWithOnDeviceTest` with a provider and trampoline in the test APK (the conductor reports the grant surviving the intent rewrite on the emulator, API 31). |
| H2 | Engine page text: `PdfPageRenderer.pageText`, `engine/ops/PageTextOp.kt`, `engine/PageText.kt` (format "OKTX", parser, helpers), `EngineRequest.PageText`, `EngineLimits.textTotalMs` (30 s), `PdfReader.text`. Same pre-checks as a render, including `RenderImageGate`, because the interpreter loads images during text extraction. At most 200,000 UTF-16 units per page, with a truncated flag. See `security/engine-audit.md`, "Reader text path". |
| H3 | Selection and copy: `feature/reader/ReaderSelection.kt`, changes in `ReaderViewModel`, `ReaderScreen` and `ZoomableList` (`childDragging`). Long-press selects a word, handles extend it, contextual top bar with Close / Select all / Copy, plain text to the system clipboard, one page at a time, text LRU of 8 pages / 400,000 characters, accessibility action "Copy page text", a message for pages with no text. Fix: a reader restored after process death without its document goes Home instead of launching the picker (`SavedStateHandle`). |

**Open items.**

- Not tried on a real phone.
- The "Copied" message shown below Android 13 is untested on a device (the choice is unit-tested in `ReaderSelectionTest`; the screen tests run at SDK 36).
- A selection handle can overhang into the next page.
- ~~Flaky: `ReaderScreenTest.reopeningTheSameFileShowsItAgain`~~: fixed by J2 (H5-9, below).
- Selection across several pages is not built.
- No search.
- Owner decision 14 in `HANDOFF.md` (Open with, its two consequences).

### Review (H1–H3)

Independent review of the code at `561c0e6`, recorded by J2. Gates there, as reported by the reviewer: `VERIFY OK`, 739 JVM tests.

**Verdict.** Sound for testing on a phone. H5-1, which blocked a merge to `main`, was fixed afterwards in J1; that fix has had no independent review.

Severities use this file's scale; those not given by the reviewer were set by J2 and may be adjusted.

| Id | Severity | What | Status |
|---|---|---|---|
| H5-1 | Blocker | An image reachable only through an ancestor's resources (a form with its own `/Resources` that lacks the name) got past the image gate when the parent's `/XObject` dictionary was narrowed. | **Fixed in J1** (narrowing is page-wide; tests failed before the fix). The fix itself has had no independent review. |
| H5-2 | Should fix | Copying a crafted page crashed the app: `PageText.string()` can give about 600,000 characters, and `setPrimaryClip` then threw (`TransactionTooLargeException` inside a `RuntimeException`) on the main thread. Select all on a page of very many lines also drew one rectangle per line each frame. | Fixed (J2): the copy is cut at 100,000 characters (`SelectionMath.MAX_COPY_CHARS`), never inside a surrogate pair, with the existing "only the first part was copied" note; a clipboard that throws shows "Could not copy the text."; at most 500 highlight rectangles are drawn (`MAX_HIGHLIGHT_RECTS`; past that, runs of consecutive lines are merged into their bounding box). Tests: `ReaderSelectionTest`, `ReaderScreenTest.copyingAHugePageCopiesTheFirstPartAndSaysSo`. |
| H5-3 | Should fix | A calling app could freeze Offkit's main thread: with no type on the `VIEW`, `MainActivity.documentUri` called `ContentResolver.getType` on the main thread in `onCreate` / `onNewIntent`; a slow or hostile provider blocked it up to the provider timeout (ANR). | Fixed (J2): no provider call on the main thread. An untyped `content:` `VIEW` reaches the reader as "type unverified"; `PdfReader.open(uri, checkType = true)` asks the provider on the IO dispatcher, detached, with a 3 s limit (`TYPE_TIMEOUT_MILLIS`), before any copy. Another type, none, an exception or no answer in time gives the reader's error screen with nothing copied. A non-PDF intent type is still dropped at once; `application/pdf` is accepted as before. Tests: `OpenWithIntentTest` (`noIntentType…`, four tests, each asserting the provider was never called on the main looper). |
| H5-4 | Minor | Reopening the task from Recents could replay the original `VIEW`: after Back finished the root activity (API 26-30) or after process death, the relaunch redelivers it with no saved state, and the old Uri was opened again. | Fixed (J2): `documentUri` ignores an intent with `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`. Test: `OpenWithIntentTest.aViewRelaunchedFromRecentsIsNotOpenedAgain`. |
| H5-5 | Note | A provider that blocks inside a read pins one IO thread (until the provider's timeout); the UI is unaffected. The same holds for a type query that times out (H5-3). | Open (note). |
| H5-6 | Note | A supplementary character at the end of a selection was copied as a lone high surrogate. | **Fixed in J1.** |
| H5-7 | Note | The page-text parser accepted block number -1 for line 0. | **Fixed in J1.** |
| H5-8 | Note | The structured-text step of a page-text call cannot be cancelled; it is bounded by the 30 s text limit (`EngineLimits.textTotalMs`). | Open (note). |
| H5-9 | Minor (tests) | Flaky `ReaderScreenTest.reopeningTheSameFileShowsItAgain` ("rootDir must be verified to be directory beforehand", the stdlib `assert` in `FileTreeWalk`, enabled with `-ea`): `PdfReader.close` (engine thread) and the `finally` of `render` and `text` (IO dispatcher) ran `deleteRecursively` on the same folder at once. | Fixed (J2) in product code: the `finally` blocks delete only their own file and queue any folder deletion on the engine thread, behind `close`'s; engine calls for a closed document are refused before they start, so the folder is still always removed. Test: `PdfReaderTest.closingDuringARenderAndATextCallNeverRacesTheFolderDeletion` (100 rounds; it failed with the same assert before the fix). |
| H5-10 | Note | A `VIEW` replaces the open document without asking. A `VIEW` can name a Uri Offkit can already read (its share provider, a Recents grant); the file is shown only to the user, nothing goes back to the caller. | Open (note). See `security/platform-audit.md`, "Reader Open with addendum". |

**Earlier findings re-checked by the reviewer.** RF-1, RF-2 (apart from H5-1), RF-3 and RF-7: confirmed closed. RF-8: still open; the mechanism is confirmed in MuPDF's source (a lazy xref repair during `Page.run`, after the gate passed), an exploit is unproven.

## Reader: menu, go to page, passwords, search, share, print (K1–K5)

Built on `pdf-reader` after the H1–H3 review; merged at `f016e77` (K2 `435310a`, K1 `b127cf8`, K3 `142461b`, K4 `47ab835`, K5 `f016e77`). Not tried on a phone.

**What was built**

- **K2, overflow menu and Go to page** (`feature/reader/ReaderMenu.kt`, `GoToPage.kt`): the reader's actions, among them Open another PDF and Go to page, move into a top-bar overflow menu; tapping the page indicator also opens Go to page. New original icon `ic_more_vert.xml`; `ic_folder_open.xml` is no longer used.
- **K1, password-protected PDFs in the engine** (`PdfInputs.openForReader`, `PdfError.WrongPassword`, `ObjStmScan` pass 2 on decrypted object streams, `ScanMemo` keyed also on a password hash): the reader only; the tools still refuse every encrypted PDF. The password (at most 127 bytes) travels in the request Bundle, a deliberate exception to "only paths travel", and is kept in memory for the open document only. A PDF with only an owner password opens without a prompt. Permission bits `canPrint` / `canCopy` are exposed but not enforced. See `security/engine-audit.md`, "Reader password addendum".
- **K3, password prompt** (`feature/reader/PasswordPrompt.kt`, `ReaderDocState.Locked`): unlimited attempts; the password is never in saved state. When "Open another PDF" picks a protected file, the old document stays open until the new one opens or fails, or the prompt is cancelled (then the old one is shown again). Cancelling the prompt on first entry, or one reached from the error screen's "Choose another", leaves the reader. `FLAG_SECURE` is not set (owner decision).
- **K4, search** (`feature/reader/ReaderSearch.kt`, `ReaderSearchBar.kt`): runs in the UI process over page text; the query never crosses to `:engine` and is not stored (kept across rotation only). Case-insensitive literal match; whitespace in the query matches line breaks; no hyphenation handling; ß does not match ss. Scans from the current page and wraps, yielding to renders; at most 10,000 hits; unreadable pages are counted as not searched. Measured about 26 ms per page on the build machine (300 pages about 8 s); `ReaderSearchCostTest` is `@Ignore`d. New original icons `ic_search_previous.xml`, `ic_search_next.xml`.
- **K5, share and print** (`feature/reader/ReaderShare.kt`, `ReaderPrint.kt`): Share copies the original bytes (still protected if they were) to `cache/shared/<uuid>/<name>` and uses the existing non-exported share provider; the copy is deleted at the next tool job start or app start (as RD-6). Print hands the private copy's bytes to Android's print system through a `PrintDocumentAdapter`; the system spooler renders it, the UI process renders nothing. A PDF opened with a password cannot be printed yet (a message says so); owner-password-only PDFs may print (unverified on a device). Printing is JVM-tested only.

**Open items**

- Not tried on a phone: open-with from a file manager, select and copy, search on a long PDF, Go to page, a protected PDF with a wrong then the right password, share, print to "Save as PDF" with a page subset, cancelling a print.
- Search typing delay and TalkBack on the search bar untested; search cost on slow phones unmeasured.
- Password dialog: busy state, keyboard (IME) behaviour and Back untested on a device.
- K1 gaps: an object stream whose header number differs from the xref can be loaded by pass 2's lookup before it is measured; a damaged owner-password-only PDF is repaired inside `openDocument` before pass 2; non-BMP characters in AES-256 passwords may not match.
- Hint text in the search bar or password field may be cut off on narrow screens.
- Go to page: a page-indicator quirk when the last page is short (reported with K2): the indicator may not agree with the page Go to page went to.
- Owner decisions: enforce the no-copy / no-print bits; `FLAG_SECURE` for protected PDFs; print for protected PDFs (would need a decrypt step in the engine); owner-password-only printing; passwords in the reader only; Offkit appearing in its own share chooser.

### Review (K1–K5)

Independent review (K7) of the code at `f016e77`, recorded by N1. The reviewer changed no files and ran no tests.

**Verdict.** Sound for testing on a phone. Not to be merged to `main` until K7-1 is fixed. K7-1 was fixed afterwards in M1; that change has had no independent review.

| Id | Severity | What | Status |
|---|---|---|---|
| K7-1 | Blocker | The image gate kept one visited set shared across roles, so an object first seen as a soft mask (or ICC profile, or annotation) was skipped when later drawn as a form or image, hiding an oversized image. | **Fixed in M1** (visited sets per role; tests failed before the fix). M1 also fixed the pattern / Type 3 overlap found in its re-read. The M1 change has had no independent review. |
| K7-2 | Should fix | `ObjStmScan` read only `/Filter`, while MuPDF also accepts `/F`: an object-stream bomb passed the size check on every path, the tools included (older than this branch). | **Fixed in M1.** |
| K7-3 | Note | On an encrypted file, resolving a candidate in pass 2 can make MuPDF load another object stream before it is measured, and a header-number mismatch triggers a repair. | **Mitigated in M1** (a repair during pass 2 is refused). The residual is contained by the engine's memory watchdog and process isolation. A damaged owner-password-only PDF repaired inside `openDocument` is unchanged (older than this branch). |
| K7-4 | Note | The privacy text did not say that Share leaves a copy in private storage until the next tool job or app start. | **Fixed in N1** (`PRIVACY.md`, its asset copy, `docs/privacy/index.html`). |
| K7-5 | Note | Print page count when page info is capped. | **No change needed:** page info is never capped (a document over `MAX_PAGES` is refused). |
| K7-6 | Note | Search matching runs on the main thread, O(n·m) per page; acceptable for the user's own query. | Open (note). |

**Found while fixing, fixed in M2.** The gate trusted `/Subtype` where MuPDF does not: soft-mask `/G` and annotation appearance streams are run as forms whatever their subtype, `/Subtype2 /Image` on a form is loaded as an image, a font with `/CharProcs` and an unknown subtype is loaded as Type 3, and an ExtGState `/Font` entry loads a font. `ObjStmScan` pass 1 did not track dictionary nesting, so a nested `/Filter` could hide the outer one. All fixed in M2, with tests that failed before the fixes. M2 has had no independent review.

- The gate trusts `/Subtype` where MuPDF does not: a soft mask's `/G` and annotation appearance streams are run as forms whatever their subtype.
- `ObjStmScan` pass 1 does not track dictionary nesting, so a nested `/Filter` can hide the outer one.

**Checked and found sound.**

- No password in saved state, logs or `toString`.
- The `ScanMemo` key includes the password hash.
- The tools still refuse encrypted input.
- Streams with their own `/Crypt` filter are refused.
- Locked copies are cleaned up on every path.
- Share file names cannot traverse out of their folder.
- The H5-9 race is not reintroduced.
- H5-2 and H5-3 are intact.

**Not reviewed.** `RenderImageGateTest` contents; the search bar, menu and screen wiring; the wire decode paths beyond the password; H5-4 and process death on the open-with path; the privacy HTML.

**Pattern.** Three reviews in a row (RF, H5, K7) have each found a way past the image gate after a rework. The owner should decide between continuing to patch the gate and a simpler, conservative design. M2's report will include an assessment. **M2's assessment:** every bypass so far has one root cause: the gate re-derives, site by site, how MuPDF will use an object (by subtype, by role, by narrowed names), so each place where MuPDF is more lenient than the PDF specification becomes a hole; more such mismatches are plausible. A conservative design (no name narrowing, no subtype or role dispatch; every stream reachable from the page is checked as a possible image and walked as a possible form) would remove that class of bug. Its estimated cost: under 0.1% false refusals on office and web PDFs, a few percent on scanned books whose pages share one resource dictionary (about 10 colour or 30 grey 600-dpi A4 scans in one shared dictionary exceed the 1 GiB page budget), which a relaxed page sum could soften. Not implemented; the owner decides.

**L1 (test fix).** `OpenWithIntentTest.unreadableDocumentShowsTheReadersErrorScreen` failed once in a full verify at `f016e77`. The cause was a race in the test (it took the Opening frame for the error screen); the test was fixed and the product is unchanged.


### After the K7 fixes: false-refusal check (P1), on-device password tests (P2), scanner fix (Q1)

- **P1 (comparison on real PDFs).** All 11 real PDFs on the build machine and about 100 variants (object streams, RC4-128, AES-128, AES-256, owner-password-only, shared-resource "scanned books") were run through the tool-path open, page info, the image gate, render and text at `c0e3033` and at the first reader build `8658d50`. Result: `c0e3033` refused one unmodified, unencrypted, image-heavy 33 MB PDF that opened before, and 16 image-heavy variants, on the tool path and the reader. Cause: the M2-2 nesting rule in `ObjStmScan` pass 1. Everything else matched; the image gate passed books with up to 400 images in one shared dictionary; the "repair during pass 2" refusal fired on no file. The evidence is limited: 11 real files, all variants written by MuPDF, no camera scans, no Acrobat or Chrome output. The harness is `CorpusHarnessTest` (ignored).
- **Q1 (fix).** Pass 1 read binary stream data as PDF syntax, so stray bytes in image data carried scanner state into later objects. That caused the false refusals and could also hide a real object-stream bomb from the scan. Pass 1 now finds every `obj` keyword in the file, parses each object from its own header with fresh state, and never tokenises stream data. Tests failed before the fix. On the corpus every file opens in the reader, all encrypted variants open with the right password, and the tool path matches `8658d50` on every file. Q1 has had no independent review.
- **Behaviour change in the tools from Q1.** A PDF with an ICC profile stream compressed with a filter chain (for example two Flate filters) is now refused at open by the tools and the reader. The old scan let it through only because of the state leak; the documented policy always refused it. An ordinary ICC profile with a single Flate filter still opens (tested). `CompressColorSpaceGateTest` case `icc-double-flate` now expects the refusal.
- **P2 (on device).** `EncryptedOnDeviceTest` runs AES-256 (non-ASCII password), RC4-128 and owner-password-only PDFs through the real engine process, and the real `ReaderViewModel` through locked, wrong password, right password, search and a cancelled prompt. Emulator smoke: `tests=43 failures=0 errors=0`.

## Reader: "read any PDF" round (T1, U1, V1, W1–W5, Z1, Z2, Y1), 2026-11-26

The owner tested on a phone, had `pdf-reader` merged into `main` and pushed, and directed: do not honour a PDF's no-copy/no-print flags, do not block screenshots, and make the reader open as many PDFs as possible. That settles HANDOFF decisions 19, 20, 22 and 24 (the current image gate stays; no conservative redesign).

### Refusal sweep (T1)

`ReaderCorpusTest` (ignored unless `OFFKIT_CORPUS2` is set) runs every PDF of a corpus through the reader path on the host: open with the object-stream scan, then per page (first 30) the annotation check, the image gate, a render at about 1080 px and page text. Each failure is compared with stock MuPDF (`Document.openDocument` + `Page.run`, no Offkit checks). Corpus: the 1,105 PDFs of Mozilla pdf.js `test/pdfs` (kept outside the repo).

| | First run (`44334c3`) | After the fixes (`56882f1`) |
|---|---|---|
| Opened and rendered | 1,071 | 1,075 |
| Refused or failed | 32 | 28 |
| Timed out (stock MuPDF too) | 2 | 2 |

No file that opened in the first run is refused in the second. Of the 28: 18 cannot be read by stock MuPDF either (zero pages, open or page-count failure), 1 has a page-tree cycle (`Pages-tree-refs.pdf`; stock MuPDF renders its first page only, Offkit refuses the document), 6 need a password the corpus does not supply, 1 needs over 3 GB in stock MuPDF (`issue19517.pdf`, now refused by the image gate, before by the scan), and 2 are false refusals left as they are (28 with the 2 timeouts counted separately: 18 + 1 + 6 + 1 + 2): `Brotli-Prototype-FileA.pdf` (object stream with `/BrotliDecode`; would need a Brotli decoder in the scan) and `issue18042.pdf` (a page with one DCT image that is not a JPEG; skipping the charge is safe only if the gate's JPEG scan accepts everything libjpeg does, which was not shown). Blank pages: 54 files render at least one blank page and stock MuPDF renders the same pages blank; the reader draws annotations and form widgets (`Page.run`). The two `tiling-pattern-tiny-steps*` files never finish in MuPDF; in the app each tile ends at the 30 s render limit with an engine restart.

### Fixes

| Id | Change | Evidence |
|---|---|---|
| W1 | `ObjStmScan` accepts one `ASCII85Decode`/`ASCIIHexDecode` layer (alone or before one Flate) on an object stream, in both passes; the decoder copies MuPDF's `next_a85d`/`next_ahxd`; the decoded size is measured (an A85 `z` expands 1 to 4), the bytes consumed are charged to the work bound. Shared with merge and compress. | `ObjStmAsciiTest`; `issue19532.pdf` opens. |
| W2 | Image gate reads a DCT header behind one ASCIIHex/ASCII85 layer, capped like the Flate case. Reader annotation cap is `MAX_READER_ANNOTS_PER_PAGE` = 65,536; the tools keep 10,000. | `RenderImageGateTest` `w2_*`, `AnnotsBoundTest`; `xobject-image.pdf` opens. |
| W3 | Gate budgets: `MAX_NESTING` 32 to 512, `MAX_VISITS` 20,000 to 100,000; `MAX_WALK_MILLIS` (2 s, checked on every unit) and all decoded-size limits unchanged. A hostile page can make the walk hold about 2.5 times more names than before until the clock stops it (about 210 MB heap on the host, test JVM included). | `RenderImageGateTest` `w3_*`; `issue6961.pdf` (levels up to 136, 70,769 units) and `bug1978317.pdf` (32,768 annotations) open. |
| W4 | **Bypass, older than this round.** The scan started stream data after one CR/LF; MuPDF (`pdf_parse_ind_obj`) skips spaces and then consumes exactly one byte (plus LF after CR). After `stream(`, `stream%`, `stream>`, `stream \n` the scan inflated from the wrong offset and measured about 0 while MuPDF read the bomb. The scan now uses MuPDF's rule; keywords decode `#xx`; the inflater is drained at end of input. | `ObjStmAsciiTest.streamStartVariants_*` (bombs in 11 variants refused; differential against MuPDF's `readStream`). |
| W5 | **Bypass, older than this round.** MuPDF lexes keywords through `lex_name`, so `5 0 o#62j` is an object header (classic xref, xref stream and repair). The scan searched for literal `obj` and never parsed such objects. `nextObj` now accepts every escaped spelling; `lexName` follows `lex_name` exactly (`#00` and short escapes stay literal). | `ObjStmAsciiTest.escapedObjHeaders_*`, `objLookalikes_*`, `headerNumberSpellings_*`, `nameEscapes_*`, `nulEscapes_*`. |
| U1 | No product change. AES-128 (V4 R4) fixtures made with pypdf and tests; Latin-1 passwords on RC4/AES-128; non-BMP passwords. | On the emulator an AES-256 PDF opens with a password containing U+1F511. On the host JVM it does not (HotSpot passes modified UTF-8 to MuPDF's JNI); `nonBmpPasswordOnAes256_hostJvmKnownGap` records that. On R2 to R4 files MuPDF drops characters outside PDFDocEncoding, so such passwords never match (MuPDF behaviour). |
| V1 | K7-6 fixed: search matching and hit rectangles run on a `compute` dispatcher (`Dispatchers.Default`); results are applied on main in document order; `SearchMath.find`/`rectsOf` take a cancellation checkpoint (every 1,024 characters / each hit). | `ReaderSearchTest`, `ReaderViewModelTest`. |

### Review Z1 (engine, read-only, at `4321cae`)

Scope: M1, M2, Q1, W1 to W4. The reviewer compared the code with MuPDF's sources and **ran no experiments**; it did not review R1 or V1 (see Z2). Verdict: sound to ship; no demonstrated bypass.

| Id | Severity | Finding | Status |
|---|---|---|---|
| Z1-1 | Medium | K7-3 residual stands: a damaged PDF with only an owner password is repaired inside `openDocument` (`pdf_repair_obj_stms` reads each object stream's offset table through the decrypting filter chain) before pass 2 can measure it, and pass 2 refuses only a repair that happens during pass 2. Not run. | **Open, by decision.** The suggested fix (refuse every encrypted file that was repaired before pass 2) would refuse every damaged owner-password PDF, against the owner's direction; the read is streaming and bounded by the engine's time limits and memory watchdog. |
| Z1-2 | Medium | RF-8 stands in principle: a lazy xref repair during `Page.run` could re-point a checked image to a later, larger duplicate. No trigger found that fires only after the gate. Not run. | Open. Contained by the watchdog and process isolation. |
| Z1-3 | Low | `lexName` decoded `#00` to NUL; MuPDF keeps it literal. Not exploitable as found. | Fixed in W5 (`56882f1`). |
| Z1-4 | Note | Reader's 65,536 annotations per page: about 30 MB, within budget; a page with that many annotations and large appearance dictionaries can exhaust the gate's visit budget (refused). | No change. |
| Z1-5 | Note | A Java `OutOfMemoryError` in the gate's walk is caught in `RenderPageOp.run` and reported as `PdfError.OutOfMemory`. | Sound. |

Found sound by reading: the W1 decoders against `filter-basic.c`; W4's `dataStart` against `pdf-parse.c`; dictionary, string and filter parsing; narrowing fallbacks; DCT/JPX header gates; per-role visited sets. Not covered: W5 (written during the review), JBIG2/CCITT internals, inline images.

### Review Z2 (R1 and V1, read-only, 13 probe tests run)

Verdict: both sound to ship; no High or Medium finding.

| Id | Severity | Finding | Status |
|---|---|---|---|
| Z2-1 | Low | Next/Previous onto a hit whose page's rectangles are being fetched reveals the page top only. | Fixed in Y1 (`9831764`). |
| Z2-2 | Low | `fetchRects` stores rectangles for a page that left the viewport during the fetch. | Fixed in Y1 (`1e44662`). |
| Z2-3 | Low | A page whose text read fails is fetched again on every viewport report. | Fixed in Y1 (`92b47ee`). |
| Z2-4 | Low | Result screen: Share then Open before the share is ready; on Back the share chooser appears unasked. Not run. | Fixed in Y1 (`7cd279b`): Open cancels a share still being prepared. |
| Z2-5 | Note | Home: a recent-file tap whose availability check answers after Home is paused or left is dropped silently, or navigates late; no busy indication. | Open. |
| Z2-6 | Note | Result screen: Open is enabled while a save is running. | Fixed in Y1 (`8121c6f`). |
| Z2-7 | Note | Process death in the one frame between navigating to the reader and its first composition restores to the picker. | Open (note). |
| Z2-8 | Note | `rectJobs` bookkeeping would break if `reader.text` returned without suspending; not reachable today. | Open (note). |

Checked and sound (run): no picker over a document opened from Recents, including after process death (lands on Home); protected, corrupt and no-longer-readable recents; no stale search results after a new query, close, another document or a locked PDF; the 10,000-hit cap. By reading: job output is not touched by the reader's cleanup; `takePersistableUriPermission` only in `RecentFiles.kt`; no data race on `SearchResults`.

### Still open after this round

- Z1-1 (K7-3 residual), Z1-2 (RF-8), Z2-5, Z2-7, Z2-8, H5-5, H5-8, H5-10.
- W1 to W5 changed the scan after or during Z1; W5 and Y1 have had no independent review. The scan re-implements parts of MuPDF's lexer; W4 and W5 were both mismatches of that kind, found by the workers, not by a review.
- The scan fails closed on object numbers written `+5 0`, `5 +0`, `5 0%c` before `obj` (no number recorded; pass 2 refuses an encrypted file written that way).
- Phones: the gate's 2 s walk limit and the larger budgets were measured on the build machine only (`issue6961.pdf` walk 285 ms there).
- The two false refusals left (Brotli object stream, non-JPEG DCT image).

## Reader: printing protected PDFs (P1, Z3, P2) and icon credits (N2), 2026-11-26

The owner asked for printing of protected PDFs and stated that the design pack's icons are the owner's own artwork.

- **P1.** New engine request `DecryptCopy(pdf, out, password)` (`engine/ops/DecryptCopyOp.kt`): same pre-checks as the other reader calls (`openForReader` with both scan passes, authentication), then `ObjectGraph.checkAnnots` and `checkObjects`, then `doc.save(out, "encrypt=none")` and `validateOutput`. With only that option MuPDF copies every stream raw (`copystream`, decryption only), so no image, font or content stream is decoded. `EngineServer.checkReaderPair`: both paths in one `reader-*` folder directly under `cacheDir/jobs`. Limit: 120 s. `PdfReader.preparePrint` makes one copy `print-<uuid>.pdf` per open encrypted document (user password or owner-only) and reuses it; it is deleted with the document's folder. The reader shows "Preparing to print…" with Cancel; Share still sends the original. The no-print bit is not honoured (owner's decision). On the emulator the real engine decrypts an AES-256 fixture and the copy opens in the platform `PdfRenderer` (`EncryptedOnDeviceTest`).
- **N2.** `THIRD_PARTY_NOTICES.md` section 3: all icons are original artwork by the app's author except six that still use Material Symbols / Material Icons path data (`ic_add_to_pdf`, `ic_chevron_right`, `ic_compress`, `ic_image`, `ic_merge`, `ic_pdf`). 30 files match the design pack byte for byte; 12 were drawn for the project later (five support-page icons had been wrongly credited to Material). Manrope 4.505 confirmed from the font files.

### Review Z3 of P1 (read-only, experiments run on the host; full text was kept in the session scratch directory)

Verdict: sound after fixing Z3-1.

| Id | Severity | Finding | Status |
|---|---|---|---|
| Z3-1 | High (the reviewer's summary said Medium) | Output size unbounded: MuPDF copies each stream from its offset to `/Length` or the next `endstream`, so many overlapping streams are each written as the rest of the file. Run: an owner-password-only file of 934 KB gave 8.26 GB in 35 s at about 140 MB RSS; the free-space guard and the memory watchdog did not stop it. | **Fixed in P2 (`bde5ed5`).** Cap `2 × input + 160 MiB`. `RemoteEngine` samples the output's size every 50 ms for this request and kills the engine past the cap (or past free space minus 16 MiB), deletes the file and returns `OutOfMemory`; the op checks again after the save. Estimated overshoot 25 to 35 MB (not measured on a device). |
| Z3-2 | Low | `checkReaderPair` accepted `out == pdf`; the op's leading `out.delete()` would delete the source. Not reachable from the app. | **Fixed in P2 (`b31a17f`)**: same file, folder or link refused in the server check and in the op. |
| Z3-3 | Note | A stream with its own non-Identity `/Crypt` filter is copied still encrypted: one unreadable stream in the printed copy. | Open (documented in the op). |

Found sound (run): no injected save options and no decode; deep nesting, huge `/Length`, large strings; path checks against symlinks, `..` and other folders. By reading: copy lifetime (close, startup wipe, `FileProvider` limited to `cache/shared/`, backups off), password handling, print flow (double start, cancel, descriptor lifetime), tools still refuse encrypted PDFs. Not reached: engine death mid-save across the real binder.

**Tools checked for the same shape (P2):** an unencrypted file with 200 overlapping streams (211 KB): merge gives 472 B, compress returns the input size at every level. Neither amplifies.

**Unreviewed:** P2 itself.

### MuPDF version (checked 2026-11-26)

`com.artifex.mupdf:fitz` 1.28.5 is the newest published artifact. Upstream tag 1.28.6 only updates the bundled Brotli library and is not published; see `HANDOFF.md`, "Open items".

## Reader: review Z4 of P2, W5 and Y1, fixes Y2, and the launcher icon, 2026-11-27

Read-only review Z4 covered the three changes no review had seen. Verdict: P2 and W5 sound to ship; Y1 sound after one fix.

| Finding | Severity | Result |
| --- | --- | --- |
| Z4-1 | Low/Medium, demonstrated | A text read that failed with `EngineUnavailable` (engine killed in the background) put the page in `failedRects`, so its search highlights never returned for that query. **Fixed in Y2 (`1295e58`):** only `EngineUnavailable` is transient; such pages go to `SearchResults.retryRects` and are read again when the page comes back near the viewport or Next/Previous reaches it. Other errors are still not retried. |
| Z4-2, Z4-3 | Note, demonstrated | W5: 81 object-header cases (9 prefixes × 3 spellings of `obj` × classic, stream and repaired xref) against host MuPDF: the bomb was refused in every case; truncated escapes are safe; scan time is linear. Separate from W5: an encrypted file with a comment between the generation number and `obj` is refused (fails closed, rare). Not fixed. |
| Z4-4 | Low, suspected | P2 measured free space once and kept 16 MiB. **Fixed in Y2 (`72a2cf4`):** free space is read on every 50 ms sample and the engine is killed under `EngineLimits.decryptSpaceReserveBytes` (64 MiB). The `2 × input + 160 MiB` cap is unchanged. A print copy on a volume with under 64 MiB free now fails at once. |
| Z4-5 to Z4-8 | Note, suspected | The watch cannot run while the app process is frozen; a check-then-write gap in `outRefusal`; "too large" shown when space is tight (the engine's own pre-check still uses 16 MiB); small reveal edge cases. Not fixed. |

P2 checks that held: no temporary or side files and no seeking during the save; the partial file is deleted on every error path; the watch does not leak or affect a later request; the race with normal completion is handled.

Not covered by Z4: the real overshoot on a device, the share copy left after a cancelled share, fuzzing the name lexer against MuPDF. Y2 itself has had no independent review.

The launcher icon was replaced with the owner's "Folio in Wine" design (`fed8060`); see `HANDOFF.md`.

## Reader: phone-test round (W6, W7, W8), review Z5 and fixes Y3, 2026-11-27

The owner tested the signed build on a phone and asked for four things before the first release. Built by workers: W6 (Back returns to the app that opened the PDF), W7 (name lookup retry), W8 (Search and Share in the top bar, Save a copy, Compress from the reader). Read-only review Z5 covered `36f8ac0..5c497f9`; Y3 fixed its findings (`eaa5c1b..2fef701`). Y3 itself has had no independent review.

| Finding | Severity | Result |
| --- | --- | --- |
| Z5-1 | Must fix, confirmed | With reader A, Compress holding an unsaved result, and a second reader B from another app on top, Back in B popped "the topmost reader" twice: A and the Compress result were lost and the task moved back twice. **Fixed (`eaa5c1b`):** a reader pops only its own back-stack entry and leaves once. Test saw `routes=[home] returns=2` before the fix. |
| Z5-2 | Should fix, confirmed | Back during Save a copy cancelled the write silently. **Fixed (`4756c24`):** the copy runs in the process scope from a stream opened before the reader can close. |
| Z5-3 | Should fix, confirmed | A job started over a live reader wiped that reader's share copy. **Fixed (`6a9ef52`):** Compress is disabled while a share copy is prepared; a job from a reader copy does not wipe `cacheDir/shared/`; a Share event is dropped unless the reader is resumed (last part by reading only). |
| Z5-4 | Should fix, confirmed | Cancelling the password prompt of another app's PDF over an in-app document left Back pointing out of the app. **Fixed (`c014690`).** |
| Z5-5 | Note, plausible | A leaving reader could take a view request meant for a new one. **Fixed (`1b66323`):** only the top entry's reader receives it. No test. |
| Z5-6, Z5-7, Z5-9 | Note | Flag after process death, misleading "check free space" message when the PDF was closed, stale comments. **Fixed (`3efb7af`, `6b6fdc9`).** |
| Z5-8 | Note, plausible | A reader hidden under Compress keeps its bitmaps and text caches. Not fixed. |

No finding on: path checks of `JobInput.ReaderCopy` (canonical paths; symlink test added in `2fef701`), the name-query retry, `Uri.EMPTY` in `CompressViewModel`, top-bar touch targets and descriptions, navigation state (no Uri or path).

W7 result: the share carries exactly the name the reader shows (receiver-side query tested). A provider that refuses the name-and-size projection lost the name; fixed by the retry. The owner's WhatsApp case is different: the provider itself reports `DOC-…-WA0011.pdf`; see `HANDOFF.md`.

Gates on `2fef701`: `VERIFY OK`, emulator smoke `tests=49 failures=0 errors=0`, `ISOLATION SMOKE OK`. On `ad52329` (privacy text only): `VERIFY OK`, `RELEASE OK`, `RELEASE SMOKE OK`.

## Review (OCR: Extract text)

2026-11-27. Review T6: an independent, read-only review of branch `ocr` at `2b8db5c` (`git diff main..ocr`: 58 files, about 4,960 lines; T1 engine, T2 export, T3 tool, T4 reader entry, T5 docs). The reviewer did not write any of it, changed no product code, and ran the gate on a fast-forward of `ocr`.

**Verdict.** Sound enough for phone testing. Nothing found breaks a standing rule: no permission, no network, no new component, Tesseract only in `:engine` and given raw pixels only, the text on disk only in the per-page engine file, the shared `.txt` and the user's own save. `OcrPageOp` runs the same pre-checks as `RenderPageOp`, in the same order. The two-sided reply checks and the deletion paths are correct. No High finding.

**What blocks a merge to `main`:**
1. Real Tesseract has never run in the app: no emulator, `OcrOnDeviceTest` not run. Run `emulator-smoke.sh`, `isolation-smoke.sh` and `OcrOnDeviceTest` on a machine with KVM, plus a release (R8) build on a phone. That build checks the JNI keep rules and that the native cancel flag resets after a cancel (OCR-9).
2. OCR-1: scans that carry a short text layer, such as a scanner's footer, silently skip recognition.
3. OCR-2: up to 100,000 characters are shared inline, which may be over WhatsApp's message limit.
4. OCR-3: the native code from JitPack is not pinned by hash.
5. The docs corrections below.

The owner has also asked that `ocr` not be merged for now (`HANDOFF.md`).

### Gate results

On `2b8db5c` (fast-forward of `ocr`), JDK 21 and the Android SDK on this machine:

- `./scripts/verify.sh`: **`VERIFY OK`**, with `BUILD SUCCESSFUL in 6m 42s` for its Gradle step.
- Unit tests, first run: **1046 run, 0 failures, 0 errors, 7 skipped**. This matches T3/T4's report.
- `assembleDebugAndroidTest`: **BUILD SUCCESSFUL** (1m 2s).
- Unit tests, second run (`cleanTestDebugUnitTest testDebugUnitTest`): **1046 run, 0 failures, 0 errors, 7 skipped**. No test differed between the two runs: no flaky test found. Only the totals and failures were compared; the first run's per-test reports were overwritten.
- APK sizes: debug 54,680,353 bytes (54.7 MB); release, unsigned, 50,210,568 bytes (50.2 MB). These agree with `HANDOFF.md`.
- Native libraries, the same in both APKs, for `arm64-v8a` and `x86_64` each: `libandroidx.graphics.path.so`, `libjpeg.so`, `libleptonica.so`, `libmupdf_java.so`, `libpngx.so`, `libtesseract.so`. No other ABI.
- The model's SHA-256 in both APKs matches `OcrModel.kt`.
- Not run: emulator smoke, isolation smoke, `OcrOnDeviceTest` (no KVM), `release.sh`.

### Off-device check of the model (desktop Tesseract, not the Android build)

The distribution's `tesseract` 5.5.0 (Leptonica 1.86.0, x86_64) was run with the app's own model file `app/src/main/assets/tessdata/eng.traineddata` (`--oem 1 --psm 3 --dpi 300`). The input was a 300 dpi gray render (`pdftoppm -gray -r 300`) of a generated A4 page: 62 lines, 1,022 words of `PRIVACY.md`, 10.5 pt Times-Roman.

- **Accuracy:** 998 of 1,022 words matched exactly (97.7 %); character similarity 0.990. The differences were these:
  - every straight apostrophe came out as U+2019 (`app's` became `app’s`, 7 cases);
  - `COPYING` was split into `COPY ING`;
  - the last line was lost. It sat 7 pt from the page's bottom edge in this fixture, so this is a quirk of the fixture, not of the model.

  For clean printed text the tessdata_fast English model is usable.
- **Time:** 3.6 s wall for the page with 1 thread, 3.4 s with 4 threads; 82 MB peak RSS. The CPU is an AMD EPYC 9354P server core. A phone core is likely 2 to 5 times slower, so expect roughly 7 to 20 s per dense A4 page. That is an estimate, not a measurement.
- These numbers describe the model, not the app's binaries, its JNI path or its memory on a phone.

### Findings

1. **OCR-1 (Medium): a page with a short text layer is never recognised.** `feature/ocr/OcrViewModel.kt:194-201`; rule in `OcrModel.kt` `ExtractLimits.MIN_TEXT_LAYER_CHARS = 50`.
   - **What is wrong:** a page is recognised only when its text layer has fewer than 50 non-whitespace characters. Many scanned PDFs carry a little real text: a scanner app's footer ("Scanned with …" plus a date and URL), a Bates number, a stamped header, a fax line or a form's printed labels. U+FFFD from fonts without a usable ToUnicode map also counts as text.
   - **Scenario:** a 10-page scan whose every page has a 60-character footer in its text layer. "Extract text" returns 10 pages of footer only and says "10 pages with text". The body is never recognised and the user is not told.
   - **Fix:** do not count U+FFFD or private-use characters. Recognise when the text layer covers little of the page, for example fewer than N characters per square inch, or when the page has a large image. Or offer a "Recognise all pages" switch. At the least, say in the result which pages used the PDF's own text.
2. **OCR-2 (Medium, unverified limit): inline share may be cut by WhatsApp.** `core/textexport/TextExport.kt:68-75` (`MAX_INLINE_CHARS = 100_000`), `:123-129`.
   - **What is wrong:** up to 100,000 characters go out as `EXTRA_TEXT`. WhatsApp is reported to cap a message at 65,536 characters; this was not tested here.
   - **Scenario:** 20 pages of recognised text, about 80,000 characters, shared to WhatsApp, the target the owner named. If the cap holds, the message is cut or refused with no sign in Offkit.
   - **Fix:** share as text only up to about 60,000 characters and as a `.txt` file above that, or always attach the `.txt` as well as `EXTRA_TEXT` above that size. Confirm the cap on a phone first.
3. **OCR-3 (Medium): the OCR native code from JitPack is not pinned.** `settings.gradle.kts` (`exclusiveContent` for `cz.adaptech.tesseract4android`), `scripts/verify.sh`.
   - **What is wrong:** the restriction to one group is correct. But JitPack builds the AAR from a Git tag on its own servers and can rebuild it. Tags can move. Gradle dependency verification is off (SB-4). So the four prebuilt `.so` files that run in `:engine` can change between builds without any check failing. `verify.sh` pins the model's SHA-256 but not the libraries.
   - **Scenario:** a re-tag or a JitPack rebuild ships different `libtesseract.so` bytes in the next release, and nothing notices.
   - **Fix:** pin the SHA-256 of `lib/arm64-v8a/lib{tesseract,leptonica,jpeg,pngx}.so` in `verify.sh`, as the model is pinned, or enable `gradle/verification-metadata.xml` for at least this group. Or build Tesseract4Android from source.
4. **OCR-4 (Low): a cancel during image analysis can kill the engine.** `engine/ocr/TesseractRecognizer.kt:53-60`, `engine/remote/RemoteEngine.kt:586-597` (`cancelGraceMs = 2_000`).
   - **What is wrong:** Tesseract calls the progress monitor, and so `stop()`, only while it recognises words. Thresholding and page layout analysis of a 12 M pixel image run first, with no callback. If they take more than 2 s after the user taps Cancel, `RemoteEngine` kills `:engine`.
   - **Scenario:** a slow phone, a dense page, Cancel at the start of a page. The engine is killed, then rebound. The reader below loses its engine state (`ScanMemo`), and the next OCR loads Tesseract again. Recoverable, but it happens on an ordinary Cancel.
   - **Fix:** accept it and document it (see the docs corrections), or give OCR a longer cancel grace.
5. **OCR-5 (Low): a failed Tesseract set-up shows as unreadable pages.** `engine/ocr/TesseractRecognizer.kt:49`, `:72-87`; `OcrViewModel.kt:205-217`.
   - **What is wrong:** when the model install or `init` fails (storage full, hash mismatch, missing library), each page answers `Err(Io)`. The run goes on through every page, and each page tries the install again: it hashes the 4 MB target and copies the 4 MB asset.
   - **Scenario:** a phone with a full disk, 200 scanned pages. Every page tries and fails. The result is "No text found. 200 pages could not be read", with nothing about why.
   - **Fix:** report a set-up failure as its own error (for example `EngineUnavailable`, or a new `OcrUnavailable` with a "free some space" body) and stop the run at once.
6. **OCR-6 (Low): starting the share can crash the app.** `feature/ocr/OcrScreen.kt:115-116`; `ui/components/Pickers.kt:45-55`.
   - **What is wrong:** `launchOrExplain` catches only `ActivityNotFoundException`. A chooser carrying 100,000 characters (about 200 KB in the parcel) that fails as a binder transaction throws a `RuntimeException` on the main thread.
   - **Scenario:** a large inline share while the system is short of binder space. The app crashes and the result is lost.
   - **Fix:** in this call, also catch `RuntimeException` (a wrapped `TransactionTooLargeException`), call `vm.shareFailed()` and show a message. OCR-2's lower limit also lowers the risk.
7. **OCR-7 (Low): a newer share can break an earlier one.** `TextExport.kt:144-148`.
   - **What is wrong:** making a new `.txt` deletes the previous one. The next tool job's `wipeShared` also deletes it.
   - **Scenario:** share a long text to a mail app and leave it as a draft, then share another long text. The first draft's attachment Uri now points at a deleted file and the mail goes out without it. This is the RD-6 trade-off, made more likely because Extract text shares repeatedly.
   - **Fix:** keep the last few `.txt` files and delete files older than about an hour, or accept and document it.
8. **OCR-8 (Low): choosing a PDF from Ready loses the open one first.** `OcrViewModel.kt:96-100` (`open` calls `abandon()` first).
   - **What is wrong:** choosing another PDF closes the open document, and deletes its copy, before the new one is copied.
   - **Scenario:** the new pick fails, or its password prompt is cancelled. The user is left on Empty or Failed and must pick the first PDF again. The reader keeps the old document until the new one opens.
   - **Fix:** keep the old document until `settle` gets `Opened`, as `ReaderViewModel` does.
9. **OCR-9 (Note, not verified): after one cancel, later pages might come back empty.** `TesseractRecognizer.kt:52-61`, `:89-100`.
   - **What is wrong:** after a cancel, recognition of later pages depends on the native binding clearing its `cancel_ocr` flag at the start of each `getHOCRText`. tess-two's `initStateVariables` does, and tesseract4android is believed to keep it. This was not checked against 4.9.0.
   - **Scenario:** if the flag stays set, every later page comes back empty, shown as "no text", in that engine process.
   - **Fix:** add a step to `OcrOnDeviceTest`: start recognition, cancel it from the progress callback, then recognise the same page again and assert the words.
10. **OCR-10 (Low): Tesseract's memory is kept for the life of the engine process.** `TesseractRecognizer.kt:41`, `engine/remote/EngineService.kt:43-47`.
    - **What is wrong:** `close()` is never called. The model and Tesseract's working memory stay in `:engine` until the process dies, and they count towards the RSS cap of later Merge and Compress jobs in that process.
    - **Fix:** call `close()` when no OCR request has come for a minute or so, or before tool jobs.
11. **OCR-11 (Note): the hOCR text is built and thrown away on every page.** `TesseractRecognizer.kt:58`.
    - **What is wrong:** each page's hOCR string, several times the size of the plain text, is built and then dropped.
    - **Fix:** none needed for correctness. It is the cost of the binding's only call with a monitor. Mention it in the KDoc.
12. **OCR-12 (Note): the engine's reply file is read and checked twice.** `RemoteEngine.kt` (`ocrPage`) and `PdfReader.kt` (`ocr`).
    - **What is wrong:** both read the same file, up to 600 KB, and run the same strict UTF-8 check: double work per page.
    - **Fix:** none needed; the second check is defence in depth. A comment saying so would help.
13. **OCR-13 (Note): the About screen credits MuPDF but not Tesseract.** `ui/about/AboutScreen.kt`.
    - **What is wrong:** the licences do not require a credit line. Apache-2.0, BSD-2, IJG (its "based in part on the work of the Independent JPEG Group" sentence is present) and libpng are met by `THIRD_PARTY_NOTICES.md`, which About shows. Tesseract and Tesseract4Android ship no NOTICE file, so nothing more is owed. All of these licences can be combined with the AGPL.
    - **Fix:** a line "Text recognition: Tesseract (Apache 2.0)" next to the MuPDF credit would match the README.

**Checks that held:**
- `OcrPageOp` against `RenderPageOp`, line by line: the same `openForReader` with the same `ScanMemo` key and password, the page index, `checkPageAnnots`, `RenderImageGate` (memoised and shared), the same bounds and `pageDimsOf`, the same cookie and watcher, and the same classification of failures.
- `scaleFor`: double arithmetic, then shrunk until the ceil-ed size is within 12 M pixels and 30,000 px a side. No overflow from tiny, huge or very elongated pages. Rotation comes from `Page.getBounds`.
- Tesseract gets `stride == width` bytes, with the size checked against `w × h`.
- The document, page and pixmap are freed before recognition. `out` is deleted on every `Err` on both sides.
- `EngineServer.checkPaths` covers both paths. The reply size is checked before the read. UTF-8 is decoded strictly. Units are compared.
- `clear()` runs in `finally`, so no result survives into the next page or document. With LSTM only, no adaptive state carries over between pages.
- `OcrModel.install`: an atomic rename from a hashed temporary file, which is deleted in every case. Only one `:engine` process exists, so two installs cannot race.
- `OcrLimits.clean` and `DocxWriter`: surrogate pairs are never split, at the 16,384-character split or at the cut. Text is escaped in every position. The zip parts and content types are correct.
- The share file name: a `..` name falls back to `document.txt`. `/ \ :` are removed. The directory is a random UUID under `cache/shared/` only.
- The borrowed document is never closed. The owned one is closed in `abandon` on every path, including `onCleared`, a new pick, reset and cancelling the password. The hand-off slot is taken once (`LaunchedEffect(vm)` survives rotation and finds it empty).
- "Open with" while the tool is on top pushes a second reader and leaves the first reader's document open.
- No saved state is used. Copy and inline share stay at or under 100,000 characters. Save streams. The preview shows at most 10,000 characters per page in a lazy list.

### Docs statements to correct

| Where | Statement | Problem | Corrected wording |
| --- | --- | --- | --- |
| `PRIVACY.md` (and the asset and HTML copies) | "The app reads the PDF once and keeps a copy in its private cache, as the reader does, and deletes that copy at the same times." | Wrong for the reader entry, which makes no copy. The tool's deletion times also differ from the reader's: the copy is deleted when you choose another PDF, before the new one opens (OCR-8). | "When you choose a PDF in Extract text, the app reads it once and keeps a copy in its private cache. The copy is deleted when you leave Extract text, choose another PDF or tap Extract from another PDF. When you start Extract text from the reader, it uses the reader's copy, which the reader deletes as usual." |
| `PRIVACY.md` | "The text of each page passes through a file in the app's private cache that is deleted at once." | Imprecise. The file is deleted once it has been read, on every outcome; one left by a crash goes with the document's folder. | "…passes through a file in the app's private cache that is deleted as soon as it has been read." |
| `PRIVACY.md` | "kept only in memory while its result screen is open" | The text stays in memory while Extract text remains in the back stack: in the background, or under a reader opened from another app. | "kept only in memory until you leave Extract text" |
| `docs/play-listing.md` | "Offkit must stay open until it is done." | Unproven. The run is tied to the screen. Leaving the screen stops it; switching apps does not, but Android may then kill the process. | "Leaving Extract text stops it; if you switch to another app, Android may stop it." |
| `security/engine-audit.md`, "Cancel" | "Tesseract stops at its next check." | Incomplete (OCR-4). | Add: "The monitor runs only during word recognition; a cancel during thresholding or layout analysis waits for it, and after `cancelGraceMs` (2 s) the client kills the engine." |
| `security/engine-audit.md`, "Model install" | "checked on each install call, that is once per engine process" | True only when set-up succeeds. | Add: "…and again on every request while initialisation keeps failing (OCR-5)." |
| `security/platform-audit.md`, "Not verified" | "The Extract text screen, the reader's menu entry, the 'not added to Recent files' rule and the per-run limit: not on `ocr` at `99d4061`." | Now on `ocr`. | "Checked at `2b8db5c` by reading: `saveDocx` records nothing in Recent files; the run stops at 5,000,000 characters (`ExtractLimits.MAX_TOTAL_CHARS`)." |
| `README.md` | "Pages that carry their own text use it" | Hides the 50-character rule (OCR-1). | "Pages that carry at least a few lines of their own text use it" (or state the rule once OCR-1 is decided). |

`cmp PRIVACY.md app/src/main/assets/PRIVACY.md` and `cmp THIRD_PARTY_NOTICES.md app/src/main/assets/THIRD_PARTY_NOTICES.md`: identical.

### Most valuable missing tests

1. A JVM test of `OcrModel.install`: first install; reuse; a corrupted target is replaced; a truncated asset, a too-long asset or a wrong hash leaves no `.tmp` and no target; a read-only directory gives `IOException`.
2. `OcrPageOpTest`: a page over the image gate and a page over the per-page annotation bound, refused with `OutOfMemory` and the recogniser never called. Today the parity with `RenderPageOp` holds only by reading.
3. A device test that cancels and then recognises again (OCR-9), plus one real recognition in a release (R8) build.
4. ViewModel tests: a new pick from Ready that fails or is cancelled (OCR-8); `shareFailed`; `COPY_FAILED`; Back during Save; process death with the OCR route on top of a reader.
5. A view-model test for a scan with a footer text layer (OCR-1), once the rule is decided.

Everything else important is tested against the real host MuPDF. The recogniser is always the fake.

### Not verified

- Review areas from the brief not covered in depth because of the turn limit:
  - accessibility of the new screens;
  - the Home card and the icons;
  - every test file except the names of the OCR tests;
  - `EngineWire` decoding beyond the diff;
  - the full licence texts in `THIRD_PARTY_NOTICES.md` (only spot-checked: the IJG sentence, and no NOTICE files);
  - `docs/privacy/index.html` against `PRIVACY.md` (the HTML was not compared);
  - the clipboard on each API level 26 to 36.
- Tesseract, Leptonica and the JNI binding on any device or emulator, in debug or release (R8). The native cancel-flag reset (OCR-9). Memory and time on a phone.
- WhatsApp's message length limit (OCR-2) and the behaviour of real share targets, clipboard and save providers.
- Whether the prebuilt `.so` files match the tagged source. No CVE query for Tesseract 5.5.1, Leptonica 1.85.0, libjpeg 9f or libpng 1.6.48.
- That `.docx` files open in Word, LibreOffice or Google Docs. By reading, the package is a valid minimal WordprocessingML package.
- Accessibility with TalkBack.

### Risks

- The scanned-page heuristic (OCR-1) decides most of the feature's perceived quality.
- One engine thread serves the reader and OCR. A 180 s OCR page blocks the reader below it, which is invisible while the tool is on top.
- Tesseract's native code is a second large native code base in `:engine`. It is reached only with raw pixels from MuPDF, but it was never fuzzed, and the model file is code-like input (pinned by hash).

### After the review (F1)

2026-11-27, written in F3 from the commit and the F1 worker's report; not part of review T6.

- **Why.** The owner's first phone test (debug build `2b8db5c`) showed real Tesseract reading printed text well, while signatures, logos and handwriting came out as garbage lines.
- **What F1 changed (`112c5fb`).** `TesseractRecognizer` now reads words with Tesseract's result iterator, each with its confidence, after the same `getHOCRText` recognition (the hOCR string is still built and discarded, now said in the KDoc: OCR-11). `OcrConfidenceFilter` keeps a word at confidence 40 or above, or at 20 or above when the other words of its line average 80 or more, and drops lines left without a letter or digit. `OcrPageOp` writes the filtered text followed by the full text to the reply file; the reply carries both lengths, `OcrLimits.readTexts` checks both on the client, and `MAX_FILE_BYTES` doubled to 1,200,000. `ReaderOcr.Ok` gained `fullText`. The result screen's "Show uncertain text" switch, which shows and exports the full text, is F2, being built.
- **Tuning (desktop Tesseract 5.5.0, the app's `eng` model; never measured on a phone).** Clean print: 0 of 1,008 words dropped on one page, 3 of 497 on another; the three were two words with an apostrophe that Tesseract scored near 0 and one Markdown link fragment. On the sample scan (six pages) 60 of 401 words were left out. Logo text that Tesseract scores at medium confidence still gets through, and some real handwritten or superscript text is removed from the default view. The sample is small: one scan and two clean pages.
- **Not reviewed.** F1 has had no independent review. The findings of T6 other than OCR-11 still stand; OCR-9 now has a device test in `OcrOnDeviceTest` that has not been run.
- **Docs.** F3 applied the eight "Docs statements to correct" above, after checking each against the code at `112c5fb`, and described F1 in `README.md`, `docs/play-listing.md`, `PRIVACY.md` (with its two copies) and `security/engine-audit.md`.

## Review (Enhanced OCR engine, branch ocr-paddle)

2026-11-28. An independent review of branch `ocr-paddle` at `d253f0c` (`git diff df56ba0..d253f0c`: 63 files, +4,036/-53). It adds the "Enhanced" engine: PP-OCRv5 mobile on ONNX Runtime 1.32.0, in `:engine`. The reviewer did not write any of it and changed no product code. The scratch tests behind the measurements below have been deleted.

**Summary.** Gate: `./scripts/verify.sh` on `d253f0c` (this worktree) ends **`VERIFY OK`** (`BUILD SUCCESSFUL in 8m 28s`). The pure-Kotlin pipeline matches the Python prototype on six more synthetic pages, and it held up against every hostile input tried. Isolation holds: ORT is only in `engine/`, and the provider and permissions are removed in both APKs, with verify.sh checks that bite. Nothing found breaks a standing rule *today*. Two problems keep this from being releasable as built: the stock AAR carries a complete telemetry stack that is only switched off (PD-1), and the notices are incomplete (PD-2). The engine has never run on a device. Counts: 0 High, 4 Medium (PD-1, PD-2, PD-5, PD-10), 9 Low (PD-3, PD-4, PD-6 to PD-9, PD-11 to PD-13). IDs follow the order in which the findings were found, so read the Medium ones first.

### Findings

**PD-1 (Medium): the stock AAR ships a complete telemetry stack (Java uploader, native 1DS client, SQLite offline store). Only the manifest removal and the missing INTERNET permission keep it off.**
Evidence: the AAR's `classes.jar` (SHA-256 `8e8dbb41…`, the same file as the prototype's download) holds `ai.onnxruntime.TelemetryInitializer` and `ai.onnxruntime.telemetry.{HttpClient, HttpClientRequest$Factory$AndroidUrlConnection, ConnectivityCallback, PowerInfoReceiver, Request}`. `javap -p -c` shows `HttpClient` reading `Settings.Secure` `android_id` (`calculateID`), the locale, the time zone and the device class. It registers a network callback and a `BATTERY_CHANGED` receiver, and it calls the native `setCacheFilePath` with a path under `java.io.tmpdir`. `libonnxruntime.so` (arm64-v8a) exports `Java_ai_onnxruntime_telemetry_HttpClient_*`. It contains `https://mobile.events.data.microsoft.com/OneCollector/1.0`, `telemetry_1ds.cc` and an SQLite events table (`CREATE TABLE IF NOT EXISTS events (record_id TEXT,tenant_token TEXT NOT NULL,…payload BLOB)`). It also contains the message "Android telemetry is unavailable because the 1DS Java HttpClient was not initialized". It imports no `socket`/`connect`/`getaddrinfo`: the upload goes through Java `HttpURLConnection`. Only `TelemetryInitializer.onCreate` constructs `HttpClient`. No other class in the jar references the telemetry package or `TelemetryInitializer`. `libonnxruntime4j_jni.so` names no telemetry class. So with the provider removed, nothing in our code path reaches the Java uploader. The native client then has neither an HTTP transport nor a cache path.
Why it matters: privacy is the app's main promise. The guarantee rests on three things: a `tools:node="remove"` line, the absence of INTERNET, and strings-level reading of a 36 MB closed build. A future AAR bump, a manifest-merge change or an added library could revive it. `env.setTelemetry(false)` exists (`OrtEnvironment.setTelemetry(Z)` calls native `setTelemetry(JJZ)`, which calls `DisableTelemetryEvents`). It is called after `getEnvironment()`, though, so any event raised while the environment is created is not covered by it.
Fix: before any release, build ONNX Runtime from source as a minimal build without telemetry (HANDOFF-NEXT already says so), or strip `ai/onnxruntime/telemetry/**` and `TelemetryInitializer` from the jar at build time. Add a verify.sh check that the dex has no `Lai/onnxruntime/telemetry/` class.

**PD-2 (Medium): third-party notices for ONNX Runtime are incomplete.**
Evidence: `THIRD_PARTY_NOTICES.md` §6 says "this list does not yet name them one by one". The AAR's `classes.jar` carries `META-INF/LICENSE-1DS` (Apache-2.0, the Microsoft 1DS SDK), and our notices do not mention it. The desktop jar of the same release carries `ThirdPartyNotices.txt` (341,120 bytes): protobuf, abseil, Eigen (MPL-2.0), flatbuffers, re2, onnx, SafeInt, nlohmann/json, Boost, among others. The .so also embeds SQLite and Dawn/Tint strings.
Why it matters: BSD/MIT/Apache components ask for their notices in a binary distribution, and MPL-2.0 (Eigen) asks that recipients be told where the source is. Shipping as is would not comply.
Fix: bundle ORT's `ThirdPartyNotices.txt` for v1.32.0 and `LICENSE-1DS` in `assets/`, and reference them from §6. A minimal source build would shrink the list.

**PD-3 (Low): verify.sh's isolation check can be passed by a fully qualified name.**
Evidence: `scripts/verify.sh` (new block after the Tesseract check) fails only on `ai.onnxruntime` outside `engine/`. Inside it, the check catches only an `import` line (`^import ai\.onnxruntime`). A call such as `ai.onnxruntime.OrtEnvironment.getEnvironment()` in `engine/MuPdfEngine.kt` passes. Nothing checks that UI code avoids `PaddleRecognizer` or `OrtPaddleModels`, which load ORT.
Fix: grep for `ai\.onnxruntime` in every file under `src/main` except `OrtInference.kt`. Also fail on `PaddleRecognizer`/`engine.ocr.paddle` references outside `engine/`.

**PD-4 (Low): "Better on faded text and handwriting" is stronger than the measurement.**
Evidence: `strings_ocr.xml` `ocr_engine_enhanced_note`. The prototype's RESULTS.md counts 9–11 of 36 handwritten words read (Tesseract: 0), and README.md:12 says handwriting is not read reliably.
Fix: "Often better on faded or low-quality scans; slower".

**PD-5 (Medium): the release APK grew from 50.2 MB to 144.5 MB. The telemetry classes ship in it.**
Evidence: `app/build/outputs/apk/release/app-release-unsigned.apk` is 144,540,077 bytes (T6 measured 50,210,568), and `app-debug.apk` is 149,059,181 bytes. `libonnxruntime.so` alone is 36,307,784 (arm64-v8a) plus 44,970,184 (x86_64) bytes, stored uncompressed. The release dex has 12 `Lai/onnxruntime/telemetry/` class references: R8 is off, so nothing is stripped.
Why it matters: +94 MB for an optional, experimental engine roughly triples the download, and it contradicts the listing's "a small set of PDF tools".
Fix: the minimal ORT build from PD-1, plus ABI splits or an App Bundle (arm64-v8a alone is +36 MB with the stock library). Or ship Enhanced as a separate download, which conflicts with "no network": an owner decision.

**PD-6 (Low): the paragraph rule merges a heading into its first paragraph, and it never breaks on indentation alone.**
Evidence: `ReadingOrder.paragraphStarts` (`ReadingOrder.kt`) breaks only when the pitch is over 1.4x the median *and* the gap is at least 0.5x the *taller* row's height. Take a 60-px heading 20 px above 40-px body lines (pitch 50). The pitch is 70 = 1.4x the median, which is not "over 1.4x", and the gap (20) is under 0.5 x 60. No break. Results of the scratch test are below.
Fix: compare the gap with the *shorter* row's height (or the median line height), and treat a row whose height differs from its neighbour's by more than 1.3x as a break.

**PD-7 (Low): XY-cut stops cutting after 40 levels, and its peeling order makes that reachable.**
Evidence: `ReadingOrder.xycut` takes the first of equal widest gaps, so uniformly spaced rows are peeled one per level, and `MAX_DEPTH = 40` makes everything below the 40th cut a single leaf. If the leaf holds a two-column part, `rows()` merges the columns line by line.
Fix: when several gaps tie, cut at all of them in one step (as the rows-only branch already does), or recurse on the larger side iteratively.

**PD-8 (Low): the engine choice is lost on process death and is not part of the restored state.**
Evidence: `OcrViewModel` doc: the engine "is never saved (a new process starts with Standard)"; `_engine = MutableStateFlow(TESSERACT)`. A user who chose Enhanced, went to another app and came back after process death sees Standard selected without notice. Text is deliberately not saved, so no result is restored with a wrong engine label. A rotation keeps the choice (the ViewModel survives).
Fix: keep the engine (not text) in `SavedStateHandle`. It is not sensitive.

**PD-9 (Low): the line-level filter drops whole correct lines.**
Evidence: `PaddleConfidenceFilter.MIN_LINE_CONFIDENCE = 80`; every word carries its line's mean score (`PaddlePipeline.recognize`). The prototype's RESULTS.md records that one whole printed sentence was lost at 0.8 because a handwritten numeral in it pulled the line score down.
Fix: score each word from its own characters' probabilities (`Decoded.probs` is already per character; split on the space class), and filter words as for Tesseract.

### Item 1 in plain words (network and telemetry)

In the built APKs (debug and unsigned release) no permission is declared (`aapt2 dump permissions` prints only the package). The only components are MainActivity, EngineService, FileProvider and InitializationProvider (`aapt2 dump xmltree`). verify.sh would fail if INTERNET came back (`verify.sh` §1 fails on any `uses-permission`), and if the telemetry provider came back (§2c compares the exact component list). The provider removal sits in `src/main`, so every variant inherits it. The androidTest APK was not inspected.

The code that can still run is ONNX Runtime's native library and its JNI binding, in `:engine` only. The Java telemetry uploader (`ai.onnxruntime.telemetry.HttpClient`) is in the APK, but only the removed provider constructs it. That uploader is the part that reads `android_id`, registers a battery receiver and a network callback, and gives the native side a cache file path. Without it, the native 1DS client has no transport and no storage path, and it says so in its own log string. The .so imports no socket functions, and the app has no INTERNET permission, so the kernel would refuse a socket anyway. Nothing writes identifiers or queue files on this path, as far as static reading shows.

Residual risk: (a) the conclusion about the native side comes from strings and symbols, not from running it. That covers the 1DS client staying inert without a Java client, and whether it makes an in-memory or on-disk SQLite store with a default path. A device run should list `:engine`'s files (`run-as … find`) after an Enhanced OCR. (b) `setTelemetry(false)` runs after the environment is created. (c) The whole guarantee hangs on one manifest line and one missing permission (PD-1).

**PD-10 (Medium): the time limit and the memory on a phone have never been measured; the 180 s limit is a guess.**
Evidence: HANDOFF-NEXT ("Never run on a device"). Host times through the real models, from a scratch JVM test: 1.8–3.6 s per page (degraded-300 2.2 s, clean-300 2.9 s, twocol-150 3.6 s with 124 boxes). Recognition costs about 0.03 s per box on the host. A dense page or a hostile one (4,000 boxes means 667 recognition calls of 6 crops) could plausibly pass `EngineLimits.ocrTotalMs` = 180 s on a phone 3–10x slower than the host. That is an estimate: the page would become an Err after three minutes. Memory in `:engine`, also an estimate: the 300 dpi page gray is 8.7 MB. The detection input is a Java `FloatArray` (22 MB for A4), and `FloatBuffer.wrap` on a heap array makes ORT copy it into native memory (another 22 MB). Then come the 1600x1216 output (7.8 MB), the label `IntArray` (7.8 MB) and ORT's CPU arena for the detection activations (likely 100–300 MB native, kept after the call because the arena is not shrunk). Tesseract's ~40–80 MB stays loaded once used. Total: plausibly 250–450 MB in `:engine`, and a low-memory phone may kill it.
Fix: run `OcrOnDeviceTest` and a timing run on a low-end arm64 phone before exposing the option. Pass a direct buffer allocated once to `OnnxTensor.createTensor`. Consider arena shrinkage (run option `memory.enable_memory_arena_shrinkage`), or close the sessions when the OCR screen is left.

**PD-11 (Low): docs that would be wrong if this shipped.**
- README.md:3 "it requests no permissions, never connects to the internet, and has no ads, accounts or tracking": still true of behaviour, but the APK now contains disabled tracking code (PD-1). That is worth one honest sentence in PRIVACY.md.
- README.md:12 "the page is recognised on the phone with Tesseract OCR (English only)": there are now two engines.
- README.md:40 names only the Tesseract model hash. verify.sh now also checks the three `assets/paddle/` hashes and ORT's libraries.
- README.md:44: the licence paragraph omits ONNX Runtime (MIT) and the PP-OCRv5 models (Apache-2.0).
- PRIVACY.md:48 and docs/privacy/index.html:78 "with an English language model that comes with the app. The first time, the model is copied from the app into its private storage": wrong for Enhanced. Its two models are memory-mapped from the APK and never copied. ONNX Runtime and its disabled telemetry are not mentioned.
- docs/play-listing.md:13 "a small set of PDF tools" against a 145 MB APK (PD-5); line 22 says nothing of the engine choice. Lines 28–30 are still true.
- THIRD_PARTY_NOTICES.md §6: incomplete (PD-2).

**PD-12 (Low): tests that assert too little.**
- `PaddleOrtEndToEndTest` checks CER bounds and paragraph breaks on three pages only. No test compares the pipeline with the prototype on the degraded, serif, table or clean pages; this review did that by hand (below).
- No test feeds NaN/Inf maps, a recognition output of the wrong size or a detection output of the wrong shape, though the code handles them (scratch results below).
- No test covers `PaddleRecognizer` when the asset is missing or an `Error` (`UnsatisfiedLinkError`) is thrown at load. Reading the code: `init()` wraps only `Exception` (`PaddleRecognizer.kt`, `catch (e: Exception)`), so an `Error` escapes. `OcrPageOp.run` catches `Throwable` (`classifyRenderFailure(t)`), so the page still ends as a clean `Err`. The next page retries; after a failed static initialiser that becomes a `NoClassDefFoundError` each time, which is still a clean per-page error.
- The new verify.sh checks were not exercised with a failing case. This review traced them (§1 permissions, §2c components, the ABI count of 4, the `stored` check). Each would fail if INTERNET, the provider, a third ABI or a compressed model came back.

**PD-13 (Low): the OCR-1 50-character rule hides engine differences.**
Evidence: a page whose text layer has 50 or more non-space characters reaches neither engine, and `OcrResult.recognised` stays false, so "Try the other engine" is hidden (`OcrResultScreen.kt`, `if (result.recognised)`). That is right for real text pages. A scan with a scanner footer (OCR-1), though, gives the same text under both engines with no button, and the user cannot tell why Enhanced changed nothing.
Fix: part of fixing OCR-1. Say in the summary when a page used its own text layer.

### Robustness (item 3), scratch JVM test with fake inference

- **Sizes.** `PaddlePipeline.detSize`: 30000x40 → 1600x32, 40x30000 → 32x1600, 1x1 → 32x32, 4000x3000 → 1600x1216. All products fit in `Int`, and the largest detection tensor is 3x1600x1600 floats. `recognize` checks `gray.size` against `width.toLong() * height`. The crop width is capped at 3,200 (`BoxSampler.MAX_WIDTH`), so a batch is at most 6x3x48x3200 floats. Sampling indices are clamped (`maxX = rw - 1.001`, `xj = min(xi + 1, rw - 1)`). In the box-average branch `rw = regW / f`, so `bx0 + f <= rx1 <= pw`. No out-of-range read was found.
- **Worst case.** A 1600x1600 map with 53,200 separate blobs, on a 4960x4960 page: the cap keeps 4,000 boxes. Labelling plus post-processing took 296 ms, the full recognise with a fake model 464 ms (667 recognition calls), reading order alone 12 ms. Nothing quadratic shows at this size: `ReadingOrder.rows` is O(n x rows), and the rows-only branch's `cuts.count` is at most 16 M steps.
- **Hostile model output.** Detection maps with NaN, +Inf, -Inf or 1e30 in every 7th pixel, and recognition outputs of the same values: no exception and no lines, because NaN fails `>` and the argmax keeps the blank. A recognition output shorter than its shape throws `IllegalArgumentException("recognition output [1, 10, 438] for 1 crops")`, which `OcrPageOp` turns into a per-page Err. A detection shape mismatch is caught by the `require` in `detect`.
- **Cancellation.** Checked around each model call, every 32 rows while labelling and between post-processing passes. The lag is one uninterruptible model call: 0.3–0.65 s on the host, per HANDOFF-NEXT, and an estimated several seconds on a phone.
- **State and threads.** The sessions are kept for the life of `:engine`. `PaddleRecognizer.close()` frees them but production never calls it; process death frees them. `EngineServer` runs every request on one `newSingleThreadExecutor` worker, so two OCR requests never overlap and the non-thread-safe `pipeline` field is safe. The pipeline holds no buffers between calls.
- **Missing asset.** `mapAsset` falls back to `assets.open`, which throws `FileNotFoundException`, an `IOException` that is rethrown as is: the page ends as `Err(Io)`.

### Kotlin versus Python (item 4)

Both ran on the same machine with the shipped models, the en dictionary, det side 1600, oriented boxes and 4 threads: `paddle_min.py` with `eval_ocr.xycut`, against `PaddlePipeline` in a scratch JVM test. Six synthetic pages not used by the tests: degraded-300, serif-300, table-300, clean-300, twocol-150, degraded-150.

Box counts (30/30/154/59/124/30), the set of box texts and the word sequence in reading order are **identical** on all six. Box extents agree to 1 px, and scores agree to 4 decimals. The only difference in the line text is a double space in one table row in Python (an empty box joined with a space), which Kotlin collapses. The constants match the prototype: mean/std, 1/255, DB 0.3/0.6/1.5, min size 3, recognition height 48, minimum width 320, batch 6, labels blank + dictionary + space. Both misread the same table cell (`…lgpl-3.0.erBtml`): a model limit, not a port bug.

New paragraph rule: 2 breaks on each prose page, 1 on twocol-150, 0 on the table. Every line passed the 80 filter on these clean synthetic pages, so the filter was not exercised.

Paragraph rule on hand-built layouts (`ReadingOrder.paragraphStarts`):
- A 60-px heading 20 px above body text: **no break** (PD-6).
- 2+2 lines with a blank line between: a correct break.
- Body text followed by a table at 1.5x pitch: no break between them.
- A paragraph marked only by indentation: no break.
- A right-aligned line after left-aligned lines: a break. The rows do not overlap, so the rule reads it as a column change. A signature line becoming its own paragraph is acceptable.

### Engine choice and UI (item 5)

- **Default:** unchanged, `TESSERACT` in `EngineRequest.OcrPage`, `PdfReader.ocr` and `OcrViewModel`.
- **On the wire:** a missing `ocrEngine` field means Tesseract, and an unknown name is a malformed request (`EngineWire.kt`, `requireNotNull(OcrEngineKind.fromWire(name))`).
- **Filter:** each engine has its own rule (`ocrTextRuleFor`).
- **"Try the other engine":** asks before discarding unexported text (`OcrScreen.kt`, `onTryOtherEngine = { confirmDiscard(vm::tryOtherEngine) }`). It is ignored while busy, and it takes the result's engine rather than the radio button's, so it always switches.
- **Rotation and process death:** a rotation keeps the engine; process death resets it (PD-8).
- **Text-layer pages:** identical under both engines, because neither runs.
- **Strings:** fine apart from PD-4.

### Not verified

- Anything on a device: the AAR's native libraries on arm64, `AssetManager.openFd` mapping, the removed provider at runtime, files written by `:engine` (the native 1DS/SQLite path: check with `run-as app.venkat.offkit find .` after an Enhanced OCR), speed, native memory, cancellation lag, `OcrOnDeviceTest`, emulator and isolation smokes (no KVM).
- A disassembly of `libonnxruntime.so` (strings and symbols only). Whether `getEnvironment()` emits an event before `setTelemetry(false)` runs.
- The androidTest APK's merged manifest. R8 with `-keep class ai.onnxruntime.**` (R8 is off).
- Whether PaddleOCR or RapidOCR ship a NOTICE file that Apache-2.0 §4(d) would require reproducing (no network here). The Apache text (H) is present, and the models are unmodified.
- The unit test totals of this gate run: only `VERIFY OK` and exit 0 were read.

### Decisions for the owner

1. Ship Enhanced only on a minimal from-source ONNX Runtime without telemetry (PD-1, PD-5)? Or accept the stock AAR, with telemetry code present but unreachable, and say so in PRIVACY.md?
2. Is +94 MB (+36 MB arm64-only) acceptable for an experimental option, or should Enhanced wait for a smaller build or ABI splits?
3. A line-level or a word-level filter for Enhanced (PD-9)?
4. Keep "Enhanced (experimental)" visible in a release before any device timing (PD-10)?

### After the review (R1)

2026-11-28. R1a built ONNX Runtime 1.32.0 from source (minimal, no telemetry, only the two models' operators); R1b put it in the app (`app/libs/`, `scripts/build-onnxruntime.sh`), shipped the models as `.ort` and tightened verify.sh. Debug APK 74,381,364 B, unsigned release 69,670,697 B (were 149,059,181 and 144,540,077). `./scripts/verify.sh` ends `VERIFY OK` (1,118 unit tests, 0 failures, 7 skipped).

- **Closed: PD-1.** No telemetry code ships: the AAR has no `TelemetryInitializer` or `ai.onnxruntime.telemetry` class, its manifest has only `uses-sdk`, and `libonnxruntime.so` has no `events.data.microsoft.com`. verify.sh now pins the AAR's SHA-256, fails on a Maven ONNX Runtime Android coordinate, on any dex class named like `telemetry`, and on that endpoint string in either ABI's `.so`.
- **Closed: PD-2.** `THIRD_PARTY_NOTICES.md` section 6 names every component linked in this configuration with its licence text (W to AC), including Eigen's source location (MPL-2.0) and the NDK's Apache-2.0 WITH LLVM-exception text for libc++.
- **Closed: PD-5,** as far as size goes: the native library is 3.1 MB (arm64-v8a) and 3.0 MB (x86_64) instead of 36.3 and 45.0 MB. ABI splits / an App Bundle remain an option, not done.
- **Closed: PD-3.** The MuPDF, Tesseract/Leptonica and ONNX Runtime guards search every file under `app/src/main` (except `assets/`) for the package name anywhere in a line; only `OrtInference.kt` may name `ai.onnxruntime`; `PaddleRecognizer`/`OrtPaddleModels`/`engine.ocr.paddle` may not be named outside `engine/`.
- PD-12's last point (new checks never shown to fail) is closed for the checks touched here: each was made to fail by a temporary edit, reverted.
- **Still open:** PD-4, PD-6 to PD-11 (PD-11's PRIVACY/README/listing lines were not edited in this round), PD-12's missing tests, PD-13. New: the source was fetched from the `intel/onnxruntime` fork by full hash because the official repository answered 404 here; the build must be repeated from the official repository before a release. The minimal libraries have never run on Android, and arm64 numerics are unverified.

## Review (R1/R2/D1 round, branch ocr-paddle)

2026-11-29. Independent review of `092ee29..18dcb3b` (R2 c7c9e11, R1b 78750e6..006a852, D1 18dcb3b). PD-1..PD-13 are not repeated unless these commits made them worse. No device or emulator was available.

### Findings

**RD-1 (Medium): D1 makes an engine that has never run on Android the default.** `app/src/main/java/app/venkat/offkit/feature/ocr/OcrViewModel.kt:54` (`MutableStateFlow(OcrEngineKind.PADDLE)`).
The minimal `libonnxruntime.so` has not run on any Android ABI. arm64 numerics (KleidiAI/MLAS paths) are unverified. PD-10 (time and memory on a phone) is still open. Before D1, these risks hit only users who picked Enhanced. Now they hit every first run of Extract text. If the native library fails to load, every page fails. It is a clean per-page `Err` (`OcrPageOp.run` catches `Throwable`, PD-12), and the result does offer "Try the Standard engine", because failed pages count as recognised. A native crash in `:engine` (SIGSEGV in a kernel) is different: the run stops with `EngineCrashed`, the next run uses Enhanced again, and nothing points the user to Standard.
How confirmed: by reading (OcrViewModel.kt:276-295, OcrPageOp.kt:72-83, PaddleRecognizer.kt:51-57) and the HANDOFF-NEXT "Never run on a device" paragraph. The crash path cannot be tested without a device.
Fix: run `OcrOnDeviceTest` and a timing run on a low-end arm64 phone before a release with this default. Or, after an `EngineCrashed`/load failure on Enhanced, switch the choice to Standard for the session and say so.

**RD-2 (Medium): user-facing docs now misdescribe the default engine (PD-11, made worse by D1).** `README.md:12` says pages are "recognised on the phone with Tesseract OCR". `PRIVACY.md:48` (and `app/src/main/assets/PRIVACY.md:48`, `docs/privacy/index.html:78`) says "an English language model that comes with the app. The first time, the model is copied from the app into its private storage". For the default engine, none of this holds: the default is now Enhanced, its two models are memory-mapped from the APK and never copied, and it runs on ONNX Runtime. The PD-11 points were "would be wrong if this shipped" for an option. They are now wrong for the default path, and the PRIVACY text ships inside the app.
How confirmed: by reading (README.md:12; PRIVACY.md:48 sentences 5-6).
Fix: describe both engines in README, PRIVACY (both copies), the privacy page and the listing. Name Enhanced as the default, with memory-mapped models and no copy.

**RD-3 (Low): verify.sh has a sibling of the b3c9381 pipefail bug.** `scripts/verify.sh:203`: `if grep -E '^lib/' <<<"$entries" | grep -qvE '^lib/(arm64-v8a|x86_64)/'; then fail ...`. Under `pipefail`, `grep -q` exits at the first disallowed line. The producer can then die of SIGPIPE, the pipeline returns 141, the `if` is false, and the check passes. Today the `lib/` list is a few hundred bytes, written in one `write()`, so the check does catch a bad ABI. Past the stdio buffer it does not. `scripts/verify.sh:263` (`unzip -Zv ... | grep -qE 'stored'`) has the same pattern, but there it can only fail spuriously, never pass vacuously.
How confirmed: by running a `bash -c 'set -o pipefail; ...'` reproduction of line 203. A `lib/mips/libbad.so` line followed by 20,000 allowed lines gave "MISSED" 3 of 3 times. A two-line list gave "caught".
Fix: capture first (`bad="$(grep -E '^lib/' <<<"$entries" | grep -vE '...' || true)"; [[ -z "$bad" ]] || fail`), or use `grep -c` as in b3c9381. Do the same at line 263.

**RD-4 (Low): the telemetry-endpoint check covers one library and swallows tool failure.** `scripts/verify.sh:235-241`. Only `lib/$abi/libonnxruntime.so` is scanned, not `libonnxruntime4j_jni.so` or the other native libraries. `strings` reads 7-bit strings only (no `-e l`). Because of `|| true`, a failing `strings` reads as "0 matches". The check can fail: the stock Maven 1.32.0 `libonnxruntime.so` (arm64) gives 2 matches for `events.data.microsoft.com|OneCollector`, and the committed one gives 0.
How confirmed: by running `strings -a` on both AARs, unpacked in fresh scratch directories.
Fix: loop over every `lib/*/*.so` in the APK, and check the exit status of `strings` separately from the grep count.

**RD-5 (Low): nothing guards 16 KB page alignment.** The AAR's four `.so` files have every `LOAD` segment aligned to 0x4000 (`readelf -lW`). verify.sh has no ELF-alignment or `zipalign -c -P 16` check, so a future AAR rebuild or a packaging change could regress silently. APK zip alignment was not checked (not checked: the gate's APKs were not inspected).
How confirmed: by running `readelf -lW` on the AAR's libraries; reading verify.sh (`grep -n align` finds nothing).
Fix: add a `readelf` LOAD-alignment check on each APK `.so`, and `zipalign -c -P 16 4` on both APKs.

**RD-6 (Low): build-onnxruntime.sh claims reproducible timestamps that the committed AAR does not have.** `scripts/build-onnxruntime.sh:63-64` ("Reproducibility: fixed timestamps for Gradle/zip"; `SOURCE_DATE_EPOCH=1763013131`, 2025-11-13). The committed AAR's zip entries are dated 2026-11-28 18:06, the build time (`unzip -l`). Only the inner `classes.jar` has fixed (1981) times. A rebuild cannot reproduce the pinned SHA-256 `78a97fed...`. HANDOFF-NEXT honestly says "Byte-identical rebuilds have not been tested", but the script comment overclaims.
How confirmed: by running `unzip -l` on the committed AAR.
Fix: drop the claim, or re-zip the AAR with fixed mtimes and sorted entries in the `aar` step.

**RD-7 (Low): the script does not show how the Java telemetry classes and provider were left out.** `scripts/build-onnxruntime.sh:146-160` (`step_aar`). The stock AAR has 13 `ai/onnxruntime/telemetry`/`TelemetryInitializer` classes and a provider. The committed AAR has neither: 71 vs 84 classes, and its manifest has only `uses-sdk` (confirmed). The Gradle call passes no telemetry-related property, and `--no_telemetry` is a native build flag. The script was edited after the build and not re-run. So it is not shown that the script as written reproduces a telemetry-free AAR. The upstream `java/build-android.gradle` was not available offline (not checked). Two smaller points: `JAVA_HOME` is forced (line 51) although the header lists environment overrides, and the "about 30 minutes" figure was not checked.
How confirmed: by reading. verify.sh's dex, manifest and component checks would catch a regression after `install`.
Fix: when the official-remote rebuild is done, run the script end to end exactly as committed and diff its `out/` class list and manifest against the committed AAR. Add a comment naming the mechanism that drops the Java telemetry sources.

**RD-8 (Low): leftover "experimental" wording.** `app/src/main/java/app/venkat/offkit/engine/PdfPageRenderer.kt:258` says `"Enhanced (experimental)" in the UI`, which is no longer true since R2. `HANDOFF-NEXT.md:115` still has the heading "Enhanced engine (experimental, branch ocr-paddle)", while line 119 says it is "no longer labelled experimental".
How confirmed: by reading (`grep -rn experimental`).
Fix: change the KDoc to "Enhanced" and drop "experimental" from the heading.

**RD-9 (Low): D1 tests and defaults: what the tests prove is narrower than their names and comments.**
- `OcrViewModelTest.kt:559` `aRunStartedWithoutTouchingTheChoicePassesEnhancedToTheReader` says "as after process death". It builds a fresh ViewModel and restores no saved state. It proves the constructor default, not a restore.
- The reader-entry path is checked only for `vm.engine.value == PADDLE` (`ReaderExtractTextTest.theEngineCanBeChosenOnTheReadersDocumentBeforeTheRun`). The ViewModel reader-document test now sets TESSERACT explicitly, so no test runs a reader-entry OCR with the default and checks that PADDLE reaches the fake.
- Several lower layers still default to Tesseract: `OcrState.Done(engine = TESSERACT)` (`feature/ocr/OcrModel.kt:148`), `PdfReader.ocr(..., engine = TESSERACT)` (`core/PdfReader.kt:404`), and `OcrPageOp.run`/`PdfPageRenderer.ocrPage`. Production always passes the engine (OcrViewModel.kt:226/233/276), so behaviour is consistent today. A test or a new call site that omits the argument silently gets Standard and a "Read with the Standard engine" label.
- The wire default (missing key → Tesseract, `EngineWire.kt:343-346`) is consistent with HANDOFF-NEXT ("the UI always passes the engine explicitly"). Client and server are in one APK, so the key is never missing.

How confirmed: by reading.
Fix: remove the defaults in `OcrState.Done` and `PdfReader.ocr` so the compiler forces a choice. Add one reader-entry run that asserts PADDLE reaches the fake. Reword the test comment.

### Confirmed by running
- Gate: see "Gate" at the end of this section.
- AAR inspected in a fresh scratch directory. SHA-256 `78a97fed4227f740acb09321a78a9cbf8b8841fc361697ecca86892e9f7ccfbe`, equal to `ORT_AAR_SHA256` in `scripts/verify.sh`. Contents: manifest `uses-sdk minSdk 26` only; 71 classes, none containing "telemetry"; `jni/arm64-v8a` and `jni/x86_64` each with `libonnxruntime.so` and `libonnxruntime4j_jni.so` (sizes as in HANDOFF-NEXT); `NEEDED` only libc/libm/libdl/liblog (+libonnxruntime for JNI).
- Native imports: `nm -D --undefined-only` finds no socket, connect, getaddrinfo, send/recv, bind or SSL import. `dlopen`/`dlsym` are present (custom-op/EP loading).
- No `microsoft.com` or endpoint URL strings in any of the four `.so` files, apart from an LLVM toolchain URL and an ORT docs URL in an error message. Only the "Enable/DisableTelemetryEvents" and "telemetry flush" log strings remain.
- All `LOAD` segments are 0x4000 aligned.
- "ORT Build Info" in the committed library says `git-commit-id=fab30a4`. The stock Maven library says `fab30a464`. This matches the docs' claim that the stock AAR names the same commit.
- Stock vs minimal class counts are 84 vs 71, as HANDOFF-NEXT states.
- Linked components appear in the strings (protobuf, absl, onnx::, cpuinfo, KleidiAI `kai_` on arm64 only), which matches THIRD_PARTY_NOTICES §6. RE2 shows no strings; listing it is over-inclusive and harmless.
- `THIRD_PARTY_NOTICES.md` and its asset copy are identical (`cmp`).
- RD-3 reproduction (above).

### By reading only
RD-1, RD-2, RD-7, RD-8, RD-9; the operator-config analysis below.

### Checked and found fine
- Standing constraints in the diff: no permission or component added (the manifest only loses the now-pointless removals); `ai.onnxruntime` is named only in `OrtInference.kt` (strict-equality check, cannot pass vacuously); new UI strings are in `strings_ocr.xml`.
- New verify.sh checks can fail: AAR SHA pin; Maven-coordinate grep; the dex telemetry check (guarded by `ort_classes > 0`, and dexdump failure is handled); the endpoint check (a stock `.so` would fail it); `main_refs` guards; `VERIFY_APKS_ONLY` never prints VERIFY OK.
- build-onnxruntime.sh provenance:
  - The default remote is the official repository. The fork fallback is stated honestly in the script header, HANDOFF-NEXT "Provenance caveat" and the R1 note. The full hash is checked after checkout.
  - The notices name the official URL and commit, which pins the same content. They do not mention the fork; acceptable, since the content is identical by hash.
  - Flags, NDK 28.0.13004108, API 26 and the operator config path match HANDOFF-NEXT and the notices.
- Operator config vs models: the config is the converter's output for the whole optimised graph, and kernel selection does not depend on input width or batch. Dynamic widths and batch sizes use the same ops and types (float; int64 for Shape/Slice/Concat). `--target_platform arm` avoids x86-only NCHWc nodes, so one `.ort` pair serves both ABIs. Residual risk: arm64-specific kernel paths, which have never run (RD-1).
- `OrtInference.kt`/`OrtPaddleModels`:
  - The input tensor and result are closed per call; the first session is closed if the second fails to load; `close()` closes both sessions; the environment singleton is kept.
  - Threads: min(4, cores), inter-op 1, sequential.
  - ORT copies the mapped model bytes by default, so the mapping is not needed afterwards.
- D1 consistency: both entry paths (home and reader) go through `extract(doc, range, kind)` → `reader.ocr(doc, page, kind)` with the ViewModel's engine. The engine is kept across PDFs, and reset to Enhanced on a new process (PD-8 reversed, no worse).
- R2 labels: "Try the Standard/Enhanced engine" names the engine not used; tests assert the exact strings and the "no library names on screen" rule.
- `shippedModelsAreOrtFormat` checks the extension and the "ORTM" flatbuffer identifier, as its name says.

### Not checked
- Anything on a device or emulator: native load of the minimal libraries, `AssetManager.openFd` mapping of `.ort`, `OcrOnDeviceTest`, speed and memory, and the Java API calls against the minimal native library. Host tests use the full desktop runtime.
- APK-level 16 KB zip alignment (RD-5).
- The upstream `build-android.gradle` (RD-7).
- Running build-onnxruntime.sh (not allowed; needs network).

### Gate
`./scripts/verify.sh` at 18dcb3b (ANDROID_HOME=/root/Android/Sdk, JDK 21): `BUILD SUCCESSFUL in 6m 57s`, ends `VERIFY OK`, exit 0.

### After the review (RD round, scripts)

2026-11-29. Closed RD-3 to RD-8 (scripts and wording); RD-1, RD-2 and RD-9 are left to others. The AAR, the `.ort` models and their pins are unchanged.

- **Closed: RD-3.** verify.sh no longer pipes into `grep -q`: the ABI check (`bad_abi_entries`) and the stored-model check (`zip_entry_stored`) capture first and read a here-string. A comment lists every remaining pipe and why it is safe (sed, sort, grep -v, grep -c, sha256sum and cut read all their input).
- **Closed: RD-4.** Every `lib/*/*.so` in each APK is scanned with `strings -a` and `strings -a -e l` (16-bit LE). A `strings` failure fails the check (status 2, never "0 matches").
- **Closed: RD-5.** Every `.so` must have all `LOAD` segments aligned to at least 0x4000 (`readelf -lW`, now a required tool). Each APK must pass `zipalign -c -P 16 -v 4` (build-tools 36.0.0), or verify prints `SKIPPED` if zipalign is missing.
- Each new or changed check is shown to fail. A self-test at the start of every run (`VERIFY_SELFTEST=1` runs only that) checks these cases. The negative cases must be rejected: a bad ABI followed by 20,000 good entries, a deflated `.ort`, a missing entry, the endpoint in 7-bit form and in 16-bit LE form only, a failing `strings`, a 4 KB ELF (`/bin/true`), a non-ELF, and an unaligned stored `.so`. The good cases must pass: the committed library and a zipaligned copy. Each check was also broken on purpose in a scratch copy, which the self-test then rejected: without `-e l`, and with a 4 KB threshold. In `VERIFY_APKS_ONLY=1` runs on tampered copies of a real APK (scratch only), verify rejected all three: an added 4 KB `.so`, a `.so` with the endpoint in UTF-16LE, and unaligned zip entries. The old line-203 pattern missed 3 of 3 times on the 20,000-line case.
- **Closed: RD-6.** The script no longer claims fixed timestamps for the committed AAR. Its header and HANDOFF-NEXT now say that AAR predates deterministic packaging and cannot be reproduced bit for bit, only its contents. The `aar` step now re-packs the AAR: entries sorted, fixed permissions, every date `SOURCE_DATE_EPOCH`. Run on its own on the committed AAR twice, the re-pack code gave identical bytes and the same contents. A new offline `contents` step compares a rebuild with the committed AAR. It diffs per-entry SHA-256s, including each class in `classes.jar`, and was shown to fail on a one-byte change.
- **Closed: RD-7, as far as reading allows.** The mechanism, as read in the R1a source tree at `fab30a46`: `java/build-android.gradle` adds the telemetry Java sources, the telemetry manifest (with INTERNET and the provider) and the proguard rules only when `-DtelemetryJavaSrcDir`/`-DtelemetryResourceDir` are given. Upstream's `build_aar_package.py` omits them under `--no_telemetry`, and `step_aar` never passes them. The header says so and names the lines. Still open: that the script as committed reproduces the AAR (it has not been re-run since its edits). The caller's `JAVA_HOME` is now kept, with a warning if it is not JDK 17. The timing figure now cites the R1a logs.
- **Closed: RD-8.** The KDoc in `PdfPageRenderer.kt` and the HANDOFF-NEXT heading no longer say "experimental".
- Gate at e65c248 (this note is the only later change): `./scripts/verify.sh` (ANDROID_HOME=/root/Android/Sdk, JDK 21) passed the self-test, then `BUILD SUCCESSFUL in 9m 29s`. All 16 `.so` per APK are clean and 0x4000-aligned, and `zipalign -c -P 16` passed for the debug and the release APK. It ends `VERIFY OK`, exit 0.

### After the review (reading order)

2026-11-29. Two findings of "Review (Enhanced OCR engine, branch ocr-paddle)" above, both in `engine/ocr/paddle/ReadingOrder.kt`; nothing else in recognition, filtering, marks or the wire changed.

- **Closed: PD-6, the heading part.** `paragraphStarts` also breaks between two rows of one column when the taller is at least `HEADING_HEIGHT_RATIO` = 1.3 times the shorter *and* 1.3 times the page's median row height (on a page of fewer than 3 rows, the shorter row stands in for the median), heading above body and body above heading alike. A row's height is the median of its boxes' heights. Measured with the real models on the four synthetic pages: same-paragraph rows are 0.81 to 1.20 times the page median, and two neighbouring rows differ by up to 1.34 times (twocol, symbols), so a neighbour ratio alone would have split those paragraphs; the median condition keeps a short row from splitting its paragraph. Box height grows more slowly than font size: the 16 pt bold heading over 11 pt text on paras-300 measures only 1.19 times the median and is still found by its gap, so the height rule catches big headings only (about 1.5 times the body size and up). The review's example (a 60 px heading 20 px above 40 px body lines) now breaks. On all four fixture pages the rows and every paragraph break are unchanged (compared row by row before and after). The indentation part of PD-6 stays open.
- **Closed: PD-7.** The XY-cut runs on an explicit stack in the same depth-first order (same blocks as before wherever the old limit was not reached) and has no depth limit; a cut always leaves boxes on both sides, so it ends. Its cost is bounded by `MAX_CUT_WORK` = 500,000 boxes examined (about ten times a real dense page); once spent, every region not yet cut becomes one block (rows top to bottom, boxes left to right) in the order reached, so every box appears exactly once. Tests: 50 evenly spaced full-width rows above two columns now read column by column; staircases of 4,000 boxes (`MAX_BOXES`) come out as a permutation of the input, deterministically, in 0.2 to 0.4 s on the host.
- Gate at 7871d21 (this line is the only later change): `./scripts/verify.sh` (ANDROID_HOME=/root/Android/Sdk, JDK 21) ends `VERIFY OK`, exit 0; 1,147 unit tests, 0 failures, 7 skipped. CER unchanged: paras 0.0000, symbols 0.0008, twocol 0.0116.

## Review (fix round A1/A2/B/C/D, branch ocr-paddle)

2026-11-29. Independent review of `b3d1ac3..99f215c` (C a786f01..a70ca76, B 66959e7..319fb8b, A1 7f13d58..b7c73b1, A2 9ce6935..1ba55ac, D 7365839..32da291). Findings already open above (PD-*, RD-1, RD-2, RD-9) are not repeated. No device or emulator was available. The temporary tests named below were run with `./gradlew :app:testDebugUnitTest --tests ...` and then deleted; none is committed. The full `verify.sh` was not re-run: it passed on 99f215c.

### Findings

**FR-1 (High): an OCR reply with candidates can exceed the Binder limit, and then the reply is lost.** `app/src/main/java/app/venkat/offkit/engine/remote/EngineWire.kt:569-600` (`encodeMarks`, `encodeChars`), `EngineServer.kt:194-198`.
`IEngineCallback` is `oneway`. A oneway transaction gets at most about half of the receiving process's 1 MB Binder buffer. Candidates travel as UTF-16 strings, and each probability is a full `Float.toString` (about 10 chars). Every character of a doubtful word is sent, not only the uncertain ones. The full view repeats the filtered view's marks and candidates under `full:`. Parcel sizes measured with Robolectric `Parcel.writeBundle(EngineWire.encodeOcr(...))`:
- Literal caps (2000 marks × 64 chars × 3 alternatives in both views, plus 3000 anchors of 64 letters): 27.2 MB.
- 3000 anchors of 64 letters alone: 408 KB.
- A plausible hard page (600 doubtful words of 7 letters, 4 of them uncertain with 3 alternatives, in both views, plus 300 anchors): 636 KB. With 1200 such words: 1.27 MB.
- 2000 marks without candidates in both views: 128 KB.

So the caps are not safe. A noisy or handwritten page, which is the case A2 is meant for, can pass the limit. If it does, `callback.result` throws (TransactionTooLargeException, or DeadObjectException for an async failure). The server catches it as "client gone" and the UI gets no reply. It then waits out `ocrTotalMs` (180 s), and the page or the run fails. The brief's rule is that the new keys must never fail a reply.
How confirmed: ran a temporary test (sizes above). The on-device failure path is by reading.
Fix: put a byte budget (say 200 KB) on the whole OCR reply. Drop candidates first, then anchors, then marks. Send alternatives only for characters below the doubtful threshold (only those can be used, rule d), as a compact probability (for example a percent byte). Do not resend the full view's candidates when they equal the filtered view's. Or move candidates and anchors into the output file.

**FR-2 (Medium): a correction can put a capital letter inside a lower-case word.** `app/src/main/java/app/venkat/offkit/feature/ocr/OcrCorrector.kt:123-133`.
The anchor match ignores case, but the corrected word takes the alternative "as the model gave it". Take the reading `vlasker` with `a` at 0.4 and alternatives `O` 0.3 and `o` 0.2, and the anchor `vlosker`. The text becomes `The vlOsker ran.`, and that is what Copy, Share and Word export give. o/O, c/C, s/S, v/V, w/W, x/X and z/Z look almost the same at text sizes, so a recogniser often ranks the other case as the top alternative.
How confirmed: ran a temporary test (`vlasker` → `vlOsker`).
Fix: when the alternative's case does not fit its neighbours, take the anchor's letter in the reading's case pattern (lower, Title or UPPER). Or prefer an alternative that matches the reading's case when both cases reach the same anchor.

**FR-3 (Medium): a correct reading can be changed to a different word on weak evidence.** `OcrCorrector.kt:107-136` (rules b to e).
Rule b only asks whether the reading is itself an anchor somewhere in the run. Nothing weighs the alternative's probability against the reading's. Two cases change text that was read correctly:
- `glarp` read with `a` at 0.49 and alternative `e` at 0.021 (just over the floor), with `glerp` an anchor: corrected to `glerp`.
- A clearly read hyphenation fragment (`ment` from `docu-`/`ment`) is a letters-only anchor of 4+ letters. With it, a real word `mend` read with `d` at 0.45 and alternative `t` becomes `ment`.

In real text, pairs one letter apart, such as then/than, form/from/farm, shall/shell and lead/load, are common. In a short run (the reader's one-page run), the right word often appears only once and so is never an anchor. The change is shown (solid underline, list), but the exported text is wrong.
How confirmed: ran a temporary test (both cases corrected as described).
Fix: require the alternative to be close to the reading, for example alternative probability ≥ 0.5 × the character's own probability. Exclude anchors that start a line right after a line ending in `-`. Consider requiring the anchor at least twice in the run, or at least one confident copy for a one-page run only when the alternative is the model's top alternative.

**FR-4 (Low): a load or crash failure after earlier pages succeeded still stops the run, drops those pages, and switches the saved choice to Standard.** `app/src/main/java/app/venkat/offkit/feature/ocr/OcrViewModel.kt:261-263, 332-335`.
`EngineCrashed` counts as "Enhanced cannot run" (`OcrFallback.kt:27`). This is also true when Enhanced has just read 29 pages and the 30th kills `:engine`, for example a memory peak on one page or a kill by the system in the foreground. The 29 recognised pages are discarded (as before B), and the choice is now saved as Standard for the next run. A transient ORT allocation failure during session creation is wrapped as `OcrEngineLoadException` too (`PaddleRecognizer.kt:55-58`), so it also flips the choice.
How confirmed: by reading.
Fix: offer Standard and flip the choice only when no Enhanced page succeeded in this run. After a later failure, finish as `Done` with the pages read so far and `textLeftOut`.

**FR-5 (Low): the classification differs between the in-process and the wire path, and matches some non-engine failures.** `app/src/main/java/app/venkat/offkit/feature/ocr/OcrFallback.kt:42-56`.
In-process, `is UnsupportedOperationException` also matches `ReadOnlyBufferException`, and `is LinkageError` matches VerifyError, AbstractMethodError and so on. Across the wire, only five exact class names match. So the same failure is classified differently depending on where the engine runs. Also, the MuPDF render runs inside the same `OcrPageOp` for an Enhanced run. A render-side `UnsatisfiedLinkError`, `NoClassDefFoundError` or `UnsupportedOperationException` (`OcrPageOp.run` → `classifyFailure` → `Io(t)`) is then blamed on Enhanced. Standard would fail the same way, so the user is sent there for nothing. There is no loop, because a Standard failure is never "cannot run".
How confirmed: by reading.
Fix: classify on `OcrEngineLoadException` only, which `PaddleRecognizer.init` already raises for every load failure, plus `EngineCrashed`, and drop the generic class-name list. Or tag the error at the recogniser boundary.

**FR-6 (Low): the zip-alignment self-test passes even without `-P 16`.** `scripts/verify.sh:165`.
The negative test zip has `assets/s.ort` and `a.txt` stored without 4-byte alignment. `zipalign -c -v 4 t.zip` (no `-P 16`) already rejects it, so if the real check lost `-P 16`, the self-test would still say "ok". The 16 KB property is not shown to be tested. A zip first aligned with `zipalign -f 4` passes `-c -v 4` and fails only `-c -P 16 -v 4` (`libx.so (BAD - 348)`).
How confirmed: ran zipalign 36.0.0 on the self-test's zip in a scratch directory.
Fix: use the `zipalign -f 4` copy as the negative case, and assert that it passes `-c 4` and fails `-c -P 16 4`. A smaller point: the 4 KB ELF negative case uses this machine's `/bin/true`. On a host built with 16 KB or 64 KB pages, that case would fail as WRONG. It is never vacuous, but it is not portable.

**FR-7 (Low): the heading-height rule can split paragraphs whose median row has no descenders.** `app/src/main/java/app/venkat/offkit/engine/ocr/paddle/ReadingOrder.kt:154-155`.
DB unclipping grows a box in proportion to its height, so ink-height ratios survive. Take a page whose median row is caps or digits only (forms, tables, ALL-CAPS legal text, cap height about 0.7 em). A row with descenders, brackets or `/|` (about 0.95 em) is then about 1.36 times taller, which is over both 1.3 thresholds, so a break appears before and after it. Mixed-case prose is protected by the median condition, and an x-height-only row never triggers. With fewer than 3 rows, the shorter row stands in for the median, so a two-line wrap whose second line is x-height only ("sauce.") can split.
How confirmed: by reading. A synthetic temporary test was inconclusive: the rows did not touch, so the XY-cut separated them before `paragraphStarts` ran.
Fix: measure on a caps or table fixture, and raise the ratio, or require the taller row to also be at least 1.3 times the median of all rows of its block over a minimum count.

**FR-8 (Low): small UI and documentation mismatches.**
- `app/src/main/java/app/venkat/offkit/feature/ocr/OcrModel.kt:46` `hasMarks` counts marks beyond the preview cap (`PREVIEW_PAGE_CHARS`). A long page whose only doubtful words are past the preview shows "Words with a dotted underline may be misread" with nothing underlined.
- A word's confidence is the lowest probability of any character, punctuation included (`PaddlePipeline.addWords`). So `quindle,` with an uncertain comma is marked doubtful. HANDOFF-NEXT says "a word with a letter or digit below 50".
- HANDOFF-NEXT quotes the note as "Underlined words may be misread", but the string is "Words with a dotted underline…".
- The corrector runs on the main thread (`viewModelScope`, `extract`). Up to 5 M chars in two views are copied once per corrected page. Probably tens of ms, not measured.

How confirmed: by reading.
Fix: count only marks within the shown prefix. Base doubtfulness on letters and digits only, or reword the docs. Align the quoted string.

### Checked and fine
- Corrector guards: rules a to f hold as written. Lower-casing uses `Locale.ROOT` everywhere (engine `anchorWords`, `anchorSet`, ViewModel, corrector), so a Turkish default locale changes nothing. `lowercase()` changing length (`İ` → `i̇`) affects only the lookup key: the output keeps the reading's length (the `check` cannot fire, because alternatives must have the same unit length). Surrogate pairs: characters and alternatives are compared by unit length, and the characters must spell the word exactly. Combining marks are not `isLetter`, so such words are never corrected or anchors. Words with attached punctuation are neither corrected nor anchors (less recall, never wrong text). A reading that is an anchor on a later page is left alone (anchors are a run-wide set). Doubtful status is per word, so both views get the same correction. Idempotent: CORRECTED marks are not looked at again.
- Mark offsets: `cleanMarked` maps offsets through CR LF folding, dropped characters and the cut, and drops marks that straddle the cut, become empty or overlap. `clipMarks` at the total cap and the preview cap drops straddling marks. Correction keeps the length, so no offset moves. The result screen uses marks clipped to the shown text and checks the layout's text before drawing.
- Wire parsing with hostile content: wrong lengths, kinds, ranges, overlaps, NaN or out-of-range probabilities, wrong field counts, null entries, separators and wrong-type keys all drop the mark, candidate or anchor without failing the reply. U+001E/U+001F cannot appear in cleaned text (`isAllowed`), and CTC characters containing them make the word's candidates empty (`wireSafe`). Memory in the UI is bounded: anchors are at most those of the pages read, and the text is capped at 5 M chars.
- Fallback: no trap. Standard stays selected but Enhanced can be picked again on the ready screen. "Try the Standard engine" requires `Failed.offerStandard` and an open document. `run` is guarded by `generation`, so a cancelled or superseded run cannot flip the choice. A Standard failure never offers anything. Cancelled, EngineUnavailable, TimedOut and OOM are not "cannot run". Saved state holds only `ocr_engine` = the enum name. An unknown saved name falls back to Enhanced.
- Reading order: a temporary fuzz test with 3000 random layouts of 1 to 60 boxes (zero-size, duplicate, large overlapping and skewed boxes) found every box exactly once and the same output on repeated calls. `paragraphStarts` ran on every block without error. Reading the code shows that a cut in a coverage gap always leaves boxes on both sides. Cost is bounded by `MAX_CUT_WORK` plus O(n²) `rows()` at n ≤ 4000.
- Standing constraints in the diff: no manifest, Gradle or dependency change; `ai.onnxruntime` is imported only in `OrtInference.kt`; no `Log.`/`println`/`printStackTrace` added; no recognised text written anywhere except the existing per-request output file; new UI text is in `strings_ocr.xml`. `createSavedStateHandle` comes from the lifecycle library already present.
- verify.sh: the ABI, stored-entry, endpoint (7-bit and 16-bit LE, `strings` failure) and ELF-alignment self-test cases each isolate their property (apart from FR-6). The real `.so` loop fails on a listed but missing file.

### Not checked
- Anything on a device: real Binder behaviour for FR-1 (which exception, and how the client classifies the timeout), TalkBack output, the rendering of underlines with wrapping, RTL or mixed-direction text (the model is English-only), and selection behaviour over `MarkedText`.
- Whether the new tests assert exactly what their names claim was checked only from the names, plus `OcrCorrectorTest`'s first case. Not covered by any test: FR-1 sizes; corrections with an alternative of the other case; the corrector together with the total cap (`clipMarks` on the last page); `hasMarks` past the preview; classification of a render-side LinkageError on an Enhanced run.
- `build-onnxruntime.sh` edits (not re-run; needs network).
- PaddleOCR box heights on real caps, table or superscript pages for FR-7 (no fixture).
- A full `./scripts/verify.sh` run (it passed on 99f215c, per the brief).

### After the review (fix round, E2)

2026-11-29, branch `worktree-agent-abab80b484eef4f6b` on `ocr-paddle` 5aeeb1f. Closes FR-4, FR-5 and FR-6. FR-1, FR-2, FR-3 and FR-8 are another task's; FR-7 stays open. No device or emulator was available.

- **FR-4: closed.** `OcrViewModel.extract` remembers whether an Enhanced page of the run was recognised. A "cannot run" failure (below) after one ends the run as `Done` with the pages read so far: the failing page counts as not read (`failedPages`), and `textLeftOut` is set when pages of the range were not reached. No offer, and the saved choice stays Enhanced. The offer and the switch to Standard apply only when Enhanced fails before any of its pages succeeded (a text-layer page does not count). Standard runs are unchanged (an engine death still stops them). ONNX Runtime has no error code for an allocation failure (`ORT_FAIL` or `ORT_RUNTIME_EXCEPTION` carry it beside other failures), so `OrtInference.kt` matches the messages of the bundled 1.32.0 libraries ("Failed to allocate memory…", "Memory allocation failed", "Allocation failed", `bad_alloc`, the binding's "Not enough memory" and "Out of memory…"). It throws such a failure as an `OutOfMemoryError` (`PdfError.OutOfMemory`) and any other `OrtException` from session creation as `OcrEngineLoadException`. `PaddleRecognizer.init` now wraps only `IOException` (model or dictionary not readable), `LinkageError` and an invalid dictionary. Other exceptions stay ordinary per-page `Io`. Tests: `OcrViewModelTest.enhancedFailureAfterAReadPageKeepsThePagesAndTheChoice`, `aTextLayerPageDoesNotCountAsAnEnhancedPageRead`, `PaddleLoadFailureTest` (host ORT: unparsable model, unreadable file, unlinked runtime, OOM passed through, allocation messages).
- **FR-5: closed.** `enhancedCannotRun` decides on `Io` whose cause *is* an `OcrEngineLoadException`, `NotImplemented` and `EngineCrashed`. Class names are no longer matched, and causes are no longer walked. `EngineWire` sends `ioKind=engineLoad` for such an `Io` and rebuilds an `OcrEngineLoadException`. A reply without the key, or with an unknown value, decodes to a plain `IOException` and is never a fallback case. `OcrPageOp` with no recogniser for the kind now answers `Io(OcrEngineLoadException)` instead of `UnsupportedOperationException`, as does `FakePdfEngine.ocrUnsupported`. A render-side `LinkageError` or any `UnsupportedOperationException` is now an ordinary page failure. Tests: `OcrFallbackTest` (the same throwables through `classifyRenderFailure` in process and through `EngineWire`, with the same answer both ways; render-side linkage errors, `ReadOnlyBufferException`, a spoofed class-name message, missing and unknown kind), `RemoteEngineTest.ocrEngineKindReachesTheEngineProcess` (the signal survives the real server and client), and the `OcrViewModelTest` fallback lists.
- **FR-6: closed.** The APK check and the self-test share `zip_aligned_16k`. The negative zip stores `libx.so` at byte 4096 (padding in the extra field). The self-test asserts that this zip passes `zipalign -c 4` and `-c -p 4` and fails `-c -P 16 4` and the real check. A 2-byte-offset and a 16 KB-offset case are added. `/bin/true` is replaced by ELFs built byte by byte (LOAD alignment 4 KB and 8 KB rejected, 16 KB and 64 KB accepted). Mutation runs on scratch copies of the script with `VERIFY_SELFTEST=1`: with `-P 16` dropped from `zip_aligned_16k`, `WRONG: 4 KB .so: the real check -> pass`, exit 1. With `-P 16` weakened to `-p`, the same, exit 1. With the ELF threshold lowered to `0x1000`, `WRONG` for the 4 KB and 8 KB ELFs, exit 1.
- Not checked: anything on a device, including a real ORT allocation failure (only its messages, from the libraries' strings) and a real `:engine` death mid-run.

### After the review (fix round, E1)

- **FR-1 closed.** `OcrLimits.MAX_REPLY_BYTES` = 256 KB for the whole OCR reply bundle, measured with the real `Parcel` (`EngineWire.parcelSize`) in `encodeOcr`. Over it, anchors are truncated (a prefix is kept), then all candidates are dropped, then the full view's marks, then all marks; units and `truncated` always arrive. The texts are not in the reply (they are in the output file), so the text cap cannot push it over; the bare reply is about 140 bytes. Candidates are now sent only for characters below the doubtful threshold that have a usable alternative (`OcrCandidate` with its offset; whole percents; key `markCands`, `markChars` retired), only for words the corrector would look at, and once for both views (`full:markCandsSame`). `OcrReplyBudgetTest`: 600 hard words in both views plus 300 anchors 145 KB, nothing dropped (was 636 KB); 1,200 words 75 KB, anchors and candidates dropped (was 1.27 MB); 3,000 anchors of 64 letters 255 KB, prefix kept (was 408 KB); everything at the caps 125 KB (was 27.2 MB); the dropping order and the small-page case are tested. Still open: at 1,200 hard words all candidates go at once; a per-mark partial drop or a denser encoding would keep some.
- **FR-2 closed.** The replacing letter takes the case of the character it replaces (`OcrCorrector.inCaseOf`): `vlasker` + `O` + anchor `vlosker` gives `vlosker`. Tests for lower, Title and ALL-CAPS words.
- **FR-3 closed (both cases).** Rule d2: alternative >= `MIN_ALTERNATIVE_RATIO` = 0.15 x the reading's character (the engine also applies it when choosing what to send): `glarp` 0.49 / 0.021 is left alone, 0.40 / 0.30 is corrected. The first word of a line after a line ending in `-`, U+2010 or U+00AD is never an anchor (also across a paragraph or column break), so `mend` is no longer turned into `ment`. The suggestion to require two copies of an anchor was not taken. No-harm run after E1: 86, 204 and 3 anchors on the three pages, 3 doubtful words, 0 corrections, no CER change.
- **FR-8 closed.** The marks note needs a doubtful mark inside the shown preview (`OcrText.hasMarks`). A word's confidence counts letters and digits only (decision recorded in HANDOFF-NEXT). Kept lines are unchanged; the doubtful share on the three fixture pages is 3 of 1551 (0.19 %). HANDOFF-NEXT now quotes the note's wording correctly. The corrector runs on `Dispatchers.Default` via `withContext` in `OcrViewModel.extract`.
- Not checked: anything on a device (real Binder limits, TalkBack, rendering).

### After the device test (F2, reading order)

2026-11-29, worktree branch on `ocr-paddle` 31c3141. Fixes two reading-order defects measured on the owner's 6-page scan of certificates (printed forms with handwritten fill-ins). Only `ReadingOrder.kt`, `PaddleUnitTest` and the docs changed. No device or emulator was available.

- **Fill-in lines read in the wrong order: fixed.** `rows()` compared each box with the row's first box, with a tolerance of half the smaller height. A handwritten word written above the baseline started its own row, and the printed lead-in on its line came after it. On one page the lead-in's centre was 68 px below the first handwritten box's, against a tolerance of 46.5 px. Now a box joins the row whose reference box it overlaps by more than half the smaller height (`ROW_OVERLAP` = 0.5). The reference box is the row's member of median height, not the first box and not the union of the boxes, which could grow or chain. The larger height may be at most `ROW_HEIGHT_RATIO` = 2 times the smaller; otherwise the prototype's centre rule applies. Without that limit, on one page a 63 px logo caption joined a 149 px title 850 px away. Skew is corrected with the block's median slope of its line-like boxes. The slope of a single box was not enough: a short handwritten box's angle, carried 2,400 px across the page, kept the lead-in out of its row.
- **Heading rule splitting sentences: fixed (FR-7 family).** A row of one box needs `LONE_BOX_HEADING_RATIO` = 1.5 instead of 1.3, because one box's height is not a median. On the scan, a full-width printed line holding a superscript and a handwritten word was 1.36 times its neighbour and broke a sentence. A lone box less than half as wide as the other row and off its centre (`LONE_BOX_WIDTH`, `HEADING_CENTRE_TOLERANCE`) never counts as a heading. **FR-7:** partly addressed. A one-box row with descenders over caps-only rows (about 1.36) no longer breaks. A row of several boxes is still judged by its median at 1.3, as before.
- **Tests (synthetic geometry only):** a fill-in line with a 60 px word 27 px above a 40 px lead-in, and a fill-in line of five raised handwritten boxes, each read as one row with the lead-in first; consecutive lines at leading 1.0, 1.2 and 1.5 stay separate; 20 rows x 6 boxes at +-2 degrees keep their 20 rows; a large initial and a stamp spanning two lines do not merge them; a small box beside a box 2.5 times taller keeps its own row; lone tall boxes (wide at 1.4x, narrow at 1.6x) cause no break; a wide 1.5x heading, a three-box 1.4x heading and a centred narrow 1.6x heading still break; 2,000 random layouts give every box exactly once, deterministically. Existing heading tests are unchanged and pass.
- **Fixtures:** the recorded page, paras-300, twocol-300 and symbols-300 have the same rows, row order and paragraph breaks as before (compared row by row with the real models). Text and CER bounds are unchanged.
- **Private scan (temporary test, deleted; nothing from it is in the repository):**
  - Page 1: rows unchanged. 2 breaks removed, between a logo and its tagline and between a signature scribble and the line under it (neutral).
  - Page 2: 2 rows regrouped, now correct. A printed field label and the handwritten value on its line now read left to right, and so does the next fill-in line; before, these two lines were interleaved. 2 breaks removed. One was a break inside a sentence that runs onto a handwritten line (fixed). The other was a break before a centred heading under a logo ribbon (**slightly worse**: the heading box is 1.4 times the page median, under the new 1.5 for one-box rows; the break after it is kept).
  - Page 3: rows unchanged. 2 breaks inside a three-line logo removed (better).
  - Page 4: the fill-in line now reads lead-in, handwritten word, closing word in one row (fixed). The next line is unchanged.
  - Page 5: unchanged.
  - Page 6: the fill-in line is one row with the lead-in first (fixed). The sentence break before the full-width line with a superscript and a handwritten word is gone (fixed). A short header line lost a gap-based break because the median pitch changed (neutral). A line of the left signature block and a text inside a picture in the middle of the page, at the same height about 1,000 px apart, are now one row (**slightly worse**).
- **Open: XY-cut across a fill-in gap.** On page 5 the XY-cut makes a vertical cut across a 410 px gap between a printed lead-in and the handwritten word on its line, because both sides are line-like. A safe fix would refuse a vertical cut whose two sides pair up into the same rows: on most rows of the region, boxes on both sides overlap vertically by more than half a height, so the cut splits lines rather than columns. Real two-column pages (twocol-300, `twoColumnsReadColumnByColumn`) also pair across the gutter, so the rule also needs a column-length criterion, for example at least 3 rows on each side, or a wrapped column of more rows. Not implemented in F2.

### After the device test (F1)

The corrector never fired on the case it was built for. A measurement on the owner's real scan (private, not in the repository) showed why: the handwritten word's line scored 63, under the line rule's 80, so it was only in the full view, where words were not marked; and even in a kept line the right letter was only the model's third alternative at the emitting step (0.022 against 0.438), which guard d2 rejected. Scoring whole spellings with the CTC forward algorithm separated the cases well (3.0 nats for the misread word, at least 10.1 for 178 correctly read confident words against their nearest same-length anchor).

What changed:
- Doubtful marks: in the full view, words of dropped lines are marked by the same rule as kept lines. The filtered view is unchanged; anchors still come from kept lines only.
- Evidence instead of alternatives: each doubtful letters-only word of 4 to 64 units carries the model's top 5 classes (blank included) for every time step of its span, one byte of log-scaled probability each, the floor 1e-4 for classes not sent (`CtcEvidence`; 10 bytes a step, about 160 bytes for a 7-letter word). It travels in one pool per reply, a word of both views once. E1's `markCands` format and the alternative guards are gone. The reply budget drops anchors, then evidence entry by entry (largest first), then marks.
- Corrector: for a doubtful word with evidence, each same-length anchor one letter away (case ignored) gives a candidate; it is accepted when ln P(reading) - ln P(candidate) <= `MAX_CTC_GAP` = 5.0 nats and it is the only anchor that qualifies. Guards a, b and f stay; d, d2 and the top-3 requirement are gone.
- Result screen: when corrections exist only in uncertain lines, the line "Some corrected words are in uncertain text." is shown under the switch.

Numbers: truncation and quantisation moved the gap by at most 0.47 nats on randomised model-like matrices where the full gap was at most 10 (larger, up to 3.7, only where the full gap is far above the threshold); the brief's target was 0.3, so this is noted, not met, on these synthetic shapes. Clean print (three fixture pages): 0 corrections, CER unchanged; the one doubtful word with evidence had no one-letter-different same-length anchor. Private scan (6 pages): 10 doubtful words in the filtered view, 36 in the full view; 2 corrections, both in the full view, both right by the page image: the handwritten first name on page 5 (gap 3.00 on the truncated evidence; 3.00 on the full matrix) and a handwritten word on page 2 (gap 0.90). No wrong correction, and no other doubtful word with evidence had a one-letter-different same-length anchor, so the run gives no gap near the threshold from the wrong side; `MAX_CTC_GAP` stays 5.0 on the earlier measurement (false positives from 10.1 for same-length substitutions).

Not checked: no device run; the private validation ran on the host with the same pipeline, wire encoding (Robolectric `Parcel`) and corrector.

## Independent review of E1, E2, F1, F2 (H2) and fixes (H3)

Findings (H2):
- HR-1 (performance): the corrector scanned every run anchor for every doubtful mark, the run's anchor set had no cap, and the corrector never checked for cancellation. Measured: 50,000 distinct anchors x 18,000 doubtful marks took 18.4 s on a desktop JVM (17.3 s in H3's `OcrCorrectorSpeedTest`).
- HR-2 (no-op correction): with anchor "kırk" (dotless ı) and reading "KIRK", or "ſand" and "SAND", the replacement letter maps back to the reading's own, so the "correction" equalled the reading, was shown as CORRECTED "KIRK -> KIRK", and counted as a qualifying anchor that could block a real correction.
- HR-3: one engine crash on the first Enhanced page switches the saved engine to Standard, even if the crash was a rendering crash unrelated to Enhanced. Matches the RD-1 intent; left as is.
- HR-4 (minor): a page's anchors were added to the run set before the `MAX_TOTAL_CHARS` cap check, so words of text the user never sees could confirm corrections.

What H3 changed:
- HR-1: `OcrCorrector.AnchorIndex` (one per corrector run; per anchor length, built on first use; key = anchor with one unit replaced by U+0000) replaces the linear scan; corrections are identical to the scan (randomised equivalence test against the old scan kept in the test). Same scenario: 0.13 s. `OcrLimits.MAX_RUN_ANCHORS` = 50,000 caps the run's set (`OcrCorrector.addAnchors`, first pages win). `OcrCorrector.correct` takes a `checkActive` callback, called between pages and every 256 doubtful marks; `OcrViewModel` passes the run's `ensureActive`.
- HR-2: a candidate equal to the reading is skipped and does not count as qualifying, in `corrected` and in `gaps`.
- HR-4: anchors are added after the cap check, for whole pages kept; for the page the cap cuts, only anchor words that occur in its kept filtered part.

Open: HR-3 as above. No device run of H3; the speed figures are from the host JVM.
