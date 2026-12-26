package com.wuming.tv.core.source

import java.util.Locale
import java.net.URI
import java.util.UUID

/** Vendor-neutral contract; no native SDK code or credentials are part of this protocol. */
object EngineCompanionProtocol {
    const val VERSION = 1
    const val MAX_TEXT = 64 * 1024
    const val MAX_CONFIGURATION = 128 * 1024
    const val MAX_REPLY = 384 * 1024
    const val EPISODE_SCHEME = "wuming-engine"
    const val FAILED = 0
    const val OK = 1
    const val RESTART = 2
    const val ARM32_REQUIRED = 3
    const val PERMISSION_REQUIRED = 4
    const val UPDATE_ACTIVITY = "com.wuming.android.engines.EngineUpdateActivity"
    @JvmStatic fun packageName(verification: Boolean): String = PACKAGE + if (verification) ".verification" else ""
    const val PERMISSION_ACTIVITY = "com.wuming.android.engines.EnginePermissionActivity"
    const val SERVICE_CLASS = "com.wuming.android.engines.EngineService"
    const val PACKAGE = "com.wuming.android.privateengines"
    const val FETCH = 1
    const val PARSE = 2
    const val STOP = 3
    const val CLEAR = 4
    const val CLOSE = 5
    const val CANCEL = 6
    const val PING = 7
    const val CHECK_UPDATE = 8
    const val UPDATE_CATALOG = 9
    const val MAX_TORRENT_BYTES = 32L * 1024 * 1024

    @JvmStatic fun beforeLocal(url: String): Boolean {
        val scheme = url.substringBefore(':', "").lowercase(Locale.ROOT)
        return scheme.matches(Regex("p[2-9]p")) || scheme == "mitv" || JianPianLink.matches(url)
    }

    @JvmStatic fun afterLocal(url: String): Boolean = ThunderLink.matches(url) ||
        url.startsWith("tvbus:", true) || url.startsWith("$EPISODE_SCHEME://thunder/", true)

    @JvmStatic fun handles(url: String): Boolean = beforeLocal(url) || afterLocal(url)

    @JvmStatic fun episodeUrl(token: String): String = "$EPISODE_SCHEME://thunder/${UUID.fromString(token)}"

    @JvmStatic fun episodeToken(url: String): String {
        val uri = URI(url)
        require(uri.scheme.equals(EPISODE_SCHEME, true) && uri.host == "thunder" &&
            uri.rawUserInfo == null && uri.port == -1 && uri.rawQuery == null && uri.rawFragment == null)
        val token = uri.rawPath.removePrefix("/")
        require(!token.contains('/') && !token.contains('%'))
        val canonical = UUID.fromString(token).toString()
        require(canonical == token)
        return canonical
    }

    @JvmStatic fun validate(url: String, configuration: String) {
        require(url.isNotBlank() && url.toByteArray(Charsets.UTF_8).size <= MAX_TEXT) { "Invalid engine URL" }
        require(configuration.toByteArray(Charsets.UTF_8).size <= MAX_CONFIGURATION) { "Engine configuration is too large" }
    }
}
