package com.wuming.tv.desktop.config

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.wuming.tv.core.source.config.OfflineLinkCatalog
import com.wuming.tv.core.source.config.OfflineLinkGroup
import com.wuming.tv.core.source.config.SourceCatalogStore
import java.io.File
import java.io.InputStream
import java.util.logging.Logger

internal object DesktopSourceCatalogs {
    val store by lazy {
        val home = System.getenv("XDG_DATA_HOME")?.takeIf(String::isNotBlank)?.let(::File)
            ?: File(System.getProperty("user.home"), ".local/share")
        SourceCatalogStore(File(home, "wuming/source-catalog/catalog.json").toPath())
    }

    private fun installed() = runCatching { store.state() }.onFailure {
        Logger.getLogger("tvbox.source.catalog").warning("Could not read installed catalog")
    }.getOrNull()

    private fun resource(path: String) = javaClass.getResourceAsStream("/$path")

    fun version(): String? = installed()?.catalog?.version

    fun depot(): InputStream? {
        val current = installed()
        if (current?.showBuiltIns == false)
            return current.catalog.mergeDepot(JsonObject()).toString().byteInputStream()
        val bundled = resource("depot.json") ?: return null
        val pack = current?.catalog ?: return bundled
        val json = bundled.bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
        return pack.mergeDepot(json).toString().byteInputStream()
    }

    fun links(): List<OfflineLinkGroup> {
        val current = installed()
        val bundled = if (current?.showBuiltIns == false) emptyList() else
            resource("link_catalog.json")?.use { OfflineLinkCatalog.parse(it.readBytes()) }.orEmpty()
        return bundled + current?.catalog?.links.orEmpty()
    }

    fun playlist(location: String): ByteArray? {
        if (!location.startsWith("assets://live/")) return null
        val path = location.removePrefix("assets://")
        return resource(path)?.use { it.readBytes() }
            ?: installed()?.catalog?.takeIf { it.playlistPath == path }?.playlistText?.toByteArray()
    }
}
