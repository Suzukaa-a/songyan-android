package app.songyan.ime.deploy

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.songyan.ime.packages.HotwordsContract
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies hybrid hotwords manifest signature checking on the real Android runtime, where JCA
 * `KeyFactory.getInstance("Ed25519")` resolves to `AndroidKeyStore` and rejects software public keys.
 */
@RunWith(AndroidJUnit4::class)
class HotwordsVerifyDeviceTest {
    private val edPubB64 = "Cq3SCNnVhnMSxm7+4CONQmLfsvUXIP46M3LuzXVVXho="
    private val edSigB64 =
        "DBcmwzE3rnD5vfSxGqLpfvDaD8OQQJevPFjoPC4AtjVol6Kpoe9jzlQN+Fh0aKhJPhXD9r/ojtJ4DHpelMMiCQ=="

    @Test
    fun ed25519ManifestVerifiesAndRejectsTamperingOnAndroidRuntime() {
        val manifest =
            (
                """{"schema_version": 1, "id": "songyan_hotwords", "file": "songyan_hotwords.dict.yaml.gz", """ +
                    """"updated_at": "2026-12-08T00:00:00Z", "entry_count": 1, """ +
                    """"dict_sha256": "c03c050b17aa5cfa5ecf0a26b1af4dc6dd7d94f97b643b61527c5fb97e707fa0", """ +
                    """"gz_sha256": "c7bbbb311287374d2f2ffecb2563f5a196e3d8f1139d97c82388b64a7d6f8f29", """ +
                    """"gz_size_bytes": 307, "min_scheme_version": "1.0.0", "sig_algs": ["ML-DSA-65", "Ed25519"], """ +
                    """"ed25519_sig": "$edSigB64"}"""
            ).toByteArray(Charsets.UTF_8)
        val anchors = HotwordsContract.TrustAnchors(mldsa65PublicKeyB64 = "", ed25519PublicKeyB64 = edPubB64)

        val valid = HotwordsContract.parseAndVerifyManifest(manifest, anchors)
        assertTrue("Valid Ed25519 manifest must pass on Android: ${valid.exceptionOrNull()}", valid.isSuccess)

        val tampered = manifest.toString(Charsets.UTF_8).replace("\"entry_count\": 1", "\"entry_count\": 2")
        val invalid = HotwordsContract.parseAndVerifyManifest(tampered.toByteArray(Charsets.UTF_8), anchors)
        assertTrue("Tampered Ed25519 manifest must fail on Android", invalid.isFailure)
    }
}
