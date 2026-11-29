package app.venkat.offkit.feature.ocr

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.venkat.offkit.R
import app.venkat.offkit.core.ReaderDocument
import app.venkat.offkit.core.textexport.DocxWriter
import app.venkat.offkit.feature.reader.PasswordPrompt
import app.venkat.offkit.ui.components.AppIcons
import app.venkat.offkit.ui.components.OffkitDiscardDialog
import app.venkat.offkit.ui.components.OffkitErrorScreen
import app.venkat.offkit.ui.components.OffkitFileCard
import app.venkat.offkit.ui.components.OffkitFileSlot
import app.venkat.offkit.ui.components.OffkitInfoNote
import app.venkat.offkit.ui.components.OffkitNavIcon
import app.venkat.offkit.ui.components.OffkitOutlinedButton
import app.venkat.offkit.ui.components.OffkitOption
import app.venkat.offkit.ui.components.OffkitPrimaryButton
import app.venkat.offkit.ui.components.OffkitRadioGroup
import app.venkat.offkit.ui.components.OffkitScaffold
import app.venkat.offkit.ui.components.OffkitSectionHeader
import app.venkat.offkit.ui.components.launchOrExplain
import app.venkat.offkit.ui.components.pdfErrorBody
import app.venkat.offkit.ui.components.pdfErrorTitle
import app.venkat.offkit.ui.components.rememberPdfPicker
import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.PdfError

const val TAG_OCR_ROOT = "ocr_root"
const val TAG_OCR_CHOOSE = "ocr_choose"
const val TAG_OCR_FILE = "ocr_file"
const val TAG_OCR_NOTE = "ocr_note"
const val TAG_OCR_OPENING = "ocr_opening"
const val TAG_OCR_FROM = "ocr_from"
const val TAG_OCR_TO = "ocr_to"
const val TAG_OCR_RANGE_ERROR = "ocr_range_error"
const val TAG_OCR_LONG_NOTE = "ocr_long_note"
const val TAG_OCR_RUN = "ocr_run"
const val TAG_OCR_RUNNING = "ocr_running"
const val TAG_OCR_PROGRESS = "ocr_progress"
const val TAG_OCR_CANCEL = "ocr_cancel"
const val TAG_OCR_ERROR_ROOT = "ocr_error_root"
const val TAG_OCR_ENGINE_STANDARD = "ocr_engine_standard"
const val TAG_OCR_ENGINE_ENHANCED = "ocr_engine_enhanced"
const val TAG_OCR_ENGINE_HINT = "ocr_engine_hint"
const val TAG_OCR_TRY_STANDARD = "ocr_try_standard"
const val TAG_OCR_ERROR_ACTION = "ocr_error_action"

/** The engines in the order the Ready screen lists them. */
private val ENGINE_OPTIONS = listOf(OcrEngineKind.PADDLE, OcrEngineKind.TESSERACT)

/** Colours of the tool's tile, as the other tools' (`OffkitTool`) container and content colours. */
internal val OcrContainer = Color(0xFFF3E0E6)
internal val OcrOnContainer = Color(0xFF7A2E45)

/**
 * "Extract text" tool: pick a PDF (or take the reader's open one, [takeReaderDocument], once),
 * choose pages, read their text (text layer or on-device recognition), then copy, save as Word
 * or share it.
 */
