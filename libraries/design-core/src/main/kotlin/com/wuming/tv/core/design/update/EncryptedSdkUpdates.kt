package com.wuming.tv.core.design.update

import com.wuming.tv.core.base.Digests
import java.net.URI

/** Public metadata carries hashes and a key identifier, never the archive password. */
data class EncryptedSdkUpdate(
    val apk: UpdateArtifact,
    override val archiveSha256: String,
    override val archiveSize: Long,
    val apkSize: Long,
    val keyId: String,
) : EncryptedPayload {
    override val payloadSha256 get() = apk.sha256
    override val payloadSize get() = apkSize
    override val entryName get() = EncryptedSdkUpdates.ENTRY_NAME
    override val urls get() = apk.urls
    override val cacheName get() = "sdk-${apk.code}-${apk.sha256}.apk"
}

object EncryptedSdkUpdates {
    const val MAX_ARCHIVE_BYTES = 128L * 1024 * 1024
    const val MAX_APK_BYTES = 128L * 1024 * 1024
    const val ENTRY_NAME = "companion.apk"
    private const val PRIMARY = "3togo/wuming-player"

    fun feeds(channel: String) = EncryptedUpdateMetadata.feeds(channel, "sdk-companion")

    fun select(json: String, channel: String, abi: String, packageName: String,
               installedCode: Long, keyId: String): EncryptedSdkUpdate? {
        val root = UpdateManifest.parseRoot(json)
        val (apk, asset) = UpdateManifest.selectPayload(root, PRIMARY, channel, "engine", abi,
            packageName, installedCode, ".zip") ?: return null
        require(apk.urls.all { URI(it).host == "github.com" }) { "SDK archives require a public GitHub repository" }
        EncryptedUpdateMetadata.key(root, keyId)
        require(asset["entry"]?.asString == ENTRY_NAME) { "Unexpected SDK archive entry" }
        val digest = asset["archiveSha256"]?.asString.orEmpty()
        require(Digests.isSha256Hex(digest)) { "Invalid SDK archive checksum" }
        return EncryptedSdkUpdate(apk, digest, EncryptedUpdateMetadata.size(asset, "archiveSize", MAX_ARCHIVE_BYTES),
            EncryptedUpdateMetadata.size(asset, "apkSize", MAX_APK_BYTES), keyId)
    }

    fun newest(updates: List<EncryptedSdkUpdate>): EncryptedSdkUpdate? {
        val code = updates.maxOfOrNull { it.apk.code } ?: return null
        val newest = updates.filter { it.apk.code == code }
        val first = newest.first()
        require(newest.all { it.archiveSha256 == first.archiveSha256 && it.archiveSize == first.archiveSize &&
            it.apkSize == first.apkSize && it.keyId == first.keyId }) { "SDK update mirrors disagree" }
        return first.copy(apk = requireNotNull(UpdateManifest.newest(newest.map { it.apk })))
    }
}
