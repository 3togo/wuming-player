package com.wuming.android.tv.player.extractor

import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import com.google.gson.JsonParser
import com.wuming.android.tv.App
import com.wuming.android.tv.BuildConfig
import com.wuming.android.tv.api.config.LiveConfig
import com.wuming.android.tv.bean.Episode
import com.wuming.android.tv.player.Source
import com.wuming.android.tv.utils.UrlUtil
import com.wuming.tv.core.source.EngineCompanionProtocol as Protocol
import com.wuming.tv.core.source.ThunderLink
import com.wuming.tv.engine.bridge.EngineClient
import com.wuming.tv.engine.bridge.EngineNetworkProvider
import com.github.catvod.net.OkHttp
import java.util.concurrent.Callable

/** Public Android port only. Native SDKs and their caches live in another installed APK. */
object CompanionEngines {
    private val lazyClient = lazy { EngineClient(App.get(), BuildConfig.BUILD_TYPE == "verification") }
    private val client get() = lazyClient.value
    fun available() = client.available()
    fun checkForUpdate(): String = client.request(Protocol.CHECK_UPDATE)
    fun updateCatalog(code: Long): String = client.request(Protocol.UPDATE_CATALOG, catalogCode = code)
    fun fetch(url: String): String = request(Protocol.FETCH, url,
        if (url.startsWith("tvbus:", true)) configuration() else "{}")

    private fun request(command: Int, url: String, configuration: String = "", torrent: ParcelFileDescriptor? = null): String = try {
        EngineNetworkProvider.session(App.get(), command, url, configuration,
            EngineNetworkProvider.Requests { address -> OkHttp.newCall(address) }).use { session ->
            client.request(command, url, configuration, torrent, session.uris)
        }
    } catch (required: EngineClient.PermissionRequired) {
        App.post { App.activeActivity()?.startActivity(client.permissionIntent()) }
        throw required
    }
    fun stop() { if (lazyClient.isInitialized()) client.stop() }
    fun close() { if (lazyClient.isInitialized()) client.close() }
    fun clearCache(): Boolean = available() && client.request(Protocol.CLEAR) == "deferred"

    fun parser(url: String): Callable<List<Episode>>? {
        if (!ThunderLink.parseCandidate(url) || !available()) return null
        return Callable {
            val uri = Uri.parse(url)
            val descriptor = when (uri.scheme) {
                "content" -> App.get().contentResolver.openFileDescriptor(uri, "r")
                "file" -> ParcelFileDescriptor.open(File(requireNotNull(uri.path)), ParcelFileDescriptor.MODE_READ_ONLY)
                null -> if (url.startsWith("/")) ParcelFileDescriptor.open(File(url), ParcelFileDescriptor.MODE_READ_ONLY) else null
                else -> null
            }
            val reply = descriptor.use { request(Protocol.PARSE, url, torrent = it) }
            JsonParser.parseString(reply).asJsonArray.map {
                val episode = it.asJsonObject
                Episode.create(episode.get("name").asString,
                    episode.get("desc")?.asString.orEmpty(), episode.get("url").asString)
            }
        }
    }

    private fun configuration(): String {
        val config = LiveConfig.get().home?.coreConfig?.deepCopy() ?: return "{}"
        // Resolve player-owned asset/file/catalog addresses before crossing the process boundary.
        for (key in listOf("auth", "name", "pass", "domain", "resp", "so")) {
            val value = config.get(key)
            if (value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString) {
                config.addProperty(key, UrlUtil.convert(value.asString))
            }
        }
        return config.toString()
    }
}

class CompanionExtractor(private val beforeLocal: Boolean) : Source.Extractor {
    override fun match(uri: Uri): Boolean = if (beforeLocal) Protocol.beforeLocal(uri.toString()) else Protocol.afterLocal(uri.toString())
    override fun fetch(url: String): String = CompanionEngines.fetch(url)
    // Source owns one shared IPC connection across both routing positions.
    override fun stop() = Unit
    override fun exit() = Unit
}