@Composable
fun OcrScreen(
    onBack: () -> Unit,
    takeReaderDocument: () -> ReaderDocument? = { null },
) {
    val vm: OcrViewModel = viewModel {
        OcrViewModel(checkNotNull(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]), createSavedStateHandle())
    }
    val take by rememberUpdatedState(takeReaderDocument)
    LaunchedEffect(vm) { take()?.let(vm::useReaderDocument) }
    val state by vm.state.collectAsState()
    val busy by vm.busy.collectAsState()
    val engine by vm.engine.collectAsState()
    val context = LocalContext.current
    val res = LocalResources.current
    val snackbar = remember { SnackbarHostState() }
    var askDiscard by remember { mutableStateOf<(() -> Unit)?>(null) }

    val picker = rememberPdfPicker(multiple = false) { uris -> uris.firstOrNull()?.let(vm::open) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DocxWriter.MIME)) { uri ->
        if (uri != null) vm.saveDocx(uri)
    }

    LaunchedEffect(vm) {
        vm.shareIntents.collect { intent ->
            if (!launchOrExplain(context, R.string.core_no_share_target) { context.startActivity(intent) }) vm.shareFailed()
        }
    }
    LaunchedEffect(vm) {
        vm.messages.collect { message ->
            val text = when (message) {
                OcrMessage.COPIED -> if (Build.VERSION.SDK_INT >= 33) null else res.getString(R.string.reader_copied)
                OcrMessage.COPY_TOO_LARGE -> res.getString(R.string.ocr_copy_too_large)
                OcrMessage.COPY_FAILED -> res.getString(R.string.reader_copy_failed)
                OcrMessage.SAVED -> res.getString(R.string.ocr_saved)
                OcrMessage.SAVE_FAILED -> res.getString(R.string.ocr_save_failed)
                OcrMessage.SHARE_FAILED -> res.getString(R.string.ocr_share_failed)
            }
            if (text != null) {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(text)
            }
        }
    }

    /** Runs [then] at once, or after the discard dialog when the text was not copied, saved or shared. */
    val confirmDiscard: (then: () -> Unit) -> Unit = { then ->
        val s = state
        if (s is OcrState.Done && s.needsDiscardConfirm) askDiscard = then else then()
    }
    val another = { confirmDiscard { vm.reset(); picker() } }

    when (val s = state) {
        OcrState.Empty, OcrState.Opening, is OcrState.Locked -> {
            BackHandler(enabled = s != OcrState.Empty) { vm.reset() }
            OcrPickScreen(opening = s == OcrState.Opening, onBack = onBack, onChoose = picker)
            if (s is OcrState.Locked) PasswordPrompt(s.prompt, onUnlock = vm::unlock, onCancel = vm::cancelPassword)
        }
        is OcrState.Ready -> OcrReadyScreen(
            s,
            engine = engine,
            onBack = onBack,
            onChoose = picker,
            onRange = vm::setRange,
            onEngine = vm::setEngine,
            onRun = vm::run,
        )
        is OcrState.Running -> {
            BackHandler { vm.cancel() }
            OcrRunningScreen(s, onCancel = vm::cancel)
        }
        is OcrState.Done -> {
            BackHandler { confirmDiscard(onBack) }
            OcrResultScreen(
                state = s,
                busy = busy,
                snackbar = snackbar,
                onBack = { confirmDiscard(onBack) },
                onCopy = vm::copy,
                onSave = { launchOrExplain(context) { saver.launch(vm.docxName()) } },
                onShare = vm::share,
                onAnother = another,
                onShowUncertain = vm::setShowUncertain,
                onTryOtherEngine = { confirmDiscard(vm::tryOtherEngine) },
            )
        }
        is OcrState.Failed -> {
            val canRetry = vm.currentDocumentOpen
            val retryLabel = stringResource(if (canRetry) R.string.job_try_again else R.string.action_choose_another)
            val retryAction = if (canRetry) vm::retry else another
            if (s.offerStandard && canRetry) {
                OcrEnhancedFailedScreen(name = s.name, onTryStandard = vm::tryStandardEngine, retryLabel = retryLabel, onRetry = retryAction, onBack = onBack)
            } else {
                OcrErrorScreen(error = s.error, name = s.name, actionLabel = retryLabel, onAction = retryAction, onBack = onBack)
            }
        }
    }
    askDiscard?.let { then ->
        OffkitDiscardDialog(
            onKeep = { askDiscard = null },
            onDiscard = { askDiscard = null; then() },
            title = R.string.ocr_discard_title,
            body = R.string.ocr_discard_body,
        )
    }
}

