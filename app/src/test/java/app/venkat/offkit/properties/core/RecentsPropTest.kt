package app.venkat.offkit.properties.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.venkat.offkit.core.RecentFile
import app.venkat.offkit.core.RecentFilesStore
import app.venkat.offkit.core.UriIo
import app.venkat.offkit.core.sanitizeDisplayName
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.SplittableRandom

/**
 * Recent files: for any sequence of add / remove / clear / reload the store equals a simple list
 * model (newest first, one entry per Uri, at most MAX_ENTRIES, names sanitised: SB-2), survives
 * a reload unchanged, never parses stored data into more or duplicate entries, and only ever
 * hands out a read-only SEND chooser, never a VIEW or a write grant (L19, H5-4 in the store).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RecentsPropTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() = reset()

    @After
    fun tearDown() = reset()

    private fun reset() {
        context.getSharedPreferences("recent_files", Context.MODE_PRIVATE).edit().clear().commit()
        RecentFilesStore.resetForTesting()
    }

    sealed interface Op {
        data class Add(val n: Int, val name: String, val tool: String) : Op
        data class Remove(val n: Int) : Op
        data object Clear : Op
        data object Reload : Op
    }

    private fun uri(n: Int) = Uri.parse("content://dest.test/doc/$n")

    private fun op(r: SplittableRandom): Op = when (r.nextInt(20)) {
        in 0..12 -> Op.Add(r.nextInt(30), r.nastyString(30), "t".repeat(r.nextInt(40)))
        in 13..16 -> Op.Remove(r.nextInt(30))
        17 -> Op.Clear
        else -> Op.Reload
    }

    @Test
    fun anySequenceOfOperationsMatchesTheListModel() {
        Prop.forAll("recents == model", cases = 300, gen = { r -> List(1 + r.nextInt(40)) { op(r) } }, shrink = Prop::shrinkList) { ops ->
            reset()
            val model = ArrayList<RecentFile>()
            var store = RecentFilesStore.get(context)
            for ((i, op) in ops.withIndex()) {
                when (op) {
                    is Op.Add -> {
                        val f = RecentFile(uri(op.n), op.name, i.toLong(), 1000L + i, op.tool)
                        store.add(f)
                        model.removeAll { it.uri == f.uri }
                        model.add(0, f.copy(name = sanitizeDisplayName(op.name, UriIo.FALLBACK_NAME), tool = op.tool.take(32)))
                        while (model.size > RecentFilesStore.MAX_ENTRIES) model.removeAt(model.size - 1)
                    }
                    is Op.Remove -> { store.remove(uri(op.n)); model.removeAll { it.uri == uri(op.n) } }
                    Op.Clear -> { store.clear(); model.clear() }
                    Op.Reload -> { RecentFilesStore.resetForTesting(); store = RecentFilesStore.get(context) }
                }
                val now = store.recents.value
                assertEquals("after op $i ($op)", model, now)
                assertTrue(now.size <= RecentFilesStore.MAX_ENTRIES)
                assertEquals(now.size, now.map { it.uri }.toSet().size)
            }
        }
    }

    @Test
    fun anyRecentIsSharedReadOnlyAndNeverAsAView() {
        Prop.forAll("share intent read-only SEND", cases = 300, gen = { r -> RecentFile(uri(r.nextInt(1000)), r.nastyString(30), null, 1, "merge") }) { f ->
            val chooser = RecentFilesStore.get(context).shareIntent(f)
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            @Suppress("DEPRECATION")
            val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            assertEquals(Intent.ACTION_SEND, send.action)
            val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            assertEquals(0, send.flags and write)
            assertEquals(0, chooser.flags and write)
            assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        }
    }

    /** Stored JSON shaped like ours but with random duplicates, wrong types and oversized fields. */
    private fun storedJson(r: SplittableRandom): String {
        if (r.chance(0.1)) return r.nastyString(50)
        val arr = JSONArray()
        repeat(r.nextInt(60)) {
            if (r.chance(0.1)) { arr.put(r.nextInt()); return@repeat }
            val o = JSONObject()
            if (!r.chance(0.1)) o.put("uri", if (r.chance(0.05)) "content://x/" + "a".repeat(5000) else if (r.chance(0.1)) 7 else "content://s/${r.nextInt(25)}")
            if (!r.chance(0.1)) o.put("name", if (r.chance(0.1)) JSONObject.NULL else r.nastyString(40))
            if (!r.chance(0.1)) o.put("at", if (r.chance(0.1)) "x" else r.nextLong())
            if (r.nextBoolean()) o.put("size", if (r.chance(0.2)) -r.nextInt(100) else r.nextInt(1000))
            if (r.nextBoolean()) o.put("tool", "t".repeat(r.nextInt(40)))
            arr.put(o)
        }
        return arr.toString()
    }

    @Test
    fun storedDataNeverDecodesToTooManyDuplicateOrUnsafeEntries() {
        Prop.forAll("decode(stored) bounded", cases = 800, gen = ::storedJson) { json ->
            reset()
            context.getSharedPreferences("recent_files", Context.MODE_PRIVATE).edit().putString("entries", json).commit()
            val list = RecentFilesStore.get(context).recents.value
            assertTrue(list.size <= RecentFilesStore.MAX_ENTRIES)
            assertEquals(list.size, list.map { it.uri }.toSet().size)
            for (f in list) {
                assertEquals(sanitizeDisplayName(f.name, UriIo.FALLBACK_NAME), f.name)
                assertTrue(f.tool.length <= 32 && (f.sizeBytes ?: 0) >= 0)
            }
            // Writing it back and reading again changes nothing (round trip of whatever was kept).
            RecentFilesStore.get(context).let { s -> list.reversed().forEach { s.add(it) } }
            RecentFilesStore.resetForTesting()
            assertEquals(list, RecentFilesStore.get(context).recents.value)
        }
    }
}
