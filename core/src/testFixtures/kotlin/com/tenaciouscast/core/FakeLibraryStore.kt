package com.tenaciouscast.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

class FakeLibraryStore : LibraryStore {
    val items = MutableStateFlow(emptyMap<RootKey, StoredRoot>())

    override fun roots() = items.map { it.values.toList() }

    override suspend fun save(root: StoredRoot) {
        items.value += root.key to root
    }

    override suspend fun remove(key: RootKey) {
        items.value -= key
    }
}
