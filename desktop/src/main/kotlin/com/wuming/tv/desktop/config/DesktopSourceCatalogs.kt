package com.wuming.tv.desktop.config

import com.google.gson.JsonParser
import com.wuming.tv.core.source.config.OfflineLinkCatalog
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

    private fun installed() = runCatching { store.installed() }.onFailure {
        Logger.getLogger("tvbox.source.catalog").warning("Could not read installed catalog")
    }.getOrNull()

    private fun resource(path: String) = javaClass.getResourceAsStream("/$path")

    fun depot(): InputStream? {
        val bundled = resource("depot.json") ?: return null
        val pack = installed() ?: return bundled
        val json = bundled.bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
        return pack.mergeDepot(json).toString().byteInputStream()
    }

    fun links() = resource("link_catalog.json")?.use { OfflineLinkCatalog.parse(it.readBytes()) }.orEmpty() +
        installed()?.links.orEmpty()

    fun playlist(location: String): ByteArray? {
        if (!location.startsWith("assets://live/")) return null
        val path = location.removePrefix("assets://")
        return resource(path)?.use { it.readBytes() }
            ?: installed()?.takeIf { it.playlistPath == path }?.playlistText?.toByteArray()
    }
}
