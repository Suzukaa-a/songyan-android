package app.songyan.ime.content

import android.content.Context
import android.text.format.Formatter
import app.songyan.ime.R
import app.songyan.ime.deploy.DeployContract
import app.songyan.ime.deploy.DeployMode
import app.songyan.ime.deploy.DeployRequest
import app.songyan.ime.deploy.DownloadFileSpec
import app.songyan.ime.deploy.RequestState
import app.songyan.ime.settings.state.TransferProgress
import app.songyan.ime.settings.state.VoiceDownloadException
import app.songyan.ime.settings.state.VoiceModelDownloadGateway
import app.songyan.ime.settings.state.VoiceModelDownloadState
import app.songyan.ime.storage.AppStorage
import app.songyan.ime.voice.DeviceSpeech
import app.songyan.ime.voice.VoiceModel
import app.songyan.ime.voice.VoicePackage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.io.IOException
import java.nio.file.Files

internal data class VoiceManifestFile(
    val name: String,
    val bytes: Long,
    val sha256: String,
)

/**
 * Process-scoped state machine for a single voice model download. Retains terminal failures across
 * screen lifecycles until the user retries, starts a fresh download, or dismisses, while keeping
 * manual cancellation as a clean transition back to [VoiceModelDownloadState.Idle].
 */
internal class VoiceModelDownloadCoordinator(
    private val scope: CoroutineScope,
    private val execute: suspend (onProgress: (TransferProgress) -> Unit) -> VoiceModel,
    private val onCancel: () -> Unit,
) {
    private val lock = Any()
    private val mutableState = MutableStateFlow<VoiceModelDownloadState>(VoiceModelDownloadState.Idle)
    val state: StateFlow<VoiceModelDownloadState> = mutableState.asStateFlow()

    private var task: Deferred<VoiceModel>? = null
    private var lastOnInstalled: suspend (VoiceModel) -> Unit = {}
    private var cancelRequested = false

    val running: Boolean get() = synchronized(lock) { task?.isActive == true }

    suspend fun download(
        onInstalled: suspend (VoiceModel) -> Unit,
        onProgress: (TransferProgress) -> Unit = {},
    ): VoiceModel =
        coroutineScope {
            val active = startOrJoin(onInstalled)
            val listener =
                launch {
                    state
                        .mapNotNull { (it as? VoiceModelDownloadState.Running)?.transfer }
                        .collect { onProgress(it) }
                }
            try {
                active.await()
            } finally {
                listener.cancel()
            }
        }

    fun retry() {
        val callback = synchronized(lock) { lastOnInstalled }
        startOrJoin(callback)
    }

    fun dismiss() {
        synchronized(lock) {
            if (task?.isActive == true) return
            mutableState.value = VoiceModelDownloadState.Idle
        }
    }

    fun cancel() {
        synchronized(lock) {
            if (task?.isActive != true) return
            cancelRequested = true
        }
        onCancel()
    }

    private fun startOrJoin(onInstalled: suspend (VoiceModel) -> Unit): Deferred<VoiceModel> =
        synchronized(lock) {
            task?.takeIf { it.isActive } ?: run {
                cancelRequested = false
                lastOnInstalled = onInstalled
                mutableState.value = VoiceModelDownloadState.Running(transfer = null)
                scope
                    .async {
                        try {
                            val model =
                                execute { transfer ->
                                    synchronized(lock) {
                                        if (!cancelRequested && mutableState.value is VoiceModelDownloadState.Running) {
                                            mutableState.value = VoiceModelDownloadState.Running(transfer)
                                        }
                                    }
                                }
                            onInstalled(model)
                            synchronized(lock) {
                                mutableState.value = VoiceModelDownloadState.Succeeded(model)
                            }
                            model
                        } catch (cancelled: CancellationException) {
                            synchronized(lock) {
                                mutableState.value = VoiceModelDownloadState.Idle
                            }
                            throw cancelled
                        } catch (error: Exception) {
                            val wasCancelled =
                                synchronized(lock) {
                                    if (cancelRequested) {
                                        mutableState.value = VoiceModelDownloadState.Idle
                                        true
                                    } else {
                                        val reason = (error as? VoiceDownloadException)?.reason
                                        mutableState.value =
                                            VoiceModelDownloadState.Failed(reason = reason, retryable = true)
                                        false
                                    }
                                }
                            if (wasCancelled) throw CancellationException("download cancelled", error)
                            throw error
                        }
                    }.also { task = it }
            }
        }
}

