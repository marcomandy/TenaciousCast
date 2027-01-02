package com.tenaciouscast.app.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkLimitsTest {
    @Test
    fun worksOnBatteryAboveTheMinimumLevel() {
        assertTrue(WorkLimits.isPermitted(31, isCharging = false, isHot = false))
        assertFalse(WorkLimits.isPermitted(30, isCharging = false, isHot = false))
        assertTrue(WorkLimits.isPermitted(5, isCharging = true, isHot = false))
    }

    @Test
    fun aHotPhoneAlwaysWaits() {
        assertFalse(WorkLimits.isPermitted(100, isCharging = true, isHot = true))
    }
}
