package app.songyan.ime.content

import android.content.Context
import android.util.Log
import app.songyan.ime.R
import app.songyan.ime.deploy.DeployContract
import app.songyan.ime.deploy.DeployMode
import app.songyan.ime.deploy.DeployRequest
import app.songyan.ime.deploy.RequestState
import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.packages.RecipeResourceBudget
import app.songyan.ime.packages.SongyanPinyinPatch
import app.songyan.ime.packages.SongyanPinyinPatchContract
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.packages.SongyanPinyinSettings
import app.songyan.ime.packages.SongyanPinyinSettings.ModelFileKind
import app.songyan.ime.packages.SongyanPinyinSettings.ModelFileSpec
import app.songyan.ime.packages.SongyanPinyinSettings.PerformanceTier
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.settings.state.SettingsAppStateHolder
import app.songyan.ime.settings.state.SongyanPinyinGateway
import app.songyan.ime.settings.state.SongyanPinyinSnapshot
import app.songyan.ime.settings.state.TransferProgress
import app.songyan.ime.storage.AppStorage
import app.songyan.ime.storage.EngineFeatureStore
import app.songyan.ime.storage.GenerationPublisher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest

/**
 * Persists dedicated `songyan-pinyin` preferences into [EngineFeatureStore], checks for
 * user-owned overrides in `.custom.yaml` files without touching them, manages on-demand model
 * downloads for the 4-tier performance slider, and redeploys when the `songyan-pinyin` source is
 * currently in use.
 */
