package com.wuming.tv.core.cloud

import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** The Android provider's Quark QR session, kept separate from OpenDrive accounts. */
class AiDramaQrBackup private constructor(val cookie: String, val serviceTicket: String) {
    fun encode(): String = JsonObject().apply {
        addProperty("cookie", cookie)
        addProperty("serviceTicket", serviceTicket)
    }.toString()

    companion object {
        const val KEY = "aiDramaQuarkQrSession"

        fun capture(cookie: String?, serviceTicket: String?): AiDramaQrBackup? =
            if (cookie != null && serviceTicket != null && valid(cookie) && valid(serviceTicket)) {
                AiDramaQrBackup(cookie, serviceTicket)
            } else null

        @JvmStatic
        fun decode(value: String): AiDramaQrBackup {
            val session = runCatching { JsonParser.parseString(value).asJsonObject }.getOrNull()
            require(session != null && session.keySet() == setOf("cookie", "serviceTicket")) {
                "Invalid AI drama QR session"
            }
            val cookie = session.get("cookie")
            val ticket = session.get("serviceTicket")
            require(cookie.isJsonPrimitive && cookie.asJsonPrimitive.isString
                    && ticket.isJsonPrimitive && ticket.asJsonPrimitive.isString) {
                "Invalid AI drama QR session"
            }
            return requireNotNull(capture(cookie.asString, ticket.asString)) {
                "Invalid AI drama QR session"
            }
        }

        private fun valid(value: String): Boolean = value.isNotBlank() && value.length <= 64 * 1024
                && value.none { it.isISOControl() }
    }
}
