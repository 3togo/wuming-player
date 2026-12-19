package com.wuming.tv.core.source.config

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.Strictness
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI

/** A catalog update is data only. Directories, provider code and player settings are outside the format. */
class SourceCatalogPack private constructor(
    private val depot: JsonObject,
    val links: List<OfflineLinkGroup>,
    val playlistPath: String,
    val playlistText: String,
) {
    fun mergeDepot(existing: JsonObject): JsonObject = existing.deepCopy().apply {
        for (kind in kinds) {
            val rows = get(kind)?.takeIf(JsonElement::isJsonArray)?.asJsonArray ?: JsonArray()
            val urls = rows.mapNotNull { row -> row.takeIf(JsonElement::isJsonObject)?.asJsonObject?.get("url")
                ?.takeIf(JsonElement::isJsonPrimitive)?.asString }.toMutableSet()
            for (source in depot.getAsJsonArray(kind)) {
                if (urls.add(source.asJsonObject.get("url").asString)) rows.add(source.deepCopy())
            }
            add(kind, rows)
        }
    }

    companion object {
        const val MIME_TYPE = "application/vnd.wuming.source-catalog+json"
        private const val MAX_BYTES = 512 * 1024
        private val kinds = listOf("vod", "live")
        private val playlistFile = Regex("live/[a-z0-9_-]+\\.m3u8")
        private val gson = GsonBuilder().setStrictness(Strictness.STRICT).create()

        fun read(input: InputStream): Pair<ByteArray, SourceCatalogPack> {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (output.size() <= MAX_BYTES) {
                val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES + 1 - output.size()))
                if (count < 0) break
                output.write(buffer, 0, count)
            }
            val bytes = output.toByteArray()
            require(bytes.isNotEmpty() && bytes.size <= MAX_BYTES) { "Invalid catalog size." }
            val root = gson.fromJson(Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString(), JsonObject::class.java)
            require(root.keySet() == setOf("format", "depot", "links", "playlist") && root.get("format").toString() == "1") {
                "Unsupported source catalog format."
            }
            val playlist = root.getAsJsonObject("playlist")
            val path = playlist.string("path")
            val text = playlist.string("text")
            require(playlist.keySet() == setOf("path", "text") && path.matches(playlistFile)) { "Invalid catalog playlist path." }
            val lines = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
            val channels = lines.drop(1).chunked(2)
            val header = lines.firstOrNull()?.substringBefore(' ')
            require(header == "#EXTM3U" && channels.isNotEmpty() && channels.all {
                it.size == 2 && it[0].startsWith("#EXTINF:") && isHttp(it[1])
            }) { "Invalid catalog playlist." }

            val depot = root.getAsJsonObject("depot")
            require(depot.keySet() == kinds.toSet()) { "Invalid catalog depot." }
            var referencesPlaylist = false
            for (kind in kinds) for (value in depot.getAsJsonArray(kind)) {
                val row = value.asJsonObject
                val url = row.string("url")
                require(row.string("name").isNotBlank()) { "Missing catalog source name." }
                if (kind == "live" && url == "assets://$path") referencesPlaylist = true
                else require(isHttp(url)) { "Invalid catalog source URL." }
            }
            require(referencesPlaylist) { "Missing catalog playlist source." }

            val catalog = root.getAsJsonObject("links")
            val links = OfflineLinkCatalog.parse(catalog.toString().toByteArray(Charsets.UTF_8))
            val groups = catalog.getAsJsonArray("groups")
            require(links.isNotEmpty() && groups.size() == links.size && groups.zip(links).all { (raw, parsed) ->
                raw.asJsonObject.getAsJsonArray("entries").size() == parsed.entries.size
            }) { "Invalid offline catalog links." }
            return bytes to SourceCatalogPack(depot, links, path, text)
        }

        private fun JsonObject.string(key: String): String {
            val value = get(key)
            require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString) { "Invalid catalog field." }
            return value.asString
        }

        private fun isHttp(value: String): Boolean = runCatching {
            val uri = URI(value)
            // URI.host is null for valid internationalized names used by existing catalogs.
            uri.scheme in setOf("https", "http") && uri.rawAuthority?.contains('@') == false &&
                uri.toURL().host.isNotBlank()
        }.getOrDefault(false)
    }
}
