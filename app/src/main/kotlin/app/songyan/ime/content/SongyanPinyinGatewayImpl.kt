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
            SongyanPinyinSnapshot(
                settings = loadedSettings,
                userOwned = userOwned,
                installedGrammarFiles = installedGrammar,
                installedNeuralFiles = installedNeural,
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
                val grammarStored =
                    tier.grammarFileName?.let { fileName ->
                        withContext(Dispatchers.IO) {
                            findInstalled(
                                previous,
                                tier.requiredFiles().first { it.isGrammar && it.fileName == fileName },
                            )
                        }
                    }
                val neuralStored =
                    tier.neuralFileName?.let { fileName ->
                        withContext(Dispatchers.IO) {
                            findInstalled(
                                previous,
                                tier.requiredFiles().first { !it.isGrammar && it.fileName == fileName },
                            )
                        }
                    }
                if (tier != PerformanceTier.OFF && (grammarStored == null || neuralStored == null)) {
                    return@withLock FeatureChangeResult.Failure(appContext.getString(R.string.features_error_save))
                }
                val grammarMap = previous.grammar.toMutableMap()
                val neuralMap = previous.neural.toMutableMap()
                for (schemaId in SongyanPinyinScheme.ALL_SCHEMA_IDS) {
                    if (tier == PerformanceTier.OFF) {
                        grammarMap.remove(schemaId)
                        neuralMap.remove(schemaId)
                    } else {
                        grammarStored?.let { grammarMap[schemaId] = EngineFeatureSettings.GrammarChoice(it.name) }
                        neuralStored?.let {
                            neuralMap[schemaId] =
                                EngineFeatureSettings.NeuralChoice(
                                    model = it.name,
                                    prediction = previous.songyanPinyin.neuralPrediction,
                                )
                        }
                    }
                }
                val next =
                    previous.copy(
                        grammar = grammarMap,
                        neural = neuralMap,
                        songyanPinyin = previous.songyanPinyin.copy(performanceTier = tier).normalized(),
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
                                    if (spec.isGrammar) {
                                        current.copy(
                                            grammarModels =
                                                current.grammarModels.filter { it.name != stored.name } + stored,
                                        )
                                    } else {
                                        current.copy(
                                            neuralModels =
                                                current.neuralModels.filter { it.name != stored.name } + stored,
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
        val list = if (spec.isGrammar) settings.grammarModels else settings.neuralModels
        return list.firstOrNull { stored ->
            val label = stored.displayName ?: stored.name
            label.equals(spec.fileName, ignoreCase = true) &&
                if (spec.isGrammar) {
                    store.grammarModel(settings, stored.name) != null
                } else {
                    store.neuralModel(settings, stored.name) != null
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
        if (!succeeded) {
            withContext(Dispatchers.IO) {
                store.lock {
                    if (store.read() == next) store.write(previous)
                }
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
    }
}
