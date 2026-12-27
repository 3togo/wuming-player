package com.wuming.tv.core.playback

import java.util.Locale

/** One buffering interval. Supply a monotonic clock and cumulative received bytes. */
class ReceiveRate {
    private var previousBytes = 0L
    private var previousTime: Long? = null

    fun sample(bytes: Long, nowMillis: Long, locale: Locale): String {
        val elapsed = previousTime?.let { nowMillis - it } ?: 0L
        val delta = (bytes - previousBytes).coerceAtLeast(0)
        previousBytes = bytes
        previousTime = nowMillis
        val speed = if (elapsed > 0) (delta * 1000.0 / elapsed / 1024).toLong() else 0L
        return if (speed < 1000) String.format(locale, "%5d KB/s", speed)
        else String.format(locale, "%5.1f MB/s", speed / 1024.0)
    }
}
