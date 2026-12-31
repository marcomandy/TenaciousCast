package com.tenaciouscast.smb

import com.tenaciouscast.core.AppFiles
import com.tenaciouscast.core.NetworkSourceContract
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.io.File

/** Uses the share with a password. */
class SmbContractTest : NetworkSourceContract() {
    private val folder = File(Lab.folder, "private")
    override val source by lazy { SmbNetworkSource(Lab.private(), Lab.log) }

    @Before
    fun start() {
        Lab.require()
        check(folder.isDirectory) { "The folder of the private share does not exist" }
        folder.listFiles()!!.forEach { it.deleteRecursively() }
    }

    @After
    fun stop() = runBlocking { source.close() }

    override fun putFile(path: String, bytes: ByteArray) {
        File(folder, path).apply { parentFile.mkdirs() }.writeBytes(bytes)
    }

    override fun putFolder(path: String) {
        File(folder, path).mkdirs()
    }

    override fun fileNames(folder: String) = File(this.folder, folder).list()!!.toSet()

    @Test
    fun continuesAfterAnInterruptedWrite() = runBlocking {
        val path = AppFiles.progress("a.mkv")
        putFile("$path.tmp", "copy from an interrupted write".toByteArray())
        source.writeSmallFile(path, "new".toByteArray())
        assertEquals("new", File(folder, path).readText())
        assertEquals(setOf(path), fileNames(""))
    }
}
