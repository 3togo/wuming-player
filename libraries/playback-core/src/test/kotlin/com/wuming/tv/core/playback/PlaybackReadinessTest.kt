package com.wuming.tv.core.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackReadinessTest {
    private val gate = PlaybackReadiness()
    private fun target(now: Long, bufferedMs: Long, recovery: Boolean = false, speed: Float = 1f,
                       position: Long = 0L, refill: Long = 25_000_000L, repeat: Boolean = false) =
        gate.targetUs(now, position, bufferedMs * 1000, speed, recovery, refill, repeat) / 1000

    @Test fun fastStartAndFastRecoveryRetainTheirThresholds() {
        assertEquals(3000L, target(0, 0))
        assertEquals(3000L, target(1500, 3000))
        assertEquals(8000L, target(2000, 0, true))
        assertEquals(8000L, target(6000, 8000, true))
    }

    @Test fun marginalFillWaitsOnlyABoundedTimeAfterTheNormalThreshold() {
        assertEquals(3000L, target(0, 0))
        assertEquals(5000L, target(3000, 3000))
        assertEquals(5000L, target(4999, 3500))
        assertEquals(3000L, target(5000, 3500))
        assertEquals(8000L, target(8000, 0, true, repeat = true))
        assertEquals(12000L, target(16000, 8000, true, repeat = true))
        assertEquals(8000L, target(19000, 8500, true, repeat = true))
    }

    @Test fun recoveredLinkAndSustainedDeficitAvoidExtraWait() {
        target(0, 0)
        assertEquals(3000L, target(5000, 0))
        assertEquals(3000L, target(6500, 3000))
        gate.reset()
        target(0, 0)
        assertEquals(3000L, target(4000, 3000))
    }

    @Test fun seekResetAndClockRollbackDiscardSlowEvidence() {
        target(0, 0)
        assertEquals(5000L, target(2500, 2500))
        assertEquals(3000L, target(3000, 0, position = 10_000_000L))
        assertEquals(5000L, target(5500, 2500, position = 10_000_000L))
        assertEquals(3000L, target(1000, 0, position = 10_000_000L))
        gate.reset()
        assertEquals(3000L, target(9000, 0, position = 10_000_000L))
    }

    @Test fun speedAdjustsPlayableTimeButCannotDeadlockAtTheRefillLimit() {
        assertEquals(6000L, target(0, 0, speed = 2f))
        assertEquals(10000L, target(2500, 5000, speed = 2f))
        assertEquals(14000L, target(3000, 0, true, 2f, refill = 14_000_000L))
        assertEquals(2000L, PlaybackReadiness.playableMs(4_000_000, 2f))
    }
}
