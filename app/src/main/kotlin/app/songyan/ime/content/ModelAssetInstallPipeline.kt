package app.songyan.ime.content

import android.content.Context
import app.songyan.ime.R
import app.songyan.ime.deploy.DeployContract
import app.songyan.ime.deploy.DeployMode
import app.songyan.ime.deploy.DeployRequest
import app.songyan.ime.deploy.RequestState
import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.packages.RecipeResourceBudget
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.storage.EngineFeatureStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Outcome of staging, hashing, validating, and atomically installing a model file. */
internal sealed interface ModelStageResult {
    data class Stored(
        val file: EngineFeatureSettings.StoredFile,
    ) : ModelStageResult

    data class TooLarge(
        val cause: DictionaryImportProblemException,
    ) : ModelStageResult

    data class Invalid(
        val cause: Exception,
    ) : ModelStageResult

    data class ReadFailed(
        val cause: Exception,
    ) : ModelStageResult
}

/**
 * Shared model-file staging, download-failure mapping, and active-redeploy rollback helpers used
 * by both [EngineFeaturesGatewayImpl] and [SongyanPinyinGatewayImpl].
 */
internal object ModelAssetInstallPipeline {
    /**
     * Copies [open]'s stream into a temporary file in [directory], computes its SHA-256 digest
     * while capping at [maxBytes], validates it via [validate], builds its stored filename via
     * [buildFileName], and moves it atomically into place under [store]'s lock.
     */
    suspend fun stageModelFile(
        open: () -> InputStream,
        displayName: String?,
        directory: File,
        store: EngineFeatureStore,
        validate: (File) -> Unit,
        buildFileName: (sha: String, file: File) -> String,
        maxBytes: Long = RecipeResourceBudget.MODEL_FILE.toLong(),
    ): ModelStageResult =
        withContext(Dispatchers.IO) {
            directory.mkdirs()
            val temp = File(directory, ".import-" + System.nanoTime() + ".tmp")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                val size =
                    open().use { stream ->
                        DigestOutputStream(FileOutputStream(temp), digest).use { output ->
                            DictionaryImportFiles.copyCapped(stream, output, maxBytes)
                        }
                    }
                try {
                    validate(temp)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withContext ModelStageResult.Invalid(e)
                }
                val sha = digest.digest().toHexString()
                val stored = EngineFeatureSettings.StoredFile(buildFileName(sha, temp), size, sha, displayName)
                // Under the feature lock: a deployment never sees a half-moved file.
                store.lock {
                    Files.move(
                        temp.toPath(),
                        File(directory, stored.name).toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
                ModelStageResult.Stored(stored)
            } catch (e: CancellationException) {
                throw e
            } catch (e: DictionaryImportProblemException) {
                ModelStageResult.TooLarge(e)
            } catch (e: Exception) {
                ModelStageResult.ReadFailed(e)
            } finally {
                temp.delete()
            }
        }

    fun downloadFailure(
        appContext: Context,
        problem: DictionaryImportProblemKind,
        paths: List<String>,
    ): FeatureChangeResult.Failure =
        downloadFailure(
            problem = problem,
            paths = paths,
            tooLargeMessage = { appContext.getString(R.string.features_error_too_large) },
            formatMessage = { kind, detailPaths -> DictionaryImportMessages.format(appContext, kind, detailPaths) },
        )

    internal fun downloadFailure(
        problem: DictionaryImportProblemKind,
        paths: List<String>,
        tooLargeMessage: () -> String,
        formatMessage: (DictionaryImportProblemKind, List<String>) -> String,
    ): FeatureChangeResult.Failure =
        FeatureChangeResult.Failure(
            // The dictionary size limit is not this file's limit, so a too-large file has its own words.
            message =
                if (problem == DictionaryImportProblemKind.FILE_TOO_LARGE) {
                    tooLargeMessage()
                } else {
                    formatMessage(problem, paths)
                },
            retryable = DictionaryImportProblems.retryable(problem),
        )

    /**
     * Maps any non-success [DeployWait] download outcome to a [FeatureChangeResult.Failure],
     * returning `null` only when the download finished with [RequestState.SUCCEEDED].
     */
    fun downloadWaitFailure(
        appContext: Context,
        outcome: DeployWait,
    ): FeatureChangeResult.Failure? =
        downloadWaitFailure(outcome) { problem, paths -> downloadFailure(appContext, problem, paths) }

    internal fun downloadWaitFailure(
        outcome: DeployWait,
        onProblem: (DictionaryImportProblemKind, List<String>) -> FeatureChangeResult.Failure,
    ): FeatureChangeResult.Failure? =
        when (outcome) {
            is DeployWait.Finished ->
                if (outcome.status.state == RequestState.SUCCEEDED) {
                    null
                } else {
                    val problem =
                        DictionaryImportProblems.kindNamed(outcome.status.problem)
                            ?: DictionaryImportProblemKind.DOWNLOAD_FAILED
                    onProblem(problem, outcome.status.paths)
                }

            DeployWait.TimedOut -> onProblem(DictionaryImportProblemKind.DEPLOY_TIMEOUT, emptyList())
            DeployWait.Unavailable -> onProblem(DictionaryImportProblemKind.DEPLOY_UNAVAILABLE, emptyList())
        }

    /** Maps a [DeployMode.REDEPLOY_ACTIVE] wait outcome to a [FeatureChangeResult]. */
    fun redeployActiveResult(
        appContext: Context,
        outcome: DeployWait,
    ): FeatureChangeResult =
        redeployActiveResult(
            outcome = outcome,
            unavailableMessage = { appContext.getString(R.string.scheme_import_error_deploy_unavailable) },
            saveErrorMessage = { appContext.getString(R.string.features_error_save) },
        )

    internal fun redeployActiveResult(
        outcome: DeployWait,
        unavailableMessage: () -> String,
        saveErrorMessage: () -> String,
    ): FeatureChangeResult =
        when {
            outcome is DeployWait.Finished && outcome.status.state == RequestState.SUCCEEDED ->
                FeatureChangeResult.Success
            outcome is DeployWait.Unavailable -> FeatureChangeResult.Failure(unavailableMessage())
            else -> FeatureChangeResult.Failure(saveErrorMessage())
        }

    /**
     * Redeploys the active build and rolls [store] back from [next] to [previous] if the redeploy
     * fails and no later write has superseded [next]. Unnamed model files are deleted either way.
     */
    suspend fun redeployOrRollback(
        appContext: Context,
        client: ImportDeployClient,
        store: EngineFeatureStore,
        previous: EngineFeatureSettings,
        next: EngineFeatureSettings,
    ): FeatureChangeResult =
        redeployOrRollback(
            store = store,
            previous = previous,
            next = next,
            awaitDeploy = { client.await(DeployRequest(DeployContract.newRequestId(), DeployMode.REDEPLOY_ACTIVE)) },
            mapOutcome = { outcome -> redeployActiveResult(appContext, outcome) },
        )

    internal suspend fun redeployOrRollback(
        store: EngineFeatureStore,
        previous: EngineFeatureSettings,
        next: EngineFeatureSettings,
        awaitDeploy: suspend () -> DeployWait,
        mapOutcome: (DeployWait) -> FeatureChangeResult,
    ): FeatureChangeResult {
        val outcome = awaitDeploy()
        val succeeded = outcome is DeployWait.Finished && outcome.status.state == RequestState.SUCCEEDED
        withContext(Dispatchers.IO) {
            store.lock {
                // Undo only our own change: a later write would have moved on from [next].
                if (!succeeded && store.read() == next) store.write(previous)
                store.deleteUnnamed(store.read())
            }
        }
        return mapOutcome(outcome)
    }
}
