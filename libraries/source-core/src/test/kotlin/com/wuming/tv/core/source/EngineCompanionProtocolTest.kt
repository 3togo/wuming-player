package com.wuming.tv.core.source

import org.junit.Assert.*
import org.junit.Test

class EngineCompanionProtocolTest {
    @Test fun preservesExtractorOrderingAndDoesNotHijackOrdinaryMedia() {
        for (url in listOf("p2p://host/id", "P9P://host/id", "mitv://host/id", "jianpian://host/id")) {
            assertTrue(url, EngineCompanionProtocol.beforeLocal(url))
            assertFalse(url, EngineCompanionProtocol.afterLocal(url))
        }
        for (url in listOf("ftp://host/file", "ed2k://file", "magnet:?xt=fixture", "tvbus://channel", "wuming-engine://thunder/token/0")) {
            assertTrue(url, EngineCompanionProtocol.afterLocal(url))
            assertFalse(url, EngineCompanionProtocol.beforeLocal(url))
        }
        for (url in listOf("https://host/video.mp4?x=tvbus", "push://url", "file:///media.mp4", "rtsp://host/live", "p1p://host/id")) {
            assertFalse(url, EngineCompanionProtocol.handles(url))
        }
    }
    @Test fun boundsUtf8BytesRatherThanCharacterCounts() {
        EngineCompanionProtocol.validate("tvbus://channel", "{}")
        assertThrows(IllegalArgumentException::class.java) { EngineCompanionProtocol.validate("", "{}") }
        assertThrows(IllegalArgumentException::class.java) { EngineCompanionProtocol.validate("界".repeat(30000), "{}") }
        assertThrows(IllegalArgumentException::class.java) { EngineCompanionProtocol.validate("tvbus://channel", "a".repeat(131073)) }
    }

    @Test fun opaqueEpisodeReferencesCannotCarryPrivatePathsOrOtherAuthorities() {
        val token = "01234567-89ab-cdef-0123-456789abcdef"
        assertEquals(token, EngineCompanionProtocol.episodeToken(EngineCompanionProtocol.episodeUrl(token)))
        for (url in listOf("wuming-engine://thunder/../../private", "wuming-engine://other/$token",
                "wuming-engine://thunder/$token?path=/private", "wuming-engine://thunder/%2e%2e",
                "wuming-engine://thunder/$token/0", "wuming-engine://user@thunder/$token")) {
            assertThrows(IllegalArgumentException::class.java) { EngineCompanionProtocol.episodeToken(url) }
        }
    }
}
