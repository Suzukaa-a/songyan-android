package app.songyan.ime.storage

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourceCatalogSnapshotTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun snapshotPartitionsSourcesAndDataWithIdenticalOrderToListAndListData() {
        val storage = AppStorage(temp.newFolder("files"))
        val catalog = SourceCatalog(storage)

        val builtin =
            SourceManifest(
                sourceId = SourceIds.BUILTIN,
                kind = SourceKind.BUILTIN,
                displayName = "Builtin",
                schemes = BuiltinSchemes.IDS.map { SourceScheme(it, it) },
                revision = "rev-builtin",
            )
        val schemeB =
            SourceManifest(
                sourceId = "scheme-bbbbbbbbbbbbbbbb",
                kind = SourceKind.SCHEME,
                displayName = "Scheme B",
                schemes = listOf(SourceScheme("b", "B")),
                revision = "rev-b",
            )
        val schemeA =
            SourceManifest(
                sourceId = "scheme-aaaaaaaaaaaaaaaa",
                kind = SourceKind.SCHEME,
                displayName = "Scheme A",
                schemes = listOf(SourceScheme("a", "A")),
                revision = "rev-a",
            )
        val dataB =
            SourceManifest(
                sourceId = "data-bbbbbbbbbbbbbbbb",
                kind = SourceKind.DATA,
                displayName = "Data B",
                schemes = emptyList(),
                revision = "rev-data-b",
            )
        val dataA =
            SourceManifest(
                sourceId = "data-aaaaaaaaaaaaaaaa",
                kind = SourceKind.DATA,
                displayName = "Data A",
                schemes = emptyList(),
                revision = "rev-data-a",
            )

        for (manifest in listOf(schemeB, dataB, builtin, dataA, schemeA)) {
            val dir = storage.sourceDir(manifest.sourceId).also { it.mkdirs() }
            SourceCatalog.write(dir, manifest)
        }

        val snapshot = catalog.snapshot()
        assertEquals(catalog.list(), snapshot.sources)
        assertEquals(catalog.listData(), snapshot.data)
        assertEquals(listOf(builtin, schemeA, schemeB), snapshot.sources)
        assertEquals(listOf(dataA, dataB), snapshot.data)
        assertEquals(listOf(builtin, dataA, dataB, schemeA, schemeB), snapshot.all)
    }
}
