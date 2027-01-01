package com.tenaciouscast.cast

import java.io.ByteArrayOutputStream
import java.io.IOException

/** The only protobuf message of the Cast v2 protocol. This app uses only text payloads. */
internal data class CastMessage(
    val source: String,
    val destination: String,
    val namespace: String,
    val payload: String,
) {
    fun encode(): ByteArray = ByteArrayOutputStream().apply {
        number(1, 0) // Protocol version 2.1.0
        text(2, source)
        text(3, destination)
        text(4, namespace)
        number(5, 0) // The payload is a text.
        text(6, payload)
    }.toByteArray()

    companion object {
        private const val VARINT = 0
        private const val FIXED64 = 1
        private const val BYTES = 2
        private const val FIXED32 = 5

        fun decode(data: ByteArray): CastMessage {
            val fields = mutableMapOf<Int, String>()
            val reader = Reader(data)
            while (!reader.isAtEnd) {
                val key = reader.varint().toInt()
                when (key and 7) {
                    VARINT -> reader.varint()
                    FIXED64 -> reader.skip(8)
                    BYTES -> fields[key ushr 3] = reader.text()
                    FIXED32 -> reader.skip(4)
                    else -> throw IOException("The Cast message is not valid")
                }
            }
            return CastMessage(fields[2].orEmpty(), fields[3].orEmpty(), fields[4].orEmpty(), fields[6].orEmpty())
        }

        private fun ByteArrayOutputStream.varint(value: Int) {
            var rest = value
            while (rest > 127) {
                write(rest and 127 or 128)
                rest = rest ushr 7
            }
            write(rest)
        }

        private fun ByteArrayOutputStream.number(field: Int, value: Int) {
            varint(field shl 3 or VARINT)
            varint(value)
        }

        private fun ByteArrayOutputStream.text(field: Int, value: String) {
            val bytes = value.encodeToByteArray()
            varint(field shl 3 or BYTES)
            varint(bytes.size)
            write(bytes)
        }
    }

    private class Reader(private val data: ByteArray) {
        private var index = 0
        val isAtEnd get() = index >= data.size

        fun varint(): Long {
            var value = 0L
            for (shift in 0..63 step 7) {
                if (isAtEnd) throw IOException("The Cast message is not complete")
                val next = data[index++].toLong()
                value = value or (next and 127 shl shift)
                if (next and 128 == 0L) return value
            }
            throw IOException("The Cast message is not valid")
        }

        fun skip(count: Long) {
            if (count < 0 || count > data.size - index) throw IOException("The Cast message is not complete")
            index += count.toInt()
        }

        fun text(): String {
            val size = varint()
            val start = index
            skip(size)
            return data.decodeToString(start, index)
        }
    }
}
