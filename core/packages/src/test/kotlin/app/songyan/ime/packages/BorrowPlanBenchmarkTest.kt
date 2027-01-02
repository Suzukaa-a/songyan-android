package app.songyan.ime.packages

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.system.measureNanoTime

/**
 * Multi-hop transitive dependency fixture benchmark for [SchemePackageImportBuilder.borrowPlan].
 * Records wall-clock time across repeated runs on a multi-package fixture.
 */
class BorrowPlanBenchmarkTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun benchmarkMultiHopBorrowPlan() {
        val target = temp.newFolder("target")
        val providers = temp.newFolder("providers")

        // Create a target package with multiple schemas, dictionaries, and configs
        File(target, "default.yaml").writeText(
            buildString {
                appendLine("schema_list:")
                appendLine("  - schema: main")
                for (i in 1..12) {
                    appendLine("  - schema: extra_$i")
                }
            },
        )
        File(target, "main.schema.yaml").writeText(
            """
            schema:
              schema_id: main
              name: Main
              dependencies:
                - hop_1
            switches:
              - name: ascii_mode
            engine:
              processors:
                - ascii_composer
              translators:
                - script_translator
                - reverse_lookup_translator
            translator:
              dictionary: main
            reverse_lookup:
              dictionary: hop_1
            """.trimIndent(),
        )
        File(target, "main.dict.yaml").writeText(
            """
            ---
            name: main
            version: "1.0"
            import_tables:
              - dict_hop_1
            ...
            word	code
            """.trimIndent(),
        )
        // Add 12 extra own schemas and dicts to simulate a realistic multi-schema package
        for (i in 1..12) {
            File(target, "extra_$i.schema.yaml").writeText(
                """
                schema:
                  schema_id: extra_$i
                  name: Extra $i
                engine:
                  translators:
                    - script_translator
                translator:
                  dictionary: extra_$i
                """.trimIndent(),
            )
            File(target, "extra_$i.dict.yaml").writeText(
                """
                ---
                name: extra_$i
                version: "1.0"
                ...
                alpha	a
                """.trimIndent(),
            )
        }

        // Build a 6-hop transitive dependency chain in provider packages
        val hops = 6
        for (h in 1..hops) {
            val nextSchema = if (h < hops) "hop_${h + 1}" else null
            val nextDict = if (h < hops) "dict_hop_${h + 1}" else null
            val nextLua = if (h < hops) "mod_${h + 1}" else null
            File(providers, "hop_$h.schema.yaml").writeText(
                buildString {
                    appendLine("schema:")
                    appendLine("  schema_id: hop_$h")
                    if (nextSchema != null) {
                        appendLine("  dependencies:")
                        appendLine("    - $nextSchema")
                    }
                    appendLine("engine:")
                    appendLine("  translators:")
                    appendLine("    - script_translator")
                    if (nextLua != null) {
                        appendLine("    - lua_translator@*mod_$h")
                    }
                    appendLine("translator:")
                    appendLine("  dictionary: hop_$h")
                },
            )
            File(providers, "hop_$h.dict.yaml").writeText(
                buildString {
                    appendLine("---")
                    appendLine("name: hop_$h")
                    appendLine("version: \"1.0\"")
                    if (nextDict != null) {
                        appendLine("import_tables:")
                        appendLine("  - $nextDict")
                    }
                    appendLine("...")
                    appendLine("entry\tcode")
                },
            )
            File(providers, "dict_hop_$h.dict.yaml").writeText(
                buildString {
                    appendLine("---")
                    appendLine("name: dict_hop_$h")
                    appendLine("version: \"1.0\"")
                    if (nextDict != null) {
                        appendLine("import_tables:")
                        appendLine("  - $nextDict")
                    }
                    appendLine("...")
                    appendLine("entry\tcode")
                },
            )
            if (nextLua != null) {
                File(providers, "lua/mod_$h.lua").apply {
                    parentFile.mkdirs()
                    writeText("local next_mod = require(\"$nextLua\")\nreturn {}\n")
                }
            } else {
                File(providers, "lua/mod_$h.lua").apply {
                    parentFile.mkdirs()
                    writeText("return {}\n")
                }
            }
        }

        val provider: (String) -> File? = { path -> File(providers, path).takeIf { it.isFile } }

        // Warmup
        repeat(3) {
            SchemePackageImportBuilder.borrowPlan(target, provider)
        }

        val iterations = 20
        var lastResult: Map<String, File> = emptyMap()
        val elapsedNs =
            measureNanoTime {
                repeat(iterations) {
                    lastResult = SchemePackageImportBuilder.borrowPlan(target, provider)
                }
            }
        val avgMs = elapsedNs / 1_000_000.0 / iterations
        println(
            "BENCHMARK borrowPlan: hops=$hops borrowed=${lastResult.size} " +
                "avgMs=${"%.3f".format(avgMs)} totalMs=${"%.3f".format(elapsedNs / 1_000_000.0)}",
        )
        // 6 hop schemas + 6 hop dicts + 6 dict_hop dicts + 6 lua modules = 24 borrowed files
        assertEquals(24, lastResult.size)
    }
}
