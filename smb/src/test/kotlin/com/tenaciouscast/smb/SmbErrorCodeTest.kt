package com.tenaciouscast.smb

import com.tenaciouscast.core.SourceException
import jcifs.smb.SmbException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** These tests need no test share. */
class SmbErrorCodeTest {
    @Test
    fun anErrorWithoutACauseIsTemporary() {
        // jcifs gives the status 0xC0000001 if it has no status from the drive. This occurs when the drive goes off.
        assertTrue(SmbErrors.convert(SmbException("test")).isTemporary)
        assertTrue(SmbErrors.convert(SmbException(0xC0000001.toInt(), false)).isTemporary)
    }

    @Test
    fun otherErrorsStayPermanent() {
        assertEquals(SourceException.Other::class, SmbErrors.convert(SmbException(0xC000007F.toInt(), false))::class)
        assertEquals(SourceException.AccessDenied::class, SmbErrors.convert(SmbException(0xC0000022.toInt(), false))::class)
    }
}
