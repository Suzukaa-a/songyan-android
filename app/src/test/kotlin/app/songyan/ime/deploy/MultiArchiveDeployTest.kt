package app.songyan.ime.deploy

import app.songyan.ime.deploy.net.DictionaryLinkFetcher
import app.songyan.ime.deploy.net.HttpResponse
import app.songyan.ime.deploy.net.HttpTransport
import app.songyan.ime.storage.GenerationPublisher
import app.songyan.ime.storage.SourceCatalog
import app.songyan.ime.storage.SourceScheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * A recommended entry is assembled from several pinned archives. Every archive is downloaded and
 * must match the digest its catalogue entry names: a different byte installs nothing, and a package
 * that ends up incomplete or cancelled leaves the scheme the keyboard uses as it was.
 */
class MultiArchiveDeployTest {
    private val storage = DeployFixtures.storage()
    private val runner = DeployFixtures.FakeRunner()
    private val publisher = GenerationPublisher(storage)
    private val catalog = SourceCatalog(storage)

    private val asked = CopyOnWriteArrayList<URI>()
    private val served = linkedMapOf<String, ByteArray>()

    private class Reply(
        private val bytes: ByteArray,
    ) : HttpResponse {
        override val status: Int = 200
        override val location: String? = null
        override val contentLength: Long = bytes.size.toLong()
        override val body: InputStream = ByteArrayInputStream(bytes)

        override fun close() = Unit
    }

    private val transport =
        HttpTransport { uri ->
            asked += uri
            Reply(served.getValue(uri.toString()))
        }

    private val pipeline =
        DeployPipeline(
            storage,
            DeployFixtures.coordinator(storage, runner, DeployFixtures.assets()),
            SourceBuilder(DeployFixtures.assets()),
            fetcher = DictionaryLinkFetcher(transport),
        )

    @Test
    fun pinnedArchivesAreDownloadedVerifiedAndMergedIntoOneScheme() =
        runTest {
            servePackage()

            val status = pipeline.run(request("r1"))

            assertEquals(status.problem, RequestState.SUCCEEDED, status.state)
            val id = status.sourceId!!
            val manifest = catalog.read(id)!!
            assertEquals(listOf(SourceScheme("bopomofo_tw", "注音")), manifest.schemes)
            assertEquals("the entry archive is the package link", MAIN_URL, manifest.origin)
            assertEquals(setOf(MAIN_URL, DEPENDENCY_URL), asked.map { it.toString() }.toSet())
            val dictionary = File(storage.sourceDir(id), "terra_pinyin.dict.yaml")
            assertTrue("the dependency dictionary is part of the package", dictionary.isFile)
            val config = File(storage.sourceDir(id), "default.yaml").readText()
            assertTrue("the advertised input method is enabled: " + config, config.contains("schema: bopomofo_tw"))
            assertFalse("a dependency schema is not offered", config.contains("schema: terra_pinyin"))
            assertEquals(id, publisher.readActive()!!.sourceId)
            assertFalse(storage.incomingDir("r1").exists())
        }

    @Test
    fun allPinnedDownloadsShareOneArchiveBudget() =
        runTest {
            servePackage()
            pipeline.run(request("r1"))
            val active = publisher.readActive()!!
            val limited =
                DeployPipeline(
                    storage,
                    DeployFixtures.coordinator(storage, runner, DeployFixtures.assets()),
                    SourceBuilder(DeployFixtures.assets()),
                    fetcher = DictionaryLinkFetcher(transport),
                    schemeArchiveBytes = maxOf(mainZip().size, dependencyZip().size).toLong() + 1,
                )

            val status = limited.run(request("r2"))

            assertEquals(RequestState.FAILED, status.state)
            assertEquals("FILE_TOO_LARGE", status.problem)
            assertEquals(active.generation, publisher.readActive()!!.generation)
            assertFalse(storage.incomingDir("r2").exists())
        }

    @Test
    fun anArchiveWhoseDigestDiffersInstallsNothingAndKeepsTheCurrentScheme() =
        runTest {
            servePackage()
            pipeline.run(request("r1"))
            val active = publisher.readActive()!!
            val sources = catalog.list().map { it.sourceId }
            val calls = runner.calls

            val tampered = dependencyFiles(dictionary = TAMPERED_DICTIONARY)
            served[DEPENDENCY_URL] = zip(DEPENDENCY_WRAPPER, tampered)
            // The catalogue still names the archives it pinned, not what the server now sends.
            val status = pipeline.run(request("r2", listOf(mainZip(), dependencyZip())))

            assertEquals(RequestState.FAILED, status.state)
            assertEquals("CHECKSUM_MISMATCH", status.problem)
            assertEquals("the keyboard keeps its generation", active.generation, publisher.readActive()!!.generation)
            assertEquals("nothing was stored", sources, catalog.list().map { it.sourceId })
            assertEquals("nothing was deployed", calls, runner.calls)
            assertFalse(storage.incomingDir("r2").exists())
        }