/**
 * Fetches the voice model manifest and downloads the license and all model files in one verified
 * batch through the :deploy process, then hands them to [DeviceSpeech.installDirectory].
 */
internal class VoiceModelDownloadGatewayImpl(
    context: Context,
    private val storage: AppStorage,
    private val baseUrl: String = DEFAULT_BASE_URL,
) : VoiceModelDownloadGateway {
    private val appContext = context.applicationContext
    private val client = ImportDeployClient(appContext, storage)

    /** Outlives the settings screen, which may close long before a large model has arrived. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val coordinator =
        VoiceModelDownloadCoordinator(
            scope = scope,
            execute = { onProgress -> client.detached { fetchAndInstall(onProgress) } },
            onCancel = { client.cancelCurrent() },
        )

    override val state: StateFlow<VoiceModelDownloadState> get() = coordinator.state

    override val running: Boolean get() = coordinator.running

    override suspend fun download(
        onInstalled: suspend (VoiceModel) -> Unit,
        onProgress: (TransferProgress) -> Unit,
    ): VoiceModel = coordinator.download(onInstalled, onProgress)

    override fun retry() = coordinator.retry()

    override fun dismiss() = coordinator.dismiss()

    override fun cancel() = coordinator.cancel()

    private suspend fun fetchAndInstall(onProgress: (TransferProgress) -> Unit): VoiceModel {
        val manifest = fetch("manifest.json", MAX_METADATA_BYTES)
        val files =
            try {
                parseManifest(manifest.readText())
            } catch (error: IOException) {
                throw VoiceDownloadException(null, error)
            } finally {
                manifest.delete()
            }
        val total = files.sumOf { it.bytes }
        if (storage.importStagingDir.usableSpace < total + SPARE_BYTES) {
            val needed = Formatter.formatShortFileSize(appContext, total + SPARE_BYTES)
            throw VoiceDownloadException(appContext.getString(R.string.voice_download_error_storage, needed))
        }
        val batch =
            buildList {
                add(
                    DownloadFileSpec(
                        name = MODEL_LICENSE_FILE,
                        url = baseUrl + "LICENSE",
                        sha256 = "",
                        bytes = MAX_METADATA_BYTES,
                    ),
                )
                for (spec in files) {
                    add(
                        DownloadFileSpec(
                            name = spec.name,
                            url = baseUrl + spec.name,
                            sha256 = spec.sha256,
                            bytes = spec.bytes,
                        ),
                    )
                }
            }
        val batchTotal = batch.sumOf { it.bytes }
        onProgress(TransferProgress(0L, batchTotal))
        val batchDir = fetchFiles(batch, onProgress)
        try {
            val staged = LinkedHashMap<String, File>()
            val license = File(batchDir, MODEL_LICENSE_FILE)
            if (!license.isFile) throw failure(DictionaryImportProblemKind.DOWNLOAD_FAILED)
            staged[MODEL_LICENSE_FILE] = license
            for (spec in files) {
                val file = File(batchDir, spec.name)
                if (!file.isFile || file.length() != spec.bytes) {
                    throw failure(DictionaryImportProblemKind.CHECKSUM_MISMATCH)
                }
                staged[spec.name] = file
            }
            onProgress(TransferProgress(total, total))
            return DeviceSpeech.installDirectory(appContext) { dir ->
                for ((name, file) in staged) Files.move(file.toPath(), dir.resolve(name).toPath())
                dir.resolve("NOTICE").writeText(ATTRIBUTION_NOTICE)
            }
        } finally {
            batchDir.deleteRecursively()
        }
    }

    private suspend fun fetch(
        name: String,
        maxBytes: Long,
    ): File {
        val request =
            DeployRequest(
                requestId = DeployContract.newRequestId(),
                mode = DeployMode.DOWNLOAD_FILE,
                url = baseUrl + name,
                maxBytes = maxBytes,
            )
        val file = storage.downloadFile(request.requestId)
        var complete = false
        try {
            when (val outcome = client.await(request) {}) {
                is DeployWait.Finished -> {
                    if (outcome.status.state == RequestState.SUCCEEDED) {
                        complete = true
                        return file
                    }
                    val problem = DictionaryImportProblems.kindNamed(outcome.status.problem)
                    if (problem == DictionaryImportProblemKind.CANCELLED) {
                        throw CancellationException("download cancelled")
                    }
                    throw failure(problem, outcome.status.paths)
                }
                DeployWait.Unavailable -> throw failure(DictionaryImportProblemKind.DEPLOY_UNAVAILABLE)
                DeployWait.TimedOut -> throw failure(DictionaryImportProblemKind.DOWNLOAD_TIMEOUT)
            }
        } finally {
            if (!complete) file.delete()
        }
    }

    private suspend fun fetchFiles(
        files: List<DownloadFileSpec>,
        onProgress: (TransferProgress) -> Unit,
    ): File {
        val request =
            DeployRequest(
                requestId = DeployContract.newRequestId(),
                mode = DeployMode.DOWNLOAD_FILES,
                downloadFiles = files,
            )
        val dir = storage.downloadDir(request.requestId)
        var complete = false
        try {
            when (val outcome = client.await(request, onProgress)) {
                is DeployWait.Finished -> {
                    if (outcome.status.state == RequestState.SUCCEEDED) {
                        complete = true
                        return dir
                    }
                    val problem = DictionaryImportProblems.kindNamed(outcome.status.problem)
                    if (problem == DictionaryImportProblemKind.CANCELLED) {
                        throw CancellationException("download cancelled")
                    }
                    throw failure(problem, outcome.status.paths)
                }
                DeployWait.Unavailable -> throw failure(DictionaryImportProblemKind.DEPLOY_UNAVAILABLE)
                DeployWait.TimedOut -> throw failure(DictionaryImportProblemKind.DOWNLOAD_TIMEOUT)
            }
        } finally {
            if (!complete) dir.deleteRecursively()
        }
    }

    /** Problems whose wording names a dictionary keep the page's own general advice. */
    private fun failure(
        problem: DictionaryImportProblemKind?,
        details: List<String> = emptyList(),
    ): VoiceDownloadException =
        VoiceDownloadException(
            when (problem) {
                DictionaryImportProblemKind.DOWNLOAD_FAILED,
                DictionaryImportProblemKind.DOWNLOAD_HOST,
                DictionaryImportProblemKind.DOWNLOAD_OFFLINE,
                DictionaryImportProblemKind.DOWNLOAD_SERVER,
                DictionaryImportProblemKind.DOWNLOAD_NOT_FOUND,
                DictionaryImportProblemKind.DOWNLOAD_TIMEOUT,
                -> DictionaryImportMessages.format(appContext, problem, details)
                else -> null
            },
        )

    internal companion object {
        const val DEFAULT_BASE_URL = "https://huggingface.co/Suzukaa-a/songyan-asr/resolve/main/"
        private const val MODEL_LICENSE_FILE = "MODEL_LICENSE"
        private const val MAX_METADATA_BYTES = 65_536L
        private const val SPARE_BYTES = 64L * 1024 * 1024
        private val SHA256 = Regex("[0-9a-f]{64}")
        private const val ATTRIBUTION_NOTICE =
            "Songyan Offline Voice Model Pack (Suzukaa-a/songyan-asr)\n" +
                "Acoustic model fine-tuned and quantized from FireRedTeam/FireRedASR2-AED.\n" +
                "Licensed under GNU Affero General Public License v3.0 only (AGPL-3.0-only)."

        /** The files to download, smallest first. */
        internal fun parseManifest(json: String): List<VoiceManifestFile> {
            val files =
                try {
                    val entries = Json.parseToJsonElement(json).jsonObject.getValue("files")
                    entries.jsonObject.map { (name, value) ->
                        val entry = value.jsonObject
                        VoiceManifestFile(
                            name,
                            entry.getValue("bytes").jsonPrimitive.long,
                            entry
                                .getValue("sha256")
                                .jsonPrimitive.content
                                .lowercase(),
                        )
                    }
                } catch (error: RuntimeException) {
                    throw IOException("Unreadable voice manifest", error)
                }
            for (file in files) {
                val limit =
                    VoicePackage.modelLimits[file.name] ?: throw IOException("Unexpected file in voice manifest")
                if (file.bytes !in 1..limit || !SHA256.matches(file.sha256)) {
                    throw IOException("Invalid entry in voice manifest")
                }
            }
            if (!files.map { it.name }.containsAll(
                    VoicePackage.requiredModelFiles,
                )
            ) {
                throw IOException("Incomplete voice manifest")
            }
            return files.sortedBy { it.bytes }
        }
    }
}
