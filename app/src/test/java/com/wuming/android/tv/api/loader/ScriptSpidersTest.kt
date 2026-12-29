package com.wuming.android.tv.api.loader

import com.github.catvod.crawler.Spider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.InputStream

class ScriptSpidersTest {
    @Test fun homePreservesInitializationErrorsWithoutChangingOtherOperations() {
        val spider = ScriptSpiders().reference("broken", "cache") { throw java.io.IOException("HTTP 404") }
        val failure = org.junit.Assert.assertThrows(Exception::class.java) { spider.homeContent(true) }
        assertEquals("HTTP 404", failure.cause?.message)
        assertEquals("", spider.searchContent("test", false))
    }

    @Test fun playbackAndOpenResponseKeepTheirOwnProviderAcrossReplacement() {
        val providers = ScriptSpiders()
        val disposed = mutableListOf<String>()
        fun resolve(label: String): String {
            val spider = providers.reference("same-site", "same-cache-key") { token ->
                object : Spider() {
                    override fun playerContent(flag: String?, id: String?, vipFlags: MutableList<String>?): String =
                        token

                    override fun proxy(params: MutableMap<String, String>?): Array<Any?> =
                        arrayOf(200, "text/plain", label.byteInputStream())

                    override fun destroy() {
                        disposed += label
                    }
                }
            }
            return spider.playerContent("", "", mutableListOf())
        }
        fun stream(token: String) = providers.proxyRoute(token, mutableMapOf())?.get(2) as InputStream

        val first = resolve("old")
        val playing = checkNotNull(providers.claim(first))
        providers.clear()
        val second = resolve("new")
        val replacement = checkNotNull(providers.claim(second))
        providers.trim()
        val response = stream(first)
        playing.close()
        assertEquals(emptyList<String>(), disposed)
        response.use { assertEquals("old", it.readBytes().decodeToString()) }
        assertEquals(listOf("old"), disposed)
        assertNull(providers.proxyRoute(first, mutableMapOf()))
        stream(second).use { assertEquals("new", it.readBytes().decodeToString()) }
        replacement.close()
        providers.trim()
        assertEquals(listOf("old", "new"), disposed)
        assertNull(providers.claim(second))
    }
}
