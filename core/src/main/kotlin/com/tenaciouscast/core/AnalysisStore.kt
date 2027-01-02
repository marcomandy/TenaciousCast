package com.tenaciouscast.core

/** The analysis results in the phone database, also for videos outside the library. */
interface AnalysisStore {
    /** Returns null if the file is new or changed. */
    suspend fun find(video: VideoRef, entry: RemoteEntry): MediaInfo?
    suspend fun save(video: VideoRef, entry: RemoteEntry, info: MediaInfo)

    /** The cheapest action that is permitted. It is higher than DIRECT if the player refused the file before. */
    suspend fun minimum(video: VideoRef, entry: RemoteEntry, profile: DeviceProfile): MediaAction
    suspend fun saveMinimum(video: VideoRef, entry: RemoteEntry, profile: DeviceProfile, action: MediaAction)
}

/** Uses the database first, then the library index. */
class LibraryAnalysisStore(private val database: AnalysisStore, private val library: () -> LibraryRepository) :
    AnalysisStore by database {
    override suspend fun find(video: VideoRef, entry: RemoteEntry) =
        database.find(video, entry) ?: library().info(video, entry)?.also { database.save(video, entry, it) }

    override suspend fun save(video: VideoRef, entry: RemoteEntry, info: MediaInfo) {
        database.save(video, entry, info)
        library().saveInfo(video, entry, info)
    }
}
