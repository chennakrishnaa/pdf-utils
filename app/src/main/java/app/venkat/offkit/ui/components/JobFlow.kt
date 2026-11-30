package app.venkat.offkit.ui.components

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import android.app.Application
import app.venkat.offkit.R
import app.venkat.offkit.core.JobViewModel
import app.venkat.offkit.core.ShareRequest
import app.venkat.offkit.ui.theme.OffkitTool
import kotlinx.coroutines.launch

/** Test tag of the snackbar overlay [OffkitJobFlow] shows outside the Result screen. */
const val TAG_JOB_SNACKBAR_OVERLAY = "job_snackbar_overlay"

/** Which screen [OffkitJobFlow] shows for a state. */
internal enum class JobFlowScreen { Options, Processing, Result, NoGain, Error }

/** The screen for [state]; a `Done` no smaller than its known original is [JobFlowScreen.NoGain] when [noGainAsError]. */
internal fun jobFlowScreen(state: JobUiState, noGainAsError: Boolean): JobFlowScreen = when (state) {
    JobUiState.Idle -> JobFlowScreen.Options
    is JobUiState.Running -> JobFlowScreen.Processing
    is JobUiState.Done -> {
        val original = state.knownOriginalBytes
        if (noGainAsError && original != null && state.bytes >= original) JobFlowScreen.NoGain else JobFlowScreen.Result
    }
    is JobUiState.Failed -> JobFlowScreen.Error
}

/**
 * Host of a tool's job flow: shows the caller's [options] screen or one of the shared Processing,
 * Result and Error screens for [state], and owns their effects.
 *
 * - [JobUiState.Idle]: [options] (the caller's own [OffkitScaffold]; no BackHandler is added).
 * - [JobUiState.Running]: [OffkitProcessingScreen] for [tool] with [title] and [inputName].
 *   Cancel (tag [TAG_JOB_CANCEL]) and system back call [onCancel] (no dialog).
 * - [JobUiState.Done]: [OffkitResultScreen]. Save launches the system "create document" dialog
 *   with `suggestedName` and passes the chosen Uri (or null on cancel) to [onSave]. Share calls
 *   [onShare]; each new [shareRequest] launches the share sheet and is reported through
 *   [onShareHandled]. The result stays after a save error. Close, Discard/Done (tag [TAG_JOB_RESET]) and system back leave
 *   the tool ([onReset] then [onLeave]); while the result is not saved they first show
 *   [OffkitDiscardDialog] (Keep stays, Discard leaves), also after a share (Android reports no
 *   result for a share sheet, so only a save protects a result). While saving, leaving is ignored.
 * - With [noGainAsError], a `Done` whose `bytes >= originalBytes` shows the no-gain card instead
 *   (`ic_warning`, `error_no_gain_*`, [inputName] and [inputBytes], primary
 *   `action_choose_another`); its primary button, Back and system back call [onReset].
 * - [JobUiState.Failed]: [OffkitErrorScreen] with [pdfErrorTitle] / [pdfErrorBody], [inputName]
 *   and [inputBytes]; the primary [errorActionLabel] (tag [TAG_JOB_RESET]), Back and system
 *   back call [onReset] (back to the options with the inputs kept).
 *
 * A non-null [saveError] is shown as a snackbar in every state, then [onSaveErrorShown] is called:
 * on the Result screen inside its scaffold above the bottom bar, on the other screens (e.g. an
 * error that arrives after the result became unavailable) in an overlay above the navigation bar
 * and a one-button bottom bar.
 */
