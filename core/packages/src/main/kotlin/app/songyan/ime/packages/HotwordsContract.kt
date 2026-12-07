package app.songyan.ime.packages

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.GZIPInputStream

/**
 * Contract & hybrid post-quantum (`ML-DSA-65` + `Ed25519`) verifier for Songyan Pinyin's
 * rolling community hotwords dictionary (`hotwords-manifest.json` + `songyan_hotwords.dict.yaml.gz`).
 *
 * Security invariants:
 * - Pure-Kotlin FIPS 204 `ML-DSA-65` runs on ALL Android API 30+ devices.
 * - `Ed25519` also runs when the runtime JCA provider supports it (Android API 33+ / JDK 15+).
 * - When both trust anchors are configured and both are supported by the runtime, BOTH must verify.
 * - Gzip expansion is bounded to prevent zip-bomb memory exhaustion.
 */
object HotwordsContract {
    const val DICT_RELATIVE_PATH = "dicts/songyan_hotwords.dict.yaml"
    const val MANIFEST_FILENAME = "hotwords-manifest.json"
    const val MAX_MANIFEST_BYTES = 64 * 1024
    const val MAX_GZ_BYTES = 2 * 1024 * 1024
    const val MAX_DICT_BYTES = 8 * 1024 * 1024

    /** Default ordered base URLs (primary GitHub rolling release + optional mirror fallback). */
    val defaultBaseUrls: List<String> =
        listOf(
            "https://github.com/Suzukaa-a/songyan-pinyin/releases/download/hotwords",
        )

    /**
     * Pinned hybrid post-quantum trust anchors (`ML-DSA-65` + `Ed25519`).
     * Empty until production signing keys are provisioned; verification always fails closed
     * when unconfigured.
     */
    val defaultTrustAnchors: TrustAnchors =
        TrustAnchors(
            mldsa65PublicKeyB64 = "",
            ed25519PublicKeyB64 = "",
        )

    /** Standard ASN.1 SPKI DER prefix for 32-byte raw Ed25519 public keys (OID 1.3.101.112). */
    private val ED25519_SPKI_PREFIX =
        byteArrayOf(
            0x30,
            0x2A,
            0x30,
            0x05,
            0x06,
            0x03,
            0x2B,
            0x65,
            0x70,
            0x03,
            0x21,
            0x00,
        )

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class Manifest(
        @SerialName("schema_version") val schemaVersion: Int,
        val id: String,
        val file: String,
        @SerialName("updated_at") val updatedAt: String,
        @SerialName("entry_count") val entryCount: Int,
        @SerialName("dict_sha256") val dictSha256: String,
        @SerialName("gz_sha256") val gzSha256: String,
        @SerialName("gz_size_bytes") val gzSizeBytes: Int,
        @SerialName("min_scheme_version") val minSchemeVersion: String = "1.0.0",
        @SerialName("sig_algs") val sigAlgs: List<String> = emptyList(),
        @SerialName("mldsa65_sig") val mldsa65Sig: String? = null,
        @SerialName("ed25519_sig") val ed25519Sig: String? = null,
    )

    data class TrustAnchors(
        val mldsa65PublicKeyB64: String,
        val ed25519PublicKeyB64: String = "",
    ) {
        val configured: Boolean get() = mldsa65PublicKeyB64.isNotBlank() || ed25519PublicKeyB64.isNotBlank()
    }

    sealed interface VerifyResult {
        data class Valid(
            val manifest: Manifest,
            val dictBytes: ByteArray,
        ) : VerifyResult

        data class Invalid(
            val reason: String,
        ) : VerifyResult
    }

    /** Valid 0-entry Rime dictionary stub written when the user disables hotwords. */
    fun emptyStubDict(versionDate: String = "disabled"): ByteArray =
        """
        # Rime dictionary
        # encoding: utf-8
        # Songyan Pinyin hotwords disabled by user.
        ---
        name: dicts/songyan_hotwords
        version: "$versionDate"
        sort: by_weight
        use_preset_vocabulary: false
        ...
        """.trimIndent().plus("\n").toByteArray(Charsets.UTF_8)

