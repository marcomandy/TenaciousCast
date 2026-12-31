package com.tenaciouscast.server

import org.junit.Assert.assertEquals
import org.junit.Test

class ByteRangeTest {
    private fun check(header: String?, size: Long, expected: ByteRange) =
        assertEquals(header, expected, ByteRange.parse(header, size))

    @Test
    fun parsesEachForm() {
        check(null, 100, ByteRange.Full)
        check("bytes=0-", 100, ByteRange.Partial(0, 99))
        check("bytes=10-19", 100, ByteRange.Partial(10, 19))
        check("bytes=10-500", 100, ByteRange.Partial(10, 99))
        check("bytes=-10", 100, ByteRange.Partial(90, 99))
        check("bytes=-500", 100, ByteRange.Partial(0, 99))
    }

    @Test
    fun rejectsRangesOutsideTheFile() {
        check("bytes=100-", 100, ByteRange.Unsatisfiable)
        check("bytes=-0", 100, ByteRange.Unsatisfiable)
        check("bytes=0-", 0, ByteRange.Unsatisfiable)
    }

    @Test
    fun ignoresHeadersThatAreNotValid() {
        listOf("bytes=-", "bytes=20-10", "bytes=0-1,5-6", "items=0-1", "text").forEach { check(it, 100, ByteRange.Full) }
    }

    @Test
    fun uses64BitPositions() {
        val size = 6_000_000_000L
        check("bytes=5000000000-", size, ByteRange.Partial(5_000_000_000L, size - 1))
    }
}
