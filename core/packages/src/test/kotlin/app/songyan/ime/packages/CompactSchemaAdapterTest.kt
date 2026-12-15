package app.songyan.ime.packages

import app.songyan.ime.keyboard.layout.BuiltinTemplateSchemas
import app.songyan.ime.keyboard.layout.CompactFold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactSchemaAdapterTest {
    @Test
    fun identifierMatchesTheGeneratedCompanionsShippedInTheBundle() {
        // The bundled keyboard already ships these ids, so the hashing contract must agree.
        for (adapter in BuiltinTemplateSchemas.ADAPTERS) {
            val fold = adapter.layout.compactFold ?: continue
            assertEquals(adapter.schemaID, CompactSchemaAdapter.identifier(adapter.sourceSchemaID, fold))
        }
        assertEquals(
            "keyboard_47246213a538cb99d374_14",
            CompactSchemaAdapter.identifier(BuiltinTemplateSchemas.QUANPIN, CompactFold.MERGED14),
        )
        assertEquals(
            "keyboard_3d7821f984693864ae91_9",
            CompactSchemaAdapter.identifier(BuiltinTemplateSchemas.FLYPY, CompactFold.PHONE9),
        )
    }

    @Test
    fun generatedCompanionIdsAreRecognized() {
        assertTrue(CompactSchemaAdapter.isGeneratedCompanionID("keyboard_47246213a538cb99d374_14"))
        assertTrue(CompactSchemaAdapter.isGeneratedCompanionID("keyboard_3d7821f984693864ae91_9"))
        assertFalse(CompactSchemaAdapter.isGeneratedCompanionID("keyboard_layout"))
        assertFalse(CompactSchemaAdapter.isGeneratedCompanionID("songyan_quanpin"))
        assertFalse(CompactSchemaAdapter.isGeneratedCompanionID("keyboard_47246213a538cb99d374_"))
        assertFalse(CompactSchemaAdapter.isGeneratedCompanionID("keyboard_47246213A538CB99D374_14"))
    }

    @Test
    fun primaryProducerFollowsTheNativeSingleProducerRule() {
        // A sole default producer is the primary, in its default namespace.
        assertEquals(
            CompactSchemaAdapter.PrimaryProducer(CompactSchemaAdapter.ProducerClass.SCRIPT, "translator", true),
            CompactSchemaAdapter.primaryProducer(listOf("script_translator")),
        )
        assertEquals(
            CompactSchemaAdapter.PrimaryProducer(CompactSchemaAdapter.ProducerClass.TABLE, "translator", true),
            CompactSchemaAdapter.primaryProducer(listOf("table_translator")),
        )
        // Auxiliary entries never count and never make it mixed.
        assertEquals(
            "translator",
            CompactSchemaAdapter
                .primaryProducer(
                    listOf(
                        "punct_translator",
                        "script_translator",
                        "table_translator@custom_phrase",
                        "lua_translator@*date",
                    ),
                )?.namespace,
        )
        // Two defaults are mixed provenance: no primary.
        assertNull(CompactSchemaAdapter.primaryProducer(listOf("script_translator", "table_translator")))
        // With no default, exactly one named entry is a read-only fallback.
        assertEquals(
            CompactSchemaAdapter.PrimaryProducer(CompactSchemaAdapter.ProducerClass.SCRIPT, "main", false),
            CompactSchemaAdapter.primaryProducer(listOf("script_translator@main")),
        )
        assertNull(CompactSchemaAdapter.primaryProducer(listOf("script_translator@a", "script_translator@b")))
        assertNull(CompactSchemaAdapter.primaryProducer(listOf("punct_translator", "lua_translator@x")))
        assertNull(CompactSchemaAdapter.primaryProducer(emptyList()))
    }

    @Test
    fun auxiliaryEnglishPrismsAreRewrittenForPhone9AndMerged14() {
        val yaml =
            """
            schema:
              schema_id: songyan_quanpin
              name: 松烟拼音
            engine:
              translators:
                - script_translator
                - table_translator@en_ext
            speller:
              alphabet: zyxwvutsrqponmlkjihgfedcba
            translator:
              dictionary: songyan_pinyin
              prism: songyan_pinyin
            en_ext:
              dictionary: en_ext
              enable_sentence: false
              enable_completion: true
            """.trimIndent()
        val compiled = yaml.toByteArray()
        val aux9 = CompactSchemaAdapter.auxiliaryPrismCompanions(compiled, "songyan_quanpin", CompactFold.PHONE9)
        assertEquals(1, aux9.size)
        assertEquals("en_ext", aux9[0].namespace)
        assertEquals("en_ext", aux9[0].dictionary)
        assertTrue(aux9[0].schemaId.contains("en_ext"))
        assertTrue(aux9[0].body.decodeToString().contains("xlit/"))

        val aux14 = CompactSchemaAdapter.auxiliaryPrismCompanions(compiled, "songyan_quanpin", CompactFold.MERGED14)
        assertEquals(1, aux14.size)
        assertEquals("en_ext", aux14[0].namespace)
        assertTrue(aux14[0].body.decodeToString().contains("xlit/"))

        val generated9 =
            CompactSchemaAdapter.generate(
                compiled = compiled,
                sourceID = "songyan_quanpin",
                compactFold = CompactFold.PHONE9,
                displayCapability = null,
                adaptedAuxiliaryPrisms = mapOf(aux9[0].namespace to aux9[0].schemaId),
            )
        val generatedText = generated9.decodeToString()
        assertTrue(generatedText, generatedText.contains("folded_en_filter"))
        assertTrue(generatedText, generatedText.contains("initial_quality:") && generatedText.contains("2.5"))
        assertTrue(generatedText, generatedText.contains("enable_completion: false"))
    }

    @Test
    fun nineKeyCompanionRaisesMaxHomophonesTo32WhileCompactLetterKeepsSource() {
        val yaml =
            """
            schema:
              schema_id: songyan_quanpin
              name: 松烟拼音
            engine:
              translators:
                - script_translator
            speller:
              alphabet: zyxwvutsrqponmlkjihgfedcba
            translator:
              dictionary: songyan_pinyin
              prism: songyan_pinyin
              max_homophones: 8
            songyan_grammar:
              max_homophones: 8
            """.trimIndent()
        val compiled = yaml.toByteArray()
        val text9 =
            CompactSchemaAdapter
                .generate(
                    compiled = compiled,
                    sourceID = "songyan_quanpin",
                    compactFold = CompactFold.PHONE9,
                    displayCapability = null,
                ).decodeToString()
        assertTrue(text9, text9.contains("max_homophones: 32"))
        assertFalse(text9, text9.contains("max_homophones: 8"))

        val text14 =
            CompactSchemaAdapter
                .generate(
                    compiled = compiled,
                    sourceID = "songyan_quanpin",
                    compactFold = CompactFold.MERGED14,
                    displayCapability = null,
                ).decodeToString()
        assertTrue(text14, text14.contains("max_homophones: 8"))
        assertFalse(text14, text14.contains("max_homophones: 32"))
    }
}
