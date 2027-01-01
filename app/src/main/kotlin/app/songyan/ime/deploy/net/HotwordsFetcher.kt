package app.songyan.ime.deploy.net

import app.songyan.ime.packages.HotwordsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant

/** Result of checking and (when newer) downloading the signed hotwords dictionary. */
sealed interface HotwordsFetchOutcome {
    data object NotConfigured : HotwordsFetchOutcome

    /** [serverUpdatedAt] is the manifest's date when it names the stored files, so the rollback floor can rise. */
    data class NotModified(
        val etag: String?,
        val serverUpdatedAt: String? = null,
    ) : HotwordsFetchOutcome

    data class Updated(
        val manifest: HotwordsContract.Manifest,
        val dictBytes: ByteArray,
        val etag: String?,
        val enDictBytes: ByteArray? = null,
    ) : HotwordsFetchOutcome

    data class Failed(
        val kind: FailureKind,
        val detail: String,
    ) : HotwordsFetchOutcome

    enum class FailureKind {
        OFFLINE,
        NETWORK,
        VERIFY,
    }
}

/**
 * What the device already holds. Each sha is set only when the matching dictionary file exists, so
 * the fetcher never trusts metadata whose payload is gone.
 */
data class LocalHotwords(
    val dictSha256: String?,
    val enDictSha256: String?,
    val etag: String?,
    val updatedAt: String?,
    /** Hashes the state records even when the file is gone, to tell a lost cache from a changed dictionary. */
    val recordedDictSha256: String? = dictSha256,
    val recordedEnDictSha256: String? = enDictSha256,
    /** Date of the dictionary the installed package shipped with: the rollback floor until something is synced. */
    val shippedAt: Instant? = null,
)

/** Minimal HTTP response abstraction for hotwords manifest/payload fetching (JVM-testable). */
interface HotwordsHttpResponse {
    val status: Int
    val etag: String?
    val bodyBytes: ByteArray
}

fun interface HotwordsHttpTransport {
    fun get(
        uri: URI,
        ifNoneMatch: String?,
        maxBytes: Int,
    ): HotwordsHttpResponse
}

/**
 * Fetches `hotwords-manifest.json` and `songyan_hotwords.dict.yaml.gz` with ordered mirror
 * fallback, `If-None-Match` conditional requests, HTTPS enforcement, bounded reads, and hybrid
 * post-quantum (`ML-DSA-65` + `Ed25519`) verification.
 *
 * Lives strictly in `app.songyan.ime.deploy.net` so only the `:deploy` process ever touches the
 * network (verified by `NetworkIsolationTest`).
 */
