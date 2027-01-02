package app.songyan.ime.deploy

import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.storage.SourceCatalog
import app.songyan.ime.storage.SourceKind
import app.songyan.ime.storage.SourceManifest
import app.songyan.ime.storage.SourceScheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.system.measureNanoTime

/**
 * Multi-package fixture benchmark for [DeployOverlay] and [DeploymentCoordinator].
 */
class OverlaySnapshotBenchmarkTest {
    @Test
    fun benchmarkMultiPackageDeployAndOverlay() =
        runTest {
            val storage = DeployFixtures.storage()
            val runner = DeployFixtures.FakeRunner()
            val coordinator = DeployFixtures.coordinator(storage, runner)

            // Install 5 data packages providing a 5-hop transitive dependency chain
            val hops = 5
            for (h in 1..hops) {
                val dataId = "data-000000000000000$h"
                val dataDir = storage.sourceDir(dataId).also { it.mkdirs() }
                val nextDict = if (h < hops) "shared_hop_${h + 1}" else null
                File(dataDir, "shared_hop_$h.dict.yaml").writeText(
                    buildString {
                        appendLine("---")
                        appendLine("name: shared_hop_$h")
                        appendLine("version: \"1.0\"")
                        if (nextDict != null) {
                            appendLine("import_tables:")
                            appendLine("  - $nextDict")
                        }
                        appendLine("...")
                        appendLine("word$h\tcode$h")
                    },
                )
                SourceCatalog.write(
                    dataDir,
                    SourceManifest(
                        sourceId = dataId,
                        kind = SourceKind.DATA,
                        displayName = "Data $h",
                        schemes = emptyList(),
                        revision = "rev-data-$h",
                    ),
                )
            }

            // Install a scheme package with 8 schemas referencing shared_hop_1
            val schemeId = "scheme-0123456789abcdef"
            val schemeDir = storage.sourceDir(schemeId).also { it.mkdirs() }
            File(schemeDir, "default.yaml").writeText(
                buildString {
                    appendLine("schema_list:")
                    appendLine("  - schema: primary")
                    for (i in 1..7) {
                        appendLine("  - schema: sub_$i")
                    }
                },
            )
            File(schemeDir, "primary.schema.yaml").writeText(
                """
                schema:
                  schema_id: primary
                  name: Primary
                engine:
                  translators:
                    - script_translator
                translator:
                  dictionary: primary
                """.trimIndent(),
            )
            File(schemeDir, "primary.dict.yaml").writeText(
                """
                ---
                name: primary
                version: "1.0"
                import_tables:
                  - shared_hop_1
                ...
                hello	ni
                """.trimIndent(),
            )
            for (i in 1..7) {
                File(schemeDir, "sub_$i.schema.yaml").writeText(
                    """
                    schema:
                      schema_id: sub_$i
                      name: Sub $i
                    engine:
                      translators:
                        - script_translator
                    translator:
                      dictionary: sub_$i
                    """.trimIndent(),
                )
                File(schemeDir, "sub_$i.dict.yaml").writeText(
                    """
                    ---
                    name: sub_$i
                    version: "1.0"
                    ...
                    sub$i	s$i
                    """.trimIndent(),
                )
            }
            val manifest =
                SourceManifest(
                    sourceId = schemeId,
                    kind = SourceKind.SCHEME,
                    displayName = "Primary",
                    schemes =
                        listOf(SourceScheme("primary", "Primary")) +
                            (1..7).map { SourceScheme("sub_$it", "Sub $it") },
                    revision = "rev-scheme-1",
                )
            SourceCatalog.write(schemeDir, manifest)

            // Warmup
            val overlay = DeployOverlay(storage)
            repeat(2) {
                overlay.digest(manifest, EngineFeatureSettings())
            }

            // Benchmark activateSource (cold deploy) repeated with fresh revision each time
            val iterations = 10
            val elapsedNs =
                measureNanoTime {
                    repeat(iterations) { idx ->
                        val updated = manifest.copy(revision = "rev-scheme-$idx")
                        SourceCatalog.write(schemeDir, updated)
                        val result = coordinator.activateSource(schemeId).getOrThrow()
                        assertTrue(result.revision.startsWith("rev-scheme-$idx+"))
                    }
                }
            val avgMs = elapsedNs / 1_000_000.0 / iterations
            println(
                "BENCHMARK activateSource: hops=$hops iterations=$iterations " +
                    "avgMs=${"%.3f".format(avgMs)} totalMs=${"%.3f".format(elapsedNs / 1_000_000.0)}",
            )
            assertEquals(hops, overlay.provided(manifest).size)
        }
}
