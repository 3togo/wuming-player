package com.wuming.tv.core.source.config

import com.wuming.tv.core.base.Digests
import com.wuming.tv.core.source.EngineCompanionProtocol
import java.net.URI

/** The catalog transport exposes only a content-addressed, signature-protected data file. */
data class CatalogUpdateLocation(val code: Long, val sha256: String, val uri: String) {
    companion object {
        fun create(code: Long, sha256: String, verification: Boolean): CatalogUpdateLocation {
            require(code > 0 && Digests.isSha256Hex(sha256))
            val uri = "content://${EngineCompanionProtocol.packageName(verification)}.catalog/$code/$sha256.json"
            return CatalogUpdateLocation(code, sha256, uri)
        }
        fun parse(value: String, verification: Boolean): CatalogUpdateLocation {
            val uri = URI(value)
            require(uri.scheme == "content" && uri.rawAuthority == EngineCompanionProtocol.packageName(verification) + ".catalog" &&
                uri.rawQuery == null && uri.rawFragment == null && !uri.rawPath.contains('%'))
            val parts = uri.rawPath.split('/')
            require(parts.size == 3 && parts[0].isEmpty() && parts[2].endsWith(".json"))
            val result = create(parts[1].toLong(), parts[2].removeSuffix(".json"), verification)
            require(result.uri == value)
            return result
        }
    }
}
