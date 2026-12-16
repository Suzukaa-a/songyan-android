package app.songyan.ime.content

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import app.songyan.ime.R
import app.songyan.ime.deploy.DeployContract
import app.songyan.ime.deploy.DeployMode
import app.songyan.ime.deploy.DeployRequest
import app.songyan.ime.deploy.RequestState
import app.songyan.ime.packages.EngineFeatureReport
import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.packages.FuzzyPinyin
import app.songyan.ime.packages.Prediction
import app.songyan.ime.packages.RecipeResourceBudget
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.packages.SongyanPinyinSettings
import app.songyan.ime.rime.SongyanModelKind
import app.songyan.ime.rime.SongyanModelValidator
import app.songyan.ime.settings.state.EngineFeaturesGateway
import app.songyan.ime.settings.state.EngineFeaturesSnapshot
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.settings.state.GrammarSelection
import app.songyan.ime.settings.state.LuaComponentInfo
import app.songyan.ime.settings.state.SettingsAppStateHolder
import app.songyan.ime.settings.state.StoredFeatureFile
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
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest

/**
 * The settings side of the engine features: what the active build reports, and changes that
 * store the new choice and redeploy the source in use. A change the deployment cannot publish is
 * undone, so the stored choices never claim what the keyboard does not do.
 */
