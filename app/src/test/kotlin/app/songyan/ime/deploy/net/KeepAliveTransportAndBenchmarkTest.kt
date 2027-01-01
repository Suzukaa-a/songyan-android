package app.songyan.ime.deploy.net

import app.songyan.ime.deploy.DeployFixtures
import app.songyan.ime.deploy.DeployMode
import app.songyan.ime.deploy.DeployPipeline
import app.songyan.ime.deploy.DeployRequest
import app.songyan.ime.deploy.PinnedArchive
import app.songyan.ime.deploy.RequestState
import app.songyan.ime.deploy.SourceBuilder
import app.songyan.ime.packages.HotwordsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream

/**
 * Verifies real TCP keep-alive socket reuse, clean abort disconnection, and measurable loopback
 * wall-clock speedups for multi-archive scheme downloads, 16-file dictionary trees, and 2-file
 * hotword syncs.
 */
class KeepAliveTransportAndBenchmarkTest {
    private data class RouteResponse(
        val status: Int,
        val body: ByteArray = ByteArray(0),
        val headers: Map<String, String> = emptyMap(),
    )

    /** Minimal HTTP/1.1 keep-alive loopback server that counts accepted TCP connections. */
    private class LoopbackHttpServer(
        private val keepAlive: Boolean = true,
        private val handshakeDelayMs: Long = 0L,
        private val requestDelayMs: Long = 0L,
        private val handler: (path: String) -> RouteResponse,
    ) : Closeable {
        private val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        private val executor = Executors.newCachedThreadPool()
        private val running = AtomicBoolean(true)
        val acceptedConnections = AtomicInteger(0)
        val requestCount = AtomicInteger(0)
        val port: Int get() = server.localPort

        init {
            executor.execute {
                while (running.get()) {
                    val socket =
                        try {
                            server.accept()
                        } catch (_: IOException) {
                            break
                        }
                    acceptedConnections.incrementAndGet()
                    executor.execute { handleConnection(socket) }
                }
            }
        }

        private fun handleConnection(socket: Socket) {
            socket.use { sock ->
                sock.soTimeout = 5_000
                if (handshakeDelayMs > 0L) Thread.sleep(handshakeDelayMs)
                val input = BufferedInputStream(sock.getInputStream())
                val output = BufferedOutputStream(sock.getOutputStream())
                while (running.get()) {
                    val requestLine = readLine(input) ?: break
                    if (requestLine.isEmpty()) continue
                    val parts = requestLine.split(' ')
                    if (parts.size < 2) break
                    val path = parts[1]
                    var clientClose = false
                    while (true) {
                        val header = readLine(input) ?: return
                        if (header.isEmpty()) break
                        if (header.startsWith("Connection:", ignoreCase = true) &&
                            header.contains("close", ignoreCase = true)
                        ) {
                            clientClose = true
                        }
                    }
                    requestCount.incrementAndGet()
                    if (requestDelayMs > 0L) Thread.sleep(requestDelayMs)
                    val resp = handler(path)
                    val closeAfter = !keepAlive || clientClose
                    val statusText =
                        when (resp.status) {
                            200 -> "OK"
                            302 -> "Found"
                            304 -> "Not Modified"
                            404 -> "Not Found"
                            else -> "Status"
                        }
                    val headerBlock =
                        buildString {
                            append("HTTP/1.1 ${resp.status} $statusText\r\n")
                            if (resp.status != 304) {
                                append("Content-Length: ${resp.body.size}\r\n")
                            }
                            append("Connection: ${if (closeAfter) "close" else "keep-alive"}\r\n")
                            for ((k, v) in resp.headers) {
                                append("$k: $v\r\n")
                            }
                            append("\r\n")
                        }
                    try {
                        output.write(headerBlock.toByteArray(Charsets.ISO_8859_1))
                        if (resp.status != 304 && resp.body.isNotEmpty()) {
                            output.write(resp.body)
                        }
                        output.flush()
                    } catch (_: IOException) {
                        break
                    }
                    if (closeAfter) break
                }
            }
        }

        private fun readLine(input: BufferedInputStream): String? {
            val out = ByteArrayOutputStream()
            while (true) {
                val b =
                    try {
                        input.read()
                    } catch (_: IOException) {
                        return null
                    }
                if (b < 0) return if (out.size() == 0) null else out.toString("ISO-8859-1")
                if (b == '\n'.code) {
                    val bytes = out.toByteArray()
                    val hasCr = bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()
                    val len = if (hasCr) bytes.size - 1 else bytes.size
                    return String(bytes, 0, len, Charsets.ISO_8859_1)
                }
                out.write(b)
            }
        }

        override fun close() {
            running.set(false)
            runCatching { server.close() }
            executor.shutdownNow()
        }
    }

