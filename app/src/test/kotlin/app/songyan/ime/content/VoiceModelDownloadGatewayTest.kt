package app.songyan.ime.content

import app.songyan.ime.deploy.DeployContract
import app.songyan.ime.deploy.DeployFixtures
import app.songyan.ime.deploy.DeployMode
import app.songyan.ime.deploy.DeployPipeline
import app.songyan.ime.deploy.DeployRequest
import app.songyan.ime.deploy.DownloadProgress
import app.songyan.ime.deploy.SourceBuilder
import app.songyan.ime.deploy.net.DictionaryLinkFetcher
import app.songyan.ime.deploy.net.HttpResponse
import app.songyan.ime.deploy.net.HttpTransport
import app.songyan.ime.settings.state.TransferProgress
import app.songyan.ime.settings.state.VoiceDownloadException
import app.songyan.ime.voice.VoiceModel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest

/**
 * End-to-end JVM regression test for [VoiceModelDownloadGatewayImpl] backed by the real
 * [DeployPipeline] and [DictionaryLinkFetcher].
 */
class VoiceModelDownloadGatewayTest {
    private val baseUrl = "https://example.com/voice/"

    private class BytesResponse(
        private val bytes: ByteArray,
        override val status: Int = 200,
    ) : HttpResponse {
        override val location: String? = null
        override val contentLength: Long = bytes.size.toLong()
        override val body: InputStream = ByteArrayInputStream(bytes)

        override fun close() = Unit
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    /**
     * Simulates Intent serialization across the IPC boundary so the test exercises the exact wire
     * encoding/decoding of [DeployRequest] as well.
     */
    private fun roundTripWire(request: DeployRequest): DeployRequest {
        val extras = HashMap<String, String>()
        request.sourceId?.let { extras[DeployContract.EXTRA_SOURCE_ID] = it }
        request.url?.let { extras[DeployContract.EXTRA_URL] = it }
        request.maxBytes?.let { extras[DeployContract.EXTRA_MAX_BYTES] = it.toString() }
        if (request.archives.isNotEmpty()) {
            extras[DeployContract.EXTRA_ARCHIVES] = DeployRequest.archiveExtra(request.archives)
        }
        if (request.downloadFiles.isNotEmpty()) {
            extras[DeployContract.EXTRA_DOWNLOAD_FILES] = DeployRequest.downloadFilesExtra(request.downloadFiles)
        }
        return requireNotNull(
            DeployRequest.from(
                requestId = request.requestId,
                mode = request.mode.wireName,
                force = request.force,
                stringExtra = extras::get,
            ),
        )
    }

    @Test
    fun fullVoiceModelInstallUsesTwoDeployRequestsAndZeroPostDownloadReads() =
        runTest {
            val storage = DeployFixtures.storage()
            val installRoot = Files.createTempDirectory("voice-install").toFile()
            val licenseBytes = "AGPL-3.0-only license text".toByteArray()
            val vocabBytes = ByteArray(16 * 1024) { (it % 251).toByte() }
            val postBytes =
                byteArrayOf(83, 89, 80, 84, 2, 0, 0, 0) + ByteArray(64 * 1024) { ((it * 7) % 251).toByte() }
            val acousticBytes = ByteArray(256 * 1024) { ((it * 13) % 251).toByte() }

            val manifestJson =
                """
                {
                  "format_version": 1,
                  "files": {
                    "mandarin.syad": {"bytes": ${acousticBytes.size}, "sha256": "${sha256(acousticBytes)}"},
                    "voice.sypost": {"bytes": ${postBytes.size}, "sha256": "${sha256(postBytes)}"},
                    "voice.syav": {"bytes": ${vocabBytes.size}, "sha256": "${sha256(vocabBytes)}"}
                  }
                }
                """.trimIndent().toByteArray()

            val routes =
                mapOf(
                    baseUrl + "manifest.json" to manifestJson,
                    baseUrl + "LICENSE" to licenseBytes,
                    baseUrl + "voice.syav" to vocabBytes,
                    baseUrl + "voice.sypost" to postBytes,
                    baseUrl + "mandarin.syad" to acousticBytes,
                )

            val transport = HttpTransport { uri -> BytesResponse(routes.getValue(uri.toString())) }
            val pipeline =
                DeployPipeline(
                    storage,
                    DeployFixtures.coordinator(storage, DeployFixtures.FakeRunner(), DeployFixtures.assets()),
                    SourceBuilder(DeployFixtures.assets()),
                    fetcher = DictionaryLinkFetcher(transport),
                )

            val issuedRequests = mutableListOf<DeployRequest>()
            val gateway =
                VoiceModelDownloadGatewayImpl(
                    storage = storage,
                    baseUrl = baseUrl,
                    awaitDeploy = { request, onProgress ->
                        val decoded = roundTripWire(request)
                        issuedRequests += decoded
                        val status =
                            pipeline.run(
                                decoded,
                                progress =
                                    DownloadProgress { bytes, total ->
                                        onProgress(TransferProgress(bytes, total))
                                    },
                            )
                        // Strip read permission from staged model files right after :deploy writes them:
                        // Files.move() and File.length() succeed without read permission, while any
                        // post-download re-read (such as UserOverrides.sha256) would fail immediately.
                        if (decoded.mode == DeployMode.DOWNLOAD_FILES) {
                            val dir = storage.downloadDir(decoded.requestId)
                            for (name in listOf("voice.syav", "voice.sypost", "mandarin.syad")) {
                                val path = File(dir, name).toPath()
                                if (Files.exists(path)) {
                                    Files.setPosixFilePermissions(path, setOf(PosixFilePermission.OWNER_WRITE))
                                }
                            }
                        }
                        DeployWait.Finished(status)
                    },
                    detached = { block -> block() },
                    cancelDeploy = {},
                    installDirectory = { populate ->
                        populate(installRoot)
                        VoiceModel(hasPolish = File(installRoot, "voice.sypost").isFile)
                    },
                    storageErrorMessage = { "storage needed: $it" },
                    problemMessage = { problem, _ -> problem.name },
                )

            val progressUpdates = mutableListOf<TransferProgress>()
            var installedCallback: VoiceModel? = null
            val model =
                gateway.download(
                    onInstalled = { installedCallback = it },
                    onProgress = { progressUpdates += it },
                )

            assertTrue(model.hasPolish)
            assertEquals(model, installedCallback)

            // Regression check: exactly 2 :deploy requests instead of 5.
            assertEquals(2, issuedRequests.size)
            assertEquals(DeployMode.DOWNLOAD_FILE, issuedRequests[0].mode)
            assertEquals(baseUrl + "manifest.json", issuedRequests[0].url)
            assertEquals(DeployMode.DOWNLOAD_FILES, issuedRequests[1].mode)
            assertEquals(
                listOf("MODEL_LICENSE", "voice.syav", "voice.sypost", "mandarin.syad"),
                issuedRequests[1].downloadFiles.map { it.name },
            )

            // Restore read permission in installRoot to verify installed file contents.
            for (name in listOf("voice.syav", "voice.sypost", "mandarin.syad")) {
                Files.setPosixFilePermissions(
                    File(installRoot, name).toPath(),
                    setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                )
            }
            assertArrayEquals(licenseBytes, File(installRoot, "MODEL_LICENSE").readBytes())
            assertArrayEquals(vocabBytes, File(installRoot, "voice.syav").readBytes())
            assertArrayEquals(postBytes, File(installRoot, "voice.sypost").readBytes())
            assertArrayEquals(acousticBytes, File(installRoot, "mandarin.syad").readBytes())
            assertTrue(File(installRoot, "NOTICE").isFile)

            // Batch staging directory is deleted after move.
            assertFalse(storage.downloadDir(issuedRequests[1].requestId).exists())
            assertTrue("progress was reported", progressUpdates.isNotEmpty())
            val expectedModelTotal = (vocabBytes.size + postBytes.size + acousticBytes.size).toLong()
            assertEquals(TransferProgress(expectedModelTotal, expectedModelTotal), progressUpdates.last())
        }

    @Test
    fun tamperedModelFileFailsWithChecksumMismatchAndLeavesNoStagedFiles() =
        runTest {
            val storage = DeployFixtures.storage()
            val installRoot = Files.createTempDirectory("voice-install-bad").toFile()
            val licenseBytes = "AGPL-3.0-only".toByteArray()
            val vocabBytes = "vocab".toByteArray()
            val acousticBytes = "acoustic".toByteArray()
            val tamperedAcoustic = "TAMPERED".toByteArray()

            val manifestJson =
                """
                {
                  "format_version": 1,
                  "files": {
                    "mandarin.syad": {"bytes": ${acousticBytes.size}, "sha256": "${sha256(acousticBytes)}"},
                    "voice.syav": {"bytes": ${vocabBytes.size}, "sha256": "${sha256(vocabBytes)}"}
                  }
                }
                """.trimIndent().toByteArray()

            val routes =
                mapOf(
                    baseUrl + "manifest.json" to manifestJson,
                    baseUrl + "LICENSE" to licenseBytes,
                    baseUrl + "voice.syav" to vocabBytes,
                    baseUrl + "mandarin.syad" to tamperedAcoustic,
                )

            val transport = HttpTransport { uri -> BytesResponse(routes.getValue(uri.toString())) }
            val pipeline =
                DeployPipeline(
                    storage,
                    DeployFixtures.coordinator(storage, DeployFixtures.FakeRunner(), DeployFixtures.assets()),
                    SourceBuilder(DeployFixtures.assets()),
                    fetcher = DictionaryLinkFetcher(transport),
                )

            val issuedRequests = mutableListOf<DeployRequest>()
            val gateway =
                VoiceModelDownloadGatewayImpl(
                    storage = storage,
                    baseUrl = baseUrl,
                    awaitDeploy = { request, onProgress ->
                        val decoded = roundTripWire(request)
                        issuedRequests += decoded
                        val status =
                            pipeline.run(
                                decoded,
                                progress =
                                    DownloadProgress { bytes, total ->
                                        onProgress(TransferProgress(bytes, total))
                                    },
                            )
                        DeployWait.Finished(status)
                    },
                    detached = { block -> block() },
                    cancelDeploy = {},
                    installDirectory = { populate ->
                        populate(installRoot)
                        VoiceModel(hasPolish = false)
                    },
                    storageErrorMessage = { "storage needed: $it" },
                    problemMessage = { problem, _ -> problem.name },
                )

            val error =
                runCatching { gateway.download(onInstalled = {}, onProgress = {}) }.exceptionOrNull()
            assertNotNull(error)
            assertTrue(error is VoiceDownloadException)
            assertEquals(2, issuedRequests.size)
            assertFalse(storage.downloadDir(issuedRequests[1].requestId).exists())
            assertTrue("nothing was installed", installRoot.list().orEmpty().isEmpty())
        }
}
