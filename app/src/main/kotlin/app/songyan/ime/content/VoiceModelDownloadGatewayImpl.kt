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
internal class VoiceModelDownloadGatewayImpl internal constructor(
    private val storage: AppStorage,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val awaitDeploy: suspend (DeployRequest, (TransferProgress) -> Unit) -> DeployWait,
    private val detached: suspend (suspend () -> VoiceModel) -> VoiceModel,
    private val cancelDeploy: () -> Unit,
    private val installDirectory: suspend ((File) -> Unit) -> VoiceModel,
    private val storageErrorMessage: (Long) -> String?,
    private val problemMessage: (DictionaryImportProblemKind, List<String>) -> String?,
) : VoiceModelDownloadGateway {
    constructor(
        context: Context,
        storage: AppStorage,
        baseUrl: String = DEFAULT_BASE_URL,
    ) : this(
        appContext = context.applicationContext,
        storage = storage,
        baseUrl = baseUrl,
        client = ImportDeployClient(context.applicationContext, storage),
    )

    private constructor(
        appContext: Context,
        storage: AppStorage,
        baseUrl: String,
        client: ImportDeployClient,
    ) : this(
        storage = storage,
        baseUrl = baseUrl,
        awaitDeploy = client::await,
        detached = { block -> client.detached(block) },
        cancelDeploy = client::cancelCurrent,
        installDirectory = { populate -> DeviceSpeech.installDirectory(appContext, populate) },
        storageErrorMessage = { neededBytes ->
            val needed = Formatter.formatShortFileSize(appContext, neededBytes)
            appContext.getString(R.string.voice_download_error_storage, needed)
        },
        problemMessage = { problem, details -> DictionaryImportMessages.format(appContext, problem, details) },
    )

    /** Outlives the settings screen, which may close long before a large model has arrived. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val progress = MutableStateFlow<TransferProgress?>(null)
    private var task: Deferred<VoiceModel>? = null

    override val running: Boolean get() = synchronized(this) { task?.isActive == true }

    override suspend fun download(
        onInstalled: suspend (VoiceModel) -> Unit,
        onProgress: (TransferProgress) -> Unit,
    ): VoiceModel =
        coroutineScope {
            val download =
                synchronized(this@VoiceModelDownloadGatewayImpl) {
                    task?.takeIf { it.isActive } ?: run {
                        progress.value = null
                        scope
                            .async { detached { fetchAndInstall().also { onInstalled(it) } } }
                            .also { task = it }
                    }
                }
            val listener = launch { progress.filterNotNull().collect { onProgress(it) } }
            try {
                download.await()
            } finally {
                listener.cancel()
            }
        }

    override fun cancel() = cancelDeploy()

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
            throw VoiceDownloadException(storageErrorMessage(total + SPARE_BYTES))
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
            return installDirectory { dir ->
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
        onBytes: (Long) -> Unit = {},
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
            when (val outcome = awaitDeploy(request) { onBytes(it.bytes) }) {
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
            when (val outcome = awaitDeploy(request, onProgress)) {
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
                -> problemMessage(problem, details)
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
