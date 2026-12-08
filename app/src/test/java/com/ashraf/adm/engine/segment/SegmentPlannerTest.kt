package com.ashraf.adm.engine.segment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentPlannerTest {

    @Test
    fun createsEightEqualRanges() {
        val ranges = SegmentPlanner.create(
            totalBytes = 8000,
            supportsRange = true,
            requestedConnections = 8
        )

        assertEquals(8, ranges.size)
        assertEquals(0L, ranges.first().startByte)
        assertEquals(7999L, ranges.last().endByte)
        assertTrue(ranges.all { it.length == 1000L })
    }

    @Test
    fun createsSixteenRanges() {
        val ranges = SegmentPlanner.create(
            totalBytes = 16000,
            supportsRange = true,
            requestedConnections = 16
        )

        assertEquals(16, ranges.size)
        assertEquals(16000L, ranges.sumOf { it.length })
    }

    @Test
    fun distributesRemainderWithoutGaps() {
        val ranges = SegmentPlanner.create(
            totalBytes = 100,
            supportsRange = true,
            requestedConnections = 8
        )

        assertEquals(8, ranges.size)
        assertEquals(13L, ranges.first().length)
        assertEquals(12L, ranges.last().length)

        for (index in 1 until ranges.size) {
            assertEquals(
                ranges[index - 1].endByte + 1L,
                ranges[index].startByte
            )
        }
    }

    @Test
    fun fallsBackToSingleRangeWithoutRangeSupport() {
        val ranges = SegmentPlanner.create(
            totalBytes = 1000,
            supportsRange = false,
            requestedConnections = 8
        )

        assertEquals(1, ranges.size)
        assertEquals(0L, ranges[0].startByte)
        assertEquals(999L, ranges[0].endByte)
    }

    @Test
    fun unknownLengthUsesSingleOpenEndedRange() {
        val ranges = SegmentPlanner.create(
            totalBytes = -1,
            supportsRange = false,
            requestedConnections = 8
        )

        assertEquals(1, ranges.size)
        assertEquals(0L, ranges[0].startByte)
        assertEquals(-1L, ranges[0].endByte)
    }

    @Test
    fun zeroLengthCreatesNoRanges() {
        val ranges = SegmentPlanner.create(
            totalBytes = 0,
            supportsRange = true,
            requestedConnections = 8
        )

        assertTrue(ranges.isEmpty())
    }
}
