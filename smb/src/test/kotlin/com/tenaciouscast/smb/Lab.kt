package com.tenaciouscast.smb

import com.tenaciouscast.core.ListLog
import org.junit.Assume.assumeTrue
import java.io.File

/** The tests need the SMB1 test shares. Start `tools/testlab/samba.sh` and set SMB_TEST_HOST. */
object Lab {
    private val host = System.getenv("SMB_TEST_HOST").orEmpty()
    val folder = File(System.getenv("TENACIOUSCAST_LAB") ?: "${System.getProperty("user.home")}/.cache/tenaciouscast-lab")
    val log = ListLog()

    fun require() = assumeTrue("SMB_TEST_HOST is not set", host.isNotEmpty())

    fun config(
        share: String = "videos", port: Int = 1445, user: String = "", password: String = "", address: String = host,
    ) = SmbConfig("test", address, share, port, user, password)

    fun private(password: String = "test-password") = config("private", user = "tester", password = password)

    /** Controls a second Samba server. Thus a restart does not break the other tests. */
    fun secondSamba(command: String) {
        val builder = ProcessBuilder("bash", "../tools/testlab/samba.sh", command).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        builder.environment() += mapOf("SMB_RUN" to "$folder/samba-run-2", "SMB_PORT" to "$SECOND_PORT")
        check(builder.start().waitFor() == 0) { "samba.sh $command failed" }
    }

    const val SECOND_PORT = 1446
}
