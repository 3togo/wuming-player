package com.wuming.tv.core.catalog

import java.io.IOException
import java.util.concurrent.CancellationException

/** Home and optional poster lookups for direct XML/JSON collection APIs. */
object CollectionRecommendations {
    private const val MAX_CATEGORY_PAGES = 2

    @JvmStatic
    fun <T : VodView> eligible(items: List<T>, categories: List<String>): List<T> =
        if (categories.isEmpty()) items else items.filter { it.typeName in categories }

    /** The initial list owns membership and ordering, even if the detail reply is partial. */
    @JvmStatic
    fun <T : VodView> mergeDetails(initial: List<T>, details: List<T>): List<T> {
        if (details.isEmpty()) return initial
        val byId = details.filter { it.id.isNotBlank() && it.name.isNotBlank() }.associateBy { it.id }
        return initial.map { byId[it.id] ?: it }
    }

    fun interface FirstPage<T> {
        @Throws(IOException::class)
        fun load(id: String): List<T>
    }

    /** Only use explicitly configured categories, even when the navigation tabs fall back to all. */
    @JvmStatic
    fun <T : VodView> home(
        initial: List<T>,
        types: List<CatalogType>,
        categories: List<String>,
        page: FirstPage<T>,
    ): List<T> {
        if (categories.isEmpty()) return initial
        val matching = eligible(initial, categories)
        if (matching.isNotEmpty()) return matching
        val ids = types.asSequence().filter { it.name in categories }
            .map { it.id }.filter { it.isNotBlank() }.distinct().take(MAX_CATEGORY_PAGES)
        for (id in ids) {
            if (Thread.currentThread().isInterrupted) throw CancellationException()
            val items = try {
                page.load(id)
            } catch (error: IOException) {
                if (Thread.currentThread().isInterrupted) throw CancellationException()
                break
            }
            // A scoped page may omit the category name. Reject explicitly unrelated items.
            val allowed = items.filter { it.typeName.isBlank() || it.typeName in categories }
            if (allowed.isNotEmpty()) return allowed
        }
        return emptyList()
    }
}
