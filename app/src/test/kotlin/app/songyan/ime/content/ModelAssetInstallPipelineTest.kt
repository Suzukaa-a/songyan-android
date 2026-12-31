package app.songyan.ime.content

import app.songyan.ime.deploy.RequestState
import app.songyan.ime.deploy.RequestStatus
import app.songyan.ime.packages.EngineFeatureSettings
import app.songyan.ime.packages.EngineFeatureSettings.GrammarChoice
import app.songyan.ime.packages.EngineFeatureSettings.StoredFile
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.storage.AppStorage
import app.songyan.ime.storage.EngineFeatureStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class ModelAssetInstallPipelineTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun setupStore(): Pair<AppStorage, EngineFeatureStore> {
        val storage = AppStorage(tempFolder.newFolder("pipeline-store"))
        storage.grammarModelsDir.mkdirs()
        storage.neuralModelsDir.mkdirs()
        return storage to EngineFeatureStore(storage)
    }

    private fun hasTempFiles(dir: File): Boolean =
        dir.listFiles().orEmpty().any { it.name.startsWith(".import-") && it.name.endsWith(".tmp") }

    private fun isEmptyDir(dir: File): Boolean = dir.listFiles().orEmpty().isEmpty()

    @Test
    fun stageModelFileHashesValidatesMovesAtomicallyAndCleansTemp() =
        runTest {
            val (storage, store) = setupStore()
            val payload = "valid-model-bytes".encodeToByteArray()
            val expectedSha = MessageDigest.getInstance("SHA-256").digest(payload).toHexString()

            val result =
                ModelAssetInstallPipeline.stageModelFile(
                    open = { ByteArrayInputStream(payload) },
                    displayName = "custom.sygr",
                    directory = storage.grammarModelsDir,
                    store = store,
                    validate = { file -> assertEquals(payload.size.toLong(), file.length()) },
                    buildFileName = { sha, _ -> "songyan-gram-${sha.take(16)}.sygr" },
                )

            assertTrue(result is ModelStageResult.Stored)
            val stored = (result as ModelStageResult.Stored).file
            assertEquals("songyan-gram-${expectedSha.take(16)}.sygr", stored.name)
            assertEquals(payload.size.toLong(), stored.size)
            assertEquals(expectedSha, stored.sha256)
            assertEquals("custom.sygr", stored.displayName)
            val target = File(storage.grammarModelsDir, stored.name)
            assertTrue(target.isFile)
            assertEquals(payload.toList(), target.readBytes().toList())
            assertFalse(hasTempFiles(storage.grammarModelsDir))
        }

    @Test
    fun stageModelFileReturnsTooLargeAndDeletesTempWhenCapped() =
        runTest {
            val (storage, store) = setupStore()
            val payload = ByteArray(32) { it.toByte() }
            var validatorCalled = false

            val result =
                ModelAssetInstallPipeline.stageModelFile(
                    open = { ByteArrayInputStream(payload) },
                    displayName = "oversized.sygr",
                    directory = storage.grammarModelsDir,
                    store = store,
                    validate = { validatorCalled = true },
                    buildFileName = { sha, _ -> "$sha.sygr" },
                    maxBytes = 16L,
                )

            assertTrue(result is ModelStageResult.TooLarge)
            assertEquals(
                DictionaryImportProblemKind.FILE_TOO_LARGE,
                (result as ModelStageResult.TooLarge).cause.kind,
            )
            assertFalse(validatorCalled)
            assertTrue(isEmptyDir(storage.grammarModelsDir))
        }

    @Test
    fun stageModelFileReturnsInvalidAndDeletesTempWhenValidatorThrows() =
        runTest {
            val (storage, store) = setupStore()
            val payload = "corrupt".encodeToByteArray()

            val result =
                ModelAssetInstallPipeline.stageModelFile(
                    open = { ByteArrayInputStream(payload) },
                    displayName = "bad.sygr",
                    directory = storage.grammarModelsDir,
                    store = store,
                    validate = { throw IOException("bad header") },
                    buildFileName = { sha, _ -> "$sha.sygr" },
                )

            assertTrue(result is ModelStageResult.Invalid)
            assertEquals("bad header", (result as ModelStageResult.Invalid).cause.message)
            assertTrue(isEmptyDir(storage.grammarModelsDir))
        }

    @Test
    fun stageModelFileReturnsReadFailedAndDeletesTempWhenStreamFails() =
        runTest {
            val (storage, store) = setupStore()

            val result =
                ModelAssetInstallPipeline.stageModelFile(
                    open = { throw IOException("stream closed") },
                    displayName = "unreadable.sygr",
                    directory = storage.grammarModelsDir,
                    store = store,
                    validate = {},
                    buildFileName = { sha, _ -> "$sha.sygr" },
                )

            assertTrue(result is ModelStageResult.ReadFailed)
            assertEquals("stream closed", (result as ModelStageResult.ReadFailed).cause.message)
            assertTrue(isEmptyDir(storage.grammarModelsDir))
        }

    @Test
    fun stageModelFileRethrowsCancellationAndDeletesTemp() =
        runTest {
            val (storage, store) = setupStore()
            val payload = "bytes".encodeToByteArray()

            try {
                ModelAssetInstallPipeline.stageModelFile(
                    open = { ByteArrayInputStream(payload) },
                    displayName = "cancel.sygr",
                    directory = storage.grammarModelsDir,
                    store = store,
                    validate = { throw CancellationException("cancelled") },
                    buildFileName = { sha, _ -> "$sha.sygr" },
                )
                fail("Expected CancellationException to be rethrown")
            } catch (_: CancellationException) {
                // Expected.
            }
            assertTrue(isEmptyDir(storage.grammarModelsDir))
        }

    @Test
    fun downloadWaitFailureMapsAllOutcomesAndRetryableFlags() {
        val mapProblem: (DictionaryImportProblemKind, List<String>) -> FeatureChangeResult.Failure = { kind, paths ->
            ModelAssetInstallPipeline.downloadFailure(
                problem = kind,
                paths = paths,
                tooLargeMessage = { "MODEL_TOO_LARGE" },
                formatMessage = { k, p -> "${k.name}:${p.joinToString(",")}" },
            )
        }

        assertNull(
            ModelAssetInstallPipeline.downloadWaitFailure(
                DeployWait.Finished(RequestStatus(RequestState.SUCCEEDED)),
                mapProblem,
            ),
        )

        val tooLarge =
            ModelAssetInstallPipeline.downloadWaitFailure(
                DeployWait.Finished(
                    RequestStatus(
                        state = RequestState.FAILED,
                        problem = DictionaryImportProblemKind.FILE_TOO_LARGE.name,
                    ),
                ),
                mapProblem,
            )
        assertEquals(FeatureChangeResult.Failure("MODEL_TOO_LARGE", retryable = false), tooLarge)

        val serverError =
            ModelAssetInstallPipeline.downloadWaitFailure(
                DeployWait.Finished(
                    RequestStatus(
                        state = RequestState.FAILED,
                        problem = DictionaryImportProblemKind.DOWNLOAD_SERVER.name,
                        paths = listOf("503"),
                    ),
                ),
                mapProblem,
            )
        assertEquals(FeatureChangeResult.Failure("DOWNLOAD_SERVER:503", retryable = true), serverError)

        val unknownProblem =
            ModelAssetInstallPipeline.downloadWaitFailure(
                DeployWait.Finished(RequestStatus(state = RequestState.FAILED, problem = "UNKNOWN_KIND")),
                mapProblem,
            )
        assertEquals(FeatureChangeResult.Failure("DOWNLOAD_FAILED:", retryable = true), unknownProblem)

        val timedOut = ModelAssetInstallPipeline.downloadWaitFailure(DeployWait.TimedOut, mapProblem)
        assertEquals(FeatureChangeResult.Failure("DEPLOY_TIMEOUT:", retryable = true), timedOut)

        val unavailable = ModelAssetInstallPipeline.downloadWaitFailure(DeployWait.Unavailable, mapProblem)
        assertEquals(FeatureChangeResult.Failure("DEPLOY_UNAVAILABLE:", retryable = true), unavailable)
    }

    @Test
    fun redeployActiveResultMapsSuccessUnavailableAndOtherFailures() {
        val map: (DeployWait) -> FeatureChangeResult = { outcome ->
            ModelAssetInstallPipeline.redeployActiveResult(
                outcome = outcome,
                unavailableMessage = { "UNAVAILABLE" },
                saveErrorMessage = { "SAVE_ERROR" },
            )
        }

        assertEquals(
            FeatureChangeResult.Success,
            map(DeployWait.Finished(RequestStatus(RequestState.SUCCEEDED))),
        )
        assertEquals(FeatureChangeResult.Failure("UNAVAILABLE"), map(DeployWait.Unavailable))
        assertEquals(FeatureChangeResult.Failure("SAVE_ERROR"), map(DeployWait.TimedOut))
        assertEquals(
            FeatureChangeResult.Failure("SAVE_ERROR"),
            map(DeployWait.Finished(RequestStatus(RequestState.FAILED))),
        )
    }

    @Test
    fun redeployOrRollbackKeepsNextAndDeletesUnnamedOnSuccess() =
        runTest {
            val (storage, store) = setupStore()
            val oldFile = File(storage.grammarModelsDir, "old.sygr").apply { writeBytes(byteArrayOf(1)) }
            val newFile = File(storage.grammarModelsDir, "new.sygr").apply { writeBytes(byteArrayOf(2)) }
            val oldStored = StoredFile(oldFile.name, 1L, "1".repeat(64), "old.sygr")
            val newStored = StoredFile(newFile.name, 1L, "2".repeat(64), "new.sygr")
            val previous =
                EngineFeatureSettings(
                    grammarModels = listOf(oldStored),
                    grammar = mapOf("pinyin" to GrammarChoice(oldStored.name)),
                )
            val next =
                EngineFeatureSettings(
                    grammarModels = listOf(newStored),
                    grammar = mapOf("pinyin" to GrammarChoice(newStored.name)),
                )
            store.lock { store.write(next) }

            val result =
                ModelAssetInstallPipeline.redeployOrRollback(
                    store = store,
                    previous = previous,
                    next = next,
                    awaitDeploy = { DeployWait.Finished(RequestStatus(RequestState.SUCCEEDED)) },
                    mapOutcome = { outcome ->
                        ModelAssetInstallPipeline.redeployActiveResult(outcome, { "UNAVAILABLE" }, { "SAVE_ERROR" })
                    },
                )

            assertEquals(FeatureChangeResult.Success, result)
            assertEquals(next, store.read())
            assertFalse(oldFile.exists())
            assertTrue(newFile.isFile)
        }

    @Test
    fun redeployOrRollbackRestoresPreviousWhenStoreStillMatchesNext() =
        runTest {
            val (storage, store) = setupStore()
            val oldFile = File(storage.grammarModelsDir, "old.sygr").apply { writeBytes(byteArrayOf(1)) }
            val newFile = File(storage.grammarModelsDir, "new.sygr").apply { writeBytes(byteArrayOf(2)) }
            val oldStored = StoredFile(oldFile.name, 1L, "1".repeat(64), "old.sygr")
            val newStored = StoredFile(newFile.name, 1L, "2".repeat(64), "new.sygr")
            val previous =
                EngineFeatureSettings(
                    grammarModels = listOf(oldStored),
                    grammar = mapOf("pinyin" to GrammarChoice(oldStored.name)),
                )
            val next =
                EngineFeatureSettings(
                    grammarModels = listOf(newStored),
                    grammar = mapOf("pinyin" to GrammarChoice(newStored.name)),
                )
            store.lock { store.write(next) }

            val result =
                ModelAssetInstallPipeline.redeployOrRollback(
                    store = store,
                    previous = previous,
                    next = next,
                    awaitDeploy = { DeployWait.Unavailable },
                    mapOutcome = { outcome ->
                        ModelAssetInstallPipeline.redeployActiveResult(outcome, { "UNAVAILABLE" }, { "SAVE_ERROR" })
                    },
                )

            assertEquals(FeatureChangeResult.Failure("UNAVAILABLE"), result)
            assertEquals(previous, store.read())
            assertTrue(oldFile.isFile)
            assertFalse(newFile.exists())
        }

    @Test
    fun redeployOrRollbackSkipsRollbackWhenLaterWriteMovedOnFromNext() =
        runTest {
            val (storage, store) = setupStore()
            val oldFile = File(storage.grammarModelsDir, "old.sygr").apply { writeBytes(byteArrayOf(1)) }
            val nextFile = File(storage.grammarModelsDir, "next.sygr").apply { writeBytes(byteArrayOf(2)) }
            val newerFile = File(storage.grammarModelsDir, "newer.sygr").apply { writeBytes(byteArrayOf(3)) }
            val oldStored = StoredFile(oldFile.name, 1L, "1".repeat(64), "old.sygr")
            val nextStored = StoredFile(nextFile.name, 1L, "2".repeat(64), "next.sygr")
            val newerStored = StoredFile(newerFile.name, 1L, "3".repeat(64), "newer.sygr")
            val previous =
                EngineFeatureSettings(
                    grammarModels = listOf(oldStored),
                    grammar = mapOf("pinyin" to GrammarChoice(oldStored.name)),
                )
            val next =
                EngineFeatureSettings(
                    grammarModels = listOf(nextStored),
                    grammar = mapOf("pinyin" to GrammarChoice(nextStored.name)),
                )
            val newer =
                EngineFeatureSettings(
                    grammarModels = listOf(newerStored),
                    grammar = mapOf("pinyin" to GrammarChoice(newerStored.name)),
                )
            store.lock { store.write(next) }

            val result =
                ModelAssetInstallPipeline.redeployOrRollback(
                    store = store,
                    previous = previous,
                    next = next,
                    awaitDeploy = {
                        // Simulate a concurrent/later write that superseded [next] before deploy finished.
                        store.lock { store.write(newer) }
                        DeployWait.Finished(RequestStatus(RequestState.FAILED))
                    },
                    mapOutcome = { outcome ->
                        ModelAssetInstallPipeline.redeployActiveResult(outcome, { "UNAVAILABLE" }, { "SAVE_ERROR" })
                    },
                )

            assertEquals(FeatureChangeResult.Failure("SAVE_ERROR"), result)
            assertEquals(newer, store.read())
            assertFalse(oldFile.exists())
            assertFalse(nextFile.exists())
            assertTrue(newerFile.isFile)
        }
}
