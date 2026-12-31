package com.tenaciouscast.core

class FakeNetworkSourceTest : NetworkSourceContract() {
    override val source = FakeNetworkSource()
    override fun putFile(path: String, bytes: ByteArray) = source.put(path, bytes)
    override fun putFolder(path: String) = source.putFolder(path)
    override fun fileNames(folder: String) =
        kotlinx.coroutines.runBlocking { source.list(folder) }.map { it.name }.toSet()
}
