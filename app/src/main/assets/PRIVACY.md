OFFKIT PRIVACY POLICY
=====================

Effective date: 29 November 2026

Offkit is an offline PDF and image toolkit for Android. This policy explains what the app does with your information. In short: no data collected. Works offline.

WHAT WE COLLECT
---------------

Offkit collects no personal data. It does not store your data on any server, and it does not share or sell personal data. There are no accounts, no ads, no analytics, no crash reporting and no trackers.

PERMISSIONS AND NETWORK
-----------------------

The app requests no Android permissions and makes no network connections.

YOUR FILES
----------

You choose files through the system file picker, or open a PDF in Offkit from another app, such as a file manager, with its "Open with" option. They are processed entirely on your device.

While a job runs, the app keeps temporary working copies in its private cache. When a job finishes, the result stays there while its result screen is open, so that you can save it, save another copy, open it or share it. The temporary copies are deleted by the time you leave that screen or start another job, and when a job fails or is cancelled. If you share a result, the copy made for sharing is kept until the next job starts, or until a tool is next opened after the app restarts. Any copies left behind, for example if the app was closed mid-job, are deleted the next time a tool is opened after the app starts.

When you open a PDF in the reader, the app reads it once and keeps a copy in its private cache while the reader is open, including while the app is in the background. The PDF is shown as it is: nothing in it is changed, and nothing is saved unless you choose Save a copy or Compress. The copy is deleted when you close the reader, and when you open another PDF in it, once that PDF has opened or failed to open. If the other PDF needs a password, the one you were reading stays open, with its copy, until the new one opens or you cancel the password prompt; the new PDF's copy is deleted if you cancel. If the app was closed while the reader was open, the copy is deleted the next time a tool or the reader is opened after the app starts.

A PDF you open in Offkit from another app is handled the same way: the app reads it once and copies it to its private cache, does not keep the link to it, and deletes the copy at the same times as a PDF you pick in the reader.

The result is written only to the place you choose in the save dialog. If you choose a cloud storage location, that storage app may upload the file; Offkit itself never sends it anywhere.

RECENT FILES
------------

The Recent files list on the home screen shows files you saved with the app. For each one it keeps the file name, size, the time it was saved, which tool made it, and a link to the file so the app can open it again. This list is stored only on your device and is excluded from backup. It is removed when you tap Clear, when you clear the app's data, or when you uninstall the app. Clearing the list does not delete the files themselves. PDFs you open in the reader are not added to this list; a copy you save from the reader with Save a copy is.

If you open a file from the list, or open a result from its result screen, it opens in Offkit's own reader and is handled like any other PDF you read there. If you share one, Android hands it to the app you choose on your device.

The app also remembers on your device that you have seen the introduction and which cards you have hidden; these are simple settings, contain nothing about you or your files, are excluded from backup, and are removed by clearing the app's data or uninstalling.

COPYING TEXT
------------

In the reader you can select text on a page and copy it. The text is put on the system clipboard only when you tap Copy, or use the "Copy page text" accessibility action. Once text is on the clipboard, other apps and your keyboard may be able to read it, as with anything you copy, and Android may show a preview of it. To find the text, the app reads it from the page into a file in its private cache and deletes that file at once; it keeps the text only in memory while the PDF is open and does not save it.

EXTRACTING TEXT
---------------

Extract text, on the home screen or in the reader's menu, gets the text of the pages you choose from a PDF. When you choose a PDF in Extract text, the app reads it once and keeps a copy in its private cache; the copy is deleted when you leave Extract text, choose another PDF or tap "Extract from another PDF". When you start Extract text from the reader, it uses the copy the reader already holds, which the reader deletes at its usual times, and makes no second copy. For each page it uses the text stored in the PDF when the page has enough of it; otherwise it recognises the text from a picture of the page (OCR). Recognition happens entirely on your device, in the app's separate PDF engine process. There are two recognition engines, both for English and both included in the app. Enhanced, the default, uses the PaddleOCR PP-OCRv5 text detection and English recognition models with ONNX Runtime, which is built for the app without its telemetry code. Standard uses Tesseract with an English language model. Enhanced reads its two models directly from the installed app and does not copy them. For Standard, the first time, the model is copied from the app into its private storage, which is excluded from backup; it is removed when you clear the app's data or uninstall the app. If Enhanced cannot run on your device, the app tells you and selects Standard instead. Nothing is sent anywhere.

