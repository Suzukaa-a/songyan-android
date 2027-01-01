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
import kotlinx.coroutines.flow.filterNotNull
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
    private val progress = MutableStateFlow<TransferProgress?>(null)
    private var task: Deferred<VoiceModel>? = null
    private var lastError: VoiceDownloadException? = null

    override val running: Boolean get() = synchronized(this) { task?.isActive == true }

    override fun takeLastError(): VoiceDownloadException? = synchronized(this) { lastError.also { lastError = null } }

    override suspend fun download(
        onInstalled: suspend (VoiceModel) -> Unit,
        onProgress: (TransferProgress) -> Unit,
    ): VoiceModel =
        coroutineScope {
            val download =
                synchronized(this@VoiceModelDownloadGatewayImpl) {
                    task?.takeIf { it.isActive } ?: run {
                        progress.value = null
                        lastError = null
                        scope
                            .async {
                                try {
                                    client.detached { fetchAndInstall().also { onInstalled(it) } }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (error: Exception) {
                                    val failure =
                                        error as? VoiceDownloadException ?: VoiceDownloadException(null, error)
                                    synchronized(this@VoiceModelDownloadGatewayImpl) { lastError = failure }
                                    throw failure
                                }
                            }.also { task = it }
                    }
                }
            val listener = launch { progress.filterNotNull().collect { onProgress(it) } }
            try {
                download.await()
            } catch (error: Exception) {
                if (error !is CancellationException) {
                    synchronized(this@VoiceModelDownloadGatewayImpl) {
                        if (task === download) lastError = null
                    }
                }
                throw error
            } finally {
                listener.cancel()
            }
        }

    override fun cancel() = client.cancelCurrent()

    private suspend fun fetchAndInstall(): VoiceModel {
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
        progress.value = TransferProgress(0L, batchTotal)
        val batchDir = fetchFiles(batch) { progress.value = it }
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
            progress.value = TransferProgress(total, total)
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
