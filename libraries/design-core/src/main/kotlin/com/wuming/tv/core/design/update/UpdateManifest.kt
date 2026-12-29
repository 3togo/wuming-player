package com.wuming.tv.core.design.update

import com.google.gson.JsonParser
import com.google.gson.JsonObject
import com.wuming.tv.core.base.Digests
import java.net.URI

/** Shared update selection policy; HTTP, package inspection and installation are platform ports. */
data class UpdateArtifact @JvmOverloads constructor(
    val code: Int, val name: String, val description: String,
    val url: String, val sha256: String, val certificateSha256: String,
    val packageName: String,
    val urls: List<String> = listOf(url),
    val delta: ApkDelta? = null,
)

object UpdateManifest {
    private val PUBLIC_REPOSITORIES = setOf("3togo/wuming-player", "3togo/TV-updates")
    @JvmStatic fun githubMirror(repository: String): String? =
        if (repository in PUBLIC_REPOSITORIES) PUBLIC_REPOSITORIES.first { it != repository } else null

    @JvmStatic fun playerFeedPath(channel: String): String {
        require(channel in setOf("debug", "release", "verification"))
        return "channels/player-$channel.json"
    }

    @JvmStatic fun playerFeeds(repository: String, channel: String): List<String> {
        if (repository.isBlank()) return emptyList()
        val ref = if (channel == "verification") "refs/heads/release/catalog-testing" else "main"
        val path = playerFeedPath(channel)
        return listOfNotNull(
            "https://raw.githubusercontent.com/$repository/$ref/$path",
            githubMirror(repository)?.let { "https://raw.githubusercontent.com/$it/$ref/$path" },
            giteeFeed(repository, channel),
        )
    }

    private const val GITEE_REPOSITORY = "freetogo/TV-updates"

    @JvmStatic
    fun giteeFeed(repository: String, channel: String): String? =
        if (repository == "3togo/wuming-player" && channel == "verification")
            "https://gitee.com/$GITEE_REPOSITORY/raw/catalog-testing/channels/verification.json"
        else null

    @JvmStatic
    fun select(json: String, repository: String, channel: String, mode: String, abi: String,
               packageName: String, installedCode: Long): UpdateArtifact? {
        val root = parseRoot(json)
        return selectPayload(root, repository, channel, mode, abi, packageName, installedCode, ".apk")?.first
    }

    internal fun parseRoot(json: String): JsonObject =
        runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()
            ?: throw IllegalArgumentException("Invalid update manifest JSON")

    internal fun selectPayload(root: JsonObject, repository: String, channel: String, mode: String, abi: String,
                               packageName: String, installedCode: Long, extension: String): Pair<UpdateArtifact, JsonObject>? {
        require(channel == "debug" || channel == "release" ||
            (channel == "verification" && packageName.endsWith(".verification")))
        require(root["schema"]?.asInt == 1 && root["channel"]?.asString == channel)
        val code = root["code"]?.asBigDecimal?.intValueExact() ?: throw IllegalArgumentException("Missing version code")
        require(code > 0) { "Invalid update version: $code" }
        if (code <= installedCode) return null
        val artifacts = root["artifacts"]?.asJsonArray ?: throw IllegalArgumentException("Missing artifacts array")
        val asset = artifacts.mapNotNull { runCatching { it.asJsonObject }.getOrNull() }.singleOrNull {
            it["mode"]?.asString == mode && it["abi"]?.asString == abi &&
                it["packageName"]?.asString == packageName
        } ?: throw IllegalArgumentException("No matching artifact for mode=$mode abi=$abi")
        val urls = validatedUrls(asset, repository, channel, extension)
        val url = urls.first()
        val digest = asset["sha256"]?.asString ?: throw IllegalArgumentException("Missing sha256")
        val certificate = asset["certificateSha256"]?.asString ?: throw IllegalArgumentException("Missing certificateSha256")
        require(Digests.isSha256Hex(digest) && Digests.isSha256Hex(certificate))
        return UpdateArtifact(code, root["name"]?.asString ?: "", root["desc"]?.asString ?: "",
            url, digest, certificate, packageName, urls,
            if (extension == ".apk") ApkDelta.parse(asset, repository, channel) else null) to asset
    }

    /** Results are supplied in response order. A lagging mirror must not mask a newer build. */
    @JvmStatic
    fun newest(artifacts: List<UpdateArtifact>, preferredHost: String = ""): UpdateArtifact? {
        val code = artifacts.maxOfOrNull { it.code } ?: return null
        val newest = artifacts.filter { it.code == code }
        val first = newest.first()
        require(newest.all { it.sha256 == first.sha256 && it.certificateSha256 == first.certificateSha256 &&
            it.packageName == first.packageName }) { "Update mirrors disagree about version $code" }
        val urls = newest.flatMap { it.urls }.distinct().sortedBy { if (URI(it).host == preferredHost) 0 else 1 }
        val patches = newest.mapNotNull { it.delta }
        val delta = patches.firstOrNull()?.let { selected ->
            if (patches.any { it.copy(urls = selected.urls) != selected }) null
            else selected.copy(urls = patches.flatMap { it.urls }.distinct()
                .sortedBy { if (URI(it).host == preferredHost) 0 else 1 })
        }
        return first.copy(url = urls.first(), urls = urls, delta = delta)
    }

    internal fun validatedUrls(asset: JsonObject, repository: String, channel: String, extension: String): List<String> {
        val url = asset["url"]?.asString ?: throw IllegalArgumentException("Missing artifact URL")
        val urls = (listOf(url) + (asset["mirrors"]?.asJsonArray?.map { it.asString } ?: emptyList())).distinct()
        require(urls.size <= if (extension == ".apk") 3 else 2) { "Too many update mirrors" }
        urls.forEach { validateUrl(it, repository, channel, extension) }
        return urls
    }

    private fun validateUrl(url: String, repository: String, channel: String, extension: String) {
        val uri = URI(url)
        val trustedRepository = when (uri.host) {
            "github.com" -> {
                val ownerAndRepo = uri.rawPath.split('/').drop(1).take(2).joinToString("/")
                if (ownerAndRepo == repository ||
                    (repository in PUBLIC_REPOSITORIES && ownerAndRepo in PUBLIC_REPOSITORIES)) ownerAndRepo else null
            }
            "gitee.com" -> if (repository == "3togo/TV-updates" || giteeFeed(repository, channel) != null)
                GITEE_REPOSITORY else null
            else -> null
        }
        require(trustedRepository != null && uri.scheme == "https" && uri.port == -1 &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath.startsWith("/$trustedRepository/releases/download/") &&
            uri.rawPath.endsWith(extension) && !uri.rawPath.contains("..") && !uri.rawPath.contains('%')) {
            "Untrusted update download URL: $url"
        }
    }

}