    private fun loopbackAdapter(
        port: Int,
        delegate: HttpTransport,
    ): HttpTransport =
        object : HttpTransport {
            override fun get(uri: URI): HttpResponse = get(uri, null)

            override fun get(
                uri: URI,
                resume: ResumePoint?,
            ): HttpResponse =
                delegate.get(URI("http", null, "127.0.0.1", port, uri.rawPath, uri.rawQuery, null), resume)
        }

    @Test
    fun urlConnectionTransportReusesTcpConnectionAcrossConsecutiveRequestsAndRedirects() {
        LoopbackHttpServer { path ->
            when (path) {
                "/redir" -> RouteResponse(302, "redirecting".toByteArray(), mapOf("Location" to "/target"))
                "/missing" -> RouteResponse(404, "not found".toByteArray())
                else -> RouteResponse(200, "hello:$path".toByteArray())
            }
        }.use { server ->
            val transport = UrlConnectionTransport()
            val base = "http://127.0.0.1:${server.port}"

            // 200 OK -> fully read and close
            transport.get(URI("$base/one")).use { resp ->
                assertEquals(200, resp.status)
                assertEquals("hello:/one", resp.body.readBytes().toString(Charsets.UTF_8))
            }
            // 302 redirect -> closed without opening body (drained cleanly)
            transport.get(URI("$base/redir")).use { resp ->
                assertEquals(302, resp.status)
                assertEquals("/target", resp.location)
            }
            // 404 error -> closed without opening body (error stream drained cleanly)
            transport.get(URI("$base/missing")).use { resp ->
                assertEquals(404, resp.status)
            }
            // Subsequent 200 OK -> reuses the exact same pooled TCP socket
            transport.get(URI("$base/two")).use { resp ->
                assertEquals(200, resp.status)
                assertEquals("hello:/two", resp.body.readBytes().toString(Charsets.UTF_8))
            }

            assertEquals(4, server.requestCount.get())
            assertEquals("all 4 consecutive requests must reuse 1 TCP socket", 1, server.acceptedConnections.get())
        }
    }

    @Test
    fun urlConnectionTransportDisconnectsCleanlyWhenTransferAborts() {
        val largeBody = ByteArray(256 * 1024) { 'a'.code.toByte() }
        LoopbackHttpServer { path ->
            if (path == "/large") {
                RouteResponse(200, largeBody)
            } else {
                RouteResponse(200, "ok".toByteArray())
            }
        }.use { server ->
            val transport = UrlConnectionTransport()
            val base = "http://127.0.0.1:${server.port}"

            // Abort mid-stream without reading to EOF -> must disconnect() rather than poison pool.
            transport.get(URI("$base/large")).use { resp ->
                assertEquals(200, resp.status)
                val first = ByteArray(64)
                assertTrue(resp.body.read(first) > 0)
            }

            // Next request must open a fresh TCP connection and succeed cleanly.
            transport.get(URI("$base/ok")).use { resp ->
                assertEquals(200, resp.status)
                assertEquals("ok", resp.body.readBytes().toString(Charsets.UTF_8))
            }

            assertEquals(2, server.acceptedConnections.get())
        }
    }

