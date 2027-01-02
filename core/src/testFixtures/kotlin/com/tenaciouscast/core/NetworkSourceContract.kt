package com.tenaciouscast.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Each [NetworkSource] implementation must pass these tests. */
abstract class NetworkSourceContract {
    protected abstract val source: NetworkSource

    /** Makes content without the source. The folder is empty at the start of each test. */
    protected abstract fun putFile(path: String, bytes: ByteArray)
    protected abstract fun putFolder(path: String)
    protected abstract fun fileNames(folder: String): Set<String>

    protected inline fun <reified E : SourceException> assertFails(crossinline block: suspend () -> Unit): E {
        try {
            runBlocking { block() }
        } catch (e: SourceException) {
            if (e is E) return e
            throw AssertionError("Expected ${E::class.simpleName}, but got $e", e)
        }
        fail("Expected ${E::class.simpleName}, but there was no error")
        error("Not reachable")
    }

    private suspend fun content(path: String): ByteArray {
        val reader = source.open(path)
        try {
            return ByteArray(reader.size.toInt()).also { assertEquals(it.size, reader.readAt(0, it)) }
        } finally {
            reader.close()
        }
    }

    @Test
    fun listsFilesAndFolders() = runBlocking {
        putFile("a.mkv", pattern(0, 1000))
        putFolder("Season 1")
        putFile("Season 1/b.mkv", pattern(0, 20))
        val root = source.list("").associateBy { it.name }
        assertEquals(setOf("a.mkv", "Season 1"), root.keys)
        assertEquals(1000L, root.getValue("a.mkv").sizeBytes)
        assertFalse(root.getValue("a.mkv").isDirectory)
        assertTrue(root.getValue("Season 1").isDirectory)
        assertEquals(listOf("Season 1/b.mkv"), source.list("Season 1").map { it.path })
    }

    @Test
    fun listsAnEmptyFolder() = runBlocking {
        putFolder("empty")
        assertEquals(emptyList<RemoteEntry>(), source.list("empty"))
    }

    @Test
    fun lists500Files() = runBlocking {
        repeat(500) { putFile("many/Episode with a long name number $it.mkv", pattern(0, it)) }
        val entries = source.list("many")
        assertEquals(500, entries.size)
        entries.forEach { entry ->
            val number = entry.name.removeSuffix(".mkv").substringAfterLast(' ').toLong()
            assertEquals(number, entry.sizeBytes)
        }
    }

    @Test
    fun readsNamesWithSpecialCharacters() = runBlocking {
        val names = listOf("a #1.mkv", "100% à è ì €.mkv", "%41.mkv", "a+b & c=d;e@f.mkv", "[x] (1999) {y}, 'z'!.mkv", "日本.mkv")
        names.forEachIndexed { index, name -> putFile("Città #2 50%/$name", pattern(0, 100 + index)) }
        assertEquals(names.toSet(), source.list("Città #2 50%").map { it.name }.toSet())
        names.forEachIndexed { index, name ->
            val path = "Città #2 50%/$name"
            assertEquals(100L + index, source.stat(path).sizeBytes)
            assertArrayEquals(name, pattern(0, 100 + index), content(path))
        }
    }

    @Test
    fun givesTheStatusOfAFileAndAFolder() = runBlocking {
        putFile("folder/file.mkv", pattern(0, 77))
        val file = source.stat("folder/file.mkv")
        assertEquals("file.mkv", file.name)
        assertEquals("folder/file.mkv", file.path)
        assertEquals(77L, file.sizeBytes)
        assertFalse(file.isDirectory)
        assertTrue(source.stat("folder").isDirectory)
        assertTrue(source.stat("").isDirectory)
    }

    @Test
    fun missingFilesGiveNotFound() {
        assertFails<SourceException.NotFound> { source.stat("missing.mkv") }
        assertFails<SourceException.NotFound> { source.open("missing.mkv") }
        assertFails<SourceException.NotFound> { source.open("missing/missing.mkv") }
        assertFails<SourceException.NotFound> { source.list("missing") }
    }

    @Test
    fun openNeverMakesAFile() {
        putFolder("folder")
        repeat(2) { assertFails<SourceException.NotFound> { source.open("folder/missing.mkv") } }
        assertEquals(emptySet<String>(), fileNames("folder"))
    }

