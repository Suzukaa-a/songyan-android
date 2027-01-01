package app.songyan.ime.deploy.net

import app.songyan.ime.content.DictionaryImportFiles
import app.songyan.ime.content.DictionaryImportProblemException
import app.songyan.ime.content.DictionaryImportProblemKind
import app.songyan.ime.deploy.DownloadProgress
import app.songyan.ime.packages.DictionaryImportBuilder
import app.songyan.ime.packages.DictionaryImportError
import app.songyan.ime.packages.DictionarySourceFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** One HTTP response as the fetcher needs it; abstracted so redirects and limits are JVM-testable. */
interface HttpResponse : AutoCloseable {
    val status: Int
    val location: String?

    /** -1 when the server does not say. */
    val contentLength: Long
    val body: InputStream

    /** Identifies the exact file version; without one a broken download cannot be continued safely. */
    val etag: String? get() = null
}

/** Continues a download at [offset], only while the server still has the version [etag] names. */
class ResumePoint(
    val offset: Long,
    val etag: String,
)

fun interface HttpTransport {
    fun get(uri: URI): HttpResponse

    /** A transport that cannot resume answers with the whole file, and the download starts over. */
    fun get(
        uri: URI,
        resume: ResumePoint?,
    ): HttpResponse = get(uri)
}

/**
 * Downloads a dictionary and every dictionary it imports (`import_tables`) from HTTPS links.
 *
 * Runs only in the :deploy process: the input method and settings live in the default
 * process, which never opens a network connection. Plain HTTP is refused at every hop, because the
 * user cannot tell whether such a download was tampered with and a dictionary decides what the
 * keyboard suggests. Files stream to disk under the same caps the importer applies, so a large or
 * endless response never sits in memory.
 */
