package com.wuming.tv.core.playback

/** Preserve forward timestamps and offset discontinuities instead of dropping samples. */
class RemuxTimestampSequence {
    private var last = 0L
    private var offset = 0L
    fun next(sourceUs: Long): Long {
        var adjusted = Math.addExact(sourceUs, offset)
        if (adjusted <= last) {
            val next = Math.addExact(last, 1000)
            offset = Math.addExact(offset, Math.subtractExact(next, adjusted))
            adjusted = next
        }
        last = adjusted
        return adjusted
    }
}
