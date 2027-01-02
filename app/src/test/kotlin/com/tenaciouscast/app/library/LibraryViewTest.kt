package com.tenaciouscast.app.library

import com.tenaciouscast.app.data.IndexBytes
import com.tenaciouscast.core.Correction
import com.tenaciouscast.core.FakeDrives
import com.tenaciouscast.core.FakeLibraryStore
import com.tenaciouscast.core.FakeNetworkSource
import com.tenaciouscast.core.FakeProgressStore
import com.tenaciouscast.core.FolderKind
import com.tenaciouscast.core.LibraryFile
import com.tenaciouscast.core.LibraryIndex
import com.tenaciouscast.core.LibraryRepository
import com.tenaciouscast.core.ListLog
import com.tenaciouscast.core.ProgressRepository
import com.tenaciouscast.core.RootKey
import com.tenaciouscast.core.RootKind
import com.tenaciouscast.core.Series
import com.tenaciouscast.core.VideoRef
import com.tenaciouscast.core.WatchStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewTest {
    private val log = ListLog()
    private val drive = FakeNetworkSource()
    private var now = 1_000_000L

    private suspend fun TestScope.view(): LibraryView {
        listOf("Show/Season 1/S01E01.mkv", "Show/Season 1/S01E02.mkv", "Show/Season 2/S02E01.mkv", "Cartoons/Other 2/1x01.mkv", "Cartoons/Other 10/1x01.mkv")
            .forEach { drive.put("Series/$it", ByteArray(10)) }
        drive.put("Movies/Film (1999).mkv", ByteArray(10))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val drives = FakeDrives(drive)
        val store = FakeProgressStore()
        val progress = ProgressRepository(backgroundScope, store, drives, "phone", { now++ }, log)
        val library =
            LibraryRepository(backgroundScope, FakeLibraryStore(), drives, progress, store, "phone", { now++ }, log, { false }, dispatcher)
        val view = LibraryView(backgroundScope, library, progress, dispatcher)
        library.addRoot(RootKey("d", "Series"), RootKind.SERIES)
        library.addRoot(RootKey("d", "Movies"), RootKind.MOVIES)
        testScheduler.advanceTimeBy(1_000)
        runCurrent()
        return view
    }

    private fun LibraryView.entry(title: String) = entries.value!!.first { it.item.title == title }
    private fun LibraryView.titles(kind: RootKind, status: WatchStatus?, category: String? = null) =
        LibraryView.filter(entries.value!!, kind, status, category).map { it.item.title }

    @Test
    fun `the filters use the type, the status and the category`() = runTest {
        val view = view()
        assertEquals(listOf("Other 2", "Other 10", "Show"), view.titles(RootKind.SERIES, null))
        assertEquals(listOf("Other 2", "Other 10"), view.titles(RootKind.SERIES, null, "Cartoons"))
        assertEquals(listOf("Film"), view.titles(RootKind.MOVIES, WatchStatus.NOT_STARTED))
        view.mark(view.entry("Other 2"), view.entry("Other 2").item.videos, true)
        val show = view.entry("Show")
        view.mark(show, show.item.videos.take(1), true)
        runCurrent()
        assertEquals(listOf("Other 2"), view.titles(RootKind.SERIES, WatchStatus.WATCHED))
        assertEquals(listOf("Show"), view.titles(RootKind.SERIES, WatchStatus.IN_PROGRESS))
        assertEquals(listOf("Other 10"), view.titles(RootKind.SERIES, WatchStatus.NOT_STARTED))
        assertEquals(listOf("Show"), LibraryView.continueWatching(view.entries.value!!).map { it.item.title })
        assertEquals("Show/Season 1/S01E02.mkv", view.entry("Show").next!!.path)
        assertEquals(VideoRef("d", "Series/Show/Season 1/S01E02.mkv"), view.entry("Show").run { video(next!!) })
    }

    @Test
    fun `undo gives the previous values back for 10 s`() = runTest {
        val view = view()
        val show = view.entry("Show")
        view.mark(show, show.item.videos.take(1), true)
        runCurrent()
        view.mark(view.entry("Show"), show.item.videos, true)
        runCurrent()
        assertEquals(WatchStatus.WATCHED, view.entry("Show").summary.status)
        assertEquals(3, view.lastMark.value!!.count)
        view.lastMark.value!!.undo()
        runCurrent()
        assertNull(view.lastMark.value)
        assertEquals(1, view.entry("Show").summary.watched)
        view.mark(view.entry("Show"), show.item.videos, false)
        advanceTimeBy(LibraryView.UNDO_MS - 1)
        assertNotNull(view.lastMark.value)
        advanceTimeBy(2)
        assertNull(view.lastMark.value)
        assertEquals(WatchStatus.NOT_STARTED, view.entry("Show").summary.status)
    }

    @Test
    fun `a correction changes the library`() = runTest {
        val view = view()
        view.correct(RootKey("d", "Series"), "Show/Season 2", FolderKind.SEASON, 5)
        testScheduler.advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf(1, 5), (view.entry("Show").item as Series).seasons.map { it.number })
    }

    @Test
    fun `the phone database keeps the compressed index`() {
        val files = List(2_000) { LibraryFile("Series/Show/Season 1/Episode $it.mkv", it.toLong(), 1_000L * it) }
        val index = LibraryIndex(files, mapOf("Show" to Correction(FolderKind.IGNORE, null, 5)), 7)
        val bytes = IndexBytes.pack(index, "Series", "phone")
        assertTrue(bytes.size < 100_000)
        assertEquals(index, IndexBytes.unpack(bytes, log))
        assertNull(IndexBytes.unpack(byteArrayOf(1, 2, 3), log))
    }
}
