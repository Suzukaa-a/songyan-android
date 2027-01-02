package app.songyan.ime.deploy

import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.storage.SourceCatalog
import app.songyan.ime.storage.SourceKind
import app.songyan.ime.storage.SourceManifest
import app.songyan.ime.storage.SourceScheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DeployOverlaySnapshotTest {
    private class CountingOverlay(
        storage: app.songyan.ime.storage.AppStorage,
    ) : DeployOverlay(storage) {
        var providedCalls = 0
        var excludedCalls = 0

        override fun provided(
            manifest: SourceManifest,
            catalogSnapshot: SourceCatalog.Snapshot?,
        ): Map<String, File> {
            providedCalls++
            return super.provided(manifest, catalogSnapshot)
        }

        override fun excluded(
            manifest: SourceManifest,
            config: File,
        ): Set<String> {
            excludedCalls++
            return super.excluded(manifest, config)
        }
    }

    private fun setupSchemeAndData(
        storage: app.songyan.ime.storage.AppStorage,
        schemeId: String = "scheme-0123456789abcdef",
        dataId: String = "data-0123456789abcdef",
    ): Pair<SourceManifest, File> {
        val dataDir = storage.sourceDir(dataId).also { it.mkdirs() }
        File(dataDir, "shared.dict.yaml").writeText("---\nname: shared\nversion: \"1.0\"\n...\nhi\tni\n")
        SourceCatalog.write(
            dataDir,
            SourceManifest(
                sourceId = dataId,
                kind = SourceKind.DATA,
                displayName = "Shared Data",
                schemes = emptyList(),
                revision = "rev-data-1",
            ),
        )

        val schemeDir = storage.sourceDir(schemeId).also { it.mkdirs() }
        File(schemeDir, "default.yaml").writeText("schema_list:\n  - schema: demo\n")
        File(schemeDir, "demo.schema.yaml").writeText(
            """
            schema:
              schema_id: demo
              name: Demo
            engine:
              translators:
                - script_translator
            translator:
              dictionary: demo
            """.trimIndent(),
        )
        File(schemeDir, "demo.dict.yaml").writeText(
            "---\nname: demo\nversion: \"1.0\"\nimport_tables:\n  - shared\n...\nhello\tma\n",
        )
        val manifest =
            SourceManifest(
                sourceId = schemeId,
                kind = SourceKind.SCHEME,
                displayName = "Demo",
                schemes = listOf(SourceScheme("demo", "Demo")),
                revision = "rev-scheme-1",
            )
        SourceCatalog.write(schemeDir, manifest)

        // Applied user config containing both a normal patch and an unconfirmed Lua script.
        val appliedConfig = storage.appliedConfigDir(schemeId).also { it.mkdirs() }
        File(appliedConfig, "demo.custom.yaml").writeText("patch:\n  menu/page_size: 8\n")
        File(appliedConfig, "lua/unconfirmed.lua").apply {
            parentFile?.mkdirs()
            writeText("return {}\n")
        }

        return manifest to appliedConfig
    }

    @Test
    fun preparedDigestAndWriteMatchUncachedOutputsAndComputeOnce() {
        val storage = DeployFixtures.storage()
        val (manifest, configDir) = setupSchemeAndData(storage)
        val sourceDir = storage.sourceDir(manifest.sourceId)
        val features = EngineFeatureSettings()

        val counting = CountingOverlay(storage)
        val prepared = counting.prepare(manifest, configDir)
        val cachedDigest = counting.digest(prepared, features)
        val cachedWorkDir = File(storage.rimeRoot, "work-cached")
        val cachedConfigured = counting.write(sourceDir, prepared, cachedWorkDir, features)

        assertEquals(1, counting.providedCalls)
        assertEquals(1, counting.excludedCalls)

        val uncached = DeployOverlay(storage)
        val uncachedDigest = uncached.digest(manifest, features, configDir)
        val uncachedWorkDir = File(storage.rimeRoot, "work-uncached")
        val uncachedConfigured = uncached.write(sourceDir, manifest, uncachedWorkDir, configDir, features)

        assertEquals(uncachedDigest, cachedDigest)
        assertEquals(
            uncachedConfigured.map { it.relativeTo(uncachedWorkDir).path }.sorted(),
            cachedConfigured.map { it.relativeTo(cachedWorkDir).path }.sorted(),
        )
        assertTrue(File(cachedWorkDir, "shared.dict.yaml").isFile)
        assertTrue(File(cachedWorkDir, "demo.custom.yaml").isFile)
        assertFalse(File(cachedWorkDir, "lua/unconfirmed.lua").exists())
        assertEquals(
            File(uncachedWorkDir, "shared.dict.yaml").readText(),
            File(cachedWorkDir, "shared.dict.yaml").readText(),
        )
        assertEquals(
            File(uncachedWorkDir, "demo.custom.yaml").readText(),
            File(cachedWorkDir, "demo.custom.yaml").readText(),
        )
    }

    @Test
    fun activateSourceComputesProvidedAndExcludedOncePerDeployTransaction() =
        runTest {
            val storage = DeployFixtures.storage()
            val (manifest, _) = setupSchemeAndData(storage)
            val runner = DeployFixtures.FakeRunner()
            val coordinator = DeployFixtures.coordinator(storage, runner)
            val counting = CountingOverlay(storage)
            coordinator.overlay = counting

            val record = coordinator.activateSource(manifest.sourceId).getOrThrow()

            assertEquals(manifest.sourceId, record.sourceId)
            assertEquals(1, counting.providedCalls)
            assertEquals(1, counting.excludedCalls)
        }

    @Test
    fun installDataPackageRefreshActiveComputesProvidedAndExcludedOncePerDeployTransaction() =
        runTest {
            val storage = DeployFixtures.storage()
            val schemeId = "scheme-0123456789abcdef"
            val schemeDir = storage.sourceDir(schemeId).also { it.mkdirs() }
            File(schemeDir, "default.yaml").writeText("schema_list:\n  - schema: demo\n")
            File(schemeDir, "demo.schema.yaml").writeText(
                """
                schema:
                  schema_id: demo
                  name: Demo
                engine:
                  translators:
                    - script_translator
                translator:
                  dictionary: demo
                """.trimIndent(),
            )
            File(schemeDir, "demo.dict.yaml").writeText(
                "---\nname: demo\nversion: \"1.0\"\nimport_tables:\n  - shared\n...\nhello\tma\n",
            )
            val manifest =
                SourceManifest(
                    sourceId = schemeId,
                    kind = SourceKind.SCHEME,
                    displayName = "Demo",
                    schemes = listOf(SourceScheme("demo", "Demo")),
                    revision = "rev-scheme-1",
                )
            SourceCatalog.write(schemeDir, manifest)
            val appliedConfig = storage.appliedConfigDir(schemeId).also { it.mkdirs() }
            File(appliedConfig, "demo.custom.yaml").writeText("patch:\n  menu/page_size: 8\n")

            val runner = DeployFixtures.FakeRunner()
            val coordinator = DeployFixtures.coordinator(storage, runner)
            // First activate without the data package.
            coordinator.activateSource(schemeId).getOrThrow()

            // Now instrument overlay and install the data package that triggers refreshActiveLocked().
            val counting = CountingOverlay(storage)
            coordinator.overlay = counting

            val stagedDir = File(storage.importStagingDir, "data-stage").also { it.mkdirs() }
            File(stagedDir, "shared.dict.yaml").writeText("---\nname: shared\nversion: \"1.0\"\n...\nhi\tni\n")
            val dataBuilt =
                BuiltSource(
                    directory = stagedDir,
                    manifest =
                        SourceManifest(
                            sourceId = "data-0123456789abcdef",
                            kind = SourceKind.DATA,
                            displayName = "Shared Data",
                            schemes = emptyList(),
                            revision = "rev-data-1",
                        ),
                )

            coordinator.installDataPackage(dataBuilt).getOrThrow()

            assertEquals(1, counting.providedCalls)
            assertEquals(1, counting.excludedCalls)
        }
}
