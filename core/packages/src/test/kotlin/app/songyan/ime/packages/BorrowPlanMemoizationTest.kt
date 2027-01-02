package app.songyan.ime.packages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BorrowPlanMemoizationTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun borrowPlanReadsEachOwnAndBorrowedFileAtMostOnceAcrossMultiHopIterations() {
        val target = temp.newFolder("target")
        val providers = temp.newFolder("providers")

        File(target, "default.yaml").writeText(
            """
            schema_list:
              - schema: primary
            """.trimIndent(),
        )
        File(target, "default.custom.yaml").writeText(
            """
            patch:
              schema_list:
                - schema: primary
            """.trimIndent(),
        )
        File(target, "primary.schema.yaml").writeText(
            """
            schema:
              schema_id: primary
              name: Primary
              dependencies:
                - lookup_hop1
            engine:
              translators:
                - script_translator
                - reverse_lookup_translator
                - lua_translator@*entry_mod
            translator:
              dictionary: primary
            reverse_lookup:
              dictionary: lookup_hop1
            simplifier:
              opencc_config: s2t.json
            """.trimIndent(),
        )
        File(target, "primary.custom.yaml").writeText(
            """
            patch:
              menu/page_size: 7
            """.trimIndent(),
        )
        File(target, "primary.dict.yaml").writeText(
            """
            ---
            name: primary
            version: "1.0"
            import_tables:
              - base_hop1
            ...
            hello	ni
            """.trimIndent(),
        )

        // Multi-hop transitive chain across schemas, dictionaries, Lua, and OpenCC
        File(providers, "lookup_hop1.schema.yaml").writeText(
            """
            schema:
              schema_id: lookup_hop1
              dependencies:
                - lookup_hop2
            engine:
              translators:
                - script_translator
            translator:
              dictionary: lookup_hop1
            """.trimIndent(),
        )
        File(providers, "lookup_hop1.dict.yaml").writeText(
            """
            ---
            name: lookup_hop1
            version: "1.0"
            import_tables:
              - lookup_hop2
            ...
            a	b
            """.trimIndent(),
        )
        File(providers, "lookup_hop2.schema.yaml").writeText(
            """
            schema:
              schema_id: lookup_hop2
            engine:
              translators:
                - script_translator
            translator:
              dictionary: lookup_hop2
            """.trimIndent(),
        )
        File(providers, "lookup_hop2.dict.yaml").writeText(
            """
            ---
            name: lookup_hop2
            version: "1.0"
            ...
            c	d
            """.trimIndent(),
        )
        File(providers, "base_hop1.dict.yaml").writeText(
            """
            ---
            name: base_hop1
            version: "1.0"
            import_tables:
              - base_hop2
            ...
            e	f
            """.trimIndent(),
        )
        File(providers, "base_hop2.dict.yaml").writeText(
            """
            ---
            name: base_hop2
            version: "1.0"
            use_preset_vocabulary: true
            ...
            g	h
            """.trimIndent(),
        )
        File(providers, "essay.txt").writeText("word\t10\n")
        File(providers, "lua/entry_mod.lua").apply {
            parentFile.mkdirs()
            writeText("local helper = require(\"helper_mod\")\nreturn {}\n")
        }
        File(providers, "lua/helper_mod.lua").apply {
            parentFile.mkdirs()
            writeText("return {}\n")
        }
        File(providers, "opencc/s2t.json").apply {
            parentFile.mkdirs()
            writeText("""{"segmentation":{"dict":{"file":"s2t.ocd2"}}}""")
        }
        File(providers, "opencc/s2t.ocd2").apply {
            parentFile.mkdirs()
            writeText("ocd2")
        }

        val readCounts = HashMap<File, Int>()
        val countingReader: (File) -> ByteArray? = { file ->
            readCounts[file] = (readCounts[file] ?: 0) + 1
            file.readBytes()
        }
        val provider: (String) -> File? = { path -> File(providers, path).takeIf { it.isFile } }

        val borrowed = SchemePackageImportBuilder.borrowPlan(target, provider, readFile = countingReader)
        val uninstrumented = SchemePackageImportBuilder.borrowPlan(target, provider)

        assertEquals(uninstrumented, borrowed)
        assertEquals(
            setOf(
                "base_hop1.dict.yaml",
                "base_hop2.dict.yaml",
                "essay.txt",
                "lookup_hop1.dict.yaml",
                "lookup_hop1.schema.yaml",
                "lookup_hop2.dict.yaml",
                "lookup_hop2.schema.yaml",
                "lua/entry_mod.lua",
                "lua/helper_mod.lua",
                "opencc/s2t.json",
                "opencc/s2t.ocd2",
            ),
            borrowed.keys,
        )

        // Regression assertion: no file may be read or parsed more than once across fixed-point iterations.
        val reReadFiles = readCounts.filterValues { it > 1 }
        assertTrue(
            "Expected every file to be read at most once, but re-read: $reReadFiles",
            reReadFiles.isEmpty(),
        )
        assertEquals(1, readCounts[File(target, "default.yaml")])
        assertEquals(1, readCounts[File(target, "default.custom.yaml")])
        assertEquals(1, readCounts[File(target, "primary.schema.yaml")])
        assertEquals(1, readCounts[File(target, "primary.custom.yaml")])
        assertEquals(1, readCounts[File(target, "primary.dict.yaml")])
        assertEquals(1, readCounts[File(providers, "lookup_hop1.schema.yaml")])
        assertEquals(1, readCounts[File(providers, "lua/entry_mod.lua")])
        assertEquals(1, readCounts[File(providers, "opencc/s2t.json")])
    }

    @Test
    fun conditionalIncludeIsFollowedWhenBorrowedOnALaterIterationWithoutReReadingReferrer() {
        val target = temp.newFolder("cond-target")
        val providers = temp.newFolder("cond-providers")

        File(target, "main.schema.yaml").writeText(
            """
            schema:
              schema_id: main
            engine:
              translators:
                - script_translator
            translator:
              dictionary: main
              __include: extra:/node?
            __patch:
              - trigger:/node
            """.trimIndent(),
        )
        File(target, "main.dict.yaml").writeText("---\nname: main\n...\na\tb\n")

        // Iteration 1 borrows trigger.yaml, which requires extra.yaml.
        // Iteration 2 borrows extra.yaml, so main.schema.yaml's conditional include `extra:/node?` now matches,
        // and extra.yaml requires leaf.dict.yaml!
        File(providers, "trigger.yaml").writeText("__include: extra:/node\n")
        File(providers, "extra.yaml").writeText("node:\n  dictionary: leaf\n")
        File(providers, "leaf.dict.yaml").writeText("---\nname: leaf\n...\nx\ty\n")

        val readCounts = HashMap<File, Int>()
        val borrowed =
            SchemePackageImportBuilder.borrowPlan(
                target = target,
                provide = { path -> File(providers, path).takeIf { it.isFile } },
                readFile = { file ->
                    readCounts[file] = (readCounts[file] ?: 0) + 1
                    file.readBytes()
                },
            )

        assertEquals(setOf("extra.yaml", "leaf.dict.yaml", "trigger.yaml"), borrowed.keys)
        assertTrue(readCounts.values.all { it == 1 })
    }

    @Test
    fun invalidDefaultCustomStillReturnsNullFromListedSchemaIdsAndThrowsInClosure() {
        val files =
            mapOf(
                "default.yaml" to "schema_list:\n  - schema: demo\n".toByteArray(),
                "default.custom.yaml" to "patch: [unterminated\n".toByteArray(),
                "demo.schema.yaml" to "schema:\n  schema_id: demo\n".toByteArray(),
            )
        val readCounts = HashMap<String, Int>()
        val deps =
            SchemeSourceDependencies(files.keys) { path ->
                readCounts[path] = (readCounts[path] ?: 0) + 1
                files[path]
            }

        assertNull(deps.listedSchemaIds())
        try {
            deps.closure()
            fail("Expected Invalid on malformed default.custom.yaml")
        } catch (error: SchemeSourceDependencies.Invalid) {
            assertEquals("default.custom.yaml", error.path)
            assertFalse(error.encoding)
        }
        assertEquals(1, readCounts["default.yaml"])
        assertEquals(1, readCounts["default.custom.yaml"])
    }
}
