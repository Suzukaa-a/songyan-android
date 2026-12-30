package app.songyan.ime.content

import android.content.Context
import android.util.Log
import app.songyan.ime.R
import app.songyan.ime.deploy.DeployContract
import app.songyan.ime.deploy.DeployMode
import app.songyan.ime.deploy.DeployRequest
import app.songyan.ime.deploy.RequestState
import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.packages.ModelLoadFailure
import app.songyan.ime.packages.ModelRuntimeReceipt
import app.songyan.ime.packages.RecipeResourceBudget
import app.songyan.ime.packages.SongyanPinyinPatch
import app.songyan.ime.packages.SongyanPinyinPatchContract
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.packages.SongyanPinyinSettings
import app.songyan.ime.packages.SongyanPinyinSettings.ModelFileKind
import app.songyan.ime.packages.SongyanPinyinSettings.ModelFileSpec
import app.songyan.ime.packages.SongyanPinyinSettings.PerformanceTier
import app.songyan.ime.settings.state.DegradedModelNotice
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
            val (all, receipt) = store.lock { store.read() to store.readRuntimeReceipt() }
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
                )
            val degradedModel = resolveDegradedModelNotice(all, receipt)
            SongyanPinyinSnapshot(
                settings = loadedSettings,
                userOwned = userOwned,
                installedGrammarFiles = installedGrammar,
                installedNeuralFiles = installedNeural,
                downloadedManagedBytes = managedBytes,
                upgradePending = upgradePending,
                cantoneseLexiconSupported = yueSupported,
                degradedModel = degradedModel,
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
                val toDownload =
                    withContext(Dispatchers.IO) {
                        tier.requiredFiles().filter { spec -> findInstalled(initial, spec) == null }
                    }
                val downloadedBySpec =
                    if (toDownload.isNotEmpty()) {
                        when (val outcome = downloadMissingModels(toDownload, progress)) {
                            is DownloadOutcome.Failed -> return@withLock outcome.failure
                            is DownloadOutcome.Succeeded -> outcome.storedBySpec
                        }
                    } else {
                        emptyMap()
                    }
                val previous = withContext(Dispatchers.IO) { store.lock { store.read() } }
                val requiredSpecs = tier.requiredFiles()
                val resolvedBySpec =
                    withContext(Dispatchers.IO) {
                        requiredSpecs.associateWith { spec ->
                            downloadedBySpec[spec]?.takeIf { isStoredInstalled(previous, spec.kind, it.name) }
                                ?: findInstalled(previous, spec)
                        }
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
                val replacedNeural = setOfNotNull(neuralStored?.name)
                val replacedGrammar = setOfNotNull(grammarStored?.name)
                if (next == previous) {
                    withContext(Dispatchers.IO) {
                        store.lock {
                            val current = store.read()
                            store.deleteUnnamed(current)
                            store.reconcileRuntimeReceipt(
                                settings = current,
                                replacedNeuralFiles = replacedNeural,
                                replacedGrammarFiles = replacedGrammar,
                            )
                        }
                    }
                    return@withLock FeatureChangeResult.Success
                }
                val activeSourceId = withContext(Dispatchers.IO) { publisher.readActive()?.sourceId }
                val result =
                    if (activeSourceId != sourceId) {
                        withContext(Dispatchers.IO) {
                            store.lock {
                                store.write(next)
                                store.deleteUnnamed(next)
                                store.reconcileRuntimeReceipt(
                                    settings = next,
                                    replacedNeuralFiles = replacedNeural,
                                    replacedGrammarFiles = replacedGrammar,
                                )
                            }
                        }
                        FeatureChangeResult.Success
                    } else {
                        withContext(Dispatchers.IO) {
                            store.lock {
                                store.write(next)
                                store.reconcileRuntimeReceipt(
                                    settings = next,
                                    replacedNeuralFiles = replacedNeural,
                                    replacedGrammarFiles = replacedGrammar,
                                )
                            }
                        }
                        redeployOrRollback(previous, next)
                    }
                if (result is FeatureChangeResult.Success) {
                    SettingsAppStateHolder.current.refresh()
                }
                result
            }
        }

    override suspend fun repairDamagedManagedModels(
        sourceId: String,
        progress: (TransferProgress) -> Unit,
    ): FeatureChangeResult =
        client.detached {
            changes.withLock {
                val (initial, receipt) =
                    withContext(Dispatchers.IO) {
                        store.lock { store.read() to store.readRuntimeReceipt() }
                    }
                val targets = damagedManagedTargets(initial, receipt)
                if (targets.isEmpty()) {
                    return@withLock FeatureChangeResult.Success
                }
                val downloadedBySpec =
                    when (val outcome = downloadMissingModels(targets.map { it.spec }, progress)) {
                        is DownloadOutcome.Failed -> return@withLock outcome.failure
                        is DownloadOutcome.Succeeded -> outcome.storedBySpec
                    }

                val previous = withContext(Dispatchers.IO) { store.lock { store.read() } }
                val resolvedByTarget =
                    withContext(Dispatchers.IO) {
                        resolveRepairReplacements(
                            settings = previous,
                            targets = targets,
                            downloadedBySpec = downloadedBySpec,
                            isInstalled = { kind, name -> isStoredInstalled(previous, kind, name) },
                        )
                    }
                if (resolvedByTarget == null) {
                    return@withLock FeatureChangeResult.Failure(appContext.getString(R.string.features_error_save))
                }
                val next =
                    replaceDamagedManagedBindings(
                        previous = previous,
                        replacements = resolvedByTarget,
                    )
                val replacedNeural =
                    targets
                        .filter { it.spec.kind == ModelFileKind.LANGUAGE_MODEL }
                        .flatMap { listOfNotNull(it.oldStoredName, resolvedByTarget[it]?.name) }
                        .toSet()
                val replacedGrammar =
                    targets
                        .filter { it.spec.kind == ModelFileKind.GRAMMAR }
                        .flatMap { listOfNotNull(it.oldStoredName, resolvedByTarget[it]?.name) }
                        .toSet()
                val activeSourceId = withContext(Dispatchers.IO) { publisher.readActive()?.sourceId }
                val result =
                    if (activeSourceId != sourceId) {
                        withContext(Dispatchers.IO) {
                            store.lock {
                                if (next != previous) store.write(next)
                                store.deleteUnnamed(next)
                                store.reconcileRuntimeReceipt(
                                    settings = next,
                                    replacedNeuralFiles = replacedNeural,
                                    replacedGrammarFiles = replacedGrammar,
                                )
                            }
                        }
                        FeatureChangeResult.Success
                    } else {
                        withContext(Dispatchers.IO) {
                            store.lock {
                                if (next != previous) store.write(next)
                                store.reconcileRuntimeReceipt(
                                    settings = next,
                                    replacedNeuralFiles = replacedNeural,
                                    replacedGrammarFiles = replacedGrammar,
                                )
                            }
                        }
                        redeployOrRollback(previous, next)
                    }
                if (result is FeatureChangeResult.Success) {
                    SettingsAppStateHolder.current.refresh()
                }
                result
            }
        }

    override suspend fun retryModelLoad(sourceId: String): FeatureChangeResult =
        client.detached {
            changes.withLock {
                withContext(Dispatchers.IO) {
                    store.lock {
                        val current = store.read()
                        val neuralFiles =
                            SongyanPinyinScheme.ALL_SCHEMA_IDS
                                .mapNotNull { current.neural[it]?.model }
                                .toSet()
                        val grammarFiles =
                            SongyanPinyinScheme.ALL_SCHEMA_IDS
                                .mapNotNull { current.grammar[it]?.model }
                                .toSet()
                        store.reconcileRuntimeReceipt(
                            settings = current,
                            replacedNeuralFiles = neuralFiles,
                            replacedGrammarFiles = grammarFiles,
                        )
                    }
                }
                val activeSourceId = withContext(Dispatchers.IO) { publisher.readActive()?.sourceId }
                val result =
                    if (activeSourceId != sourceId) {
                        FeatureChangeResult.Success
                    } else {
                        val outcome =
                            client.await(DeployRequest(DeployContract.newRequestId(), DeployMode.REDEPLOY_ACTIVE))
                        val succeeded =
                            outcome is DeployWait.Finished && outcome.status.state == RequestState.SUCCEEDED
                        when {
                            succeeded -> FeatureChangeResult.Success
                            outcome is DeployWait.Unavailable ->
                                FeatureChangeResult.Failure(
                                    appContext.getString(R.string.scheme_import_error_deploy_unavailable),
                                )
                            else -> FeatureChangeResult.Failure(appContext.getString(R.string.features_error_save))
                        }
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
                    withContext(Dispatchers.IO) {
                        store.lock {
                            val current = store.read()
                            store.deleteUnnamed(current)
                            store.reconcileRuntimeReceipt(current)
                        }
                    }
                    return@withLock FeatureChangeResult.Success
                }
                val activeSourceId = withContext(Dispatchers.IO) { publisher.readActive()?.sourceId }
                val result =
                    if (activeSourceId != sourceId) {
                        withContext(Dispatchers.IO) {
                            store.lock {
                                store.write(next)
                                store.deleteUnnamed(next)
                                store.reconcileRuntimeReceipt(next)
                            }
                        }
                        FeatureChangeResult.Success
                    } else {
                        withContext(Dispatchers.IO) {
                            store.lock {
                                store.write(next)
                                store.reconcileRuntimeReceipt(next)
                            }
                        }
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

    private sealed interface DownloadOutcome {
        data class Succeeded(
            val storedBySpec: Map<ModelFileSpec, EngineFeatureSettings.StoredFile>,
        ) : DownloadOutcome

        data class Failed(
            val failure: FeatureChangeResult.Failure,
        ) : DownloadOutcome
    }

    private suspend fun downloadMissingModels(
        missing: List<ModelFileSpec>,
        progress: (TransferProgress) -> Unit,
    ): DownloadOutcome {
        val totalApprox = missing.sumOf { it.approxBytes }
        var completedBytes = 0L
        val storedBySpec = LinkedHashMap<ModelFileSpec, EngineFeatureSettings.StoredFile>()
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
                            return DownloadOutcome.Failed(downloadFailure(problem, outcome.status.paths))
                        }
                        val stored =
                            installDownloadedModel(downloadedFile, spec)
                                ?: return DownloadOutcome.Failed(
                                    FeatureChangeResult.Failure(
                                        appContext.getString(
                                            if (spec.isGrammar) {
                                                R.string.features_error_grammar_file
                                            } else {
                                                R.string.features_error_neural_file
                                            },
                                        ),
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
                                    }
                                store.write(updated)
                            }
                        }
                        storedBySpec[spec] = stored
                        completedBytes += stored.size
                    }

                    DeployWait.TimedOut ->
                        return DownloadOutcome.Failed(
                            downloadFailure(DictionaryImportProblemKind.DEPLOY_TIMEOUT, emptyList()),
                        )

                    DeployWait.Unavailable ->
                        return DownloadOutcome.Failed(
                            downloadFailure(DictionaryImportProblemKind.DEPLOY_UNAVAILABLE, emptyList()),
                        )
                }
            } finally {
                downloadedFile.delete()
            }
        }
        progress(TransferProgress(completedBytes, completedBytes))
        return DownloadOutcome.Succeeded(storedBySpec)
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
                        EngineFeaturesGatewayImpl.neuralFileName(sha)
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

    private fun isStoredInstalled(
        settings: EngineFeatureSettings,
        kind: ModelFileKind,
        storedName: String,
    ): Boolean =
        when (kind) {
            ModelFileKind.GRAMMAR -> store.grammarModel(settings, storedName) != null
            ModelFileKind.LANGUAGE_MODEL -> store.neuralModel(settings, storedName) != null
        }

    private fun findInstalled(
        settings: EngineFeatureSettings,
        spec: ModelFileSpec,
    ): EngineFeatureSettings.StoredFile? {
        val list =
            when (spec.kind) {
                ModelFileKind.GRAMMAR -> settings.grammarModels
                ModelFileKind.LANGUAGE_MODEL -> settings.neuralModels
            }
        return list.firstOrNull { stored ->
            val label = stored.displayName ?: stored.name
            label.equals(spec.fileName, ignoreCase = true) && isStoredInstalled(settings, spec.kind, stored.name)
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

        internal data class ManagedRepairTarget(
            val oldStoredName: String,
            val spec: ModelFileSpec,
        )

        /**
         * Resolves whether [receipt] contains an active failure for any model currently selected on
         * a `songyan-pinyin` schema, and whether that failing file is user-imported.
         */
        internal fun resolveDegradedModelNotice(
            settings: EngineFeatureSettings,
            receipt: ModelRuntimeReceipt?,
            managedGrammarNames: Set<String> = SongyanPinyinPatchContract.MANAGED_GRAMMAR_FILES,
            managedNeuralNames: Set<String> = SongyanPinyinPatchContract.MANAGED_NEURAL_FILES,
        ): DegradedModelNotice? {
            if (receipt == null || receipt.isEmpty) return null
            val activeNeuralFiles =
                SongyanPinyinScheme.ALL_SCHEMA_IDS.mapNotNull { settings.neural[it]?.model }.toSet()
            val activeGrammarFiles =
                SongyanPinyinScheme.ALL_SCHEMA_IDS.mapNotNull { settings.grammar[it]?.model }.toSet()

            val neuralNotice =
                receipt.neural?.takeIf { it.file in activeNeuralFiles }?.let { entry ->
                    val stored = settings.neuralModels.firstOrNull { it.name == entry.file }
                    val managed = stored != null && isManagedStoredFile(stored, managedNeuralNames)
                    DegradedModelNotice(outcome = entry.outcome, isUserImported = !managed)
                }
            val grammarNotice =
                receipt.grammar?.takeIf { it.file in activeGrammarFiles }?.let { entry ->
                    val stored = settings.grammarModels.firstOrNull { it.name == entry.file }
                    val managed = stored != null && isManagedStoredFile(stored, managedGrammarNames)
                    DegradedModelNotice(outcome = entry.outcome, isUserImported = !managed)
                }
            val chosen =
                when {
                    neuralNotice?.outcome == ModelLoadFailure.DAMAGED -> neuralNotice
                    grammarNotice?.outcome == ModelLoadFailure.DAMAGED -> grammarNotice
                    else -> neuralNotice ?: grammarNotice
                } ?: return null
            if (chosen.outcome != ModelLoadFailure.DAMAGED || chosen.isUserImported) {
                return chosen
            }
            val redownloadFiles =
                damagedManagedTargets(
                    settings = settings,
                    receipt = receipt,
                    managedGrammarNames = managedGrammarNames,
                    managedNeuralNames = managedNeuralNames,
                ).map { it.spec }
            return chosen.copy(redownloadFiles = redownloadFiles)
        }

        /**
         * Resolves each repair [targets] entry strictly to the freshly downloaded [StoredFile] in
         * [downloadedBySpec] (verified against [settings] and [isInstalled]). Never falls back to
         * matching by `displayName`, which would otherwise pick an older damaged entry with the
         * same `displayName` ahead of the newly appended download.
         */
        internal fun resolveRepairReplacements(
            settings: EngineFeatureSettings,
            targets: List<ManagedRepairTarget>,
            downloadedBySpec: Map<ModelFileSpec, EngineFeatureSettings.StoredFile>,
            isInstalled: (ModelFileKind, String) -> Boolean = { _, _ -> true },
        ): Map<ManagedRepairTarget, EngineFeatureSettings.StoredFile>? {
            val resolved = LinkedHashMap<ManagedRepairTarget, EngineFeatureSettings.StoredFile>(targets.size)
            for (target in targets) {
                val downloaded = downloadedBySpec[target.spec] ?: return null
                val list =
                    when (target.spec.kind) {
                        ModelFileKind.GRAMMAR -> settings.grammarModels
                        ModelFileKind.LANGUAGE_MODEL -> settings.neuralModels
                    }
                val persisted = list.firstOrNull { it.name == downloaded.name } ?: return null
                if (!isInstalled(target.spec.kind, persisted.name)) return null
                resolved[target] = persisted
            }
            return resolved
        }

        /**
         * Finds ONLY the damaged app-managed model file(s) bound to `songyan-pinyin`, never
         * including user-imported models.
         */
        internal fun damagedManagedTargets(
            settings: EngineFeatureSettings,
            receipt: ModelRuntimeReceipt?,
            managedGrammarNames: Set<String> = SongyanPinyinPatchContract.MANAGED_GRAMMAR_FILES,
            managedNeuralNames: Set<String> = SongyanPinyinPatchContract.MANAGED_NEURAL_FILES,
        ): List<ManagedRepairTarget> {
            if (receipt == null) return emptyList()
            val specsByLowerName =
                PerformanceTier.entries
                    .flatMap { it.requiredFiles() }
                    .associateBy { it.fileName.lowercase() }
            val activeNeuralFiles =
                SongyanPinyinScheme.ALL_SCHEMA_IDS.mapNotNull { settings.neural[it]?.model }.toSet()
            val activeGrammarFiles =
                SongyanPinyinScheme.ALL_SCHEMA_IDS.mapNotNull { settings.grammar[it]?.model }.toSet()
            val targets = mutableListOf<ManagedRepairTarget>()
            receipt.neural
                ?.takeIf { it.outcome == ModelLoadFailure.DAMAGED && it.file in activeNeuralFiles }
                ?.let { e ->
                    val stored = settings.neuralModels.firstOrNull { it.name == e.file }
                    if (stored != null && isManagedStoredFile(stored, managedNeuralNames)) {
                        val labelLower = (stored.displayName ?: stored.name).lowercase()
                        specsByLowerName[labelLower]?.let { spec ->
                            targets += ManagedRepairTarget(oldStoredName = e.file, spec = spec)
                        }
                    }
                }
            receipt.grammar
                ?.takeIf { it.outcome == ModelLoadFailure.DAMAGED && it.file in activeGrammarFiles }
                ?.let { e ->
                    val stored = settings.grammarModels.firstOrNull { it.name == e.file }
                    if (stored != null && isManagedStoredFile(stored, managedGrammarNames)) {
                        val labelLower = (stored.displayName ?: stored.name).lowercase()
                        specsByLowerName[labelLower]?.let { spec ->
                            targets += ManagedRepairTarget(oldStoredName = e.file, spec = spec)
                        }
                    }
                }
            return targets
        }

        /**
         * Updates ONLY the bindings that pointed to a repaired damaged managed file (if its stored
         * file name changed), leaving every other model selection and `performanceTier` untouched.
         */
        internal fun replaceDamagedManagedBindings(
            previous: EngineFeatureSettings,
            replacements: Map<ManagedRepairTarget, EngineFeatureSettings.StoredFile>,
        ): EngineFeatureSettings {
            val neuralMap = previous.neural.toMutableMap()
            val grammarMap = previous.grammar.toMutableMap()
            val removedNeural = mutableSetOf<String>()
            val removedGrammar = mutableSetOf<String>()
            for ((target, replacement) in replacements) {
                if (replacement.name == target.oldStoredName) continue
                when (target.spec.kind) {
                    ModelFileKind.LANGUAGE_MODEL -> {
                        for ((schemaId, choice) in previous.neural) {
                            if (choice.model == target.oldStoredName) {
                                neuralMap[schemaId] = choice.copy(model = replacement.name)
                            }
                        }
                        removedNeural += target.oldStoredName
                    }
                    ModelFileKind.GRAMMAR -> {
                        for ((schemaId, choice) in previous.grammar) {
                            if (choice.model == target.oldStoredName) {
                                grammarMap[schemaId] = EngineFeatureSettings.GrammarChoice(replacement.name)
                            }
                        }
                        removedGrammar += target.oldStoredName
                    }
                }
            }
            return previous.copy(
                neural = neuralMap,
                grammar = grammarMap,
                neuralModels = previous.neuralModels.filter { it.name !in removedNeural },
                grammarModels = previous.grammarModels.filter { it.name !in removedGrammar },
            )
        }

        /**
         * Returns the total disk bytes occupied by app-managed `songyan-pinyin` models currently
         * present on disk, excluding any custom user-imported models.
         */
        internal fun downloadedManagedBytes(
            settings: EngineFeatureSettings,
            store: EngineFeatureStore,
            managedGrammarNames: Set<String> = SongyanPinyinPatchContract.MANAGED_GRAMMAR_FILES,
            managedNeuralNames: Set<String> = SongyanPinyinPatchContract.MANAGED_NEURAL_FILES,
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
            return grammarBytes + neuralBytes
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
            return settings.copy(
                grammarModels = keptGrammar,
                neuralModels = keptNeural,
            )
        }
    }
}
