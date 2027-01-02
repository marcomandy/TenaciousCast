package com.tenaciouscast.core

class FakeAnalysisStore : AnalysisStore {
    private val items = mutableMapOf<Pair<VideoRef, RemoteEntry>, MediaInfo>()
    val minimums = mutableMapOf<Triple<VideoRef, RemoteEntry, String>, MediaAction>()

    override suspend fun find(video: VideoRef, entry: RemoteEntry) = items[video to entry]

    override suspend fun save(video: VideoRef, entry: RemoteEntry, info: MediaInfo) {
        items[video to entry] = info
    }

    override suspend fun minimum(video: VideoRef, entry: RemoteEntry, profile: DeviceProfile) =
        minimums[Triple(video, entry, profile.name)] ?: MediaAction.DIRECT

    override suspend fun saveMinimum(video: VideoRef, entry: RemoteEntry, profile: DeviceProfile, action: MediaAction) {
        minimums[Triple(video, entry, profile.name)] = action
    }
}
