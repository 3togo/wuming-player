package com.wuming.tv.desktop.cloud

import com.wuming.tv.core.cloud.CloudDriveProviderKind
import com.wuming.tv.core.runtime.cloudlogin.CloudCredentialStore
import com.wuming.tv.core.runtime.cloudlogin.CloudLoginResponse
import com.wuming.tv.core.runtime.cloudlogin.CloudLoginTransport
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.wuming.tv.core.catalog.*
import com.wuming.tv.core.libvio.LibvioCatalogSourceExecutor
import com.wuming.tv.core.libvio.LibvioSiteSpec
import com.wuming.tv.core.libvio.LibvioTransport
import com.wuming.tv.core.cloud.*

class DesktopCloudPlaybackResolverTest {
    @Test
    fun `quark external episode is saved and resolved with account cookie`() {
        val credentials = MemoryCredentials("__pus=account-cookie")
        val transport = RecordingTransport()
        val resolver = DesktopCloudPlaybackResolver(credentials, transport, copies()) {}
        val payload = """{
            "pan":"quark","fid":"shared-file","share_fid_token":"file-token",
            "share_id":"share-id","stoken":"share-token"
        }""".trimIndent()

        val playback = resolver.resolve(CloudDriveProviderKind.QUARK, payload)

        assertTrue(playback.supported)
        assertEquals("https://download.quark.test/video.mp4", playback.url)
        assertEquals("__pus=account-cookie", playback.headers["Cookie"])
        assertEquals(
            listOf("GET file/sort", "POST share/sharepage/save", "GET task", "POST file/download"),
            transport.requests,
        )
        assertTrue(transport.bodies[0].contains("\"fid_list\":[\"shared-file\"]"))
    }

    @Test
    fun `libvio quark share reaches desktop playback only after selection`() {
        val catalog = LibvioCatalogSourceExecutor(LibvioSiteSpec("libvio", "Libvio"), object : LibvioTransport {
            override fun get(url: String, headers: Map<String, String>) = """
                <h1 class="title">Example</h1>
                <div class="netdisk-row--quark">
                  <a class="js-netdisk-link" href="https://pan.quark.cn/s/Test123">Open</a>
                </div>
            """.trimIndent()
            override fun setCookie(url: String, cookie: String) = Unit
        })
        val transport = RecordingTransport()
        val executor = cloudAwareExecutor(catalog,
            DesktopCloudPlaybackResolver(MemoryCredentials("__pus=account-cookie"), transport, copies()) {})
        val line = executor.detail("/detail/123.html").lines.single()
        val episode = line.episodes.single()
        assertEquals(PlaybackPreparationSafety.CLOUD, executor.playbackPreparationSafety(line.flag, episode.id))
        assertTrue(transport.requests.isEmpty())

        val playback = executor.play(line.flag, episode.id)

        assertTrue(playback.supported)
        assertEquals("https://download.quark.test/video.mp4", playback.url)
        assertEquals(listOf("POST share/sharepage/token", "GET share/sharepage/detail", "GET file/sort",
            "POST share/sharepage/save", "GET task", "POST file/download"), transport.requests)
    }

