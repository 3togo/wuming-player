package com.wuming.android.tv.api

import com.wuming.android.tv.bean.Vod
import com.wuming.tv.core.cache.ExpiringLruCache
import java.util.concurrent.TimeUnit

/** Adapts provider detail beans to cache admission and the Android playback screen. */
object DetailPlaybackAvailability {
    private val unavailable = ExpiringLruCache<Pair<String, String>, Boolean>(128, TimeUnit.MINUTES.toMillis(5))

    @JvmStatic fun rememberEmpty(siteKey: String, id: String) {
        if (siteKey.isNotBlank() && id.isNotBlank()) unavailable.put(siteKey to id, true)
    }

    @JvmStatic fun clearEmpty(siteKey: String, id: String) {
        unavailable.remove(siteKey to id)
    }

    @JvmStatic fun clearKnownEmpty() = unavailable.clear()

    fun isKnownEmpty(vod: Vod): Boolean =
        !vod.isFolder && !vod.isAction && unavailable.get(vod.siteKey to vod.id) == true

    @JvmStatic
    fun hasPlayableEpisodes(vod: Vod?): Boolean = com.wuming.tv.core.catalog.DetailAvailabilityPolicy.hasPlayableEpisodes(urls(vod))

    @JvmStatic
    fun canCache(vod: Vod?): Boolean = com.wuming.tv.core.catalog.DetailAvailabilityPolicy.canCache(vod != null,
        vod?.isFolder() == true, vod?.isAction() == true) { hasPlayableEpisodes(vod) }

    private fun urls(vod: Vod?): Iterable<String> = vod?.getFlags()?.asSequence()
        ?.flatMap { flag -> flag.getEpisodes().asSequence().map { it.getUrl() } }?.asIterable() ?: emptyList()
}
