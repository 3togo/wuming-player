package com.wuming.tv.core.design.update

import com.google.gson.JsonObject
import com.wuming.tv.core.base.Digests
import java.net.URI

sealed interface EncryptedPayload {
    val archiveSha256: String
    val archiveSize: Long
    val payloadSha256: String
    val payloadSize: Long
    val entryName: String
    val urls: List<String>
    val cacheName: String
}

data class EncryptedCatalogUpdate(
    val code: Long,
    override val archiveSha256: String,
    override val archiveSize: Long,
    override val payloadSha256: String,
    override val payloadSize: Long,
    override val urls: List<String>,
    val keyId: String,
) : EncryptedPayload {
    override val entryName get() = "catalog.json"
    override val cacheName get() = EncryptedCatalogUpdates.fileName(payloadSha256)
}

object EncryptedCatalogUpdates {
    fun fileName(sha256: String): String {
        require(Digests.isSha256Hex(sha256))
        return "catalog-$sha256.json"
    }
    fun feeds(channel: String) = EncryptedUpdateMetadata.feeds(channel, "source-catalog")
    fun select(json: String, channel: String, installedCode: Long, keyId: String, maximumBytes: Long): EncryptedCatalogUpdate? {
        return select(UpdateManifest.parseRoot(json), channel, installedCode, keyId, maximumBytes)
    }

    /** Saving ciphertext does not require a companion or authorize decryption. */
    internal fun archive(json: String, channel: String, maximumBytes: Long): EncryptedCatalogUpdate {
        val root = UpdateManifest.parseRoot(json)
        return requireNotNull(select(root, channel, 0, root["keyId"]?.asString.orEmpty(), maximumBytes))
    }

    private fun select(root: JsonObject, channel: String, installedCode: Long, keyId: String, maximumBytes: Long): EncryptedCatalogUpdate? {
        require(root["schema"]?.asInt == 1 && root["channel"]?.asString == channel)
        val code = requireNotNull(root["code"]).asBigDecimal.longValueExact()
        require(code > 0)
        if (code <= installedCode) return null
        EncryptedUpdateMetadata.key(root, keyId)
        require(root["entry"]?.asString == "catalog.json") { "Unexpected catalog archive entry" }
        val urls = UpdateManifest.validatedUrls(root, "3togo/wuming-player", channel, ".zip")
        require(urls.all { URI(it).host == "github.com" })
        val archive = root["archiveSha256"]?.asString.orEmpty()
        val payload = root["sha256"]?.asString.orEmpty()
        require(Digests.isSha256Hex(archive) && Digests.isSha256Hex(payload))
        require(maximumBytes in 1..EncryptedSdkUpdates.MAX_APK_BYTES)
        return EncryptedCatalogUpdate(code, archive,
            EncryptedUpdateMetadata.size(root, "archiveSize", EncryptedSdkUpdates.MAX_ARCHIVE_BYTES), payload,
            EncryptedUpdateMetadata.size(root, "size", maximumBytes), urls, keyId)
    }
    fun newest(updates: List<EncryptedCatalogUpdate>): EncryptedCatalogUpdate? {
        val code = updates.maxOfOrNull { it.code } ?: return null
        val matching = updates.filter { it.code == code }
        val first = matching.first()
        require(matching.all { it.copy(urls = first.urls) == first }) { "Catalog mirrors disagree" }
        return first.copy(urls = matching.flatMap { it.urls }.distinct())
    }
}

internal object EncryptedUpdateMetadata {
    fun feeds(channel: String, kind: String): List<String> {
        UpdateManifest.playerFeedPath(channel)
        val ref = if (channel == "verification") "refs/heads/release/catalog-testing" else "main"
        return listOf("3togo/wuming-player", requireNotNull(UpdateManifest.githubMirror("3togo/wuming-player"))).map {
            "https://raw.githubusercontent.com/$it/$ref/channels/$kind-$channel.json"
        }
    }
    fun key(root: JsonObject, expected: String) {
        require(expected.matches(Regex("[A-Za-z0-9-]{1,64}")) && root["keyId"]?.asString == expected) {
            "Install a matching private companion bootstrap before updating"
        }
    }
    fun size(root: JsonObject, name: String, maximum: Long): Long {
        val value = requireNotNull(root[name]) { "Missing $name" }
        require(value.isJsonPrimitive && value.asJsonPrimitive.isNumber) { "Invalid $name" }
        return value.asBigDecimal.longValueExact().also { require(it in 1..maximum) { "Invalid $name" } }
    }
}
