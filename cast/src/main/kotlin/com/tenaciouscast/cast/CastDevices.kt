package com.tenaciouscast.cast

import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

enum class DeviceStatus { READY, SEARCHING, UNREACHABLE }

data class PickerDevice(
    val target: CastTarget,
    val model: String,
    val host: String?,
    val status: DeviceStatus,
    val lastUsedMs: Long,
    /** The TV can play AC-3 and E-AC-3. */
    val isDolbyOn: Boolean = false,
)

/** The registry of Chromecasts with video, and the search for new ones. */
interface CastDevices {
    /** The last used device is the first one. Null means that the registry is not ready. */
    val devices: StateFlow<List<PickerDevice>?>
    val isSearching: StateFlow<Boolean>

    /** Replaces a search that is active. Never use [scanNetwork] during playback. */
    fun search(scanNetwork: Boolean)
    fun stopSearch()

    /** Returns null if no Chromecast with video replies at this address. */
    suspend fun add(host: String): PickerDevice?
    suspend fun markUsed(castId: String)
    suspend fun setDolby(castId: String, isOn: Boolean)
}

internal fun statusOf(isReady: Boolean, isReachable: Boolean?) = when {
    isReady -> DeviceStatus.READY
    // Null means that there is no result yet.
    isReachable != false -> DeviceStatus.SEARCHING
    else -> DeviceStatus.UNREACHABLE
}

internal class DeviceFinder(
    private val scope: CoroutineScope,
    private val store: DeviceStore,
    private val network: NetworkChannels,
    /** The devices that the Cast SDK sees now. The key is the Cast ID. */
    private val sdkDevices: StateFlow<Map<String, CastIdentity>>,
    private val log: Log,
    private val clock: () -> Long = System::currentTimeMillis,
) : CastDevices {
    private val reachable = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    private val writes = Mutex()
    private var work: Job? = null
    override val isSearching = MutableStateFlow(false)

    /** The test lab disables channels to simulate a bad router. */
    @Volatile
    var disabled: Set<DiscoveryChannel> = emptySet()

    override val devices: StateFlow<List<PickerDevice>?> =
        combine(store.all(), sdkDevices, reachable) { known, ready, replies ->
            known.map {
                PickerDevice(
                    CastTarget(it.castId, it.name), it.model, it.host,
                    statusOf(it.castId in ready, replies[it.castId]), it.lastUsedMs, it.isDolbyOn,
                )
            }.sortedWith(compareByDescending<PickerDevice> { it.lastUsedMs }.thenBy { it.target.name.lowercase() })
        }.stateIn(scope, SharingStarted.Eagerly, null)

    init {
        scope.launch { sdkDevices.collect { all -> all.values.forEach { record(it, DiscoveryChannel.CAST_SDK) } } }
    }

    private fun isEnabled(channel: DiscoveryChannel) = channel !in disabled

    override fun search(scanNetwork: Boolean) {
        work?.cancel()
        isSearching.value = true
        work = scope.launch {
            coroutineScope {
                if (isEnabled(DiscoveryChannel.MDNS)) {
                    launch { network.browse().collect { record(it, DiscoveryChannel.MDNS) } }
                }
                launch {
                    repeat(ROUNDS) {
                        if (it > 0) delay(ROUND_MILLIS)
                        checkKnown()
                    }
                }
                if (scanNetwork && isEnabled(DiscoveryChannel.NETWORK_SCAN)) launch { scan() }
            }
            isSearching.value = false
        }
    }

    override fun stopSearch() {
        work?.cancel()
        isSearching.value = false
    }

    private suspend fun checkKnown() = coroutineScope {
        for (device in store.all().first()) launch {
            val host = device.host ?: return@launch
            val found = if (isEnabled(DiscoveryChannel.DIRECT_QUERY)) network.query(host) else null
            if (found != null) record(found, DiscoveryChannel.DIRECT_QUERY)
            // A different device can have the old address now.
            val replies = if (found != null) found.castId == device.castId else network.probe(host)
            // A different channel can find a new address during this check.
            if (store.find(device.castId)?.host == host) setReachable(device.castId, replies)
        }
    }

    private suspend fun scan() = coroutineScope {
        val hosts = network.neighbors()
        val begin = clock()
        val limit = Semaphore(PARALLEL)
        for (host in hosts) launch {
            limit.withPermit { if (network.probe(host)) identify(host)?.let { record(it, DiscoveryChannel.NETWORK_SCAN) } }
        }
        coroutineContext[Job]?.children?.forEach { it.join() }
        log.info("Cast network scan complete: ${hosts.size} addresses in ${clock() - begin} ms")
    }

    private suspend fun identify(host: String) =
        (if (isEnabled(DiscoveryChannel.DIRECT_QUERY)) network.query(host) else null) ?: network.identity(host)

    override suspend fun add(host: String): PickerDevice? {
        val found = identify(host)?.takeIf { it.hasVideo } ?: return null
        record(found, DiscoveryChannel.MANUAL)
        return devices.first { all -> all.orEmpty().any { it.target.castId == found.castId } }
            ?.first { it.target.castId == found.castId }
    }

    override suspend fun markUsed(castId: String) = store.used(castId, clock())

    override suspend fun setDolby(castId: String, isOn: Boolean) = writes.withLock { store.setDolby(castId, isOn) }

    suspend fun host(castId: String): String? = store.find(castId)?.host

    private suspend fun record(found: CastIdentity, channel: DiscoveryChannel) {
        // The picker does not show speakers and groups of speakers.
        if (!found.hasVideo) return
        val changed = writes.withLock {
            val old = store.find(found.castId)
            val new = KnownDevice(
                found.castId, found.name, found.model.ifEmpty { old?.model.orEmpty() }, found.host ?: old?.host,
                clock(), channel, old?.lastUsedMs ?: 0, old?.isDolbyOn ?: false,
            )
            store.save(new)
            old?.copy(lastSeenMs = 0, channel = channel) != new.copy(lastSeenMs = 0)
        }
        setReachable(found.castId, true)
        if (changed) log.info("Cast device found: ${found.name} (${found.model}) channel=$channel")
    }

    private fun setReachable(castId: String, value: Boolean) = reachable.update { it + (castId to value) }

    private companion object {
        const val ROUNDS = 6
        const val ROUND_MILLIS = 10_000L
        const val PARALLEL = 64
    }
}
