package com.tenaciouscast.cast

import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.FakeCastGateway
import com.tenaciouscast.core.ListLog
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceFinderTest {
    private class MemoryStore : DeviceStore {
        val rows = MutableStateFlow<Map<String, KnownDevice>>(emptyMap())
        override fun all(): Flow<List<KnownDevice>> = rows.map { it.values.toList() }
        override suspend fun find(castId: String) = rows.value[castId]
        override suspend fun save(device: KnownDevice) = rows.update { it + (device.castId to device) }
        override suspend fun used(castId: String, timeMs: Long) =
            rows.update { it + (castId to it.getValue(castId).copy(lastUsedMs = timeMs)) }
        override suspend fun setDolby(castId: String, isOn: Boolean) =
            rows.update { it + (castId to it.getValue(castId).copy(isDolbyOn = isOn)) }
    }

    /** [queries] reply to a direct mDNS query. [devices] reply only on port 8009. */
    private class FakeNetwork : NetworkChannels {
        val queries = mutableMapOf<String, CastIdentity>()
        val devices = mutableMapOf<String, CastIdentity>()
        var announced: CastIdentity? = null
        var probes = 0

        override fun browse(): Flow<CastIdentity> = flow {
            // An announcement comes after the first direct query.
            delay(200)
            announced?.let { emit(it) }
        }
        override suspend fun query(host: String) = queries[host]
        override suspend fun probe(host: String): Boolean {
            probes++
            delay(100)
            return host in queries || host in devices
        }

        override suspend fun identity(host: String) = devices[host]
        override fun neighbors() = (1..254).map { "192.0.2.$it" }
    }

    private val store = MemoryStore()
    private val network = FakeNetwork()
    private val sdk = MutableStateFlow<Map<String, CastIdentity>>(emptyMap())

    private fun device(id: String, host: String?, video: Boolean = true) = CastIdentity(id, "TV $id", "Chromecast", video, host)

    private fun test(block: suspend TestScope.(DeviceFinder) -> Unit) = runTest {
        block(DeviceFinder(backgroundScope, store, network, sdk, ListLog()) { testScheduler.currentTime })
    }

    private fun DeviceFinder.status() = devices.value.orEmpty().associate { it.target.castId to it.status }

    @Test
    fun `a new announcement keeps the Dolby setting`() = test { finder ->
        sdk.value = mapOf("a" to device("a", "192.0.2.5"))
        runCurrent()
        finder.setDolby("a", true)
        sdk.value = mapOf("a" to device("a", "192.0.2.6"))
        runCurrent()
        assertEquals("192.0.2.6" to true, finder.devices.value!!.single().let { it.host to it.isDolbyOn })
    }

    @Test
    fun `the status shows who sees the device`() {
        assertEquals(DeviceStatus.READY, statusOf(true, false))
        assertEquals(DeviceStatus.SEARCHING, statusOf(false, true))
        assertEquals(DeviceStatus.SEARCHING, statusOf(false, null))
        assertEquals(DeviceStatus.UNREACHABLE, statusOf(false, false))
    }

    @Test
    fun `the network scan finds new devices and hides speakers`() = test { finder ->
        network.queries["192.0.2.5"] = device("a", "192.0.2.5")
        network.devices["192.0.2.6"] = device("b", "192.0.2.6")
        network.queries["192.0.2.7"] = device("c", "192.0.2.7", video = false)
        finder.search(scanNetwork = true)
        advanceTimeBy(2_000)
        assertEquals(mapOf("a" to DeviceStatus.SEARCHING, "b" to DeviceStatus.SEARCHING), finder.status())
        advanceTimeBy(60_000)
        assertEquals(false, finder.isSearching.value)
    }

    @Test
    fun `no network scan during playback`() = test { finder ->
        finder.search(scanNetwork = false)
        advanceTimeBy(61_000)
        assertEquals(0, network.probes)
    }

    @Test
    fun `a known device changes its status`() = test { finder ->
        store.save(KnownDevice("a", "TV a", "", "192.0.2.5", 0, DiscoveryChannel.MANUAL))
        finder.search(scanNetwork = false)
        advanceTimeBy(1_000)
        assertEquals(DeviceStatus.UNREACHABLE, finder.status()["a"])
        network.devices["192.0.2.5"] = device("a", "192.0.2.5")
        advanceTimeBy(10_000)
        assertEquals(DeviceStatus.SEARCHING, finder.status()["a"])
        sdk.value = mapOf("a" to device("a", "192.0.2.5"))
        runCurrent()
        assertEquals(DeviceStatus.READY, finder.status()["a"])
    }

    @Test
    fun `a device with a new address stays the same device`() = test { finder ->
        store.save(KnownDevice("a", "Old name", "Chromecast", "192.0.2.5", 0, DiscoveryChannel.MANUAL, lastUsedMs = 9))
        // A different device has the old address now.
        network.queries["192.0.2.5"] = device("b", "192.0.2.5")
        network.announced = device("a", "192.0.2.8")
        finder.search(scanNetwork = false)
        advanceTimeBy(1_000)
        assertEquals("192.0.2.8", finder.host("a"))
        assertEquals("192.0.2.5", finder.host("b"))
        assertEquals(DeviceStatus.SEARCHING, finder.status()["a"])
        assertEquals(listOf("a", "b"), finder.devices.value!!.map { it.target.castId })
    }

    @Test
    fun `a manual address needs a reply from a device with video`() = test { finder ->
        runCurrent()
        assertNull(finder.add("192.0.2.9"))
        network.queries["192.0.2.9"] = device("s", "192.0.2.9", video = false)
        assertNull(finder.add("192.0.2.9"))
        network.queries["192.0.2.9"] = device("a", "192.0.2.9")
        assertEquals("TV a", finder.add("192.0.2.9")?.target?.name)
    }

    @Test
    fun `the gateway waits for the SDK, then connects by address`() = runTest {
        val sdkGateway = FakeCastGateway()
        val direct = FakeCastGateway()
        val target = CastTarget("a", "TV")
        var age = 0L
        val auto = AutoCastGateway(backgroundScope, sdkGateway, direct, sdk, { age }, { true }, ListLog())
        auto.connect(1, target)
        advanceTimeBy(14_000)
        assertEquals(emptyList<String>(), sdkGateway.calls + direct.calls)
        advanceTimeBy(1_500)
        assertEquals(listOf("connect a"), direct.calls)
        // The scan started long ago. Thus there is no second wait.
        age = 20_000
        auto.connect(2, target)
        runCurrent()
        assertEquals(listOf("connect a", "disconnect false", "connect a"), direct.calls)
        sdk.value = mapOf("a" to device("a", null))
        auto.connect(3, target)
        runCurrent()
        assertEquals(listOf("connect a"), sdkGateway.calls)
    }

    @Test
    fun `a stop during the wait cancels the connection`() = runTest {
        val direct = FakeCastGateway()
        val auto = AutoCastGateway(backgroundScope, FakeCastGateway(), direct, sdk, { 0 }, { true }, ListLog())
        auto.connect(1, CastTarget("a", "TV"))
        auto.disconnect(stopReceiver = true)
        advanceTimeBy(20_000)
        assertEquals(emptyList<String>(), direct.calls)
    }

    @Test
    fun `the mDNS reader uses only Cast records and survives bad packets`() {
        fun reply(vararg texts: String) = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 1, 0x84.toByte(), 0, 0, 1, 0, 0, 0, 0, 0, 1))
            write(Mdns.question, 12, Mdns.question.size - 12)
            write(byteArrayOf(2, 'T'.code.toByte(), 'V'.code.toByte(), 0xC0.toByte(), 12, 0, 16, 0, 1, 0, 0, 0, 120))
            val data = texts.flatMap { text -> text.toByteArray().let { listOf(it.size.toByte()) + it.toList() } }
            write(byteArrayOf(0, data.size.toByte()) + data.toByteArray())
        }.toByteArray()

        val packet = reply("id=AB-12", "md=Chromecast", "fn=Télé", "ca=201221")
        val found = CastIdentity("ab12", "Télé", "Chromecast", true, "192.0.2.5")
        assertEquals(listOf(found), Mdns.parse(packet, packet.size, "192.0.2.5"))
        for (size in packet.indices) Mdns.parse(packet, size, "x")
        val loop = byteArrayOf(0, 0, 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 0, 0xC0.toByte(), 12)
        assertEquals(emptyList<CastIdentity>(), Mdns.parse(loop, loop.size, "x"))
        assertEquals(emptyList<CastIdentity>(), Mdns.parse(Mdns.question, Mdns.question.size, "x"))
    }
}
