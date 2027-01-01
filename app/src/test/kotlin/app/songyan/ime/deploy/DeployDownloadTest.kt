package app.songyan.ime.deploy

import app.songyan.ime.deploy.net.DictionaryLinkFetcher
import app.songyan.ime.deploy.net.HttpResponse
import app.songyan.ime.deploy.net.HttpTransport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.UnknownHostException
import java.security.MessageDigest

/** The download request the engine feature screen uses: the file lands where the settings side picks it up. */
class DeployDownloadTest {
    private val storage = DeployFixtures.storage()

    private class Body(
        override val status: Int,
        private val text: String = "",
    ) : HttpResponse {
        override val location: String? = null
        override val contentLength: Long = text.length.toLong()
        override val body: InputStream = ByteArrayInputStream(text.toByteArray())

        override fun close() = Unit
    }

    private fun pipeline(transport: HttpTransport) =
        DeployPipeline(
            storage,
            DeployFixtures.coordinator(storage, DeployFixtures.FakeRunner(), DeployFixtures.assets()),
            SourceBuilder(DeployFixtures.assets()),
            fetcher = DictionaryLinkFetcher(transport, online = { true }),
        )

    private fun request(url: String = "https://example.com/m.gram") =
        DeployRequest("r1", DeployMode.DOWNLOAD_FILE, url = url)

    @Test
    fun theDownloadedFileIsLeftForTheSettingsSide() =
        runTest {
            val status = pipeline { Body(200, "model bytes") }.run(request())

            assertEquals(RequestState.SUCCEEDED, status.state)
            assertEquals("model bytes", storage.downloadFile("r1").readText())
        }

    @Test
    fun aSmallFileRequestRefusesALargerOne() =
        runTest {
            val status =
                pipeline { Body(200, "x".repeat(300)) }
                    .run(
                        DeployRequest(
                            "r1",
                            DeployMode.DOWNLOAD_FILE,
                            url = "https://example.com/h.json",
                            maxBytes = 256,
                        ),
                    )

            assertEquals("FILE_TOO_LARGE", status.problem)
            assertFalse(storage.downloadFile("r1").exists())
        }

    @Test
    fun aFailedDownloadLeavesNothingAndNamesTheReason() =
        runTest {
            val status = pipeline { throw UnknownHostException("example.com") }.run(request())

            assertEquals(RequestState.FAILED, status.state)
            assertEquals("DOWNLOAD_HOST", status.problem)
            assertFalse(storage.downloadFile("r1").exists())
        }

    @Test
    fun aServerErrorCarriesItsStatus() =
        runTest {
            val status = pipeline { Body(503) }.run(request())

            assertEquals("DOWNLOAD_SERVER", status.problem)
            assertEquals(listOf("503"), status.paths)
        }

    @Test
    fun aDroppedConnectionIsAPlainDownloadFailureAndCanBeRetried() =
        runTest {
            val status = pipeline { throw IOException("reset") }.run(request())

            assertEquals("DOWNLOAD_FAILED", status.problem)
            assertTrue(
                app.songyan.ime.content.DictionaryImportProblems.retryable(
                    app.songyan.ime.content.DictionaryImportProblemKind.DOWNLOAD_FAILED,
                ),
            )
        }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).toHexString()

    @Test
    fun aBatchDownloadVerifiesDigestsReportsAggregateProgressAndStagesIntoDownloadDir() =
        runTest {
            val license = "AGPL-3.0-only"
            val vocab = "vocab-bytes"
            val model = "acoustic-model-bytes"
            val routes =
                mapOf(
                    "https://example.com/LICENSE" to license,
                    "https://example.com/voice.syav" to vocab,
                    "https://example.com/mandarin.syad" to model,
                )
            val batch =
                listOf(
                    DownloadFileSpec("MODEL_LICENSE", "https://example.com/LICENSE", "", 65_536L),
                    DownloadFileSpec(
                        "voice.syav",
                        "https://example.com/voice.syav",
                        sha256(vocab),
                        vocab.length.toLong(),
                    ),
                    DownloadFileSpec(
                        "mandarin.syad",
                        "https://example.com/mandarin.syad",
                        sha256(model),
                        model.length.toLong(),
                    ),
                )
            val reports = mutableListOf<Pair<Long, Long?>>()
            val status =
                pipeline { uri -> Body(200, routes.getValue(uri.toString())) }
                    .run(
                        DeployRequest("batch1", DeployMode.DOWNLOAD_FILES, downloadFiles = batch),
                        progress = DownloadProgress { bytes, total -> reports += bytes to total },
                    )

            assertEquals(RequestState.SUCCEEDED, status.state)
            val dir = storage.downloadDir("batch1")
            assertEquals(license, File(dir, "MODEL_LICENSE").readText())
            assertEquals(vocab, File(dir, "voice.syav").readText())
            assertEquals(model, File(dir, "mandarin.syad").readText())

            val expectedActualTotal = (license.length + vocab.length + model.length).toLong()
            assertEquals(expectedActualTotal to expectedActualTotal, reports.last())
            assertTrue(
                "progress increases monotonically across files",
                reports.zipWithNext().all { (a, b) -> a.first <= b.first },
            )
        }

    @Test
    fun aBatchDownloadDeletesAllStagedFilesOnChecksumMismatchOrCancel() =
        runTest {
            val ok = "ok-content"
            val bad = "tampered-content"
            val routes =
                mapOf(
                    "https://example.com/a.bin" to ok,
                    "https://example.com/b.bin" to bad,
                )
            val batch =
                listOf(
                    DownloadFileSpec("a.bin", "https://example.com/a.bin", sha256(ok), ok.length.toLong()),
                    DownloadFileSpec("b.bin", "https://example.com/b.bin", sha256("expected"), bad.length.toLong()),
                )

            val failedStatus =
                pipeline { uri -> Body(200, routes.getValue(uri.toString())) }
                    .run(DeployRequest("batch-bad", DeployMode.DOWNLOAD_FILES, downloadFiles = batch))

            assertEquals(RequestState.FAILED, failedStatus.state)
            assertEquals("CHECKSUM_MISMATCH", failedStatus.problem)
            assertFalse("entire batch dir is removed on failure", storage.downloadDir("batch-bad").exists())

            var cancelAfterFirst = false
            val cancelledStatus =
                pipeline { uri ->
                    val body = routes.getValue(uri.toString())
                    if (uri.toString().endsWith("a.bin")) cancelAfterFirst = true
                    Body(200, body)
                }.run(
                    DeployRequest("batch-cancel", DeployMode.DOWNLOAD_FILES, downloadFiles = batch),
                    cancelled = { cancelAfterFirst },
                )

            assertEquals(RequestState.FAILED, cancelledStatus.state)
            assertEquals(DeployPipeline.CANCELLED, cancelledStatus.problem)
            assertFalse("entire batch dir is removed on cancel", storage.downloadDir("batch-cancel").exists())
        }
}
