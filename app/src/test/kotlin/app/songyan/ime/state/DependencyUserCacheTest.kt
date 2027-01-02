package app.songyan.ime.state

import app.songyan.ime.deploy.DeployOverlay
import app.songyan.ime.storage.AppStorage
import app.songyan.ime.storage.BuiltinSchemes
import app.songyan.ime.storage.SourceCatalog
import app.songyan.ime.storage.SourceIds
import app.songyan.ime.storage.SourceKind
import app.songyan.ime.storage.SourceManifest
import app.songyan.ime.storage.SourceScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DependencyUserCacheTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun reusesMemoizedDependencyUserUntilInstalledPackagesOrActiveSourceChange() {
        val storage = AppStorage(temp.newFolder("files"))
        val catalog = SourceCatalog(storage)

        val schemeAId = "scheme-aaaaaaaaaaaaaaaa"
        val schemeADir = storage.sourceDir(schemeAId).also { it.mkdirs() }
        File(schemeADir, "default.yaml").writeText("schema_list:\n  - schema: alpha\n")
        File(schemeADir, "alpha.schema.yaml").writeText(
            "schema:\n  schema_id: alpha\nengine:\n  translators:\n    - script_translator\ntranslator:\n  dictionary: alpha\n",
        )
        File(schemeADir, "alpha.dict.yaml").writeText(
            "---\nname: alpha\nversion: \"1.0\"\nimport_tables:\n  - shared\n...\na\tb\n",
        )
        val schemeA =
            SourceManifest(
                sourceId = schemeAId,
                kind = SourceKind.SCHEME,
                displayName = "Alpha",
                schemes = listOf(SourceScheme("alpha", "Alpha")),
                revision = "rev-a-1",
            )
        SourceCatalog.write(schemeADir, schemeA)

        val dataId = "data-0000000000000001"
        val dataDir = storage.sourceDir(dataId).also { it.mkdirs() }
        val sharedDict =
            File(dataDir, "shared.dict.yaml").apply {
                writeText("---\nname: shared\nversion: \"1.0\"\n...\nc\td\n")
            }
        val dataManifest =
            SourceManifest(
                sourceId = dataId,
                kind = SourceKind.DATA,
                displayName = "Shared",
                schemes = emptyList(),
                revision = "rev-data-1",
            )
        SourceCatalog.write(dataDir, dataManifest)

        var overlayCalls = 0
        val cache =
            DependencyUserCache(storage) { manifest, snapshot ->
                overlayCalls++
                DeployOverlay(storage).provided(manifest, snapshot)
            }

        // First read computes provided() once.
        val snap1 = catalog.snapshot()
        val first = cache.resolve(schemeA, snap1)
        assertEquals(1, overlayCalls)
        assertEquals("Alpha", first?.name)
        assertEquals(listOf(sharedDict.canonicalFile), first?.provided)

        // Repeated refreshes with unchanged installed packages skip DeployOverlay.provided().
        val second = cache.resolve(schemeA, catalog.snapshot())
        val third = cache.resolve(schemeA, catalog.snapshot())
        assertEquals(1, overlayCalls)
        assertEquals(first, second)
        assertEquals(first, third)

        // Updating a data package revision invalidates the cache.
        SourceCatalog.write(dataDir, dataManifest.copy(revision = "rev-data-2"))
        cache.resolve(schemeA, catalog.snapshot())
        assertEquals(2, overlayCalls)

        // Unchanged again -> cache hit.
        cache.resolve(schemeA, catalog.snapshot())
        assertEquals(2, overlayCalls)

        // Adding another installed scheme invalidates the cache.
        val schemeBId = "scheme-bbbbbbbbbbbbbbbb"
        val schemeBDir = storage.sourceDir(schemeBId).also { it.mkdirs() }
        File(schemeBDir, "default.yaml").writeText("schema_list:\n  - schema: beta\n")
        File(schemeBDir, "beta.schema.yaml").writeText("schema:\n  schema_id: beta\n")
        val schemeB =
            SourceManifest(
                sourceId = schemeBId,
                kind = SourceKind.SCHEME,
                displayName = "Beta",
                schemes = listOf(SourceScheme("beta", "Beta")),
                revision = "rev-b-1",
            )
        SourceCatalog.write(schemeBDir, schemeB)
        cache.resolve(schemeA, catalog.snapshot())
        assertEquals(3, overlayCalls)

        // Switching active scheme sourceId invalidates the cache.
        val betaUser = cache.resolve(schemeB, catalog.snapshot())
        assertEquals(4, overlayCalls)
        assertEquals("Beta", betaUser?.name)
        assertEquals(emptyList<File>(), betaUser?.provided)

        // Changing a package's kind invalidates the cache.
        val mutatedSnapshot =
            catalog.snapshot().let { snap ->
                snap.copy(all = snap.all.map { if (it.sourceId == dataId) it.copy(kind = SourceKind.SCHEME) else it })
            }
        cache.resolve(schemeB, mutatedSnapshot)
        assertEquals(5, overlayCalls)

        // Non-scheme active manifest returns null without invoking DeployOverlay.provided().
        val builtin =
            SourceManifest(
                sourceId = SourceIds.BUILTIN,
                kind = SourceKind.BUILTIN,
                displayName = "Builtin",
                schemes = BuiltinSchemes.IDS.map { SourceScheme(it, it) },
                revision = "rev-builtin",
            )
        assertNull(cache.resolve(builtin, catalog.snapshot()))
        assertEquals(5, overlayCalls)
    }
}
