package com.wuming.tv.core.playback

import java.util.function.LongSupplier

/** One open range stream. Only transport reads count as delays, never time waiting for the player. */
class DiskReadAheadPolicy(
    private val clockMs: LongSupplier = LongSupplier { System.nanoTime() / 1_000_000 },
    private val lastRebufferMs: LongSupplier = LongSupplier { 0L },
) {
    private val openedAt = now()
    private var proactive: PlaybackHealthMonitor.Burst? = null
    private var credit = 0L
    private var receivedData = false
    // Per open source. A seek must not inherit a warning from an abandoned range.
    private var warningMs = 0L
    private var fullAtMs = 0L
    private var fullTarget = 0L
    private var lastGap: Long? = null
    private var fillUntil = openedAt
    private var peakBytes = 0L
    private var ioBytes = 0L
    private var ioNanos = 0L
    @Volatile var activated = false
        private set
    @Volatile var slowStorage = false
        private set

    // Activation stays latched to avoid a second burst. Once disk I/O has been
    // abandoned, the ordinary memory reserve is the only protection left.
    val allowRangeReserve: Boolean get() = !activated || slowStorage

    internal fun now() = clockMs.asLong

    /** A short worker delay can overlap the foreground read. Use it as an early
     * warning without counting it twice toward reactive activation. */
    fun recoveredRange(waitMs: Long) {
        if (activated || !receivedData || slowStorage || waitMs < GAP_MS) return
        if (waitMs >= LONG_GAP_MS) networkRead(waitMs) else warningMs = now()
    }

    /** A previously full queue has lost half its coverage while a request is outstanding.
     * Ignore startup ramp-up, target changes and old observations. */
    fun pendingRange(target: Long, readyBytes: Long) {
        if (activated || slowStorage || proactive != null || target != fullTarget ||
            fullAtMs == 0L || readyBytes > target / 2) return
        val time = now()
        if (time - fullAtMs in 0..PlaybackHealthMonitor.FRESH_MILLIS) {
            warningMs = time
            fullAtMs = 0
        }
    }

    fun networkRead(waitMs: Long) {
        // The first byte can include ordinary server setup. Treat that as a warning unless
        // it costs an entire recovery buffer. Once flowing, a shorter gap is significant.
        val flowing = receivedData
        receivedData = true
        if (waitMs < GAP_MS || slowStorage) return
        val now = now()
        val threshold = if (flowing) LONG_GAP_MS else PlaybackReadiness.REBUFFER_MS.toLong()
        if (flowing) warningMs = now
        val previous = lastGap
        if (waitMs >= threshold || previous != null && now - previous in 0..REPEAT_MS) {
            fillUntil = now + HOLD_MS
        }
        lastGap = now
    }

    /** Called by the ordered reader only after the in-memory range queue has filled. */
    fun offerProactive(health: PlaybackHealthMonitor, rangeBytes: Long) {
        if (activated || slowStorage || proactive != null) return
        val time = now()
        fullAtMs = time
        fullTarget = rangeBytes
        if (warningMs == 0L || time < fillUntil) return
        val grant = health.claimBurst(time, rangeBytes, warningMs) ?: return
        proactive = grant
        credit = grant.bytes
    }

    fun writeLimit(requested: Int): Int =
        if (activated) requested else minOf(credit, requested.toLong()).toInt()

    fun diskWrite(bytes: Int, nanos: Long) {
        if (!activated) credit -= bytes
        diskIo(bytes, nanos)
    }

    fun shouldFill(): Boolean {
        if (slowStorage) return false
        val now = now()
        val stall = lastRebufferMs.asLong
        // Repeated samples of the same stall must not extend the window.
        if (stall > 0 && stall in openedAt..now) fillUntil = maxOf(fillUntil, stall + HOLD_MS)
        if (now >= fillUntil) {
            return !activated && credit > 0 && proactive?.active(now) == true
        }
        activated = true
        return true
    }

    /** A sustained trickle can deplete the reserve without any single blocked read. */
    fun drained(beforeBytes: Long, afterBytes: Long) {
        val now = now()
        if (slowStorage || now >= fillUntil) {
            // Draining after expiry must never trigger another round of writing.
            peakBytes = 0
            return
        }
        peakBytes = maxOf(peakBytes, beforeBytes)
        if (peakBytes - afterBytes >= DRAIN_BYTES) {
            fillUntil = now + HOLD_MS
            peakBytes = afterBytes
        }
    }

    /** Called under the ring lock. Count service time only, excluding all network and idle time. */
    fun diskIo(bytes: Int, nanos: Long) {
        ioBytes += bytes
        ioNanos += nanos
        if (nanos >= SLOW_IO_NS) slowStorage = true
        if (ioBytes >= SAMPLE_BYTES) {
            // An 80 Mbit/s stream can need ~20 MB/s for a write and a read, plus headroom.
            if (ioNanos > ioBytes * 1_000_000_000L / MIN_BYTES_PER_SECOND) slowStorage = true
            ioBytes = 0
            ioNanos = 0
        }
    }

    private companion object {
        const val GAP_MS = 500L
        const val LONG_GAP_MS = 1_500L
        const val REPEAT_MS = 15_000L
        const val HOLD_MS = 45_000L
        const val DRAIN_BYTES = 8L * 1024 * 1024
        const val SAMPLE_BYTES = 512 * 1024
        const val MIN_BYTES_PER_SECOND = 24L * 1024 * 1024
        const val SLOW_IO_NS = 100_000_000L
    }
}
