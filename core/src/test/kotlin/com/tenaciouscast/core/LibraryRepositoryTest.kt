package com.tenaciouscast.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryRepositoryTest {
    private val source = FakeNetworkSource()
    private val drives = FakeDrives(source)
    private val log = ListLog()
    private val key = RootKey("d", "Media/Series")
    private val indexPath = "Media/Series/.tenaciouscast-library.json"
    private var time = 1_000_000L
    private var isPlaying = false

    private inner class Phone(scope: TestScope, name: String = "Phone", val store: FakeLibraryStore = FakeLibraryStore()) {
        val progressStore = FakeProgressStore()
        val progress = ProgressRepository(scope.backgroundScope, progressStore, drives, name, { time }, log)
        val library = LibraryRepository(
            scope.backgroundScope, store, drives, progress, progressStore, name, { time }, log, { isPlaying },
            StandardTestDispatcher(scope.testScheduler),
        )
        val root get() = library.roots.value!!.single()
        val items get() = root.library.items.map { "${it.title} ${it.videos.size}" }
    }

    private fun TestScope.settle() = advanceTimeBy(1_000)

    private fun put(vararg names: String) = names.forEach { source.put("Media/Series/$it", ByteArray(it.length)) }

    private fun progressFile(video: String, progress: Progress) = source.put(
        "Media/Series/" + RemotePath.join(RemotePath.parent(video), AppFiles.progress(RemotePath.name(video))),
        ProgressFile.encode(RemotePath.name(video), progress, "Other"),
    )

    private fun index() = LibraryIndex.decode(source.text(indexPath)!!.encodeToByteArray(), log)!!

    @Test
    fun `a new root gets a full scan, an index and the watch status`() = runTest {
        put("Show/S01/1x01.mkv", "Show/S01/1x02.mkv", "Show/S01/.hidden.mkv", "Show/S01/a.srt")
        source.put("Media/other.mkv", ByteArray(1))
        progressFile("Show/S01/1x01.mkv", Progress(0, 100_000, true, 5, 1))
        val phone = Phone(this)
        phone.library.addRoot(key, RootKind.SERIES)
        settle()
        assertEquals(listOf("Show 2"), phone.items)
        assertNull(phone.root.scan)
        assertTrue(phone.progressStore.find("d", "Media/Series/Show/S01/1x01.mkv")!!.progress.watched)
        assertEquals(setOf("Show/S01/1x01.mkv", "Show/S01/1x02.mkv"), index().files.map { it.path }.toSet())
        assertEquals(phone.root.stored.index.files.toSet(), index().files.toSet())
    }

    @Test
    fun `a refresh finds new, changed and deleted files and reads only changed progress files`() = runTest {
        put("A/A 01.mkv", "B/B 01.mkv")
        progressFile("A/A 01.mkv", Progress(60_000, 100_000, false, 5, 1))
        val phone = Phone(this)
        phone.library.addRoot(key, RootKind.SERIES)
        settle()
        var reads = 0
        source.onReadSmall = { if (it.endsWith("progress.json")) reads++ }
        put("A/A 02.mkv", "C/C 01.mkv")
        source.remove("Media/Series/B/B 01.mkv")
        settle()
        // The library changes only after a refresh.
        assertEquals(listOf("A 1", "B 1"), phone.items)
        phone.library.refresh(key)
        settle()
        assertEquals(listOf("A 2", "C 1"), phone.items)
        assertEquals(0, reads)
        progressFile("A/A 01.mkv", Progress(80_000, 100_000, false, 9, 1))
        put("C/C 02.mkv", "A/A 03.mkv")
        // Only one folder.
        phone.library.refresh(key, "A")
        settle()
        assertEquals(listOf("A 3", "C 1"), phone.items)
        assertEquals(1, reads)
        assertEquals(80_000, phone.progressStore.find("d", "Media/Series/A/A 01.mkv")!!.progress.positionMs)
    }

    @Test
    fun `a new phone shows the library from the index before the scan`() = runTest {
        put("A/A 01.mkv")
        Phone(this).library.addRoot(key, RootKind.SERIES)
        settle()
        val second = Phone(this, "Second")
        source.onList = { delay(10_000) }
        second.library.addRoot(key, RootKind.SERIES)
        settle()
        assertEquals(listOf("A 1"), second.items)
        assertTrue(second.root.scan!!.isActive)
    }

    @Test
    fun `a first scan that the process end stopped starts again with the app`() = runTest {
        put("A/A 01.mkv")
        val store = FakeLibraryStore()
        store.save(StoredRoot(key, RootKind.SERIES, LibraryIndex()))
        val phone = Phone(this, store = store)
        // The empty index is not the result of a scan. Thus it must not go to the drive.
        source.onList = { delay(500) }
        phone.library.writeIndexes("d")
        runCurrent()
        assertNull(source.text(indexPath))
        advanceTimeBy(5_000)
        assertEquals(listOf("A 1"), phone.items)
        // A complete index causes no scan.
        source.onList = { throw AssertionError("No automatic scan") }
        assertEquals(listOf("A 1"), Phone(this, "Phone", store).also { settle() }.items)
    }

    @Test
    fun `the first scan fills the library progressively`() = runTest {
        put("A/A 01.mkv", "B/B 01.mkv")
        source.onList = { if (it.endsWith("/B")) delay(10_000) }
        val phone = Phone(this)
        phone.library.addRoot(key, RootKind.SERIES)
        settle()
        assertEquals(listOf("A 1"), phone.items)
        advanceTimeBy(10_000)
        assertEquals(listOf("A 1", "B 1"), phone.items)
    }

    @Test
    fun `corrections go to all phones, and the newest one wins`() = runTest {
        put("X/One/01.mkv", "X/Two/01.mkv")
        val first = Phone(this)
        val second = Phone(this, "Second")
        listOf(first, second).forEach { it.library.addRoot(key, RootKind.SERIES); settle() }
        assertEquals(listOf("One 1", "Two 1"), first.items)
        first.library.correct(key, "X", FolderKind.SERIES)
        settle()
        assertEquals(listOf("X 2"), first.items)
        second.library.correct(key, "X/Two", FolderKind.IGNORE)
        settle()
        assertEquals(listOf("X 1"), second.items)
        time += 10
        second.library.correct(key, "X", FolderKind.AUTO)
        settle()
        first.library.refresh(key)
        settle()
        assertEquals(listOf("One 1"), first.items)
        assertEquals(2, index().corrections.size)
    }

    @Test
    fun `a damaged index does not stop the scan`() = runTest {
        put("A/A 01.mkv")
        for (text in listOf("{ damaged", """{"root":"a","updatedAt":"2026-12-24T15:10:00Z","files":{"../x":{"size":1,"mtime":"2026-12-24T15:10:00Z"}}}""")) {
            source.put(indexPath, text.encodeToByteArray())
            val phone = Phone(this)
            phone.library.addRoot(key, RootKind.SERIES)
            settle()
            assertEquals(listOf("A 1"), phone.items)
            assertEquals(1, index().files.size)
        }
    }

    @Test
    fun `a drive that is off keeps the library`() = runTest {
        put("A/A 01.mkv")
        val phone = Phone(this)
        phone.library.addRoot(key, RootKind.SERIES)
        settle()
        source.onList = { throw SourceException.Unreachable("off") }
        phone.library.refresh(key)
        settle()
        assertEquals(listOf("A 1"), phone.items)
        assertTrue(phone.root.scan!!.error is SourceException.Unreachable)
        source.onList = {}
        phone.library.refresh(key)
        settle()
        assertNull(phone.root.scan)
    }

    @Test
    fun `a folder that refuses access does not stop the scan`() = runTest {
        put("A/A 01.mkv", "B/B 01.mkv")
        source.onList = { if (it.endsWith("/B")) throw SourceException.AccessDenied("no") }
        val phone = Phone(this)
        phone.library.addRoot(key, RootKind.SERIES)
        settle()
        assertEquals(listOf("A 1"), phone.items)
    }

    @Test
    fun `the app does not write an index before the user permits it`() = runTest {
        drives.canWrite = false
        put("A/A 01.mkv")
        val phone = Phone(this)
        phone.library.addRoot(key, RootKind.SERIES)
        phone.library.correct(key, "A", FolderKind.CATEGORY)
        settle()
        assertNull(source.text(indexPath))
        drives.canWrite = true
        phone.library.writeIndexes("d")
        settle()
        assertEquals(1, index().files.size)
    }

    @Test
    fun `the scan uses 4 parallel reads, and 1 during playback`() = runTest {
        repeat(12) { put("S$it/S$it 01.mkv") }
        var active = 0
        var maximum = 0
        source.onList = { maximum = maxOf(maximum, ++active); delay(10); active-- }
        val phone = Phone(this)
        phone.library.addRoot(key, RootKind.SERIES)
        settle()
        assertEquals(4, maximum)
        maximum = 0
        isPlaying = true
        phone.library.refresh(key)
        advanceTimeBy(20_000)
        assertEquals(1, maximum)
    }

    @Test
    fun `the scan stops below 8 levels`() = runTest {
        put("1/2/3/4/5/6/7/8/Deep 01.mkv", "1/2/3/4/5/6/7/8/9/Deeper 01.mkv")
        val phone = Phone(this)
        phone.library.addRoot(key, RootKind.SERIES)
        settle()
        assertEquals(1, phone.root.stored.index.files.size)
    }

    @Test
    fun `the queue has full paths, and a folder has the correct order`() = runTest {
        put("A/S01/1x01.mkv", "A/S02/2x01.mkv")
        listOf("b 10.mkv", "b 2.mkv", "b 1.mkv", "b 3 sample.mkv", ".b 4.mkv").forEach { source.put("Free/$it", ByteArray(1)) }
        val phone = Phone(this)
        phone.library.addRoot(key, RootKind.SERIES)
        settle()
        assertEquals(
            listOf("Media/Series/A/S01/1x01.mkv", "Media/Series/A/S02/2x01.mkv"),
            phone.library.queue(VideoRef("d", "Media/Series/A/S01/1x01.mkv"))!!.map { it.path },
        )
        assertNull(phone.library.queue(VideoRef("other", "Media/Series/A/S01/1x01.mkv")))
        assertNull(phone.library.queue(VideoRef("d", "Free/b 2.mkv")))
        assertEquals(listOf("Free/b 2.mkv", "Free/b 10.mkv"), phone.library.folderQueue(VideoRef("d", "Free/b 2.mkv")).map { it.path })
        assertEquals(listOf("z 1x02", "a 2x01"), LibraryRepository.folderOrder(listOf("a 2x01", "z 1x02")))
    }

    @Test
    fun `a removed root does not change the drive`() = runTest {
        put("A/A 01.mkv")
        val phone = Phone(this)
        phone.library.addRoot(key, RootKind.SERIES)
        settle()
        phone.library.removeRoot(key)
        runCurrent()
        assertTrue(phone.library.roots.value!!.isEmpty())
        assertEquals(1, index().files.size)
    }

    private val info = MediaInfo("matroska", 60_000, VideoTrack(0, "h264", 1280, 720), listOf(AudioTrack(1, "ac3", 6, "ita")))

    @Test
    fun `an analysis goes to the drive and to a second phone`() = runTest {
        put("Show/S01/1x01.mkv", "Show/S01/1x02.mkv")
        val first = Phone(this)
        first.library.addRoot(key, RootKind.SERIES)
        settle()
        val video = VideoRef("d", "Media/Series/Show/S01/1x01.mkv")
        val entry = source.stat(video.path)
        assertNull(first.library.info(video, entry))
        first.library.saveInfo(video, entry, info)
        assertNull("The write waits for the end of playback", index().files.firstNotNullOfOrNull { it.info })
        first.library.writeChanges()
        settle()
        assertEquals(info, index().files.first { it.path.endsWith("1x01.mkv") }.info)
        val second = Phone(this, "Second")
        second.library.addRoot(key, RootKind.SERIES)
        settle()
        assertEquals(info, second.library.info(video, entry))
        // A refresh keeps the analysis, but not for a changed file.
        first.library.refresh(key)
        settle()
        assertEquals(info, first.library.info(video, entry))
        source.put(video.path, ByteArray(99))
        first.library.refresh(key)
        settle()
        assertNull(first.library.info(video, source.stat(video.path)))
    }

    @Test
    fun `an analysis outside the library changes nothing`() = runTest {
        val phone = Phone(this)
        settle()
        phone.library.saveInfo(VideoRef("d", "Other/a.mkv"), RemoteEntry("a.mkv", "Other/a.mkv", false, 1, 1), info)
        phone.library.writeChanges()
        settle()
        assertNull(source.text(indexPath))
    }
}
