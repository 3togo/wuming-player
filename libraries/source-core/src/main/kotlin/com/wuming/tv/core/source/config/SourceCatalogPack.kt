package com.wuming.tv.core.source.config

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.Strictness
import com.wuming.tv.core.base.Digests
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI

/** A catalog update is data only. Directories, provider code and player settings are outside the format. */
class SourceCatalogPack private constructor(
    private val root: JsonObject,
    val version: String,
    val links: List<OfflineLinkGroup>,
    val playlistPath: String,
    val playlistText: String,
) {
    /** A move is explicit. Labels alone cannot distinguish two independent sources. */
    data class Move(val kind: String, val name: String, val previousUrl: String, val url: String) {
        val fingerprint: String get() = Digests.sha256Hex(
            JsonArray().apply { add(kind); add(name); add(previousUrl); add(url) }.toString().toByteArray()
        )
    }

    val moves: List<Move> = kinds.flatMap { kind ->
        val rows = root.depot().rows(kind)
        val moves = rows.mapNotNull { element ->
            val row = element.asJsonObject
            if (!row.has("previousUrl")) return@mapNotNull null
            val old = row.string("previousUrl")
            val current = row.string("url")
            require(old != current && listOf(old, current).all {
                isHttp(it) && it.startsWith("https://") && URI(it).rawQuery == null && URI(it).rawFragment == null
            }) { "Invalid catalog move." }
            Move(kind, row.string("name"), old, current)
        }
        require(moves.distinctBy { it.previousUrl }.size == moves.size) { "Ambiguous catalog move." }
        moves
    }

    fun mergeDepot(existing: JsonObject, hiddenDefaults: JsonObject? = null): JsonObject = existing.deepCopy().apply {
        for (kind in kinds) {
            val hidden = hiddenDefaults?.rows(kind)?.mapNotNull(::url)?.toSet().orEmpty()
            val existingRows = rows(kind)
            val filtered = JsonArray().apply { existingRows.forEach { if (url(it) !in hidden) add(it) } }
            val merged = mergeRows(filtered, root.depot().rows(kind), false, ::url)
            val retired = moves.filter { it.kind == kind }.associateBy { it.previousUrl }
            if (retired.isNotEmpty()) merged.iterator().apply {
                while (hasNext()) {
                    val row = next()
                    val move = retired[url(row)] ?: continue
                    if (row.asJsonObject.get("name")?.asString == move.name) remove()
                }
            }
            add(kind, merged)
        }
    }

    internal fun append(incoming: SourceCatalogPack, updateMatches: Boolean): ByteArray? {
        val merged = root.deepCopy()
        for (kind in kinds) {
            val newRows = incoming.root.depot().rows(kind).deepCopy()
            if (kind == "live" && playlistPath != incoming.playlistPath) {
                newRows.filter { url(it) == "assets://${incoming.playlistPath}" }.forEach {
                    it.asJsonObject.addProperty("url", "assets://$playlistPath")
                }
            }
            merged.depot().add(kind, mergeRows(root.depot().rows(kind), newRows, updateMatches, ::url))
        }
        appendLinks(merged.getAsJsonObject("links").rows("groups"),
            incoming.root.getAsJsonObject("links").rows("groups"), updateMatches)

        val currentChannels = channels(playlistText)
        val combined = currentChannels.toMutableList()
        val offsets = mutableMapOf<String, Int>()
        currentChannels.forEachIndexed { index, channel -> offsets.putIfAbsent(channel[1], index) }
        for (channel in channels(incoming.playlistText)) {
            val index = offsets[channel[1]]
            if (index == null) {
                offsets[channel[1]] = combined.size
                combined.add(channel)
            } else if (updateMatches) {
                combined[index] = channel
            }
        }
        if (combined != currentChannels) {
            val header = playlistLines(playlistText).first()
            val text = (listOf(header) + combined.flatten()).joinToString("\n")
            merged.getAsJsonObject("playlist").addProperty("text", text)
        }
        if (merged == root) return null
        val bytes = merged.toString().toByteArray(Charsets.UTF_8)
        return read(bytes.inputStream()).first
    }

    private fun appendLinks(groups: JsonArray, incoming: JsonArray, updateMatches: Boolean) {
        val buckets = mutableMapOf<Pair<String, String>, JsonArray>()
        val entries = mutableMapOf<Pair<String, String>, Pair<JsonArray, Int>>()
        for (value in groups) {
            val group = value.asJsonObject
            val kind = group.get("kind").asString
            val rows = group.rows("entries")
            buckets.putIfAbsent(kind to group.linkGroupName(), rows)
            rows.forEachIndexed { index, row ->
                entries.putIfAbsent(kind to requireNotNull(url(row)).trim(), rows to index)
            }
        }
        for (value in incoming) {
            val group = value.asJsonObject
            val kind = group.get("kind").asString
            for (row in group.rows("entries")) {
                val identity = kind to requireNotNull(url(row)).trim()
                val match = entries[identity]
                if (match == null) {
                    val rows = buckets.getOrPut(kind to group.linkGroupName()) {
                        JsonArray().also { newRows ->
                            groups.add(group.deepCopy().apply { add("entries", newRows) })
                        }
                    }
                    entries[identity] = rows to rows.size()
                    rows.add(row.deepCopy())
                } else if (updateMatches) {
                    match.first.set(match.second, row.deepCopy())
                }
            }
        }
    }

    companion object {
        const val MIME_TYPE = "application/vnd.wuming.source-catalog+json"
        const val MAX_BYTES = 512 * 1024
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
            val lines = playlistLines(text)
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
            return bytes to SourceCatalogPack(root, Digests.sha256Hex(bytes).take(12), links, path, text)
        }

        private fun playlistLines(text: String): List<String> =
            text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()

        private fun channels(text: String): List<List<String>> = playlistLines(text).drop(1).chunked(2)

        private fun JsonObject.depot(): JsonObject = getAsJsonObject("depot")

        private fun JsonObject.rows(key: String): JsonArray =
            get(key)?.takeIf(JsonElement::isJsonArray)?.asJsonArray ?: JsonArray()

        private fun JsonObject.linkGroupName(): String =
            get("name")?.takeIf(JsonElement::isJsonPrimitive)?.asString?.trim().orEmpty()

        private fun url(row: JsonElement): String? = row.takeIf(JsonElement::isJsonObject)?.asJsonObject?.get("url")
            ?.takeIf(JsonElement::isJsonPrimitive)?.asString

        private fun mergeRows(existing: JsonArray, incoming: JsonArray, updateMatches: Boolean,
                              key: (JsonElement) -> String?): JsonArray = existing.deepCopy().apply {
            val offsets = mutableMapOf<String, Int>()
            forEachIndexed { index, row -> key(row)?.let { offsets.putIfAbsent(it, index) } }
            for (row in incoming) {
                val identity = key(row) ?: continue
                val index = offsets[identity]
                if (index == null) {
                    offsets[identity] = size()
                    add(row.deepCopy())
                } else if (updateMatches) {
                    set(index, row.deepCopy())
                }
            }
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
