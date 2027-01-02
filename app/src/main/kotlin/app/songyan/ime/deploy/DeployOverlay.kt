package app.songyan.ime.deploy

import app.songyan.ime.content.ImportedDictionaryMetadataReader
import app.songyan.ime.packages.CompactSchemaAdapter
import app.songyan.ime.packages.DictionaryImportBuilder
import app.songyan.ime.packages.DictionaryStacking
import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.packages.HotwordsContract
import app.songyan.ime.packages.SchemePackageImportBuilder
import app.songyan.ime.packages.SongyanPinyinPatch
import app.songyan.ime.packages.SongyanPinyinPatchContract
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.storage.AppStorage
import app.songyan.ime.storage.HotwordsState
import app.songyan.ime.storage.HotwordsStore
import app.songyan.ime.storage.SourceCatalog
import app.songyan.ime.storage.SourceKind
import app.songyan.ime.storage.SourceManifest
import app.songyan.ime.userconfig.UserConfigFiles
import app.songyan.ime.userconfig.UserScripts
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

/**
 * Files the app adds to one deployment without editing the stored source tree.
 *
 * They are written into the deployment's empty work directory, which librime resolves before the
 * source tree (user data directory over shared data directory, for configs and dictionary sources
 * alike). The stored tree stays exactly what the user imported, so a package update or re-import
 * gets the overlay computed again from its new files, and removing a feature is a redeploy without
 * it. The overlay carries the user's own configuration files, a dictionary stacked onto a scheme package, the engine feature
 * patches ([EngineFeatures]) and the generated compact-layout companions of a package's input
 * methods ([KeyboardCompanions]).
 */