    @Test
    fun `quark playback asks for desktop account when cookie is absent`() {
        val transport = RecordingTransport()
        val playback = DesktopCloudPlaybackResolver(MemoryCredentials(""), transport, copies()) {}
            .resolve(CloudDriveProviderKind.QUARK, "{}")

        assertFalse(playback.supported)
        assertTrue(playback.message.contains("Accounts"))
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `cached A B A navigation still routes through cloud resolver and forwards cancellation`() {
        var detailCalls = 0
        var cancelled = false
        var closed = false
        val source = object : CatalogSourceExecutor, AutoCloseable {
            override val source = CatalogSource("source", "Source")
            override fun search(query: String) = emptyList<CatalogItem>()
            override fun detail(id: String): CatalogDetail {
                detailCalls++
                return CatalogDetail(lines = listOf(CatalogLine("quark", "夸克原",
                    listOf(CatalogEpisode(id, id)))))
            }
            override fun play(flag: String, id: String): CatalogPlayback = error("Cloud routing was bypassed")
            override fun cancel() { cancelled = true }
            override fun close() { closed = true }
        }
        val executor = cloudAwareExecutor(source,
            DesktopCloudPlaybackResolver(MemoryCredentials(""), RecordingTransport(), copies()) {})
        executor.detail("A")
        executor.detail("B")
        executor.detail("A")
        assertEquals(2, detailCalls)
        assertTrue(executor.play("quark", "A").message.contains("Accounts"))
        clearCatalogCache(executor)
        // Refresh invalidates metadata without making the already selected cloud episode unroutable.
        assertTrue(executor.play("quark", "A").message.contains("Accounts"))
        executor.detail("A")
        assertEquals(3, detailCalls)
        executor.cancel()
        assertTrue(cancelled)
        (executor as AutoCloseable).close()
        assertTrue(closed)
    }

    @Test
    fun `cloud routing vetoes prewarm capability through cache while direct episodes retain it`() {
        var resolutions = 0
        val transport = RecordingTransport()
        val source = object : CatalogSourceExecutor {
            override val source = CatalogSource("mixed", "Mixed")
            override fun search(query: String) = emptyList<CatalogItem>()
            override fun detail(id: String) = CatalogDetail(lines = listOf(
                CatalogLine("opaque", "夸克原画", listOf(CatalogEpisode("Cloud", "opaque-id"))),
                CatalogLine("direct", "Direct", listOf(CatalogEpisode("Stream", "https://cdn.example/stream.mp4"))),
            ))
            override fun playbackPreparationSafety(flag: String, id: String) = PlaybackPreparationSafety.READ_ONLY_STREAM
            override fun play(flag: String, id: String): CatalogPlayback {
                resolutions++
                return CatalogPlayback(true, id)
            }
        }
        val executor = cloudAwareExecutor(source,
            DesktopCloudPlaybackResolver(MemoryCredentials("account-cookie"), transport, copies()) {})
        executor.detail("show")
        executor.detail("show") // cached detail still supplies cloud identity
        val gateway = ExecutorCatalogGateway(listOf(executor))
        org.junit.Assert.assertNull(gateway.prewarm("mixed", "opaque", "opaque-id"))
        org.junit.Assert.assertNull(gateway.prewarm("mixed", "夸克", "https://cdn.example/other.mp4"))
        assertTrue(transport.requests.isEmpty())
        assertEquals(0, resolutions)
        assertTrue(requireNotNull(gateway.prewarm("mixed", "direct", "https://cdn.example/stream.mp4")).supported)
        assertEquals(1, resolutions)
    }

    private fun copies() = SavedCopyRegistry(object : SavedCopyStore {
        private var records = emptyList<SavedCopyRecord>()
        override fun <T> locked(action: () -> T) = action()
        override fun read() = records
        override fun write(records: List<SavedCopyRecord>) { this.records = records.toList() }
    }, 1, { true })

    private class MemoryCredentials(initial: String) : CloudCredentialStore {
        private var value = initial
        override fun read(providerId: String) = value
        override fun write(providerId: String, credential: String) { value = credential }
        override fun remove(providerId: String) { value = "" }
    }

    private class RecordingTransport : CloudLoginTransport {
        val requests = mutableListOf<String>()
        val bodies = mutableListOf<String>()

        override fun get(url: String, query: Map<String, String>, headers: Map<String, String>): CloudLoginResponse {
            val path = url.substringAfter("/clouddrive/")
            requests += "GET $path"
            return when (path) {
                "share/sharepage/detail" -> response("""
                    {"data":{"list":[{"file_name":"Movie.mp4","fid":"shared-file","share_fid_token":"file-token"}]}}
                """.trimIndent())
                "file/sort" -> response("""{"data":{"list":[{"dir":true,"file_name":"TVBoxCache","fid":"cache-folder"}]}}""")
                "task" -> response("""{"data":{"status":2,"save_as":{"save_as_top_fids":["saved-file"]}}}""")
                else -> error("Unexpected GET $path")
            }
        }

        override fun postJson(url: String, json: String, headers: Map<String, String>): CloudLoginResponse {
            val path = url.substringAfter("/clouddrive/").substringBefore('?')
            requests += "POST $path"
            bodies += json
            return when (path) {
                "share/sharepage/token" -> response("""{"data":{"stoken":"share-token"}}""")
                "share/sharepage/save" -> response("""{"data":{"task_id":"save-task"}}""")
                "file/download" -> response("""{"data":[{"fid":"saved-file","download_url":"https://download.quark.test/video.mp4"}]}""")
                else -> error("Unexpected POST $path")
            }
        }

        override fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>) =
            error("Unexpected form request")

        private fun response(json: String) = CloudLoginResponse(JsonParser.parseString(json).asJsonObject)
    }
}