class DictionaryLinkFetcher(
    private val transport: HttpTransport = UrlConnectionTransport(),
    private val maxRedirects: Int = 5,
    private val totalTimeMs: Long = 180_000L,
    /** A scheme package or a model file is hundreds of megabytes; the stall limit is the transport's read timeout. */
    private val archiveTotalTimeMs: Long = 15L * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
    private val pause: (Long) -> Unit = Thread::sleep,
    /** Whether the device has a network connection; tells "no such domain" from "no network". */
    private val online: () -> Boolean = { true },
) {
    /**
     * Fetches [url] and its dependencies into [directory] and returns them as importer input, the
     * linked dictionary first. Dependency links resolve against the linked file's own directory,
     * the way Rime resolves `import_tables` names against its data directory.
     */
    fun fetch(
        url: String,
        directory: File,
        cancelled: () -> Boolean = { false },
    ): List<DictionarySourceFile> {
        val root = normalize(url) ?: throw problem(DictionaryImportProblemKind.UNSUPPORTED_URL)
        val rootName = root.path.orEmpty().substringAfterLast('/')
        if (!DictionaryImportFiles.isSafeDictionaryName(rootName)) {
            throw problem(DictionaryImportProblemKind.UNSUPPORTED_URL_FILE)
        }
        val deadline = clock() + totalTimeMs
        val fetched = ArrayList<DictionarySourceFile>()
        val seen = HashSet<String>()
        seen += rootName
        val remainingBudget = AtomicLong(DictionaryImportBuilder.MAX_BYTE_COUNT)
        val fileCount = AtomicInteger(1)

        val rootTarget = File(directory, rootName)
        rootTarget.parentFile?.mkdirs()
        try {
            download(
                start = root,
                target = rootTarget,
                budget = DictionaryImportBuilder.MAX_BYTE_COUNT,
                deadline = deadline,
                cancelled = cancelled,
                sharedBudget = remainingBudget,
            )
        } catch (e: Throwable) {
            rootTarget.delete()
            throw e
        }
        val rootSource = DictionarySourceFile(rootName, rootTarget)
        fetched += rootSource
        var wave = discoverDependencies(rootSource, root, seen)
        if (wave.isEmpty()) return fetched

        runBlocking {
            val semaphore = Semaphore(MAX_CONCURRENT_DICTIONARY_FETCHES)
            val abort = AtomicBoolean(false)
            while (wave.isNotEmpty()) {
                if (fetched.size + wave.size > DictionaryImportBuilder.MAX_FILE_COUNT) {
                    throw problem(DictionaryImportProblemKind.TOO_MANY_FILES)
                }
                val currentWave = wave
                val waveResults =
                    coroutineScope {
                        currentWave
                            .map { (path, uri) ->
                                async(Dispatchers.IO) {
                                    semaphore.withPermit {
                                        if (fileCount.incrementAndGet() > DictionaryImportBuilder.MAX_FILE_COUNT) {
                                            abort.set(true)
                                            throw problem(DictionaryImportProblemKind.TOO_MANY_FILES)
                                        }
                                        val target = File(directory, path)
                                        target.parentFile?.mkdirs()
                                        try {
                                            download(
                                                start = uri,
                                                target = target,
                                                budget = DictionaryImportBuilder.MAX_BYTE_COUNT,
                                                deadline = deadline,
                                                cancelled = { cancelled() || abort.get() },
                                                sharedBudget = remainingBudget,
                                            )
                                        } catch (e: DictionaryImportProblemException) {
                                            target.delete()
                                            if (e.kind == DictionaryImportProblemKind.CANCELLED &&
                                                abort.get() &&
                                                !cancelled()
                                            ) {
                                                throw CancellationException("sibling fetch failed", e)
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
                                        val source = DictionarySourceFile(path, target)
                                        source to inspectDependencies(source)
                                    }
                                }
                            }.awaitAll()
                    }
                val nextWave = ArrayList<Pair<String, URI>>()
                for ((source, dependencies) in waveResults) {
                    fetched += source
                    nextWave += resolveDependencies(dependencies, root, seen)
                }
                wave = nextWave
            }
        }
        return fetched
    }

    private fun inspectDependencies(source: DictionarySourceFile): List<String> =
        try {
            DictionaryImportBuilder.inspect(source).dependencies
        } catch (_: DictionaryImportError) {
            // The importer reports the real reason with the whole set; nothing more to fetch.
            emptyList()
        }

    private fun discoverDependencies(
        source: DictionarySourceFile,
        root: URI,
        seen: MutableSet<String>,
    ): List<Pair<String, URI>> = resolveDependencies(inspectDependencies(source), root, seen)

    private fun resolveDependencies(
        dependencies: List<String>,
        root: URI,
        seen: MutableSet<String>,
    ): List<Pair<String, URI>> {
        val discovered = ArrayList<Pair<String, URI>>()
        for (name in dependencies) {
            val dependencyPath =
                if (DictionaryImportFiles.isDictionaryName(name)) {
                    name
                } else {
                    DictionaryImportBuilder.dependencyPath(name)
                }
            if (!DictionaryImportFiles.isSafeDictionaryName(dependencyPath) || !seen.add(dependencyPath)) continue
            discovered += dependencyPath to root.resolve(encodePath(dependencyPath))
        }
        return discovered
    }

    /**
     * Downloads the single file at [url] into [target], at most [maxBytes], with the redirect and
     * HTTPS-only rules of a dictionary download. A model file is hundreds of megabytes, so its time
     * limit counts from the last byte that arrived, and a broken connection continues where it
     * stopped when the server can do that. Returns its size.
     */
    fun fetchFile(
        url: String,
        target: File,
        maxBytes: Long,
        cancelled: () -> Boolean = { false },
        progress: DownloadProgress = DownloadProgress.NONE,
    ): Long {
        val uri = normalize(url) ?: throw problem(DictionaryImportProblemKind.UNSUPPORTED_URL)
        target.parentFile?.mkdirs()
        val part = PartialFile()
        var failures = 0
        while (true) {
            val before = part.bytes
            try {
                return download(uri, target, maxBytes, clock() + archiveTotalTimeMs, cancelled, progress, part = part)
            } catch (e: DictionaryImportProblemException) {
                if (e.kind !in BROKEN_CONNECTION || part.etag == null) throw e
                failures = if (part.bytes > before) 1 else failures + 1
                if (failures > MAX_RESUME_FAILURES) throw e
                // Short steps keep Cancel responsive while a phone moves between networks.
                repeat(failures * failures * 4) {
                    if (cancelled()) throw problem(DictionaryImportProblemKind.CANCELLED)
                    pause(RESUME_STEP_MS)
                }
            }
        }
    }

    /** What an interrupted download already has on disk. */
    private class PartialFile {
        var bytes = 0L
        var etag: String? = null
    }

    /**
     * Downloads a scheme package ZIP from [url] into [target], at most [maxBytes]. A GitHub
     * repository address is rewritten to that repository's ZIP on codeload.github.com. The file
     * must start with the ZIP signature; an HTML page behind a wrong link is refused before any
     * import step reads it. Returns its size.
     */
    fun fetchArchive(
        url: String,
        target: File,
        maxBytes: Long,
        cancelled: () -> Boolean = { false },
        progress: DownloadProgress = DownloadProgress.NONE,
        expectedSha256: String? = null,
        sharedBudget: AtomicLong? = null,
    ): Long {
        val uri = normalizeArchive(url) ?: throw problem(DictionaryImportProblemKind.UNSUPPORTED_URL)
        target.parentFile?.mkdirs()
        val size =
            try {
                download(
                    uri,
                    target,
                    maxBytes,
                    clock() + archiveTotalTimeMs,
                    cancelled,
                    progress,
                    expectedSha256,
                    sharedBudget = sharedBudget,
                )
            } catch (e: Throwable) {
                // A refused download leaves no partial file for a later step to read.
                target.delete()
                throw e
            }
        if (!startsWithZipSignature(target)) {
            target.delete()
            throw problem(DictionaryImportProblemKind.NOT_ZIP)
        }
        return size
    }

    private fun startsWithZipSignature(file: File): Boolean =
        try {
            file.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }
        } catch (_: IOException) {
            false
        }

    /**
     * Streams one file into [target]; returns its size. [expectedSha256] pins the bytes when the
     * caller has one (a catalogue entry does): the digest is computed while the body arrives, so a
     * different upstream file is refused without reading it twice. With [part], bytes an earlier
     * attempt wrote are kept and every arriving byte restarts the time limit.
     */
    private fun download(
        start: URI,
        target: File,
        budget: Long,
        deadline: Long,
        cancelled: () -> Boolean,
        progress: DownloadProgress = DownloadProgress.NONE,
        expectedSha256: String? = null,
        part: PartialFile? = null,
        sharedBudget: AtomicLong? = null,
    ): Long {
        var current = start
        var redirects = 0
        while (true) {
            checkTime(deadline, cancelled)
            val response =
                try {
                    transport.get(current, part?.etag?.takeIf { part.bytes > 0 }?.let { ResumePoint(part.bytes, it) })
                } catch (e: SocketTimeoutException) {
                    throw problem(DictionaryImportProblemKind.DOWNLOAD_TIMEOUT, e)
                } catch (e: IOException) {
                    throw problem(classify(e), e)
                }
            response.use {
                if (it.status in 300..399) {
                    val location = it.location
                    if (location.isNullOrBlank() || redirects >= maxRedirects) {
                        throw problem(DictionaryImportProblemKind.TOO_MANY_REDIRECTS)
                    }
                    redirects++
                    val next =
                        try {
                            current.resolve(location.trim())
                        } catch (e: IllegalArgumentException) {
                            throw problem(DictionaryImportProblemKind.DOWNLOAD_FAILED, e)
                        }
                    if (!next.scheme.equals("https", ignoreCase = true)) {
                        throw problem(DictionaryImportProblemKind.INSECURE_REDIRECT)
                    }
                    current = next
                    return@use
                }
                if (it.status == HttpURLConnection.HTTP_NOT_FOUND || it.status == HTTP_GONE) {
                    throw problem(DictionaryImportProblemKind.DOWNLOAD_NOT_FOUND)
                }
                val resumed = part != null && part.bytes > 0 && it.status == HttpURLConnection.HTTP_PARTIAL
                if (it.status != HttpURLConnection.HTTP_OK && !resumed) {
                    throw problem(DictionaryImportProblemKind.DOWNLOAD_SERVER, detail = it.status.toString())
                }
                if (part != null && !resumed) {
                    part.bytes = 0
                    part.etag = it.etag
                }
                val kept = part?.bytes ?: 0L
                val remaining =
                    minOf(budget - kept, sharedBudget?.get()?.coerceAtLeast(0L) ?: Long.MAX_VALUE)
                if (it.contentLength > remaining) throw problem(DictionaryImportProblemKind.FILE_TOO_LARGE)
                val expected = it.contentLength.takeIf { length -> length > 0 }?.plus(kept)
                val digest = expectedSha256?.let { MessageDigest.getInstance("SHA-256") }
                val size =
                    copyCapped(
                        it.body,
                        target,
                        budget,
                        deadline,
                        cancelled,
                        digest,
                        part,
                        sharedBudget,
                    ) { bytes -> progress.update(bytes, expected) }
                // A connection cut between two chunks can look like the end of the file.
                if (part != null && expected != null && size < expected) {
                    throw problem(DictionaryImportProblemKind.DOWNLOAD_FAILED)
                }
                if (digest != null && digest.digest().toHexString() != expectedSha256) {
                    throw problem(DictionaryImportProblemKind.CHECKSUM_MISMATCH)
                }
                return size
            }
        }
    }

    private fun copyCapped(
        input: InputStream,
        target: File,
        budget: Long,
        deadline: Long,
        cancelled: () -> Boolean,
        digest: MessageDigest?,
        part: PartialFile?,
        sharedBudget: AtomicLong?,
        copied: (Long) -> Unit,
    ): Long {
        var total = part?.bytes ?: 0L
        var limit = deadline
        val buffer = ByteArray(BUFFER_BYTES)
        try {
            FileOutputStream(target, total > 0).use { output ->
                while (true) {
                    checkTime(limit, cancelled)
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > budget) throw problem(DictionaryImportProblemKind.FILE_TOO_LARGE)
                    if (sharedBudget != null && sharedBudget.addAndGet(-read.toLong()) < 0) {
                        throw problem(DictionaryImportProblemKind.FILE_TOO_LARGE)
                    }
                    digest?.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    if (part != null) {
                        part.bytes = total
                        limit = clock() + archiveTotalTimeMs
                    }
                    copied(total)
                }
            }
        } catch (e: SocketTimeoutException) {
            throw problem(DictionaryImportProblemKind.DOWNLOAD_TIMEOUT, e)
        } catch (e: DictionaryImportProblemException) {
            throw e
        } catch (e: IOException) {
            throw problem(DictionaryImportProblemKind.DOWNLOAD_FAILED, e)
        }
        return total
    }

    private fun checkTime(
        deadline: Long,
        cancelled: () -> Boolean,
    ) {
        if (cancelled()) throw problem(DictionaryImportProblemKind.CANCELLED)
        if (clock() > deadline) throw problem(DictionaryImportProblemKind.DOWNLOAD_TIMEOUT)
    }

    /** A failed connection attempt, told apart by what the user can do about it. */
    private fun classify(error: IOException): DictionaryImportProblemKind {
        val offline = DictionaryImportProblemKind.DOWNLOAD_OFFLINE
        return when (error) {
            is UnknownHostException -> if (online()) DictionaryImportProblemKind.DOWNLOAD_HOST else offline
            is ConnectException, is NoRouteToHostException ->
                if (online()) DictionaryImportProblemKind.DOWNLOAD_FAILED else offline

            else -> DictionaryImportProblemKind.DOWNLOAD_FAILED
        }
    }

    private fun problem(
        kind: DictionaryImportProblemKind,
        cause: Throwable? = null,
        detail: String? = null,
    ) = DictionaryImportProblemException(kind, cause, detail)

    companion object {
        private const val BUFFER_BYTES = 64 * 1024
        private const val MAX_CONCURRENT_DICTIONARY_FETCHES = 4
        private const val HTTP_GONE = 410
        private const val MAX_RESUME_FAILURES = 5
        private const val RESUME_STEP_MS = 250L
        private val BROKEN_CONNECTION =
            setOf(
                DictionaryImportProblemKind.DOWNLOAD_FAILED,
                DictionaryImportProblemKind.DOWNLOAD_TIMEOUT,
                DictionaryImportProblemKind.DOWNLOAD_OFFLINE,
                DictionaryImportProblemKind.DOWNLOAD_HOST,
            )
        private val GITHUB_FILE = Regex("^/([^/]+)/([^/]+)/(?:blob|raw)/(.+)$")

        /**
         * An HTTPS link the fetcher can download, or null. A GitHub page link (`/blob/`) names the
         * HTML page that shows the file; the raw content lives on raw.githubusercontent.com.
         */
        fun normalize(url: String): URI? {
            val uri =
                try {
                    URI(url.trim())
                } catch (_: URISyntaxException) {
                    return null
                }
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) return null
            val host = uri.host.lowercase()
            if (host == "github.com" || host == "www.github.com") {
                val match = GITHUB_FILE.matchEntire(uri.rawPath.orEmpty()) ?: return uri
                val (owner, repository, rest) = match.destructured
                return URI("https://raw.githubusercontent.com/$owner/$repository/$rest")
            }
            return uri
        }

        /**
         * The link a scheme package is downloaded from, or null when it is not an HTTPS link without
         * embedded credentials. `github.com/<owner>/<repo>` and `.../tree/<ref>` become the
         * repository's ZIP on codeload.github.com; every other link is kept as it is.
         */
        fun normalizeArchive(url: String): URI? {
            val uri =
                try {
                    URI(url.trim())
                } catch (_: URISyntaxException) {
                    return null
                }
            if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank() || uri.userInfo != null) {
                return null
            }
            val host = uri.host.lowercase()
            if (host != "github.com" && host != "www.github.com") return uri
            val parts =
                uri.path
                    .orEmpty()
                    .split('/')
                    .filter { it.isNotEmpty() }
            if (parts.size != 2 && !(parts.size >= 4 && parts[2] == "tree")) return uri
            val repository = parts[1].removeSuffix(".git")
            val ref = if (parts.size >= 4) parts.drop(3).joinToString("/") else "HEAD"
            return try {
                URI("https", "codeload.github.com", "/" + parts[0] + "/" + repository + "/zip/" + ref, null)
            } catch (_: URISyntaxException) {
                null
            }
        }

        private fun encodePath(path: String): String = URI(null, null, path, null).rawPath
    }
}

