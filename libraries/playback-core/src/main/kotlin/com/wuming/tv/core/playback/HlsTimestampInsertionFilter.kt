package com.wuming.tv.core.playback

import java.util.function.BiFunction

/** Detects short independently encoded insertions with a truncated tail, a reset
 * timeline and exact programme resumption. Candidate segments must share one
 * format, which may match or differ from the programme's format. */
object HlsTimestampInsertionFilter {
    @JvmStatic
    fun filter(base: String, playlist: String?, probe: HlsResolutionAdFilter.Probe?,
               resolver: BiFunction<String, String, String>): HlsResolutionAdFilter.Result =
        HlsResolutionAdFilter.filterInternal(base, playlist, probe, resolver, true)
}
