package com.wuming.android.tv.ui.dialog

import android.content.Context
import com.wuming.android.tv.packages.AndroidSourceCatalogs
import com.wuming.tv.core.source.config.ProtectedSourceUrl

/** Recognizes URLs shipped in the source browser when a config is opened later. */
internal object BundledSourceAccess {
    fun isBundled(context: Context, url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        if (ProtectedSourceUrl.hasCredential(url)) return true
        val depot = runCatching { AndroidSourceCatalogs.depot(context) }.getOrNull()
        if (depot != null) for (kind in arrayOf("vod", "live")) {
            val rows = depot.optJSONArray(kind) ?: continue
            for (index in 0 until rows.length()) if (rows.optJSONObject(index)?.optString("url") == url) return true
        }
        return runCatching {
            AndroidSourceCatalogs.links(context)
                .any { group -> group.entries.any { it.url == url } }
        }.getOrDefault(false)
    }
}
