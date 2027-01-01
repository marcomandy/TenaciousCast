package com.tenaciouscast.cast

import android.content.Context
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.tenaciouscast.core.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.net.Inet4Address

/** The Cast SDK makes this class with its name from the manifest. */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        // The state machine decides when a session starts.
        .setResumeSavedSession(false)
        // The app has its own notification and media session.
        .setCastMediaOptions(
            CastMediaOptions.Builder().setNotificationOptions(null).setMediaSessionEnabled(false).build(),
        )
        .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/** The Cast SDK and its device search. Use it only from the main thread. */
internal class CastSdk(context: Context, private val scope: CoroutineScope, private val log: Log) {
    private val app = context.applicationContext
    private val loaded = CompletableDeferred<CastContext?>()
    private val router by lazy { MediaRouter.getInstance(app) }
    private var isScanning = false
    private var selector: MediaRouteSelector? = null

    /** The time of the scan start. It is null when the scan is off. */
    var scanStartMs: Long? = null
        private set

    val devices = MutableStateFlow<Map<String, CastIdentity>>(emptyMap())

    /** The test lab hides all devices to simulate a bad router. */
    var isHidden = false
        set(value) {
            field = value
            update()
        }

    private val callback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = update()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = update()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = update()
    }

    init {
        CastContext.getSharedInstance(app, ContextCompat.getMainExecutor(app))
            .addOnSuccessListener { loaded.complete(it) }
            .addOnFailureListener {
                log.error("The Cast SDK is not available", it)
                loaded.complete(null)
            }
    }

    /** Returns null if the phone has no Google Play services. */
    suspend fun context(): CastContext? = loaded.await()

    fun startScan() {
        if (isScanning) return
        isScanning = true
        scanStartMs = SystemClock.elapsedRealtime()
        scope.launch {
            val wanted = context()?.mergedSelector ?: return@launch
            selector = wanted
            if (!isScanning) return@launch
            router.addCallback(wanted, callback, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
            update()
        }
    }

    fun stopScan() {
        if (!isScanning) return
        isScanning = false
        scanStartMs = null
        router.removeCallback(callback)
    }

    fun route(castId: String): MediaRouter.RouteInfo? =
        if (isHidden) null else routes().firstOrNull { (_, device) -> normalizeId(device.deviceId) == castId }?.first

    /** An active session has a second route, with a random device ID. This route does not match the selector. */
    private fun routes() = selector?.let { wanted -> router.routes.filter { it.matchesSelector(wanted) } }.orEmpty()
        .mapNotNull { route -> CastDevice.getFromBundle(route.extras)?.let { route to it } }

    private fun update() {
        devices.value = if (isHidden) emptyMap() else routes().map { (_, device) ->
            CastIdentity(
                normalizeId(device.deviceId), device.friendlyName.orEmpty(), device.modelName.orEmpty(),
                device.hasCapability(CastDevice.CAPABILITY_VIDEO_OUT),
                // The network scan and the direct gateway use IPv4.
                (device.inetAddress as? Inet4Address)?.hostAddress,
            )
        }.associateBy { it.castId }
    }
}
