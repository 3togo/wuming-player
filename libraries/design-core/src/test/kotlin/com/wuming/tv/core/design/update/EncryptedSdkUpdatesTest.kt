package com.wuming.tv.core.design.update

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class EncryptedSdkUpdatesTest {
    private val pkg = "com.wuming.android.privateengines.verification"
    private fun manifest() = """{"schema":1,"channel":"verification","code":2,"keyId":"fixture-key",
        "artifacts":[{"mode":"engine","abi":"armeabi_v7a","packageName":"$pkg",
        "url":"https://github.com/3togo/wuming-player/releases/download/v/sdk.zip",
        "mirrors":["https://github.com/3togo/TV-updates/releases/download/v/sdk.zip"],
        "sha256":"${"a".repeat(64)}","certificateSha256":"${"b".repeat(64)}",
        "archiveSha256":"${"c".repeat(64)}","archiveSize":100,"apkSize":80,"entry":"companion.apk"}]}"""
    private fun select(json: String = manifest(), installed: Long = 1, key: String = "fixture-key") =
        EncryptedSdkUpdates.select(json, "verification", "armeabi_v7a", pkg, installed, key)

    @Test fun selectsBothPublicMirrorsAndTheInstalledCompanionIdentity() {
        val update = select()!!
        assertEquals(2, update.apk.code); assertEquals(2, update.apk.urls.size)
        assertEquals(100L, update.archiveSize); assertEquals(80L, update.apkSize)
        assertNull(select(installed = 2))
        assertEquals(2, EncryptedSdkUpdates.feeds("verification").size)
        assertThrows(IllegalArgumentException::class.java) { select(key = "different-key") }
        assertThrows(IllegalArgumentException::class.java) { select(manifest().replace(pkg, "another.package.verification")) }
    }
    @Test fun rejectsUntrustedLocationsAndAmbiguousVariants() {
        for (change in listOf(manifest().replace("3togo/TV-updates", "other/repo"),
            manifest().replace("sdk.zip", "sdk.apk"), manifest().replace("companion.apk", "../companion.apk"))) {
            assertThrows(IllegalArgumentException::class.java) { select(change) }
        }
        val root = JsonParser.parseString(manifest()).asJsonObject
        root.getAsJsonArray("artifacts").add(root.getAsJsonArray("artifacts")[0].deepCopy())
        assertThrows(IllegalArgumentException::class.java) { select(root.toString()) }
    }
    @Test fun byteLimitsRejectFractionsOverflowAndNegativeValues() {
        for (name in listOf("archiveSize", "apkSize")) for (value in listOf("0", "-1", "1.5", "134217729", "99999999999999999999999")) {
            val root = JsonParser.parseString(manifest()).asJsonObject
            root.getAsJsonArray("artifacts")[0].asJsonObject.add(name, JsonParser.parseString(value))
            assertThrows(RuntimeException::class.java) { select(root.toString()) }
        }
        assertThrows(ArithmeticException::class.java) { select(manifest().replace("\"code\":2", "\"code\":2.5")) }
    }
    @Test fun mirrorsMustAgreeOnBothTheArchiveAndDecryptedApk() {
        val update = select()!!
        assertEquals(update, EncryptedSdkUpdates.newest(listOf(update, update)))
        for (different in listOf(update.copy(archiveSha256 = "d".repeat(64)), update.copy(apkSize = 70),
            update.copy(apk = update.apk.copy(sha256 = "d".repeat(64))))) {
            assertThrows(IllegalArgumentException::class.java) { EncryptedSdkUpdates.newest(listOf(update, different)) }
        }
        assertEquals(update, EncryptedSdkUpdates.newest(listOf(update, update.copy(apk = update.apk.copy(code = 1)))))
    }
}
