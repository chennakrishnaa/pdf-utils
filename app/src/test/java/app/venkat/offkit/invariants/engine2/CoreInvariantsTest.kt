package app.venkat.offkit.invariants.engine2

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.core.ImageNormalizer
import app.venkat.offkit.core.RecentFile
import app.venkat.offkit.core.RecentFilesStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/** docs/invariants/engine-core-2.md: core entries I3-20 (recent files) and I3-21 (job file names). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CoreInvariantsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() = reset()

    @After
    fun tearDown() = reset()

    private fun reset() {
        context.getSharedPreferences("recent_files", Context.MODE_PRIVATE).edit().clear().commit()
        RecentFilesStore.resetForTesting()
    }

    /** A content Uri like a DocumentsProvider's for a deep folder path (document ids are percent-encoded). */
    private val longUri: Uri = Uri.parse("content://com.example.cloud.documents/document/" + "dir%2F".repeat(700) + "report.pdf")

    private fun entry(uri: Uri) = RecentFile(uri, "report.pdf", 1234L, 1_700_000_000_000L, "merge")

    private fun granted(): Set<Uri> = context.contentResolver.persistedUriPermissions.map { it.uri }.toSet()

    /** I3-20 asserted: the committed list survives a reload, and every grant held belongs to an entry. */
    @Test
    fun i3_20_everyCommittedListSurvivesAReload() {
        val store = RecentFilesStore.get(context)
        store.add(entry(longUri))
        val before = store.recents.value
        RecentFilesStore.resetForTesting()
        assertEquals(before, RecentFilesStore.get(context).recents.value)
        assertEquals(before.map { it.uri }.toSet(), granted())
    }

    /** I3-20 (was the counterexample): a 4,258-char Uri is not listed and no grant is taken for it. */
    @Test
    fun i3_20_longUriIsNotListedAndHoldsNoGrant() {
        assertTrue(longUri.toString().length > 4096)
        val short = Uri.parse("content://p/short.pdf")
        val store = RecentFilesStore.get(context)
        store.add(entry(short))
        store.add(entry(longUri))
        assertEquals(listOf(short), store.recents.value.map { it.uri })
        assertEquals(setOf(short), granted())
        RecentFilesStore.resetForTesting()
        assertEquals(listOf(short), RecentFilesStore.get(context).recents.value.map { it.uri })
        // At the limit (4,096 chars) the entry is kept, survives a reload, and holds the grant.
        val edge = Uri.parse("content://p/" + "a".repeat(4096 - "content://p/".length))
        RecentFilesStore.get(context).add(entry(edge))
        RecentFilesStore.resetForTesting()
        assertEquals(listOf(edge, short), RecentFilesStore.get(context).recents.value.map { it.uri })
        assertEquals(setOf(edge, short), granted())
    }

    /**
     * I3-21 (exhaustive over indices -1000..200,000 and the Int extremes, both kinds): the raw copy
     * and the normalised file of an index never coincide (normalizeFile's `finally { raw.delete() }`
     * would delete its own output), and all names of one job are distinct: `in_%03d.pdf` (PdfJobs,
     * transcribed: private), `img_%03d.raw/.jpg/.png` (the real ImageNormalizer functions).
     */
    @Test
    fun i3_21_jobFileNamesNeverCollide() {
        val dir = tmp.root
        val seen = HashSet<String>(1 shl 21)
        val indices = (-1000..200_000).asSequence() + sequenceOf(Int.MIN_VALUE, Int.MAX_VALUE)
        for (i in indices) {
            val raw = ImageNormalizer.rawFile(dir, i)
            assertEquals(dir, raw.parentFile)
            for (kind in listOf("jpg", "png")) {
                val n = ImageNormalizer.normalizedFile(dir, i, kind)
                assertNotEquals(raw, n)
                assertEquals(dir, n.parentFile)
                assertTrue(seen.add(n.name))
            }
            assertTrue(seen.add(raw.name))
            assertTrue(seen.add(String.format(Locale.ROOT, "in_%03d.pdf", i)))
        }
    }

    /** I3-21 on the real normalizeFile, sniffed path: the output exists, the raw copy is gone. */
    @Test
    fun i3_21_normalizeFileKeepsItsOutputAndRemovesTheRawCopy() {
        for ((k, head) in listOf(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1), byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0)).withIndex()) {
            for (index in listOf(0, 7, 999, 1000, 123_456)) {
                val raw = ImageNormalizer.rawFile(tmp.root, index).apply { writeBytes(head) }
                val out = ImageNormalizer.normalizeFile(raw, tmp.root, index)
                assertTrue("k=$k index=$index", out.isFile)
                assertFalse(raw.exists())
                assertEquals(head.size.toLong(), out.length())
                out.delete()
            }
        }
    }
}
