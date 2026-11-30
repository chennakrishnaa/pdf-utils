package app.venkat.offkit.properties.reader

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.FakePdfEngine
import app.venkat.offkit.MainActivity
import app.venkat.offkit.PdfUtilApp
import app.venkat.offkit.ViewRequests
import app.venkat.offkit.core.PdfJobs
import app.venkat.offkit.core.RecentFilesStore
import app.venkat.offkit.setOnboardingSeen
import app.venkat.offkit.ui.OpenWithIntentTest.TypeProvider
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/**
 * "Open with" over random intents delivered to the running activity (`onNewIntent`): an intent
 * becomes a reader request exactly when it is a `VIEW` of a `content:` Uri typed as a PDF or
 * untyped, and not relaunched from Recents (H5-4, `06f98ce`); an untyped one is marked unverified;
 * and the provider is never asked for the type on the main thread (H5-3, `091ac85`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OpenWithIntentPropertiesTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private var controller: ActivityController<MainActivity>? = null

    @Before
    fun setUp() {
        (app as PdfUtilApp).engine = FakePdfEngine()
        RecentFilesStore.resetForTesting()
        PdfJobs.get(app)
        setOnboardingSeen(true)
        TypeProvider.reset()
        Robolectric.setupContentProvider(TypeProvider::class.java, TypeProvider.AUTHORITY)
    }

    @After
    fun tearDown() {
        controller?.let { runCatching { it.pause().stop().destroy() } }
        RecentFilesStore.resetForTesting()
    }

    private data class Case(val action: String?, val scheme: String?, val type: String?, val flags: Int)

    @Test
    fun onlyAFreshContentPdfViewBecomesARequestAndTheMainThreadNeverAsksTheProvider() {
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN).setComponent(ComponentName(app, MainActivity::class.java)))
        controller = c
        c.setup()
        rule.waitForIdle()
        val requests = ViewModelProvider(c.get())[ViewRequests::class.java]
        Prop.forAll("open-with-intents", 500, { r ->
            Case(
                r.pick(Intent.ACTION_VIEW, Intent.ACTION_VIEW, Intent.ACTION_VIEW, Intent.ACTION_SEND, Intent.ACTION_EDIT, null),
                r.pick("content", "content", "content", "file", "https", null),
                r.pick(null, "application/pdf", "APPLICATION/PDF", "application/pdf; charset=binary", "image/png", "*/*", "text/plain", "application/x-pdf"),
                (if (r.chance(0.3)) Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY else 0) or
                    (if (r.nextBoolean()) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                    (if (r.chance(0.2)) Intent.FLAG_ACTIVITY_NEW_TASK else 0),
            )
        }) { case ->
            TypeProvider.answer = { "application/pdf" }
            val uri = case.scheme?.let { Uri.parse("$it://${TypeProvider.AUTHORITY}/${System.nanoTime()}/doc.pdf") }
            val intent = Intent(case.action).setComponent(ComponentName(app, MainActivity::class.java)).addFlags(case.flags)
            if (uri != null || case.type != null) intent.setDataAndType(uri, case.type)
            val before = TypeProvider.mainThreadCalls.get()
            requests.request.value?.let { requests.handled(it) }
            c.newIntent(intent)
            val got = requests.request.value
            got?.let { requests.handled(it) } // taken here, so the reader never opens it
            val accepted = case.action == Intent.ACTION_VIEW &&
                case.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 &&
                case.scheme == "content" &&
                (case.type == null || Intent.normalizeMimeType(case.type) == "application/pdf")
            holds((got != null) == accepted) { "request ${got?.uri} for $case (expected ${if (accepted) "one" else "none"})" }
            if (got != null) {
                holds(got.uri == uri && got.typeVerified == (case.type != null) && got.fromOtherApp) { "request ${got.uri} verified=${got.typeVerified} other=${got.fromOtherApp} for $case" }
            }
            holds(TypeProvider.mainThreadCalls.get() == before) { "provider asked for the type on the main thread for $case" }
        }
    }
}
