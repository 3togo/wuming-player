package com.wuming.tv.core.source.config

import org.junit.Assert.*
import org.junit.Test

class CatalogUpdateLocationTest {
    @Test fun acceptsOnlyCanonicalUrisForTheMatchingCompanion() {
        val location = CatalogUpdateLocation.create(9, "a".repeat(64), true)
        assertEquals(location, CatalogUpdateLocation.parse(location.uri, true))
        for (uri in listOf(location.uri + "?other=1", location.uri + "#fragment",
            location.uri.replace("/9/", "/09/"), location.uri.replace("/9/", "/../"),
            location.uri.replace(".verification.catalog", ".catalog"),
            location.uri.replace("content:", "https:"), location.uri.replace("/9/", "/%39/"))) {
            assertThrows(RuntimeException::class.java) { CatalogUpdateLocation.parse(uri, true) }
        }
    }
}
