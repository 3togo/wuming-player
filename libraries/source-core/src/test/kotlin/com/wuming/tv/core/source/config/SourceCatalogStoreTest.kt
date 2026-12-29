package com.wuming.tv.core.source.config

import com.google.gson.JsonParser
import com.wuming.tv.core.base.Digests
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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
        val previousVersion = requireNotNull(store.installed()).version
        val update = pack("New source", "new")
        store.install(update.byteInputStream())

        val current = requireNotNull(SourceCatalogStore(file.toPath()).installed())
        assertEquals(Digests.sha256Hex(update).take(12), current.version)
        assertNotEquals(previousVersion, current.version)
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

    @Test
    fun appendKeepsOldEntriesAndUpdatesMatchesOnlyWhenSelected() {
        val file = folder.root.resolve("catalog.json")
        val store = SourceCatalogStore(file.toPath())
        val old = pack("Old label", "old")
        val renamed = old.replace("Old label", "Renamed label")
            .replace("\"name\":\"Screened\"", "\"name\":\"Incoming group\"")
            .replace("Screened source", "Updated screened source")
            .replace(",Sample", ",Updated channel")
        val extra = pack("New source", "new")
            .replace("https://example.org/screened.json", "https://example.org/extra.json")
            .replace("live/curated.m3u8", "live/new-curated.m3u8")
        store.install(old.byteInputStream())
        store.install(renamed.byteInputStream(), SourceCatalogStore.Mode.APPEND)
        assertArrayEquals(old.toByteArray(), file.readBytes())

        store.install(extra.byteInputStream(), SourceCatalogStore.Mode.APPEND)
        val appended = requireNotNull(store.installed())
        assertEquals(listOf("Old label", "New source"), vodNames(appended))
        assertEquals(2, appended.links.single().entries.size)
        assertEquals("live/curated.m3u8", appended.playlistPath)
        assertTrue(appended.playlistText.contains("https://example.org/old.m3u8"))
        assertTrue(appended.playlistText.contains("https://example.org/new.m3u8"))

        store.install(renamed.byteInputStream(), SourceCatalogStore.Mode.APPEND_UPDATE)
        val updated = requireNotNull(store.installed())
        assertEquals(listOf("Renamed label", "New source"), vodNames(updated))
        assertEquals("Screened", updated.links.single().name)
        assertEquals("Updated screened source", updated.links.single().entries.first().name)
        assertTrue(updated.playlistText.contains(",Updated channel"))
        assertTrue(updated.playlistText.contains("https://example.org/new.m3u8"))
        val beforeFailure = file.readBytes()
        assertThrows(Exception::class.java) { store.install("{}".byteInputStream(), SourceCatalogStore.Mode.APPEND) }
        assertArrayEquals(beforeFailure, file.readBytes())
    }

    @Test
    fun hidingBuiltInsKeepsSavedRowsAndDoesNotChangeTheInputVersion() {
        val file = folder.root.resolve("catalog.json")
        val store = SourceCatalogStore(file.toPath())
        val catalog = pack("Imported", "first")
        val bundled = JsonParser.parseString("""
            {"vod":[{"name":"Built in","url":"https://example.org/bundled.json"}]}
        """).asJsonObject
        val legacy = JsonParser.parseString("""
            {"vod":[{"name":"Built in","url":"https://example.org/bundled.json"},
                    {"name":"My source","url":"https://example.org/mine.json"}]}
        """).asJsonObject

        store.install(catalog.byteInputStream(), SourceCatalogStore.Mode.REPLACE_HIDE_BUILT_INS)
        val hidden = requireNotNull(SourceCatalogStore(file.toPath()).state())
        assertFalse(hidden.showBuiltIns)
        assertEquals(Digests.sha256Hex(catalog).take(12), hidden.catalog.version)
        assertEquals(listOf("My source", "Imported"), hidden.catalog.mergeDepot(legacy, bundled)
            .getAsJsonArray("vod").map { it.asJsonObject.get("name").asString })
        store.install(pack("Second", "second").byteInputStream(), SourceCatalogStore.Mode.APPEND)
        assertFalse(requireNotNull(store.state()).showBuiltIns)
        store.install(catalog.byteInputStream())
        assertTrue(requireNotNull(store.state()).showBuiltIns)
        assertArrayEquals(catalog.toByteArray(), file.readBytes())
    }

    @Test fun explicitMoveRetiresOnlyTheMatchingSourceAndRejectsUnsafeTargets() {
        val old = "https://example.org/original.json"
        val update = pack("Original", "new").replace(""" "name":"Original" """.trim(), """ "name":"Original","previousUrl":"$old" """.trim())
        val catalog = SourceCatalogPack.read(update.byteInputStream()).second
        val legacy = JsonParser.parseString("""{"vod":[{"name":"Original","url":"$old"},
            {"name":"Original","url":"https://example.org/custom"}],"live":[]}""").asJsonObject
        assertEquals(old, catalog.moves.single().previousUrl)
        assertEquals(listOf("https://example.org/custom", "https://例.example/new.json"),
            catalog.mergeDepot(legacy).getAsJsonArray("vod").map { it.asJsonObject["url"].asString })
        assertEquals(2, legacy.getAsJsonArray("vod").size())
        assertThrows(IllegalArgumentException::class.java) {
            SourceCatalogPack.read(update.replace(old, "file:///data").byteInputStream())
        }
    }

    private fun vodNames(pack: SourceCatalogPack): List<String> =
        pack.mergeDepot(JsonParser.parseString("{}").asJsonObject).getAsJsonArray("vod")
            .map { it.asJsonObject.get("name").asString }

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