    @Test
    fun anIncompletePackageIsRefusedAndLeavesTheCurrentSchemeUntouched() =
        runTest {
            servePackage()
            pipeline.run(request("r1"))
            val active = publisher.readActive()!!
            val calls = runner.calls

            val incomplete = zip(DEPENDENCY_WRAPPER, dependencyFiles(dictionary = null))
            served[DEPENDENCY_URL] = incomplete
            val status = pipeline.run(request("r2", listOf(mainZip(), incomplete)))

            assertEquals(RequestState.FAILED, status.state)
            assertEquals("MISSING_DEPENDENCY", status.problem)
            assertEquals(listOf("terra_pinyin.dict.yaml"), status.paths)
            assertEquals(active.generation, publisher.readActive()!!.generation)
            assertEquals(calls, runner.calls)
        }

    @Test
    fun cancellingBetweenArchivesLeavesTheCurrentSchemeUntouched() =
        runTest {
            servePackage()
            pipeline.run(request("r1"))
            val active = publisher.readActive()!!
            val calls = asked.size
            val sources = catalog.list().map { it.sourceId }

            val status = pipeline.run(request("r2"), cancelled = { asked.size > calls })

            assertEquals(RequestState.FAILED, status.state)
            assertEquals(DeployPipeline.CANCELLED, status.problem)
            assertEquals(active.generation, publisher.readActive()!!.generation)
            assertEquals(sources, catalog.list().map { it.sourceId })
            assertFalse(storage.incomingDir("r2").exists())
        }

    @Test
    fun progressCountsEveryArchiveAsOneDownload() =
        runTest {
            servePackage()
            val seen = mutableListOf<Pair<Long, Long?>>()

            pipeline.run(request("r1"), progress = { bytes, total -> seen += bytes to total })

            val total = expectedBytes()
            assertTrue("progress was reported", seen.isNotEmpty())
            assertEquals(total to total, seen.last())
            val advance = seen.map { it.first }.zipWithNext()
            assertTrue("progress never goes backwards", advance.all { (a, b) -> b >= a })
        }

    @Test
    fun rollingReleaseReportsFinishedProgressEvenWhenActualSizeDiffersFromCatalogueEstimate() =
        runTest {
            val archive = zip(MAIN_WRAPPER, dependencyFiles(DICTIONARY))
            served[MAIN_URL] = archive
            val actualSize = archive.size.toLong()
            val seen = mutableListOf<Pair<Long, Long?>>()

            // Both smaller and larger catalogue estimates must still finish with bytes == total.
            for (estimate in listOf(actualSize - 100L, actualSize + 500L)) {
                seen.clear()
                val req =
                    DeployRequest(
                        "r-$estimate",
                        DeployMode.IMPORT_SCHEME_URL,
                        archives = listOf(PinnedArchive(MAIN_URL, "", estimate)),
                    )
                val status = pipeline.run(req, progress = { bytes, total -> seen += bytes to total })

                assertEquals(status.problem, RequestState.SUCCEEDED, status.state)
                assertEquals(
                    "final progress must mark the download finished using actual bytes",
                    actualSize to actualSize,
                    seen.last(),
                )
            }
        }

    @Test
    fun theRequestCarriesItsPinnedArchivesAndAdvertisedSchemasThroughStringExtras() {
        val archives =
            listOf(
                PinnedArchive(MAIN_URL, sha256(mainZip()), mainZip().size.toLong()),
                PinnedArchive(DEPENDENCY_URL, sha256(dependencyZip()), dependencyZip().size.toLong()),
            )
        val extras =
            mapOf(
                DeployContract.EXTRA_ARCHIVES to DeployRequest.archiveExtra(archives),
                DeployContract.EXTRA_SCHEMA_IDS to "bopomofo_tw",
            )

        val request =
            DeployRequest.from(
                requestId = "r1",
                mode = DeployMode.IMPORT_SCHEME_URL.wireName,
                force = false,
                stringExtra = { extras[it] },
            )

        assertEquals(archives, request!!.archives)
        assertEquals(listOf("bopomofo_tw"), request.advertisedSchemas)
    }

