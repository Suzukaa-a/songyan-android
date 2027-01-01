package app.songyan.ime.deploy

import android.os.SystemClock
import android.util.Log
import app.songyan.ime.content.DictionaryImportProblemException
import app.songyan.ime.content.DictionaryImportProblemKind
import app.songyan.ime.content.DictionaryImportProblems
import app.songyan.ime.content.SchemeImportProblemKind
import app.songyan.ime.content.SchemeImportProblems
import app.songyan.ime.deploy.net.DictionaryLinkFetcher
import app.songyan.ime.deploy.net.HotwordsFetchOutcome
import app.songyan.ime.deploy.net.HotwordsFetcher
import app.songyan.ime.deploy.net.LocalHotwords
import app.songyan.ime.learning.PackageLearning
import app.songyan.ime.packages.DictionaryImportError
import app.songyan.ime.packages.DictionarySourceFile
import app.songyan.ime.packages.DictionaryStacking
import app.songyan.ime.packages.HotwordsContract
import app.songyan.ime.packages.RecipeResourceBudget
import app.songyan.ime.packages.SchemePackageImportBuilder
import app.songyan.ime.packages.SchemePackageImportError
import app.songyan.ime.packages.SchemePackageLimits
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.storage.AppStorage
import app.songyan.ime.storage.GenerationPublisher
import app.songyan.ime.storage.HotwordsBackup
import app.songyan.ime.storage.HotwordsStore
import app.songyan.ime.storage.PublicationRecord
import app.songyan.ime.storage.SourceCatalog
import app.songyan.ime.storage.SourceIds
import app.songyan.ime.storage.SourceKind
import app.songyan.ime.storage.SourceManifest
import app.songyan.ime.userconfig.UserConfigStatus
import app.songyan.ime.voice.VoicePackage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Runs one deploy request to its terminal status in the :deploy process: the import steps
 * (download, check, build the source tree) and the coordinator operation behind them.
 *
 * The incoming directory of a request belongs to this process from the moment the request is
 * queued: whatever happens, it is deleted when the request ends.
 */
