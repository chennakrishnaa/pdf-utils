# Offkit

Offkit is a free, open-source Android toolkit for everyday PDF jobs. It works entirely on your phone: it requests no permissions, never connects to the internet, and has no ads, accounts or tracking.

## What it does

- **Images to PDF**: turn photos and pictures into one PDF, choose the quality and see the estimated size before saving.
- **Compress PDF**: make a PDF smaller, with three compression levels.
- **Merge PDFs**: put several PDFs in order and combine them into one.
- **Add images to PDF**: append pictures as new pages at the end of a PDF.
- **Read a PDF**: view a PDF's pages and pinch to zoom in, up to 5x. Search the text, jump to a page with Go to page, and long-press to select text on a page and copy it. Password-protected PDFs open after you type the password. Share the PDF with another app or print it with Android's print system (a PDF opened with a password cannot be printed yet). A PDF can also be opened in Offkit from another app, such as a file manager, with "Open with". The reader only shows the file; it does not change or save it.
- **Extract text**: get the text of the pages you choose from a PDF, from the home screen or the reader's menu. A page's own text is used only when it has at least 50 characters other than white space; otherwise the page is recognised on the phone (English only) by one of two engines: Enhanced, the default (PaddleOCR PP-OCRv5 models on ONNX Runtime), which puts the text of a page in reading order, column by column, or Standard (Tesseract OCR). If Enhanced cannot run on a device, the app offers Standard. Enhanced puts a dotted underline under words it is unsure of; when such a word is one letter away from the same word read clearly elsewhere in the run, it is corrected, shown with a solid underline and listed as first reading and correction. Copy, share and the Word export contain the corrected text. Signatures, logos, stamps and handwriting are not text the app can read reliably: marks it is unsure of are left out by default and can be shown, and now and then a real word is left out too. Copy the text, share it, or save it as a plain Word (.docx) file. The text is plain, without the page layout.

GPS location and camera settings (EXIF) are removed from photos the app places into PDFs (see PRIVACY.md for what is kept, such as colour profiles). Recently saved files are listed on the home screen; the list stays on the device.

## Requirements

Android 8.0 or newer, on a 64-bit device.

## Privacy

Offkit collects no data. See the [privacy policy](PRIVACY.md).

## Support the project

Offkit is built and maintained in spare time. If it is useful to you, you can support its development:

[Buy Me a Coffee](https://www.buymeacoffee.com/neelima)

Bug reports and feature ideas are welcome in the [issue tracker](https://github.com/chennakrishnaa/pdf-utils/issues).

## Building

You need JDK 21 and the Android SDK.

```
./gradlew assembleDebug
```

`scripts/verify.sh` runs the full check (build, unit tests, lint and APK checks). The unit tests also need a Linux build of the MuPDF Java library, pointed to by `MUPDF_HOST_LIB_DIR`. Tesseract4Android is fetched from JitPack (only that group; see `settings.gradle.kts`), MuPDF from Artifex's Maven repository; the English Tesseract model is in `app/src/main/assets/tessdata/`. ONNX Runtime is not fetched: a minimal build of ONNX Runtime 1.32.0 without telemetry, made from source by `scripts/build-onnxruntime.sh`, is committed as `app/libs/onnxruntime-android-offkit-1.32.0.aar`. The two PP-OCRv5 models and their character list are in `app/src/main/assets/paddle/`. `verify.sh` checks the SHA-256 of the Tesseract model, the AAR and the files in `assets/paddle/`. See [RELEASING.md](RELEASING.md) for signed release builds.

## Licence

Offkit is licensed under the [GNU Affero General Public License v3.0](LICENSE). It uses [MuPDF](https://mupdf.com) by Artifex Software, also under the AGPL, and, for Extract text, [Tesseract](https://github.com/tesseract-ocr/tesseract) through [Tesseract4Android](https://github.com/adaptech-cz/Tesseract4Android) (Apache 2.0) with the tessdata_fast English model, and [ONNX Runtime](https://github.com/microsoft/onnxruntime) (MIT) with the [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) PP-OCRv5 mobile detection and English recognition models (Apache-2.0), in the ONNX conversion by [RapidOCR](https://github.com/RapidAI/RapidOCR). Notices for all bundled components are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
