package com.tenaciouscast.smb

import com.tenaciouscast.core.SourceException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException

/** An empty [user] means guest access. */
class SmbConfig(
    val id: String,
    val host: String,
    val share: String,
    val port: Int = DEFAULT_PORT,
    val user: String = "",
    val password: String = "",
) {
    /** Does not show the credentials. */
    override fun toString() = "SmbConfig($id)"

    companion object {
        const val DEFAULT_PORT = 445
    }
}

/** SMB1 has no encryption. Thus the app connects only to private addresses. */
internal object PrivateAddress {
    fun resolve(host: String): InetAddress {
        val all = try {
            InetAddress.getAllByName(host)
        } catch (e: UnknownHostException) {
            throw SourceException.Unreachable("The address of the drive is not known", e)
        }
        val permitted = all.filter(::isPrivate)
        return permitted.firstOrNull { it is Inet4Address } ?: permitted.firstOrNull()
            ?: throw SourceException.AccessDenied("The drive does not have a private network address")
    }

    fun isPrivate(address: InetAddress) =
        address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress ||
            // Unique local IPv6 addresses: fc00::/7.
            (address.address.size == 16 && address.address[0].toInt() and 0xfe == 0xfc)
}