    @Test
    fun urlConnectionHotwordsTransportReusesTcpConnectionAcrossConsecutiveRequests() {
        LoopbackHttpServer { path ->
            when (path) {
                "/redir" -> RouteResponse(302, "moved".toByteArray(), mapOf("Location" to "/ok"))
                "/not-modified" -> RouteResponse(304, headers = mapOf("ETag" to "\"v1\""))
                "/missing" -> RouteResponse(404, "missing".toByteArray())
                else -> RouteResponse(200, "payload:$path".toByteArray(), mapOf("ETag" to "\"v2\""))
            }
        }.use { server ->
            val transport = UrlConnectionHotwordsTransport(requireHttps = false)
            val base = "http://127.0.0.1:${server.port}"

            assertEquals(200, transport.get(URI("$base/ok"), null, 4096).status)
            assertEquals(304, transport.get(URI("$base/not-modified"), "\"v1\"", 4096).status)
            assertEquals(200, transport.get(URI("$base/redir"), null, 4096).status)
            assertEquals(404, transport.get(URI("$base/missing"), null, 4096).status)
            assertEquals(200, transport.get(URI("$base/final"), null, 4096).status)

            // 6 HTTP requests (redir counts as 2 hops) over 1 reused TCP connection.
            assertEquals(6, server.requestCount.get())
            assertEquals("all 6 hotwords requests must reuse 1 TCP socket", 1, server.acceptedConnections.get())
        }
    }

    @Test
    fun urlConnectionHotwordsTransportDisconnectsCleanlyOnMaxBytesOverflow() {
        val oversized = ByteArray(128 * 1024) { 'x'.code.toByte() }
        LoopbackHttpServer { path ->
            if (path == "/huge") RouteResponse(200, oversized) else RouteResponse(200, "small".toByteArray())
        }.use { server ->
            val transport = UrlConnectionHotwordsTransport(requireHttps = false)
            val base = "http://127.0.0.1:${server.port}"

            val failed = runCatching { transport.get(URI("$base/huge"), null, maxBytes = 1024) }.exceptionOrNull()
            assertTrue("expected IOException on maxBytes overflow, got $failed", failed is IOException)

            val ok = transport.get(URI("$base/small"), null, maxBytes = 1024)
            assertEquals(200, ok.status)
            assertEquals("small", ok.bodyBytes.toString(Charsets.UTF_8))
            assertEquals(2, server.acceptedConnections.get())
        }
    }

