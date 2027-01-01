package com.tenaciouscast.app.drives

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.tenaciouscast.core.neighbors
import java.net.Inet4Address

/** The addresses of the phone on Wi-Fi or Ethernet. Never contains a mobile network or a VPN. */
fun localAddresses(context: Context): List<Inet4Address> {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    // The home Wi-Fi is not always the active network, for example when it has no internet access.
    @Suppress("DEPRECATION")
    val networks = manager.allNetworks.filter { network ->
        val capabilities = manager.getNetworkCapabilities(network) ?: return@filter false
        !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    }
    return networks.flatMap { manager.getLinkProperties(it)?.linkAddresses.orEmpty() }
        .mapNotNull { it.address as? Inet4Address }
}

/** The other addresses in the local network. */
fun localHosts(context: Context): List<String> = localAddresses(context).flatMap(::neighbors).distinct()
