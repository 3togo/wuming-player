package com.wuming.android.tv.packages

import android.content.Context
import com.wuming.android.tv.utils.AppLog
import com.wuming.android.tv.utils.DepotManager
import com.wuming.tv.core.source.config.OfflineLinkCatalog
import com.wuming.tv.core.source.config.OfflineLinkGroup
import com.wuming.tv.core.source.config.SourceCatalogStore
import org.json.JSONObject
import java.io.File
import java.io.InputStream

object AndroidSourceCatalogs {
    fun store(context: Context) = SourceCatalogStore(File(context.filesDir, "source-catalog/catalog.json").toPath())

    private fun installed(context: Context) = runCatching { store(context).state() }
        .onFailure { AppLog.w("SourceCatalog", "Could not read installed catalog") }.getOrNull()

    fun version(context: Context): String? = installed(context)?.catalog?.version

    @JvmStatic
    fun depot(context: Context): JSONObject {
        val existing = DepotManager.loadDepot(context)
        val state = installed(context) ?: return existing
        val hidden = if (state.showBuiltIns) null else
            com.google.gson.JsonParser.parseString(DepotManager.loadBundledDepot(context).toString()).asJsonObject
        val legacy = com.google.gson.JsonParser.parseString(existing.toString()).asJsonObject
        return JSONObject(state.catalog.mergeDepot(legacy, hidden).toString())
    }

    fun links(context: Context): List<OfflineLinkGroup> {
        val state = installed(context)
        val bundled = if (state?.showBuiltIns == false) emptyList() else
            context.assets.open("link_catalog.json").use { OfflineLinkCatalog.parse(it.readBytes()) }
        return bundled + state?.catalog?.links.orEmpty()
    }

    @JvmStatic
    fun playlist(context: Context, path: String): InputStream? {
        if (!path.startsWith("live/") || !path.endsWith(".m3u8")) return null
        val pack = installed(context)?.catalog?.takeIf { it.playlistPath == path } ?: return null
        return pack.playlistText.byteInputStream(Charsets.UTF_8)
    }
}