/** Empty (and Opening, under the password prompt): the file slot and the note. */
@Composable
private fun OcrPickScreen(opening: Boolean, onBack: () -> Unit, onChoose: () -> Unit) {
    OffkitScaffold(
        title = stringResource(R.string.screen_ocr),
        navIcon = OffkitNavIcon.Back,
        onNavigate = onBack,
        modifier = Modifier.testTag(TAG_OCR_ROOT),
        bottomBar = {
            OffkitPrimaryButton(
                text = stringResource(R.string.choose_pdf_first),
                onClick = {},
                enabled = false,
                modifier = Modifier.fillMaxWidth(),
                testTag = TAG_OCR_RUN,
            )
        },
    ) {
        OffkitSectionHeader(stringResource(R.string.section_pdf), first = true)
        if (opening) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp).testTag(TAG_OCR_OPENING),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Text(stringResource(R.string.ocr_opening), style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            OffkitFileSlot(
                title = stringResource(R.string.choose_pdf),
                hint = stringResource(R.string.choose_pdf_hint),
                onClick = onChoose,
                testTag = TAG_OCR_CHOOSE,
            )
        }
        OffkitInfoNote(stringResource(R.string.ocr_note), Modifier.padding(top = 16.dp), testTag = TAG_OCR_NOTE)
    }
}

/**
 * Ready: the PDF, the page range, the recognition engine and Extract text. A PDF handed over by
 * the reader also lands here, so the engine can be chosen before its run too.
 */
@Composable
private fun OcrReadyScreen(
    state: OcrState.Ready,
    engine: OcrEngineKind,
    onBack: () -> Unit,
    onChoose: () -> Unit,
    onRange: (String, String) -> Unit,
    onEngine: (OcrEngineKind) -> Unit,
    onRun: () -> Unit,
) {
    OffkitScaffold(
        title = stringResource(R.string.screen_ocr),
        navIcon = OffkitNavIcon.Back,
        onNavigate = onBack,
        modifier = Modifier.testTag(TAG_OCR_ROOT),
        bottomBar = {
            OffkitPrimaryButton(
                text = stringResource(R.string.action_extract),
                onClick = onRun,
                enabled = state.problem == null,
                icon = if (state.problem == null) painterResource(R.drawable.ic_tool_ocr) else null,
                modifier = Modifier.fillMaxWidth(),
                testTag = TAG_OCR_RUN,
            )
        },
    ) {
        OffkitSectionHeader(stringResource(R.string.section_pdf), first = true)
        OffkitFileCard(
            name = state.name,
            detail = pluralStringResource(R.plurals.ocr_pages, state.pageCount, state.pageCount),
            actionLabel = stringResource(R.string.change),
            onAction = onChoose,
            actionTestTag = TAG_OCR_CHOOSE,
            testTag = TAG_OCR_FILE,
        )
        OffkitSectionHeader(stringResource(R.string.ocr_section_pages))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
            val numbers = KeyboardOptions(keyboardType = KeyboardType.Number)
            OutlinedTextField(
                value = state.from,
                onValueChange = { onRange(it.take(6), state.to) },
                label = { Text(stringResource(R.string.ocr_from)) },
                singleLine = true,
                isError = state.problem != null,
                keyboardOptions = numbers,
                modifier = Modifier.weight(1f).testTag(TAG_OCR_FROM),
            )
            OutlinedTextField(
                value = state.to,
                onValueChange = { onRange(state.from, it.take(6)) },
                label = { Text(stringResource(R.string.ocr_to)) },
                singleLine = true,
                isError = state.problem != null,
                keyboardOptions = numbers,
                modifier = Modifier.weight(1f).testTag(TAG_OCR_TO),
            )
        }
        state.problem?.let { problem ->
            Text(
                text = when (problem) {
                    RangeProblem.NOT_A_NUMBER -> stringResource(R.string.ocr_range_not_a_number)
                    RangeProblem.OUT_OF_RANGE -> stringResource(R.string.ocr_range_out_of_range, state.pageCount)
                    RangeProblem.FROM_AFTER_TO -> stringResource(R.string.ocr_range_from_after_to)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag(TAG_OCR_RANGE_ERROR),
            )
        }
        OffkitSectionHeader(stringResource(R.string.ocr_section_engine))
        Text(
            stringResource(R.string.ocr_engine_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 8.dp).testTag(TAG_OCR_ENGINE_HINT),
        )
        OffkitRadioGroup(
            options = ENGINE_OPTIONS.map {
                when (it) {
                    OcrEngineKind.TESSERACT -> OffkitOption(
                        label = stringResource(R.string.ocr_engine_standard),
                        description = stringResource(R.string.ocr_engine_standard_note),
                        testTag = TAG_OCR_ENGINE_STANDARD,
                    )
                    OcrEngineKind.PADDLE -> OffkitOption(
                        label = stringResource(R.string.ocr_engine_enhanced),
                        description = stringResource(R.string.ocr_engine_enhanced_note),
                        testTag = TAG_OCR_ENGINE_ENHANCED,
                    )
                }
            },
            selectedIndex = ENGINE_OPTIONS.indexOf(engine),
            onSelect = { onEngine(ENGINE_OPTIONS[it]) },
        )
        if (state.rangePages > ExtractLimits.LONG_RANGE_PAGES) {
            OffkitInfoNote(stringResource(R.string.ocr_long_note), Modifier.padding(top = 16.dp), testTag = TAG_OCR_LONG_NOTE)
        }
        OffkitInfoNote(stringResource(R.string.ocr_note), Modifier.padding(top = 16.dp), testTag = TAG_OCR_NOTE)
    }
}

