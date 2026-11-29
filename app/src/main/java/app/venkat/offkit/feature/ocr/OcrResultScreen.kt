package app.venkat.offkit.feature.ocr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.venkat.offkit.R
import app.venkat.offkit.ui.components.OffkitLazyScaffold
import app.venkat.offkit.ui.components.OffkitNavIcon
import app.venkat.offkit.ui.components.OffkitOutlinedButton
import app.venkat.offkit.ui.components.OffkitTextButton
import app.venkat.offkit.ui.components.OffkitTonalButton
import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.text.TextLayoutResult

const val TAG_OCR_RESULT = "ocr_result"
const val TAG_OCR_SUMMARY = "ocr_summary"
const val TAG_OCR_PREVIEW = "ocr_preview"
const val TAG_OCR_COPY = "ocr_copy"
const val TAG_OCR_SAVE = "ocr_save"
const val TAG_OCR_SHARE = "ocr_share"
const val TAG_OCR_ANOTHER = "ocr_another"
const val TAG_OCR_UNCERTAIN = "ocr_uncertain"
const val TAG_OCR_TRY_OTHER_ENGINE = "ocr_try_other_engine"

/** Test tag of the preview block of page [number] (1-based). */
fun ocrPageTag(number: Int): String = "ocr_page_$number"

/** The explanatory line shown when the text on screen has marked words. */
const val TAG_OCR_MARKS_NOTE = "ocr_marks_note"

/** The corrections block: the line and the "first reading → corrected" list. */
const val TAG_OCR_CORRECTIONS = "ocr_corrections"

/** Entry [index] (0-based) of the corrections list. */
fun ocrCorrectionTag(index: Int): String = "ocr_correction_$index"

/** The hint that corrections exist only in uncertain text (under the "Show uncertain text" switch). */
const val TAG_OCR_CORRECTIONS_IN_UNCERTAIN = "ocr_corrections_in_uncertain"

/** The "and N more" line under a capped corrections list. */
const val TAG_OCR_CORRECTIONS_MORE = "ocr_corrections_more"

/** At most this many corrections are listed; the rest are counted. */
const val MAX_SHOWN_CORRECTIONS = 20

/** The text node of page [number] when it has marked words. */
fun ocrMarkedTextTag(number: Int): String = "ocr_marked_text_$number"

/** The marked words of a text node ("Underlined words may be misread"), for tests. */
val OcrMarkedWords = SemanticsPropertyKey<List<String>>("OcrMarkedWords")
var SemanticsPropertyReceiver.ocrMarkedWords by OcrMarkedWords

/** The corrected words of a text node (solid underline), as corrected, for tests. */
val OcrCorrectedWords = SemanticsPropertyKey<List<String>>("OcrCorrectedWords")
var SemanticsPropertyReceiver.ocrCorrectedWords by OcrCorrectedWords

/** At most this many marked words are named to TalkBack per page. */
private const val MAX_SPOKEN_MARKS = 20

/**
 * The result: a summary line, the text page by page (a lazy list; each block shows at most
 * [ExtractLimits.PREVIEW_PAGE_CHARS] chars, the export uses all of it), Copy / Save as Word /
 * Share, and "Extract from another PDF". When recognition left out uncertain words, a "Show
 * uncertain text" switch under the summary picks the view shown, counted and exported. The actions
 * are disabled when the view shown has no text, and while saving or sharing. When a page was
 * recognised, the summary names the engine ("Read with the Standard engine") and "Try the
 * Enhanced engine" (or "Try the Standard engine") reads the same pages again with the other one ([onTryOtherEngine]; the caller asks before discarding unexported text).
 */
