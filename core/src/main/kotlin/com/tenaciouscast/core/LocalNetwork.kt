package com.tenaciouscast.core

import java.net.Inet4Address

/** The other addresses of the /24 network of [address]. Gives nothing for a public address. */
fun neighbors(address: Inet4Address): List<String> {
    if (!address.isSiteLocalAddress) return emptyList()
    val own = address.hostAddress
    val prefix = own.substringBeforeLast('.')
    return (1..254).map { "$prefix.$it" }.filter { it != own }
}