internal class SongyanPinyinGatewayImpl(
    context: Context,
    private val storage: AppStorage,
    private val client: ImportDeployClient = ImportDeployClient(context.applicationContext, storage),
) : SongyanPinyinGateway {
    private val appContext = context.applicationContext
    private val store = EngineFeatureStore(storage)
    private val publisher = GenerationPublisher(storage)
    private val changes = Mutex()

    override val available: Boolean = true

    override suspend fun load(
        sourceId: String,
        schemaIds: List<String>,
    ): SongyanPinyinSnapshot? =
        withContext(Dispatchers.IO) {
            if (!SongyanPinyinScheme.isSongyanPinyin(schemaIds)) return@withContext null
            val all = store.lock { store.read() }
            val installedGrammar =
                all.grammarModels
                    .filter { store.grammarModel(all, it.name) != null }
                    .mapNotNull { it.displayName ?: it.name }
                    .toSet()
            val installedNeural =
                all.neuralModels
                    .filter { store.neuralModel(all, it.name) != null }
                    .mapNotNull { it.displayName ?: it.name }
                    .toSet()
            val installedPacks =
                all.neuralPacks
                    .filter { store.neuralPack(all, it.name) != null }
                    .mapNotNull { it.displayName ?: it.name }
                    .toSet()
            val managedBytes = downloadedManagedBytes(all, store)
            val userOwned = detectUserOwnedFeatures(sourceId, schemaIds)
            val yueSupported =
                File(
                    storage.sourceDir(sourceId),
                    "${SongyanPinyinPatchContract.DICTIONARY_CANTONESE}.dict.yaml",
                ).isFile
            val loadedSettings =
                all.songyanPinyin.normalized().let { current ->
                    if (current.cantoneseLexicon && !yueSupported) current.copy(cantoneseLexicon = false) else current
                }
            val activeNeuralStoredName = all.neural[SongyanPinyinScheme.PRIMARY_SCHEMA_ID]?.model
            val activeNeuralFileName =
                activeNeuralStoredName?.let { storedName ->
                    all.neuralModels
                        .firstOrNull { it.name == storedName }
                        ?.let { it.displayName ?: it.name }
                        ?: storedName
                }
            val upgradePending =
                loadedSettings.performanceTier.hasManagedUpgradePending(
                    activeNeuralFileName = activeNeuralFileName,
                    installedGrammarNames = installedGrammar,
                    installedNeuralNames = installedNeural,
                    installedPackNames = installedPacks,
                )
            SongyanPinyinSnapshot(
                settings = loadedSettings,
                userOwned = userOwned,
                installedGrammarFiles = installedGrammar,
                installedNeuralFiles = installedNeural,
                installedPackFiles = installedPacks,
                downloadedManagedBytes = managedBytes,
                upgradePending = upgradePending,
                cantoneseLexiconSupported = yueSupported,
            )
        }

    override suspend fun save(
        sourceId: String,
        settings: SongyanPinyinSettings,
    ): FeatureChangeResult =
        client.detached {
            changes.withLock {
                val normalized = settings.normalized()
                val previous = withContext(Dispatchers.IO) { store.lock { store.read() } }
                val next = previous.copy(songyanPinyin = normalized)
                if (next == previous) return@withLock FeatureChangeResult.Success
                withContext(Dispatchers.IO) { store.lock { store.write(next) } }
                val activeSourceId = withContext(Dispatchers.IO) { publisher.readActive()?.sourceId }
                // Only trigger a live redeploy when this scheme package is currently active; otherwise
                // the stored settings take effect automatically the next time this package is activated.
                if (activeSourceId != sourceId) return@withLock FeatureChangeResult.Success
                redeployOrRollback(previous, next)
            }
        }

    override suspend fun applyPerformanceTier(
        sourceId: String,
        tier: PerformanceTier,
        progress: (TransferProgress) -> Unit,
    ): FeatureChangeResult =
        client.detached {
            changes.withLock {
                val initial = withContext(Dispatchers.IO) { store.lock { store.read() } }
                val missing =
                    withContext(Dispatchers.IO) {
                        tier.requiredFiles().filter { spec -> findInstalled(initial, spec) == null }
                    }
                if (missing.isNotEmpty()) {
                    val downloadFailure = downloadMissingModels(missing, progress)
                    if (downloadFailure != null) return@withLock downloadFailure
                }
                val previous = withContext(Dispatchers.IO) { store.lock { store.read() } }
                val requiredSpecs = tier.requiredFiles()
                val resolvedBySpec =
                    withContext(Dispatchers.IO) {
                        requiredSpecs.associateWith { spec -> findInstalled(previous, spec) }
                    }
                if (tier != PerformanceTier.OFF && resolvedBySpec.values.any { it == null }) {
                    return@withLock FeatureChangeResult.Failure(appContext.getString(R.string.features_error_save))
                }
                val grammarStored =
                    requiredSpecs
                        .firstOrNull { it.kind == ModelFileKind.GRAMMAR }
                        ?.let { resolvedBySpec[it] }
                val neuralStored =
                    requiredSpecs
                        .firstOrNull { it.kind == ModelFileKind.LANGUAGE_MODEL }
                        ?.let { resolvedBySpec[it] }
                val next =
                    transitionTierSettings(
                        previous = previous,
                        tier = tier,
                        grammarStored = grammarStored,
                        neuralStored = neuralStored,
                        targetFiles = requiredSpecs,
                    )
                if (next == previous) {
                    withContext(Dispatchers.IO) { store.lock { store.deleteUnnamed(store.read()) } }
                    return@withLock FeatureChangeResult.Success
                }
                val activeSourceId = withContext(Dispatchers.IO) { publisher.readActive()?.sourceId }
                val result =
                    if (activeSourceId != sourceId) {
                        withContext(Dispatchers.IO) {
                            store.lock {
                                store.write(next)
                                store.deleteUnnamed(next)
                            }
                        }
                        FeatureChangeResult.Success
                    } else {
                        withContext(Dispatchers.IO) { store.lock { store.write(next) } }
                        redeployOrRollback(previous, next)
                    }
                if (result is FeatureChangeResult.Success) {
                    SettingsAppStateHolder.current.refresh()
                }
                result
            }
        }

    override suspend fun clearManagedModels(sourceId: String): FeatureChangeResult =
        client.detached {
            changes.withLock {
                val previous = withContext(Dispatchers.IO) { store.lock { store.read() } }
                val next = clearManagedModelSettings(previous)
                if (next == previous) {
                    withContext(Dispatchers.IO) { store.lock { store.deleteUnnamed(store.read()) } }
                    return@withLock FeatureChangeResult.Success
                }
                val activeSourceId = withContext(Dispatchers.IO) { publisher.readActive()?.sourceId }
                val result =
                    if (activeSourceId != sourceId) {
                        withContext(Dispatchers.IO) {
                            store.lock {
                                store.write(next)
                                store.deleteUnnamed(next)
                            }
                        }
                        FeatureChangeResult.Success
                    } else {
                        withContext(Dispatchers.IO) { store.lock { store.write(next) } }
                        redeployOrRollback(previous, next)
                    }
                if (result is FeatureChangeResult.Success) {
                    SettingsAppStateHolder.current.refresh()
                }
                result
            }
        }

    override suspend fun setNeuralPrediction(
        sourceId: String,
        enabled: Boolean,
    ): FeatureChangeResult =
        client.detached {
            changes.withLock {
                val previous = withContext(Dispatchers.IO) { store.lock { store.read() } }
                val neuralMap = previous.neural.toMutableMap()
                for (schemaId in SongyanPinyinScheme.ALL_SCHEMA_IDS) {
                    val existing = neuralMap[schemaId] ?: continue
                    neuralMap[schemaId] = existing.copy(prediction = enabled)
                }
                val next =
                    previous.copy(
                        neural = neuralMap,
                        songyanPinyin = previous.songyanPinyin.copy(neuralPrediction = enabled).normalized(),
                    )
                if (next == previous) return@withLock FeatureChangeResult.Success
                withContext(Dispatchers.IO) { store.lock { store.write(next) } }
                val activeSourceId = withContext(Dispatchers.IO) { publisher.readActive()?.sourceId }
                val result =
                    if (activeSourceId != sourceId) {
                        FeatureChangeResult.Success
                    } else {
                        redeployOrRollback(previous, next)
                    }
                if (result is FeatureChangeResult.Success) {
                    SettingsAppStateHolder.current.refresh()
                }
                result
            }
        }

    override fun cancelDownload() = client.cancelCurrent()

    private suspend fun downloadMissingModels(
        missing: List<ModelFileSpec>,
        progress: (TransferProgress) -> Unit,
    ): FeatureChangeResult.Failure? {
        val totalApprox = missing.sumOf { it.approxBytes }
        var completedBytes = 0L
        for (spec in missing) {
            val request = DeployRequest(DeployContract.newRequestId(), DeployMode.DOWNLOAD_FILE, url = spec.url)
            val downloadedFile = storage.downloadFile(request.requestId)
            try {
                val outcome =
                    client.await(request) { part ->
                        val stepTotal = part.total ?: spec.approxBytes
                        val expectedTotal = maxOf(totalApprox, completedBytes + stepTotal)
                        progress(TransferProgress(completedBytes + part.bytes, expectedTotal))
                    }
                when (outcome) {
                    is DeployWait.Finished -> {
                        if (outcome.status.state != RequestState.SUCCEEDED) {
                            val problem =
                                DictionaryImportProblems.kindNamed(outcome.status.problem)
                                    ?: DictionaryImportProblemKind.DOWNLOAD_FAILED
                            return downloadFailure(problem, outcome.status.paths)
                        }
                        val stored =
                            installDownloadedModel(downloadedFile, spec)
                                ?: return FeatureChangeResult.Failure(
                                    appContext.getString(
                                        if (spec.isGrammar) {
                                            R.string.features_error_grammar_file
                                        } else {
                                            R.string.features_error_neural_file
                                        },
                                    ),
                                )
                        // Persist each validated file immediately so a later failure never discards
                        // an already-downloaded grammar model.
                        withContext(Dispatchers.IO) {
                            store.lock {
                                val current = store.read()
                                val updated =
                                    when (spec.kind) {
                                        ModelFileKind.GRAMMAR ->
                                            current.copy(
                                                grammarModels =
                                                    current.grammarModels.filter { it.name != stored.name } + stored,
                                            )
                                        ModelFileKind.LANGUAGE_MODEL ->
                                            current.copy(
                                                neuralModels =
                                                    current.neuralModels.filter { it.name != stored.name } + stored,
                                            )
                                        ModelFileKind.LANGUAGE_PACK ->
                                            current.copy(
                                                neuralPacks =
                                                    current.neuralPacks.filter { it.name != stored.name } + stored,
                                            )
                                    }
                                store.write(updated)
                            }
                        }
                        completedBytes += stored.size
                    }

                    DeployWait.TimedOut ->
                        return downloadFailure(DictionaryImportProblemKind.DEPLOY_TIMEOUT, emptyList())

                    DeployWait.Unavailable ->
                        return downloadFailure(DictionaryImportProblemKind.DEPLOY_UNAVAILABLE, emptyList())
                }
            } finally {
                downloadedFile.delete()
            }
        }
        progress(TransferProgress(completedBytes, completedBytes))
        return null
    }

    private suspend fun installDownloadedModel(
        source: File,
        spec: ModelFileSpec,
    ): EngineFeatureSettings.StoredFile? =
        withContext(Dispatchers.IO) {
            val directory = if (spec.isGrammar) storage.grammarModelsDir else storage.neuralModelsDir
            directory.mkdirs()
            val temp = File(directory, ".import-" + System.nanoTime() + ".tmp")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                val size =
                    FileInputStream(source).use { stream ->
                        DigestOutputStream(FileOutputStream(temp), digest).use { output ->
                            DictionaryImportFiles.copyCapped(
                                stream,
                                output,
                                RecipeResourceBudget.MODEL_FILE.toLong(),
                            )
                        }
                    }
                if (spec.isGrammar) {
                    EngineFeaturesGatewayImpl.validateGrammarFile(temp)
                } else {
                    EngineFeaturesGatewayImpl.validateNeuralFile(temp)
                }
                val sha = digest.digest().toHexString()
                val storedName =
                    if (spec.isGrammar) {
                        EngineFeaturesGatewayImpl.grammarFileName(sha, temp)
                    } else {
                        EngineFeaturesGatewayImpl.neuralFileName(sha, temp)
                    }
                if (spec.kind == ModelFileKind.LANGUAGE_PACK && !storedName.endsWith(".sypack")) {
                    throw IllegalStateException("expected .sypack for ${spec.fileName}, got $storedName")
                }
                if (spec.kind == ModelFileKind.LANGUAGE_MODEL && storedName.endsWith(".sypack")) {
                    throw IllegalStateException("expected base model for ${spec.fileName}, got $storedName")
                }
                val stored = EngineFeatureSettings.StoredFile(storedName, size, sha, spec.fileName)
                store.lock {
                    Files.move(
                        temp.toPath(),
                        File(directory, stored.name).toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
                stored
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "rejected model download ${spec.fileName}", e)
                null
            } finally {
                temp.delete()
            }
        }

    private fun findInstalled(
        settings: EngineFeatureSettings,
        spec: ModelFileSpec,
    ): EngineFeatureSettings.StoredFile? {
        val list =
            when (spec.kind) {
                ModelFileKind.GRAMMAR -> settings.grammarModels
                ModelFileKind.LANGUAGE_MODEL -> settings.neuralModels
                ModelFileKind.LANGUAGE_PACK -> settings.neuralPacks
            }
        return list.firstOrNull { stored ->
            val label = stored.displayName ?: stored.name
            label.equals(spec.fileName, ignoreCase = true) &&
                when (spec.kind) {
                    ModelFileKind.GRAMMAR -> store.grammarModel(settings, stored.name) != null
                    ModelFileKind.LANGUAGE_MODEL -> store.neuralModel(settings, stored.name) != null
                    ModelFileKind.LANGUAGE_PACK -> store.neuralPack(settings, stored.name) != null
                }
        }
    }

    private suspend fun redeployOrRollback(
        previous: EngineFeatureSettings,
        next: EngineFeatureSettings,
    ): FeatureChangeResult {
        val outcome =
            client.await(DeployRequest(DeployContract.newRequestId(), DeployMode.REDEPLOY_ACTIVE))
        val succeeded = outcome is DeployWait.Finished && outcome.status.state == RequestState.SUCCEEDED
        withContext(Dispatchers.IO) {
            store.lock {
                if (!succeeded && store.read() == next) store.write(previous)
                store.deleteUnnamed(store.read())
            }
        }
        return when {
            succeeded -> FeatureChangeResult.Success
            outcome is DeployWait.Unavailable ->
                FeatureChangeResult.Failure(
                    appContext.getString(R.string.scheme_import_error_deploy_unavailable),
                )
            else -> FeatureChangeResult.Failure(appContext.getString(R.string.features_error_save))
        }
    }

    private fun downloadFailure(
        problem: DictionaryImportProblemKind,
        paths: List<String>,
    ): FeatureChangeResult.Failure =
        FeatureChangeResult.Failure(
            message =
                if (problem == DictionaryImportProblemKind.FILE_TOO_LARGE) {
                    appContext.getString(R.string.features_error_too_large)
                } else {
                    DictionaryImportMessages.format(appContext, problem, paths)
                },
            retryable = DictionaryImportProblems.retryable(problem),
        )

    private fun detectUserOwnedFeatures(
        sourceId: String,
        schemaIds: List<String>,
    ): Set<SongyanPinyinSettings.FeatureGroup> {
        val owned = LinkedHashSet<SongyanPinyinSettings.FeatureGroup>()
        val dirs =
            listOf(
                storage.userConfigDir(sourceId),
                storage.appliedConfigDir(sourceId),
                storage.sourceDir(sourceId),
            )
        for (schemaId in SongyanPinyinScheme.targetSchemaIds(schemaIds)) {
            val file = dirs.firstNotNullOfOrNull { dir -> File(dir, "$schemaId.custom.yaml").takeIf { it.isFile } }
            val bytes = runCatching { file?.readBytes() }.getOrNull() ?: continue
            owned += SongyanPinyinPatch.userOwnedFeatures(bytes)
        }
        return owned
    }

    companion object {
        private const val TAG = "SongyanPinyinGateway"

        private fun isManagedStoredFile(
            stored: EngineFeatureSettings.StoredFile,
            managedLowerNames: Set<String>,
        ): Boolean = (stored.displayName ?: stored.name).lowercase() in managedLowerNames

        /**
         * Returns the total disk bytes occupied by app-managed `songyan-pinyin` models currently
         * present on disk, excluding any custom user-imported models.
         */
        internal fun downloadedManagedBytes(
            settings: EngineFeatureSettings,
            store: EngineFeatureStore,
            managedGrammarNames: Set<String> = SongyanPinyinPatchContract.MANAGED_GRAMMAR_FILES,
            managedNeuralNames: Set<String> = SongyanPinyinPatchContract.MANAGED_NEURAL_FILES,
            managedPackNames: Set<String> = SongyanPinyinPatchContract.MANAGED_PACK_FILES,
        ): Long {
            val grammarBytes =
                settings.grammarModels
                    .filter {
                        isManagedStoredFile(it, managedGrammarNames) && store.grammarModel(settings, it.name) != null
                    }.sumOf { it.size }
            val neuralBytes =
                settings.neuralModels
                    .filter {
                        isManagedStoredFile(it, managedNeuralNames) && store.neuralModel(settings, it.name) != null
                    }.sumOf { it.size }
            val packBytes =
                settings.neuralPacks
                    .filter {
                        isManagedStoredFile(it, managedPackNames) && store.neuralPack(settings, it.name) != null
                    }.sumOf { it.size }
            return grammarBytes + neuralBytes + packBytes
        }

        /**
         * Transitions `songyan-pinyin` to [tier], updating schema bindings across all canonical
         * `songyan-pinyin` schemas (including `songyan_jyutping`) and pruning superseded/unused
         * app-managed files so [EngineFeatureStore.deleteUnnamed] reclaims their disk space while
         * leaving custom user-imported models and third-party schema bindings untouched.
         */
        internal fun transitionTierSettings(
            previous: EngineFeatureSettings,
            tier: PerformanceTier,
            grammarStored: EngineFeatureSettings.StoredFile?,
            neuralStored: EngineFeatureSettings.StoredFile?,
            targetFiles: List<ModelFileSpec> = tier.requiredFiles(),
            managedGrammarNames: Set<String> = SongyanPinyinPatchContract.MANAGED_GRAMMAR_FILES,
            managedNeuralNames: Set<String> = SongyanPinyinPatchContract.MANAGED_NEURAL_FILES,
            managedPackNames: Set<String> = SongyanPinyinPatchContract.MANAGED_PACK_FILES,
        ): EngineFeatureSettings {
            val songyanSchemas = SongyanPinyinScheme.ALL_SCHEMA_IDS.toSet()
            val grammarMap = previous.grammar.toMutableMap()
            val neuralMap = previous.neural.toMutableMap()
            val hasTargetGrammar = targetFiles.any { it.kind == ModelFileKind.GRAMMAR }
            for (schemaId in SongyanPinyinScheme.ALL_SCHEMA_IDS) {
                if (tier == PerformanceTier.OFF) {
                    grammarMap.remove(schemaId)
                    neuralMap.remove(schemaId)
                } else {
                    if (grammarStored != null) {
                        grammarMap[schemaId] = EngineFeatureSettings.GrammarChoice(grammarStored.name)
                    } else if (!hasTargetGrammar) {
                        grammarMap.remove(schemaId)
                    }
                    neuralStored?.let {
                        neuralMap[schemaId] =
                            EngineFeatureSettings.NeuralChoice(
                                model = it.name,
                                prediction = previous.songyanPinyin.neuralPrediction,
                            )
                    }
                }
            }
            return pruneManagedFiles(
                settings =
                    previous.copy(
                        grammar = grammarMap,
                        neural = neuralMap,
                        songyanPinyin = previous.songyanPinyin.copy(performanceTier = tier).normalized(),
                    ),
                songyanSchemas = songyanSchemas,
                keepGrammarName = grammarStored?.name,
                keepNeuralName = neuralStored?.name,
                targetFiles = if (tier == PerformanceTier.OFF) emptyList() else targetFiles,
                managedGrammarNames = managedGrammarNames,
                managedNeuralNames = managedNeuralNames,
                managedPackNames = managedPackNames,
            )
        }

        /**
         * Removes all app-managed `songyan-pinyin` models (and their bindings on `songyan-pinyin`
         * schemas) and resets performance tier to [PerformanceTier.OFF], preserving custom
         * user-imported models and any files still referenced by non-`songyan-pinyin` schemas.
         */
        internal fun clearManagedModelSettings(
            previous: EngineFeatureSettings,
            managedGrammarNames: Set<String> = SongyanPinyinPatchContract.MANAGED_GRAMMAR_FILES,
            managedNeuralNames: Set<String> = SongyanPinyinPatchContract.MANAGED_NEURAL_FILES,
            managedPackNames: Set<String> = SongyanPinyinPatchContract.MANAGED_PACK_FILES,
        ): EngineFeatureSettings {
            val songyanSchemas = SongyanPinyinScheme.ALL_SCHEMA_IDS.toSet()
            val managedGrammarStoredNames =
                previous.grammarModels
                    .filter { isManagedStoredFile(it, managedGrammarNames) }
                    .map { it.name }
                    .toSet()
            val managedNeuralStoredNames =
                previous.neuralModels
                    .filter { isManagedStoredFile(it, managedNeuralNames) }
                    .map { it.name }
                    .toSet()
            val grammarMap = previous.grammar.toMutableMap()
            val neuralMap = previous.neural.toMutableMap()
            for (schemaId in SongyanPinyinScheme.ALL_SCHEMA_IDS) {
                if (grammarMap[schemaId]?.model in managedGrammarStoredNames) {
                    grammarMap.remove(schemaId)
                }
                if (neuralMap[schemaId]?.model in managedNeuralStoredNames) {
                    neuralMap.remove(schemaId)
                }
            }
            return pruneManagedFiles(
                settings =
                    previous.copy(
                        grammar = grammarMap,
                        neural = neuralMap,
                        songyanPinyin =
                            previous.songyanPinyin
                                .copy(performanceTier = PerformanceTier.OFF)
                                .normalized(),
                    ),
                songyanSchemas = songyanSchemas,
                keepGrammarName = null,
                keepNeuralName = null,
                targetFiles = emptyList(),
                managedGrammarNames = managedGrammarNames,
                managedNeuralNames = managedNeuralNames,
                managedPackNames = managedPackNames,
            )
        }

        private fun pruneManagedFiles(
            settings: EngineFeatureSettings,
            songyanSchemas: Set<String>,
            keepGrammarName: String?,
            keepNeuralName: String?,
            targetFiles: List<ModelFileSpec>,
            managedGrammarNames: Set<String>,
            managedNeuralNames: Set<String>,
            managedPackNames: Set<String>,
        ): EngineFeatureSettings {
            val targetGrammarLower =
                targetFiles
                    .filter { it.kind == ModelFileKind.GRAMMAR }
                    .map { it.fileName.lowercase() }
                    .toSet()
            val targetNeuralLower =
                targetFiles
                    .filter { it.kind == ModelFileKind.LANGUAGE_MODEL }
                    .map { it.fileName.lowercase() }
                    .toSet()
            val targetPackLower =
                targetFiles
                    .filter { it.kind == ModelFileKind.LANGUAGE_PACK }
                    .map { it.fileName.lowercase() }
                    .toSet()
            val otherGrammarRefs =
                settings.grammar
                    .filterKeys { it !in songyanSchemas }
                    .values
                    .mapNotNull { it.model }
                    .toSet()
            val otherNeuralRefs =
                settings.neural
                    .filterKeys { it !in songyanSchemas }
                    .values
                    .mapNotNull { it.model }
                    .toSet()
            val otherUsesSybase = otherNeuralRefs.any { it.endsWith(".sybase", ignoreCase = true) }

            val keptGrammar =
                settings.grammarModels.filter { stored ->
                    val labelLower = (stored.displayName ?: stored.name).lowercase()
                    stored.name == keepGrammarName ||
                        stored.name in otherGrammarRefs ||
                        labelLower !in managedGrammarNames ||
                        labelLower in targetGrammarLower
                }
            val keptNeural =
                settings.neuralModels.filter { stored ->
                    val labelLower = (stored.displayName ?: stored.name).lowercase()
                    stored.name == keepNeuralName ||
                        stored.name in otherNeuralRefs ||
                        labelLower !in managedNeuralNames ||
                        labelLower in targetNeuralLower
                }
            val keptPacks =
                settings.neuralPacks.filter { stored ->
                    val labelLower = (stored.displayName ?: stored.name).lowercase()
                    labelLower !in managedPackNames ||
                        labelLower in targetPackLower ||
                        otherUsesSybase
                }
            return settings.copy(
                grammarModels = keptGrammar,
                neuralModels = keptNeural,
                neuralPacks = keptPacks,
            )
        }
    }
}
