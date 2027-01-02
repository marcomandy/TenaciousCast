package com.tenaciouscast.media

import com.tenaciouscast.core.ListLog
import com.tenaciouscast.core.MediaAction
import com.tenaciouscast.core.MediaPlan
import com.tenaciouscast.core.RemoteEntry
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.VideoRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MediaCacheTest {
    @get:Rule
    val folder = TemporaryFolder()
    private var free = 1_000L
    private var time = 1_000_000L
    private val cache by lazy { MediaCache(folder.root, ListLog(), limitBytes = 100, reserveBytes = 20, freeBytes = { free }, clock = { time }) }

    private fun put(key: String, bytes: Int) {
        time += 10_000
        cache.part(key).writeBytes(ByteArray(bytes))
        cache.commit(key)
    }

    private fun names() = folder.root.list()!!.sorted()

    @Test
    fun `the oldest files go first and the used files stay`() {
        put("a", 40)
        put("b", 30)
        put("c", 20)
        time += 10_000
        // A read makes the file new.
        cache.find("a")
        cache.makeSpace(30, used = setOf("b"))
        assertEquals(listOf("a.mp4", "b.mp4"), names())
        cache.makeSpace(70, used = setOf("b"))
        assertEquals(listOf("b.mp4"), names())
        assertThrows(SourceException.NoSpace::class.java) { cache.makeSpace(80, used = setOf("b")) }
        assertEquals(listOf("b.mp4"), names())
    }

    @Test
    fun `the phone keeps its free space`() {
        put("a", 10)
        free = 45
        cache.makeSpace(20, emptySet())
        assertEquals(listOf("a.mp4"), names())
        assertThrows(SourceException.NoSpace::class.java) { cache.makeSpace(30, emptySet()) }
    }

    @Test
    fun `the first conversion finds the free space without the folder`() {
        MediaCache(folder.root.resolve("new"), ListLog(), reserveBytes = 0).makeSpace(1, emptySet())
    }

    @Test
    fun `an incomplete file is never visible`() {
        cache.part("a").writeBytes(ByteArray(5))
        assertNull(cache.find("a"))
        cache.removeParts()
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun `a changed source or a different plan has a different key`() {
        val video = VideoRef("d", "a.mkv")
        val entry = RemoteEntry("a.mkv", "a.mkv", false, 5, 5)
        val plan = MediaPlan(MediaAction.AUDIO, 1)
        val key = cache.key(video, entry, plan)
        assertEquals(key, cache.key(video.copy(label = "x"), entry, plan))
        assertNotEquals(key, cache.key(video, entry.copy(modifiedAtMs = 6), plan))
        assertNotEquals(key, cache.key(video, entry, plan.copy(audioIndex = 2)))
    }
}