open class HotwordsFetcher(
    private val transport: HotwordsHttpTransport = UrlConnectionHotwordsTransport(),
    private val baseUrls: List<String> = HotwordsContract.defaultBaseUrls,
    private val anchors: HotwordsContract.TrustAnchors = HotwordsContract.defaultTrustAnchors,
    private val online: () -> Boolean = { true },
    private val requireHttps: Boolean = true,
) {
    open fun fetchIfNewer(
        local: LocalHotwords,
        cancelled: () -> Boolean = { false },
    ): HotwordsFetchOutcome {
        if (!anchors.configured) {
            return HotwordsFetchOutcome.NotConfigured
        }
        if (!online()) {
            return HotwordsFetchOutcome.Failed(HotwordsFetchOutcome.FailureKind.OFFLINE, "offline")
        }
        var lastError: HotwordsFetchOutcome.Failed? = null
        for (rawBase in baseUrls) {
            if (cancelled()) {
                return HotwordsFetchOutcome.Failed(HotwordsFetchOutcome.FailureKind.NETWORK, "cancelled")
            }
            val base = rawBase.trim().trimEnd('/')
            if (base.isEmpty()) continue
            val manifestUri = runCatching { URI("$base/${HotwordsContract.MANIFEST_FILENAME}") }.getOrNull() ?: continue
            if (requireHttps && !manifestUri.scheme.equals("https", ignoreCase = true)) continue

            val attempt = tryBaseUrl(base, manifestUri, local, cancelled)
            when (attempt) {
                is HotwordsFetchOutcome.NotModified,
                is HotwordsFetchOutcome.Updated,
                HotwordsFetchOutcome.NotConfigured,
                -> return attempt

                is HotwordsFetchOutcome.Failed -> {
                    lastError = attempt
                }
            }
        }
        return lastError ?: HotwordsFetchOutcome.Failed(HotwordsFetchOutcome.FailureKind.NETWORK, "no reachable mirror")
    }

    private fun tryBaseUrl(
        base: String,
        manifestUri: URI,
        local: LocalHotwords,
        cancelled: () -> Boolean,
    ): HotwordsFetchOutcome {
        val currentDictSha256 = local.dictSha256
        val currentEnDictSha256 = local.enDictSha256
        val currentEtag = local.etag
        // A conditional request is only safe against a complete zh+en cache: an ETag from a sync that
        // predates English hotwords would turn the 304 into "nothing new" and never fetch them.
        val conditionalEtag =
            currentEtag.takeIf {
                !currentDictSha256.isNullOrBlank() &&
                    !currentEnDictSha256.isNullOrBlank()
            }
        val manifestResp =
            try {
                transport.get(manifestUri, conditionalEtag, HotwordsContract.MAX_MANIFEST_BYTES)
            } catch (e: Exception) {
                return HotwordsFetchOutcome.Failed(
                    HotwordsFetchOutcome.FailureKind.NETWORK,
                    e.message ?: e.javaClass.simpleName,
                )
            }
        val manifestStatus = manifestResp.status
        val manifestEtag = manifestResp.etag
        val manifestBytes = manifestResp.bodyBytes
        if (manifestStatus == 304) {
            return HotwordsFetchOutcome.NotModified(manifestEtag ?: currentEtag)
        }
        if (manifestStatus !in 200..299) {
            return HotwordsFetchOutcome.Failed(
                HotwordsFetchOutcome.FailureKind.NETWORK,
                "manifest HTTP $manifestStatus",
            )
        }
        val manifest =
            HotwordsContract.parseAndVerifyManifest(manifestBytes, anchors).getOrElse {
                return HotwordsFetchOutcome.Failed(
                    HotwordsFetchOutcome.FailureKind.VERIFY,
                    it.message ?: "manifest signature invalid",
                )
            }
        val syncedFloor = local.updatedAt?.let(HotwordsContract::parseUpdatedAt)
        val cached =
            !currentDictSha256.isNullOrBlank() &&
                (local.recordedEnDictSha256.isNullOrBlank() || !currentEnDictSha256.isNullOrBlank())
        when (
            HotwordsContract.fetchDecision(
                manifest = manifest,
                storedZhSha = local.recordedDictSha256,
                storedEnSha = local.recordedEnDictSha256,
                cached = cached,
                floor = syncedFloor ?: local.shippedAt,
            )
        ) {
            HotwordsContract.FetchDecision.UP_TO_DATE ->
                return HotwordsFetchOutcome.NotModified(manifestEtag ?: currentEtag, manifest.updatedAt)
            // Older than something synced is suspicious; merely not newer than what shipped is up to date.
            HotwordsContract.FetchDecision.ROLLBACK ->
                return if (syncedFloor == null) {
                    HotwordsFetchOutcome.NotModified(currentEtag)
                } else {
                    HotwordsFetchOutcome.Failed(HotwordsFetchOutcome.FailureKind.VERIFY, "manifest rollback rejected")
                }
            HotwordsContract.FetchDecision.DOWNLOAD -> Unit
        }
        if (cancelled()) {
            return HotwordsFetchOutcome.Failed(HotwordsFetchOutcome.FailureKind.NETWORK, "cancelled")
        }

        val payloadUri =
            runCatching { URI("$base/${manifest.file}") }.getOrNull()
                ?: return HotwordsFetchOutcome.Failed(HotwordsFetchOutcome.FailureKind.VERIFY, "invalid payload file")
        val enUri =
            manifest.enFile?.let { enFile ->
                runCatching { URI("$base/$enFile") }.getOrNull()
                    ?: return HotwordsFetchOutcome.Failed(
                        HotwordsFetchOutcome.FailureKind.VERIFY,
                        "invalid en payload file",
                    )
            }

        val (gzBytes, enGzBytes) =
            try {
                if (enUri == null) {
                    fetchPayload(payloadUri, "payload", cancelled) to null
                } else {
                    runBlocking {
                        coroutineScope {
                            val zhDeferred =
                                async {
                                    runInterruptible(Dispatchers.IO) {
                                        fetchPayload(payloadUri, "payload", cancelled)
                                    }
                                }
                            val enDeferred =
                                async {
                                    runInterruptible(Dispatchers.IO) {
                                        fetchPayload(enUri, "en payload", cancelled)
                                    }
                                }
                            zhDeferred.await() to enDeferred.await()
                        }
                    }
                }
            } catch (e: PayloadFetchFailure) {
                return e.outcome
            }

        return when (val verified = HotwordsContract.verifyPayload(manifest, gzBytes, enGzBytes)) {
            is HotwordsContract.VerifyResult.Valid ->
                HotwordsFetchOutcome.Updated(
                    verified.manifest,
                    verified.dictBytes,
                    manifestEtag,
                    verified.enDictBytes,
                )

            is HotwordsContract.VerifyResult.Invalid ->
                HotwordsFetchOutcome.Failed(HotwordsFetchOutcome.FailureKind.VERIFY, verified.reason)
        }
    }

    private fun fetchPayload(
        uri: URI,
        label: String,
        cancelled: () -> Boolean,
    ): ByteArray {
        if (cancelled()) {
            throw PayloadFetchFailure(
                HotwordsFetchOutcome.Failed(HotwordsFetchOutcome.FailureKind.NETWORK, "cancelled"),
            )
        }
        val resp =
            try {
                transport.get(uri, null, HotwordsContract.MAX_GZ_BYTES)
            } catch (e: Exception) {
                throw PayloadFetchFailure(
                    HotwordsFetchOutcome.Failed(
                        HotwordsFetchOutcome.FailureKind.NETWORK,
                        e.message ?: e.javaClass.simpleName,
                    ),
                )
            }
        if (cancelled()) {
            throw PayloadFetchFailure(
                HotwordsFetchOutcome.Failed(HotwordsFetchOutcome.FailureKind.NETWORK, "cancelled"),
            )
        }
        if (resp.status !in 200..299) {
            throw PayloadFetchFailure(
                HotwordsFetchOutcome.Failed(
                    HotwordsFetchOutcome.FailureKind.NETWORK,
                    "$label HTTP ${resp.status}",
                ),
            )
        }
        return resp.bodyBytes
    }

    private class PayloadFetchFailure(
        val outcome: HotwordsFetchOutcome.Failed,
    ) : RuntimeException(outcome.detail)
}

