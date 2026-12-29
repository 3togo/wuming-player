package com.wuming.tv.core.playback

/** Tracks one continuous startup or recovery wait. All buffer amounts are media time. */
class PlaybackReadiness {
    private var sampleMs = -1L
    private var sampleBufferUs = 0L
    private var readySinceMs = -1L
    private var recovery = false
    private var positionUs = 0L
    private var marginal = false

    fun reset() {
        sampleMs = -1L
        readySinceMs = -1L
        marginal = false
    }

    /** Allow extra reserve when recent delivery is close to the rate of consumption. */
    fun targetUs(nowMs: Long, playbackPositionUs: Long, bufferedUs: Long, speed: Float,
                 rebuffering: Boolean, refillUs: Long, repeatedStall: Boolean): Long {
        if (sampleMs < 0 || nowMs < sampleMs || recovery != rebuffering || positionUs != playbackPositionUs) {
            reset()
            sampleMs = nowMs
            sampleBufferUs = bufferedUs
            recovery = rebuffering
            positionUs = playbackPositionUs
        }
        val baseUs = mediaUs(if (recovery) REBUFFER_MS else START_MS, speed)
        val elapsed = nowMs - sampleMs
        if (readySinceMs < 0) {
            // A recovered fast link needs no extra delay. A sustained deficit cannot
            // be repaired by delaying every restart. Ignore time spent before this sample.
            if (elapsed >= 1_000) {
                val growthMs = playableMs(bufferedUs - sampleBufferUs, speed)
                marginal = growthMs >= elapsed * 0.9 && growthMs < elapsed * 1.25
                sampleBufferUs = bufferedUs
                sampleMs = nowMs
            }
            if (bufferedUs >= baseUs) readySinceMs = nowMs
        }
        val extraMs = if (recovery) 3_000 else 2_000
        val expired = readySinceMs >= 0 && nowMs - readySinceMs >= extraMs
        // Refill earlier after the first stall. Only lengthen recovery if that proved insufficient.
        val extend = marginal && !expired && (!recovery || repeatedStall)
        val desired = if (extend) mediaUs(if (recovery) 12_000 else 5_000, speed) else baseUs
        // A stopped loader must be able to reach the requested reserve, even at high speed.
        return minOf(desired, refillUs)
    }

    companion object {
        const val START_MS = 3_000
        const val REBUFFER_MS = 8_000
        private fun mediaUs(ms: Int, speed: Float) = (ms * 1_000.0 * speed).toLong()
        fun playableMs(bufferedUs: Long, speed: Float): Long =
            if (speed > 0f) (bufferedUs / (1_000.0 * speed)).toLong() else 0L
    }
}
