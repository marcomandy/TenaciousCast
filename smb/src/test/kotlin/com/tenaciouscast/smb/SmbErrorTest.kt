package com.tenaciouscast.smb

import com.tenaciouscast.core.AppFiles
import com.tenaciouscast.core.SourceException
import com.tenaciouscast.core.SourceHealth
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress

class SmbErrorTest {
    @Before
    fun start() = Lab.require()

    private fun health(config: SmbConfig) = runBlocking {
        val source = SmbNetworkSource(config, Lab.log)
        source.check().also { source.close() }
    }

    private inline fun <reified E : SourceException> assertFailed(config: SmbConfig) {
        val error = (health(config) as SourceHealth.Failed).error
        assertEquals(E::class, error::class)
        assertFalse("test-password" in error.stackTraceToString())
    }

    @Test
    fun checksEachTypeOfAccess() {
        assertEquals(SourceHealth.Healthy, health(Lab.config()))
        assertEquals(SourceHealth.Healthy, health(Lab.private()))
        assertFailed<SourceException.AccessDenied>(Lab.private(password = "wrong"))
        assertFailed<SourceException.AccessDenied>(Lab.config("private"))
        assertFailed<SourceException.NotFound>(Lab.config("missing"))
        assertFailed<SourceException.NotFound>(Lab.config("a/b"))
        assertFailed<SourceException.Unreachable>(Lab.config(port = 1))
        assertFailed<SourceException.Unreachable>(Lab.config(address = "drive.invalid"))
        assertFailed<SourceException.AccessDenied>(Lab.config(address = "8.8.8.8"))
    }

    @Test
    fun aReadOnlyShareGivesReadOnly() = runBlocking {
        val source = SmbNetworkSource(Lab.config(), Lab.log)
        try {
            source.writeSmallFile(AppFiles.LIBRARY, ByteArray(1))
            throw AssertionError("Expected an error")
        } catch (e: SourceException.ReadOnly) {
            assertFalse(e.isTemporary)
        } finally {
            source.close()
        }
    }

    @Test
    fun acceptsOnlyPrivateAddresses() {
        for (address in listOf("192.168.1.2", "10.0.0.1", "172.16.5.5", "169.254.1.1", "127.0.0.1", "fd00::1", "fe80::1")) {
            assertTrue(address, PrivateAddress.isPrivate(InetAddress.getByName(address)))
        }
        for (address in listOf("8.8.8.8", "172.32.0.1", "192.169.1.1", "2001:db8::1")) {
            assertFalse(address, PrivateAddress.isPrivate(InetAddress.getByName(address)))
        }
    }
}
