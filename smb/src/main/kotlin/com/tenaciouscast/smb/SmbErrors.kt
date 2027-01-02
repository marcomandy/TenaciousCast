package com.tenaciouscast.smb

import com.tenaciouscast.core.SourceException
import jcifs.CIFSException
import jcifs.smb.NtStatus
import jcifs.smb.SmbAuthException
import jcifs.smb.SmbException
import jcifs.util.transport.TransportException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Changes jcifs errors into the common errors. */
internal object SmbErrors {
    /** jcifs also uses this general status if the connection broke and the drive sent no status. */
    private const val UNSUCCESSFUL = 0xC0000001.toInt()
    private const val INVALID_HANDLE = 0xC0000008.toInt()
    private const val NETWORK_NAME_DELETED = 0xC00000C9.toInt()
    private const val FILE_CLOSED = 0xC0000128.toInt()
    private const val USER_SESSION_DELETED = 0xC0000203.toInt()
    private const val CONNECTION_DISCONNECTED = 0xC000020C.toInt()
    private const val CONNECTION_RESET = 0xC000020D.toInt()
    private const val BAD_TREE_ID = 0x00050002
    private const val BAD_USER_ID = 0x005B0002
    private const val WRITE_PROTECTED = 0xC00000A2.toInt()

    private val lostConnection = setOf(
        UNSUCCESSFUL, INVALID_HANDLE, NETWORK_NAME_DELETED, FILE_CLOSED, USER_SESSION_DELETED, CONNECTION_DISCONNECTED,
        CONNECTION_RESET, BAD_TREE_ID, BAD_USER_ID,
    )
    private val notFound = setOf(
        NtStatus.NT_STATUS_NO_SUCH_FILE, NtStatus.NT_STATUS_OBJECT_NAME_NOT_FOUND,
        NtStatus.NT_STATUS_OBJECT_PATH_NOT_FOUND, NtStatus.NT_STATUS_BAD_NETWORK_NAME,
    )

    fun convert(error: Exception, writes: Boolean = false): SourceException {
        if (error is SourceException) return error
        val causes = generateSequence<Throwable>(error) { it.cause }.take(10).toList()
        val status = causes.filterIsInstance<SmbException>().firstOrNull()?.ntStatus
        // The status and the class are sufficient. A jcifs message can contain a URL.
        val detail = causes.last().javaClass.simpleName + (status?.let { " 0x%08X".format(it) } ?: "")
        return when {
            causes.any { it is SmbAuthException && it.ntStatus != NtStatus.NT_STATUS_ACCESS_DENIED } ->
                SourceException.AccessDenied("The drive refused the user name or password: $detail", error)
            status == WRITE_PROTECTED || (writes && status == NtStatus.NT_STATUS_ACCESS_DENIED) ->
                SourceException.ReadOnly("The drive does not permit writes: $detail", error)
            status == NtStatus.NT_STATUS_ACCESS_DENIED ->
                SourceException.AccessDenied("The drive refused access: $detail", error)
            status in notFound -> SourceException.NotFound("The file, folder or share does not exist: $detail", error)
            status in lostConnection || causes.any(::isConnectionError) ->
                SourceException.Unreachable("The drive does not respond: $detail", error)
            // jcifs can throw unchecked exceptions when a connection breaks.
            error !is CIFSException -> SourceException.Unreachable("The connection to the drive failed: $detail", error)
            else -> SourceException.Other("The drive reported an error: $detail", error)
        }
    }

    private fun isConnectionError(error: Throwable) = error is TransportException || error is SocketException ||
        error is SocketTimeoutException || error is UnknownHostException
}