internal class EngineFeaturesGatewayImpl(
    context: Context,
    private val storage: AppStorage,
    private val client: ImportDeployClient = ImportDeployClient(context.applicationContext, storage),
) : EngineFeaturesGateway {
    private val appContext = context.applicationContext
    private val store = EngineFeatureStore(storage)
    private val publisher = GenerationPublisher(storage)

    /** One change at a time: each is a read-modify-write of the settings plus a deployment. */
    private val changes = Mutex()

    override val available: Boolean = true

    override suspend fun load(schemaId: String): EngineFeaturesSnapshot? =
        withContext(Dispatchers.IO) {
            val active = publisher.readActive() ?: return@withContext null
            val build = File(storage.generationDir(active.generation), "build")
            val report =
                EngineFeatureReport.decode(
                    File(build, EngineFeatureReport.FILE_NAME).takeIf { it.isFile }?.readText(Charsets.UTF_8),
                ) ?: return@withContext null
            val schema = report.schemas[schemaId] ?: EngineFeatureReport.SchemaFeatures()
            val settings = store.read()
            EngineFeaturesSnapshot(
                schemaId = schemaId,
                typoCorrection = schema.typoCorrection,
                typoCorrectionOn = schema.typoCorrectionOn,
                fuzzyPinyin = schema.fuzzyPinyin,
                fuzzyPairs = schema.fuzzyPairs.toSet(),
                prediction = schema.prediction,
                predictionOn = schema.predictionOn,
                predictionDatabase = settings.predictionDatabase?.let(::info),
                lua = schema.lua,
                luaComponents =
                    schema.luaComponents.map {
                        LuaComponentInfo(it.prescription, it.displayName, it.list, it.enabled)
                    },
                grammar = schema.grammar,
                grammarModels = settings.grammarModels.map(::info),
                grammarChoice =
                    when (val choice = settings.grammar[schemaId]) {
                        null -> GrammarSelection.SchemeDefault
                        else -> choice.model?.let { GrammarSelection.Model(it) } ?: GrammarSelection.Off
                    },
                neuralModels = settings.neuralModels.map(::info),
                neuralPacks = settings.neuralPacks.map(::info),
                neuralModel = settings.neural[schemaId]?.model,
                neuralPrediction = settings.neural[schemaId]?.prediction ?: true,
            )
        }

    override suspend fun setTypoCorrection(enabled: Boolean) = change { it.copy(typoCorrection = enabled) }

    override suspend fun setFuzzyPinyin(
        schemaId: String,
        pairs: Set<String>,
    ): FeatureChangeResult {
        val known = FuzzyPinyin.allPairs.map { it.id }.filter { it in pairs }
        return change { settings ->
            val map = settings.fuzzyPinyin.toMutableMap()
            if (known.isEmpty()) map.remove(schemaId) else map[schemaId] = known
            settings.copy(fuzzyPinyin = map)
        }
    }

    override suspend fun setPrediction(enabled: Boolean) = change { it.copy(prediction = enabled) }

    override suspend fun setLuaComponent(
        schemaId: String,
        prescription: String,
        enabled: Boolean,
    ) = change { settings ->
        val map = settings.disabledLua.toMutableMap()
        val disabled = map[schemaId].orEmpty().toMutableSet()
        if (enabled) disabled.remove(prescription) else disabled.add(prescription)
        if (disabled.isEmpty()) map.remove(schemaId) else map[schemaId] = disabled.sorted()
        settings.copy(disabledLua = map)
    }

    override suspend fun setGrammar(
        schemaId: String,
        selection: GrammarSelection,
    ) = change { settings ->
        val map = settings.grammar.toMutableMap()
        when (selection) {
            GrammarSelection.SchemeDefault -> map.remove(schemaId)
            GrammarSelection.Off -> map[schemaId] = EngineFeatureSettings.GrammarChoice(null)
            is GrammarSelection.Model -> map[schemaId] = EngineFeatureSettings.GrammarChoice(selection.name)
        }
        settings.copy(grammar = map)
    }

    override suspend fun importPredictionDatabase(uri: Uri): FeatureChangeResult =
        storePrediction(importFile(uriSource(uri), displayName(uri), storage.featuresDir, ::predictionName, PREDICTION))

    override suspend fun importGrammarModel(uri: Uri): FeatureChangeResult =
        storeGrammar(importFile(uriSource(uri), displayName(uri), storage.grammarModelsDir, ::grammarName, GRAMMAR))

    override suspend fun importGrammarModel(
        schemaId: String,
        uri: Uri,
    ): FeatureChangeResult =
        storeGrammar(
            importFile(uriSource(uri), displayName(uri), storage.grammarModelsDir, ::grammarName, GRAMMAR),
            bindSchemaId = schemaId,
        )

    override suspend fun importPredictionDatabaseFromUrl(
        url: String,
        progress: (TransferProgress) -> Unit,
    ): FeatureChangeResult =
        storePrediction(downloaded(url, storage.featuresDir, ::predictionName, PREDICTION, progress))

    override suspend fun importGrammarModelFromUrl(
        url: String,
        progress: (TransferProgress) -> Unit,
    ): FeatureChangeResult = storeGrammar(downloaded(url, storage.grammarModelsDir, ::grammarName, GRAMMAR, progress))

    override suspend fun importGrammarModelFromUrl(
        schemaId: String,
        url: String,
        progress: (TransferProgress) -> Unit,
    ): FeatureChangeResult =
        storeGrammar(
            downloaded(url, storage.grammarModelsDir, ::grammarName, GRAMMAR, progress),
            bindSchemaId = schemaId,
        )

    override suspend fun applyModelsToAll(
        grammarSchemaIds: List<String>,
        grammarSelection: GrammarSelection?,
        neuralSchemaIds: List<String>,
        neuralModel: String?,
        neuralPrediction: Boolean,
    ): FeatureChangeResult =
        change { settings ->
            val grammarMap = settings.grammar.toMutableMap()
            if (grammarSelection != null) {
                for (id in grammarSchemaIds) {
                    when (grammarSelection) {
                        GrammarSelection.SchemeDefault -> grammarMap.remove(id)
                        GrammarSelection.Off -> grammarMap[id] = EngineFeatureSettings.GrammarChoice(null)
                        is GrammarSelection.Model ->
                            grammarMap[id] = EngineFeatureSettings.GrammarChoice(grammarSelection.name)
                    }
                }
            }
            val neuralMap = settings.neural.toMutableMap()
            for (id in neuralSchemaIds) {
                if (neuralModel == null) {
                    neuralMap.remove(id)
                } else {
                    neuralMap[id] =
                        EngineFeatureSettings.NeuralChoice(model = neuralModel, prediction = neuralPrediction)
                }
            }
            settings.copy(grammar = grammarMap, neural = neuralMap)
        }

    override suspend fun setNeuralModel(
        schemaId: String,
        name: String?,
    ) = change { settings ->
        val map = settings.neural.toMutableMap()
        if (name == null) {
            map.remove(schemaId)
        } else {
            val prev = map[schemaId]
            map[schemaId] = EngineFeatureSettings.NeuralChoice(model = name, prediction = prev?.prediction ?: true)
        }
        settings.copy(neural = map)
    }

    override suspend fun setNeuralPrediction(
        schemaId: String,
        enabled: Boolean,
    ) = change { settings ->
        val prev = settings.neural[schemaId] ?: return@change settings
        val map = settings.neural.toMutableMap()
        map[schemaId] = prev.copy(prediction = enabled)
        settings.copy(neural = map)
    }

    override suspend fun deleteGrammarModel(name: String): FeatureChangeResult =
        deleteModel(
            inUse = { settings -> settings.grammar.values.any { it.model == name } },
            update = { settings ->
                val resetTier =
                    settings.songyanPinyin.performanceTier != SongyanPinyinSettings.PerformanceTier.OFF &&
                        settings.grammar[SongyanPinyinScheme.PRIMARY_SCHEMA_ID]?.model == name
                settings.copy(
                    grammarModels = settings.grammarModels.filter { it.name != name },
                    grammar = settings.grammar.filterValues { it.model != name },
                    songyanPinyin =
                        if (resetTier) {
                            settings.songyanPinyin
                                .copy(performanceTier = SongyanPinyinSettings.PerformanceTier.OFF)
                                .normalized()
                        } else {
                            settings.songyanPinyin
                        },
                )
            },
        ).also { result ->
            if (result is FeatureChangeResult.Success) SettingsAppStateHolder.current.refresh()
        }

    override suspend fun deleteNeuralModel(name: String): FeatureChangeResult =
        deleteModel(
            inUse = { settings -> settings.neural.values.any { it.model == name } },
            update = { settings ->
                val resetTier =
                    settings.songyanPinyin.performanceTier != SongyanPinyinSettings.PerformanceTier.OFF &&
                        settings.neural[SongyanPinyinScheme.PRIMARY_SCHEMA_ID]?.model == name
                settings.copy(
                    neuralModels = settings.neuralModels.filter { it.name != name },
                    neural = settings.neural.filterValues { it.model != name },
                    songyanPinyin =
                        if (resetTier) {
                            settings.songyanPinyin
                                .copy(performanceTier = SongyanPinyinSettings.PerformanceTier.OFF)
                                .normalized()
                        } else {
                            settings.songyanPinyin
                        },
                )
            },
        ).also { result ->
            if (result is FeatureChangeResult.Success) SettingsAppStateHolder.current.refresh()
        }

    override suspend fun deleteNeuralPack(name: String): FeatureChangeResult =
        deleteModel(
            inUse = { settings ->
                settings.neural.values.any { it.model?.endsWith(".sybase", ignoreCase = true) == true }
            },
            update = { settings ->
                settings.copy(
                    neuralPacks = settings.neuralPacks.filter { it.name != name },
                )
            },
        ).also { result ->
            if (result is FeatureChangeResult.Success) SettingsAppStateHolder.current.refresh()
        }

    /** A model no input method uses only leaves the store; one in use takes a deployment without it. */
    private suspend fun deleteModel(
        inUse: (EngineFeatureSettings) -> Boolean,
        update: (EngineFeatureSettings) -> EngineFeatureSettings,
    ): FeatureChangeResult {
        val used = withContext(Dispatchers.IO) { store.lock { inUse(store.read()) } }
        return if (used) change(update) else storeOnly(update)
    }

    override suspend fun importNeuralModel(
        schemaId: String,
        uri: Uri,
    ): FeatureChangeResult =
        storeNeural(
            schemaId,
            importFile(uriSource(uri), displayName(uri), storage.neuralModelsDir, ::neuralName, NEURAL),
        )

    override suspend fun importNeuralModelFromUrl(
        schemaId: String,
        url: String,
        progress: (TransferProgress) -> Unit,
    ): FeatureChangeResult =
        storeNeural(schemaId, downloaded(url, storage.neuralModelsDir, ::neuralName, NEURAL, progress))

    override fun cancelRunning() = client.cancelCurrent()

    private suspend fun storePrediction(imported: Imported): FeatureChangeResult =
        when (imported) {
            is Imported.Refused -> imported.result
            is Imported.Stored -> {
                val enabled = withContext(Dispatchers.IO) { store.lock { store.read().prediction } }
                if (enabled) {
                    change { it.copy(predictionDatabase = imported.file) }
                } else {
                    storeOnly { it.copy(predictionDatabase = imported.file) }
                }
            }
        }

    private suspend fun storeGrammar(
        imported: Imported,
        bindSchemaId: String? = null,
    ): FeatureChangeResult =
        when (imported) {
            is Imported.Refused -> imported.result
            is Imported.Stored -> {
                val update: (EngineFeatureSettings) -> EngineFeatureSettings = { settings ->
                    val models = settings.grammarModels.filter { it.name != imported.file.name } + imported.file
                    if (bindSchemaId == null) {
                        settings.copy(grammarModels = models)
                    } else {
                        val map = settings.grammar.toMutableMap()
                        map[bindSchemaId] = EngineFeatureSettings.GrammarChoice(imported.file.name)
                        settings.copy(grammarModels = models, grammar = map)
                    }
                }
                val result = if (bindSchemaId != null) change(update) else storeOnly(update)
                result.also {
                    if (it is FeatureChangeResult.Success) SettingsAppStateHolder.current.refresh()
                }
            }
        }

    private suspend fun storeNeural(
        schemaId: String,
        imported: Imported,
    ): FeatureChangeResult =
        when (imported) {
            is Imported.Refused -> imported.result
            is Imported.Stored ->
                if (imported.file.name.endsWith(".sypack")) {
                    deleteModel(
                        inUse = { settings ->
                            settings.neural.values.any { it.model?.endsWith(".sybase", ignoreCase = true) == true }
                        },
                        update = { settings ->
                            val packs = settings.neuralPacks.filter { it.name != imported.file.name } + imported.file
                            settings.copy(neuralPacks = packs)
                        },
                    )
                } else {
                    change { settings ->
                        val models = settings.neuralModels.filter { it.name != imported.file.name } + imported.file
                        val map = settings.neural.toMutableMap()
                        val prev = map[schemaId]
                        map[schemaId] =
                            EngineFeatureSettings.NeuralChoice(
                                model = imported.file.name,
                                prediction = prev?.prediction ?: true,
                            )
                        settings.copy(neuralModels = models, neural = map)
                    }
                }
        }

    /** What a kind of feature file is checked against before it is stored. */
    private class FileKind(
        val invalidMessage: Int,
        val validate: (File) -> Unit,
    )

    private fun uriSource(uri: Uri): () -> InputStream =
        { appContext.contentResolver.openInputStream(uri) ?: throw IOException("unreadable") }

    /**
     * Has the deploy process download [url] (only that process may use the network), then imports
     * the file like a picked one. A failed download says why, and offers a retry when trying again
     * can help.
     */
    private suspend fun downloaded(
        url: String,
        directory: File,
        name: (String, File) -> String,
        kind: FileKind,
        progress: (TransferProgress) -> Unit,
    ): Imported =
        client.detached {
            val request = DeployRequest(DeployContract.newRequestId(), DeployMode.DOWNLOAD_FILE, url = url)
            val file = storage.downloadFile(request.requestId)
            try {
                when (val outcome = client.await(request, progress)) {
                    is DeployWait.Finished ->
                        if (outcome.status.state == RequestState.SUCCEEDED) {
                            // The download is complete; what follows is the install.
                            val size = withContext(Dispatchers.IO) { file.length() }
                            progress(TransferProgress(size, size))
                            importFile(
                                { FileInputStream(file) },
                                url.substringAfterLast('/').substringBefore('?'),
                                directory,
                                name,
                                kind,
                            )
                        } else {
                            val problem =
                                DictionaryImportProblems.kindNamed(outcome.status.problem)
                                    ?: DictionaryImportProblemKind.DOWNLOAD_FAILED
                            Imported.Refused(downloadFailure(problem, outcome.status.paths))
                        }

                    DeployWait.TimedOut ->
                        Imported.Refused(downloadFailure(DictionaryImportProblemKind.DEPLOY_TIMEOUT, emptyList()))

                    DeployWait.Unavailable ->
                        Imported.Refused(downloadFailure(DictionaryImportProblemKind.DEPLOY_UNAVAILABLE, emptyList()))
                }
            } finally {
                file.delete()
            }
        }

    private fun downloadFailure(
        problem: DictionaryImportProblemKind,
        paths: List<String>,
    ): FeatureChangeResult.Failure =
        FeatureChangeResult.Failure(
            // The dictionary size limit is not this file's limit, so a too-large file has its own words.
            message =
                if (problem == DictionaryImportProblemKind.FILE_TOO_LARGE) {
                    appContext.getString(R.string.features_error_too_large)
                } else {
                    DictionaryImportMessages.format(appContext, problem, paths)
                },
            retryable = DictionaryImportProblems.retryable(problem),
        )

    private sealed interface Imported {
        data class Stored(
            val file: EngineFeatureSettings.StoredFile,
        ) : Imported

        data class Refused(
            val result: FeatureChangeResult,
        ) : Imported
    }

    /** Copies [open]'s stream into [directory] under the name [name] gives its digest, once [kind] accepted it. */
    private suspend fun importFile(
        open: () -> InputStream,
        displayName: String?,
        directory: File,
        name: (String, File) -> String,
        kind: FileKind,
    ): Imported =
        client.detached {
            withContext(Dispatchers.IO) {
                directory.mkdirs()
                val temp = File(directory, ".import-" + System.nanoTime() + ".tmp")
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    val size =
                        open().use { stream ->
                            DigestOutputStream(FileOutputStream(temp), digest).use { output ->
                                DictionaryImportFiles.copyCapped(
                                    stream,
                                    output,
                                    RecipeResourceBudget.MODEL_FILE.toLong(),
                                )
                            }
                        }
                    try {
                        kind.validate(temp)
                    } catch (e: Exception) {
                        Log.i(TAG, "rejected feature file: " + e.message)
                        return@withContext refused(kind.invalidMessage)
                    }
                    val sha = digest.digest().toHexString()
                    val stored = EngineFeatureSettings.StoredFile(name(sha, temp), size, sha, displayName)
                    // Under the feature lock: a deployment never sees a half-moved file.
                    store.lock {
                        Files.move(
                            temp.toPath(),
                            File(directory, stored.name).toPath(),
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                    }
                    Imported.Stored(stored)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: DictionaryImportProblemException) {
                    refused(R.string.features_error_too_large)
                } catch (e: Exception) {
                    Log.w(TAG, "cannot read the feature file", e)
                    refused(R.string.features_error_read)
                } finally {
                    temp.delete()
                }
            }
        }

    private fun refused(message: Int) = Imported.Refused(FeatureChangeResult.Failure(appContext.getString(message)))

    /**
     * Records a downloaded or imported file in the feature store without redeploying the active
     * build, because storing a file does not enable it for any input method.
     */
    private suspend fun storeOnly(update: (EngineFeatureSettings) -> EngineFeatureSettings): FeatureChangeResult =
        client.detached {
            changes.withLock {
                withContext(Dispatchers.IO) {
                    store.lock {
                        val previous = store.read()
                        val next = update(previous)
                        if (next != previous) {
                            store.write(next)
                            store.deleteUnnamed(next)
                        }
                    }
                }
                FeatureChangeResult.Success
            }
        }

    /**
     * Stores the settings [update] makes and redeploys the source in use; on failure the previous
     * settings come back. Files no setting names any more are deleted either way.
     */
    private suspend fun change(update: (EngineFeatureSettings) -> EngineFeatureSettings): FeatureChangeResult =
        client.detached {
            changes.withLock {
                val previous = withContext(Dispatchers.IO) { store.lock { store.read() } }
                val next = update(previous)
                if (next == previous) return@withLock FeatureChangeResult.Success
                withContext(Dispatchers.IO) { store.lock { store.write(next) } }
                val outcome =
                    client.await(DeployRequest(DeployContract.newRequestId(), DeployMode.REDEPLOY_ACTIVE))
                val succeeded = outcome is DeployWait.Finished && outcome.status.state == RequestState.SUCCEEDED
                withContext(Dispatchers.IO) {
                    store.lock {
                        // Undo only our own change: a later write would have moved on from [next].
                        if (!succeeded && store.read() == next) store.write(previous)
                        store.deleteUnnamed(store.read())
                    }
                }
                when {
                    succeeded -> FeatureChangeResult.Success
                    outcome is DeployWait.Unavailable ->
                        FeatureChangeResult.Failure(
                            appContext.getString(R.string.scheme_import_error_deploy_unavailable),
                        )
                    else -> FeatureChangeResult.Failure(appContext.getString(R.string.features_error_save))
                }
            }
        }

    private fun info(stored: EngineFeatureSettings.StoredFile) =
        StoredFeatureFile(stored.name, stored.displayName ?: stored.name, stored.size)

    private fun predictionName(
        sha: String,
        @Suppress("UNUSED_PARAMETER") file: File,
    ) = "predict-" + sha.take(NAME_DIGEST) + ".db"

    private fun grammarName(
        sha: String,
        file: File,
    ): String = grammarFileName(sha, file)

    private fun neuralName(
        sha: String,
        file: File,
    ) = neuralFileName(sha, file)

    private suspend fun displayName(uri: Uri): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                appContext.contentResolver
                    .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            }.getOrNull()
        }

    companion object {
        private const val TAG = "EngineFeatures"
        private const val NAME_DIGEST = 16

        internal fun grammarFileName(
            sha: String,
            file: File,
        ): String =
            if (isSygrFile(file)) {
                "songyan-gram-" + sha.take(NAME_DIGEST) + ".sygr"
            } else {
                "songyan-model-" + sha.take(NAME_DIGEST) + ".gram"
            }

        internal fun neuralFileName(sha: String): String = "songyan-lm-" + sha.take(NAME_DIGEST) + ".sylm"

        internal fun neuralFileName(
            sha: String,
            file: File,
        ): String {
            val info = SongyanModelValidator.inspect(file) ?: return neuralFileName(sha)
            return when (info.kind) {
                SongyanModelKind.V10_BASE -> "songyan-lm-" + sha.take(NAME_DIGEST) + ".sybase"
                SongyanModelKind.V10_PACK -> {
                    val safePack =
                        info.packName
                            .orEmpty()
                            .filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' }
                            .ifEmpty { "pack" }
                    "songyan-pack-$safePack-" + sha.take(NAME_DIGEST) + ".sypack"
                }
                else -> neuralFileName(sha)
            }
        }

        internal fun validateGrammarFile(file: File) = GRAMMAR.validate(file)

        internal fun validateNeuralFile(file: File) = NEURAL.validate(file)

        private val PREDICTION =
            FileKind(R.string.features_error_prediction_file) { Prediction.validateDatabase(it.toPath()) }

        private const val SYGR_HEADER_BYTES = 104
        private const val MAX_GRAMMAR_FILE_BYTES = 512L * 1024L * 1024L
        private const val SYGR_BUCKET_BYTES = 65537L * 4L

        private fun readLeInt(
            buf: ByteArray,
            off: Int,
        ): Int =
            (buf[off].toInt() and 0xFF) or
                ((buf[off + 1].toInt() and 0xFF) shl 8) or
                ((buf[off + 2].toInt() and 0xFF) shl 16) or
                ((buf[off + 3].toInt() and 0xFF) shl 24)

        private fun readLeLong(
            buf: ByteArray,
            off: Int,
        ): Long =
            (readLeInt(buf, off).toLong() and 0xFFFFFFFFL) or
                ((readLeInt(buf, off + 4).toLong() and 0xFFFFFFFFL) shl 32)

        private fun isSygrFile(file: File): Boolean {
            val len = file.length()
            if (len < SYGR_HEADER_BYTES || len > MAX_GRAMMAR_FILE_BYTES) return false
            val header = ByteArray(12)
            FileInputStream(file).use { stream ->
                if (stream.read(header) != 12) return false
            }
            val validMagic =
                header[0] == 'S'.code.toByte() &&
                    header[1] == 'Y'.code.toByte() &&
                    header[2] == 'G'.code.toByte() &&
                    header[3] == 'R'.code.toByte()
            val version = readLeInt(header, 4)
            val maxOrder = readLeInt(header, 8)
            return validMagic && version == 1 && maxOrder == 4
        }

        private fun validateSygrHeader(file: File) {
            val len = file.length()
            if (len < SYGR_HEADER_BYTES || len > MAX_GRAMMAR_FILE_BYTES) {
                throw IOException("invalid SYGR file size")
            }
            val hdr = ByteArray(SYGR_HEADER_BYTES)
            FileInputStream(file).use { stream ->
                if (stream.read(hdr) != SYGR_HEADER_BYTES) throw IOException("truncated SYGR header")
            }
            val defaultLp = Float.fromBits(readLeInt(hdr, 16))
            val rearPen = Float.fromBits(readLeInt(hdr, 20))
            val invalidFloats =
                !defaultLp.isFinite() ||
                    defaultLp > 0f ||
                    defaultLp < -50f ||
                    !rearPen.isFinite() ||
                    kotlin.math.abs(rearPen) > 50f
            if (invalidFloats) {
                throw IOException("invalid SYGR header floats")
            }
            val entrySizes = longArrayOf(12L, 12L, 12L, 10L, 10L)
            for (i in 0 until 5) {
                val cnt = readLeLong(hdr, 24 + i * 8)
                val off = readLeLong(hdr, 64 + i * 8)
                if (cnt == 0L) continue
                if (cnt < 0L || cnt > 50_000_000L || off < SYGR_HEADER_BYTES || off > len) {
                    throw IOException("invalid SYGR table bounds")
                }
                val rem = len - off
                if (rem < SYGR_BUCKET_BYTES || cnt > (rem - SYGR_BUCKET_BYTES) / entrySizes[i]) {
                    throw IOException("truncated SYGR table $i")
                }
            }
        }

        private val GRAMMAR =
            FileKind(R.string.features_error_grammar_file) { file ->
                val len = file.length()
                if (len < 48L || len > MAX_GRAMMAR_FILE_BYTES) throw IOException("invalid grammar model size")
                if (isSygrFile(file)) {
                    validateSygrHeader(file)
                    return@FileKind
                }
                val header = ByteArray(44)
                FileInputStream(file).use { stream ->
                    if (stream.read(header) != 44) throw IOException("unreadable grammar header")
                }
                val isOctagram = header.decodeToString(0, 17) == "Rime::Grammar/1.0"
                if (!isOctagram) {
                    throw IOException("invalid grammar model header (expected SYGR v1 or Rime::Grammar/1.0)")
                }
                // Validate Darts double-array bounds at offsets 36..43 so truncated .gram files cannot crash octagram.
                val arraySize = readLeInt(header, 36).toLong() and 0xFFFFFFFFL
                val arrayRelOff = readLeInt(header, 40).toLong() and 0xFFFFFFFFL
                val baseOff = 40L + arrayRelOff
                if (arraySize == 0L || baseOff > len || arraySize > (len - baseOff) / 4L) {
                    throw IOException("invalid octagram Darts array bounds")
                }
            }

        private val NEURAL =
            FileKind(R.string.features_error_neural_file) { file ->
                val info =
                    SongyanModelValidator.inspect(file)
                        ?: throw IOException("invalid SongyanLM header (expected SYLM v1/v2, SYBS, or SYPK)")
                if (info.kind != SongyanModelKind.LEGACY_V9 &&
                    info.kind != SongyanModelKind.V10_BASE &&
                    info.kind != SongyanModelKind.V10_PACK
                ) {
                    throw IOException("unsupported SongyanLM file kind: ${info.kind}")
                }
            }
    }
}
