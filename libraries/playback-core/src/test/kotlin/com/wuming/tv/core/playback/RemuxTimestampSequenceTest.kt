package com.wuming.tv.core.playback

import org.junit.Assert.*
import org.junit.Test

class RemuxTimestampSequenceTest {
    @Test fun preservesForwardSpacingAcrossAResetWithoutDroppingSamples() {
        val timeline = RemuxTimestampSequence()
        assertEquals(listOf(1000L, 101000L, 201000L, 202000L, 302000L),
            listOf(0L, 100000L, 200000L, 0L, 100000L).map(timeline::next))
    }
    @Test fun independentTracksKeepTheirOwnOffsets() {
        val video = RemuxTimestampSequence()
        val audio = RemuxTimestampSequence()
        assertEquals(1000, video.next(0))
        assertEquals(20000, audio.next(20000))
        assertEquals(2000, video.next(0))
        assertEquals(40000, audio.next(40000))
    }
    @Test fun overflowsRejectRatherThanWrap() {
        val timeline = RemuxTimestampSequence()
        assertEquals(Long.MAX_VALUE, timeline.next(Long.MAX_VALUE))
        assertThrows(ArithmeticException::class.java) { timeline.next(0) }
    }
}
