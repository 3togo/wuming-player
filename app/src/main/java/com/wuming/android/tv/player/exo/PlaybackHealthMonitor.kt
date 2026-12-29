package com.wuming.android.tv.player.exo

/** Record/API compatibility for Android playback callers; evidence is shared. */
internal class PlaybackHealthMonitor {
    @Volatile var startTargetMs: Long = 0
    private val shared = com.wuming.tv.core.playback.PlaybackHealthMonitor()
    val lastRebufferMs: Long get() = shared.rebufferId
    @JvmOverloads fun recordBufferLimit(nowMs: Long, playableMs: Long, nearLimit: Boolean, playing: Boolean, headroom: Long,
                                        sampleBytes: Int = 0, positionUs: Long = 0) =
        shared.recordBufferLimit(nowMs, playableMs, nearLimit, playing, headroom, sampleBytes, positionUs)
    fun offerProactive(policy: com.wuming.tv.core.playback.DiskReadAheadPolicy, rangeBytes: Long) =
        policy.offerProactive(shared, rangeBytes)
    fun rangeReserveBytes(nowMs: Long, window: Long, ranges: Int, maximumWindow: Long) =
        shared.rangeReserveBytes(nowMs, window, ranges, maximumWindow)
    fun record(nowMillis: Long, downloadMarginPermille: Int, lastRebufferRealtimeMs: Long) =
        shared.record(nowMillis, downloadMarginPermille, lastRebufferRealtimeMs)
    fun snapshot(nowMillis: Long): Snapshot = shared.snapshot(nowMillis).let {
        if (it === com.wuming.tv.core.playback.PlaybackHealthMonitor.Snapshot.UNKNOWN) Snapshot.UNKNOWN
        else Snapshot(it.marginPermille, it.rebufferId)
    }
    fun clear() {
        startTargetMs = 0
        shared.clear()
    }
    @JvmRecord data class Snapshot(val marginPermille: Int, val rebufferId: Long) {
        companion object { @JvmField val UNKNOWN = Snapshot(0, 0) }
    }
    companion object { @JvmField val FRESH_MILLIS = com.wuming.tv.core.playback.PlaybackHealthMonitor.FRESH_MILLIS }
}
