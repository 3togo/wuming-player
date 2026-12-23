package com.wuming.tv.core.source

import com.google.gson.JsonParser

/** Immutable provider configuration snapshot. Hosts supply networking and local response ports. */
class NativeEngineConfiguration(source: String) {
    private val json = JsonParser.parseString(source).asJsonObject
    private val fields = listOf("auth", "name", "pass", "broker", "domain", "resp", "so", "sign")
    private val values = fields.associateWith { key -> json.get(key)?.takeUnless { it.isJsonNull }?.asString.orEmpty() }
    private val options: List<Pair<String, List<String>>>
    init {
        options = json.get("option")?.takeUnless { it.isJsonNull }?.asJsonArray?.map { entry ->
            val option = entry.asJsonObject
            val key = option.get("key")?.takeUnless { it.isJsonNull }?.asString.orEmpty()
            val values = option.get("values")?.takeUnless { it.isJsonNull }?.asJsonArray
                ?.mapNotNull { it.takeUnless { value -> value.isJsonNull }?.asString }.orEmpty()
            key to values
        }.orEmpty()
    }
    fun raw(key: String): String = values[key].orEmpty()
    fun options(): List<Pair<String, MutableList<String>>> = options.map { it.first to it.second.toMutableList() }
    fun sameAs(other: NativeEngineConfiguration): Boolean = values == other.values && options == other.options
}