/** The platform HTTP stack; redirects are followed by the fetcher so every hop is re-checked. */
class UrlConnectionTransport(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 20_000,
) : HttpTransport {
    override fun get(uri: URI): HttpResponse = get(uri, null)

    override fun get(
        uri: URI,
        resume: ResumePoint?,
    ): HttpResponse {
        val connection =
            try {
                uri.toURL().openConnection() as HttpURLConnection
            } catch (e: ClassCastException) {
                throw IOException("not an HTTP link", e)
            } catch (e: IllegalArgumentException) {
                throw IOException("unusable link", e)
            }
        connection.instanceFollowRedirects = false
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", "text/plain, application/yaml, */*")
        // Some hosts answer a bare connection with 403; a plain product token is honest.
        connection.setRequestProperty("User-Agent", "SongyanIME")
        if (resume != null) {
            connection.setRequestProperty("Range", "bytes=${resume.offset}-")
            connection.setRequestProperty("If-Range", resume.etag)
        }
        val status =
            try {
                connection.responseCode
            } catch (e: IOException) {
                connection.disconnect()
                throw e
            }
        return object : HttpResponse {
            override val status: Int = status
            override val location: String? = connection.getHeaderField("Location")
            override val contentLength: Long = connection.contentLengthLong

            @Volatile
            private var openedStream: TrackingInputStream? = null
            private val closed = AtomicBoolean(false)

            override val body: InputStream by lazy {
                TrackingInputStream(connection.inputStream).also { openedStream = it }
            }

            // If-Range compares strong validators only; a weak one would silently restart every time.
            override val etag: String? = connection.getHeaderField("ETag")?.takeUnless { it.startsWith("W/") }

            override fun close() {
                if (!closed.compareAndSet(false, true)) return
                val stream = openedStream
                if (stream != null) {
                    val closedCleanly = runCatching { stream.close() }.isSuccess
                    if (!closedCleanly || !stream.eofReached || stream.errored) {
                        connection.disconnect()
                    }
                    return
                }
                val canDrain =
                    status in 300..399 ||
                        status >= 400 ||
                        (contentLength in 0L..MAX_DRAIN_BYTES)
                if (!canDrain || !drainAndClose(connection, status)) {
                    connection.disconnect()
                }
            }
        }
    }

    private class TrackingInputStream(
        input: InputStream,
    ) : FilterInputStream(input) {
        @Volatile
        var eofReached: Boolean = false
            private set

        @Volatile
        var errored: Boolean = false
            private set

        override fun read(): Int =
            try {
                val value = super.read()
                if (value < 0) eofReached = true
                value
            } catch (e: IOException) {
                errored = true
                throw e
            }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int =
            try {
                val count = super.read(b, off, len)
                if (count < 0) eofReached = true
                count
            } catch (e: IOException) {
                errored = true
                throw e
            }
    }

    companion object {
        private const val MAX_DRAIN_BYTES = 16L * 1024

        internal fun drainAndClose(
            connection: HttpURLConnection,
            status: Int,
        ): Boolean {
            val stream =
                if (status >= 400) {
                    connection.errorStream
                } else {
                    runCatching { connection.inputStream }.getOrNull() ?: connection.errorStream
                } ?: return true
            return try {
                stream.use { input ->
                    val buffer = ByteArray(4096)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) return@use true
                        total += read
                        if (total > MAX_DRAIN_BYTES) return@use false
                    }
                    @Suppress("UNREACHABLE_CODE")
                    false
                }
            } catch (_: IOException) {
                false
            }
        }
    }
}
