package com.wuming.tv.core.playback

import java.util.concurrent.TimeUnit

/** Recent playback evidence used to keep transport probes from worsening playback health. */
class PlaybackHealthMonitor {
    companion object {
        private const val MAX_BURST_BYTES = 64L * PlaybackBufferBudget.MIB
        private const val MIN_BYTES_PER_SECOND = 4L * PlaybackBufferBudget.MIB
        @JvmField val FRESH_MILLIS = TimeUnit.SECONDS.toMillis(10)
    }
    private val LOCK = Any()
    private var marginPermille = 0
    // Readers only needing the last stall time can sample it without allocating a snapshot.
    @Volatile var rebufferId = 0L
        private set
    private var updatedAtMillis = 0L
    private var cappedAtMs = 0L
    private var rangeHeadroom = 0L
    private var sampleShortfall = 0L
    private var minimumBuffer = false
    private var playedUs = 0L
    private var constrainedSinceMs = 0L
    private var burst: Burst? = null

    // One claim across range reopens and seeks. A pause or period change cancels unused credit.
    internal class Burst(val bytes: Long, nowMs: Long) {
        @Volatile var observedAtMs = nowMs
        fun active(nowMs: Long) = observedAtMs.let { it > 0 && nowMs - it in 0..FRESH_MILLIS }
    }

    /** A byte-limited player can already be full with less than a recovery buffer in RAM. */
    @JvmOverloads fun recordBufferLimit(nowMs: Long, playableMs: Long, nearLimit: Boolean, playing: Boolean, headroom: Long,
                          sampleBytes: Int = 0, positionUs: Long = 0) {
        synchronized(LOCK) {
            rangeHeadroom = headroom
            // On a 4 MiB allocator, a single controller tick at 80 Mbit/s can consume
            // a quarter of the samples. Keep a previously observed cap fresh while
            // playback advances at that occupancy. This cannot initiate a new claim.
            if (minimumBuffer && positionUs > playedUs && freshLimit(nowMs) && sampleShortfall > 0 &&
                sampleBytes in (PlaybackBufferBudget.MIN_BYTES * 3 / 4)..PlaybackBufferBudget.MIN_BYTES) {
                cappedAtMs = nowMs
            }
            playedUs = positionUs
            burst?.let { if (it.active(nowMs)) it.observedAtMs = nowMs }
            if (!playing || playableMs >= PlaybackReadiness.REBUFFER_MS) {
                cappedAtMs = 0
                sampleShortfall = 0
                burst?.observedAtMs = 0
            } else if (nearLimit && playableMs > 0) {
                if (!freshLimit(nowMs)) constrainedSinceMs = nowMs
                cappedAtMs = nowMs
                minimumBuffer = sampleBytes <= PlaybackBufferBudget.MIN_BYTES
                // Estimate consumption at the current playback speed from compressed samples.
                sampleShortfall = if (sampleBytes in 1..PlaybackBufferBudget.LOW_RAM_MAX_BYTES &&
                    sampleBytes * 1000L >= MIN_BYTES_PER_SECOND * playableMs) {
                    sampleBytes * (PlaybackReadiness.REBUFFER_MS - playableMs) / playableMs
                } else 0
                if (sampleShortfall == 0L) burst?.observedAtMs = 0
            }
        }
    }

    internal fun claimBurst(nowMs: Long, rangeBytes: Long, warningMs: Long): Burst? = synchronized(LOCK) {
        // Give RAM refill and startup priority. Count the entire range target as available.
        if (burst != null || rebufferId != 0L || !freshLimit(nowMs) || rangeBytes <= 0 ||
            playedUs <= 0 || warningMs < constrainedSinceMs || nowMs - warningMs !in 0..FRESH_MILLIS) return null
        val missing = sampleShortfall - rangeBytes
        if (missing <= 0) return null
        // The reader consumes part of the burst while it fills. Bound cumulative writes,
        // even when the ring drains or wraps. Normal consumption never renews this credit.
        Burst(minOf(2 * missing, MAX_BURST_BYTES), nowMs).also { burst = it }
    }

    private fun freshLimit(nowMs: Long) = cappedAtMs > 0 && nowMs - cappedAtMs in 0..FRESH_MILLIS

    /** Refill idle range slots within the existing window plus its half-window overlap.
     * With headroom, allow at most one more window, still within the transport's peak. */
    fun rangeReserveBytes(nowMs: Long, window: Long, ranges: Int, maximumWindow: Long): Long =
        synchronized(LOCK) {
            if (!freshLimit(nowMs)) return 0L
            val ordinaryPeak = window + (window / ranges) * (ranges / 2)
            val extra = minOf(window, rangeHeadroom)
            minOf(ordinaryPeak + extra, maximumWindow + maximumWindow / 2)
        }

    fun record(
        nowMillis: Long,
        downloadMarginPermille: Int,
        lastRebufferRealtimeMs: Long,
    ) {
        synchronized(LOCK) {
            marginPermille = maxOf(0, minOf(4_000, downloadMarginPermille))
            if (lastRebufferRealtimeMs > 0) rebufferId = maxOf(rebufferId, lastRebufferRealtimeMs)
            updatedAtMillis = maxOf(0, nowMillis)
        }
    }

    fun snapshot(nowMillis: Long): Snapshot =
        synchronized(LOCK) {
            if (updatedAtMillis <= 0 || nowMillis < updatedAtMillis || nowMillis - updatedAtMillis > FRESH_MILLIS) {
                Snapshot.UNKNOWN
            } else {
                Snapshot(marginPermille, rebufferId)
            }
        }

    fun clear() {
        synchronized(LOCK) {
            marginPermille = 0
            rebufferId = 0
            updatedAtMillis = 0
            cappedAtMs = 0
            burst?.observedAtMs = 0
            burst = null
            minimumBuffer = false
            playedUs = 0
            constrainedSinceMs = 0
            sampleShortfall = 0
            rangeHeadroom = 0
        }
    }

    @JvmRecord data class Snapshot(
        val marginPermille: Int,
        val rebufferId: Long,
    ) {
        companion object {
            @JvmField val UNKNOWN = Snapshot(0, 0)
        }
    }
}
