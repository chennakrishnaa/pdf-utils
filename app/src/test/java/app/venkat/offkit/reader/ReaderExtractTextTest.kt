package app.venkat.offkit.reader

import app.venkat.offkit.engine.OcrEngineKind
import app.venkat.offkit.feature.ocr.TAG_OCR_ENGINE_STANDARD
import android.app.Application
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.MainActivity
import app.venkat.offkit.OnboardingSeenRule
import app.venkat.offkit.PdfUtilApp
import app.venkat.offkit.ViewRequests
import app.venkat.offkit.core.CoreTestSupport
import app.venkat.offkit.core.PdfReader
import app.venkat.offkit.core.ReaderDocument
import app.venkat.offkit.core.RecentFilesStore
import app.venkat.offkit.engine.PageDims
import app.venkat.offkit.feature.ocr.OcrState
import app.venkat.offkit.feature.ocr.OcrViewModel
import app.venkat.offkit.feature.ocr.TAG_OCR_CHOOSE
import app.venkat.offkit.feature.ocr.TAG_OCR_FILE
import app.venkat.offkit.feature.ocr.TAG_OCR_RUN
import app.venkat.offkit.feature.reader.ReaderViewModel
import app.venkat.offkit.feature.reader.TAG_PASSWORD_DIALOG
import app.venkat.offkit.feature.reader.TAG_PASSWORD_FIELD
import app.venkat.offkit.feature.reader.TAG_PASSWORD_UNLOCK
import app.venkat.offkit.feature.reader.TAG_READER_COMPRESS
import app.venkat.offkit.feature.reader.TAG_READER_EXTRACT_TEXT
import app.venkat.offkit.feature.reader.TAG_READER_GO_TO_PAGE
import app.venkat.offkit.feature.reader.TAG_READER_MENU
import app.venkat.offkit.feature.reader.TAG_READER_OPEN_ANOTHER
import app.venkat.offkit.feature.reader.TAG_READER_PRINT
import app.venkat.offkit.feature.reader.TAG_READER_SAVE_COPY
import app.venkat.offkit.feature.reader.TAG_READER_TITLE
import app.venkat.offkit.ui.components.TAG_ACTION_BACK
import app.venkat.offkit.ui.home.TAG_TOOL_OCR
import app.venkat.offkit.ui.nav.AppNavHost
import app.venkat.offkit.ui.nav.Routes
import app.venkat.offkit.ui.nav.ToolHandoffs
import app.venkat.offkit.ui.theme.OffkitTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** "Extract text" in the reader's menu: the hand-off of the open document to the OCR tool. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReaderExtractTextTest {
    @get:Rule(order = Int.MIN_VALUE)
    val onboardingSeen = OnboardingSeenRule()

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private lateinit var app: Application
    private lateinit var fake: FakePdfEngine
    private lateinit var nav: NavHostController
    private lateinit var requests: ViewRequests
    private val bytes = ByteArray(10_000) { (it % 251).toByte() }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        CoreTestSupport.clearFileProviderCache()
        fake = FakePdfEngine()
        fake.readerPages = List(4) { PageDims(595f, 842f) }
        (app as PdfUtilApp).engine = fake
        RecentFilesStore.resetForTesting()
        requests = ViewModelProvider(rule.activity)[ViewRequests::class.java]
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
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    @After
    fun tearDown() = RecentFilesStore.resetForTesting()

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun waitUntil(message: String, condition: () -> Boolean) = CoreTestSupport.idleUntil(rule, message = message, condition = condition)

    private fun title(): String? = rule.onAllNodesWithTag(TAG_READER_TITLE).fetchSemanticsNodes()
        .singleOrNull()?.config?.get(SemanticsProperties.Text)?.joinToString()

    private fun routes() = nav.currentBackStack.value.mapNotNull { it.destination.route }

    private fun readerDirs(): List<File> =
        File(app.cacheDir, "jobs").listFiles().orEmpty().filter { it.name.startsWith(PdfReader.READER_DIR_PREFIX) }

    private fun click(tag: String) {
        rule.onNodeWithTag(tag).performClick()
        rule.waitForIdle()
    }

    private fun openReader(name: String) {
        rule.runOnUiThread { requests.post(CoreTestSupport.contentUri(app, name, bytes)) }
        waitUntil("reader shows $name") { title() == name }
    }

    private fun unlock(password: String) {
        waitUntil("password prompt") { exists(TAG_PASSWORD_DIALOG) }
        rule.onNodeWithTag(TAG_PASSWORD_FIELD).performTextInput(password)
        click(TAG_PASSWORD_UNLOCK)
    }

    private fun readerVm(): ReaderViewModel {
        val entry = nav.currentBackStack.value.last { it.destination.route == Routes.READER }
        return ViewModelProvider(entry)[ReaderViewModel::class.java]
    }

    private fun openDocument(): ReaderDocument = checkNotNull(readerVm().actions.extractTextSource())

    private fun extractTextFromMenu(): OcrViewModel {
        click(TAG_READER_MENU)
        click(TAG_READER_EXTRACT_TEXT)
        waitUntil("ocr on top") { nav.currentDestination?.route == Routes.OCR }
        val vm = ViewModelProvider(nav.currentBackStackEntry!!)[OcrViewModel::class.java]
        waitUntil("ready") { vm.state.value is OcrState.Ready }
        rule.waitForIdle()
        return vm
    }

    @Test
    fun extractTextComesRightAfterCompressAndIsEnabled() {
        openReader("report.pdf")
        click(TAG_READER_MENU)
        val order = listOf(
            TAG_READER_GO_TO_PAGE, TAG_READER_SAVE_COPY, TAG_READER_COMPRESS,
            TAG_READER_EXTRACT_TEXT, TAG_READER_PRINT, TAG_READER_OPEN_ANOTHER,
        )
        val ys = order.map { rule.onNodeWithTag(it).fetchSemanticsNode().positionInRoot.y }
        assertEquals("menu order", ys.sorted(), ys)
        assertEquals("all distinct", order.size, ys.distinct().size)
        rule.onNodeWithTag(TAG_READER_EXTRACT_TEXT).assertIsEnabled()
    }

    @Test
    fun noEntryWhileThePasswordPromptShows() {
        fake.readerPassword = "pw"
        rule.runOnUiThread { requests.post(CoreTestSupport.contentUri(app, "locked.pdf", bytes)) }
        waitUntil("password prompt") { exists(TAG_PASSWORD_DIALOG) }
        assertFalse("no menu without an open document", exists(TAG_READER_MENU))
        assertFalse(exists(TAG_READER_EXTRACT_TEXT))
    }

    @Test
    fun extractTextOpensTheToolReadyOnTheReadersDocumentWithoutACopy() {
        openReader("report.pdf")
        val doc = openDocument()
        val vm = extractTextFromMenu()
        assertEquals(listOf(Routes.HOME, Routes.READER, Routes.OCR), routes())
        val ready = vm.state.value as OcrState.Ready
        assertEquals("report.pdf", ready.name)
        assertEquals(4, ready.pageCount)
        assertTrue(exists(TAG_OCR_FILE))
        // (TAG_OCR_CHOOSE is also the file card's "Change" button, so it is no evidence here.)
        assertNull("no picker launched", org.robolectric.Shadows.shadowOf(rule.activity).nextStartedActivityForResult)
        assertEquals("no second copy on disk", listOf(doc.dir), readerDirs())
        // Taken once: nothing is left in the holder.
        assertNull(ViewModelProvider(rule.activity)[ToolHandoffs::class.java].takeDocument())
    }

    @Test
    fun theEngineCanBeChosenOnTheReadersDocumentBeforeTheRun() {
        openReader("report.pdf")
        val vm = extractTextFromMenu()
        assertEquals("Enhanced is the default", OcrEngineKind.PADDLE, vm.engine.value)
        rule.onNodeWithTag(TAG_OCR_ENGINE_STANDARD).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(OcrEngineKind.TESSERACT, vm.engine.value)
        assertTrue("still Ready: nothing ran", vm.state.value is OcrState.Ready)
        assertTrue(fake.ocrCalls.isEmpty())
    }

    @Test
    fun aRunOnTheReadersDocumentWithTheDefaultEngineSendsEnhancedToTheEngine() {
        fake.ocrTexts[0] = "zero"
        openReader("report.pdf")
        val vm = extractTextFromMenu()
        rule.runOnUiThread { vm.setRange("1", "1") }
        rule.waitForIdle()
        rule.onNodeWithTag(TAG_OCR_RUN).performClick()
        waitUntil("done") { vm.state.value is OcrState.Done }
        assertEquals("nothing chose an engine: the default reached the engine", listOf(OcrEngineKind.PADDLE), fake.ocrEngines)
        assertEquals(OcrEngineKind.PADDLE, (vm.state.value as OcrState.Done).engine)
        assertEquals(listOf("zero"), (vm.state.value as OcrState.Done).result.pages)
    }

    @Test
    fun backReturnsToTheReaderWithItsDocumentStillOpen() {
        openReader("report.pdf")
        val doc = openDocument()
        extractTextFromMenu()
        click(TAG_ACTION_BACK)
        waitUntil("reader back") { nav.currentDestination?.route == Routes.READER && title() == "report.pdf" }
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        assertEquals(listOf(Routes.HOME, Routes.READER), routes())
        assertSame("same document", doc, openDocument())
        assertFalse("not closed by the tool", doc.closed)
        assertTrue(doc.dir.isDirectory)
        assertEquals(listOf(doc.dir), readerDirs())
        // Still usable: the menu works again and the tool opens Ready on it a second time.
        val again = extractTextFromMenu()
        assertEquals("report.pdf", (again.state.value as OcrState.Ready).name)
    }

    @Test
    fun anOpenWithRequestWhileTheToolIsOnTopPushesASecondReaderAndLeavesTheBorrowedDocumentOpen() {
        openReader("report.pdf")
        val doc = openDocument()
        val vm = extractTextFromMenu()
        rule.runOnUiThread { requests.post(CoreTestSupport.contentUri(app, "chat.pdf", bytes), fromOtherApp = true) }
        waitUntil("second reader") { nav.currentDestination?.route == Routes.READER && title() == "chat.pdf" }
        assertEquals(listOf(Routes.HOME, Routes.READER, Routes.OCR, Routes.READER), routes())
        assertFalse("the borrowed document is not closed", doc.closed)
        assertTrue(doc.dir.isDirectory)
        assertEquals("report.pdf", (vm.state.value as OcrState.Ready).name)
    }

    @Test
    fun aProtectedDocumentIsHandedOverToo() {
        fake.readerPassword = "pw"
        rule.runOnUiThread { requests.post(CoreTestSupport.contentUri(app, "locked.pdf", bytes)) }
        unlock("pw")
        waitUntil("reader shows locked.pdf") { title() == "locked.pdf" }
        val doc = openDocument()
        assertTrue(doc.isEncrypted)
        click(TAG_READER_MENU)
        rule.onNodeWithTag(TAG_READER_EXTRACT_TEXT).assertIsEnabled()
        click(TAG_READER_EXTRACT_TEXT)
        waitUntil("ocr on top") { nav.currentDestination?.route == Routes.OCR }
        val vm = ViewModelProvider(nav.currentBackStackEntry!!)[OcrViewModel::class.java]
        waitUntil("ready") { vm.state.value is OcrState.Ready }
        assertEquals("locked.pdf", (vm.state.value as OcrState.Ready).name)
        assertFalse("no second password prompt", exists(TAG_PASSWORD_DIALOG))
        assertEquals(listOf(doc.dir), readerDirs())
    }

    @Test
    fun theDocumentHandOffIsTakenOnceAndSeparateFromCompress() {
        val holder = ToolHandoffs()
        assertNull(holder.takeDocument())
        val doc = ReaderDocument("x.pdf", emptyList(), File("d"), File("d/x.pdf"))
        holder.postDocument(doc)
        assertNull("the Compress slot is separate", holder.take())
        assertSame(doc, holder.takeDocument())
        assertNull(holder.takeDocument())
    }

    @Test
    fun theHomeCardStillStartsEmpty() {
        // After a round trip through the reader's Extract text, the Home card's tool is not handed it.
        openReader("report.pdf")
        extractTextFromMenu()
        click(TAG_ACTION_BACK)
        waitUntil("reader back") { nav.currentDestination?.route == Routes.READER && title() == "report.pdf" }
        click(TAG_ACTION_BACK)
        waitUntil("home") { nav.currentDestination?.route == Routes.HOME && exists(TAG_TOOL_OCR) }
        waitUntil("reader's copy deleted") { readerDirs().isEmpty() }
        rule.onNodeWithTag(TAG_TOOL_OCR).performScrollTo().performClick()
        rule.waitForIdle()
        waitUntil("ocr route") { nav.currentDestination?.route == Routes.OCR }
        waitUntil("empty") { exists(TAG_OCR_CHOOSE) }
        val vm = ViewModelProvider(nav.currentBackStackEntry!!)[OcrViewModel::class.java]
        assertEquals(OcrState.Empty, vm.state.value)
    }
}
