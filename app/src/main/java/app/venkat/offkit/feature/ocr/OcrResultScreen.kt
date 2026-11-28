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
            if (result.hasUncertain) {
                item(key = "uncertain") { UncertainSwitch(state.showUncertain, enabled = busy == null, onChange = onShowUncertain) }
            }
            itemsIndexed(shown, key = { _, i -> i }) { _, i ->
                PageBlock(result.pageNumbers[i], text.pages[i])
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

@Composable
private fun PageBlock(number: Int, text: String) {
    val shown = remember(text) { capText(text, ExtractLimits.PREVIEW_PAGE_CHARS) }
    Column(Modifier.fillMaxWidth().testTag(ocrPageTag(number))) {
        Text(
            stringResource(R.string.ocr_page_heading, number),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        SelectionContainer {
            Text(
                shown,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 4.dp),
            )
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
