package com.tenaciouscast.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random

/** Needs the SMB1 test share. Set SMB_TEST_URL and SMB_TEST_FILE to the same file. */
class SmbSourceTest {
    @Test
    fun readsTheSameBytesAsTheLocalFile() {
        val url = System.getenv("SMB_TEST_URL")
        val local = System.getenv("SMB_TEST_FILE")
        assumeTrue("SMB_TEST_URL is not set", url != null && local != null)
        val random = Random(2)
        RandomAccessFile(File(local!!), "r").use { file ->
            SmbSource(url!!, "", "", connections = 4).use { source ->
                runBlocking {
                    source.open()
                    assertEquals(file.length(), source.size)
                    val starts = List(20) { random.nextLong(source.size) } + 0L + (source.size - 1)
                    for (start in starts) {
                        val end = minOf(start + random.nextInt(3_000_000), source.size - 1)
                        val actual = ByteArrayOutputStream()
                        source.stream(start, end) { bytes, count -> actual.write(bytes, 0, count) }
                        val expected = ByteArray((end - start + 1).toInt())
                        file.seek(start)
                        file.readFully(expected)
                        assertArrayEquals("start=$start", expected, actual.toByteArray())
                    }
                }
            }
        }
    }
}
