package com.wuming.tv.core.source.config

import com.google.gson.JsonParser
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourceCatalogStoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun updatesOnlyTheCatalogAndKeepsSavedEntriesInTheMergedView() {
        val home = folder.root
        val playerData = home.resolve("player-settings").apply { writeText("existing settings") }
        val file = home.resolve("source-catalog/catalog.json")
        val store = SourceCatalogStore(file.toPath())
        val empty = JsonParser.parseString("""{"vod":[],"live":[]}""").asJsonObject
        store.install(pack("Old source", "old").byteInputStream())
        store.install(pack("New source", "new").byteInputStream())

        val current = requireNotNull(SourceCatalogStore(file.toPath()).installed())
        assertEquals("New source", current.mergeDepot(empty).getAsJsonArray("vod").single().asJsonObject.get("name").asString)
        assertEquals("live/curated.m3u8", current.playlistPath)
        assertEquals("https://example.org/new.m3u8", current.playlistText.lineSequence().last())
        assertEquals("Screened source", current.links.single().entries.single().name)
        assertEquals("existing settings", playerData.readText())

        val existing = JsonParser.parseString("""
            {"vod":[{"name":"My name","url":"https://例.example/new.json","count":9}],"live":[]}
        """).asJsonObject
        val depot = current.mergeDepot(existing)
        assertEquals(existing.getAsJsonArray("vod"), depot.getAsJsonArray("vod"))
        assertEquals(0, existing.getAsJsonArray("live").size())
        assertEquals(1, depot.getAsJsonArray("live").size())
    }

    @Test
    fun malformedOrOversizedImportPreservesPreviousBytes() {
        val file = folder.root.resolve("catalog.json")
        val store = SourceCatalogStore(file.toPath())
        val valid = pack("Working", "old")
        store.install(valid.byteInputStream())
        val before = file.readBytes()
        val rejected = listOf(
            "",
            "{}",
            valid.replace("live/curated.m3u8", "live/../curated.m3u8"),
            valid.replace("https://example.org/old.m3u8", "file:///sdcard/private"),
            valid.replace("https://example.org/screened.json", "content://example/private"),
            " ".repeat(512 * 1024 + 1),
        )
        rejected.forEach { candidate ->
            assertThrows(Exception::class.java) { store.install(candidate.byteInputStream()) }
            assertArrayEquals(before, file.readBytes())
        }
    }

    private fun pack(name: String, slug: String) = """
        {
          "format":1,
          "depot":{
            "vod":[{"name":"$name","url":"https://例.example/$slug.json"}],
            "live":[{"name":"Curated live","url":"assets://live/curated.m3u8"}]
          },
          "links":{"version":1,"groups":[{"name":"Screened","kind":"vod","entries":[
            {"name":"Screened source","url":"https://example.org/screened.json"}
          ]}]},
          "playlist":{"path":"live/curated.m3u8","text":"#EXTM3U x-tvg-url=\"https://example.org/epg.xml\"\n#EXTINF:-1,Sample\nhttps://example.org/$slug.m3u8"}
        }
    """.trimIndent()
}
