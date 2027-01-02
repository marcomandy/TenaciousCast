package com.tenaciouscast.cast

import com.google.android.gms.cast.framework.CastReasonCodes
import com.tenaciouscast.core.DisconnectReason
import org.junit.Assert.assertEquals
import org.junit.Test

class DisconnectReasonTest {
    @Test
    fun `a different app on the TV is a user decision`() {
        // The SDK gave the status code 2055 with this reason when YouTube started.
        assertEquals(DisconnectReason.CLOSED, disconnectReason(CastReasonCodes.RECEIVER_APP_NOT_RUNNING))
        assertEquals(DisconnectReason.CLOSED, disconnectReason(CastReasonCodes.CASTING_STOPPED))
    }

    @Test
    fun `a stop of a suspended session is a network failure`() {
        // The SDK gave the status code 2156 with this reason 0.1 s after the phone Wi-Fi went off.
        assertEquals(DisconnectReason.LOST, disconnectReason(CastReasonCodes.CASTING_STOPPED, isSuspended = true))
        // Only the Chromecast can give this reason.
        assertEquals(DisconnectReason.CLOSED, disconnectReason(CastReasonCodes.RECEIVER_APP_NOT_RUNNING, isSuspended = true))
    }

    @Test
    fun `a network failure is not a user decision`() {
        for (reason in listOf(CastReasonCodes.CAST_SOCKET_ERROR, CastReasonCodes.NETWORK_ERROR, 0, null)) {
            assertEquals(DisconnectReason.LOST, disconnectReason(reason))
        }
    }
}
