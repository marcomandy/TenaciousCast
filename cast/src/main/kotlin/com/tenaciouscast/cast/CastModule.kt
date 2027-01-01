package com.tenaciouscast.cast

import android.content.Context
import android.os.SystemClock
import com.tenaciouscast.core.CastGateway
import com.tenaciouscast.core.Log
import kotlinx.coroutines.CoroutineScope
import java.net.Inet4Address

/** The entry point of this module. [scope] must use the main thread and must live as long as the process. */
class CastModule(
    context: Context,
    scope: CoroutineScope,
    log: Log,
    localAddress: () -> Inet4Address?,
    neighbors: () -> List<String>,
) {
    private val sdk = CastSdk(context, scope, log)
    private val finder = DeviceFinder(
        scope, CastDatabase.open(context).devices(), AndroidNetworkChannels(context, log, localAddress, neighbors),
        sdk.devices, log,
    )
    private val auto = AutoCastGateway(
        scope, SdkCastGateway(scope, sdk, log), DirectCastGateway(scope, log, host = finder::host), sdk.devices,
        { sdk.scanStartMs?.let { SystemClock.elapsedRealtime() - it } }, { sdk.context() != null }, log,
    )
    val gateway: CastGateway get() = auto
    val devices: CastDevices get() = finder

    /** The Cast SDK searches while the app is visible and during playback. */
    fun setSdkScan(isOn: Boolean) = if (isOn) sdk.startScan() else sdk.stopScan()

    /** Only for the test lab. */
    fun simulate(choice: GatewayChoice, disabled: Set<DiscoveryChannel>) {
        auto.choice = choice
        finder.disabled = disabled
        sdk.isHidden = DiscoveryChannel.CAST_SDK in disabled
    }
}
