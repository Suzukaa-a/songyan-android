package app.songyan.ime.deploy.net

import app.songyan.ime.packages.HotwordsContract
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** Result of checking and (when newer) downloading the signed hotwords dictionary. */
sealed interface HotwordsFetchOutcome {
    data object NotConfigured : HotwordsFetchOutcome

    data class NotModified(
        val etag: String?,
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

/** Minimal HTTP response abstraction for hotwords manifest/payload fetching (JVM-testable). */
interface HotwordsHttpResponse : AutoCloseable {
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
class HotwordsFetcher(
    private val transport: HotwordsHttpTransport = UrlConnectionHotwordsTransport(),
    private val baseUrls: List<String> = HotwordsContract.defaultBaseUrls,
    private val anchors: HotwordsContract.TrustAnchors = HotwordsContract.defaultTrustAnchors,
    private val online: () -> Boolean = { true },
    private val requireHttps: Boolean = true,
) {
    fun fetchIfNewer(
        currentDictSha256: String?,
        currentEtag: String?,
        currentEnDictSha256: String? = null,
        currentUpdatedAt: String? = null,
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

            val attempt =
                tryBaseUrl(
                    base,
                    manifestUri,
                    currentDictSha256,
                    currentEnDictSha256,
                    currentEtag,
                    currentUpdatedAt,
                    cancelled,
                )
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
        currentDictSha256: String?,
        currentEnDictSha256: String?,
        currentEtag: String?,
        currentUpdatedAt: String?,
        cancelled: () -> Boolean,
    ): HotwordsFetchOutcome {
        val manifestResp =
            try {
                transport.get(manifestUri, currentEtag, HotwordsContract.MAX_MANIFEST_BYTES)
            } catch (e: Exception) {
                return HotwordsFetchOutcome.Failed(
                    HotwordsFetchOutcome.FailureKind.NETWORK,
                    e.message ?: e.javaClass.simpleName,
                )
            }
        val manifestStatus: Int
        val manifestEtag: String?
        val manifestBytes: ByteArray
        manifestResp.use {
            manifestStatus = it.status
            manifestEtag = it.etag
            manifestBytes = it.bodyBytes
        }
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
        val currentInstant = currentUpdatedAt?.let(HotwordsContract::parseUpdatedAt)
        val incomingInstant = HotwordsContract.parseUpdatedAt(manifest.updatedAt)
        if (currentInstant != null && incomingInstant != null && incomingInstant.isBefore(currentInstant)) {
            return HotwordsFetchOutcome.Failed(
                HotwordsFetchOutcome.FailureKind.VERIFY,
                "manifest rollback rejected",
            )
        }
        val zhUnchanged =
            !currentDictSha256.isNullOrBlank() &&
                currentDictSha256.equals(manifest.dictSha256, ignoreCase = true)
        val enUnchanged =
            manifest.enDictSha256 == null ||
                (
                    !currentEnDictSha256.isNullOrBlank() &&
                        currentEnDictSha256.equals(manifest.enDictSha256, ignoreCase = true)
                )
        if (zhUnchanged && enUnchanged) {
            return HotwordsFetchOutcome.NotModified(manifestEtag ?: currentEtag)
        }
        if (cancelled()) {
            return HotwordsFetchOutcome.Failed(HotwordsFetchOutcome.FailureKind.NETWORK, "cancelled")
        }

        val payloadUri =
            runCatching { URI("$base/${manifest.file}") }.getOrNull()
                ?: return HotwordsFetchOutcome.Failed(HotwordsFetchOutcome.FailureKind.VERIFY, "invalid payload file")
        val gzResp =
            try {
                transport.get(payloadUri, null, HotwordsContract.MAX_GZ_BYTES)
            } catch (e: Exception) {
                return HotwordsFetchOutcome.Failed(
                    HotwordsFetchOutcome.FailureKind.NETWORK,
                    e.message ?: e.javaClass.simpleName,
                )
            }
        val gzStatus: Int
        val gzBytes: ByteArray
        gzResp.use {
            gzStatus = it.status
            gzBytes = it.bodyBytes
        }
        if (gzStatus !in 200..299) {
            return HotwordsFetchOutcome.Failed(
                HotwordsFetchOutcome.FailureKind.NETWORK,
                "payload HTTP $gzStatus",
            )
        }

        val enGzBytes: ByteArray? =
            manifest.enFile?.let { enFile ->
                if (cancelled()) {
                    return HotwordsFetchOutcome.Failed(HotwordsFetchOutcome.FailureKind.NETWORK, "cancelled")
                }
                val enUri =
                    runCatching { URI("$base/$enFile") }.getOrNull()
                        ?: return HotwordsFetchOutcome.Failed(
                            HotwordsFetchOutcome.FailureKind.VERIFY,
                            "invalid en payload file",
                        )
                val enResp =
                    try {
                        transport.get(enUri, null, HotwordsContract.MAX_GZ_BYTES)
                    } catch (e: Exception) {
                        return HotwordsFetchOutcome.Failed(
                            HotwordsFetchOutcome.FailureKind.NETWORK,
                            e.message ?: e.javaClass.simpleName,
                        )
                    }
                val enStatus: Int
                val enBody: ByteArray
                enResp.use {
                    enStatus = it.status
                    enBody = it.bodyBytes
                }
                if (enStatus !in 200..299) {
                    return HotwordsFetchOutcome.Failed(
                        HotwordsFetchOutcome.FailureKind.NETWORK,
                        "en payload HTTP $enStatus",
                    )
                }
                enBody
            }

        return when (val verified = HotwordsContract.verifyDownload(manifestBytes, gzBytes, anchors, enGzBytes)) {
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
}

private class UrlConnectionHotwordsTransport(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val maxRedirects: Int = 5,
) : HotwordsHttpTransport {
    override fun get(
        uri: URI,
        ifNoneMatch: String?,
        maxBytes: Int,
    ): HotwordsHttpResponse {
        var current = uri
        var hops = 0
        while (true) {
            if (!current.scheme.equals("https", ignoreCase = true)) {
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
                    if (loc.isNullOrBlank() || ++hops > maxRedirects) {
                        throw IOException("Too many redirects")
                    }
                    current = current.resolve(loc)
                    continue
                }
                val etag = conn.getHeaderField("ETag")
                val body =
                    if (status == 304) {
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

                    override fun close() = Unit
                }
            } finally {
                conn.disconnect()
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
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("Response exceeds $maxBytes bytes")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
