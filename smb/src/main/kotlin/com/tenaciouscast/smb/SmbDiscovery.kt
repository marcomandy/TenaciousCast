package com.tenaciouscast.smb

import com.tenaciouscast.core.DriveDiscovery
import com.tenaciouscast.core.FoundDrive
import com.tenaciouscast.core.Log
import com.tenaciouscast.core.SourceException
import jcifs.SmbConstants
import jcifs.smb.SmbException
import jcifs.smb.SmbFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/** The other addresses of the /24 network of [address]. Gives nothing for a public address. */
fun neighbors(address: Inet4Address): List<String> {
    if (!address.isSiteLocalAddress) return emptyList()
    val own = address.hostAddress
    val prefix = own.substringBeforeLast('.')
    return (1..254).map { "$prefix.$it" }.filter { it != own }
}

/** Finds SMB1 drives with direct connections. It does not need multicast. */
class SmbDiscovery(
    private val log: Log,
    private val hosts: () -> List<String>,
    private val port: Int = SmbConfig.DEFAULT_PORT,
) : DriveDiscovery {
    override fun search(): Flow<FoundDrive> = channelFlow {
        val all = hosts()
        log.info("Drive search started: ${all.size} addresses")
        for (host in all) launch { if (accepts(host)) find(host)?.let { send(it) } }
    }.flowOn(Dispatchers.IO.limitedParallelism(PARALLEL))

    private fun accepts(host: String): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), CONNECT_MILLIS) }
        true
    } catch (e: IOException) {
        // Most addresses have no drive. A log entry for each one is not useful.
        false
    }

    private suspend fun find(host: String): FoundDrive? {
        val shares = try {
            shares(host, port, "", "")
        } catch (e: SourceException.AccessDenied) {
            log.error("A drive refused guest access", e)
            null
        } catch (e: SourceException) {
            log.error("A device replied, but it is not an SMB1 drive", e)
            return null
        }
        val name = try {
            NetbiosName.query(InetAddress.getByName(host))
        } catch (e: IOException) {
            log.error("A drive did not give its name", e)
            null
        }
        return FoundDrive(host, port, name, shares)
    }

    override suspend fun shares(host: String, port: Int, user: String, password: String): List<String> =
        withContext(Dispatchers.IO) {
            val connection = SmbConnection(SmbConfig("search", host, "", port, user, password), log)
            try {
                convertErrors {
                    connection.server().listFiles()
                        .filter { !it.name.removeSuffix("/").endsWith("$") && it.isFileShare() }
                        .map { it.name.removeSuffix("/") }
                        .sortedWith(String.CASE_INSENSITIVE_ORDER)
                }
            } finally {
                connection.close()
            }
        }

    /** jcifs connects to the share to get its type. A share that refuses this user must stay in the list. */
    private fun SmbFile.isFileShare() = try {
        type == SmbConstants.TYPE_SHARE
    } catch (e: SmbException) {
        log.error("The type of a share is not known", SmbErrors.convert(e))
        true
    }

    private companion object {
        const val PARALLEL = 64
        const val CONNECT_MILLIS = 1000
    }
}
