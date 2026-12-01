package com.wuming.tv.core.source

import java.net.URI

/** Identity carried by a provider's proxy URL, independent of its current site configuration. */
object ScriptProxyRoute {
    const val PARAMETER = "scriptOwner"

    data class Address(val engine: String, val token: String)

    fun suffix(token: String): String = "&$PARAMETER=$token"

    @JvmStatic
    fun fromUrl(url: String?): Address? {
        if (url == null) return null
        val target = runCatching { URI(url) }.getOrNull() ?: return null
        if (target.rawPath != "/proxy" || target.scheme !in listOf("http", "https")) return null
        val parameters = target.rawQuery.orEmpty().split('&')
        fun parameter(name: String): String? =
            parameters.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')
        val engine = parameter("do")
        if (engine != "js" && engine != "py") return null
        val token = parameter(PARAMETER)?.takeIf { it.length == 36 } ?: return null
        return Address(engine, token)
    }
}
