package app.venkat.offkit.ocr

import app.venkat.offkit.TestPageTexts
import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.MainActivity
import app.venkat.offkit.OnboardingSeenRule
import app.venkat.offkit.PdfUtilApp
import app.venkat.offkit.R
import app.venkat.offkit.ViewRequests
import app.venkat.offkit.core.CoreTestSupport
import app.venkat.offkit.core.RecentFilesStore
import app.venkat.offkit.core.textexport.DocxWriter
import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.engine.OcrMark
import app.venkat.offkit.engine.OcrMarkKind
import app.venkat.offkit.engine.ocr.OcrAlternative
import app.venkat.offkit.engine.ocr.OcrChar
import app.venkat.offkit.feature.ocr.TAG_OCR_MARKS_NOTE
import app.venkat.offkit.feature.ocr.OcrMarkedWords
import app.venkat.offkit.feature.ocr.OcrCorrectedWords
import app.venkat.offkit.feature.ocr.TAG_OCR_CORRECTIONS
import app.venkat.offkit.feature.ocr.TAG_OCR_CORRECTIONS_MORE
import app.venkat.offkit.feature.ocr.ocrCorrectionTag
import app.venkat.offkit.feature.ocr.ocrMarkedTextTag
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.engine.PdfError
import app.venkat.offkit.feature.ocr.OcrScreen
import app.venkat.offkit.feature.ocr.OcrState
import app.venkat.offkit.feature.ocr.OcrViewModel
import app.venkat.offkit.feature.ocr.TAG_OCR_CHOOSE
import app.venkat.offkit.feature.ocr.TAG_OCR_COPY
import app.venkat.offkit.feature.ocr.TAG_OCR_ENGINE_ENHANCED
import app.venkat.offkit.feature.ocr.TAG_OCR_ENGINE_HINT
import app.venkat.offkit.feature.ocr.TAG_OCR_ENGINE_STANDARD
import app.venkat.offkit.feature.ocr.TAG_OCR_ERROR_ACTION
import app.venkat.offkit.feature.ocr.TAG_OCR_ERROR_ROOT
import app.venkat.offkit.feature.ocr.TAG_OCR_TRY_STANDARD
import app.venkat.offkit.feature.ocr.TAG_OCR_FILE
import app.venkat.offkit.feature.ocr.TAG_OCR_LONG_NOTE
import app.venkat.offkit.feature.ocr.TAG_OCR_PROGRESS
import app.venkat.offkit.feature.ocr.TAG_OCR_RESULT
import app.venkat.offkit.feature.ocr.TAG_OCR_ROOT
import app.venkat.offkit.feature.ocr.TAG_OCR_RUN
import app.venkat.offkit.feature.ocr.TAG_OCR_SAVE
import app.venkat.offkit.feature.ocr.TAG_OCR_SHARE
import app.venkat.offkit.feature.ocr.TAG_OCR_SUMMARY
import app.venkat.offkit.feature.ocr.TAG_OCR_TRY_OTHER_ENGINE
import app.venkat.offkit.feature.ocr.TAG_OCR_UNCERTAIN
import app.venkat.offkit.feature.reader.TAG_PASSWORD_DIALOG
import app.venkat.offkit.ui.components.TAG_JOB_RESET
import app.venkat.offkit.ui.components.TAG_LEAVE_CONFIRM
import app.venkat.offkit.ui.components.TAG_LEAVE_STAY
import app.venkat.offkit.ui.home.TAG_TOOL_OCR
import app.venkat.offkit.ui.home.TAG_TOOL_READ
import app.venkat.offkit.ui.nav.AppNavHost
import app.venkat.offkit.ui.nav.Routes
import app.venkat.offkit.ui.theme.OffkitTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OcrScreenTest {
    @get:Rule(order = Int.MIN_VALUE)
    val onboardingSeen = OnboardingSeenRule()

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private lateinit var app: Application
    private lateinit var fake: FakePdfEngine
    private lateinit var vm: OcrViewModel
    private var backCalls = 0

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        CoreTestSupport.clearFileProviderCache()
        fake = FakePdfEngine()
        (app as PdfUtilApp).engine = fake
        RecentFilesStore.resetForTesting()
        rule.runOnUiThread { rule.activity.setContent { OffkitTheme { OcrScreen(onBack = { backCalls++ }) } } }
        rule.waitForIdle()
        vm = ViewModelProvider(rule.activity)[OcrViewModel::class.java]
    }

    @After
    fun tearDown() = RecentFilesStore.resetForTesting()

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun textShown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(message: String, condition: () -> Boolean) = CoreTestSupport.idleUntil(rule, message = message, condition = condition)

    private fun open(name: String = "scan.pdf") {
        val uri = CoreTestSupport.contentUri(app, name, "%PDF-1.7".toByteArray())
        rule.runOnUiThread { vm.open(uri) }
        waitUntil("opened") { vm.state.value !is OcrState.Opening }
        rule.waitForIdle()
    }

    private fun toResult(texts: Map<Int, String>) {
        fake.readerPages = List(texts.size.coerceAtLeast(1)) { PageDims(595f, 842f) }
        fake.ocrTexts.putAll(texts)
        open()
        rule.onNodeWithTag(TAG_OCR_RUN).performClick()
        waitUntil("result") { exists(TAG_OCR_RESULT) }
    }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun string(id: Int) = app.getString(id)

    private fun tagText(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()

    @Test
    fun emptyReadyRunningAndErrorRender() {
        assertTrue(exists(TAG_OCR_CHOOSE))
        rule.onNodeWithTag(TAG_OCR_RUN).assertIsNotEnabled()

        fake.readerPages = List(60) { PageDims(595f, 842f) }
        open()
        assertTrue(exists(TAG_OCR_FILE))
        rule.onNodeWithTag(TAG_OCR_RUN).assertIsEnabled()
        assertTrue("over 50 pages: long note", exists(TAG_OCR_LONG_NOTE))
        rule.runOnUiThread { vm.setRange("1", "5") }
        rule.waitForIdle()
        assertTrue(!exists(TAG_OCR_LONG_NOTE))
        rule.runOnUiThread { vm.setRange("9", "5") }
        rule.waitForIdle()
        rule.onNodeWithTag(TAG_OCR_RUN).assertIsNotEnabled()
        rule.runOnUiThread { vm.setRange("1", "2") }

        fake.ocrDelayMs[0] = 3_000
        rule.waitForIdle()
        rule.onNodeWithTag(TAG_OCR_RUN).performClick()
        waitUntil("running") { exists(TAG_OCR_PROGRESS) }
        assertTrue(textShown(app.getString(R.string.ocr_progress, 1, 2)))
        back() // Back cancels the run
        waitUntil("ready again") { exists(TAG_OCR_FILE) }

        fake.ocrDelayMs.clear()
        fake.ocrErrors[0] = PdfError.EngineCrashed
        rule.onNodeWithTag(TAG_OCR_RUN).performClick()
        waitUntil("error") { exists(TAG_OCR_ERROR_ROOT) }
        assertTrue(textShown(string(R.string.job_try_again)))
    }

    @Test
    fun passwordPromptShowsForAProtectedPdf() {
        fake.readerPassword = "pw"
        open("locked.pdf")
        waitUntil("prompt") { exists(TAG_PASSWORD_DIALOG) }
        assertTrue(exists(TAG_OCR_ROOT))
    }

    @Test
    fun blankResultDisablesTheActions() {
        toResult(mapOf(0 to "  "))
        assertTrue(textShown(string(R.string.ocr_result_none)))
        rule.onNodeWithTag(TAG_OCR_COPY).assertIsNotEnabled()
        rule.onNodeWithTag(TAG_OCR_SAVE).assertIsNotEnabled()
        rule.onNodeWithTag(TAG_OCR_SHARE).assertIsNotEnabled()
        back()
        assertEquals("nothing to lose: leaves at once", 1, backCalls)
    }

    @Test
    fun copyPutsTheTextOnTheClipboardAndTheResultCanBeLeft() {
        fake.ocrErrors[1] = PdfError.Corrupt
        toResult(mapOf(0 to "Hello world", 1 to "", 2 to "Bye"))
        rule.onNodeWithTag(TAG_OCR_SUMMARY).assertExists()
        assertTrue(textShown(app.resources.getQuantityString(R.plurals.ocr_result_failed, 1, 1)))
        rule.onNodeWithTag(TAG_OCR_COPY).performClick()
        rule.waitForIdle()
        val clip = (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!
        assertEquals("Hello world\n\n\n\nBye", clip.getItemAt(0).text.toString())
        back()
        assertEquals("copied: no dialog", 1, backCalls)
    }

    @Test
    fun copyOfTooMuchTextSaysToSaveOrShare() {
        toResult(mapOf(0 to "x".repeat(150_000)))
        rule.onNodeWithTag(TAG_OCR_COPY).performClick()
        waitUntil("too large message") { textShown(string(R.string.ocr_copy_too_large)) }
    }

    @Test
    fun discardDialogKeepsThenLeaves() {
        toResult(mapOf(0 to "Some text"))
        back()
        waitUntil("dialog") { exists(TAG_LEAVE_STAY) }
        assertTrue(textShown(string(R.string.ocr_discard_title)))
        rule.onNodeWithTag(TAG_LEAVE_STAY).performClick()
        rule.waitForIdle()
        assertEquals(0, backCalls)
        assertTrue(exists(TAG_OCR_RESULT))
        back()
        rule.onNodeWithTag(TAG_LEAVE_CONFIRM).performClick()
        rule.waitForIdle()
        assertEquals(1, backCalls)
    }

    @Test
    fun shareStartsAChooserWithTheText() {
        toResult(mapOf(0 to "Share me"))
        rule.onNodeWithTag(TAG_OCR_SHARE).performClick()
        var started: Intent? = null
        waitUntil("chooser") { started = shadowOf(rule.activity).nextStartedActivity; started != null }
        assertEquals(Intent.ACTION_CHOOSER, started!!.action)
        @Suppress("DEPRECATION")
        val send = started!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals("Share me", send.getStringExtra(Intent.EXTRA_TEXT))
        back()
        assertEquals("shared: no dialog", 1, backCalls)
    }

    @Test
    fun saveAsWordAsksForADestinationThenWritesADocx() {
        toResult(mapOf(0 to "Word text"))
        rule.onNodeWithTag(TAG_OCR_SAVE).performClick()
        rule.waitForIdle()
        val ask = shadowOf(rule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, ask.action)
        assertEquals(DocxWriter.MIME, ask.type)
        assertEquals("scan.docx", ask.getStringExtra(Intent.EXTRA_TITLE))

        val sink = ByteArrayOutputStream()
        rule.runOnUiThread { vm.saveDocx(CoreTestSupport.saveDestination(app, sink, "scan.docx")) }
        waitUntil("saved message") { textShown(string(R.string.ocr_saved)) }
        val bytes = sink.toByteArray()
        assertTrue("a zip (docx)", bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte())
        assertTrue("not added to recents", RecentFilesStore.get(app).recents.value.isEmpty())
    }

    @Test
    fun saveFailureIsShown() {
        toResult(mapOf(0 to "Word text"))
        val failing = object : OutputStream() {
            override fun write(b: Int) = throw IOException("disk full")
            override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("disk full")
        }
        rule.runOnUiThread { vm.saveDocx(CoreTestSupport.saveDestination(app, failing, "scan.docx")) }
        waitUntil("failure message") { textShown(string(R.string.ocr_save_failed)) }
        back()
        waitUntil("still unsaved: dialog") { exists(TAG_LEAVE_STAY) }
    }

    // --- Show uncertain text ---

    private fun clipText() =
        (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString()

    private fun toggle() {
        rule.onNodeWithTag(TAG_OCR_UNCERTAIN).performClick()
        rule.waitForIdle()
    }

    private fun toUncertainResult() {
        fake.ocrFullTexts[0] = "Dear reader zq#vx"
        toResult(mapOf(0 to "Dear reader"))
    }

    private fun docxText(bytes: ByteArray): String {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.name == "word/document.xml") {
                    val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                        .newDocumentBuilder().parse(ByteArrayInputStream(zip.readBytes()))
                    return doc.documentElement.textContent
                }
            }
        }
        error("no document.xml")
    }

    @Test
    fun switchIsAbsentWhenNothingWasLeftOut() {
        toResult(mapOf(0 to "Plain words"))
        assertFalse(exists(TAG_OCR_UNCERTAIN))
        assertFalse(textShown(string(R.string.ocr_show_uncertain)))
    }

    @Test
    fun switchChangesThePreviewAndCopy() {
        toUncertainResult()
        assertTrue(exists(TAG_OCR_UNCERTAIN))
        assertTrue(textShown(string(R.string.ocr_show_uncertain_note)))
        assertTrue(textShown("Dear reader"))
        assertFalse(textShown("zq#vx"))
        rule.onNodeWithTag(TAG_OCR_COPY).performClick()
        rule.waitForIdle()
        assertEquals("Dear reader", clipText())

        toggle()
        assertTrue(textShown("Dear reader zq#vx"))
        back()
        waitUntil("full view not exported: dialog") { exists(TAG_LEAVE_STAY) }
        rule.onNodeWithTag(TAG_LEAVE_STAY).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(TAG_OCR_COPY).performClick()
        rule.waitForIdle()
        assertEquals("Dear reader zq#vx", clipText())

        toggle()
        assertFalse(textShown("zq#vx"))
        back()
        assertEquals("both views copied: no dialog", 1, backCalls)
    }

    @Test
    fun shareUsesTheShownView() {
        toUncertainResult()
        for ((expected, flip) in listOf("Dear reader" to false, "Dear reader zq#vx" to true)) {
            if (flip) toggle()
            rule.onNodeWithTag(TAG_OCR_SHARE).performClick()
            var started: Intent? = null
            waitUntil("chooser") { started = shadowOf(rule.activity).nextStartedActivity; started != null }
            @Suppress("DEPRECATION")
            val send = started!!.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertEquals(expected, send.getStringExtra(Intent.EXTRA_TEXT))
            waitUntil("idle") { vm.busy.value == null }
        }
    }

    @Test
    fun saveUsesTheShownView() {
        toUncertainResult()
        for ((expected, flip) in listOf("Dear reader" to false, "Dear reader zq#vx" to true)) {
            if (flip) toggle()
            val sink = ByteArrayOutputStream()
            rule.runOnUiThread { vm.saveDocx(CoreTestSupport.saveDestination(app, sink, "scan.docx")) }
            waitUntil("saved") { vm.busy.value == null && (vm.state.value as OcrState.Done).exported }
            assertEquals(expected, docxText(sink.toByteArray()))
        }
    }

    @Test
    fun onlyUncertainTextSaysSoAndActionsWaitForTheSwitch() {
        fake.ocrFullTexts[0] = "lvq ~# zz"
        toResult(mapOf(0 to ""))
        assertTrue(textShown(string(R.string.ocr_result_unclear)))
        assertFalse(textShown(string(R.string.ocr_result_none)))
        rule.onNodeWithTag(TAG_OCR_COPY).assertIsNotEnabled()
        rule.onNodeWithTag(TAG_OCR_SAVE).assertIsNotEnabled()
        rule.onNodeWithTag(TAG_OCR_SHARE).assertIsNotEnabled()
        toggle()
        assertFalse(textShown(string(R.string.ocr_result_unclear)))
        assertTrue(textShown(app.resources.getQuantityString(R.plurals.ocr_result_pages, 1, 1)))
        assertTrue(textShown("lvq ~# zz"))
        rule.onNodeWithTag(TAG_OCR_COPY).assertIsEnabled()
        rule.onNodeWithTag(TAG_OCR_SAVE).assertIsEnabled()
        rule.onNodeWithTag(TAG_OCR_SHARE).assertIsEnabled()
    }

    @Test
    fun switchSemantics() {
        toUncertainResult()
        val node = rule.onNodeWithTag(TAG_OCR_UNCERTAIN)
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        node.assert(hasText(string(R.string.ocr_show_uncertain)))
        node.assert(hasClickAction())
        node.assertIsOff()
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.ocr_switch_off)))
        toggle()
        node.assertIsOn()
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.ocr_switch_on)))
    }

    @Test
    fun homeShowsTheCardBelowReadAndItOpensTheTool() {
        lateinit var nav: NavHostController
        val requests = ViewModelProvider(rule.activity)[ViewRequests::class.java]
        rule.runOnUiThread {
            rule.activity.setContent {
                OffkitTheme {
                    nav = rememberNavController()
                    val request by requests.request.collectAsState()
                    AppNavHost(
                        navController = nav,
                        viewRequest = request,
                        onViewRequestHandled = requests::handled,
                        onOpenDocument = { requests.post(it) },
                        onReturnToCaller = {},
                    )
                }
            }
        }
        rule.waitForIdle()
        val read = rule.onNodeWithTag(TAG_TOOL_READ).fetchSemanticsNode()
        val card = rule.onNodeWithTag(TAG_TOOL_OCR).performScrollTo().fetchSemanticsNode()
        assertTrue("below Read a PDF", card.positionInRoot.y > read.positionInRoot.y)
        assertTrue(textShown(string(R.string.tool_ocr_title)))
        rule.onNodeWithTag(TAG_TOOL_OCR).performClick()
        waitUntil("ocr route") { nav.currentDestination?.route == Routes.OCR }
        waitUntil("screen") { exists(TAG_OCR_CHOOSE) }
    }

    @Test
    fun readyOffersTheTwoEnginesEnhancedFirstAndChosen() {
        fake.readerPages = List(1) { PageDims(595f, 842f) }
        open()
        rule.onNodeWithTag(TAG_OCR_ENGINE_ENHANCED).performScrollTo().assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        rule.onNodeWithTag(TAG_OCR_ENGINE_STANDARD).performScrollTo().assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
        val enhanced = rule.onNodeWithTag(TAG_OCR_ENGINE_ENHANCED).fetchSemanticsNode()
        val standard = rule.onNodeWithTag(TAG_OCR_ENGINE_STANDARD).fetchSemanticsNode()
        assertTrue("Enhanced listed first", enhanced.positionInRoot.y < standard.positionInRoot.y)
        assertEquals(OcrEngineKind.PADDLE, vm.engine.value)
        assertTrue(textShown(string(R.string.ocr_section_engine)))
        assertEquals("You can run the other engine afterwards and compare.", tagText(TAG_OCR_ENGINE_HINT))
        assertTrue(rule.onAllNodesWithText("Enhanced", substring = false).fetchSemanticsNodes().isNotEmpty())
        assertTrue(textShown("Best for scans, faded text and photos of pages."))
        assertTrue(textShown("Faster. Good for clean printed pages and tables."))
        assertFalse("no longer labelled experimental", textShown("xperimental"))
        assertFalse("no promise of handwriting", textShown("handwriting"))
        rule.onNodeWithTag(TAG_OCR_ENGINE_STANDARD).performClick()
        rule.waitForIdle()
        assertEquals(OcrEngineKind.TESSERACT, vm.engine.value)
        rule.onNodeWithTag(TAG_OCR_ENGINE_STANDARD).assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        rule.onNodeWithTag(TAG_OCR_ENGINE_ENHANCED).assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
    }

    @Test
    fun anEnhancedEngineThatCannotLoadShowsTheFallbackAndItRunsStandard() {
        fake.ocrUnsupported.add(OcrEngineKind.PADDLE) // an Enhanced engine whose models cannot be loaded
        fake.readerPages = List(2) { PageDims(595f, 842f) }
        fake.ocrTexts[0] = "a"
        fake.ocrTexts[1] = "b"
        open()
        rule.onNodeWithTag(TAG_OCR_ENGINE_ENHANCED).performScrollTo().performClick()
        rule.onNodeWithTag(TAG_OCR_RUN).performClick()
        waitUntil("error") { exists(TAG_OCR_TRY_STANDARD) }
        assertTrue(exists(TAG_OCR_ERROR_ROOT))
        assertEquals("Try the Standard engine", tagText(TAG_OCR_TRY_STANDARD))
        assertTrue(textShown("The Enhanced engine could not read this document on this device."))
        assertEquals(string(R.string.job_try_again), tagText(TAG_OCR_ERROR_ACTION))
        assertEquals(listOf(OcrEngineKind.PADDLE), fake.ocrEngines)
        assertEquals("no retry without a tap", OcrEngineKind.PADDLE, fake.ocrEngines.last())

        rule.onNodeWithTag(TAG_OCR_TRY_STANDARD).performClick()
        waitUntil("result") { exists(TAG_OCR_RESULT) }
        assertEquals(listOf(OcrEngineKind.PADDLE, OcrEngineKind.TESSERACT, OcrEngineKind.TESSERACT), fake.ocrEngines)
        assertTrue(textShown("Read with the Standard engine"))
        assertEquals(0, backCalls)
    }

    @Test
    fun theFallbackIsOfferedOnlyAfterEnhancedCouldNotRun() {
        fake.readerPages = List(1) { PageDims(595f, 842f) }
        fake.ocrTexts[0] = "a"
        open()
        // Standard's engine died: the ordinary error, no offer of the other engine.
        rule.onNodeWithTag(TAG_OCR_ENGINE_STANDARD).performScrollTo().performClick()
        fake.ocrErrors[0] = PdfError.EngineCrashed
        rule.onNodeWithTag(TAG_OCR_RUN).performClick()
        waitUntil("error") { exists(TAG_OCR_ERROR_ROOT) }
        assertFalse(exists(TAG_OCR_TRY_STANDARD))
        assertFalse(textShown("Try the Standard engine") || textShown("Try the Enhanced engine"))
        assertTrue(textShown(string(R.string.job_try_again)))
        // Enhanced could not reach the engine (not its fault): no offer either.
        rule.onNodeWithTag(TAG_JOB_RESET).performClick()
        waitUntil("ready") { exists(TAG_OCR_FILE) }
        rule.onNodeWithTag(TAG_OCR_ENGINE_ENHANCED).performScrollTo().performClick()
        fake.ocrErrors[0] = PdfError.EngineUnavailable
        rule.onNodeWithTag(TAG_OCR_RUN).performClick()
        waitUntil("error") { exists(TAG_OCR_ERROR_ROOT) }
        assertFalse(exists(TAG_OCR_TRY_STANDARD))
        // Enhanced's engine died: the offer, and Back to the range shows Standard selected.
        rule.onNodeWithTag(TAG_JOB_RESET).performClick()
        waitUntil("ready") { exists(TAG_OCR_FILE) }
        fake.ocrErrors[0] = PdfError.EngineCrashed
        rule.onNodeWithTag(TAG_OCR_RUN).performClick()
        waitUntil("fallback") { exists(TAG_OCR_TRY_STANDARD) }
        rule.onNodeWithTag(TAG_OCR_ERROR_ACTION).performClick()
        waitUntil("ready") { exists(TAG_OCR_FILE) }
        rule.onNodeWithTag(TAG_OCR_ENGINE_STANDARD).assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        rule.onNodeWithTag(TAG_OCR_ENGINE_ENHANCED).assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
    }

    @Test
    fun summaryNamesTheEngineAndTryTheOtherAsksBeforeDiscarding() {
        toResult(mapOf(0 to "Some text"))
        val summary = rule.onNodeWithTag(TAG_OCR_SUMMARY).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()
        assertTrue(summary, summary.contains("Read with the Enhanced engine"))
        assertFalse("no library names on screen", textShown("Tesseract") || textShown("Paddle"))
        assertEquals("Try the Standard engine", tagText(TAG_OCR_TRY_OTHER_ENGINE))
        rule.onNodeWithTag(TAG_OCR_TRY_OTHER_ENGINE).performScrollTo().performClick()
        waitUntil("dialog") { exists(TAG_LEAVE_STAY) }
        rule.onNodeWithTag(TAG_LEAVE_STAY).performClick()
        rule.waitForIdle()
        assertEquals("the default run went to Enhanced", listOf(OcrEngineKind.PADDLE), fake.ocrEngines)
        assertEquals(OcrEngineKind.PADDLE, (vm.state.value as OcrState.Done).engine)
        fake.ocrUnsupported.clear()
        rule.onNodeWithTag(TAG_OCR_TRY_OTHER_ENGINE).performScrollTo().performClick()
        waitUntil("dialog") { exists(TAG_LEAVE_CONFIRM) }
        rule.onNodeWithTag(TAG_LEAVE_CONFIRM).performClick()
        waitUntil("rerun result") { (vm.state.value as? OcrState.Done)?.engine == OcrEngineKind.TESSERACT }
        rule.waitForIdle()
        assertEquals(listOf(OcrEngineKind.PADDLE, OcrEngineKind.TESSERACT), fake.ocrEngines)
        assertEquals(OcrEngineKind.TESSERACT, vm.engine.value)
        assertTrue(textShown("Read with the Standard engine"))
        assertEquals("the action now names the engine not used", "Try the Enhanced engine", tagText(TAG_OCR_TRY_OTHER_ENGINE))
        assertEquals(0, backCalls)
    }

    @Test
    fun tryTheOtherEngineAfterAnExportDoesNotAsk() {
        toResult(mapOf(0 to "Copied text"))
        rule.onNodeWithTag(TAG_OCR_COPY).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(TAG_OCR_TRY_OTHER_ENGINE).performScrollTo().performClick()
        waitUntil("rerun result") { (vm.state.value as? OcrState.Done)?.engine == OcrEngineKind.TESSERACT }
        assertFalse(exists(TAG_LEAVE_STAY))
    }

    @Test
    fun textLayerOnlyResultHasNoEngineLineAndNoTryOther() {
        fake.readerPages = List(1) { PageDims(595f, 842f) }
        fake.readerTexts[0] = TestPageTexts.grid("The quick brown fox jumps over the lazy dog again and again and again")
        open()
        rule.onNodeWithTag(TAG_OCR_RUN).performClick()
        waitUntil("result") { exists(TAG_OCR_RESULT) }
        assertFalse(exists(TAG_OCR_TRY_OTHER_ENGINE))
        assertFalse(textShown(string(R.string.ocr_result_engine_standard)))
        assertFalse(textShown(string(R.string.ocr_result_engine_enhanced)))
    }

    private fun markedWords(page: Int): List<String> =
        rule.onNodeWithTag(ocrMarkedTextTag(page)).fetchSemanticsNode()
            .config[OcrMarkedWords]

    @Test
    fun doubtfulWordsAreMarkedAndExplainedButCopiedAsPlainText() {
        val d = OcrMarkKind.DOUBTFUL
        // Page 1: "pqge" doubtful; the full text has an uncertain line first, so its mark sits later.
        fake.ocrFullTexts[0] = "zq ~~\nFirst pqge\n\nreads well"
        fake.ocrMarks[0] = listOf(OcrMark(6, 10, d))
        fake.ocrFullMarks[0] = listOf(OcrMark(12, 16, d))
        toResult(mapOf(0 to "First pqge\n\nreads well", 1 to "Plain second page"))
        val note = string(R.string.ocr_marks_note)
        assertTrue(exists(TAG_OCR_MARKS_NOTE))
        assertTrue(textShown(note))
        assertEquals(listOf("pqge"), markedWords(1))
        assertFalse("page 2 has no marks", exists(ocrMarkedTextTag(2)))
        val state = rule.onNodeWithTag(ocrMarkedTextTag(1)).fetchSemanticsNode()
            .config[SemanticsProperties.StateDescription]
        assertEquals(app.getString(R.string.ocr_marked_words, "pqge"), state)
        rule.onNodeWithTag(TAG_OCR_COPY).performClick()
        rule.waitForIdle()
        assertEquals("First pqge\n\nreads well\n\nPlain second page", clipText())
        // The other view: the same word, at its own offset.
        toggle()
        assertTrue(textShown("zq ~~"))
        assertEquals(listOf("pqge"), markedWords(1))
        assertTrue(exists(TAG_OCR_MARKS_NOTE))
        rule.onNodeWithTag(TAG_OCR_COPY).performClick()
        rule.waitForIdle()
        assertEquals("zq ~~\nFirst pqge\n\nreads well\n\nPlain second page", clipText())
    }

    @Test
    fun aResultWithoutMarksHasNoNoteAndNoMarkedText() {
        toResult(mapOf(0 to "Plain words", 1 to "More plain words"))
        assertFalse(exists(TAG_OCR_MARKS_NOTE))
        assertFalse(textShown(string(R.string.ocr_marks_note)))
        assertFalse(exists(ocrMarkedTextTag(1)))
        assertFalse(exists(ocrMarkedTextTag(2)))
    }

    @Test
    fun aCorrectedWordIsListedTaggedAndCopiedPlain() {
        val d = OcrMarkKind.DOUBTFUL
        // Page 1 read "quimdle" doubtfully (its 'm' unsure, 'n' the alternative); page 2 read "Quindle" clearly.
        val chars = "quimdle".mapIndexed { i, c ->
            if (i == 3) OcrChar("m", 0.3f, listOf(OcrAlternative("n", 0.6f)))
            else OcrChar(c.toString(), 0.99f, emptyList())
        }
        fake.ocrMarks[0] = listOf(OcrMark(4, 11, d, chars = chars), OcrMark(16, 20, d))
        fake.ocrAnchors[1] = listOf("Quindle")
        toResult(mapOf(0 to "The quimdle ran zorp", 1 to "Quindle again"))
        assertTrue(exists(TAG_OCR_CORRECTIONS))
        assertTrue(textShown(string(R.string.ocr_corrections_note)))
        assertEquals(app.getString(R.string.ocr_correction_entry, "quimdle", "quindle"), tagText(ocrCorrectionTag(0)))
        assertFalse(exists(ocrCorrectionTag(1)))
        assertFalse(exists(TAG_OCR_CORRECTIONS_MORE))
        val node = rule.onNodeWithTag(ocrMarkedTextTag(1)).fetchSemanticsNode()
        assertEquals(listOf("quindle"), node.config[OcrCorrectedWords])
        assertEquals(listOf("zorp"), node.config[OcrMarkedWords])
        val spoken = app.getString(R.string.ocr_marked_words, "zorp") + ". " +
            app.getString(R.string.ocr_corrected_words, app.getString(R.string.ocr_corrected_word, "quimdle", "quindle"))
        assertEquals(spoken, node.config[SemanticsProperties.StateDescription])
        // A doubtful word remains, so the dotted-underline note stays too.
        assertTrue(exists(TAG_OCR_MARKS_NOTE))
        rule.onNodeWithTag(TAG_OCR_COPY).performClick()
        rule.waitForIdle()
        assertEquals("The quindle ran zorp\n\nQuindle again", clipText())
    }

    @Test
    fun onlyDoubtfulMarksShowNoCorrections() {
        fake.ocrMarks[0] = listOf(OcrMark(6, 10, OcrMarkKind.DOUBTFUL))
        toResult(mapOf(0 to "First pqge", 1 to "Plain second page"))
        assertTrue(exists(TAG_OCR_MARKS_NOTE))
        assertFalse(exists(TAG_OCR_CORRECTIONS))
        assertFalse(textShown(string(R.string.ocr_corrections_note)))
    }
}