    @Test
    fun readsEachPartOfAFile() = runBlocking {
        val size = 300_000
        putFile("a.bin", pattern(0, size))
        val reader = source.open("a.bin")
        assertEquals(size.toLong(), reader.size)
        for ((offset, count) in listOf(0 to 1, 65_535 to 3, 1000 to 200_000, size - 1 to 1)) {
            val buffer = ByteArray(count)
            assertEquals(count, reader.readAt(offset.toLong(), buffer))
            assertArrayEquals(pattern(offset.toLong(), count), buffer)
        }
        assertEquals(10, reader.readAt(size - 10L, ByteArray(100)))
        assertEquals(0, reader.readAt(size.toLong(), ByteArray(100)))
        reader.close()
    }

    @Test
    fun twoReadersReadInParallel() = runBlocking {
        putFile("a.bin", pattern(0, 200_000))
        val results = List(2) { async { content("a.bin") } }.awaitAll()
        results.forEach { assertArrayEquals(pattern(0, 200_000), it) }
    }

    @Test
    fun writesAndReplacesASmallFile() = runBlocking {
        putFolder("folder")
        val path = "folder/${AppFiles.progress("Episode 1.mkv")}"
        source.writeSmallFile(path, "first and longer".toByteArray())
        assertEquals("first and longer", String(content(path)))
        source.writeSmallFile(path, "second".toByteArray())
        assertEquals("second", String(content(path)))
        assertEquals(setOf(".Episode 1.mkv.progress.json"), fileNames("folder"))
    }

    @Test
    fun readsASmallFile() = runBlocking {
        val path = "folder/${AppFiles.progress("Città 1.mkv")}"
        putFolder("folder")
        assertFails<SourceException.NotFound> { source.readSmallFile(path) }
        assertFails<SourceException.NotFound> { source.readSmallFile("missing/${AppFiles.LIBRARY}") }
        source.writeSmallFile(path, pattern(0, 200_000))
        assertArrayEquals(pattern(0, 200_000), source.readSmallFile(path))
        assertFails<SourceException.Other> { source.readSmallFile("folder/video.mkv") }
        assertEquals(setOf(AppFiles.progress("Città 1.mkv")), fileNames("folder"))
    }

    @Test
    fun readsTheTemporaryFileAfterAnInterruptedWrite() = runBlocking {
        val path = AppFiles.progress("a.mkv")
        putFile("$path.tmp", "complete copy".toByteArray())
        assertEquals("complete copy", String(source.readSmallFile(path)))
        putFile(path, "main".toByteArray())
        assertEquals("main", String(source.readSmallFile(path)))
    }

    @Test
    fun writesManyFilesInParallel() = runBlocking {
        putFolder("folder")
        List(4) { worker ->
            async {
                repeat(10) { source.writeSmallFile("folder/${AppFiles.progress("$worker-$it.mkv")}", "$worker-$it".toByteArray()) }
            }
        }.awaitAll()
        assertEquals(40, fileNames("folder").size)
        assertEquals("3-9", String(source.readSmallFile("folder/${AppFiles.progress("3-9.mkv")}")))
    }

    @Test
    fun refusesToWriteOtherFiles() {
        putFile("video.mkv", pattern(0, 10))
        for (name in listOf("video.mkv", ".video.mkv", "video.mkv.progress.json", ".tenaciouscast-library.json.tmp", "")) {
            assertFails<SourceException.Other> { source.writeSmallFile(name, ByteArray(1)) }
        }
        assertEquals(setOf("video.mkv"), fileNames(""))
        assertArrayEquals(pattern(0, 10), runBlocking { content("video.mkv") })
    }

    @Test
    fun refusesPathsOutsideTheShare() {
        for (path in listOf("..", "../a", "a/../b", "/a", "a//b", "a\\b", "./a")) {
            assertFails<SourceException.Other> { source.stat(path) }
            assertFails<SourceException.Other> { source.list(path) }
            assertFails<SourceException.Other> { source.open(path) }
        }
    }

    @Test
    fun aGoodSourceIsHealthy() = runBlocking {
        assertEquals(SourceHealth.Healthy, source.check())
    }
}