internal class UrlConnectionHotwordsTransport(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val maxRedirects: Int = 5,
    private val requireHttps: Boolean = true,
) : HotwordsHttpTransport {
    override fun get(
        uri: URI,
        ifNoneMatch: String?,
        maxBytes: Int,
    ): HotwordsHttpResponse {
        var current = uri
        var hops = 0
        while (true) {
            if (requireHttps && !current.scheme.equals("https", ignoreCase = true)) {
                throw IOException("HTTPS required: $current")
            }
            val conn = (current.toURL().openConnection() as HttpURLConnection)
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = connectTimeoutMs
                conn.readTimeout = readTimeoutMs
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", "Songyan-Android-Hotwords/1.0")
                if (!ifNoneMatch.isNullOrBlank()) {
                    conn.setRequestProperty("If-None-Match", ifNoneMatch)
                }
                val status = conn.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    val loc = conn.getHeaderField("Location")
                    if (!UrlConnectionTransport.drainAndClose(conn, status)) {
                        conn.disconnect()
                    }
                    if (loc.isNullOrBlank() || ++hops > maxRedirects) {
                        throw IOException("Too many redirects")
                    }
                    current = current.resolve(loc)
                    continue
                }
                val etag = conn.getHeaderField("ETag")
                val body =
                    if (status == 304) {
                        runCatching { conn.inputStream?.close() }
                        ByteArray(0)
                    } else {
                        val stream = if (status in 200..299) conn.inputStream else conn.errorStream
                        if (stream == null) {
                            ByteArray(0)
                        } else {
                            stream.use { readBounded(it, maxBytes) }
                        }
                    }
                return object : HotwordsHttpResponse {
                    override val status: Int = status
                    override val etag: String? = etag
                    override val bodyBytes: ByteArray = body
                }
            } catch (t: Throwable) {
                conn.disconnect()
                throw t
            }
        }
    }

    private fun readBounded(
        input: java.io.InputStream,
        maxBytes: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("cancelled")
            }
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("Response exceeds $maxBytes bytes")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