    @Test
    fun loopbackBenchmark7ArchiveSchemeDownload() =
        runTest {
            val routes = linkedMapOf<String, ByteArray>()
            val pinned = mutableListOf<PinnedArchive>()
            val main =
                DeployFixtures.zipBytes(
                    linkedMapOf(
                        "bopomofo_tw.schema.yaml" to
                            "schema:\n  schema_id: bopomofo_tw\n  name: 注音\ntranslator:\n  dictionary: terra_pinyin\n",
                        "LICENSE" to "LGPL-3.0\n",
                    ),
                    "main-pkg",
                )
            val dep =
                DeployFixtures.zipBytes(
                    linkedMapOf(
                        "terra_pinyin.schema.yaml" to
                            "schema:\n  schema_id: terra_pinyin\n  name: 地球拼音\ntranslator:\n  dictionary: terra_pinyin\n",
                        "terra_pinyin.dict.yaml" to
                            "---\nname: terra_pinyin\nversion: \"1\"\nsort: by_weight\n...\n你\tni\t1\n",
                        "LICENSE" to "LGPL-3.0\n",
                    ),
                    "dep-pkg",
                )
            routes["/a0.zip"] = main
            routes["/a1.zip"] = dep
            for (i in 2 until 7) {
                routes["/a$i.zip"] = DeployFixtures.zipBytes(mapOf("README_$i.txt" to "pkg $i\n"), "extra-$i")
            }
            for ((path, bytes) in routes) {
                pinned += PinnedArchive("https://codeload.github.com$path", sha256(bytes), bytes.size.toLong())
            }

            // Warm up ZIP/SHA-256 and Dispatchers.IO before timing.
            val warmupDir = Files.createTempDirectory("warmup-7").toFile()
            java.io.File(warmupDir, "w.zip").writeBytes(main)
            sha256(main)

            // Baseline: serial downloads with no keep-alive reuse.
            var serialMs = 0L
            var serialConns = 0
            LoopbackHttpServer(keepAlive = false, handshakeDelayMs = 25, requestDelayMs = 60) { path ->
                RouteResponse(200, routes.getValue(path))
            }.use { server ->
                val serialTransport = loopbackAdapter(server.port, UrlConnectionTransport())
                val fetcher = DictionaryLinkFetcher(serialTransport)
                val tmpDir = Files.createTempDirectory("serial-7").toFile()
                val start = System.nanoTime()
                pinned.forEachIndexed { idx, archive ->
                    fetcher.fetchArchive(
                        archive.url,
                        java.io.File(tmpDir, "s-$idx.zip"),
                        10L * 1024 * 1024,
                        expectedSha256 = archive.sha256,
                    )
                }
                serialMs = (System.nanoTime() - start) / 1_000_000
                serialConns = server.acceptedConnections.get()
            }

            // Optimized: DeployPipeline concurrent downloadPinnedArchives (4 workers) + keep-alive pool.
            var concurrentMs = 0L
            var concurrentConns = 0
            LoopbackHttpServer(keepAlive = true, handshakeDelayMs = 25, requestDelayMs = 60) { path ->
                RouteResponse(200, routes.getValue(path))
            }.use { server ->
                val storage = DeployFixtures.storage()
                val runner = DeployFixtures.FakeRunner()
                val pipeline =
                    DeployPipeline(
                        storage,
                        DeployFixtures.coordinator(storage, runner, DeployFixtures.assets()),
                        SourceBuilder(DeployFixtures.assets()),
                        fetcher = DictionaryLinkFetcher(loopbackAdapter(server.port, UrlConnectionTransport())),
                    )
                val req =
                    DeployRequest(
                        "bench-7",
                        DeployMode.IMPORT_SCHEME_URL,
                        archives = pinned,
                        advertisedSchemas = listOf("bopomofo_tw"),
                    )
                val expectedBytes = routes.values.sumOf { it.size.toLong() }
                var downloadDoneNs = 0L
                val start = System.nanoTime()
                val status =
                    pipeline.run(
                        req,
                        progress = { bytes, total ->
                            if (total != null && bytes >= expectedBytes && downloadDoneNs == 0L) {
                                downloadDoneNs = System.nanoTime()
                            }
                        },
                    )
                val endNs = if (downloadDoneNs > 0L) downloadDoneNs else System.nanoTime()
                concurrentMs = (endNs - start) / 1_000_000
                concurrentConns = server.acceptedConnections.get()
                assertEquals(status.problem, RequestState.SUCCEEDED, status.state)
            }

            println(
                "7-archive scheme benchmark: serial=${serialMs}ms ($serialConns conns) " +
                    "vs concurrent=${concurrentMs}ms ($concurrentConns conns)",
            )
            assertEquals(7, serialConns)
            assertTrue("expected <= 4 TCP connections with keep-alive, got $concurrentConns", concurrentConns <= 4)
            assertTrue(
                "expected measurable speedup: concurrent=${concurrentMs}ms vs serial=${serialMs}ms",
                concurrentMs < (serialMs * 0.70).toLong(),
            )
        }

