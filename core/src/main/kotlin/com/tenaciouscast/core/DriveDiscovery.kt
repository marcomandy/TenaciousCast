package com.tenaciouscast.core

import kotlinx.coroutines.flow.Flow

/** [name] is only a label. Null [shares] means that the drive refused guest access. */
data class FoundDrive(val host: String, val port: Int, val name: String?, val shares: List<String>?)

/** Finds network drives. Thus the user does not have to know addresses and share names. */
interface DriveDiscovery {
    /** Gives each drive when it replies. The flow ends when the search ends. */
    fun search(): Flow<FoundDrive>

    /** An empty [user] means guest access. Throws only [SourceException]. */
    suspend fun shares(host: String, port: Int, user: String, password: String): List<String>
}