    @Test
    fun aMalformedArchiveEntryMakesTheRequestUnreadable() {
        val malformed = MAIN_URL + "\tnot-a-digest\t100"

        assertNull(
            DeployRequest.from(
                requestId = "r1",
                mode = DeployMode.IMPORT_SCHEME_URL.wireName,
                force = false,
                stringExtra = { if (it == DeployContract.EXTRA_ARCHIVES) malformed else null },
            ),
        )
    }

    @Test
    fun pinnedArchivesDownloadConcurrentlyUpToFourAndPreserveEntryOrder() =
        runTest {
            val archiveBytes = linkedMapOf<String, ByteArray>()
            val pinned = mutableListOf<PinnedArchive>()
            val main = mainZip()
            archiveBytes[MAIN_URL] = main
            pinned += PinnedArchive(MAIN_URL, sha256(main), main.size.toLong())

            val dep = dependencyZip()
            archiveBytes[DEPENDENCY_URL] = dep
            pinned += PinnedArchive(DEPENDENCY_URL, sha256(dep), dep.size.toLong())

            for (i in 2 until 7) {
                val url = "https://codeload.github.com/rime/extra-$i/zip/000000000000000000000000000000000000000$i"
                val extra = zip("extra-$i", mapOf("README_$i.txt" to "extra $i\n"))
                archiveBytes[url] = extra
                pinned += PinnedArchive(url, sha256(extra), extra.size.toLong())
            }

            val inFlight = AtomicInteger(0)
            val maxInFlight = AtomicInteger(0)
            val fourStarted = CountDownLatch(4)
            val concurrentTransport =
                HttpTransport { uri ->
                    val active = inFlight.incrementAndGet()
                    maxInFlight.accumulateAndGet(active, ::maxOf)
                    fourStarted.countDown()
                    fourStarted.await(5, TimeUnit.SECONDS)
                    // Make the entry archive finish last to verify output ordering does not depend on completion order.
                    if (uri.toString() == MAIN_URL) Thread.sleep(60) else Thread.sleep(15)
                    val bytes = archiveBytes.getValue(uri.toString())
                    object : HttpResponse {
                        override val status: Int = 200
                        override val location: String? = null
                        override val contentLength: Long = bytes.size.toLong()
                        override val body: InputStream = ByteArrayInputStream(bytes)

                        override fun close() {
                            inFlight.decrementAndGet()
                        }
                    }
                }

            val concurrentPipeline =
                DeployPipeline(
                    storage,
                    DeployFixtures.coordinator(storage, runner, DeployFixtures.assets()),
                    SourceBuilder(DeployFixtures.assets()),
                    fetcher = DictionaryLinkFetcher(concurrentTransport),
                )
            val seenProgress = CopyOnWriteArrayList<Pair<Long, Long?>>()
            val req =
                DeployRequest(
                    "r-concurrent",
                    DeployMode.IMPORT_SCHEME_URL,
                    archives = pinned,
                    advertisedSchemas = listOf("bopomofo_tw"),
                )

            val status = concurrentPipeline.run(req, progress = { bytes, total -> seenProgress += bytes to total })

            assertEquals(status.problem, RequestState.SUCCEEDED, status.state)
            assertEquals("must execute 4 downloads concurrently", 4, maxInFlight.get())
            val manifest = catalog.read(status.sourceId!!)!!
            assertEquals("entry archive must remain index 0", MAIN_URL, manifest.origin)
            val expectedTotal = archiveBytes.values.sumOf { it.size.toLong() }
            assertEquals(expectedTotal to expectedTotal, seenProgress.last())
            assertTrue(
                "progress must be monotonic",
                seenProgress.map { it.first }.zipWithNext().all { (a, b) -> b >= a },
            )
        }

