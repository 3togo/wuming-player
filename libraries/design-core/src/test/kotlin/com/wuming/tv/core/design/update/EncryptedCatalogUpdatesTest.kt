package com.wuming.tv.core.design.update

import org.junit.Assert.*
import org.junit.Test

class EncryptedCatalogUpdatesTest {
    private fun manifest() = """{"schema":1,"channel":"verification","code":7,"keyId":"fixture-key",
        "entry":"catalog.json","url":"https://github.com/3togo/wuming-player/releases/download/v/catalog.zip",
        "mirrors":["https://github.com/3togo/TV-updates/releases/download/v/catalog.zip"],
        "sha256":"${"a".repeat(64)}","archiveSha256":"${"b".repeat(64)}","archiveSize":200,"size":100}"""
    private fun select(json: String = manifest(), code: Long = 0) =
        EncryptedCatalogUpdates.select(json, "verification", code, "fixture-key", 512 * 1024)
    @Test fun catalogVersionsAreIndependentAndMirrorsMustAgree() {
        val selected = select()!!
        assertEquals(7L, selected.code)
        assertEquals("catalog.json", selected.entryName)
        assertEquals(2, selected.urls.size)
        assertNull(select(code = 7))
        assertEquals(selected, EncryptedCatalogUpdates.archive(manifest(), "verification", 512 * 1024))
        assertEquals(selected, EncryptedCatalogUpdates.newest(listOf(selected, selected.copy(code = 6))))
        assertThrows(IllegalArgumentException::class.java) {
            EncryptedCatalogUpdates.newest(listOf(selected, selected.copy(payloadSha256 = "c".repeat(64))))
        }
    }
    @Test fun invalidCatalogMetadataCannotSelectAFile() {
        for (json in listOf(manifest().replace("catalog.json", "../catalog.json"),
            manifest().replace("3togo/TV-updates", "other/repo"), manifest().replace("fixture-key", "other-key"),
            manifest().replace("\"size\":100", "\"size\":524289"),
            manifest().replace("\"code\":7", "\"code\":7.5"))) {
            assertThrows(RuntimeException::class.java) { select(json) }
        }
    }
}
