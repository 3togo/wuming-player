package com.wuming.tv.core.source

import org.junit.Assert.*
import org.junit.Test

class NativeEngineConfigurationTest {
    @Test fun comparesAllEffectiveFieldsAndIgnoresSpellingOfEmptyDefaults() {
        val empty = NativeEngineConfiguration("{}")
        assertTrue(empty.sameAs(NativeEngineConfiguration("""{"broker":null,"option":[]}""")))
        val first = NativeEngineConfiguration("""{"broker":"host","pass":"one"}""")
        assertTrue(first.sameAs(NativeEngineConfiguration("""{ "pass":"one", "broker":"host" }""")))
        for (field in listOf("auth", "name", "pass", "broker", "domain", "resp", "so", "sign")) {
            assertFalse(field, empty.sameAs(NativeEngineConfiguration("""{"$field":"different"}""")))
        }
    }
    @Test fun validatesLaterFieldsBeforeAConfigurationCanBeApplied() {
        val original = NativeEngineConfiguration("""{"broker":"original"}""")
        for (invalid in listOf("""{"broker":"new","option":[{"key":"setting","values":{}}]}""",
                """{"broker":"new","pass":{}}""", "[]")) {
            assertThrows(RuntimeException::class.java) { NativeEngineConfiguration(invalid) }
            assertEquals("original", original.raw("broker"))
        }
    }
    @Test fun returnedOptionsCannotMutateTheValidatedSnapshot() {
        val first = NativeEngineConfiguration("""{"option":[{"key":"setting","values":["one","two"]}]}""")
        val second = NativeEngineConfiguration("""{"option":[{"key":"setting","values":["one","two"]}]}""")
        first.options().single().second.clear()
        assertTrue(first.sameAs(second))
        assertEquals(listOf("one", "two"), first.options().single().second)
    }
}
