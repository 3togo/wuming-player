package com.wuming.android.tv.packages

import android.content.Context
import com.wuming.android.tv.db.dao.ConfigDao
import com.wuming.android.tv.utils.AppLog
import com.wuming.android.tv.utils.DepotManager
import com.wuming.tv.core.source.config.OfflineLinkCatalog
import com.wuming.tv.core.source.config.OfflineLinkGroup
import com.wuming.tv.core.source.config.SourceCatalogStore
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import com.wuming.tv.core.base.Digests
import com.wuming.tv.core.source.config.CatalogUpdateLocation
import com.wuming.tv.core.source.config.SourceCatalogPack

object AndroidSourceCatalogs {
    fun store(context: Context) = SourceCatalogStore(File(context.filesDir, "source-catalog/catalog.json").toPath())

    private fun installed(context: Context) = runCatching { store(context).state() }
        .onFailure { AppLog.w("SourceCatalog", "Could not read installed catalog") }.getOrNull()

    fun version(context: Context): String? = installed(context)?.catalog?.version

    private fun remoteState(context: Context) = context.getSharedPreferences("companion_catalog_updates", Context.MODE_PRIVATE)
    fun remoteCode(context: Context): Long = remoteState(context).getLong("code", 0)

    fun refreshRemote(context: Context, location: CatalogUpdateLocation): Boolean = synchronized(this) {
        if (location.code <= remoteCode(context)) return@synchronized false
        val (bytes, incoming) = requireNotNull(context.contentResolver.openInputStream(android.net.Uri.parse(location.uri))).use {
            SourceCatalogPack.read(it)
        }
        require(Digests.sha256Hex(bytes) == location.sha256) { "Catalog checksum mismatch" }
        // Merge using the existing import policy: keep user additions and the built-in visibility choice.
        store(context).install(bytes.inputStream(), SourceCatalogStore.Mode.APPEND_UPDATE)
        // Only companion-verified declarations can change history. A file import cannot add authorizations.
        val state = remoteState(context)
        val approved = state.getStringSet("pendingMoves", emptySet()).orEmpty() + incoming.moves.map { it.fingerprint }
        check(state.edit().putLong("code", location.code).putString("sha256", location.sha256)
            .putStringSet("pendingMoves", approved).commit()) {
            "Could not save catalog update revision"
        }
        true
    }

    /** Apply before the active, keyed and history snapshots are read. Keep IDs and playback state. */
    @Synchronized
    fun applyPendingMoves(context: Context, dao: ConfigDao) {
        val state = remoteState(context)
        val pending = state.getStringSet("pendingMoves", emptySet()).orEmpty()
        if (pending.isEmpty()) return
        val catalog = installed(context)?.catalog ?: return
        for (move in catalog.moves) {
            if (move.fingerprint in pending) {
                dao.moveSource(if (move.kind == "vod") 0 else 1, move.name, move.previousUrl, move.url)
            }
        }
        state.edit().remove("pendingMoves").apply()
    }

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
