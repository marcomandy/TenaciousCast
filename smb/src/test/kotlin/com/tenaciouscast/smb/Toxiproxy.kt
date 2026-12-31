package com.tenaciouscast.smb

import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI

/** Runs the Toxiproxy program from the lab folder. It sends [port] to the test share. */
class Toxiproxy : AutoCloseable {
    val port = freePort()
    private val control = freePort()
    private val process: Process

    init {
        val program = File(Lab.folder, "toxiproxy-server")
        check(program.canExecute()) { "$program does not exist" }
        process = ProcessBuilder(program.path, "-host", "127.0.0.1", "-port", "$control").redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        try {
            waitForStart()
            send("POST", "/proxies", """{"name":"smb","listen":"127.0.0.1:$port","upstream":"127.0.0.1:1445"}""")
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    fun toxic(type: String, attributes: String) =
        send("POST", "/proxies/smb/toxics", """{"name":"$type","type":"$type","attributes":$attributes}""")

    fun removeToxic(name: String) = send("DELETE", "/proxies/smb/toxics/$name")

    fun enabled(value: Boolean) = send("POST", "/proxies/smb", """{"enabled":$value}""")

    private fun waitForStart() {
        repeat(100) {
            try {
                return send("GET", "/version")
            } catch (e: java.net.ConnectException) {
                check(process.isAlive) { "Toxiproxy stopped: $e" }
                Thread.sleep(50)
            }
        }
        error("Toxiproxy did not start")
    }

    private fun send(method: String, path: String, body: String? = null) {
        val connection = URI("http://127.0.0.1:$control$path").toURL().openConnection() as HttpURLConnection
        connection.requestMethod = method
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        check(connection.responseCode in 200..299) { "Toxiproxy: $method $path gave ${connection.responseCode}" }
    }

    override fun close() {
        process.destroy()
        process.waitFor()
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }
}
