package com.tenaciouscast.app.drives

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.tenaciouscast.smb.neighbors
import java.net.Inet4Address

/** The other addresses in the Wi-Fi or Ethernet network. Never contains a mobile network or a VPN. */
fun localHosts(context: Context): List<String> {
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
        .flatMap(::neighbors)
        .distinct()
}