    @Test
    fun loopbackBenchmark16FileDictionaryTree() {
        val routes = linkedMapOf<String, ByteArray>()
        val rootContent =
            buildString {
                append("---\nname: root\nimport_tables:\n")
                for (i in 1..15) append("  - dep_$i\n")
                append("...\n你好\tni hao\t1\n")
            }
        routes["/dicts/root.dict.yaml"] = rootContent.toByteArray()
        for (i in 1..15) {
            routes["/dicts/dep_$i.dict.yaml"] = "---\nname: dep_$i\n...\n词$i\tci\t1\n".toByteArray()
        }

        // Baseline: serial 16-file fetch with no keep-alive reuse.
        var serialMs = 0L
        var serialConns = 0
        LoopbackHttpServer(keepAlive = false, handshakeDelayMs = 15, requestDelayMs = 25) { path ->
            RouteResponse(200, routes.getValue(path))
        }.use { server ->
            val transport = loopbackAdapter(server.port, UrlConnectionTransport())
            val start = System.nanoTime()
            for (path in routes.keys) {
                transport.get(URI("https://example.com$path")).use { it.body.readBytes() }
            }
            serialMs = (System.nanoTime() - start) / 1_000_000
            serialConns = server.acceptedConnections.get()
        }

        // Optimized: DictionaryLinkFetcher.fetch with bounded 4-worker waves + keep-alive pool.
        var concurrentMs = 0L
        var concurrentConns = 0
        LoopbackHttpServer(keepAlive = true, handshakeDelayMs = 15, requestDelayMs = 25) { path ->
            RouteResponse(200, routes.getValue(path))
        }.use { server ->
            val fetcher = DictionaryLinkFetcher(loopbackAdapter(server.port, UrlConnectionTransport()))
            val outDir = Files.createTempDirectory("bench-dict-16").toFile()
            val start = System.nanoTime()
            val files = fetcher.fetch("https://example.com/dicts/root.dict.yaml", outDir)
            concurrentMs = (System.nanoTime() - start) / 1_000_000
            concurrentConns = server.acceptedConnections.get()
            assertEquals(16, files.size)
            assertEquals("root.dict.yaml", files.first().path)
        }

        println(
            "16-file dict benchmark: serial=${serialMs}ms ($serialConns conns) " +
                "vs concurrent=${concurrentMs}ms ($concurrentConns conns)",
        )
        assertEquals(16, serialConns)
        assertTrue("expected <= 4 TCP connections with keep-alive, got $concurrentConns", concurrentConns <= 4)
        assertTrue(
            "expected measurable speedup: concurrent=${concurrentMs}ms vs serial=${serialMs}ms",
            concurrentMs < (serialMs * 0.60).toLong(),
        )
    }

