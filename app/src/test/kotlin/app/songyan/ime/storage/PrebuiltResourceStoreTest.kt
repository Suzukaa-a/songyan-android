package app.songyan.ime.storage

import app.songyan.ime.deploy.CompiledReuse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PrebuiltResourceStoreTest {
    private val files = Files.createTempDirectory("compiled-store").toFile()
    private val storage = AppStorage(files).also { it.ensureBaseDirectories() }
    private val publisher = GenerationPublisher(storage)

    private fun source(
        revision: String,
        value: String,
    ): File {
        val source = storage.sourceDir("scheme-kagiroi").also { it.mkdirs() }
        File(source, "default.yaml").writeText("schema_list:\n  - schema: kagiroi\n")
        File(source, "kagiroi.schema.yaml").writeText("schema:\n  schema_id: kagiroi\n")
        File(source, "build").mkdirs()
        File(source, "build/kagiroi.table.bin").writeText(value)
        SourceCatalog.write(
            source,
            SourceManifest(
                "scheme-kagiroi",
                SourceKind.SCHEME,
                "日本語",
                listOf(SourceScheme("kagiroi", "日本語")),
                revision,
            ),
        )
        return source
    }

    private fun publish(
        source: File,
        revision: String,
        deployed: String? = null,
    ): PublicationRecord {
        val work = Files.createTempDirectory(files.toPath(), "work").toFile()
        File(work, "default.yaml").writeText("compiled: true\n")
        File(work, "kagiroi.schema.yaml").writeText("schema:\n  schema_id: kagiroi\n")
        if (deployed == null) {
            File(source, "build/kagiroi.table.bin").copyTo(File(work, "kagiroi.table.bin"))
        } else {
            File(work, "kagiroi.table.bin").writeText(deployed)
        }
        return publisher.publish(source, work, "scheme-kagiroi", "kagiroi", revision)
    }

    private fun table(record: PublicationRecord): File =
        File(storage.generationDir(record.generation), "build/kagiroi.table.bin")

    @Test
    fun identicalRebuiltTablesShareThePreviousImmutableOutput() {
        val source = source("one", "original")
        val first = publish(source, "one", "rebuilt")
        // The keyboard is still running the earlier publication.
        GenerationLease(storage).hold(listOf(first.generation))
        val second = publish(source, "two", "rebuilt")
        assertEquals("original", File(source, "build/kagiroi.table.bin").readText())
        assertTrue(Files.isSameFile(table(first).toPath(), table(second).toPath()))
    }

    @Test
    fun aSourceUpdateDoesNotChangeThePreviousPublication() {
        val old = source("one", "old table")
        val first = publish(old, "one")
        // The keyboard is still running the earlier publication.
        GenerationLease(storage).hold(listOf(first.generation))
        Files.move(old.toPath(), File(files, "retired-source").toPath())
        val replacement = source("two", "new table")
        val second = publish(replacement, "two")
        assertEquals("old table", table(first).readText())
        assertEquals("new table", table(second).readText())
        assertTrue(publisher.isComplete(first))
        assertTrue(publisher.isComplete(second))
    }

    @Test
    fun aTransferredSourceCanRecoverReferencesFromItsExistingManifest() {
        val source = source("one", "original")
        val publication = publish(source, "one")
        val input = File(source, "build/kagiroi.table.bin")
        assertTrue(Files.isSymbolicLink(input.toPath()))
        Files.delete(input.toPath())
        // Device transfer keeps source inputs and their pool; generated publications are excluded.
        Files.move(storage.versionsDir.toPath(), File(files, "untransferred-generations").toPath())
        publisher.prune(publication)
        val build = CompiledReuse.prebuiltBuild(source)
        assertEquals("original", File(build, "kagiroi.table.bin").readText())
    }

    @Test
    fun pruningOldGenerationsReclaimsTheirUnreferencedInputVersion() {
        val old = source("one", "old")
        val first = publish(old, "one")
        val oldBytes = table(first).canonicalFile
        Files.move(old.toPath(), File(files, "retired-source").toPath())
        val current = source("two", "new")
        val second = publish(current, "two")
        // The keyboard is still running the earlier publication.
        GenerationLease(storage).hold(listOf(second.generation))
        val third = publish(current, "three")
        assertFalse(table(first).exists())
        assertFalse(oldBytes.exists())
        assertEquals("new", table(second).readText())
        assertEquals("new", table(third).readText())
        assertTrue(publisher.isComplete(third))
    }

    @Test
    fun compiledTablesWithoutPrebuiltSourceAreDeduplicatedAcrossGenerations() {
        val source =
            storage.sourceDir("scheme-songyan-pinyin").also { dir ->
                dir.mkdirs()
                File(dir, "default.yaml").writeText("schema_list:\n  - schema: songyan_pinyin\n")
                File(dir, "songyan_pinyin.schema.yaml").writeText("schema:\n  schema_id: songyan_pinyin\n")
                SourceCatalog.write(
                    dir,
                    SourceManifest(
                        "scheme-songyan-pinyin",
                        SourceKind.SCHEME,
                        "松烟拼音",
                        listOf(SourceScheme("songyan_pinyin", "松烟拼音")),
                        "r1",
                    ),
                )
            }
        val work1 =
            Files.createTempDirectory(files.toPath(), "work1").toFile().also { dir ->
                File(dir, "default.yaml").writeText("compiled: true\n")
                File(dir, "songyan_pinyin.schema.yaml").writeText("schema:\n  schema_id: songyan_pinyin\n")
                File(dir, "songyan_base.table.bin").writeText("big-table-bytes")
            }
        val first = publisher.publish(source, work1, "scheme-songyan-pinyin", "songyan_pinyin", "r1")
        GenerationLease(storage).hold(listOf(first.generation))
        val work2 =
            Files.createTempDirectory(files.toPath(), "work2").toFile().also { dir ->
                File(dir, "default.yaml").writeText("compiled: true\n")
                File(dir, "songyan_pinyin.schema.yaml").writeText("schema:\n  schema_id: songyan_pinyin\n")
                File(dir, "songyan_base.table.bin").writeText("big-table-bytes")
            }
        val second = publisher.publish(source, work2, "scheme-songyan-pinyin", "songyan_pinyin", "r2")
        val firstBin = File(storage.generationDir(first.generation), "build/songyan_base.table.bin")
        val secondBin = File(storage.generationDir(second.generation), "build/songyan_base.table.bin")
        assertTrue(Files.isSameFile(firstBin.toPath(), secondBin.toPath()))
        assertTrue(publisher.isComplete(first))
        assertTrue(publisher.isComplete(second))
    }

    @Test
    fun publishDeduplicatesPoolAncestorSyncsAndCommitsSourceInputsBeforeReplacingWithLinks() {
        val source = storage.sourceDir("scheme-kagiroi").also { it.mkdirs() }
        File(source, "default.yaml").writeText("schema_list:\n  - schema: kagiroi\n")
        File(source, "kagiroi.schema.yaml").writeText("schema:\n  schema_id: kagiroi\n")
        val sourceBuild = File(source, "build").also { it.mkdirs() }
        val prebuiltNames = listOf("a.table.bin", "a.reverse.bin", "a.prism.bin", "b.table.bin")
        for (name in prebuiltNames) {
            File(sourceBuild, name).writeText("prebuilt-$name")
        }
        SourceCatalog.write(
            source,
            SourceManifest(
                "scheme-kagiroi",
                SourceKind.SCHEME,
                "日本語",
                listOf(SourceScheme("kagiroi", "日本語")),
                "r1",
            ),
        )

        val work = Files.createTempDirectory(files.toPath(), "work-sync").toFile()
        File(work, "default.yaml").writeText("compiled: true\n")
        for (name in prebuiltNames) {
            File(sourceBuild, name).copyTo(File(work, name))
        }
        File(work, "recompiled.table.bin").writeText("generation-scoped-table")

        val syncedFiles = mutableListOf<File>()
        val syncedDirs = mutableListOf<File>()
        val compiledRoot = File(storage.sourcesDir, ".compiled")
        val recordingSync =
            object : StorageSync {
                override fun syncFile(
                    file: File,
                    output: java.io.FileOutputStream,
                ) {
                    syncedFiles += file
                    if (file.path.startsWith(compiledRoot.path)) {
                        for (name in prebuiltNames) {
                            assertFalse(
                                "live source file $name must not be replaced before pool file is synced",
                                Files.isSymbolicLink(File(sourceBuild, name).toPath()),
                            )
                        }
                    }
                    StorageSync.DEFAULT.syncFile(file, output)
                }

                override fun syncDirectory(dir: File) {
                    syncedDirs += dir
                    if (dir == storage.sourcesDir || dir.path.startsWith(compiledRoot.path)) {
                        for (name in prebuiltNames) {
                            assertFalse(
                                "live source file $name must not be replaced before pool ancestors are synced",
                                Files.isSymbolicLink(File(sourceBuild, name).toPath()),
                            )
                        }
                    } else if (dir == sourceBuild) {
                        for (name in prebuiltNames) {
                            assertTrue(
                                "source file $name must be a symlink when source/build is synced",
                                Files.isSymbolicLink(File(sourceBuild, name).toPath()),
                            )
                        }
                    }
                    StorageSync.DEFAULT.syncDirectory(dir)
                }
            }

        val trackingPublisher = GenerationPublisher(storage, keptSources = { emptySet() }, sync = recordingSync)
        val first = trackingPublisher.publish(source, work, "scheme-kagiroi", "kagiroi", "r1")
        assertTrue(trackingPublisher.isComplete(first))

        val poolDirSyncs =
            syncedDirs.filter { it == storage.sourcesDir || it.path.startsWith(compiledRoot.path) }
        assertTrue("pool ancestor directories must be synced", poolDirSyncs.isNotEmpty())
        assertEquals(
            "each unique pool ancestor directory must be synced at most once per publish",
            poolDirSyncs.toSet().size,
            poolDirSyncs.size,
        )
        assertEquals(
            "source/build must be synced once per batch",
            1,
            syncedDirs.count { it == sourceBuild },
        )
        assertFalse(
            "staging .tmp-<gen>/build directory must never be synced per symlink",
            syncedDirs.any { it.path.contains(".tmp-${first.generation}${File.separator}build") },
        )
        val sourcePoolFileSyncs =
            syncedFiles.filter { it.path.startsWith(File(compiledRoot, "source").path) }
        assertEquals(
            "each newly retained source pool file must be synced before replacing live input",
            prebuiltNames.size,
            sourcePoolFileSyncs.size,
        )
        val genPoolFileSyncs =
            syncedFiles.filter { it.path.startsWith(File(compiledRoot, "generation").path) }
        assertEquals(
            "generation-scoped compiled tables must not issue inline per-file syncs",
            0,
            genPoolFileSyncs.size,
        )

        // Second publish with already-retained source symlinks should not sync any pool or source dirs.
        syncedFiles.clear()
        syncedDirs.clear()
        GenerationLease(storage).hold(listOf(first.generation))
        val second = trackingPublisher.publish(source, work, "scheme-kagiroi", "kagiroi", "r1")
        assertTrue(trackingPublisher.isComplete(second))
        assertEquals(
            "only generation.json and active.json.tmp should be synced on subsequent publish",
            2,
            syncedFiles.size,
        )
        assertEquals(
            "no pool directories should be synced when reusing retained tables",
            0,
            syncedDirs.count { it == storage.sourcesDir || it.path.startsWith(compiledRoot.path) },
        )
        assertEquals(
            "source/build should not be synced when inputs are already symlinks",
            0,
            syncedDirs.count { it == sourceBuild },
        )
    }
}
