package com.wuming.android.tv.cloud.opendrive

import android.content.Context
import android.content.SharedPreferences
import com.wuming.android.tv.App
import com.wuming.android.tv.bean.Drive
import com.wuming.android.tv.bean.DriveType
import com.wuming.android.tv.db.AppDatabase
import com.wuming.android.tv.db.DataCache
import com.github.catvod.net.PersistentCookieJar
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.wuming.tv.core.cloud.AiDramaQrBackup
import com.wuming.tv.core.cloud.CredentialBackupScope
import java.util.LinkedHashMap

internal object AccountCredentialBackupState {

    private val GSON = Gson()
    private const val COOKIES = "cookies"
    private const val CONNECTORS = "connectors"
    private const val AI_DRAMA_COOKIE = "quark_ck"
    private const val AI_DRAMA_TICKET = "quarkSt"

    private fun aiDramaPreferences(): SharedPreferences =
        App.get().getSharedPreferences("spUtils", Context.MODE_PRIVATE)

    @JvmField
    val DOMAINS: Set<String> = setOf(
        "uc.cn", "quark.cn", "baidu.com", "alipan.com",
        "aliyundrive.com", "123pan.com", "123pan.cn", "123684.com", "115.com", "189.cn",
        "bilibili.com"
    )

    @JvmStatic
    @JvmOverloads
    fun capture(scope: CredentialBackupScope? = null): Map<String, String> {
        if (scope == CredentialBackupScope.AI_DRAMA_QR) {
            return captureAiDrama()?.let { mapOf(AiDramaQrBackup.KEY to it.encode()) }.orEmpty()
        }
        val connectors = mutableListOf<Connector>()
        for (connector in WebDavConnectorStore().list()) {
            connectors.add(Connector(connector!!.name!!, connector.baseUrl!!, connector.initialPath!!, connector.tokenRef!!))
        }
        for (provider in listOf("alipan", "123pan", "uc", "baidu")) {
            OpenDriveTokenStore.get(provider)
        }
        val result = OpenDriveTokenVault.exportCredentials().toMutableMap()
        result[COOKIES] = GSON.toJson(PersistentCookieJar.get().exportCookies(DOMAINS))
        result[CONNECTORS] = GSON.toJson(connectors)
        if (scope == null) {
            captureAiDrama()?.let { result[AiDramaQrBackup.KEY] = it.encode() }
        }
        return result
    }

    private fun captureAiDrama(): AiDramaQrBackup? {
        val provider = aiDramaPreferences().all
        return AiDramaQrBackup.capture(provider[AI_DRAMA_COOKIE] as? String, provider[AI_DRAMA_TICKET] as? String)
    }

    @JvmStatic
    fun credentialCount(values: Map<String, String>): Int {
        var count = values.size - (if (values.containsKey(COOKIES)) 1 else 0) -
            (if (values.containsKey(CONNECTORS)) 1 else 0)
        if (values.containsKey(COOKIES)) count += cookies(values[COOKIES]!!).size
        if (values.containsKey(AiDramaQrBackup.KEY)) {
            AiDramaQrBackup.decode(requireNotNull(values[AiDramaQrBackup.KEY]))
        }
        return count
    }

    @JvmStatic
    @Synchronized
    fun restore(payload: Map<String, String>) {
        if (payload.keys == setOf(AiDramaQrBackup.KEY)) {
            val session = AiDramaQrBackup.decode(requireNotNull(payload[AiDramaQrBackup.KEY]))
            val prefs = aiDramaPreferences()
            val previous = prefs.all
            if (!writeAiDrama(prefs, session.cookie, session.serviceTicket)) {
                val failure = IllegalStateException("Unable to restore AI drama QR sign-in")
                if (!writeAiDrama(prefs, previous[AI_DRAMA_COOKIE] as? String, previous[AI_DRAMA_TICKET] as? String)) {
                    failure.addSuppressed(IllegalStateException("AI drama QR sign-in rollback failed"))
                }
                throw failure
            }
            return
        }
        OpenDriveTokenManager.get().replaceCredentials { restoreState(payload) }
    }