internal open class DeployOverlay(
    private val storage: AppStorage,
) {
    private val catalog = SourceCatalog(storage)

    /**
     * A precomputed overlay snapshot for [manifest] and [config], holding [provided] and [excluded]
     * so a single deployment transaction computes them once and reuses them for [digest] and [write].
     */
    data class Prepared(
        val manifest: SourceManifest,
        val config: File?,
        val provided: Map<String, File>,
        val excluded: Set<String>,
    ) {
        fun withoutConfig(): Prepared = copy(config = null, excluded = emptySet())
    }

    /** Computes [provided] and [excluded] once for reuse across [digest] and [write]. */
    fun prepare(
        manifest: SourceManifest,
        config: File? = null,
        catalogSnapshot: SourceCatalog.Snapshot? = null,
    ): Prepared =
        Prepared(
            manifest = manifest,
            config = config,
            provided = provided(manifest, catalogSnapshot),
            excluded = config?.let { excluded(manifest, it) }.orEmpty(),
        )

    /**
     * Identity of [manifest]'s overlay with [features]. It is part of the published revision, so a
     * stored generation is only reused when it was built with the same overlay. A deploy passes the
     * [hotwords] state it reads once to both this and [write], so the label matches what was built.
     */
    fun digest(
        manifest: SourceManifest,
        features: EngineFeatureSettings,
        config: File? = null,
        hotwords: HotwordsState? = null,
    ): String = digest(prepare(manifest, config), features, hotwords)

    /** Identity of [prepared]'s overlay with [features], reusing its precomputed [Prepared.provided] and [Prepared.excluded]. */
    fun digest(
        prepared: Prepared,
        features: EngineFeatureSettings,
        hotwords: HotwordsState? = null,
    ): String {
        val manifest = prepared.manifest
        val config = prepared.config
        val parts = ArrayList<String>()
        parts +=
            "features:" + MessageDigest.getInstance("SHA-256").digest(features.encode().toByteArray()).toHexString()
        parts += "companions:" + CompactSchemaAdapter.DISPLAY_GENERATOR_VERSION
        config?.let { UserConfigFiles.digest(it, prepared.excluded) }?.let { parts += "config:$it" }
        // The files are other packages' own; their size and time stand for their content.
        prepared.provided.forEach { (path, file) -> parts += "provided:$path:${file.length()}:${file.lastModified()}" }
        stackOf(manifest)?.let { stack ->
            val revision = ImportedDictionaryMetadataReader.read(stack)?.revision ?: sha256(File(stack, STACKED_FILE))
            parts += "stack:$revision"
        }
        if (SongyanPinyinScheme.isSongyanPinyin(manifest.schemaIds)) {
            parts += "hotwords:" + HotwordsStore(storage).overlayDigestTag(hotwords ?: HotwordsStore(storage).read())
        }
        return MessageDigest
            .getInstance("SHA-256")
            .digest(parts.joinToString("\n").toByteArray())
            .toHexString()
            .take(DIGEST_LENGTH)
    }

    /**
     * Writes [manifest]'s overlay into [workDir]: the user's own configuration files from [config]
     * first, as they would sit in a desktop Rime user folder, then what the app adds. Returns the
     * copied configuration files. Throws [DictionaryStacking.StackingError] when a stacked
     * dictionary cannot be applied to this tree; nothing is deployed then.
     */
    fun write(
        sourceDir: File,
        manifest: SourceManifest,
        workDir: File,
        config: File? = null,
        features: EngineFeatureSettings = EngineFeatureSettings(),
        hotwords: HotwordsState? = null,
    ): List<File> = write(sourceDir, prepare(manifest, config), workDir, features, hotwords)

    /** Writes [prepared]'s overlay into [workDir], reusing its precomputed [Prepared.provided] and [Prepared.excluded]. */
    fun write(
        sourceDir: File,
        prepared: Prepared,
        workDir: File,
        features: EngineFeatureSettings = EngineFeatureSettings(),
        hotwords: HotwordsState? = null,
    ): List<File> {
        val manifest = prepared.manifest
        val config = prepared.config
        val configured = config?.let { UserConfigFiles.copyInto(it, workDir, prepared.excluded) }.orEmpty()
        for ((path, file) in prepared.provided) {
            val target = File(workDir, path)
            if (!target.exists()) link(file, target)
        }
        var cantoneseLexicon = false
        // Schema Settings Contract v1: write ONLY songyan_app_settings.yaml before librime compiles;
        // hand-edited <schema_id>.custom.yaml files are never touched and always override on top.
        if (SongyanPinyinScheme.isSongyanPinyin(manifest.schemaIds)) {
            workDir.mkdirs()
            val yueAvailable =
                File(sourceDir, "${SongyanPinyinPatchContract.DICTIONARY_CANTONESE}.dict.yaml").isFile
            val effectiveSettings =
                if (features.songyanPinyin.cantoneseLexicon && !yueAvailable) {
                    features.songyanPinyin.copy(cantoneseLexicon = false)
                } else {
                    features.songyanPinyin
                }
            cantoneseLexicon = effectiveSettings.cantoneseLexicon
            File(workDir, SongyanPinyinScheme.SETTINGS_FILE_NAME).also {
                it.writeText(SongyanPinyinPatch.renderSettingsYaml(effectiveSettings), Charsets.UTF_8)
                CompiledReuse.stampConfigTime(it)
            }
            val hotwordsStore = HotwordsStore(storage)
            val hwState = hotwords ?: hotwordsStore.read()
            val hwTarget = File(workDir, HotwordsContract.DICT_RELATIVE_PATH)
            // Respect a user's hand-edited dicts/songyan_hotwords.dict.yaml in their Rime config folder.
            if (!hwTarget.exists()) {
                when {
                    !hwState.enabled -> {
                        hwTarget.parentFile?.mkdirs()
                        hwTarget.writeBytes(HotwordsContract.emptyStubDict())
                        CompiledReuse.stampConfigTime(hwTarget)
                    }
                    else -> {
                        hotwordsStore.syncedDictFileOrNull()?.let { synced ->
                            hwTarget.parentFile?.mkdirs()
                            synced.copyTo(hwTarget, overwrite = true)
                            CompiledReuse.stampConfigTime(hwTarget)
                            ensureHotwordsImported(sourceDir, workDir)
                        }
                    }
                }
            }
            val enHwTarget = File(workDir, HotwordsContract.EN_DICT_RELATIVE_PATH)
            if (!enHwTarget.exists()) {
                when {
                    !hwState.enabled -> {
                        enHwTarget.parentFile?.mkdirs()
                        enHwTarget.writeBytes(HotwordsContract.emptyEnStubDict())
                        CompiledReuse.stampConfigTime(enHwTarget)
                    }
                    else -> {
                        hotwordsStore.syncedEnDictFileOrNull()?.let { syncedEn ->
                            enHwTarget.parentFile?.mkdirs()
                            syncedEn.copyTo(enHwTarget, overwrite = true)
                            CompiledReuse.stampConfigTime(enHwTarget)
                            ensureEnHotwordsImported(sourceDir, workDir)
                        }
                    }
                }
            }
        }
        // After the hotwords overlay, so stacked custom dictionaries layer on top of the v1.0.5
        // hotwords import bridge copy instead of short-circuiting it.
        stackOf(manifest)?.let { writeStack(sourceDir, manifest, it, workDir, cantoneseLexicon) }
        return configured
    }

    /**
     * Backward-compatibility bridge for Songyan Pinyin packages (<= v1.0.5) whose root dictionary
     * YAML does not yet list `- dicts/songyan_hotwords` under `import_tables`. Writes an overlay
     * copy into [workDir] only when absent from user config and missing the import entry.
     */
    private fun ensureHotwordsImported(
        sourceDir: File,
        workDir: File,
    ) {
        for (dictName in listOf("songyan_pinyin.dict.yaml", "songyan_pinyin_yue.dict.yaml")) {
            val target = File(workDir, dictName)
            if (target.exists()) continue
            val src = File(sourceDir, dictName)
            if (!src.isFile) continue
            val raw = src.readText(Charsets.UTF_8)
            if (raw.contains("dicts/songyan_hotwords")) continue
            val patched =
                raw.replace(
                    Regex("(?m)^(\\s*-\\s*dicts/songyan_extend\\s*)$"),
                    "$1\n  - dicts/songyan_hotwords",
                )
            if (patched != raw) {
                target.writeText(patched, Charsets.UTF_8)
                CompiledReuse.stampConfigTime(target)
            }
        }
    }

    /**
     * Backward-compatibility bridge for Songyan Pinyin packages (<= v1.0.5) whose `songyan_en.dict.yaml`
     * does not yet list `- dicts/songyan_en_hotwords` under `import_tables`.
     */
    private fun ensureEnHotwordsImported(
        sourceDir: File,
        workDir: File,
    ) {
        val dictName = "songyan_en.dict.yaml"
        val target = File(workDir, dictName)
        if (target.exists()) return
        val src = File(sourceDir, dictName)
        if (!src.isFile) return
        val raw = src.readText(Charsets.UTF_8)
        if (raw.contains("dicts/songyan_en_hotwords")) return
        val patched =
            raw.replace(
                Regex("(?m)^(\\s*-\\s*dicts/songyan_en\\s*)$"),
                "$1\n  - dicts/songyan_en_hotwords",
            )
        if (patched != raw) {
            target.writeText(patched, Charsets.UTF_8)
            CompiledReuse.stampConfigTime(target)
        }
    }

    /**
     * Files other stored packages provide of those [manifest]'s package refers to and lacks, by
     * path: the shared word list or a reverse-lookup dictionary imported after the package. They
     * are looked up at every deployment, so a package gets them without being imported again.
     * Dependency packages come first, then packages with input methods of their own.
     */
    open fun provided(
        manifest: SourceManifest,
        catalogSnapshot: SourceCatalog.Snapshot? = null,
    ): Map<String, File> {
        if (manifest.kind != SourceKind.SCHEME) return emptyMap()
        val dir = storage.sourceDir(manifest.sourceId)
        if (!dir.isDirectory) return emptyMap()
        val snapshot = catalogSnapshot ?: catalog.snapshot()
        val others =
            snapshot.data +
                snapshot.sources.filter {
                    it.kind == SourceKind.SCHEME &&
                        it.sourceId != manifest.sourceId &&
                        !File(dir, it.primarySchemaId + ".schema.yaml").isFile
                }
        if (others.isEmpty()) return emptyMap()
        return SchemePackageImportBuilder.borrowPlan(dir, { path ->
            others.firstNotNullOfOrNull { catalog.storedFile(it.sourceId, path) }
        })
    }

    /**
     * The files of the applied configuration that hold a script the user has not confirmed, against
     * the files of this very source (a copy identical to another source's own is not identical to
     * this one's). They are left out, so the source's own files are used: a restored backup or a
     * file that changed behind the user's back never runs a script nobody agreed to.
     */
    open fun excluded(
        manifest: SourceManifest,
        config: File,
    ): Set<String> =
        UserScripts(storage)
            .unconfirmed(config, storage.sourceDir(manifest.sourceId).takeIf { it.isDirectory })
            .map { it.path }
            .toSet()

    /** The stacked dictionary of a scheme package, or null. */
    fun stackOf(manifest: SourceManifest): File? {
        if (manifest.kind != SourceKind.SCHEME) return null
        val dir = storage.stackedDictionaryDir(manifest.sourceId)
        return dir.takeIf { File(it, STACKED_FILE).isFile }
    }

    private fun writeStack(
        sourceDir: File,
        manifest: SourceManifest,
        stack: File,
        workDir: File,
        cantoneseLexicon: Boolean,
    ) {
        if (File(sourceDir, STACKED_FILE).exists()) {
            throw DictionaryStacking.StackingError(DictionaryStacking.Refusal.NAME_TAKEN, STACKED_FILE)
        }
        val schemas =
            manifest.schemaIds
                .associateWith { File(sourceDir, "$it.schema.yaml") }
                .filterValues { it.isFile && it.length() <= MAX_SCHEMA_BYTES }
                .mapValues { it.value.readBytes() }
        val songyanBase =
            if (SongyanPinyinScheme.isSongyanPinyin(manifest.schemaIds)) {
                val name = "songyan_base.yaml"
                val base = File(workDir, name).takeIf { it.isFile } ?: File(sourceDir, name)
                base.takeIf { it.isFile && it.length() <= MAX_SCHEMA_BYTES }?.readBytes()
            } else {
                null
            }
        val dictionaries =
            DictionaryStacking
                .mainDictionaries(schemas, songyanBase, cantoneseLexicon)
                .values
                .distinct()
                .filter { File(sourceDir, DictionaryStacking.dictionaryFile(it)).isFile }
        if (dictionaries.isEmpty()) {
            throw DictionaryStacking.StackingError(DictionaryStacking.Refusal.NO_DICTIONARY, manifest.sourceId)
        }
        for (name in dictionaries) {
            val file = DictionaryStacking.dictionaryFile(name)
            val target = File(workDir, file)
            // The user's own copy of the dictionary, when there is one, is what librime reads.
            val own = File(workDir, ".own-$file").takeIf { target.isFile && target.renameTo(it) }
            try {
                DictionaryStacking.writeStacked(own ?: File(sourceDir, file), target)
            } finally {
                own?.delete()
            }
        }
        link(File(stack, STACKED_FILE), File(workDir, STACKED_FILE))
    }

    /** A hard link costs nothing for a large dictionary; a copy is the fallback. */
    private fun link(
        existing: File,
        target: File,
    ) {
        target.parentFile?.mkdirs()
        try {
            Files.createLink(target.toPath(), existing.toPath())
        } catch (_: IOException) {
            existing.copyTo(target, overwrite = true)
        } catch (_: UnsupportedOperationException) {
            existing.copyTo(target, overwrite = true)
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHexString()
    }

    companion object {
        /** The stacked dictionary's file in its directory and in the work directory. */
        val STACKED_FILE: String = DictionaryStacking.dictionaryFile(DictionaryImportBuilder.DICTIONARY_NAME)
        private const val DIGEST_LENGTH = 16
        private const val MAX_SCHEMA_BYTES = 4L * 1024 * 1024
        private const val BUFFER_BYTES = 64 * 1024
    }
}