class DeployPipeline(
    private val storage: AppStorage,
    private val coordinator: DeploymentCoordinator,
    private val builder: SourceBuilder,
    /** Whether the device has a network; lets the downloader explain a failed lookup. */
    online: () -> Boolean = { true },
    private val fetcher: DictionaryLinkFetcher = DictionaryLinkFetcher(online = online),
    private val hotwordsFetcher: HotwordsFetcher = HotwordsFetcher(online = online),
    private val schemeArchiveBytes: Long = SchemePackageLimits().archiveBytes,
) {
    private val catalog = SourceCatalog(storage)
    private val packageLearning = PackageLearning(storage)
    private val hotwordsStore = HotwordsStore(storage)
    private val publisher = GenerationPublisher(storage)

    /** [progress] hears how much of a scheme package or model file has arrived while it downloads. */
    suspend fun run(
        request: DeployRequest,
        progress: DownloadProgress = DownloadProgress.NONE,
        cancelled: () -> Boolean = { false },
    ): RequestStatus = withContext(DeployCancellation(cancelled)) { runRequest(request, progress, cancelled) }

    private suspend fun runRequest(
        request: DeployRequest,
        progress: DownloadProgress,
        cancelled: () -> Boolean,
    ): RequestStatus {
        val incoming = storage.incomingDir(request.requestId)
        val staged = File(storage.importStagingDir, STAGED_PREFIX + request.requestId)
        return try {
            if (cancelled()) return failed(CANCELLED)
            when (request.mode) {
                DeployMode.BUILTIN ->
                    published(
                        if (request.force) coordinator.deployBuiltin(force = true) else coordinator.ensureDeployed(),
                    )

                DeployMode.REDEPLOY_ACTIVE -> published(coordinator.redeployActive())
                DeployMode.APPLY_USER_CONFIG ->
                    coordinator.applyUserConfig().fold(
                        onSuccess = { RequestStatus(RequestState.SUCCEEDED, sourceId = it.sourceId) },
                        onFailure = { error ->
                            if (error is DeployCancelledException) return@fold failed(CANCELLED)
                            if (error is CancellationException) throw error
                            Log.i(TAG, "user configuration not applied: " + error.message)
                            val failure = UserConfigStatus.failed(error)
                            failed(CONFIG_PREFIX + failure.problem, listOfNotNull(failure.file), failure.detail)
                        },
                    )
                DeployMode.COMPLETE_COMPANIONS ->
                    coordinator.completeCompanions().fold(
                        onSuccess = { RequestStatus(RequestState.SUCCEEDED, sourceId = it?.sourceId) },
                        onFailure = { failure(it) },
                    )
                DeployMode.IMPORT_DICTIONARY ->
                    importDictionary(dictionaryFiles(incoming), staged, request.sourceId, cancelled)
                DeployMode.IMPORT_DICTIONARY_URL -> {
                    val url = request.url ?: return failed(DictionaryImportProblemKind.UNSUPPORTED_URL.name)
                    val files = fetcher.fetch(url, File(incoming, DOWNLOADS), cancelled)
                    importDictionary(files, staged, request.sourceId, cancelled)
                }

                DeployMode.DOWNLOAD_FILE -> {
                    val url = request.url ?: return failed(DictionaryImportProblemKind.UNSUPPORTED_URL.name)
                    val target = storage.downloadFile(request.requestId)
                    try {
                        fetcher.fetchFile(
                            url,
                            target,
                            request.maxBytes?.coerceAtMost(VoicePackage.MAX_FILE_BYTES)
                                ?: RecipeResourceBudget.MODEL_FILE.toLong(),
                            cancelled,
                            progress = progress,
                        )
                        RequestStatus(RequestState.SUCCEEDED)
                    } catch (e: Throwable) {
                        target.delete()
                        throw e
                    }
                }

                DeployMode.DOWNLOAD_FILES -> {
                    val files = request.downloadFiles
                    if (files.isEmpty()) return failed(DictionaryImportProblemKind.UNSUPPORTED_URL.name)
                    val dir = storage.downloadDir(request.requestId)
                    try {
                        downloadBatch(files, dir, cancelled, progress)
                        RequestStatus(RequestState.SUCCEEDED)
                    } catch (e: Throwable) {
                        dir.deleteRecursively()
                        throw e
                    }
                }

                DeployMode.IMPORT_SCHEME ->
                    importScheme(
                        stagedArchives(request, incoming),
                        staged,
                        cancelled,
                        request.requestId,
                        advertisedSchemas = request.advertisedSchemas,
                        packageName = request.packageName,
                    )
                DeployMode.IMPORT_SCHEME_URL -> {
                    val update = request.sourceId
                    if (update != null && !(SourceIds.isScheme(update) && catalog.read(update) != null)) {
                        return failed(SchemeImportProblemKind.UPDATE_TARGET_MISSING.name)
                    }
                    if (request.archives.isEmpty()) {
                        val url = request.url ?: return failed(DictionaryImportProblemKind.UNSUPPORTED_URL.name)
                        val archive = File(incoming, PACKAGE_FILE)
                        val size =
                            fetcher.fetchArchive(
                                url,
                                archive,
                                SchemePackageLimits().archiveBytes,
                                cancelled,
                                progress,
                            )
                        // A finished download reports a full total even when the server announced none.
                        progress.update(size, size)
                        val origin = DictionaryLinkFetcher.normalizeArchive(url)?.toString()
                        importScheme(
                            listOf(archive),
                            staged,
                            cancelled,
                            request.requestId,
                            update,
                            origin,
                            request.advertisedSchemas,
                            repositoryName(url),
                        )
                    } else {
                        val archives = downloadPinnedArchives(request.archives, incoming, cancelled, progress)
                        val origin = DictionaryLinkFetcher.normalizeArchive(request.archives.first().url)?.toString()
                        importScheme(
                            archives,
                            staged,
                            cancelled,
                            request.requestId,
                            update,
                            origin,
                            request.advertisedSchemas,
                        )
                    }
                }
                DeployMode.ACTIVATE_SOURCE -> published(coordinator.activateSource(request.sourceId.orEmpty()))
                DeployMode.DELETE_SOURCE ->
                    coordinator.deleteSource(request.sourceId.orEmpty()).fold(
                        onSuccess = { RequestStatus(RequestState.SUCCEEDED, sourceId = it?.sourceId) },
                        onFailure = { failure(it) },
                    )

                DeployMode.RESTORE_SOURCE ->
                    coordinator.restoreSource(request.sourceId.orEmpty()).fold(
                        onSuccess = { RequestStatus(RequestState.SUCCEEDED, sourceId = request.sourceId) },
                        onFailure = { failure(it) },
                    )

                DeployMode.REMOVE_DICTIONARY ->
                    coordinator.removeStackedDictionary(request.sourceId.orEmpty()).fold(
                        onSuccess = { RequestStatus(RequestState.SUCCEEDED, sourceId = it?.sourceId) },
                        onFailure = { failure(it, DictionaryImportProblemKind.REMOVE_FAILED.name) },
                    )

                DeployMode.SYNC_HOTWORDS -> syncHotwords(cancelled)
            }
        } catch (e: DeployCancelledException) {
            failed(CANCELLED)
        } catch (e: CancellationException) {
            throw e
        } catch (e: DictionaryImportProblemException) {
            failed(e.kind.name, listOfNotNull(e.detail))
        } catch (e: DictionaryImportError) {
            Log.i(TAG, "dictionary rejected: " + e.message)
            failed(DictionaryImportProblems.kindOf(e.reason).name, e.statusPaths())
        } catch (e: DictionaryStacking.StackingError) {
            Log.i(TAG, "dictionary cannot be stacked: " + e.message)
            failed(stackingProblem(request.mode))
        } catch (e: SchemePackageImportError) {
            Log.i(TAG, "scheme package rejected: " + e.message)
            failed(SchemeImportProblems.kindOf(e.reason).name, e.paths)
        } catch (e: InterruptedException) {
            failed(CANCELLED)
        } catch (e: Exception) {
            Log.e(TAG, "request " + request.mode.wireName + " failed", e)
            failed(stagingProblem(request.mode))
        } finally {
            incoming.deleteRecursively()
            staged.deleteRecursively()
            packageLearning.stagingDir(request.requestId).deleteRecursively()
        }
    }

    /**
     * [target] null (or the built-in sources) layers the dictionary over the built-in input
     * methods as the dictionary source; a scheme package id stacks it onto that package.
     */
    private suspend fun importDictionary(
        files: List<DictionarySourceFile>,
        staged: File,
        target: String?,
        cancelled: () -> Boolean,
    ): RequestStatus {
        if (files.isEmpty()) return failed(DictionaryImportProblemKind.READ_FAILED.name)
        if (target != null && SourceIds.isScheme(target)) {
            val stack = builder.buildStack(files, staged, cancelled)
            if (cancelled()) return failed(CANCELLED)
            return published(
                coordinator.stackDictionary(target, stack),
                DictionaryImportProblemKind.DEPLOY_FAILED.name,
                DeployMode.IMPORT_DICTIONARY,
            )
        }
        val built = builder.buildDictionary(files, staged, cancelled)
        if (cancelled()) return failed(CANCELLED)
        return published(coordinator.installSource(built), DictionaryImportProblemKind.DEPLOY_FAILED.name)
    }

    /**
     * [archives] are the ZIPs of one package, the entry first: a picked file, or the pinned archives
     * of a recommended entry (already downloaded and checked by the caller). [update] names the
     * stored package this is a new version of; [origin] is the link it was downloaded from. A file
     * import of a package that is already stored keeps its link.
     */
    private suspend fun importScheme(
        archives: List<File>,
        staged: File,
        cancelled: () -> Boolean,
        requestId: String,
        update: String? = null,
        origin: String? = null,
        advertisedSchemas: List<String> = emptyList(),
        packageName: String? = null,
    ): RequestStatus {
        if (archives.isEmpty() || archives.any { !it.isFile }) return failed(SchemeImportProblemKind.READ_FAILED.name)
        val checkStart = SystemClock.elapsedRealtime()
        // Read once the package is extracted: a stored package with the same main input method is
        // the one this import replaces, whose files must not paper over what the new version lacks.
        val others by lazy {
            catalog.listData() +
                catalog.list().filter {
                    it.kind == SourceKind.SCHEME &&
                        it.sourceId != update &&
                        !File(staged, it.primarySchemaId + ".schema.yaml").isFile
                }
        }
        val prepared =
            builder.buildScheme(
                archives,
                staged,
                cancelled,
                sourceId = update,
                origin = origin,
                advertisedSchemas = advertisedSchemas,
                packageName = packageName,
                provide = { path -> others.firstNotNullOfOrNull { catalog.storedFile(it.sourceId, path) } },
            )
        Log.i(DeployTimer.TAG, "scheme package checked in " + (SystemClock.elapsedRealtime() - checkStart) + " ms")
        // Learned-word snapshots only wait for the user's answer; the import never depends on them.
        val snapshots = packageLearning.stage(archives.first(), requestId)
        // The archives are no longer needed; free the space before the deploy copies the tree.
        archives.forEach { it.delete() }
        val status =
            try {
                if (cancelled()) {
                    failed(CANCELLED)
                } else {
                    installScheme(prepared, cancelled, update).let {
                        if (it.state ==
                            RequestState.SUCCEEDED
                        ) {
                            it.copy(missingFeatures = prepared.missingFeatures)
                        } else {
                            it
                        }
                    }
                }
            } catch (e: Throwable) {
                snapshots?.deleteRecursively()
                throw e
            }
        if (snapshots != null) {
            val sourceId = status.sourceId
            if (status.state == RequestState.SUCCEEDED && status.problem != UP_TO_DATE && sourceId != null) {
                packageLearning.keep(snapshots, sourceId)
            } else {
                snapshots.deleteRecursively()
            }
        }
        packageLearning.sweep((storedPackages().map { it.sourceId } + SourceIds.BUILTIN).toSet())
        return status
    }

    private suspend fun installScheme(
        prepared: BuiltSource,
        cancelled: () -> Boolean,
        update: String?,
    ): RequestStatus {
        if (prepared.manifest.kind == SourceKind.DATA) return installData(prepared)
        // A new version of a stored package, picked as a file or a new link: it takes the stored
        // package's place instead of being stored beside it.
        val replaced =
            if (update == null && catalog.read(prepared.manifest.sourceId) == null) {
                PackageUpdate.replaced(prepared.manifest, storedPackages(), coordinator.activeGeneration()?.sourceId)
            } else {
                null
            }
        // A package deleted moments ago comes back first, so its stacked dictionary stays with it.
        if (replaced != null && catalog.read(replaced.sourceId) == null) {
            coordinator.restoreSource(replaced.sourceId).getOrThrow()
        }
        val targetId = update ?: replaced?.sourceId ?: prepared.manifest.sourceId
        val stored = catalog.read(targetId)
        val carried =
            if (stored != null) {
                PackageUpdate.carryGrammarModels(storage.sourceDir(targetId), prepared.directory)
            } else {
                emptyList()
            }
        val built =
            BuiltSource(
                prepared.directory,
                prepared.manifest.copy(
                    sourceId = targetId,
                    origin = prepared.manifest.origin ?: stored?.origin,
                    revision =
                        PackageUpdate.revisionWithCarried(
                            prepared.manifest.revision,
                            prepared.directory,
                            carried,
                        ),
                ),
            )
        if (carried.isNotEmpty()) Log.i(TAG, "kept the grammar models " + carried + " of " + targetId)
        if (replaced == null && update == null && providesForActive(built)) {
            // A package the one in use refers to (its reverse-lookup scheme, its word list) is stored
            // beside it: switching to it would take the user's input methods away.
            return published(
                coordinator.installBesideActive(built),
                SchemeImportProblemKind.DEPLOY_FAILED.name,
                DeployMode.IMPORT_SCHEME,
            )
        }
        if (replaced != null) {
            return published(
                coordinator.installSource(built),
                SchemeImportProblemKind.DEPLOY_FAILED.name,
                DeployMode.IMPORT_SCHEME,
            ).let { if (it.state == RequestState.SUCCEEDED) it.copy(problem = REPLACED) else it }
        }
        if (update != null) {
            if (stored?.revision == built.manifest.revision && stored.origin == built.manifest.origin) {
                return RequestStatus(RequestState.SUCCEEDED, problem = UP_TO_DATE, sourceId = update)
            }
            return published(
                coordinator.updateSource(built),
                SchemeImportProblemKind.DEPLOY_FAILED.name,
                DeployMode.IMPORT_SCHEME,
            ).let { it.copy(sourceId = update) }
        }
        return published(
            coordinator.installSource(built),
            SchemeImportProblemKind.DEPLOY_FAILED.name,
            DeployMode.IMPORT_SCHEME,
        )
    }

    /** Whether the package in use lacks files that [built] ships and its schemes refer to. */
    private fun providesForActive(built: BuiltSource): Boolean {
        val activeId = coordinator.activeGeneration()?.sourceId ?: return false
        val active = catalog.read(activeId)?.takeIf { it.kind == SourceKind.SCHEME } ?: return false
        if (active.sourceId == built.manifest.sourceId) return false
        val activeDir = storage.sourceDir(activeId)
        if (!activeDir.isDirectory) return false
        return SchemePackageImportBuilder
            .borrowPlan(activeDir, { path -> File(built.directory, path).takeIf { it.isFile } })
            .isNotEmpty()
    }

    /**
     * Stores a dependency package. A package that ships the same files as a stored one is its new
     * version and takes its place, so a newer word list does not sit beside the old one.
     */
    private suspend fun installData(prepared: BuiltSource): RequestStatus {
        val names = dataFileNames(prepared.directory)
        val same =
            catalog.listData().firstOrNull {
                it.sourceId != prepared.manifest.sourceId && dataFileNames(storage.sourceDir(it.sourceId)) == names
            }
        val built =
            BuiltSource(
                prepared.directory,
                prepared.manifest.copy(
                    sourceId = same?.sourceId ?: prepared.manifest.sourceId,
                    origin = prepared.manifest.origin ?: same?.origin,
                ),
            )
        return coordinator.installDataPackage(built).fold(
            onSuccess = { RequestStatus(RequestState.SUCCEEDED, sourceId = built.manifest.sourceId) },
            onFailure = { failure(it, SchemeImportProblemKind.DEPLOY_FAILED.name, DeployMode.IMPORT_SCHEME) },
        )
    }

    private fun isNotice(name: String): Boolean = NOTICE_PREFIXES.any { name.uppercase().startsWith(it) }

    /** The data files of a dependency package tree, as package-relative paths. */
    private fun dataFileNames(root: File): Set<String> =
        root
            .walkTopDown()
            .filter { it.isFile && it.name != SourceCatalog.MANIFEST }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .filter { path -> DATA_EXTENSIONS.any { path.endsWith(it) } && !isNotice(path.substringAfterLast('/')) }
            .toSet()

    /**
     * The repository a link downloads (`rime-wubi` for github.com/rime/rime-wubi and its codeload
     * archives), else the link's file name; it names a package without its own configuration.
     */
    private fun repositoryName(url: String): String? {
        val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
        val segments =
            uri.path
                .orEmpty()
                .split('/')
                .filter { it.isNotEmpty() }
        return if (uri.host in GITHUB_HOSTS && segments.size >= 2) segments[1] else segments.lastOrNull()
    }

    /** Every stored scheme package, and the one deleted last while it can still be restored. */
    private fun storedPackages(): List<SourceManifest> {
        val trashed =
            storage.trashDir.listFiles().orEmpty().firstNotNullOfOrNull { dir ->
                val file = File(File(dir, DeploymentCoordinator.TRASH_TREE), SourceCatalog.MANIFEST)
                if (!file.isFile || file.length() > MAX_MANIFEST_BYTES) return@firstNotNullOfOrNull null
                runCatching { SourceManifest.parse(file.readText()) }.getOrNull()?.takeIf { it.sourceId == dir.name }
            }
        return catalog.list() + listOfNotNull(trashed)
    }

    /**
     * Downloads the pinned archives of a recommended entry, entry first. Every archive must match
     * the digest the catalogue names: a different byte is refused here, so a package can never mix
     * in another upstream's file. [progress] counts the archives as one download, because that is
     * what the user is waiting for.
     */
    private suspend fun downloadPinnedArchives(
        archives: List<PinnedArchive>,
        incoming: File,
        cancelled: () -> Boolean,
        progress: DownloadProgress,
    ): List<File> {
        val total = archives.sumOf { it.bytes }.takeIf { it > 0 }
        val remainingBudget = AtomicLong(schemeArchiveBytes)
        val perArchiveBytes = AtomicLongArray(archives.size)
        val progressLock = Any()
        var maxReportedBytes = 0L
        val abort = AtomicBoolean(false)
        val semaphore = Semaphore(MAX_CONCURRENT_ARCHIVES)

        fun reportProgress(
            index: Int,
            bytes: Long,
            announced: Long?,
        ) {
            perArchiveBytes.set(index, bytes)
            synchronized(progressLock) {
                var sum = 0L
                for (i in 0 until perArchiveBytes.length()) {
                    sum += perArchiveBytes.get(i)
                }
                if (sum > maxReportedBytes) {
                    maxReportedBytes = sum
                }
                // Single rolling-release archives report their exact Content-Length from
                // the server, whereas the catalogue byte count is only an estimate.
                val reportedTotal = if (archives.size == 1 && announced != null) announced else total
                progress.update(maxReportedBytes, reportedTotal)
            }
        }

        val results =
            coroutineScope {
                archives
                    .mapIndexed { index, archive ->
                        async(Dispatchers.IO) {
                            semaphore.withPermit {
                                val target = File(incoming, PINNED_PREFIX + index + ".zip")
                                val size =
                                    try {
                                        fetcher.fetchArchive(
                                            archive.url,
                                            target,
                                            schemeArchiveBytes,
                                            cancelled = { cancelled() || abort.get() },
                                            progress =
                                                DownloadProgress { bytes, announced ->
                                                    reportProgress(index, bytes, announced)
                                                },
                                            expectedSha256 = archive.sha256.ifEmpty { null },
                                            sharedBudget = remainingBudget,
                                        )
                                    } catch (e: DictionaryImportProblemException) {
                                        target.delete()
                                        if (e.kind == DictionaryImportProblemKind.CANCELLED &&
                                            abort.get() &&
                                            !cancelled()
                                        ) {
                                            throw CancellationException("sibling archive download failed", e)
                                        }
                                        abort.set(true)
                                        throw e
                                    } catch (e: CancellationException) {
                                        target.delete()
                                        throw e
                                    } catch (e: Throwable) {
                                        target.delete()
                                        abort.set(true)
                                        throw e
                                    }
                                reportProgress(index, size, total)
                                target to size
                            }
                        }
                    }.awaitAll()
            }
        val finalTotal = results.sumOf { it.second }
        // Always mark the download finished with the actual total so rolling releases whose size
        // differs from the catalogue estimate flush immediately and switch the UI to importing.
        synchronized(progressLock) {
            progress.update(finalTotal, finalTotal)
        }
        return results.map { it.first }
    }

    /**
     * Downloads a batch of files sequentially into [dir], verifying each file's SHA-256 while
     * streaming when supplied. [progress] counts the batch as one continuous download.
     */
    private fun downloadBatch(
        files: List<DownloadFileSpec>,
        dir: File,
        cancelled: () -> Boolean,
        progress: DownloadProgress,
    ) {
        val total = files.sumOf { it.bytes }.takeIf { it > 0 }
        var offset = 0L
        for (file in files) {
            if (cancelled()) throw DictionaryImportProblemException(DictionaryImportProblemKind.CANCELLED)
            val target = File(dir, file.name)
            val size =
                fetcher.fetchFile(
                    url = file.url,
                    target = target,
                    maxBytes = file.bytes.coerceAtMost(VoicePackage.MAX_FILE_BYTES),
                    cancelled = cancelled,
                    progress =
                        DownloadProgress { bytes, _ ->
                            progress.update(offset + bytes, total)
                        },
                    expectedSha256 = file.sha256.ifEmpty { null },
                )
            offset += size
            progress.update(offset, total)
        }
        progress.update(offset, offset)
    }

    /**
     * The staged ZIPs of an import, entry first: the picked file names the settings process wrote,
     * or the one fixed name a single-file import uses.
     */
    private fun stagedArchives(
        request: DeployRequest,
        incoming: File,
    ): List<File> = request.packageFiles.ifEmpty { listOf(PACKAGE_FILE) }.map { File(incoming, it) }

    /** The picked files, named by the path the settings process gave them under `files/`. */
    private fun dictionaryFiles(incoming: File): List<DictionarySourceFile> {
        val root = File(incoming, FILES)
        return root
            .walkTopDown()
            .filter { it.isFile }
            .map { DictionarySourceFile(it.relativeTo(root).invariantSeparatorsPath, it) }
            .sortedBy { it.path }
            .toList()
    }

    private fun published(
        result: Result<PublicationRecord>,
        problem: String = DEPLOY_FAILED,
        mode: DeployMode? = null,
    ): RequestStatus =
        result.fold(
            onSuccess = { RequestStatus(RequestState.SUCCEEDED, sourceId = it.sourceId) },
            onFailure = { failure(it, problem, mode) },
        )

    private fun failure(
        error: Throwable,
        problem: String = DEPLOY_FAILED,
        mode: DeployMode? = null,
    ): RequestStatus {
        if (error is DeployCancelledException) return failed(CANCELLED)
        if (error is CancellationException) throw error
        Log.e(TAG, "deploy failed: " + error.message, error)
        return when (error) {
            is DictionaryImportError -> failed(DictionaryImportProblems.kindOf(error.reason).name, error.statusPaths())
            is DictionaryStacking.StackingError -> failed(mode?.let(::stackingProblem) ?: problem)
            is KeyboardCompanionException ->
                failed(
                    if (mode ==
                        DeployMode.IMPORT_SCHEME
                    ) {
                        SchemeImportProblemKind.KEYBOARD_COMPANION.name
                    } else {
                        problem
                    },
                )
            else -> failed(problem)
        }
    }

    /** A dictionary that cannot be stacked: refused on import, or blocking a package update. */
    private fun stackingProblem(mode: DeployMode): String =
        when (mode) {
            DeployMode.IMPORT_SCHEME -> SchemeImportProblemKind.DICTIONARY_STACK.name
            else -> DictionaryImportProblemKind.TARGET_UNSUPPORTED.name
        }

    /** Row errors carry their `path:line` detail through the status so the copy can name the line. */
    private fun DictionaryImportError.statusPaths(): List<String> =
        if (DictionaryImportProblems.namesLine(DictionaryImportProblems.kindOf(reason))) {
            listOfNotNull(detail)
        } else {
            paths
        }

    private fun failed(
        problem: String,
        paths: List<String> = emptyList(),
        detail: String? = null,
    ) = RequestStatus(RequestState.FAILED, problem = problem, paths = paths, detail = detail)

    private fun stagingProblem(mode: DeployMode): String =
        when (mode) {
            DeployMode.IMPORT_DICTIONARY,
            DeployMode.IMPORT_DICTIONARY_URL,
            -> DictionaryImportProblemKind.STAGING_FAILED.name
            DeployMode.IMPORT_SCHEME,
            DeployMode.IMPORT_SCHEME_URL,
            -> SchemeImportProblemKind.STAGING_FAILED.name
            else -> DEPLOY_FAILED
        }

    private suspend fun syncHotwords(cancelled: () -> Boolean): RequestStatus {
        val initial = hotwordsStore.read()
        if (!initial.enabled) {
            return RequestStatus(RequestState.SUCCEEDED, problem = UP_TO_DATE)
        }
        val local =
            LocalHotwords(
                dictSha256 = initial.dictSha256.takeIf { hotwordsStore.syncedDictFileOrNull() != null },
                enDictSha256 = initial.enDictSha256.takeIf { hotwordsStore.syncedEnDictFileOrNull() != null },
                etag = initial.etag,
                updatedAt = initial.updatedAt,
                recordedDictSha256 = initial.dictSha256,
                recordedEnDictSha256 = initial.enDictSha256,
                shippedAt =
                    if (initial.updatedAt?.let(HotwordsContract::parseUpdatedAt) ==
                        null
                    ) {
                        shippedHotwordsDate()
                    } else {
                        null
                    },
            )
        val now = System.currentTimeMillis()
        return when (val outcome = hotwordsFetcher.fetchIfNewer(local, cancelled)) {
            HotwordsFetchOutcome.NotConfigured ->
                failed(HOTWORDS_NOT_CONFIGURED)

            is HotwordsFetchOutcome.NotModified -> {
                try {
                    hotwordsStore.update {
                        it
                            .copy(
                                etag = outcome.etag ?: it.etag,
                                lastCheckedAtMs = now,
                            ).raisingUpdatedAt(outcome.serverUpdatedAt)
                    }
                } catch (e: IOException) {
                    Log.w(TAG, "cannot record the hotwords check", e)
                    return failed(HOTWORDS_WRITE_FAILED, detail = e.message)
                }
                // The deploy process may have died after the files were committed but before the
                // keyboard's generation was built from them; the unchanged hashes would hide that.
                if (activeSongyanPinyin() && coordinator.activeIsStale()) {
                    published(coordinator.redeployActive(fallBackToBuiltin = false))
                } else {
                    RequestStatus(RequestState.SUCCEEDED, problem = UP_TO_DATE)
                }
            }

            is HotwordsFetchOutcome.Updated -> {
                val previous = hotwordsStore.snapshot()
                // A manifest without English means no English hotwords: the empty stub must replace any
                // earlier English dictionary, and its hash is recorded so the next sync sees nothing new.
                val enBytes = outcome.enDictBytes ?: HotwordsContract.emptyEnStubDict()
                val next =
                    try {
                        hotwordsStore.writeSyncedDict(outcome.dictBytes, enBytes) {
                            it.copy(
                                updatedAt = outcome.manifest.updatedAt,
                                entryCount = outcome.manifest.totalEntryCount,
                                dictSha256 = outcome.manifest.dictSha256,
                                enDictSha256 = outcome.manifest.enDictSha256 ?: HotwordsContract.sha256Hex(enBytes),
                                etag = outcome.etag,
                                lastCheckedAtMs = now,
                            )
                        }
                    } catch (e: IOException) {
                        Log.w(TAG, "cannot store the synced hotwords", e)
                        // A write that failed halfway may have replaced the dictionary but not the state.
                        runCatching { restoreHotwords(previous) }
                        return failed(HOTWORDS_WRITE_FAILED, detail = e.message)
                    }
                if (next.enabled && activeSongyanPinyin()) {
                    // No built-in fallback: a dictionary that breaks the deploy must be rolled back, not hidden.
                    val status = published(coordinator.redeployActive(fallBackToBuiltin = false))
                    if (status.state != RequestState.SUCCEEDED) {
                        runCatching { restoreHotwords(previous) }
                            .onFailure { Log.w(TAG, "cannot restore the earlier hotwords", it) }
                    }
                    status
                } else {
                    RequestStatus(RequestState.SUCCEEDED)
                }
            }

            is HotwordsFetchOutcome.Failed -> {
                val code =
                    when (outcome.kind) {
                        HotwordsFetchOutcome.FailureKind.OFFLINE -> HOTWORDS_OFFLINE
                        HotwordsFetchOutcome.FailureKind.VERIFY -> HOTWORDS_VERIFY_FAILED
                        HotwordsFetchOutcome.FailureKind.NETWORK -> HOTWORDS_NETWORK_FAILED
                    }
                Log.i(TAG, "hotwords sync failed ($code): ${outcome.detail}")
                failed(code, detail = outcome.detail)
            }
        }
    }

    /**
     * The newest date among the dictionaries the installed Songyan Pinyin packages shipped with, the
     * rollback floor while nothing was synced. Reads only the header, off the main thread.
     */
    private fun shippedHotwordsDate(): Instant? =
        catalog
            .list()
            .filter { SongyanPinyinScheme.isSongyanPinyin(it.schemaIds) }
            .mapNotNull { manifest ->
                val file = File(storage.sourceDir(manifest.sourceId), HotwordsContract.DICT_RELATIVE_PATH)
                runCatching {
                    file.inputStream().use { input ->
                        val header = ByteArray(HEADER_BYTES)
                        HotwordsContract.versionDate(header.copyOf(input.read(header).coerceAtLeast(0)))
                    }
                }.getOrNull()
            }.maxOrNull()

    private fun activeSongyanPinyin(): Boolean {
        val sourceId = publisher.readActive()?.sourceId ?: return false
        val manifest = catalog.read(sourceId) ?: return false
        return SongyanPinyinScheme.isSongyanPinyin(manifest.schemaIds)
    }

    /** Puts the earlier payload and its metadata back; preferences toggled meanwhile stay. */
    private fun restoreHotwords(previous: HotwordsBackup) {
        val previousDictBytes = previous.dictBytes
        if (previousDictBytes != null) {
            hotwordsStore.writeSyncedDict(previousDictBytes, previous.enDictBytes) {
                it.withPayloadOf(previous.state)
            }
        } else {
            hotwordsStore.clearSyncedDict { it.withPayloadOf(previous.state) }
        }
    }

    companion object {
        private const val HEADER_BYTES = 4096
        private const val TAG = "DeployPipeline"
        const val HOTWORDS_WRITE_FAILED = "HOTWORDS_WRITE_FAILED"
        const val HOTWORDS_NOT_CONFIGURED = "HOTWORDS_NOT_CONFIGURED"
        const val HOTWORDS_OFFLINE = "HOTWORDS_OFFLINE"
        const val HOTWORDS_VERIFY_FAILED = "HOTWORDS_VERIFY_FAILED"
        const val HOTWORDS_NETWORK_FAILED = "HOTWORDS_NETWORK_FAILED"
        private val DATA_EXTENSIONS = listOf(".yaml", ".yml", ".txt", ".json", ".lua", ".gram", ".ocd", ".ocd2")
        private val NOTICE_PREFIXES = listOf("LICENSE", "LICENCE", "README", "AUTHORS", "NOTICE", "COPYING")

        /** Generic failure of a request without an import (rebuild, activate, delete). */
        const val DEPLOY_FAILED = "DEPLOY_FAILED"
        const val CANCELLED = "CANCELLED"

        /** Recorded with a successful update that found nothing new; nothing was installed. */
        const val UP_TO_DATE = "UP_TO_DATE"

        /** Prefix of the problems of [DeployMode.APPLY_USER_CONFIG]: a [app.songyan.ime.userconfig.UserConfigProblem] name or the deploy failure. */
        const val CONFIG_PREFIX = "CONFIG_"

        /** Recorded with a successful import that became the new version of a stored package. */
        const val REPLACED = "REPLACED"
        private const val MAX_MANIFEST_BYTES = 256L * 1024

        /** Under a request's incoming directory: picked dictionary files. */
        const val FILES = "files"

        /** Under a request's incoming directory: the picked scheme package. */
        const val PACKAGE_FILE = "package.zip"
        private val GITHUB_HOSTS = setOf("github.com", "codeload.github.com")

        /** Under a request's incoming directory: the downloaded archives of a recommended entry. */
        private const val PINNED_PREFIX = "pinned-"
        private const val MAX_CONCURRENT_ARCHIVES = 4
        private const val DOWNLOADS = "downloads"
        const val STAGED_PREFIX = "staged-"
    }
}

/** Request cancellation waits for native work to finish before the publication boundary. */
internal class DeployCancellation(
    private val cancelled: () -> Boolean,
) : AbstractCoroutineContextElement(Key) {
    val isCancelled: Boolean get() = cancelled()

    fun check() {
        if (cancelled()) throw DeployCancelledException()
    }

    companion object Key : CoroutineContext.Key<DeployCancellation>
}

internal class DeployCancelledException : CancellationException("deployment cancelled")