    private fun restoreState(payload: Map<String, String>) {
        val vault = LinkedHashMap(payload)
        val hasCookies = vault.containsKey(COOKIES)
        val hasConnectors = vault.containsKey(CONNECTORS)
        // Backups predating this field must leave an existing provider sign-in alone.
        val aiDrama = if (vault.containsKey(AiDramaQrBackup.KEY)) {
            AiDramaQrBackup.decode(requireNotNull(vault.remove(AiDramaQrBackup.KEY)))
        } else null
        val cookies: Map<String, String>? = if (hasCookies) cookies(vault.remove(COOKIES)!!) else null
        val connectors: List<Connector>? = if (hasConnectors) {
            GSON.fromJson(vault.remove(CONNECTORS), object : TypeToken<List<Connector>>() {}.type)
        } else null

        if (!OpenDriveTokenVault.validCredentials(vault)) {
            throw IllegalArgumentException("Invalid backup credentials")
        }

        val jar = PersistentCookieJar.get()
        if (hasCookies) jar.validateCookies(DOMAINS, cookies)

        val restored = mutableListOf<Drive>()
        if (hasConnectors) {
            requireNotNull(connectors) { "Missing connectors" }
            val references = HashSet<String>()
            for (connector in connectors) {
                require(connector.name.isNotBlank()
                    && connector.tokenRef.startsWith("vault:opendrive/webdav/config.")
                    && vault.containsKey(connector.tokenRef) && references.add(connector.tokenRef)) {
                    "Invalid backup connector"
                }
                val secret = runCatching { JsonParser.parseString(vault[connector.tokenRef]).asJsonObject }.getOrNull()
                    ?: throw IllegalArgumentException("Invalid connector credential JSON")
                require(secret.has("username") && secret.has("password")
                    && secret.get("username").isJsonPrimitive && secret.get("password").isJsonPrimitive) {
                    "Invalid connector credentials"
                }
                val drive = Drive()
                drive.name = connector.name
                drive.type = DriveType.TYPE.WEBDAV.ordinal
                val config = JsonObject()
                config.addProperty("schema", 1)
                config.addProperty("url", WebDavConnectorStore.normalizeBaseUrl(connector.url))
                config.addProperty("initPath", WebDavConnectorStore.normalizeInitialPath(connector.path))
                config.addProperty("tokenRef", connector.tokenRef)
                drive.configJson = config.toString()
                restored.add(drive)
            }
        }

        val previousVault = OpenDriveTokenVault.exportCredentials()
        val previousCookies = jar.exportCookies(DOMAINS)
        val aiDramaPrefs = aiDrama?.let { aiDramaPreferences() }
        val previousAiDrama = aiDramaPrefs?.all
        var wroteAiDrama = false
        try {
            AppDatabase.get().runInTransaction {
                if (hasConnectors) {
                    for (drive in AppDatabase.get().getDriveDao().getAll()) {
                        if (drive.type == DriveType.TYPE.WEBDAV.ordinal) {
                            AppDatabase.get().getDriveDao().delete(drive)
                        }
                    }
                    for (drive in restored) AppDatabase.get().getDriveDao().insert(drive)
                }
                if (!OpenDriveTokenVault.replaceCredentials(vault)) {
                    throw IllegalStateException("Unable to restore credentials")
                }
                if (hasCookies && !jar.replaceCookies(DOMAINS, cookies)) {
                    throw IllegalStateException("Unable to restore cookies")
                }
                if (aiDrama != null && aiDramaPrefs != null) {
                    wroteAiDrama = true
                    check(writeAiDrama(aiDramaPrefs, aiDrama.cookie, aiDrama.serviceTicket)) {
                        "Unable to restore AI drama QR sign-in"
                    }
                }
            }
        } catch (error: RuntimeException) {
            val vaultRestored = OpenDriveTokenVault.replaceCredentials(previousVault)
            val cookiesRestored = !hasCookies || jar.replaceCookies(DOMAINS, previousCookies)
            val aiDramaRestored = !wroteAiDrama || writeAiDrama(requireNotNull(aiDramaPrefs),
                previousAiDrama?.get(AI_DRAMA_COOKIE) as? String,
                previousAiDrama?.get(AI_DRAMA_TICKET) as? String)
            if (!vaultRestored || !cookiesRestored || !aiDramaRestored) {
                error.addSuppressed(IllegalStateException("Credential rollback failed"))
            }
            throw error
        }

        OpenDriveTokenStore.clearLegacyCredentials()
        mirrorCookieProviderSessions(vault)
        if (hasConnectors && DataCache.isReady()) DataCache.get().reload()
    }

    private fun writeAiDrama(prefs: SharedPreferences, cookie: String?, ticket: String?): Boolean =
        prefs.edit().putString(AI_DRAMA_COOKIE, cookie).putString(AI_DRAMA_TICKET, ticket).commit()

    /**
     * Spiders read netdisk sessions from the shared cookie jar, which mirrors the vault for
     * cookie providers (see [AndroidCloudCredentialStore]). An archive whose COOKIES export was
     * captured before a login — or exported empty — still carries the real sessions as vault
     * tokens, so re-mirror them here or every netdisk source asks for a QR login after import.
     */
    private fun mirrorCookieProviderSessions(vault: Map<String, String>) {
        for ((reference, credential) in vault) {
            if (credential.isBlank()) continue
            val provider = AndroidCloudCredentialStore.cookieProviderOf(reference) ?: continue
            AndroidCloudCredentialStore.restoreCookieMirror(provider, credential)
        }
    }

    private fun cookies(value: String): Map<String, String> {
        val result: Map<String, String>? = GSON.fromJson(
            value,
            object : TypeToken<LinkedHashMap<String, String>>() {}.type
        )
        requireNotNull(result) { "Missing cookies" }
        return result
    }

    private data class Connector(val name: String, val url: String, val path: String, val tokenRef: String)
}
