package com.wuming.tv.core.design.update

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class UpdateManifestTest {
    private fun manifest(): String = """{
      "schema":1,"channel":"debug","code":642,"name":"testing","desc":"Testing build",
      "artifacts":[{"mode":"mobile","abi":"arm64_v8a","packageName":"com.wuming.android.tv",
      "url":"https://github.com/3togo/TV-updates/releases/download/testing-642-debug/mobile.apk",
      "sha256":"${"a".repeat(64)}","certificateSha256":"${"b".repeat(64)}"}]}"""

    private fun select(json: String = manifest(), channel: String = "debug", abi: String = "arm64_v8a",
                       pkg: String = "com.wuming.android.tv", code: Long = 641) =
        UpdateManifest.select(json, "3togo/TV-updates", channel, "mobile", abi, pkg, code)

    @Test fun selectsNewerMatchingArtifactAndRejectsDowngrades() {
        assertEquals(642, select()!!.code)
        assertNull(select(code = 642))
        assertNull(select(code = 643))
    }

    @Test fun brokenDeltaNeverDisablesFullDownload() {
        val patch = """{"format":1,"size":123,"baseSha256":"${"c".repeat(64)}","sha256":"${"d".repeat(64)}",
            "url":"https://github.com/3togo/TV-updates/releases/download/test/player.wmd"}"""
        val json = manifest().replace(""""mode":""", """"size":456,"delta":$patch,"mode":""")
        val valid = select(json)!!
        assertEquals(123L, valid.delta!!.size)
        for (bad in listOf(json.replace("123", "456"), json.replace("123", "1.5"),
            json.replace("player.wmd", "../player.wmd"), json.replace("player.wmd", "player.apk"),
            json.replace("format", "unsupported"), json.replace("c".repeat(64), "unknown"))) {
            assertEquals(valid.copy(delta = null), select(bad))
        }
        assertEquals(valid, UpdateManifest.newest(listOf(valid.copy(delta = null), valid)))
        assertNull(UpdateManifest.newest(listOf(valid, valid.copy(delta = valid.delta!!.copy(size = 124))))!!.delta)
    }

    @Test fun acceptsProjectGiteeMirror() {
        val mirrored = manifest().replace("github.com/3togo", "gitee.com/freetogo")
        assertEquals(642, select(mirrored)!!.code)
        assertNull(select(mirrored, code = 650))
    }

    @Test fun ignoresStaleFeedBeforeInspectingDownloads() {
        val stale = manifest().replace("github.com/3togo", "obsolete.example/old")
        assertNull(select(stale, code = 642))
        assertNull(select(stale, code = 650))
    }

    @Test fun requiresMatchingChannelAbiAndPackage() {
        assertThrows(IllegalArgumentException::class.java) { select(channel = "release") }
        assertThrows(IllegalArgumentException::class.java) { select(abi = "armeabi_v7a") }
        assertThrows(IllegalArgumentException::class.java) { select(pkg = "com.wuming.android.tv.verification") }
        assertThrows(IllegalArgumentException::class.java) { select(channel = "verification") }
    }

    @Test fun verificationFeedRequiresTheVerificationPackage() {
        val pkg = "com.wuming.android.tv.verification"
        val json = JsonParser.parseString(manifest()).asJsonObject.apply {
            addProperty("channel", "verification")
            getAsJsonArray("artifacts")[0].asJsonObject.addProperty("packageName", pkg)
        }.toString()
        assertEquals(pkg, select(json, channel = "verification", pkg = pkg)!!.packageName)
        assertNull(select(json, channel = "verification", pkg = pkg, code = 642))
        assertThrows(IllegalArgumentException::class.java) { select(json, channel = "verification") }
        assertThrows(IllegalArgumentException::class.java) { select(json, channel = "release", pkg = pkg) }
    }

    @Test fun publicVerificationAcceptsTheConfiguredGiteeMirror() {
        val repository = "3togo/wuming-player"
        val pkg = "com.wuming.android.tv.publicedition.verification"
        val github = "https://github.com/$repository/releases/download/v664/mobile.apk"
        val gitee = "https://gitee.com/freetogo/TV-updates/releases/download/v664/mobile.apk"
        val root = JsonParser.parseString(manifest()).asJsonObject
        val asset = root.getAsJsonArray("artifacts")[0].asJsonObject
        asset.addProperty("packageName", pkg)
        asset.addProperty("url", github)
        val mirrors = com.google.gson.JsonArray()
        mirrors.add(gitee)
        asset.add("mirrors", mirrors)
        root.addProperty("channel", "verification")
        fun select(channel: String) = UpdateManifest.select(
            root.toString(), repository, channel, "mobile", "arm64_v8a", pkg, 1
        )

        assertEquals(listOf(github, gitee), select("verification")!!.urls)
        assertEquals("https://gitee.com/freetogo/TV-updates/raw/catalog-testing/channels/verification.json",
            UpdateManifest.giteeFeed(repository, "verification"))
        mirrors.set(0, com.google.gson.JsonPrimitive(gitee.replace("freetogo", "other")))
        assertThrows(IllegalArgumentException::class.java) { select("verification") }
        mirrors.set(0, com.google.gson.JsonPrimitive(gitee))
        root.addProperty("channel", "release")
        assertThrows(IllegalArgumentException::class.java) { select("release") }
        assertNull(UpdateManifest.giteeFeed(repository, "release"))
    }

    @Test fun rejectsUntrustedDownloadsAndMalformedDigests() {
        for (url in listOf("http://github.com/3togo/TV-updates/releases/download/v/a.apk",
            "https://github.com/other/repo/releases/download/v/a.apk",
            "https://gitee.com/other/repo/releases/download/v/a.apk",
            "https://gitee.com/freetogo/TV-updates-evil/releases/download/v/a.apk",
            "https://gitee.com/freetogo/TV-updates/releases/download/../a.apk",
            "https://github.com.evil.test/3togo/TV-updates/releases/download/v/a.apk",
            "https://github.com/3togo/TV-updates/releases/download/../a.apk")) {
            val root = JsonParser.parseString(manifest()).asJsonObject
            root["artifacts"].asJsonArray[0].asJsonObject.addProperty("url", url)
            assertThrows(IllegalArgumentException::class.java) { select(root.toString()) }
        }
        assertThrows(IllegalArgumentException::class.java) { select(manifest().replace("a".repeat(64), "invalid")) }
    }

    @Test fun rejectsDuplicateMatchingArtifacts() {
        val root = JsonParser.parseString(manifest()).asJsonObject
        root["artifacts"].asJsonArray.add(root["artifacts"].asJsonArray[0].deepCopy())
        assertThrows(IllegalArgumentException::class.java) { select(root.toString()) }
    }

    @Test fun choosesNewestEvenWhenStaleMirrorRespondsFirst() {
        val old = select()!!
        val newer = old.copy(code = 643)
        assertEquals(643, UpdateManifest.newest(listOf(old, newer))!!.code)
        assertNull(UpdateManifest.newest(emptyList()))
    }

    @Test fun mergesIdenticalMirrorsAndRemembersSuccessfulHost() {
        val github = select()!!
        val gitee = select(manifest().replace("github.com/3togo", "gitee.com/freetogo"))!!
        val merged = UpdateManifest.newest(listOf(github, gitee), "gitee.com")!!
        assertEquals(gitee.url, merged.url)
        assertEquals(listOf(gitee.url, github.url), merged.urls)
    }

    @Test fun rejectsConflictingSameVersionMirrors() {
        val first = select()!!
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManifest.newest(listOf(first, first.copy(sha256 = "c".repeat(64))))
        }
    }

    @Test fun rejectsInvalidJson() {
        assertThrows(IllegalArgumentException::class.java) { select("{not json") }
        assertThrows(IllegalArgumentException::class.java) { select("[]") }
        assertThrows(IllegalArgumentException::class.java) { select("null") }
        assertThrows(IllegalArgumentException::class.java) { select("") }
    }

    @Test fun handlesMissingFieldsGracefully() {
        val noCode = JsonParser.parseString(manifest()).asJsonObject.apply { remove("code") }
        assertThrows(IllegalArgumentException::class.java) { select(noCode.toString()) }

        val noArtifacts = JsonParser.parseString(manifest()).asJsonObject
        noArtifacts.add("artifacts", com.google.gson.JsonArray())
        assertThrows(IllegalArgumentException::class.java) { select(noArtifacts.toString()) }

        val noUrl = JsonParser.parseString(manifest()).asJsonObject
        noUrl["artifacts"].asJsonArray[0].asJsonObject.remove("url")
        assertThrows(IllegalArgumentException::class.java) { select(noUrl.toString()) }

        val noSha256 = JsonParser.parseString(manifest()).asJsonObject
        noSha256["artifacts"].asJsonArray[0].asJsonObject.remove("sha256")
        assertThrows(IllegalArgumentException::class.java) { select(noSha256.toString()) }
    }

    @Test fun handlesNonObjectArtifactsGracefully() {
        val root = JsonParser.parseString(manifest()).asJsonObject
        root["artifacts"].asJsonArray[0] = JsonParser.parseString("\"not-an-object\"")
        assertThrows(IllegalArgumentException::class.java) { select(root.toString()) }
    }

    @Test fun defaultsNameAndDescToEmptyWhenAbsent() {
        val root = JsonParser.parseString(manifest()).asJsonObject
        root.remove("name")
        root.remove("desc")
        val artifact = select(root.toString())!!
        assertEquals("", artifact.name)
        assertEquals("", artifact.description)
    }

    @Test fun validatesEveryFallbackUrlAndRetainsLegacyManifests() {
        val root = JsonParser.parseString(manifest()).asJsonObject
        val asset = root["artifacts"].asJsonArray[0].asJsonObject
        val mirrors = com.google.gson.JsonArray()
        mirrors.add("https://gitee.com/freetogo/TV-updates/releases/download/testing-642-debug/mobile.apk")
        asset.add("mirrors", mirrors)
        assertEquals(2, select(root.toString())!!.urls.size)
        mirrors.add("https://evil.example/malware.apk")
        assertThrows(IllegalArgumentException::class.java) { select(root.toString()) }
        assertEquals(1, select()!!.urls.size)
    }

    @Test fun privatePlayerCanUseBothGitHubRepositoriesAndGitee() {
        val root = JsonParser.parseString(manifest()).asJsonObject
        val asset = root["artifacts"].asJsonArray[0].asJsonObject
        val pkg = "com.wuming.android.tv.privateedition.verification"
        root.addProperty("channel", "verification")
        asset.addProperty("packageName", pkg)
        val first = "https://github.com/3togo/wuming-player/releases/download/v674/mobile.apk"
        val second = "https://github.com/3togo/TV-updates/releases/download/v674/mobile.apk"
        val gitee = "https://gitee.com/freetogo/TV-updates/releases/download/v674/mobile.apk"
        asset.addProperty("url", first)
        val mirrors = com.google.gson.JsonArray().apply { add(second); add(gitee) }
        asset.add("mirrors", mirrors)
        fun selectPrivate() = UpdateManifest.select(root.toString(), "3togo/wuming-player",
            "verification", "mobile", "arm64_v8a", pkg, 673)
        root.addProperty("code", 674)
        val selected = selectPrivate()!!
        assertEquals(listOf(first, second, gitee), selected.urls)
        val prefersGitee = UpdateManifest.newest(listOf(selected), "gitee.com")!!
        assertEquals(listOf(gitee, first, second), prefersGitee.urls)
        assertEquals(listOf(first, second, gitee), UpdateManifest.newest(listOf(prefersGitee), "github.com")!!.urls)
        mirrors.add("https://github.com/3togo/TV-updates/releases/download/v674/other.apk")
        assertThrows(IllegalArgumentException::class.java) { selectPrivate() }
    }

    @Test fun onePublicFeedSelectsTheInstalledIdentityWithoutCrossInstalling() {
        val root = JsonParser.parseString(manifest()).asJsonObject
        val publicPackage = "com.wuming.android.tv.publicedition.verification"
        val legacyPackage = "com.wuming.android.tv.privateedition.verification"
        root.addProperty("channel", "verification")
        val assets = root.getAsJsonArray("artifacts")
        val first = assets[0].asJsonObject
        first.addProperty("packageName", publicPackage)
        first.addProperty("url", "https://github.com/3togo/wuming-player/releases/download/v/a.apk")
        val second = first.deepCopy()
        second.addProperty("packageName", legacyPackage)
        second.addProperty("url", "https://github.com/3togo/TV-updates/releases/download/v/private-identity.apk")
        second.addProperty("sha256", "c".repeat(64))
        assets.add(second)
        fun choose(pkg: String) = UpdateManifest.select(root.toString(), "3togo/wuming-player",
            "verification", "mobile", "arm64_v8a", pkg, 1)
        assertEquals("a".repeat(64), choose(publicPackage)!!.sha256)
        assertEquals("c".repeat(64), choose(legacyPackage)!!.sha256)
        assertThrows(IllegalArgumentException::class.java) { choose("com.other.player.verification") }
        assets.add(second.deepCopy())
        assertThrows(IllegalArgumentException::class.java) { choose(legacyPackage) }
        assertNotNull(choose(publicPackage))
    }

    @Test fun publicRepositoryPairDoesNotAuthorizeUnrelatedRepositories() {
        assertEquals("3togo/TV-updates", UpdateManifest.githubMirror("3togo/wuming-player"))
        assertEquals("3togo/wuming-player", UpdateManifest.githubMirror("3togo/TV-updates"))
        assertNull(UpdateManifest.githubMirror("another/repo"))
        val json = manifest().replace("3togo/TV-updates", "3togo/wuming-player")
        assertNotNull(select(json))
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManifest.select(json, "another/repo", "debug", "mobile", "arm64_v8a", "com.wuming.android.tv", 1)
        }
    }
    @Test fun identityAwarePlayersUseSeparateFeedPathsFromOlderInstallations() {
        for (channel in listOf("debug", "release", "verification")) {
            assertEquals("channels/player-$channel.json", UpdateManifest.playerFeedPath(channel))
        }
        assertThrows(IllegalArgumentException::class.java) { UpdateManifest.playerFeedPath("../release") }
    }
    @Test fun encryptedFeedsUseMainForBothRepositories() {
        for (channel in listOf("verification", "release", "debug")) {
            fun expected(kind: String) = listOf("wuming-player", "TV-updates").map {
                "https://raw.githubusercontent.com/3togo/$it/main/channels/$kind-$channel.json"
            }
            assertEquals(expected("sdk-companion"), EncryptedSdkUpdates.feeds(channel))
            assertEquals(expected("source-catalog"), EncryptedCatalogUpdates.feeds(channel))
        }
    }

    @Test fun bothPublicRepositoriesAndTheExistingGiteeFallbackRemainAvailable() {
        val feeds = UpdateManifest.playerFeeds("3togo/wuming-player", "verification")
        assertEquals(listOf(
            "https://raw.githubusercontent.com/3togo/wuming-player/main/channels/player-verification.json",
            "https://raw.githubusercontent.com/3togo/TV-updates/main/channels/player-verification.json",
            "https://gitee.com/freetogo/TV-updates/raw/catalog-testing/channels/verification.json"), feeds)
        assertEquals(2, UpdateManifest.playerFeeds("3togo/wuming-player", "release").size)
        assertTrue(UpdateManifest.playerFeeds("", "verification").isEmpty())
    }
}
