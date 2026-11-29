package app.venkat.offkit.feature.ocr

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.venkat.offkit.core.LockedPdf
import app.venkat.offkit.core.PdfReader
import app.venkat.offkit.core.ReaderDocument
import app.venkat.offkit.core.ReaderOcr
import app.venkat.offkit.core.ReaderOpenResult
import app.venkat.offkit.core.ReaderText
import app.venkat.offkit.core.UriIo
import app.venkat.offkit.core.textexport.CopyOutcome
import app.venkat.offkit.core.textexport.TextExport
import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.engine.ReaderPassword
import app.venkat.offkit.feature.reader.PasswordProblem
import app.venkat.offkit.feature.reader.ReaderDocState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * State and actions of the "Extract text" screen. The PDF is opened through [PdfReader] (a private
 * copy, as in the reader) or borrowed from the reader ([useReaderDocument]); each page in the range
 * gives its text layer, or, when that has fewer than [ExtractLimits.MIN_TEXT_LAYER_CHARS] non-whitespace
 * characters, the engine's recognition. The text lives in this ViewModel only: never in saved state,
 * never on disk except through an export the user chose. A restored process starts [OcrState.Empty].
 *
 * The recognition engine ([engine], "Standard" or "Enhanced") is held here, beside the state: it
 * carries over to the next PDF and is kept in [savedState] (only its name: no text, no file, no
 * password), so a screen restored after process death shows the same choice. Without a saved
 * choice it is Enhanced, the default; Standard is the alternative. After a run that showed
 * Enhanced cannot run on this device ([enhancedCannotRun]) the choice becomes Standard, saved the
 * same way, so the next run does not hit the same failure; the user can still pick Enhanced.
 */
