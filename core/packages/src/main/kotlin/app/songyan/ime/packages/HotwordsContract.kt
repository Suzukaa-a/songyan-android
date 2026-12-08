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
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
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
    const val EN_DICT_RELATIVE_PATH = "dicts/songyan_en_hotwords.dict.yaml"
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
     * Pinned hybrid post-quantum trust anchors (`ML-DSA-65` + `Ed25519`) for Songyan Pinyin's
     * rolling hotwords release.
     */
    val defaultTrustAnchors: TrustAnchors =
        TrustAnchors(
            mldsa65PublicKeyB64 =
                "WMLYsdDe18XQtb4k9waRi0p64ZHrJ5oJyN0tNe9d5Ac+oLiHIhLZc7xyIWFYU54tXbiaUGtApH1CXXKkSRHb8YuDWBF6" +
                    "Dv645aa5izQQU4pWTavhXcxoKohb2fcjNybizdaHX/BVoRBHF0pizVLwNrm9p6lGdN22BcgkicOPj2n1K9i+U6UhNFRM" +
                    "3CMyV98OQnFUGmTq1VyUcGi3ZM4Hy878UXZ06j7ecXijpUN60i6iOaPy2ICppTW8wxLa3SV3l/rTCLHGn7cUzuw4AQyS" +
                    "PoLxb5voeVkTuXOEDlYgUBSEv3RbSBGGtrTx2t4E+biXehACKdmVDgvW9FE42u2nNuTuAwdmuGlgUFgFK4wV5f/EX6Ki" +
                    "/D6Op2u7H6yYAkXcGLBClNKN2+V506XTeccyC3nTyCO71uhKHSuPSdXuGruSmNdxRwvINeNjDtaSE1Fkt9/FsLRibxq0" +
                    "uBTHQqNye1m75Rxsks58Iy+u0fIc8J2YO4Uot+LGLrGcKIXoL1VkveGGzeYPif0RLxFtbHTfkRsBj3EWsTU6k9cT53Tc" +
                    "49HLl9SUrfGQt9YkewYHEmFNM/cnM/ta+DhKscxhYJl2w4+eGVZ7od9t5nEKlVuLxKxOQlhzrmVDWCu+rluf1lz0vXJC" +
                    "7EJdG5DJmrgeOmFMI91FUPQcvvqGYZraxSpIOrT6SIiY/2ONWR6a9eLhMCTHyHr/D1sc/7kMmT/q1kcFPn5ebzGRmeRD" +
                    "Ft0boxWpui46FbjqZ/OnwFs8VKsXBvZByEuAFq5y5b9t6NpIvRgawM7MGx4rpaOl3i6CkbEeD5XDSKS4SuAhhOTzzTAE" +
                    "6NvM3hjO1Nwqrn9SzOTai0BaBuuAE2T9y4WYDsHL2KKfztdZGbxNshAmldAF4V1Pd2Bv867FyLifo9t+07Zmzo1+C17Y" +
                    "IVX2xkaPa6m6yXjZDCV4A2mrcOfTgkshn4tRN9xW9/mEkQHyc/p6gp0QzXekhWJNBv0Z6iRHvAOP9LS5am7UjiYkkQIc" +
                    "ZAq7FklSCpaybb7yPrg76gpK/l6d10QEuYiO8g7nGTNBKlqBQky2rnwVhfsLu1S8jI8ZjintMWaKVAxYXQobjgMZYyIk" +
                    "OyGSYeBvcm82NoB/k1A5Sl7U+9FUVP1wNcAZZ2VQ7bLApHvJTB0DvD/lMNTq9nDDarafeLz71wAybC3ekHfR5RxMtok6" +
                    "OP236g9BrfrJV8fdQqLjx/8cqQr2vTkjDp9f9+QBDdYSimREVSawCa9xF6ktDCSz4OhDeuqDH2DV4nXxCOb2x5XEsyAG" +
                    "y57kbVkKJAqa8Bs1PklSXGxYmstOWcajSa09OyhD8P4I4i1UtNdSRQwxxwy2tPckq977pfoPPdGTt8uFGsjhdpBH7ZJG" +
                    "ureuley0GSz7oKcLw/+9qSDIS0sBgcyoyHYoC4dALI4ZELlfqZybfGA97hVBTMSDp4rXnaxwtWYnx12K8zVgeBToLsQ2" +
                    "jqv+e/c/UFD9nHhSy8vGUDrsMZf8l1gjw1u+qNo16s8QviXQE1NlnLnPz/Kn1Z4LZY/lzQO3Bj8LQ7kAEsyoaRBC/BbQ" +
                    "aoaoONZMAsH7P91rOFlnR0d0yamrFNCJzfv8ECFkudcM8Y5mJuQvkhUTk0B31kCByun/gHLQn0N1ArvmzvKlG4oFML+p" +
                    "VKG+ou4LOtBTxm+kwTG72hJxPpgPVuQzH89/u7pI/N8dau1jcXjp0l8ykCRQuuBf6C0meXR6OSJ1tFyjzIUtLkr5cbDm" +
                    "FKAdtRn8igMbps6kY4ILnrzIoR101mh7dC242+R6wlvlrviyBl+6uTE/iNBUPjrcka+rR3cUVMJkTyb+OdkEXS3BPGp1" +
                    "ckmObI5lUC1h5GSun8KndC+s/GhPN9FR498Vv1zDFVcJUOe2MGqvIuVT2V6XJ3A+pJe4Vbst+WAzAJrZw18Am9MF/suz" +
                    "FAyPJcqbRsNGLfvFL8KOzOlOVEe85z7jwZr6P01PqP+C/SqJVYucC6So9lZlUeIz9SPkjs9M5iE4Y5dDex8891wbHQ5b" +
                    "zq4PHZp4VyVI0VhFvJJGPTV1w0IQeZi8mHmQPwkhk+YT0TfFjuFzR37nT9AMCsAmSINuzIkDowrVYWYJ4O1KYJccLg48" +
                    "vdokOLtnJvNFLmjKjxs77BplzQJBprbDZ6qugi7br3p+4pENNOYHTGtXKMmvr8e9dy2BHWPDwglaICZaNqF+P3RiKBdV" +
                    "Y17G+suLxt14+0Q1lYCZZUGui2TXuvw+1L5c8YqaLfvvFZqLhgQJEnwRe2xHvpD6s2M8oIL0KGxn6FYs8/gEGp+Xinuk" +
                    "zuH3eYZgn8BhO075CPAKx8rmE7bbJnPDkX0eZsVmJvYI7qtC721k1r7HEMQ2EhnjWVxSe6GcxdahxQhVCeGPplQ/EVP9" +
                    "YVe+PSsU6caNMaXoW6TCZzB4v6j0fQvKnX+NctkObSBd1wdSJi8wLM9KJnBrMgJY7UC2N2IBXVBdnm9i4+bu39VBAkBT" +
                    "S7eHDWnpef+GqQFUP+kWFBsotkbnKp1YKqLyGO4nudua2WP6ka6Ngslp8hwelpathFT7VHZzm0y7yREQeS1uftUVKVDn" +
                    "ODMg8xPtHcYgVHxKJM8XNKhqdTQ=",
            ed25519PublicKeyB64 = "SkPTLUJ39SEPZ9lV5XjKsDplZAqlL5NDDjGWtd1tmoA=",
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
        @SerialName("en_file") val enFile: String? = null,
        @SerialName("en_entry_count") val enEntryCount: Int? = null,
        @SerialName("en_dict_sha256") val enDictSha256: String? = null,
        @SerialName("en_gz_sha256") val enGzSha256: String? = null,
        @SerialName("en_gz_size_bytes") val enGzSizeBytes: Int? = null,
        @SerialName("min_scheme_version") val minSchemeVersion: String = "1.0.0",
        @SerialName("sig_algs") val sigAlgs: List<String> = emptyList(),
        @SerialName("mldsa65_sig") val mldsa65Sig: String? = null,
        @SerialName("ed25519_sig") val ed25519Sig: String? = null,
    ) {
        val totalEntryCount: Int get() = entryCount + (enEntryCount ?: 0)
    }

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
            val enDictBytes: ByteArray? = null,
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

    /** Valid 0-entry English hotwords dictionary stub written when the user disables hotwords. */
    fun emptyEnStubDict(versionDate: String = "disabled"): ByteArray =
        """
        # Rime dictionary
        # encoding: utf-8
        # Songyan Pinyin English hotwords disabled by user.
        ---
        name: dicts/songyan_en_hotwords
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

    /** Parses a strict ISO-8601 timestamp with offset (`updated_at`) for rollback/downgrade protection. */
    fun parseUpdatedAt(value: String): Instant? =
        runCatching { OffsetDateTime.parse(value.trim()).toInstant() }.getOrNull()

    /** What to do with a signature-verified manifest. */
    enum class FetchDecision {
        /** The stored dictionaries are the ones the manifest names. */
        UP_TO_DATE,

        /** The manifest names other files but is not strictly newer than the floor. */
        ROLLBACK,
        DOWNLOAD,
    }

    /**
     * Decides whether [manifest] replaces the stored dictionaries. [storedZhSha] and [storedEnSha] are the
     * hashes the state records and [cached] says whether usable copies of them still exist. A manifest naming
     * other files must be strictly newer than [floor]; the same files are fetched again when the cache is gone,
     * at any date. A manifest without English means the English dictionary is empty, so it matches only the
     * empty English stub.
     */
    fun fetchDecision(
        manifest: Manifest,
        storedZhSha: String?,
        storedEnSha: String?,
        cached: Boolean,
        floor: Instant?,
    ): FetchDecision {
        val expectedEn = manifest.enDictSha256 ?: sha256Hex(emptyEnStubDict())
        if (storedZhSha.equals(manifest.dictSha256, ignoreCase = true) &&
            storedEnSha.equals(expectedEn, ignoreCase = true)
        ) {
            return if (cached) FetchDecision.UP_TO_DATE else FetchDecision.DOWNLOAD
        }
        val incoming = parseUpdatedAt(manifest.updatedAt) ?: return FetchDecision.ROLLBACK
        if (floor != null && !incoming.isAfter(floor)) return FetchDecision.ROLLBACK
        return FetchDecision.DOWNLOAD
    }

    /**
     * The date a dictionary's header carries (`version: "2026-12-08"` or an ISO-8601 time), read from its
     * first bytes; null for the disabled stub or a file without one.
     */
    fun versionDate(dictHeader: ByteArray): Instant? {
        val text = String(dictHeader, 0, minOf(dictHeader.size, 4096), Charsets.UTF_8)
        for (line in text.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed == "...") break
            if (!trimmed.startsWith("version:")) continue
            val value = trimmed.removePrefix("version:").trim().trim('"', '\'', ' ')
            return parseUpdatedAt(value)
                ?: runCatching { LocalDate.parse(value).atStartOfDay().toInstant(ZoneOffset.UTC) }.getOrNull()
        }
        return null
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
        // Decode the same tree the signature is checked over, so signed and parsed values cannot differ.
        val manifest =
            runCatching { json.decodeFromJsonElement(Manifest.serializer(), root) }.getOrNull()
                ?: return Result.failure(IllegalArgumentException("Manifest missing required fields"))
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
        validateManifestFields(manifest)?.let { return Result.failure(it) }
        return Result.success(manifest)
    }

    private fun validateManifestFields(manifest: Manifest): IllegalArgumentException? {
        if (manifest.schemaVersion != 1 || manifest.id != "songyan_hotwords") {
            return IllegalArgumentException("Unsupported manifest version or id")
        }
        if (parseUpdatedAt(manifest.updatedAt) == null) {
            return IllegalArgumentException("Invalid manifest updated_at timestamp")
        }
        if (manifest.gzSizeBytes <= 0 || manifest.gzSizeBytes > MAX_GZ_BYTES || manifest.entryCount < 0) {
            return IllegalArgumentException("Invalid manifest bounds")
        }
        if (!isSafePayloadFilename(manifest.file)) {
            return IllegalArgumentException("Unsafe manifest file name")
        }
        if (manifest.enFile != null) {
            val ef = manifest.enFile
            if (!isSafePayloadFilename(ef)) {
                return IllegalArgumentException("Unsafe manifest en_file name")
            }
            val enGzSize = manifest.enGzSizeBytes
            val enCount = manifest.enEntryCount
            if (enGzSize == null || enGzSize <= 0 || enGzSize > MAX_GZ_BYTES || enCount == null || enCount < 0) {
                return IllegalArgumentException("Invalid manifest English bounds")
            }
            if (manifest.enDictSha256.isNullOrBlank() || manifest.enGzSha256.isNullOrBlank()) {
                return IllegalArgumentException("Missing manifest English checksums")
            }
        }
        return null
    }

    /** Verifies [manifestJsonBytes], the primary gzipped dictionary [gzBytes], and optional [enGzBytes]. */
    fun verifyDownload(
        manifestJsonBytes: ByteArray,
        gzBytes: ByteArray,
        anchors: TrustAnchors,
        enGzBytes: ByteArray? = null,
    ): VerifyResult {
        val manifest =
            parseAndVerifyManifest(manifestJsonBytes, anchors).getOrElse {
                return VerifyResult.Invalid(it.message ?: "Manifest verification failed")
            }
        return verifyPayload(manifest, gzBytes, enGzBytes)
    }

    /** Verifies the payloads against an already signature-verified [manifest] (no signature work). */
    fun verifyPayload(
        manifest: Manifest,
        gzBytes: ByteArray,
        enGzBytes: ByteArray? = null,
    ): VerifyResult {
        val dictBytes =
            verifySingleBlob(
                gzBytes = gzBytes,
                expectedGzSize = manifest.gzSizeBytes,
                expectedGzSha256 = manifest.gzSha256,
                expectedDictSha256 = manifest.dictSha256,
                expectedEntryCount = manifest.entryCount,
                label = "zh",
            ).getOrElse { return VerifyResult.Invalid(it.message ?: "Dictionary verification failed") }

        val enDictBytes =
            if (manifest.enFile != null) {
                val rawEnGz =
                    enGzBytes
                        ?: return VerifyResult.Invalid("Missing English hotwords payload declared by manifest")
                verifySingleBlob(
                    gzBytes = rawEnGz,
                    expectedGzSize = manifest.enGzSizeBytes!!,
                    expectedGzSha256 = manifest.enGzSha256!!,
                    expectedDictSha256 = manifest.enDictSha256!!,
                    expectedEntryCount = manifest.enEntryCount!!,
                    label = "en",
                ).getOrElse { return VerifyResult.Invalid(it.message ?: "English dictionary verification failed") }
            } else {
                null
            }
        return VerifyResult.Valid(manifest, dictBytes, enDictBytes)
    }

    private fun verifySingleBlob(
        gzBytes: ByteArray,
        expectedGzSize: Int,
        expectedGzSha256: String,
        expectedDictSha256: String,
        expectedEntryCount: Int,
        label: String,
    ): Result<ByteArray> {
        if (gzBytes.size != expectedGzSize) {
            return Result.failure(IllegalArgumentException("[$label] Downloaded size mismatch"))
        }
        if (!sha256Hex(gzBytes).equals(expectedGzSha256, ignoreCase = true)) {
            return Result.failure(SecurityException("[$label] Downloaded gzip SHA-256 mismatch"))
        }
        val dictBytes =
            runCatching { gunzipBounded(gzBytes, MAX_DICT_BYTES) }.getOrElse {
                return Result.failure(IllegalArgumentException("[$label] Gzip decompression failed: ${it.message}"))
            }
        if (!sha256Hex(dictBytes).equals(expectedDictSha256, ignoreCase = true)) {
            return Result.failure(SecurityException("[$label] Dictionary SHA-256 mismatch"))
        }
        val actualCount = countDictEntries(dictBytes)
        if (actualCount != expectedEntryCount) {
            return Result.failure(
                IllegalArgumentException(
                    "[$label] Dictionary entry count mismatch ($actualCount != $expectedEntryCount)",
                ),
            )
        }
        return Result.success(dictBytes)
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

    private fun isSafePayloadFilename(name: String): Boolean {
        if (name.isEmpty() || name.startsWith(".") || name.contains("..")) return false
        return name.all { c -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '.' || c == '_' || c == '-' }
    }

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