    /** Counts non-comment data entries in a Rime `.dict.yaml` payload. */
    fun countDictEntries(dictBytes: ByteArray): Int {
        val text = dictBytes.toString(Charsets.UTF_8)
        var inBody = false
        var count = 0
        for (line in text.lineSequence()) {
            if (!inBody) {
                if (line.trim() == "...") inBody = true
                continue
            }
            val s = line.trim()
            if (s.isNotEmpty() && !s.startsWith("#")) count++
        }
        return count
    }

    /** Parses and cryptographically verifies [manifestJsonBytes] before downloading the payload. */
    fun parseAndVerifyManifest(
        manifestJsonBytes: ByteArray,
        anchors: TrustAnchors,
    ): Result<Manifest> {
        if (manifestJsonBytes.isEmpty() || manifestJsonBytes.size > MAX_MANIFEST_BYTES) {
            return Result.failure(IllegalArgumentException("Manifest size out of bounds"))
        }
        val rawText = manifestJsonBytes.toString(Charsets.UTF_8)
        val root =
            runCatching { json.parseToJsonElement(rawText) as? JsonObject }.getOrNull()
                ?: return Result.failure(IllegalArgumentException("Manifest is not a JSON object"))
        val manifest =
            runCatching { json.decodeFromString(Manifest.serializer(), rawText) }.getOrNull()
                ?: return Result.failure(IllegalArgumentException("Manifest missing required fields"))
        if (manifest.schemaVersion != 1 || manifest.id != "songyan_hotwords") {
            return Result.failure(IllegalArgumentException("Unsupported manifest version or id"))
        }
        if (manifest.gzSizeBytes <= 0 || manifest.gzSizeBytes > MAX_GZ_BYTES || manifest.entryCount < 0) {
            return Result.failure(IllegalArgumentException("Invalid manifest bounds"))
        }
        if (manifest.file.contains("/") || manifest.file.contains("\\") || manifest.file.contains("..")) {
            return Result.failure(IllegalArgumentException("Unsafe manifest file name"))
        }
        if (!anchors.configured) {
            return Result.failure(IllegalStateException("Hotwords verification keys not configured"))
        }

        val canonical = canonicalPayloadBytes(root)
        var verifiedAtLeastOne = false

        if (anchors.mldsa65PublicKeyB64.isNotBlank()) {
            val sigB64 =
                manifest.mldsa65Sig
                    ?: return Result.failure(SecurityException("Manifest missing ML-DSA-65 signature"))
            val pub =
                runCatching { Base64.getDecoder().decode(anchors.mldsa65PublicKeyB64.trim()) }.getOrNull()
                    ?: return Result.failure(SecurityException("Invalid ML-DSA-65 public key"))
            val sig =
                runCatching { Base64.getDecoder().decode(sigB64.trim()) }.getOrNull()
                    ?: return Result.failure(SecurityException("Invalid ML-DSA-65 signature encoding"))
            if (!MlDsa65Verifier.verify(pub, canonical, sig)) {
                return Result.failure(SecurityException("ML-DSA-65 signature verification failed"))
            }
            verifiedAtLeastOne = true
        }

        if (anchors.ed25519PublicKeyB64.isNotBlank() && isEd25519Available()) {
            val sigB64 =
                manifest.ed25519Sig
                    ?: return Result.failure(SecurityException("Manifest missing Ed25519 signature"))
            val pub =
                runCatching { Base64.getDecoder().decode(anchors.ed25519PublicKeyB64.trim()) }.getOrNull()
                    ?: return Result.failure(SecurityException("Invalid Ed25519 public key"))
            val sig =
                runCatching { Base64.getDecoder().decode(sigB64.trim()) }.getOrNull()
                    ?: return Result.failure(SecurityException("Invalid Ed25519 signature encoding"))
            if (!verifyEd25519(pub, canonical, sig)) {
                return Result.failure(SecurityException("Ed25519 signature verification failed"))
            }
            verifiedAtLeastOne = true
        }

        if (!verifiedAtLeastOne) {
            return Result.failure(SecurityException("No supported verification algorithm available"))
        }
        return Result.success(manifest)
    }

