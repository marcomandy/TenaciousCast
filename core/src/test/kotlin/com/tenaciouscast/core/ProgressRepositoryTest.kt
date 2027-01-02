package com.tenaciouscast.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProgressRepositoryTest {
    private val source = FakeNetworkSource().apply { put("s/a.mkv", ByteArray(10)) }
    private val store = FakeProgressStore()
    private val drives = FakeDrives(source)
    private val log = ListLog()
    private val video = VideoRef("d", "s/a.mkv")
    private val file = "s/.a.mkv.progress.json"
    private var time = 1_000_000L

    private fun test(block: suspend TestScope.(ProgressRepository) -> Unit) = runTest {
        block(ProgressRepository(backgroundScope, store, drives, "Phone", { time }, log))
    }

    private fun remote(positionMs: Long, updatedAtMs: Long, watched: Boolean = false) = source.put(
        file, ProgressFile.encode("a.mkv", Progress(positionMs, 600_000, watched, updatedAtMs, 10), "Other phone"),
    )

    private fun onDrive() = source.text(file)?.let { ProgressFile.decode(it.encodeToByteArray(), log) }

    @Test
    fun `the file has the format of the design`() {
        val bytes = ProgressFile.encode("Episode 03.mkv", Progress(1_325_000, 2_712_000, false, 1_797_455_645_000, 1_468_006_400), "Phone")
        val text = bytes.decodeToString()
        for (part in listOf(
            "\"version\": 1", "\"file\": \"Episode 03.mkv\"", "\"sizeBytes\": 1468006400", "\"positionMs\": 1325000",
            "\"durationMs\": 2712000", "\"watched\": false", "\"updatedAt\": \"2026-12-16T21:14:05Z\"", "\"device\": \"Phone\"",
        )) assertTrue("$part in $text", part in text)
        assertEquals(Progress(1_325_000, 2_712_000, false, 1_797_455_645_000, 1_468_006_400), ProgressFile.decode(bytes, log))
    }

    @Test
    fun `a file that is not readable gives no value`() {
        for (text in listOf("", "{", "[]", "{\"version\":1}", "{\"file\":\"a\",\"updatedAt\":\"yesterday\"}")) {
            assertNull(text, ProgressFile.decode(text.encodeToByteArray(), log))
        }
        // A later version can have more values.
        assertEquals(5, ProgressFile.decode("""{"file":"a","updatedAt":"2026-12-16T21:14:05Z","positionMs":5,"x":1}""".encodeToByteArray(), log)!!.positionMs)
    }

    @Test
    fun `the status and the start position come from the saved values`() {
        fun progress(position: Long, watched: Boolean = false) = Progress(position, 600_000, watched, 0, 0)
        assertEquals(WatchStatus.NOT_STARTED to 0L, progress(29_999).run { status to resumeMs })
        assertEquals(WatchStatus.IN_PROGRESS to 25_000L, progress(30_000).run { status to resumeMs })
        assertEquals(WatchStatus.WATCHED to 0L, progress(590_000, true).run { status to resumeMs })
        assertFalse(Progress.isComplete(570_000, 600_000))
        assertTrue(Progress.isComplete(570_001, 600_000))
        assertFalse(Progress.isComplete(570_001, null))
    }

    @Test
    fun `a position goes to the phone and to the drive`() = test { p ->
        p.record(video, 100_000, 600_000, false, 10)
        p.flush()
        assertEquals(Progress(100_000, 600_000, false, time, 10), onDrive())
        assertFalse(store.find("d", video.path)!!.isPending)
        assertEquals(95_000, p.resumeMs(video))
        p.record(video, 580_000, 600_000, false, 10)
        assertEquals(0, p.resumeMs(video))
        p.record(video, 600_000, 600_000, true, 10)
        p.flush()
        assertEquals(true to 0L, onDrive()!!.run { watched to positionMs })
    }

    @Test
    fun `the newest position wins in the two directions`() = test { p ->
        remote(200_000, time + 50)
        assertEquals(195_000, p.resumeMs(video))
        remote(50_000, time - 50)
        assertEquals(195_000, p.resumeMs(video))
        // The clock of the other phone is fast. The new action of this user must win.
        p.record(video, 300_000, 600_000, false, 10)
        p.flush()
        assertEquals(300_000, onDrive()!!.positionMs)
    }

    @Test
    fun `a pending value does not replace a newer file`() = test { p ->
        source.onReadSmall = { throw SourceException.Unreachable("off") }
        p.record(video, 100_000, 600_000, false, 10)
        p.flush()
        assertTrue(store.find("d", video.path)!!.isPending)
        source.onReadSmall = {}
        remote(400_000, time + 50)
        advanceTimeBy(61_000)
        assertEquals(400_000, onDrive()!!.positionMs)
        assertEquals(400_000, store.find("d", video.path)!!.progress.positionMs)
        assertFalse(store.find("d", video.path)!!.isPending)
    }

    @Test
    fun `the value goes out when the drive comes back`() = test { p ->
        source.onWrite = { throw SourceException.Unreachable("off") }
        p.record(video, 100_000, 600_000, false, 10)
        p.flush()
        assertNull(onDrive())
        source.onWrite = {}
        advanceTimeBy(61_000)
        assertEquals(100_000, onDrive()!!.positionMs)
    }

    @Test
    fun `a read-only drive keeps the position only on the phone`() = test { p ->
        var writes = 0
        source.onWrite = { writes++; throw SourceException.ReadOnly("no") }
        repeat(3) {
            p.record(video, 100_000L + it, 600_000, false, 10)
            p.flush()
        }
        assertEquals(1, writes)
        assertEquals(95_002, p.resumeMs(video))
    }

    @Test
    fun `the app writes nothing before the user permits it`() = test { p ->
        drives.canWrite = false
        p.record(video, 100_000, 600_000, false, 10)
        p.flush()
        assertNull(onDrive())
        assertEquals(95_000, p.resumeMs(video))
        drives.canWrite = true
        p.tryAgain("d")
        p.flush()
        assertEquals(100_000, onDrive()!!.positionMs)
    }

    @Test
    fun `a damaged file does not stop playback, and the next write replaces it`() = test { p ->
        source.put(file, "{ damaged".encodeToByteArray())
        assertEquals(0, p.resumeMs(video))
        p.record(video, 100_000, 600_000, false, 10)
        p.flush()
        assertEquals(100_000, onDrive()!!.positionMs)
    }

    @Test
    fun `a drive with no reply delays the start for 5 s at most`() = test { p ->
        store.save(listOf(StoredProgress("d", video.path, Progress(90_000, null, false, 5, 10), false)))
        source.onReadSmall = { awaitCancellation() }
        assertEquals(85_000, p.resumeMs(video))
        assertEquals(5_000, testScheduler.currentTime)
    }

    @Test
    fun `a change during a write goes out after it`() = test { p ->
        source.onWrite = { delay(1_000) }
        p.record(video, 100_000, 600_000, false, 10)
        advanceTimeBy(500)
        p.record(video, 130_000, 600_000, false, 10)
        p.flush()
        assertEquals(130_000, onDrive()!!.positionMs)
        assertTrue(store.pending().isEmpty())
    }

    @Test
    fun `mark writes one file for each video, and undo gives the values back`() = test { p ->
        val videos = List(40) { VideoSize("s/$it.mkv", 10) }
        var active = 0
        var maximum = 0
        source.onWrite = { maximum = maxOf(maximum, ++active); delay(10); active-- }
        p.record(VideoRef("d", "s/3.mkv"), 200_000, 600_000, false, 10)
        p.flush()
        val before = mapOf("s/3.mkv" to store.find("d", "s/3.mkv")!!.progress)
        p.mark("d", videos, true)
        runCurrent()
        assertTrue(store.items.value.values.all { it.progress.watched && it.progress.positionMs == 0L })
        p.flush()
        assertEquals(4, maximum)
        assertEquals(40, source.list("s").count { it.name.endsWith(".progress.json") })
        p.restore("d", videos, before)
        p.flush()
        assertEquals(200_000L to false, ProgressFile.decode(source.text("s/.3.mkv.progress.json")!!.encodeToByteArray(), log)!!.run { positionMs to watched })
        assertTrue(store.items.value.values.none { it.progress.watched })
    }
}