/** Running: "Page X of N", a bar and Cancel. The progress line is a polite live region (changes once per page). */
@Composable
private fun OcrRunningScreen(state: OcrState.Running, onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    OffkitScaffold(
        title = stringResource(R.string.screen_ocr),
        navIcon = OffkitNavIcon.None,
        onNavigate = {},
        modifier = Modifier.testTag(TAG_OCR_RUNNING),
        bottomBar = {
            OffkitOutlinedButton(
                text = stringResource(R.string.cancel),
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth(),
                testTag = TAG_OCR_CANCEL,
            )
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 48.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Box(
                modifier = Modifier.size(72.dp).background(OcrContainer, RoundedCornerShape(22.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(R.drawable.ic_tool_ocr), contentDescription = null, tint = OcrOnContainer, modifier = Modifier.size(36.dp))
            }
            Text(stringResource(R.string.ocr_reading), style = MaterialTheme.typography.displaySmall, color = colors.onSurface)
            Text(
                stringResource(R.string.ocr_progress, state.current, state.total),
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(TAG_OCR_PROGRESS),
            )
            LinearProgressIndicator(
                progress = { (state.current - 1).toFloat() / state.total.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(stringResource(R.string.processing_keep_open), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }
}

/** Opening failed or the run stopped: the tools' error layout. */
@Composable
private fun OcrErrorScreen(error: PdfError, name: String?, actionLabel: String, onAction: () -> Unit, onBack: () -> Unit) {
    OffkitErrorScreen(
        title = stringResource(R.string.screen_ocr),
        icon = if (error == PdfError.Encrypted) AppIcons.lock else AppIcons.warning,
        errorTitle = stringResource(pdfErrorTitle(error)),
        errorBody = stringResource(pdfErrorBody(error)),
        fileName = name,
        fileBytes = null,
        actionLabel = actionLabel,
        onAction = onAction,
        onBack = onBack,
        modifier = Modifier.testTag(TAG_OCR_ERROR_ROOT),
    )
}

/**
 * The Enhanced engine could not run on this device ([OcrState.Failed.offerStandard]): says so and
 * offers the Standard engine first; [retryLabel] (back to the page range, now set to Standard) second.
 */
@Composable
private fun OcrEnhancedFailedScreen(name: String?, onTryStandard: () -> Unit, retryLabel: String, onRetry: () -> Unit, onBack: () -> Unit) {
    OffkitErrorScreen(
        title = stringResource(R.string.screen_ocr),
        icon = AppIcons.warning,
        errorTitle = stringResource(R.string.ocr_enhanced_failed_title),
        errorBody = stringResource(R.string.ocr_enhanced_failed_body),
        fileName = name,
        fileBytes = null,
        actionLabel = stringResource(R.string.ocr_try_standard_engine),
        onAction = onTryStandard,
        onBack = onBack,
        modifier = Modifier.testTag(TAG_OCR_ERROR_ROOT),
        actionTag = TAG_OCR_TRY_STANDARD,
        secondaryLabel = retryLabel,
        onSecondary = onRetry,
        secondaryTag = TAG_OCR_ERROR_ACTION,
    )
}
