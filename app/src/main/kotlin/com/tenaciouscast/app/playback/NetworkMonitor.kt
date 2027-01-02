package com.tenaciouscast.app.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import java.net.Inet4Address

/** Reports the address of the phone on Wi-Fi or Ethernet, on the main thread. Null means no network. */
class NetworkMonitor(context: Context, private val onAddress: (String?) -> Unit) {
    private val addresses = linkedMapOf<Network, String>()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            val address = properties.linkAddresses.firstNotNullOfOrNull { it.address as? Inet4Address }?.hostAddress
            if (address == null) addresses -= network else addresses[network] = address
            onAddress(addresses.values.firstOrNull())
        }

        override fun onLost(network: Network) {
            addresses -= network
            onAddress(addresses.values.firstOrNull())
        }
    }

    init {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        context.getSystemService(ConnectivityManager::class.java)
            .registerNetworkCallback(request, callback, Handler(Looper.getMainLooper()))
    }
}
