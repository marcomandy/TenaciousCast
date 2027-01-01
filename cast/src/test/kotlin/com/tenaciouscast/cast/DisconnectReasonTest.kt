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
    fun `a network failure is not a user decision`() {
        for (reason in listOf(CastReasonCodes.CAST_SOCKET_ERROR, CastReasonCodes.NETWORK_ERROR, 0, null)) {
            assertEquals(DisconnectReason.LOST, disconnectReason(reason))
        }
    }
}