class OcrViewModel internal constructor(
    app: Application,
    private val reader: PdfReader,
    private val savedState: SavedStateHandle = SavedStateHandle(),
    /** Where the corrector runs (pure CPU work over the whole run, off the main thread). */
    private val compute: CoroutineDispatcher = Dispatchers.Default,
) : AndroidViewModel(app) {
    constructor(app: Application, savedState: SavedStateHandle) : this(app, PdfReader.get(app), savedState)
    constructor(app: Application) : this(app, PdfReader.get(app))

    private val _state = MutableStateFlow<OcrState>(OcrState.Empty)
    val state: StateFlow<OcrState> = _state.asStateFlow()

    private val _engine = MutableStateFlow(
        OcrEngineKind.entries.firstOrNull { it.name == savedState.get<String>(KEY_ENGINE) } ?: OcrEngineKind.PADDLE,
    )

    /** The recognition engine the next run uses (Enhanced by default, or as saved). */
    val engine: StateFlow<OcrEngineKind> = _engine.asStateFlow()

    /** Sets and saves the chosen engine. */
    private fun choose(kind: OcrEngineKind) {
        _engine.value = kind
        savedState[KEY_ENGINE] = kind.name
    }

    private val _busy = MutableStateFlow<OcrBusy?>(null)

    /** Saving or sharing in progress, or null. */
    val busy: StateFlow<OcrBusy?> = _busy.asStateFlow()

    private val _messages = Channel<OcrMessage>(Channel.BUFFERED)

    /** Messages for the snackbar; collect once, from the screen. */
    val messages: Flow<OcrMessage> = _messages.receiveAsFlow()

    private val _shareIntents = Channel<Intent>(Channel.BUFFERED)

    /** Chooser intents to start; collect once, from the screen. */
    val shareIntents: Flow<Intent> = _shareIntents.receiveAsFlow()

    /** The open document, or null. */
    private var document: ReaderDocument? = null

    /** [document] belongs to the reader: never closed here. */
    private var borrowed = false

    private var locked: LockedPdf? = null
    private var openJob: Job? = null
    private var runJob: Job? = null
    private var exportJob: Job? = null

    /** The Ready state the last run started from, so Cancel and Try again keep the range. */
    private var readyBeforeRun: OcrState.Ready? = null

    /** Bumped whenever the current document or run is abandoned, so late results are dropped. */
    private var generation = 0

    /** The document under the screen, for tests. */
    internal val currentDocument: ReaderDocument? get() = document

    /** A document is open (borrowed or owned), so a stopped run can be tried again. */
    val currentDocumentOpen: Boolean get() = document != null

    /** Opens the PDF at [uri] (a `content:` Uri from the picker, read once now), replacing any open one. */
    fun open(uri: Uri) {
        if (!UriIo.isContentUri(uri)) return
        if (_busy.value != null) return
        abandon()
        val gen = generation
        _state.value = OcrState.Opening
        openJob = viewModelScope.launch {
            val result = reader.open(uri, keepLockedCopy = true)
            if (gen != generation) {
                when (result) {
                    is ReaderOpenResult.Opened -> reader.close(result.document)
                    is ReaderOpenResult.Failed -> result.locked?.let { reader.discard(it) }
                }
                return@launch
            }
            openJob = null
            settle(result, name = null)
        }
    }

    /**
     * Uses [document], already open in the reader, without copying or reopening it; it is never
     * closed here. Goes straight to Ready. "Extract from another PDF" ([reset]) detaches from it.
     */
    fun useReaderDocument(document: ReaderDocument) {
        abandon()
        this.document = document
        borrowed = true
        _state.value = ready(document)
    }

    /** Tries [password] on the PDF waiting for it (ignored otherwise, while busy, or when empty). */
    fun unlock(password: String) {
        val pdf = locked ?: return
        val current = _state.value as? OcrState.Locked ?: return
        val prompt = current.prompt
        if (prompt.busy || password.isEmpty()) return
        if (ReaderPassword.check(password) != null) {
            _state.value = OcrState.Locked(prompt.copy(problem = PasswordProblem.INVALID))
            return
        }
        val gen = generation
        _state.value = OcrState.Locked(prompt.copy(busy = true, problem = null))
        openJob = viewModelScope.launch {
            val result = reader.unlock(pdf, password)
            if (gen != generation) {
                if (result is ReaderOpenResult.Opened) reader.close(result.document)
                return@launch
            }
            openJob = null
            if (result is ReaderOpenResult.Failed && result.locked != null) {
                _state.value = OcrState.Locked(prompt.copy(attempt = prompt.attempt + 1, problem = PasswordProblem.WRONG, busy = false))
            } else {
                locked = null
                settle(result, prompt.name)
            }
        }
    }

    /** The user gave up on the password: the locked copy is discarded and the screen is Empty again. */
    fun cancelPassword() {
        if (_state.value !is OcrState.Locked) return
        abandon()
        _state.value = OcrState.Empty
    }

    private fun settle(result: ReaderOpenResult, name: String?) {
        when (result) {
            is ReaderOpenResult.Opened -> {
                document = result.document
                borrowed = false
                _state.value = ready(result.document)
            }
            is ReaderOpenResult.Failed -> {
                val waiting = result.locked
                if (waiting != null) {
                    locked = waiting
                    _state.value = OcrState.Locked(ReaderDocState.Locked(waiting.name))
                } else {
                    _state.value = OcrState.Failed(result.error, name)
                }
            }
        }
    }

    private fun ready(doc: ReaderDocument) =
        OcrState.Ready(doc.name, doc.pages.size, "1", doc.pages.size.toString(), problem = null)

    /** Sets the page range as typed; validated against the page count. Ignored unless Ready. */
    fun setRange(from: String, to: String) {
        val s = _state.value as? OcrState.Ready ?: return
        _state.value = s.copy(from = from, to = to, problem = rangeProblem(from, to, s.pageCount))
    }

    /** Picks the recognition engine of the next run. Ignored while a run is going. */
    fun setEngine(kind: OcrEngineKind) {
        if (_state.value is OcrState.Running) return
        choose(kind)
    }

    /**
     * "Try the other engine": reads the same document and range again with the engine the result
     * did not use, which becomes the chosen one. The screen asks first when the text on screen was
     * not exported ([OcrState.Done.needsDiscardConfirm]). Ignored unless Done, or while saving or
     * sharing.
     */
    fun tryOtherEngine() {
        val s = _state.value as? OcrState.Done ?: return
        if (_busy.value != null) return
        if (document == null) return
        choose(s.engine.other())
        _state.value = readyAgain()
        run()
    }

    /**
     * "Try the Standard engine" on the error screen after the Enhanced engine could not run
     * ([OcrState.Failed.offerStandard]): reads the same document and range with Standard, which
     * stays the choice. Ignored otherwise, or when no document is open.
     */
    fun tryStandardEngine() {
        val s = _state.value as? OcrState.Failed ?: return
        if (!s.offerStandard || document == null) return
        choose(OcrEngineKind.TESSERACT)
        _state.value = readyAgain()
        run()
    }

    /** Starts reading the range. No-op unless Ready with a valid range. */
    fun run() {
        val s = _state.value as? OcrState.Ready ?: return
        val doc = document ?: return
        if (s.problem != null) return
        val first = s.from.trim().toInt() - 1
        val last = s.to.trim().toInt() - 1
        val total = last - first + 1
        val kind = _engine.value
        val gen = ++generation
        readyBeforeRun = s
        _state.value = OcrState.Running(s.name, 1, total)
        runJob = viewModelScope.launch {
            val outcome = extract(doc, first..last, kind) { index ->
                if (gen == generation) _state.value = OcrState.Running(s.name, index + 1, total)
            }
            if (gen != generation) return@launch
            runJob = null
            _state.value = when (outcome) {
                is RunOutcome.Stopped -> {
                    if (outcome.offerStandard) choose(OcrEngineKind.TESSERACT)
                    OcrState.Failed(outcome.error, s.name, offerStandard = outcome.offerStandard)
                }
                is RunOutcome.Finished -> OcrState.Done(s.name, outcome.result, engine = kind)
            }
        }
    }

    private sealed interface RunOutcome {
        data class Finished(val result: OcrResult) : RunOutcome
        /** [offerStandard]: Enhanced could not run before any of its pages was read (OcrFallback.kt). */
        data class Stopped(val error: PdfError, val offerStandard: Boolean = false) : RunOutcome
    }

    /** Reads [range] of [doc], recognising with [kind]; [onPage] with the position in the run before each page. */
    private suspend fun extract(doc: ReaderDocument, range: IntRange, kind: OcrEngineKind, onPage: (Int) -> Unit): RunOutcome {
        val pages = ArrayList<String>()
        val fullPages = ArrayList<String>()
        val marks = ArrayList<List<OcrMark>>()
        val fullMarks = ArrayList<List<OcrMark>>()
        val numbers = ArrayList<Int>()
        var failed = 0
        var leftOut = false
        var anyUncertain = false
        var total = 0L
        var lastError: PdfError? = null
        var recognised = false
        // An Enhanced page of this run was recognised: the engine loads on this device (FR-4).
        var enhancedRead = false
        val anchors = HashSet<String>()
        // Doubtful words are corrected over the whole run once every page is read (OcrCorrector).
        // It runs on [compute]; withContext returns only if the run is still active (cancellation stays correct).
        suspend fun result(cutShort: Boolean) = withContext(compute) {
            OcrCorrector.correct(
                OcrResult(pages, numbers, failed, cutShort, if (anyUncertain) fullPages else pages, recognised, marks, if (anyUncertain) fullMarks else marks),
                anchors,
            ) { ensureActive() }
        }
        for ((index, page) in range.withIndex()) {
            currentCoroutineContext().ensureActive()
            onPage(index)
            var text: String? = null
            var full: String? = null
            var cut = false
            var pageMarks = emptyList<OcrMark>()
            var pageFullMarks = emptyList<OcrMark>()
            var pageAnchors = emptyList<String>()
            when (val r = reader.text(doc, page)) {
                is ReaderText.Ok -> {
                    val plain = r.text.string(0 until r.text.length)
                    if (nonWhitespaceCount(plain) >= ExtractLimits.MIN_TEXT_LAYER_CHARS) {
                        text = plain
                        cut = r.text.truncated
                    }
                }
                is ReaderText.Err -> if (r.error == PdfError.Cancelled) {
                    currentCoroutineContext().ensureActive()
                    return RunOutcome.Stopped(PdfError.Cancelled) // the document was closed under us
                }
            }
            if (text == null) {
                recognised = true
                when (val o = reader.ocr(doc, page, kind)) {
                    is ReaderOcr.Ok -> {
                        if (kind == OcrEngineKind.PADDLE) enhancedRead = true
                        text = o.text
                        // Equal texts share one String, so a page with nothing left out is held once.
                        full = if (o.fullText == o.text) o.text else o.fullText
                        cut = o.truncated
                        pageMarks = o.marks
                        pageFullMarks = if (full === o.text) o.marks else o.fullMarks
                        // Added below with the page, only for the text that is kept (HR-4).
                        pageAnchors = o.anchors
                    }
                    is ReaderOcr.Err -> {
                        currentCoroutineContext().ensureActive()
                        val e = o.error
                        val repeated = (e == PdfError.TimedOut || e == PdfError.OutOfMemory) && e == lastError
                        val cannotRun = kind == OcrEngineKind.PADDLE && enhancedCannotRun(e)
                        if (cannotRun && enhancedRead) {
                            // Enhanced already read a page of this run, so it can run here: an
                            // ordinary failure (a memory peak on one page, a kill by the system).
                            // The run ends with the pages read so far, this one counted as not
                            // read and the rest as left out; the choice stays Enhanced (FR-4).
                            failed++
                            pages += ""
                            fullPages += ""
                            marks += emptyList<OcrMark>()
                            fullMarks += emptyList<OcrMark>()
                            numbers += page + 1
                            return RunOutcome.Finished(result(cutShort = leftOut || page < range.last))
                        }
                        // Enhanced that cannot load would fail every page the same way: stop and offer Standard.
                        if (e == PdfError.EngineCrashed || e == PdfError.EngineUnavailable || e == PdfError.Cancelled || repeated || cannotRun) {
                            return RunOutcome.Stopped(e, offerStandard = cannotRun)
                        }
                        lastError = e
                        failed++
                        pages += ""
                        fullPages += ""
                        marks += emptyList<OcrMark>()
                        fullMarks += emptyList<OcrMark>()
                        numbers += page + 1
                        continue
                    }
                }
            }
            lastError = null
            leftOut = leftOut || cut
            // The text layer has one text; the full variant is never shorter than the filtered one.
            val whole = full ?: text
            // The cap counts the full variant, the larger one, so neither view can exceed it.
            val room = ExtractLimits.MAX_TOTAL_CHARS - total
            if (whole.length > room || text.length > room) {
                val keptFull = capText(whole, room.toInt())
                val kept = if (whole === text) keptFull else capText(text, room.toInt())
                if (add(pages, fullPages, kept, keptFull)) anyUncertain = true
                marks += clipMarks(pageMarks, kept.length)
                fullMarks += clipMarks(if (fullPages.last() === pages.last()) pageMarks else pageFullMarks, keptFull.length)
                numbers += page + 1
                // Anchors come from the filtered text's lines: those still in the kept part.
                OcrCorrector.addAnchors(anchors, pageAnchors.filter { kept.contains(it) })
                return RunOutcome.Finished(result(cutShort = true))
            }
            OcrCorrector.addAnchors(anchors, pageAnchors)
            total += whole.length
            if (add(pages, fullPages, text, whole)) anyUncertain = true
            marks += pageMarks
            fullMarks += if (fullPages.last() === pages.last()) pageMarks else pageFullMarks
            numbers += page + 1
        }
        return RunOutcome.Finished(result(leftOut))
    }

    /** Adds one page to both variants; equal texts go in as one String. True when the two differ. */
    private fun add(pages: MutableList<String>, fullPages: MutableList<String>, text: String, full: String): Boolean {
        val differs = full !== text && full != text
        pages += text
        fullPages += if (differs) full else text
        return differs
    }

    /** Stops the run at once (the engine call is cancelled) and returns to Ready; partial text is dropped. */
    fun cancel() {
        if (_state.value !is OcrState.Running) return
        generation++
        runJob?.cancel()
        runJob = null
        _state.value = readyAgain()
    }

    /** "Try again" after a stopped run: back to Ready with the same document, or Empty if none. */
    fun retry() {
        if (_state.value !is OcrState.Failed) return
        _state.value = readyAgain()
    }

    private fun readyAgain(): OcrState {
        val doc = document ?: return OcrState.Empty
        return readyBeforeRun?.takeIf { it.name == doc.name && it.pageCount == doc.pages.size } ?: ready(doc)
    }

    /** Back to Empty: drops the text, closes an owned document and detaches from a borrowed one. */
    fun reset() {
        if (_busy.value != null) return
        abandon()
        _state.value = OcrState.Empty
    }

    /**
     * Turns "Show uncertain text" on or off. Only picks which of the two texts already held is shown
     * and exported: no recognition runs again and nothing is copied. Ignored unless Done, while
     * saving or sharing, or when the result has no uncertain text.
     */
    fun setShowUncertain(show: Boolean) {
        val s = _state.value as? OcrState.Done ?: return
        if (_busy.value != null || !s.result.hasUncertain) return
        _state.value = s.copy(showUncertain = show)
    }

    /** Copies the text on screen to the clipboard. */
    fun copy() {
        val s = _state.value as? OcrState.Done ?: return
        val text = s.shown
        if (text.isBlank) return
        val outcome = if (text.joinedLength > TextExport.MAX_INLINE_CHARS) {
            CopyOutcome.TooLarge
        } else {
            TextExport.copy(getApplication(), TextExport.joinPages(text.pages))
        }
        when (outcome) {
            CopyOutcome.Copied -> {
                markExported(s)
                _messages.trySend(OcrMessage.COPIED)
            }
            CopyOutcome.TooLarge -> _messages.trySend(OcrMessage.COPY_TOO_LARGE)
            CopyOutcome.Refused -> _messages.trySend(OcrMessage.COPY_FAILED)
        }
    }

    /** Suggested name of the Word file. */
    fun docxName(): String = TextExport.docxName((_state.value as? OcrState.Done)?.name ?: "")

    /** Writes the text as a Word document to [dest] (from the system create-document picker). */
    fun saveDocx(dest: Uri) {
        val s = _state.value as? OcrState.Done ?: return
        if (s.shown.isBlank || _busy.value != null) return
        _busy.value = OcrBusy.SAVING
        exportJob = viewModelScope.launch {
            try {
                val r = TextExport.saveDocx(getApplication(), s.shown.pages, dest)
                if (r.isSuccess) {
                    markExported(s)
                    _messages.trySend(OcrMessage.SAVED)
                } else {
                    _messages.trySend(OcrMessage.SAVE_FAILED)
                }
            } finally {
                _busy.value = null
            }
        }
    }

    /** Prepares a share of the text; the chooser arrives on [shareIntents]. */
    fun share() {
        val s = _state.value as? OcrState.Done ?: return
        if (s.shown.isBlank || _busy.value != null) return
        _busy.value = OcrBusy.SHARING
        exportJob = viewModelScope.launch {
            try {
                val intent = TextExport.prepareShare(getApplication(), s.shown.pages, s.name)
                markExported(s)
                sharedView = s.showUncertain
                _shareIntents.trySend(intent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.trySend(OcrMessage.SHARE_FAILED)
            } finally {
                _busy.value = null
            }
        }
    }

    /** The share could not be started (no app can take it): the view that was being shared is not exported. */
    fun shareFailed() {
        val s = _state.value as? OcrState.Done ?: return
        val view = sharedView ?: s.showUncertain
        sharedView = null
        _state.value = withExported(s, view, false)
    }

    /** The view ([OcrState.Done.showUncertain]) of the last share handed to the screen. */
    private var sharedView: Boolean? = null

    /**
     * [s] (the state when the export started) was exported: marks the view it showed then, even if
     * the switch moved since (saving takes a while and the switch is disabled meanwhile anyway).
     */
    private fun markExported(s: OcrState.Done) {
        val now = _state.value as? OcrState.Done ?: return
        if (now.result === s.result) _state.value = withExported(now, s.showUncertain, true)
    }

    private fun withExported(s: OcrState.Done, full: Boolean, value: Boolean): OcrState.Done = when {
        !s.result.hasUncertain -> s.copy(exportedFiltered = value, exportedFull = value)
        full -> s.copy(exportedFull = value)
        else -> s.copy(exportedFiltered = value)
    }

    /** Stops opening and running; discards a locked copy; closes an owned document, detaches a borrowed one. */
    private fun abandon() {
        generation++
        readyBeforeRun = null
        openJob?.cancel()
        openJob = null
        runJob?.cancel()
        runJob = null
        locked?.let { reader.discard(it) }
        locked = null
        val doc = document
        document = null
        if (doc != null && !borrowed) reader.close(doc)
        borrowed = false
    }

    override fun onCleared() {
        exportJob?.cancel()
        abandon()
    }

    private companion object {
        /** Saved-state key of the chosen engine's [OcrEngineKind.name]. */
        const val KEY_ENGINE = "ocr_engine"
    }
}