    @Test
    fun loopbackBenchmark2FileHotwordSync() {
        val kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val rawPub =
            kp.public.encoded
                .takeLast(32)
                .toByteArray()
        val anchors = HotwordsContract.TrustAnchors("", Base64.getEncoder().encodeToString(rawPub))

        val zhBytes = "---\nname: dicts/songyan_hotwords\n...\n七日世界\tqi ri shi jie\t4000\n".toByteArray()
        val enBytes = "---\nname: dicts/songyan_en_hotwords\n...\nComfyUI\tcomfyui\t3500\n".toByteArray()
        val zhGz = gzip(zhBytes)
        val enGz = gzip(enBytes)
        val zhSha = HotwordsContract.sha256Hex(zhBytes)
        val enSha = HotwordsContract.sha256Hex(enBytes)
        val unsigned =
            """{"dict_sha256":"$zhSha","en_dict_sha256":"$enSha","en_entry_count":1,""" +
                """"en_file":"songyan_en_hotwords.dict.yaml.gz",""" +
                """"en_gz_sha256":"${HotwordsContract.sha256Hex(enGz)}","en_gz_size_bytes":${enGz.size},""" +
                """"entry_count":1,"file":"songyan_hotwords.dict.yaml.gz",""" +
                """"gz_sha256":"${HotwordsContract.sha256Hex(zhGz)}","gz_size_bytes":${zhGz.size},""" +
                """"id":"songyan_hotwords","min_scheme_version":"1.0.0","schema_version":1,""" +
                """"sig_algs":["Ed25519"],"updated_at":"2026-12-08T12:00:00Z"}"""
        val signer = Signature.getInstance("Ed25519")
        signer.initSign(kp.private)
        signer.update(unsigned.toByteArray())
        val sigB64 = Base64.getEncoder().encodeToString(signer.sign())
        val manifestBytes = (unsigned.dropLast(1) + ""","ed25519_sig":"$sigB64"}""").toByteArray()

        val routes =
            mapOf(
                "/hw/hotwords-manifest.json" to manifestBytes,
                "/hw/songyan_hotwords.dict.yaml.gz" to zhGz,
                "/hw/songyan_en_hotwords.dict.yaml.gz" to enGz,
            )

        // Warm up coroutines, manifest signature verification, and payload decompression before timing.
        runBlocking { coroutineScope { async(Dispatchers.IO) { Unit }.await() } }
        val warmedManifest = HotwordsContract.parseAndVerifyManifest(manifestBytes, anchors).getOrThrow()
        assertTrue(HotwordsContract.verifyPayload(warmedManifest, zhGz, enGz) is HotwordsContract.VerifyResult.Valid)

        // Baseline: serial 3-request sync with no keep-alive reuse.
        var serialMs = 0L
        var serialConns = 0
        LoopbackHttpServer(keepAlive = false, handshakeDelayMs = 30, requestDelayMs = 60) { path ->
            RouteResponse(200, routes.getValue(path))
        }.use { server ->
            val transport = UrlConnectionHotwordsTransport(requireHttps = false)
            val base = "http://127.0.0.1:${server.port}/hw"
            val start = System.nanoTime()
            val m = transport.get(URI("$base/hotwords-manifest.json"), null, HotwordsContract.MAX_MANIFEST_BYTES)
            val parsed = HotwordsContract.parseAndVerifyManifest(m.bodyBytes, anchors).getOrThrow()
            val zh = transport.get(URI("$base/songyan_hotwords.dict.yaml.gz"), null, HotwordsContract.MAX_GZ_BYTES)
            val en = transport.get(URI("$base/songyan_en_hotwords.dict.yaml.gz"), null, HotwordsContract.MAX_GZ_BYTES)
            val verified = HotwordsContract.verifyPayload(parsed, zh.bodyBytes, en.bodyBytes)
            assertTrue(verified is HotwordsContract.VerifyResult.Valid)
            serialMs = (System.nanoTime() - start) / 1_000_000
            serialConns = server.acceptedConnections.get()
        }

        // Optimized: HotwordsFetcher concurrent zh+en payloads + keep-alive reuse from manifest request.
        var concurrentMs = 0L
        var concurrentConns = 0
        LoopbackHttpServer(keepAlive = true, handshakeDelayMs = 30, requestDelayMs = 60) { path ->
            RouteResponse(200, routes.getValue(path))
        }.use { server ->
            val fetcher =
                HotwordsFetcher(
                    transport = UrlConnectionHotwordsTransport(requireHttps = false),
                    baseUrls = listOf("http://127.0.0.1:${server.port}/hw"),
                    anchors = anchors,
                    requireHttps = false,
                )
            val start = System.nanoTime()
            val outcome = fetcher.fetchIfNewer(LocalHotwords(null, null, null, null))
            concurrentMs = (System.nanoTime() - start) / 1_000_000
            concurrentConns = server.acceptedConnections.get()
            assertTrue("Expected Updated, got $outcome", outcome is HotwordsFetchOutcome.Updated)
        }

        println(
            "2-file hotword benchmark: serial=${serialMs}ms ($serialConns conns) " +
                "vs concurrent=${concurrentMs}ms ($concurrentConns conns)",
        )
        assertEquals(3, serialConns)
        assertTrue("expected <= 2 TCP connections with keep-alive reuse, got $concurrentConns", concurrentConns <= 2)
        assertTrue(
            "expected measurable speedup: concurrent=${concurrentMs}ms vs serial=${serialMs}ms",
            concurrentMs < (serialMs * 0.85).toLong(),
        )
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }
}
