package app.venkat.offkit.properties.core

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.core.UriIo
import app.venkat.offkit.core.sanitizeDisplayName
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/**
 * [UriIo]: SB-14 (only `content:` passes the picker gate), RDR-6 (a copy longer than its limit is
 * refused and leaves nothing), W7-1 and PR-1 (`describe` asks up to three queries and reports a
 * name only when the provider gave one).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UriIoPropTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test
    fun onlyContentSchemeUrisPassTheGate() {
        val schemes = listOf("content", "CONTENT", "Content", "file", "http", "https", "android.resource", "contentx", "", "data")
        Prop.forAll("isContentUri", cases = 1_000, gen = { r ->
            if (r.chance(0.1)) r.nastyString(20) else r.pick(schemes) + (if (r.nextBoolean()) "://" else ":") + r.nastyString(15)
        }) { s ->
            val uri = Uri.parse(s)
            assertEquals(s, uri.scheme == "content", UriIo.isContentUri(uri))
        }
        assertFalse(UriIo.isContentUri(null))
    }

    @Test
    fun aCopyIsRefusedExactlyWhenTheSourceExceedsTheLimitAndThenLeavesNothing() {
        Prop.forAll("RDR-6 bounded copy", cases = 500, gen = { r ->
            val len = if (r.chance(0.3)) r.pick(listOf(0, 1, 65_535, 65_536, 65_537, 131_072)) else r.nextInt(200_000)
            val max = when (r.nextInt(4)) {
                0 -> len.toLong()
                1 -> len - 1L
                2 -> len + 1L
                else -> r.nextLong(0, 200_000)
            }.coerceAtLeast(0)
            len to max
        }) { (len, max) ->
            val bytes = ByteArray(len) { (it * 31).toByte() }
            val src = Uri.parse("content://uriio.prop.src/${System.nanoTime()}")
            shadowOf(context.contentResolver).registerInputStreamSupplier(src) { ByteArrayInputStream(bytes) }
            val dest = File(tmp.root, "copy-${System.nanoTime()}.pdf")
            try {
                val n = UriIo.copyToFile(context, src, dest, maxBytes = max)
                assertTrue("copied $len over limit $max", len <= max)
                assertEquals(len.toLong(), n)
                assertArrayEquals(bytes, dest.readBytes())
            } catch (e: UriIo.InputTooLargeException) {
                assertTrue("refused $len under limit $max", len > max)
                assertFalse("partial copy left", dest.exists())
            }
        }
    }

    /** What the provider does for one query. */
    sealed interface Answer {
        data object Throws : Answer
        data object NoCursor : Answer
        data object NoRow : Answer
        data class Row(val name: String?, val size: Long?) : Answer
    }

    class ScriptedProvider : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
            val answer = script.getOrElse(calls.size) { Answer.NoRow }
            calls += projection?.toList()
            return when (answer) {
                Answer.Throws -> throw IllegalArgumentException("unknown column")
                Answer.NoCursor -> null
                Answer.NoRow -> MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME))
                is Answer.Row -> {
                    val cols = projection?.toList() ?: listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
                    MatrixCursor(cols.toTypedArray()).apply {
                        addRow(cols.map<String, Any?> { if (it == OpenableColumns.DISPLAY_NAME) answer.name else answer.size }.toTypedArray())
                    }
                }
            }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

        companion object {
            const val AUTHORITY = "uriio.prop.names"
            var script: List<Answer> = emptyList()
            val calls = ArrayList<List<String>?>()
        }
    }

    data class Case(val answers: List<Answer>, val segment: String)

    @Test
    fun describeReportsANameOnlyWhenAProviderQueryGaveOne() {
        Robolectric.setupContentProvider(ScriptedProvider::class.java, ScriptedProvider.AUTHORITY)
        val names = listOf(null, "", "  ", "report.pdf", "‮evil/fdp.exe", "​", "a:b\\c.pdf")
        Prop.forAll("W7-1/PR-1 describe", cases = 1_000, gen = { r ->
            Case(List(3) {
                when (r.nextInt(4)) {
                    0 -> Answer.Throws
                    1 -> Answer.NoCursor
                    2 -> Answer.NoRow
                    else -> Answer.Row(if (r.chance(0.3)) r.nastyString(10) else r.pick(names), if (r.nextBoolean()) null else r.nextLong(-5, 10_000))
                }
            }, r.pick(listOf("doc%3A42", "primary%3ADownload%2Fx.pdf", "1000000026", "a.pdf")))
        }) { c ->
            ScriptedProvider.script = c.answers
            ScriptedProvider.calls.clear()
            val uri = Uri.parse("content://${ScriptedProvider.AUTHORITY}/document/${c.segment}")
            // The documented rule: up to three queries (name and size, name alone, provider's columns),
            // stopping at the first non-blank name; a null name never overwrites one.
            var name: String? = null
            var size: Long? = null
            var queries = 0
            for (i in 0 until 3) {
                queries++
                val a = c.answers[i]
                if (a is Answer.Row) {
                    if (a.name != null) name = a.name
                    val hasSize = i != 1
                    if (size == null && hasSize && a.size != null) size = a.size.takeIf { it >= 0 }
                }
                if (!name.isNullOrBlank()) break
            }
            val reported = sanitizeDisplayName(name, "")
            val fallback = sanitizeDisplayName(uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':'), UriIo.FALLBACK_NAME)
            val picked = try {
                UriIo.describe(context, uri)
            } catch (e: Exception) {
                fail("describe threw $e for $c"); return@forAll
            }
            assertEquals("queries for $c", queries, ScriptedProvider.calls.size)
            assertEquals("nameReported for $c", reported.isNotEmpty(), picked.nameReported)
            assertEquals("name for $c", reported.ifEmpty { fallback }, picked.name)
            assertEquals("size for $c", size, picked.sizeBytes)
        }
    }
}
