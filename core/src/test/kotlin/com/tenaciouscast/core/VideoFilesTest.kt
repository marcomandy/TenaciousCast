package com.tenaciouscast.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoFilesTest {
    /** Source code in TypeScript also has the extension "ts". */
    @Test
    fun `a small ts file is not a video`() {
        assertFalse(VideoFiles.isVideo("index.ts", 4_000))
        assertFalse(VideoFiles.isPlayable("index.ts", 4_000))
        assertTrue(VideoFiles.isPlayable("recording.ts", 50_000_000))
        assertTrue(VideoFiles.isPlayable("short.mp4", 4_000))
    }

    @Test
    fun `the library ignores small ts files`() {
        val files = listOf(LibraryFile("code/index.ts", 4_000, 1), LibraryFile("code/Film.mkv", 4_000, 1))
        val library = LibraryClassifier.classify(RootKind.MOVIES, "Root", files)
        assertEquals(listOf("code/Film.mkv"), library.items.flatMap { it.videos }.map { it.path })
    }
}
