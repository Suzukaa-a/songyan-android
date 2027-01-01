package app.songyan.ime.deploy.net

import app.songyan.ime.content.DictionaryImportProblemException
import app.songyan.ime.content.DictionaryImportProblemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DictionaryLinkFetcherTest {
    private val directory: File = Files.createTempDirectory("downloads").toFile()

    private class Response(
        override val status: Int,
        text: String = "",
        override val location: String? = null,
    ) : HttpResponse {
        override val contentLength: Long = text.length.toLong()
        override val body: InputStream = ByteArrayInputStream(text.toByteArray())

        override fun close() = Unit
    }

    private class Server(
        val routes: Map<String, HttpResponse>,
    ) : HttpTransport {
        val requested = CopyOnWriteArrayList<String>()

        override fun get(uri: URI): HttpResponse {
            requested += uri.toString()
            return routes[uri.toString()] ?: Response(404)
        }
    }

    private fun problemOf(block: () -> Unit): DictionaryImportProblemKind? =
        (runCatching(block).exceptionOrNull() as? DictionaryImportProblemException)?.kind

    @Test
    fun githubPageLinksPointAtTheRawFile() {
        assertEquals(
            URI("https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/base.dict.yaml"),
            DictionaryLinkFetcher.normalize("https://github.com/iDvel/rime-ice/blob/main/cn_dicts/base.dict.yaml"),
        )
        assertEquals(
            URI("https://example.com/a.dict.yaml"),
            DictionaryLinkFetcher.normalize(" https://example.com/a.dict.yaml "),
        )
        assertNull(DictionaryLinkFetcher.normalize("http://example.com/a.dict.yaml"))
        assertNull(DictionaryLinkFetcher.normalize("not a url"))
        assertNull(DictionaryLinkFetcher.normalize("https://"))
    }

    @Test
    fun importedTablesAreFetchedRelativeToTheLinkedFile() {
        val main = "---\nname: main\nimport_tables:\n  - extra\n...\n你好\tni hao\t1\n"
        val extra = "---\nname: extra\n...\n世界\tshi jie\t1\n"
        val server =
            Server(
                mapOf(
                    "https://raw.githubusercontent.com/o/r/main/dicts/main.dict.yaml" to Response(200, main),
                    "https://raw.githubusercontent.com/o/r/main/dicts/extra.dict.yaml" to Response(200, extra),
                ),
            )

        val files =
            DictionaryLinkFetcher(server).fetch("https://github.com/o/r/blob/main/dicts/main.dict.yaml", directory)

        assertEquals(listOf("main.dict.yaml", "extra.dict.yaml"), files.map { it.path })
        assertEquals(extra, files[1].file.readText())
    }

    @Test
    fun aRedirectToPlainHttpIsReportedAsInsecure() {
        val server =
            Server(mapOf("https://a.example/x.dict.yaml" to Response(302, location = "http://a.example/x.dict.yaml")))

        assertEquals(
            DictionaryImportProblemKind.INSECURE_REDIRECT,
            problemOf { DictionaryLinkFetcher(server).fetch("https://a.example/x.dict.yaml", directory) },
        )
    }

    @Test
    fun linksNotNamingADictionaryAreRefusedBeforeAnyRequest() {
        val server = Server(emptyMap())
        assertEquals(
            DictionaryImportProblemKind.UNSUPPORTED_URL_FILE,
            problemOf { DictionaryLinkFetcher(server).fetch("https://a.example/readme.md", directory) },
        )
        assertEquals(
            DictionaryImportProblemKind.UNSUPPORTED_URL,
            problemOf { DictionaryLinkFetcher(server).fetch("ftp://a.example/x.dict.yaml", directory) },
        )
        assertEquals(emptyList<String>(), server.requested)
    }

    @Test
    fun theWholeDownloadHasATimeLimitAndCanBeCancelled() {
        var now = 0L
        val slow =
            HttpTransport {
                now += 200_000
                Response(200, "---\nname: x\n...\n")
            }
        assertEquals(
            DictionaryImportProblemKind.DOWNLOAD_TIMEOUT,
            problemOf {
                DictionaryLinkFetcher(
                    slow,
                    totalTimeMs = 180_000,
                    clock = { now },
                ).fetch("https://a/x.dict.yaml", directory)
            },
        )
        assertEquals(
            DictionaryImportProblemKind.CANCELLED,
            problemOf { DictionaryLinkFetcher(slow).fetch("https://a/x.dict.yaml", directory) { true } },
        )
    }

    @Test
    fun tooManyRedirectsStop() {
        val loop = HttpTransport { Response(301, location = "https://a/x.dict.yaml") }
        assertEquals(
            DictionaryImportProblemKind.TOO_MANY_REDIRECTS,
            problemOf { DictionaryLinkFetcher(loop).fetch("https://a/x.dict.yaml", directory) },
        )
    }

    private fun failing(error: java.io.IOException) = HttpTransport { throw error }

    @Test
    fun anUnknownHostIsADomainProblemWhileOnlineAndANetworkProblemWhileOffline() {
        val unknown = failing(java.net.UnknownHostException("a.example"))
        assertEquals(
            DictionaryImportProblemKind.DOWNLOAD_HOST,
            problemOf {
                DictionaryLinkFetcher(
                    unknown,
                    online = { true },
                ).fetch("https://a.example/x.dict.yaml", directory)
            },
        )
        assertEquals(
            DictionaryImportProblemKind.DOWNLOAD_OFFLINE,
            problemOf {
                DictionaryLinkFetcher(
                    unknown,
                    online = { false },
                ).fetch("https://a.example/x.dict.yaml", directory)
            },
        )
    }

    @Test
    fun aRefusedConnectionOnlyBlamesTheNetworkWhenThereIsNone() {
        val refused = failing(java.net.ConnectException("refused"))
        assertEquals(
            DictionaryImportProblemKind.DOWNLOAD_OFFLINE,
            problemOf {
                DictionaryLinkFetcher(
                    refused,
                    online = { false },
                ).fetch("https://a.example/x.dict.yaml", directory)
            },
        )
        assertEquals(
            DictionaryImportProblemKind.DOWNLOAD_FAILED,
            problemOf {
                DictionaryLinkFetcher(
                    refused,
                    online = { true },
                ).fetch("https://a.example/x.dict.yaml", directory)
            },
        )
    }

    @Test
    fun serverErrorsCarryTheirStatusAndAMissingFileIsItsOwnProblem() {
        val server = Server(mapOf("https://a.example/x.dict.yaml" to Response(503)))
        val error =
            runCatching {
                DictionaryLinkFetcher(server).fetch("https://a.example/x.dict.yaml", directory)
            }.exceptionOrNull()
        assertEquals(DictionaryImportProblemKind.DOWNLOAD_SERVER, (error as DictionaryImportProblemException).kind)
        assertEquals("503", error.detail)
        assertEquals(
            DictionaryImportProblemKind.DOWNLOAD_NOT_FOUND,
            problemOf { DictionaryLinkFetcher(Server(emptyMap())).fetch("https://a.example/y.dict.yaml", directory) },
        )
    }

    @Test
    fun aSingleFileIsDownloadedWithinItsLimit() {
        val server = Server(mapOf("https://a.example/model.gram" to Response(200, "0123456789")))
        val target = File(directory, "out/model.bin")
        val size = DictionaryLinkFetcher(server).fetchFile("https://a.example/model.gram", target, maxBytes = 100)
        assertEquals(10L, size)
        assertEquals("0123456789", target.readText())
    }

    @Test
    fun aModelFileReportsWhatArrivedAndGetsMoreThanTheDictionaryTimeLimit() {
        // A 400 MB model on a slow connection takes far longer than a dictionary may.
        var now = 0L
        val slow =
            HttpTransport {
                now += 300_000
                Response(200, "0123456789")
            }
        val reports = mutableListOf<Pair<Long, Long?>>()
        val size =
            DictionaryLinkFetcher(slow, totalTimeMs = 180_000, clock = { now })
                .fetchFile("https://a.example/model.gram", File(directory, "m.bin"), maxBytes = 100) { bytes, total ->
                    reports += bytes to total
                }
        assertEquals(10L, size)
        assertEquals(10L to 10L, reports.last())
    }

    @Test
    fun aFileOverItsLimitIsRefusedNotTruncated() {
        val server = Server(mapOf("https://a.example/model.gram" to Response(200, "0123456789")))
        val target = File(directory, "model.bin")
        assertEquals(
            DictionaryImportProblemKind.FILE_TOO_LARGE,
            problemOf { DictionaryLinkFetcher(server).fetchFile("https://a.example/model.gram", target, maxBytes = 5) },
        )
    }

    @Test
    fun aSingleFileLinkMustBeHttpsAndNeedsNoDictionaryName() {
        val server = Server(emptyMap())
        assertEquals(
            DictionaryImportProblemKind.UNSUPPORTED_URL,
            problemOf {
                DictionaryLinkFetcher(server).fetchFile("http://a.example/m.gram", File(directory, "x"), maxBytes = 5)
            },
        )
        assertEquals(emptyList<String>(), server.requested)
    }

    @Test
    fun aMissingSingleFileIsReportedAsMissing() {
        assertEquals(
            DictionaryImportProblemKind.DOWNLOAD_NOT_FOUND,
            problemOf {
                DictionaryLinkFetcher(Server(emptyMap())).fetchFile("https://a.example/m.gram", File(directory, "x"), 5)
            },
        )
    }

    @Test
    fun aGithubRepositoryAddressBecomesItsZipOnCodeload() {
        fun archive(url: String) = DictionaryLinkFetcher.normalizeArchive(url)?.toString()

        assertEquals(
            "https://codeload.github.com/iDvel/rime-ice/zip/HEAD",
            archive("https://github.com/iDvel/rime-ice"),
        )
        assertEquals(
            "https://codeload.github.com/iDvel/rime-ice/zip/HEAD",
            archive(" https://www.github.com/iDvel/rime-ice.git "),
        )
        assertEquals(
            "https://codeload.github.com/o/r/zip/feature/x",
            archive("https://github.com/o/r/tree/feature/x"),
        )
        // Release assets and every other host are downloaded as given.
        val release = "https://github.com/amzxyz/rime-wanxiang/releases/download/v18.1.3/rime-wanxiang-base.zip"
        assertEquals(release, archive(release))
        assertEquals("https://example.com/pkg.zip?x=1", archive("https://example.com/pkg.zip?x=1"))
    }

    @Test
    fun aSchemeLinkMustBeHttpsWithoutCredentials() {
        assertNull(DictionaryLinkFetcher.normalizeArchive("http://example.com/pkg.zip"))
        assertNull(DictionaryLinkFetcher.normalizeArchive("https://user:secret@example.com/pkg.zip"))
        assertNull(DictionaryLinkFetcher.normalizeArchive("https://"))
        assertNull(DictionaryLinkFetcher.normalizeArchive("ftp://example.com/pkg.zip"))
    }

    @Test
    fun anArchiveMustStartLikeAZipAndStaysWithinItsSize() {
        val zip = Response(200, "PK\u0003\u0004 archive bytes")
        val target = File(directory, "package.zip")
        assertEquals(
            zip.contentLength,
            DictionaryLinkFetcher(Server(mapOf("https://a.example/p.zip" to zip)))
                .fetchArchive("https://a.example/p.zip", target, maxBytes = 1000),
        )

        val page = File(directory, "page.zip")
        assertEquals(
            DictionaryImportProblemKind.NOT_ZIP,
            problemOf {
                DictionaryLinkFetcher(Server(mapOf("https://a.example/p.zip" to Response(200, "<html>"))))
                    .fetchArchive("https://a.example/p.zip", page, maxBytes = 1000)
            },
        )
        assertEquals("a refused download leaves no file", false, page.exists())

        assertEquals(
            DictionaryImportProblemKind.FILE_TOO_LARGE,
            problemOf {
                DictionaryLinkFetcher(Server(mapOf("https://a.example/p.zip" to Response(200, "PK0123456789"))))
                    .fetchArchive("https://a.example/p.zip", File(directory, "big.zip"), maxBytes = 5)
            },
        )
    }

    @Test
    fun anArchiveDownloadAllowsMoreTimeThanADictionary() {
        var calls = 0
        val server = Server(mapOf("https://a.example/p.zip" to Response(200, "PK ok")))
        // The deadline is set at time 0; every later check happens 10 minutes in. A dictionary
        // download (3 minutes) would have timed out by then.
        val fetcher = DictionaryLinkFetcher(server, clock = { if (calls++ == 0) 0L else 10 * 60_000L })

        assertEquals(5L, fetcher.fetchArchive("https://a.example/p.zip", File(directory, "p.zip"), maxBytes = 100))
    }

    /** Serves [content], cutting the body of each answer after the next entry of [cuts] bytes. */
    private class FlakyServer(
        private val content: String,
        private val cuts: ArrayDeque<Int>,
        private val etags: ArrayDeque<String?> = ArrayDeque(),
        private val resumable: Boolean = true,
    ) : HttpTransport {
        val offsets = mutableListOf<Long>()
        private var etag: String? = "\"v1\""

        override fun get(uri: URI): HttpResponse = get(uri, null)

        override fun get(
            uri: URI,
            resume: ResumePoint?,
        ): HttpResponse {
            offsets += resume?.offset ?: 0
            if (etags.isNotEmpty()) etag = etags.removeFirst()
            val from = resume?.takeIf { resumable && it.etag == etag }?.offset?.toInt() ?: 0
            val rest = content.substring(from)
            val sent = cuts.removeFirstOrNull()?.let { rest.take(it) } ?: rest
            val version = etag
            return object : HttpResponse {
                override val status = if (from > 0) 206 else 200
                override val location: String? = null
                override val contentLength = rest.length.toLong()
                override val etag = version
                override val body: InputStream =
                    object : ByteArrayInputStream(sent.toByteArray()) {
                        override fun read(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ): Int {
                            val count = super.read(b, off, len)
                            if (count < 0 && sent.length < rest.length) throw IOException("connection reset")
                            return count
                        }
                    }

                override fun close() = Unit
            }
        }
    }

    private fun fetchFile(
        server: HttpTransport,
        target: File = File(directory, "model.bin"),
        cancelled: () -> Boolean = { false },
        pause: (Long) -> Unit = {},
    ): Long = DictionaryLinkFetcher(server, pause = pause).fetchFile(MODEL, target, 1000, cancelled)

    @Test
    fun aBrokenModelDownloadContinuesWhereItStopped() {
        val target = File(directory, "model.bin")
        val server = FlakyServer("0123456789", ArrayDeque(listOf(4, 3)))

        assertEquals(10L, fetchFile(server, target))

        assertEquals("0123456789", target.readText())
        assertEquals(listOf(0L, 4L, 7L), server.offsets)
    }

    @Test
    fun aFileThatChangedMeanwhileStartsOver() {
        val target = File(directory, "model.bin")
        val changed = FlakyServer("0123456789", ArrayDeque(listOf(4)), ArrayDeque(listOf("\"v1\"", "\"v2\"")))
        assertEquals(10L, fetchFile(changed, target))
        assertEquals("0123456789", target.readText())

        val noRanges = FlakyServer("0123456789", ArrayDeque(listOf(4)), resumable = false)
        assertEquals(10L, fetchFile(noRanges, target))
        assertEquals("0123456789", target.readText())
    }

    @Test
    fun aBrokenDownloadGivesUpWithoutProgressOrAVersionAndStopsOnCancel() {
        val dead = FlakyServer("0123456789", ArrayDeque(listOf(4) + List(20) { 0 }))
        assertEquals(DictionaryImportProblemKind.DOWNLOAD_FAILED, problemOf { fetchFile(dead) })
        assertEquals("one attempt and five retries", 6, dead.offsets.size)

        val unversioned = FlakyServer("0123456789", ArrayDeque(listOf(4)), ArrayDeque(listOf<String?>(null)))
        assertEquals(DictionaryImportProblemKind.DOWNLOAD_FAILED, problemOf { fetchFile(unversioned) })
        assertEquals(1, unversioned.offsets.size)

        var stop = false
        val waiting = FlakyServer("0123456789", ArrayDeque(listOf(4)))
        assertEquals(
            DictionaryImportProblemKind.CANCELLED,
            problemOf { fetchFile(waiting, cancelled = { stop }, pause = { stop = true }) },
        )
        assertEquals(1, waiting.offsets.size)
    }

    @Test
    fun aSlowModelDownloadOnlyTimesOutWhenNothingArrives() {
        var now = 0L
        val slow =
            HttpTransport {
                object : HttpResponse {
                    override val status = 200
                    override val location: String? = null
                    override val contentLength = 10L
                    override val body: InputStream =
                        object : InputStream() {
                            private var left = 10

                            override fun read(): Int = throw UnsupportedOperationException()

                            override fun read(
                                b: ByteArray,
                                off: Int,
                                len: Int,
                            ): Int {
                                now += 600
                                if (left == 0) return -1
                                left--
                                b[off] = 'x'.code.toByte()
                                return 1
                            }
                        }

                    override fun close() = Unit
                }
            }
        val fetcher = DictionaryLinkFetcher(slow, archiveTotalTimeMs = 1_000, clock = { now })
        assertEquals(10L, fetcher.fetchFile(MODEL, File(directory, "slow.bin"), 1000))
    }

    @Test
    fun importedTablesDownloadConcurrentlyUpToFourInDeterministicDiscoveryOrder() {
        val deps = (0 until 8).map { "t$it" }
        val rootBody =
            buildString {
                append("---\nname: root\nimport_tables:\n")
                deps.forEach { append("  - $it\n") }
                append("...\n你好\tni hao\t1\n")
            }
        val bodies = linkedMapOf("https://a.example/dicts/root.dict.yaml" to rootBody)
        for (dep in deps) {
            val nested =
                when (dep) {
                    "t0" -> "import_tables:\n  - nested_a\n"
                    "t1" -> "import_tables:\n  - nested_b\n"
                    else -> ""
                }
            bodies["https://a.example/dicts/$dep.dict.yaml"] = "---\nname: $dep\n$nested...\n词\tci\t1\n"
        }
        bodies["https://a.example/dicts/nested_a.dict.yaml"] = "---\nname: nested_a\n...\n甲\tjia\t1\n"
        bodies["https://a.example/dicts/nested_b.dict.yaml"] = "---\nname: nested_b\n...\n乙\tyi\t1\n"

        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val fourStarted = CountDownLatch(4)
        val transport =
            HttpTransport { uri ->
                val url = uri.toString()
                if (!url.endsWith("root.dict.yaml")) {
                    val active = inFlight.incrementAndGet()
                    maxInFlight.accumulateAndGet(active, ::maxOf)
                    fourStarted.countDown()
                    fourStarted.await(5, TimeUnit.SECONDS)
                    // Earlier tables sleep longer so completion order differs from discovery order.
                    if (url.endsWith("t0.dict.yaml") || url.endsWith("t1.dict.yaml")) {
                        Thread.sleep(50)
                    } else {
                        Thread.sleep(10)
                    }
                }
                val text = bodies[url] ?: return@HttpTransport Response(404)
                object : HttpResponse {
                    override val status: Int = 200
                    override val location: String? = null
                    override val contentLength: Long = text.toByteArray().size.toLong()
                    override val body: InputStream = ByteArrayInputStream(text.toByteArray())

                    override fun close() {
                        if (!url.endsWith("root.dict.yaml")) inFlight.decrementAndGet()
                    }
                }
            }

        val files = DictionaryLinkFetcher(transport).fetch("https://a.example/dicts/root.dict.yaml", directory)

        assertEquals("must download up to 4 dependencies concurrently", 4, maxInFlight.get())
        assertEquals(
            listOf(
                "root.dict.yaml",
                "t0.dict.yaml",
                "t1.dict.yaml",
                "t2.dict.yaml",
                "t3.dict.yaml",
                "t4.dict.yaml",
                "t5.dict.yaml",
                "t6.dict.yaml",
                "t7.dict.yaml",
                "nested_a.dict.yaml",
                "nested_b.dict.yaml",
            ),
            files.map { it.path },
        )
    }

    @Test
    fun concurrentDictionaryFetchesEnforceMaxFileCountAndMaxByteCountAtomically() {
        val tooManyRoot =
            buildString {
                append("---\nname: root\nimport_tables:\n")
                for (i in 0 until 128) append("  - t$i\n")
                append("...\n")
            }
        val manyServer = Server(mapOf("https://a.example/root.dict.yaml" to Response(200, tooManyRoot)))
        assertEquals(
            DictionaryImportProblemKind.TOO_MANY_FILES,
            problemOf { DictionaryLinkFetcher(manyServer).fetch("https://a.example/root.dict.yaml", directory) },
        )

        val bigRoot = "---\nname: root\nimport_tables:\n  - a\n  - b\n  - c\n  - d\n...\n"
        val twentyMiB = 20L * 1024 * 1024
        val bigTransport =
            HttpTransport { uri ->
                if (uri.toString().endsWith("root.dict.yaml")) {
                    Response(200, bigRoot)
                } else {
                    // Announce unknown length (-1) and stream 20 MiB per file so 4 * 20 MiB > 64 MiB shared cap.
                    object : HttpResponse {
                        override val status: Int = 200
                        override val location: String? = null
                        override val contentLength: Long = -1L
                        override val body: InputStream =
                            object : InputStream() {
                                private var remaining = twentyMiB

                                override fun read(): Int = throw UnsupportedOperationException()

                                override fun read(
                                    b: ByteArray,
                                    off: Int,
                                    len: Int,
                                ): Int {
                                    if (remaining <= 0L) return -1
                                    val n = minOf(len.toLong(), remaining).toInt()
                                    remaining -= n
                                    return n
                                }
                            }

                        override fun close() = Unit
                    }
                }
            }
        assertEquals(
            DictionaryImportProblemKind.FILE_TOO_LARGE,
            problemOf {
                DictionaryLinkFetcher(bigTransport).fetch(
                    "https://a.example/root.dict.yaml",
                    Files.createTempDirectory("big-dict").toFile(),
                )
            },
        )
    }

    @Test
    fun failingDependencyCancelsSiblingDictionaryDownloads() {
        val root = "---\nname: root\nimport_tables:\n  - bad\n  - slow\n...\n"
        val bothStarted = CountDownLatch(2)
        val slowCompleted = AtomicBoolean(false)
        val transport =
            HttpTransport { uri ->
                val url = uri.toString()
                when {
                    url.endsWith("root.dict.yaml") -> Response(200, root)
                    url.endsWith("bad.dict.yaml") -> {
                        bothStarted.countDown()
                        bothStarted.await(5, TimeUnit.SECONDS)
                        Response(503)
                    }
                    else -> {
                        bothStarted.countDown()
                        bothStarted.await(5, TimeUnit.SECONDS)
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
                                            slowCompleted.set(true)
                                            return -1
                                        }
                                        Thread.sleep(25)
                                        chunks++
                                        return minOf(len, 1024)
                                    }
                                }

                            override fun close() = Unit
                        }
                    }
                }
            }

        assertEquals(
            DictionaryImportProblemKind.DOWNLOAD_SERVER,
            problemOf {
                DictionaryLinkFetcher(transport).fetch(
                    "https://a.example/root.dict.yaml",
                    Files.createTempDirectory("cancel-dict").toFile(),
                )
            },
        )
        assertFalse("sibling download should be cancelled early", slowCompleted.get())
    }

    private companion object {
        const val MODEL = "https://a.example/model.bin"
    }
}
