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

    private fun installed(context: Context) = runCatching { store(context).installed() }
        .onFailure { AppLog.w("SourceCatalog", "Could not read installed catalog") }.getOrNull()

    @JvmStatic
    fun depot(context: Context): JSONObject = mergeDepot(context, DepotManager.loadDepot(context))

    private fun mergeDepot(context: Context, existing: JSONObject): JSONObject {
        val pack = installed(context) ?: return existing
        return JSONObject(pack.mergeDepot(com.google.gson.JsonParser.parseString(existing.toString()).asJsonObject).toString())
    }

    fun links(context: Context): List<OfflineLinkGroup> {
        val bundled = context.assets.open("link_catalog.json").use { OfflineLinkCatalog.parse(it.readBytes()) }
        return bundled + installed(context)?.links.orEmpty()
    }

    @JvmStatic
    fun playlist(context: Context, path: String): InputStream? {
        if (!path.startsWith("live/") || !path.endsWith(".m3u8")) return null
        val pack = installed(context)?.takeIf { it.playlistPath == path } ?: return null
        return pack.playlistText.byteInputStream(Charsets.UTF_8)
    }
}
