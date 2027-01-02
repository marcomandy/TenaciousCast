package com.tenaciouscast.cast

import com.tenaciouscast.core.CastEvent
import com.tenaciouscast.core.CastGateway
import com.tenaciouscast.core.CastTarget
import com.tenaciouscast.core.ConnectMode
import com.tenaciouscast.core.DisconnectReason
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.PreparedMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class GatewayChoice { AUTO, CAST_SDK, DIRECT }

/**
 * Selects the gateway for each connection. It uses the Cast SDK if the SDK sees the device.
 * If not, it waits until 15 s after the start of the SDK scan. Then it connects by IP address.
 * Only the direct gateway can join an open player. Thus the recovery always uses it.
 */
internal class AutoCastGateway(
    private val scope: CoroutineScope,
    private val sdk: CastGateway,
    private val direct: CastGateway,
    private val sdkDevices: StateFlow<Map<String, *>>,
    /** The time since the start of the SDK scan. Null means that the scan is off. */
    private val scanAgeMs: () -> Long?,
    private val isSdkAvailable: suspend () -> Boolean,
    private val log: Log,
    /** Searches for a new address of the device. The value is true after many failures. */
    private val findAgain: (scanNetwork: Boolean) -> Unit = {},
) : CastGateway {
    private val channel = Channel<CastEvent>(Channel.UNLIMITED)
    override val events: Flow<CastEvent> = channel.receiveAsFlow()
    private var active: CastGateway? = null
    private var selection: Job? = null
    private var failed: CastGateway? = null
    private var failures = 0

    /** The test lab can select one gateway. */
    var choice = GatewayChoice.AUTO

    init {
        // An inactive gateway gives no events.
        for (gateway in listOf(sdk, direct)) scope.launch {
            gateway.events.collect {
                observe(gateway, it)
                channel.trySend(it)
            }
        }
    }

    private fun observe(gateway: CastGateway, event: CastEvent) {
        if (event is CastEvent.Connected) {
            failed = null
            failures = 0
        } else if (event is CastEvent.Disconnected && event.reason == DisconnectReason.LOST) {
            failed = gateway
            failures++
        }
    }

    override fun connect(connectionId: Int, target: CastTarget, mode: ConnectMode) {
        disconnect(stopReceiver = false)
        selection = scope.launch {
            val next = if (mode == ConnectMode.NEW && useSdk(target)) sdk else direct
            log.info("Cast gateway: ${if (next === sdk) "Cast SDK" else "direct"}")
            active = next
            // The address can be different after a restart of the Chromecast.
            if (failures > 0) findAgain(failures % SCAN_AFTER == 0)
            next.connect(connectionId, target, mode)
        }
    }

    private suspend fun useSdk(target: CastTarget): Boolean = when (choice) {
        GatewayChoice.CAST_SDK -> true
        GatewayChoice.DIRECT -> false
        // After a failure, try the other gateway.
        GatewayChoice.AUTO -> failed !== sdk && isSdkAvailable() && (target.castId in sdkDevices.value || waitForSdk(target))
    }

    private suspend fun waitForSdk(target: CastTarget): Boolean {
        val rest = SDK_LIMIT_MS - (scanAgeMs() ?: 0)
        if (rest <= 0) return false
        return withTimeoutOrNull(rest) { sdkDevices.first { target.castId in it } } != null
    }

    override fun disconnect(stopReceiver: Boolean) {
        selection?.cancel()
        active?.disconnect(stopReceiver)
        active = null
    }

    override fun load(loadId: Int, media: PreparedMedia, startMs: Long, autoplay: Boolean) {
        active?.load(loadId, media, startMs, autoplay)
    }

    override fun play() {
        active?.play()
    }

    override fun pause() {
        active?.pause()
    }

    override fun seek(positionMs: Long) {
        active?.seek(positionMs)
    }

    companion object {
        const val SDK_LIMIT_MS = 15_000L
        const val SCAN_AFTER = 4
    }
}