    @Test
    fun failingPinnedArchiveCancelsSiblingDownloadsAndCleansPartialFiles() =
        runTest {
            val main = mainZip()
            val dep = dependencyZip()
            val bothStarted = CountDownLatch(2)
            val slowFinishedFullStream = AtomicBoolean(false)
            val slowTransport =
                HttpTransport { uri ->
                    bothStarted.countDown()
                    bothStarted.await(5, TimeUnit.SECONDS)
                    if (uri.toString() == MAIN_URL) {
                        // Return tampered bytes so checksum verification fails immediately.
                        Reply(zip(MAIN_WRAPPER, mapOf("tampered.txt" to "bad")))
                    } else {
                        // Stream slowly so sibling cancellation interrupts before completion.
                        object : HttpResponse {
                            override val status: Int = 200
                            override val location: String? = null
                            override val contentLength: Long = 100L * 1024
                            override val body: InputStream =
                                object : InputStream() {
                                    private var chunks = 0

                                    override fun read(): Int = throw UnsupportedOperationException()

                                    override fun read(
                                        b: ByteArray,
                                        off: Int,
                                        len: Int,
                                    ): Int {
                                        if (chunks >= 100) {
                                            slowFinishedFullStream.set(true)
                                            return -1
                                        }
                                        Thread.sleep(25)
                                        b[off] = 'P'.code.toByte()
                                        if (len > 1) b[off + 1] = 'K'.code.toByte()
                                        chunks++
                                        return minOf(len, 1024)
                                    }
                                }

                            override fun close() = Unit
                        }
                    }
                }
            val fastFailPipeline =
                DeployPipeline(
                    storage,
                    DeployFixtures.coordinator(storage, runner, DeployFixtures.assets()),
                    SourceBuilder(DeployFixtures.assets()),
                    fetcher = DictionaryLinkFetcher(slowTransport),
                )

            val status = fastFailPipeline.run(request("r-fail", listOf(main, dep)))

            assertEquals(RequestState.FAILED, status.state)
            assertEquals("CHECKSUM_MISMATCH", status.problem)
            assertFalse("sibling download should have been cancelled early", slowFinishedFullStream.get())
            assertFalse(storage.incomingDir("r-fail").exists())
        }

    /** A request that pins exactly the archives [expected], while the server may serve other ones. */
    private fun request(
        id: String,
        expected: List<ByteArray> = listOf(mainZip(), dependencyZip()),
    ): DeployRequest =
        DeployRequest(
            id,
            DeployMode.IMPORT_SCHEME_URL,
            archives =
                listOf(
                    PinnedArchive(MAIN_URL, sha256(expected[0]), expected[0].size.toLong()),
                    PinnedArchive(DEPENDENCY_URL, sha256(expected[1]), expected[1].size.toLong()),
                ),
            advertisedSchemas = listOf("bopomofo_tw"),
        )

    private fun expectedBytes(): Long = mainZip().size.toLong() + dependencyZip().size.toLong()

    private fun servePackage() {
        served[MAIN_URL] = mainZip()
        served[DEPENDENCY_URL] = dependencyZip()
    }

    private fun mainZip(): ByteArray =
        zip(
            MAIN_WRAPPER,
            linkedMapOf(
                "bopomofo_tw.schema.yaml" to
                    "schema:\n  schema_id: bopomofo_tw\n  name: 注音\ntranslator:\n  dictionary: terra_pinyin\n",
                "LICENSE" to "LGPL-3.0\n",
            ),
        )

    private fun dependencyZip(): ByteArray = zip(DEPENDENCY_WRAPPER, dependencyFiles(DICTIONARY))

    private fun dependencyFiles(dictionary: String?): Map<String, String> =
        linkedMapOf(
            "terra_pinyin.schema.yaml" to
                "schema:\n  schema_id: terra_pinyin\n  name: 地球拼音\ntranslator:\n  dictionary: terra_pinyin\n",
            "LICENSE" to "LGPL-3.0\n",
        ) + (dictionary?.let { mapOf("terra_pinyin.dict.yaml" to it) } ?: emptyMap())

    private fun zip(
        wrapper: String,
        files: Map<String, String>,
    ): ByteArray = DeployFixtures.zipBytes(files, wrapper)

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    private companion object {
        const val MAIN_URL =
            "https://codeload.github.com/rime/rime-bopomofo/zip/6085c9a38a4a728047862b33d67eee18aa86f3b9"
        const val DEPENDENCY_URL =
            "https://codeload.github.com/rime/rime-terra-pinyin/zip/723e51bc266cf9464530c1ddedb856aa18e3da34"
        const val MAIN_WRAPPER = "rime-bopomofo-6085c9a38a4a728047862b33d67eee18aa86f3b9"
        const val DEPENDENCY_WRAPPER = "rime-terra-pinyin-723e51bc266cf9464530c1ddedb856aa18e3da34"
        const val DICTIONARY = "---\nname: terra_pinyin\nversion: \"1\"\nsort: by_weight\n...\n你\tni\t1\n"
        const val TAMPERED_DICTIONARY =
            "---\nname: terra_pinyin\nversion: \"1\"\nsort: by_weight\n...\n我\two\t2\n"
    }
}
