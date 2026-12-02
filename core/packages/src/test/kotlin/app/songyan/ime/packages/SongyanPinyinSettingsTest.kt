package app.songyan.ime.packages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SongyanPinyinSettingsTest {
    @Test
    fun detectionGateMatchesOnlySongyanPinyin() {
        assertTrue(SongyanPinyinScheme.isSongyanPinyin(listOf("songyan_pinyin")))
        assertTrue(SongyanPinyinScheme.isSongyanPinyin(listOf("songyan_pinyin", "songyan_flypy", "songyan_t9")))

        // Built-in basic pinyin and third-party schemes must never trigger dedicated UI or patches.
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(listOf("songyan_quanpin")))
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(listOf("rime_ice", "double_pinyin_flypy")))
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(listOf("rime_frost")))
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(listOf("wanxiang")))
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(listOf("luna_pinyin")))
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(emptyList()))
        // Even a sibling ID alone without primary `songyan_pinyin` fails closed.
        assertFalse(SongyanPinyinScheme.isSongyanPinyin(listOf("songyan_flypy")))
    }

    @Test
    fun sourceDetectionRequiresExactSchemaId() {
        val valid = mapOf("songyan_pinyin.schema.yaml" to "schema:\n  schema_id: songyan_pinyin\n".toByteArray())
        val spoofed = mapOf("songyan_pinyin.schema.yaml" to "schema:\n  schema_id: rime_ice\n".toByteArray())
        val other = mapOf("rime_ice.schema.yaml" to "schema:\n  schema_id: rime_ice\n".toByteArray())

        assertTrue(SongyanPinyinScheme.isSongyanPinyinSource(valid))
        assertFalse(SongyanPinyinScheme.isSongyanPinyinSource(spoofed))
        assertFalse(SongyanPinyinScheme.isSongyanPinyinSource(other))
        assertFalse(SongyanPinyinScheme.isSongyanPinyinSource(emptyMap()))
    }

    @Test
    fun nonSongyanSchemeProducesNoRecipeAndLeavesFilesUntouched() {
        val existing = mapOf("rime_ice.custom.yaml" to "patch:\n  menu/page_size: 9\n".toByteArray())
        val settings = SongyanPinyinSettings(fuzzyPairs = listOf("z-zh", "r-l"), englishMixed = false)

        assertNull(SongyanPinyinPatch.makeRecipe(settings, listOf("rime_ice"), existing, "songyan"))
        val out = SongyanPinyinPatch.applyToFiles(existing, settings, listOf("rime_ice"), "songyan")
        assertEquals(existing.keys, out.keys)
        assertEquals("patch:\n  menu/page_size: 9\n", out.getValue("rime_ice.custom.yaml").toString(Charsets.UTF_8))
    }

    @Test
    fun nonDestructivePatchPreservesHandEditedCustomYamlAndSiblingFiles() {
        val userMain =
            """
            # Hand-written user rules for main schema
            patch:
              menu/page_size: 9
              translator/enable_user_dict: false
            """.trimIndent() + "\n"
        val userFlypy =
            """
            # Hand-written user rules for flypy
            patch:
              menu/page_size: 7
            """.trimIndent() + "\n"
        val existing =
            mapOf(
                "songyan_pinyin.custom.yaml" to userMain.toByteArray(),
                "songyan_flypy.custom.yaml" to userFlypy.toByteArray(),
            )
        val settings =
            SongyanPinyinSettings(
                fuzzyPairs = listOf("uan-uang", "z-zh", "r-l"),
                scriptMode = SongyanPinyinSettings.ScriptMode.TRADITIONAL_TW,
                englishMixed = false,
                emojiEnabled = false,
                punctuationMode = SongyanPinyinSettings.PunctuationMode.ENGLISH_HALF,
                smartPairedPunctuation = false,
                quickDateTime = false,
            )

        val result =
            SongyanPinyinPatch.applyToFiles(
                existingFiles = existing,
                settings = settings,
                schemaIds = listOf("songyan_pinyin", "songyan_flypy", "songyan_t9"),
                packageReference = "songyan",
            )

        val mainOut = result.getValue("songyan_pinyin.custom.yaml").toString(Charsets.UTF_8)
        assertTrue(mainOut, mainOut.startsWith(userMain))
        assertTrue(mainOut, mainOut.contains("# Rx: songyan:songyan-pinyin-settings: {"))
        assertTrue(mainOut, mainOut.contains("fuzz/^zh/z/"))
        assertTrue(mainOut, mainOut.contains("fuzz/^r/l/"))
        assertTrue(mainOut, mainOut.contains("fuzz/uan(?!g)/uang/"))
        assertTrue(mainOut, mainOut.contains("\"traditionalization/opencc_config\": \"s2tw.json\""))
        assertTrue(mainOut, mainOut.contains("\"switches/@songyan_en/reset\": 0"))
        assertTrue(mainOut, mainOut.contains("\"switches/@emoji/reset\": 0"))
        assertTrue(mainOut, mainOut.contains("\"switches/@ascii_punct/reset\": 1"))
        assertTrue(mainOut, mainOut.contains("\"songyan_punct/paired_symbols\": false"))
        assertTrue(mainOut, mainOut.contains("\"songyan_quick_triggers/date_time\": false"))

        // Sibling double-pinyin keeps its own hand-written patch and also receives fuzzy + switches.
        val flypyOut = result.getValue("songyan_flypy.custom.yaml").toString(Charsets.UTF_8)
        assertTrue(flypyOut, flypyOut.startsWith(userFlypy))
        assertTrue(flypyOut, flypyOut.contains("fuzz/^zh/z/"))
        assertTrue(flypyOut, flypyOut.contains("\"switches/@songyan_en/reset\": 0"))

        // T9 receives shared switches but never alphabetic fuzzy rules.
        val t9Out = result.getValue("songyan_t9.custom.yaml").toString(Charsets.UTF_8)
        assertFalse(t9Out, t9Out.contains("speller/algebra"))
        assertTrue(t9Out, t9Out.contains("\"switches/@songyan_en/reset\": 0"))

        // Standalone settings artifact round-trips cleanly.
        val artifact = result.getValue(SongyanPinyinScheme.SETTINGS_FILE_NAME).toString(Charsets.UTF_8)
        assertEquals(settings.normalized(), SongyanPinyinPatch.parseSettingsYaml(artifact))
    }

    @Test
    fun userOwnedFeatureKeysAreNeverOverwrittenWhileOtherManagedFeaturesStillApply() {
        val userCustom =
            """
            patch:
              speller/algebra/+:
                - derive/^z/zh/
              traditionalization/opencc_config: custom.json
              menu/page_size: 8
            """.trimIndent() + "\n"
        val existing = mapOf("songyan_pinyin.custom.yaml" to userCustom.toByteArray())
        val settings =
            SongyanPinyinSettings(
                fuzzyPairs = listOf("z-zh", "n-l"),
                scriptMode = SongyanPinyinSettings.ScriptMode.TRADITIONAL_HK,
                englishMixed = false,
                emojiEnabled = true,
            )

        val owned = SongyanPinyinPatch.userOwnedFeatures(existing["songyan_pinyin.custom.yaml"], "songyan")
        assertEquals(
            setOf(
                SongyanPinyinSettings.FeatureGroup.FUZZY_PINYIN,
                SongyanPinyinSettings.FeatureGroup.SCRIPT_MODE,
            ),
            owned,
        )

        val result =
            SongyanPinyinPatch.applyToFiles(
                existingFiles = existing,
                settings = settings,
                schemaIds = listOf("songyan_pinyin"),
                packageReference = "songyan",
            )
        val out = result.getValue("songyan_pinyin.custom.yaml").toString(Charsets.UTF_8)
        // User hand-written patch stays intact at top of file.
        assertTrue(out, out.startsWith(userCustom))
        // Managed block yields on fuzzy and script mode, while still applying non-conflicting toggles.
        val managedBlock = out.substringAfter("# Rx: songyan:songyan-pinyin-settings: {")
        assertFalse(managedBlock, managedBlock.contains("speller/algebra"))
        assertFalse(managedBlock, managedBlock.contains("traditionalization"))
        assertTrue(managedBlock, managedBlock.contains("\"switches/@songyan_en/reset\": 0"))
        assertTrue(managedBlock, managedBlock.contains("\"switches/@emoji/reset\": 1"))
    }

    @Test
    fun repeatedSavesReplaceOnlyOurBlockAndPreserveForeignBlocks() {
        val initial =
            """
            # user comment
            patch:
              menu/page_size: 6
            __patch:
            # Rx: other:plugin: {
              - patch/+:
                  translator/enable_sentence: true
            # }
            """.trimIndent() + "\n"
        val first =
            SongyanPinyinPatch.applyToFiles(
                existingFiles = mapOf("songyan_pinyin.custom.yaml" to initial.toByteArray()),
                settings = SongyanPinyinSettings(fuzzyPairs = listOf("z-zh"), englishMixed = false),
                schemaIds = listOf("songyan_pinyin"),
                packageReference = "songyan",
            )
        val second =
            SongyanPinyinPatch.applyToFiles(
                existingFiles = first,
                settings = SongyanPinyinSettings(fuzzyPairs = listOf("n-l"), englishMixed = true),
                schemaIds = listOf("songyan_pinyin"),
                packageReference = "songyan",
            )
        val out = second.getValue("songyan_pinyin.custom.yaml").toString(Charsets.UTF_8)
        assertTrue(out, out.contains("# user comment"))
        assertTrue(out, out.contains("menu/page_size: 6"))
        assertTrue(out, out.contains("# Rx: other:plugin: {"))
        assertTrue(out, out.contains("translator/enable_sentence: true"))
        assertFalse(out, out.contains("fuzz/^zh/z/"))
        assertTrue(out, out.contains("fuzz/^n/l/"))
        assertEquals(1, out.split("# Rx: songyan:songyan-pinyin-settings: {").size - 1)
    }

    @Test
    fun unclosedManagedBlockFailsClosedAsUserOwned() {
        val damaged =
            "__patch:\n# Rx: songyan:songyan-pinyin-settings: {\n  - patch/+:\n      switches/@emoji/reset: 0\n"
        val owned = SongyanPinyinPatch.userOwnedFeatures(damaged.toByteArray(), "songyan")
        assertEquals(SongyanPinyinSettings.FeatureGroup.entries.toSet(), owned)
    }

    @Test
    fun jsonRoundTripNormalizesFuzzyPairOrderAndIgnoresUnknownPairs() {
        val raw = SongyanPinyinSettings(fuzzyPairs = listOf("uan-uang", "unknown-pair", "z-zh", "z-zh"))
        val decoded = SongyanPinyinSettings.decode(raw.encode())
        assertEquals(listOf("z-zh", "uan-uang"), decoded.fuzzyPairs)
        assertNotNull(SongyanPinyinSettings.FuzzyPair.byId("ian-iang"))
        assertEquals(11, SongyanPinyinSettings.FuzzyPair.ALL.size)
    }
}
