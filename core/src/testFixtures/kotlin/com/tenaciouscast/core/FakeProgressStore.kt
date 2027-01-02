package com.tenaciouscast.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class FakeProgressStore : ProgressStore {
    val items = MutableStateFlow(emptyMap<Pair<String, String>, StoredProgress>())

    override fun all() = items.map { it.values.toList() }

    override suspend fun find(driveId: String, path: String) = items.value[driveId to path]

    override suspend fun pending() = items.value.values.filter { it.isPending }

    override suspend fun save(items: List<StoredProgress>) {
        this.items.value += items.associateBy { it.driveId to it.path }
    }
}

class FakeDrives(private val source: NetworkSource) : DriveAccess {
    var canWrite = true

    override suspend fun source(driveId: String) = source
    override suspend fun canWrite(driveId: String) = canWrite
}
