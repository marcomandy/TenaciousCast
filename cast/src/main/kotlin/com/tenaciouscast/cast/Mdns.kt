package com.tenaciouscast.cast

import java.io.ByteArrayOutputStream

/** The small part of mDNS that finds Cast devices: one question, and the TXT records of the reply. */
internal object Mdns {
    const val GROUP = "224.0.0.251"
    const val PORT = 5353
    private val service = listOf("_googlecast", "_tcp", "local")
    private const val TYPE_PTR = 12
    private const val TYPE_TXT = 16

    val question: ByteArray = ByteArrayOutputStream().apply {
        write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (label in service) {
            write(label.length)
            write(label.toByteArray())
        }
        write(byteArrayOf(0, 0, TYPE_PTR.toByte(), 0, 1))
    }.toByteArray()

    /** Returns the devices in a reply from [host]. A packet that is not valid gives an empty list. */
    fun parse(data: ByteArray, size: Int, host: String): List<CastIdentity> = try {
        Packet(data, size).texts().mapNotNull { identity(it, host) }
    } catch (e: IndexOutOfBoundsException) {
        emptyList()
    }

    private fun identity(values: Map<String, String>, host: String): CastIdentity? {
        val id = values["id"] ?: return null
        return CastIdentity(
            normalizeId(id), values["fn"] ?: host, values["md"].orEmpty(), hasVideo(values["ca"]?.toIntOrNull()), host,
        )
    }

    private class Packet(private val data: ByteArray, private val size: Int) {
        private var index = 0

        private fun byte(): Int {
            if (index >= size) throw IndexOutOfBoundsException()
            return data[index++].toInt() and 255
        }

        private fun short() = byte() shl 8 or byte()

        private fun name(): List<String> {
            val labels = mutableListOf<String>()
            var end = -1
            var jumps = 0
            while (true) {
                val length = byte()
                when {
                    length == 0 -> break
                    length and 0xC0 == 0xC0 -> {
                        val target = length and 0x3F shl 8 or byte()
                        if (end < 0) end = index
                        // A loop of pointers must not block the app.
                        if (++jumps > 20) throw IndexOutOfBoundsException()
                        index = target
                    }
                    else -> labels += text(length)
                }
            }
            if (end >= 0) index = end
            return labels
        }

        private fun text(length: Int): String {
            if (index + length > size) throw IndexOutOfBoundsException()
            return data.decodeToString(index, index + length).also { index += length }
        }

        fun texts(): List<Map<String, String>> {
            index = 2
            if (short() and 0x8000 == 0) return emptyList() // This is a question.
            val questions = short()
            val records = short() + short() + short()
            repeat(questions) {
                name()
                index += 4
            }
            val result = mutableListOf<Map<String, String>>()
            repeat(records) {
                val name = name()
                val type = short()
                index += 6
                val length = short()
                val end = index + length
                if (type == TYPE_TXT && name.takeLast(3).map { it.lowercase() } == service) {
                    val values = mutableMapOf<String, String>()
                    while (index < end) {
                        val entry = text(byte())
                        values[entry.substringBefore('=').lowercase()] = entry.substringAfter('=', "")
                    }
                    result += values
                }
                index = end
            }
            return result
        }
    }
}