@Composable
fun OffkitJobFlow(
    tool: OffkitTool,
    title: String,
    state: JobUiState,
    inputName: String?,
    inputBytes: Long?,
    saveError: String?,
    onSaveErrorShown: () -> Unit,
    shareRequest: ShareRequest?,
    onShareHandled: () -> Unit,
    onCancel: () -> Unit,
    onSave: (Uri?) -> Unit,
    onShare: () -> Unit,
    onReset: () -> Unit,
    onLeave: () -> Unit,
    onOpen: (Uri) -> Unit,
    errorActionLabel: String,
    noGainAsError: Boolean = false,
    options: @Composable () -> Unit,
) {
    // True while the system save dialog is open: a fast double tap on Save must not open a second
    // one. Cleared when the dialog returns (a Uri or null) or could not be opened.
    var saverOpen by rememberSaveable { mutableStateOf(false) }
    val launchSaver = rememberPdfSaver { uri ->
        saverOpen = false
        onSave(uri)
    }
    ShareRequestEffect(shareRequest, onShareHandled)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(saveError) {
        if (saveError != null) {
            // Not in this effect's coroutine: clearing the error re-keys it and would cancel the snackbar.
            scope.launch { snackbar.showSnackbar(saveError) }
            onSaveErrorShown()
        }
    }
    var askDiscard by rememberSaveable { mutableStateOf(false) }
    val screen = jobFlowScreen(state, noGainAsError)

    val leave = {
        askDiscard = false
        onReset()
        onLeave()
    }
    val requestLeave = {
        when {
            state.isSaving -> Unit
            state.hasUnsavedWork() -> askDiscard = true
            else -> leave()
        }
    }

    Box(Modifier.fillMaxSize()) {
        when (screen) {
            JobFlowScreen.Options -> options()
            JobFlowScreen.Processing -> {
                val running = state as JobUiState.Running
                BackHandler(onBack = onCancel)
                OffkitProcessingScreen(tool, title, running.done, running.total, inputName, onCancel)
            }
            JobFlowScreen.Result -> {
                val done = state as JobUiState.Done
                BackHandler(onBack = requestLeave)
                OffkitResultScreen(
                    title = title,
                    state = done,
                    onClose = requestLeave,
                    onSave = {
                        if (!done.saving && !saverOpen) {
                            saverOpen = launchSaver(done.suggestedName)
                        }
                    },
                    onShare = onShare,
                    onFinish = requestLeave,
                    onOpen = { uri ->
                        onShareHandled() // drops a share still being prepared: no share sheet on the way back
                        onOpen(uri)
                    },
                    snackbarHostState = snackbar,
                )
                if (askDiscard) OffkitDiscardDialog(onKeep = { askDiscard = false }, onDiscard = leave)
            }
            JobFlowScreen.NoGain -> {
                BackHandler(onBack = onReset)
                OffkitErrorScreen(
                    title = title,
                    icon = AppIcons.warning,
                    errorTitle = stringResource(R.string.error_no_gain_title),
                    errorBody = stringResource(R.string.error_no_gain_body),
                    fileName = inputName,
                    fileBytes = inputBytes,
                    actionLabel = stringResource(R.string.action_choose_another),
                    onAction = onReset,
                    onBack = onReset,
                )
            }
            JobFlowScreen.Error -> {
                BackHandler(onBack = onReset)
                OffkitJobErrorScreen(
                    title = title,
                    error = (state as JobUiState.Failed).error,
                    fileName = inputName,
                    fileBytes = inputBytes,
                    actionLabel = errorActionLabel,
                    onAction = onReset,
                    onBack = onReset,
                )
            }
        }
        if (screen != JobFlowScreen.Result) {
            // The Result screen hosts the snackbar in its scaffold; every other screen gets this overlay.
            SnackbarHost(
                snackbar,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = OffkitBottomBarHeight)
                    .testTag(TAG_JOB_SNACKBAR_OVERLAY),
            )
        }
    }
    // A dialog left open when the state moves on (e.g. reset elsewhere) must not reappear later.
    LaunchedEffect(screen) { if (screen != JobFlowScreen.Result) askDiscard = false }
}

/** [OffkitJobFlow] bound to [vm]: its job state, save error, share request and job actions. */
@Composable
fun OffkitJobFlow(
    vm: JobViewModel,
    tool: OffkitTool,
    title: String,
    inputName: String?,
    inputBytes: Long?,
    onLeave: () -> Unit,
    onOpen: (Uri) -> Unit,
    errorActionLabel: String,
    noGainAsError: Boolean = false,
    options: @Composable () -> Unit,
) {
    val state by vm.jobState.collectAsState()
    val saveError by vm.saveError.collectAsState()
    val shareRequest by vm.shareRequest.collectAsState()
    OffkitJobFlow(
        tool = tool,
        title = title,
        state = state,
        inputName = inputName,
        inputBytes = inputBytes,
        saveError = saveError,
        onSaveErrorShown = vm::clearSaveError,
        shareRequest = shareRequest,
        onShareHandled = vm::onShareHandled,
        onCancel = vm::cancel,
        onSave = vm::save,
        onShare = vm::share,
        onReset = vm::reset,
        onLeave = onLeave,
        onOpen = onOpen,
        errorActionLabel = errorActionLabel,
        noGainAsError = noGainAsError,
        options = options,
    )
}

/**
 * [viewModel] created by [create] with the Application from the creation extras. Explicit
 * initializer: the default factory caches the first Application process-wide
 * (AndroidViewModelFactory.getInstance), which goes stale when tests create a fresh one.
 */
@Composable
inline fun <reified VM : ViewModel> appViewModel(crossinline create: CreationExtras.(Application) -> VM): VM =
    viewModel { create(checkNotNull(this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY])) }
