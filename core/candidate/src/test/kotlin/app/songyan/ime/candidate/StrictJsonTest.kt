package app.songyan.ime.candidate

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Test

/** Focused unit tests for [StrictJson.defaultWireForm] and [StrictJson.mergeIntoDefaults]. */
class StrictJsonTest {
    @Serializable
    private data class SampleNested(
        val alpha: Int = 10,
        val beta: String = "default",
    )

    @Serializable
    private data class SampleDocument(
        val formatVersion: Int = 1,
        val id: String,
        val name: String,
        val nested: SampleNested = SampleNested(),
        val optional: String? = null,
    )

    @Test
    fun defaultWireFormStripsIdentityKeysAndKeepsDefaults() {
        val wire =
            StrictJson.defaultWireForm(
                SampleDocument.serializer(),
                SampleDocument(id = "placeholder", name = "placeholder"),
            )

        assertFalse("id" in wire, "id must be excluded so documents missing it fail decoding")
        assertFalse("name" in wire, "name must be excluded so documents missing it fail decoding")
        assertEquals(JsonPrimitive(1), wire["formatVersion"])
        val nested = wire.getValue("nested").jsonObject
        assertEquals(JsonPrimitive(10), nested["alpha"])
        assertEquals(JsonPrimitive("default"), nested["beta"])
        assertFalse("optional" in wire, "null fields stay omitted because explicitNulls is false")

        // Decoding the bare default wire form without supplying id/name must fail.
        assertFailsWith<SerializationException> {
            StrictJson.decoder.decodeFromJsonElement(SampleDocument.serializer(), wire)
        }
    }

    @Test
    fun defaultWireFormRespectsCustomExcludedKeys() {
        val wire =
            StrictJson.defaultWireForm(
                SampleDocument.serializer(),
                SampleDocument(id = "kept-id", name = "kept-name"),
                excludedKeys = setOf("formatVersion"),
            )

        assertFalse("formatVersion" in wire)
        assertEquals("kept-id", wire.getValue("id").jsonPrimitive.content)
        assertEquals("kept-name", wire.getValue("name").jsonPrimitive.content)
    }

    @Test
    fun mergeIntoDefaultsMergesNestedObjectsAndKeepsOmittedDefaults() {
        val base =
            buildJsonObject {
                put("formatVersion", 1)
                putJsonObject("nested") {
                    put("alpha", 10)
                    put("beta", "default")
                    putJsonObject("deep") {
                        put("x", 1)
                        put("y", 2)
                    }
                }
            }
        val input =
            buildJsonObject {
                put("id", "doc-1")
                put("name", "Doc")
                putJsonObject("nested") {
                    put("alpha", 42)
                    putJsonObject("deep") {
                        put("y", 99)
                    }
                }
            }

        val merged = StrictJson.mergeIntoDefaults(input, base)

        assertEquals(JsonPrimitive(1), merged["formatVersion"])
        assertEquals(JsonPrimitive("doc-1"), merged["id"])
        assertEquals(JsonPrimitive("Doc"), merged["name"])

        val nested = merged.getValue("nested").jsonObject
        assertEquals(JsonPrimitive(42), nested["alpha"])
        assertEquals(JsonPrimitive("default"), nested["beta"])

        val deep = nested.getValue("deep").jsonObject
        assertEquals(JsonPrimitive(1), deep["x"])
        assertEquals(JsonPrimitive(99), deep["y"])
    }

    @Test
    fun mergeIntoDefaultsAllowsInputPrimitivesToOverwriteNestedBaseObjects() {
        val base =
            buildJsonObject {
                put("scalar", "base")
                putJsonObject("nested") {
                    put("alpha", 10)
                }
            }
        val input =
            buildJsonObject {
                put("nested", "not-an-object")
                putJsonObject("scalar") {
                    put("replaced", true)
                }
            }

        val merged = StrictJson.mergeIntoDefaults(input, base)

        assertEquals(JsonPrimitive("not-an-object"), merged["nested"])
        assertEquals(JsonPrimitive(true), merged.getValue("scalar").jsonObject["replaced"])
    }
}
