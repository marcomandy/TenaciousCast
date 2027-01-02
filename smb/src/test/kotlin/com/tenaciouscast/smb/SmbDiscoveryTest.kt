package com.tenaciouscast.smb

import com.tenaciouscast.core.FoundDrive
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.neighbors
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class SmbDiscoveryTest {
    private fun address(text: String) = InetAddress.getByName(text) as Inet4Address

    @Test
    fun scansOnlyTheHomeNetwork() {
        val hosts = neighbors(address("192.168.50.99"))
        assertEquals(253, hosts.size)
        assertEquals("192.168.50.1", hosts.first())
        assertEquals("192.168.50.254", hosts.last())
        assertFalse("192.168.50.99" in hosts)
        for (other in listOf("8.8.8.8", "100.64.0.1", "169.254.1.1", "127.0.0.1")) {
            assertEquals(emptyList<String>(), neighbors(address(other)))
        }
    }

    @Test
    fun findsTheSharesOfTheTestDrive() = runBlocking {
        Lab.require()
        // Samba does not run its name service. Thus there is no name.
        val found = SmbDiscovery(Lab.log, { listOf("127.0.0.1") }, 1445).search().toList()
        assertEquals(Lab.log.lines.toString(), 1, found.size)
        assertEquals(listOf("library", "private", "videos"), found.single().shares)
        assertEquals("127.0.0.1", found.single().host)
    }

    @Test
    fun listsSharesWithAPassword() = runBlocking {
        Lab.require()
        val discovery = SmbDiscovery(Lab.log, { emptyList() })
        assertEquals(listOf("library", "private", "videos"), discovery.shares("127.0.0.1", 1445, "tester", "test-password"))
        try {
            discovery.shares("127.0.0.1", 1445, "tester", "wrong")
            throw AssertionError("Expected an error")
        } catch (e: SourceException.AccessDenied) {
            assertFalse("wrong" in e.message.orEmpty())
        }
        assertEquals(emptyList<FoundDrive>(), discovery.search().toList())
    }

    @Test
    fun ignoresDevicesThatAreNotSmb1Drives() = runBlocking {
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                try {
                    while (true) server.accept().close()
                } catch (e: java.net.SocketException) {
                    println("The test server stopped: $e")
                }
            }
            val found = SmbDiscovery(Lab.log, { listOf("127.0.0.1") }, server.localPort).search().toList()
            assertEquals(emptyList<FoundDrive>(), found)
        }
    }

    @Test
    fun readsTheNameFromAReply() {
        fun entry(name: String, suffix: Int, group: Boolean) =
            name.padEnd(15).toByteArray() + byteArrayOf(suffix.toByte(), if (group) 0x84.toByte() else 4, 0)
        val head = ByteArray(56) + 3
        val reply = head + entry("HOME", 0, true) + entry("NAS-PC", 0, false) + entry("NAS", 0x20, false)
        assertEquals("NAS", NetbiosName.parse(reply))
        assertEquals("NAS-PC", NetbiosName.parse(reply.copyOf(reply.size - 5)))
        assertNull(NetbiosName.parse(head))
        assertNull(NetbiosName.parse(ByteArray(3)))
    }
}
