package com.tenaciouscast.smb

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/** Asks one device for its name with a NetBIOS node status query (RFC 1002, section 4.2.17). */
internal object NetbiosName {
    private const val PORT = 137
    private const val TIMEOUT_MILLIS = 1500
    private const val HEADER = 12
    private const val QUESTION = 38
    private const val NAME = 15
    private const val ENTRY = 18

    /** The question is the name `*` in NetBIOS encoding. */
    private val request = ByteArray(HEADER + QUESTION).apply {
        this[1] = 1 // Transaction ID
        this[5] = 1 // One question
        this[HEADER] = 32
        for (index in 1..32) this[HEADER + index] = 'A'.code.toByte()
        this[HEADER + 1] = 'C'.code.toByte()
        this[HEADER + 2] = 'K'.code.toByte()
        this[HEADER + 35] = 0x21 // Type: node status
        this[HEADER + 37] = 1 // Class: internet
    }

    /** Returns null if the device has no name. Throws [IOException] if it does not reply. */
    fun query(address: InetAddress): String? = DatagramSocket().use { socket ->
        socket.soTimeout = TIMEOUT_MILLIS
        // Only this device can reply.
        socket.connect(address, PORT)
        socket.send(DatagramPacket(request, request.size))
        val reply = DatagramPacket(ByteArray(1024), 1024)
        socket.receive(reply)
        parse(reply.data.copyOf(reply.length))
    }

    /** Finds the first unique name with the suffix 0x20 (file server) or 0x00 (computer). */
    fun parse(reply: ByteArray): String? {
        // The answer contains the name (34 bytes), type, class, time to live and length (10 bytes).
        val start = HEADER + 34 + 10
        if (reply.size <= start) return null
        val names = (0 until reply[start].toInt().and(0xff)).mapNotNull { index ->
            val offset = start + 1 + index * ENTRY
            if (offset + ENTRY > reply.size) return@mapNotNull null
            val group = reply[offset + NAME + 1].toInt() and 0x80 != 0
            val text = String(reply, offset, NAME, Charsets.ISO_8859_1).filter { it in ' '..'~' }.trim()
            if (group || text.isEmpty()) null else reply[offset + NAME].toInt() to text
        }
        return (names.firstOrNull { it.first == 0x20 } ?: names.firstOrNull { it.first == 0 })?.second
    }
}