@Composable
internal fun OcrResultScreen(
    state: OcrState.Done,
    busy: OcrBusy?,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    onCopy: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onAnother: () -> Unit,
    onShowUncertain: (Boolean) -> Unit = {},
    onTryOtherEngine: () -> Unit = {},
) {
    val result = state.result
    val text = state.shown
    val enabled = !text.isBlank && busy == null
    // Blank and failed pages have nothing to show.
    val shown = remember(text) { text.pages.indices.filter { text.pages[it].isNotBlank() } }
    OffkitLazyScaffold(
        title = stringResource(R.string.screen_ocr),
        navIcon = OffkitNavIcon.Back,
        onNavigate = onBack,
        modifier = Modifier.testTag(TAG_OCR_RESULT),
        snackbarHostState = snackbar,
        bottomBar = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OffkitTonalButton(stringResource(R.string.ocr_copy), onCopy, Modifier.weight(1f), enabled = enabled, testTag = TAG_OCR_COPY)
                    OffkitTonalButton(
                        stringResource(if (busy == OcrBusy.SAVING) R.string.ocr_saving else R.string.ocr_save_word),
                        onSave,
                        Modifier.weight(1.3f),
                        enabled = enabled,
                        testTag = TAG_OCR_SAVE,
                    )
                    OffkitTonalButton(
                        stringResource(if (busy == OcrBusy.SHARING) R.string.ocr_sharing else R.string.ocr_share),
                        onShare,
                        Modifier.weight(1f),
                        enabled = enabled,
                        testTag = TAG_OCR_SHARE,
                    )
                }
                OffkitOutlinedButton(
                    stringResource(R.string.ocr_another),
                    onAnother,
                    Modifier.fillMaxWidth(),
                    enabled = busy == null,
                    testTag = TAG_OCR_ANOTHER,
                )
            }
        },
    ) { padding ->
        LazyColumn(
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize().testTag(TAG_OCR_PREVIEW),
        ) {
            item(key = "summary") { Summary(state) }
            // Only when a page was recognised: text layers come out the same with either engine.
            if (result.recognised) {
                item(key = "otherEngine") {
                    OffkitTextButton(
                        stringResource(tryOtherEngineLabel(state.engine)),
                        onTryOtherEngine,
                        enabled = busy == null,
                        testTag = TAG_OCR_TRY_OTHER_ENGINE,
                    )
                }
            }
            if (text.hasMarks) {
                item(key = "marksNote") {
                    Text(
                        stringResource(R.string.ocr_marks_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().testTag(TAG_OCR_MARKS_NOTE),
                    )
                }
            }
            if (text.corrections.isNotEmpty()) {
                item(key = "corrections") { Corrections(text.corrections) }
            }
            if (result.hasUncertain) {
                item(key = "uncertain") { UncertainSwitch(state.showUncertain, enabled = busy == null, onChange = onShowUncertain) }
                if (result.correctionsOnlyInUncertain) {
                    item(key = "uncertainCorrections") {
                        Text(
                            stringResource(R.string.ocr_corrections_in_uncertain),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().testTag(TAG_OCR_CORRECTIONS_IN_UNCERTAIN),
                        )
                    }
                }
            }
            itemsIndexed(shown, key = { _, i -> i }) { _, i ->
                PageBlock(result.pageNumbers[i], text.pages[i], text.marksOf(i))
            }
        }
    }
}

