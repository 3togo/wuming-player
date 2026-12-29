package com.wuming.tv.core.catalog

import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CollectionRecommendationsTest {
    private val names = listOf("Movies", "Series", "Shows")
    private val types = names.mapIndexed { index, name -> CatalogType(index.toString(), name) }
    private val movie = CatalogItem(id = "m", name = "Movie", typeName = names.first())
    private val other = CatalogItem(id = "n", name = "News", typeName = "News")

    @Test fun matchedOrUnrestrictedHomesDoNotFetch() {
        val items = listOf(other, movie)
        assertEquals(listOf(movie), CollectionRecommendations.home(items, types, names) { error("unexpected") })
        assertEquals(items, CollectionRecommendations.home(items, types, emptyList()) { error("unexpected") })
    }

    @Test fun detailIdsPreserveOrderAndMembership() {
        val updated = movie.copy(picture = "poster")
        val items = listOf(other, movie)
        assertEquals(listOf(other, updated), CollectionRecommendations.mergeDetails(
            items, listOf(updated, other.copy(name = ""), other.copy(id = "unknown"))))
        assertEquals(items, CollectionRecommendations.mergeDetails(items, emptyList()))
    }

    @Test fun neverWidensOrRequestsMoreThanTwoDistinctPages() {
        val ids = mutableListOf<String>()
        val items = CollectionRecommendations.home(listOf(other), listOf(types.first()) + types, names) {
            ids += it
            listOf(other)
        }
        assertEquals(emptyList<CatalogItem>(), items)
        assertEquals(listOf("0", "1"), ids)
        assertEquals(emptyList<CatalogItem>(), CollectionRecommendations.home(listOf(other), types, listOf("Missing")) {
            error("stale category")
        })
    }

    @Test fun firstNonEmptyPageWinsEvenWithoutTypeLabels() {
        val item = movie.copy(typeName = "")
        assertEquals(listOf(item), CollectionRecommendations.home(listOf(other), types, names) {
            if (it == "0") emptyList() else listOf(item)
        })
    }

    @Test fun transportFailureStopsAndCancellationPropagates() {
        var attempts = 0
        assertEquals(emptyList<CatalogItem>(), CollectionRecommendations.home(listOf(other), types, names) {
            attempts++
            throw IOException()
        })
        assertEquals(1, attempts)
        assertThrows(CancellationException::class.java) {
            CollectionRecommendations.home(listOf(other), types, names) { throw CancellationException() }
        }
    }
}