    /** Verifies both [manifestJsonBytes] and the downloaded gzipped dictionary [gzBytes]. */
    fun verifyDownload(
        manifestJsonBytes: ByteArray,
        gzBytes: ByteArray,
        anchors: TrustAnchors,
    ): VerifyResult {
        val manifest =
            parseAndVerifyManifest(manifestJsonBytes, anchors).getOrElse {
                return VerifyResult.Invalid(it.message ?: "Manifest verification failed")
            }
        if (gzBytes.size != manifest.gzSizeBytes) {
            return VerifyResult.Invalid("Downloaded size mismatch")
        }
        if (!sha256Hex(gzBytes).equals(manifest.gzSha256, ignoreCase = true)) {
            return VerifyResult.Invalid("Downloaded gzip SHA-256 mismatch")
        }
        val dictBytes =
            runCatching { gunzipBounded(gzBytes, MAX_DICT_BYTES) }.getOrElse {
                return VerifyResult.Invalid("Gzip decompression failed: ${it.message}")
            }
        if (!sha256Hex(dictBytes).equals(manifest.dictSha256, ignoreCase = true)) {
            return VerifyResult.Invalid("Dictionary SHA-256 mismatch")
        }
        val actualCount = countDictEntries(dictBytes)
        if (actualCount != manifest.entryCount) {
            return VerifyResult.Invalid("Dictionary entry count mismatch ($actualCount != ${manifest.entryCount})")
        }
        return VerifyResult.Valid(manifest, dictBytes)
    }

    /** Produces the exact compact sorted-key UTF-8 JSON signed by Python (`sort_keys=True, separators=(',',':')`). */
    internal fun canonicalPayloadBytes(root: JsonObject): ByteArray {
        val sb = StringBuilder()
        writeCanonicalObject(root, sb, skipTopLevelSigs = true)
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun writeCanonicalElement(
        el: JsonElement,
        sb: StringBuilder,
    ) {
        when (el) {
            is JsonObject -> writeCanonicalObject(el, sb, skipTopLevelSigs = false)
            is JsonArray -> {
                sb.append('[')
                el.forEachIndexed { idx, item ->
                    if (idx > 0) sb.append(',')
                    writeCanonicalElement(item, sb)
                }
                sb.append(']')
            }
            is JsonPrimitive -> sb.append(el.toString())
        }
    }

    private fun writeCanonicalObject(
        obj: JsonObject,
        sb: StringBuilder,
        skipTopLevelSigs: Boolean,
    ) {
        sb.append('{')
        val keys =
            obj.keys
                .filterNot { skipTopLevelSigs && (it == "mldsa65_sig" || it == "ed25519_sig") }
                .sorted()
        keys.forEachIndexed { idx, key ->
            if (idx > 0) sb.append(',')
            sb.append(JsonPrimitive(key).toString())
            sb.append(':')
            writeCanonicalElement(obj.getValue(key), sb)
        }
        sb.append('}')
    }

    private fun isEd25519Available(): Boolean =
        runCatching {
            KeyFactory.getInstance("Ed25519")
            Signature.getInstance("Ed25519")
            true
        }.getOrDefault(false)

    private fun verifyEd25519(
        rawPublicKey: ByteArray,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean {
        if (rawPublicKey.size != 32 || signature.size != 64) return false
        return runCatching {
            val spki = ByteArray(ED25519_SPKI_PREFIX.size + 32)
            ED25519_SPKI_PREFIX.copyInto(spki, 0)
            rawPublicKey.copyInto(spki, ED25519_SPKI_PREFIX.size)
            val key = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(spki))
            val sig = Signature.getInstance("Ed25519")
            sig.initVerify(key)
            sig.update(message)
            sig.verify(signature)
        }.getOrDefault(false)
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun gunzipBounded(
        gz: ByteArray,
        maxBytes: Int,
    ): ByteArray {
        GZIPInputStream(ByteArrayInputStream(gz)).use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) error("Decompressed dictionary exceeds $maxBytes bytes")
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}