/** "Show uncertain text": the whole row toggles; one merged node with role Switch and an On/Off state. */
@Composable
private fun UncertainSwitch(checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    val state = stringResource(if (checked) R.string.ocr_switch_on else R.string.ocr_switch_off)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .semantics { stateDescription = state }
            .testTag(TAG_OCR_UNCERTAIN),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.ocr_show_uncertain),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                stringResource(R.string.ocr_show_uncertain_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        // The row handles the click and semantics; the Switch only draws.
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun Summary(state: OcrState.Done) {
    val result = state.result
    val text = state.shown
    val lines = buildList {
        if (state.onlyUncertainText) {
            add(stringResource(R.string.ocr_result_unclear))
        } else if (text.isBlank) {
            add(stringResource(R.string.ocr_result_none))
        } else {
            add(pluralStringResource(R.plurals.ocr_result_pages, text.pagesWithText, text.pagesWithText))
        }
        if (result.failedPages > 0) add(pluralStringResource(R.plurals.ocr_result_failed, result.failedPages, result.failedPages))
        if (result.textLeftOut) add(stringResource(R.string.ocr_result_left_out))
        if (result.recognised) {
            add(stringResource(resultEngineLine(state.engine)))
        }
    }
    Text(
        lines.joinToString(". ", postfix = "."),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().testTag(TAG_OCR_SUMMARY),
    )
}

/** The line explaining corrections and the list "first reading → corrected", capped. */
@Composable
private fun Corrections(corrections: List<OcrCorrector.Correction>) {
    Column(Modifier.fillMaxWidth().testTag(TAG_OCR_CORRECTIONS)) {
        Text(
            stringResource(R.string.ocr_corrections_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        for ((i, c) in corrections.take(MAX_SHOWN_CORRECTIONS).withIndex()) {
            Text(
                stringResource(R.string.ocr_correction_entry, c.original, c.corrected),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 8.dp, top = 2.dp).testTag(ocrCorrectionTag(i)),
            )
        }
        val more = corrections.size - MAX_SHOWN_CORRECTIONS
        if (more > 0) {
            Text(
                pluralStringResource(R.plurals.ocr_corrections_more, more, more),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, top = 2.dp).testTag(TAG_OCR_CORRECTIONS_MORE),
            )
        }
    }
}

@Composable
private fun PageBlock(number: Int, text: String, marks: List<OcrMark>) {
    val shown = remember(text) { capText(text, ExtractLimits.PREVIEW_PAGE_CHARS) }
    val shownMarks = remember(shown, marks) { clipMarks(marks, shown.length) }
    Column(Modifier.fillMaxWidth().testTag(ocrPageTag(number))) {
        Text(
            stringResource(R.string.ocr_page_heading, number),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        SelectionContainer {
            if (shownMarks.isEmpty()) {
                Text(
                    shown,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 4.dp),
                )
            } else {
                MarkedText(number, shown, shownMarks)
            }
        }
        if (shown.length < text.length) {
            Text(
                stringResource(R.string.ocr_page_cut),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/**
 * [text] with a dotted underline (in the theme's error colour, which has light and dark values)
 * under each doubtful word of [marks] and a solid one (primary colour) under each corrected word:
 * patterns, not a colour change of the text, so they do not rely on colour alone. The text
 * itself is unchanged (selection and copy give plain text). The node has the tag
 * [ocrMarkedTextTag], the doubtful words as [OcrMarkedWords], the corrected ones as
 * [OcrCorrectedWords], and a state description naming them for TalkBack ("May be misread: ...",
 * "Corrected: x, first read as y").
 */
@Composable
private fun MarkedText(number: Int, text: String, marks: List<OcrMark>) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val color = MaterialTheme.colorScheme.error
    val correctedColor = MaterialTheme.colorScheme.primary
    val doubtful = remember(marks) { marks.filter { it.kind == OcrMarkKind.DOUBTFUL } }
    val fixed = remember(marks) { marks.filter { it.kind == OcrMarkKind.CORRECTED } }
    val words = remember(text, doubtful) { doubtful.map { text.substring(it.start, it.end) } }
    val correctedWords = remember(text, fixed) { fixed.map { text.substring(it.start, it.end) } }
    val spokenDoubtful = if (words.isEmpty()) null else stringResource(R.string.ocr_marked_words, words.take(MAX_SPOKEN_MARKS).joinToString(", "))
    val spokenFixed = if (fixed.isEmpty()) {
        null
    } else {
        val items = fixed.take(MAX_SPOKEN_MARKS).mapIndexed { i, m -> stringResource(R.string.ocr_corrected_word, m.original.orEmpty(), correctedWords[i]) }
        stringResource(R.string.ocr_corrected_words, items.joinToString(", "))
    }
    val spoken = listOfNotNull(spokenDoubtful, spokenFixed).joinToString(". ")
    val density = LocalDensity.current
    val stroke = with(density) { 1.5.dp.toPx() }
    val dash = with(density) { 2.dp.toPx() }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
        onTextLayout = { layout = it },
        modifier = Modifier
            .padding(top = 4.dp)
            .semantics {
                ocrMarkedWords = words
                ocrCorrectedWords = correctedWords
                stateDescription = spoken
            }
            .testTag(ocrMarkedTextTag(number))
            .drawBehind {
                val l = layout ?: return@drawBehind
                if (l.layoutInput.text.text != text) return@drawBehind
                val effect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))
                for (m in marks) {
                    if (m.end > text.length) continue
                    val solid = m.kind == OcrMarkKind.CORRECTED
                    val first = l.getLineForOffset(m.start)
                    val last = l.getLineForOffset(m.end - 1)
                    for (line in first..last) {
                        val from = if (line == first) l.getHorizontalPosition(m.start, true) else l.getLineLeft(line)
                        val to = if (line == last) l.getHorizontalPosition(m.end, false).let { x ->
                            if (l.getLineForOffset(m.end) != line) l.getLineRight(line) else x
                        } else l.getLineRight(line)
                        val y = l.getLineBaseline(line) + stroke * 1.5f
                        drawLine(
                            if (solid) correctedColor else color,
                            Offset(minOf(from, to), y),
                            Offset(maxOf(from, to), y),
                            stroke,
                            pathEffect = if (solid) null else effect,
                        )
                    }
                }
            },
    )
}

/** The summary line naming the engine that read the pages. */
internal fun resultEngineLine(engine: OcrEngineKind): Int = when (engine) {
    OcrEngineKind.TESSERACT -> R.string.ocr_result_engine_standard
    OcrEngineKind.PADDLE -> R.string.ocr_result_engine_enhanced
}

/** The result action's label: it names the engine the shown result did not come from. */
internal fun tryOtherEngineLabel(engine: OcrEngineKind): Int = when (engine) {
    OcrEngineKind.TESSERACT -> R.string.ocr_try_enhanced_engine
    OcrEngineKind.PADDLE -> R.string.ocr_try_standard_engine
}