Enhanced marks the words it is unsure of with a dotted underline. When such a word differs by one letter from the same word read clearly elsewhere in the pages being read, the app may replace it with that clear reading. It shows which words it changed, with a solid underline and a list of what it first read and what it changed it to; Copy, Save and Share use the corrected text. This happens on your device, in the app's memory, and nothing about it is saved. The engine you choose is remembered only while Extract text is open, in the screen's saved state, so that it comes back after the screen rotates or Android restores the app. Only the engine's name is kept there, no text, file or password, and it is forgotten when you leave Extract text.

The text of each page, both with and without the words the app is unsure of, passes through a file in the app's private cache that is deleted as soon as it has been read. The marks on the words Enhanced is unsure of, with a few other possible readings of their letters, come back from the engine process with that reply, in memory, and are not written to a file. The extracted text, with any corrections, is then kept only in memory until you leave Extract text or choose another PDF, and is not saved unless you choose Save or Share. Copy puts it on the system clipboard (up to 100,000 characters), where other apps and your keyboard may be able to read it, as with anything you copy. Save writes it as a Word document, plain text without author or other document properties, only to the place you choose in the save dialog; this file is not added to the Recent files list. Share hands it to the app you choose through Android's share sheet: as text, or, if it is longer than 100,000 characters, as a text file that the app keeps in the same folder as other shared copies and deletes at the same times. What the app you choose does with the text is outside Offkit, and its own privacy terms apply.

PASSWORDS
---------

If a PDF needs a password, the reader asks for it. The password you type is used only to open that file on your device: it is passed to the app's separate PDF engine process, kept in memory while that PDF is open, and forgotten when you close it or open another one. It is never written to storage, never put in the app's saved screen state and never sent anywhere.

SEARCHING
---------

Search in the reader looks for your words in the text of the PDF's pages, on your device. What you type stays in the app: it is not sent anywhere and not written to storage. It is kept only so that it comes back after the screen rotates or Android restores the app.

SHARING AND PRINTING
--------------------

Share in the reader copies the PDF, unchanged, to a folder in the app's private cache, and Android hands that copy to the app you choose. A password-protected PDF is shared as it is, still protected. The app you choose receives the file and its own privacy terms apply. The copy stays in the app's private cache so that the app you choose can read it, also after you close the reader: it is deleted when the next job starts from a file you pick, or when a tool or the reader is next opened after the app restarts.

Save a copy in the reader writes the PDF, unchanged, to the place you choose in the save dialog and adds that file to the Recent files list. A password-protected PDF is saved as it is, still protected. Compress in the reader opens the Compress tool on the copy the reader already holds, and that job is handled like any other; password-protected PDFs cannot be compressed.

Print hands the PDF to Android's print system, which prepares the pages and passes them to the printer or print app you choose, such as "Save as PDF" or a printer maker's app. That printer or app is outside Offkit, and its own privacy terms apply. To print a password-protected PDF, the app first makes an unprotected copy of it in its private cache, next to the copy the reader keeps, and hands that copy to Android's print system; a PDF's own no-print setting is not applied. The unprotected copy is deleted when you close the PDF, open another one or leave the reader, and at the next start of the app. If you choose "Save as PDF" in the print dialog, the file it saves is not password-protected.

PHOTO METADATA
--------------

When the app places images into a PDF, it removes photo metadata such as location and camera details. Unusual or damaged image files may still keep some embedded metadata. Colour-profile data inside photos (which can name the camera or device model) is kept, because it is needed to show colours correctly. A PDF you give to Compress or Add images keeps its own document properties, such as author, title and other embedded metadata. Metadata inside the pages of PDFs you give to Merge may also remain in the result.

LINKS
-----

Tapping the source code link or the privacy policy link in About opens it in your browser, or in another app that handles web links. That app is outside Offkit, and its own privacy terms apply. The same goes for the Support page: opening a link, email or share sheet hands over to another app of your choice, and Offkit itself sends nothing.

CHILDREN
--------

The app is not directed at children. It collects nothing from anyone, children included.

OPEN SOURCE
-----------

Offkit is free software under the GNU Affero General Public License v3.0. You can read its source code at https://github.com/chennakrishnaa/pdf-utils

CHANGES TO THIS POLICY
----------------------

If this policy changes, the new version is published in the source repository and in the app's store listing, with a new effective date.

CONTACT
-------

Questions about this policy: chennakrishnaa@yahoo.com
