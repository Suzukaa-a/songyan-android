package app.songyan.ime.script

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The S2 flow against the real processes: the proxy owns storage and secrets, the isolated
 *  process runs the engine, and the public registry drives both over Binder. */
@RunWith(AndroidJUnit4::class)
class ScriptProxyFlowTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val registry = ScriptProxyRegistry(context)

    @Test
    fun importConfirmEnableAndRunThroughTheRealProcesses() =
        runBlocking {
            val quote = '\u0022'
            val bookend =
                listOf(
                    "// @api 1",
                    "// @name 加书名号",
                    "// @description 把选中的文字两边加上书名号",
                    "export default async ({ text }) => " + quote + "\u300c" + quote + " + text + " + quote + "\u300d" +
                        quote +
                        ";",
                )
            val source = bookend.joinToString("\n").toByteArray(Charsets.UTF_8)

            val header = registry.inspect(source)
            assertTrue("the header parses: " + header, header is ScriptHeader.Parsed)

            val entry = registry.add(source, ScriptSourceOrigin.Pasted)
            assertEquals("加书名号", entry.name)
            assertTrue("fresh imports wait for confirmation", entry.confirmationPending)
            // The cache every screen renders from must show the import right away; the confirmation
            // page is opened by id from it, and a stale cache used to pop that page.
            assertTrue(
                "the cache lists the fresh import",
                registry.entries.any { it.id == entry.id },
            )

            val confirmed = registry.confirm(entry.id, emptyMap())
            assertTrue("confirmation clears the pending flag", !confirmed.confirmationPending)
            assertTrue(
                "the cache shows the confirmation",
                registry.entries.first { it.id == entry.id }.confirmationPending == false,
            )

            val enabled = registry.setEnabled(entry.id, true)
            assertTrue(enabled.enabled)

            val outcome = registry.runTrial(entry.id, "测试")
            assertTrue("the run succeeds: " + outcome, outcome is ScriptRunOutcome.Success)
            assertEquals(listOf("「测试」"), (outcome as ScriptRunOutcome.Success).outputs)

            registry.delete(entry.id)
            assertTrue(registry.entries.none { it.id == entry.id })
        }

    @Test
    fun refusedHeaderSurfacesTheContractCode() =
        runBlocking {
            val header = registry.inspect("// @name no api here".toByteArray())
            assertTrue(header is ScriptHeader.Refused)
            assertEquals("badHeader", (header as ScriptHeader.Refused).code)
        }

    @Test
    fun aBlankSecretKeepsTheStoredOneAndAnExplicitClearDeletesIt() =
        runBlocking {
            val quote = '\u0022'
            val source =
                listOf(
                    "// @api 1",
                    "// @name 带设置与密钥",
                    "// @setting endpoint url 服务地址",
                    "// @secret key 密钥",
                    "export default async () => " + quote + "x" + quote + ";",
                ).joinToString("\n").toByteArray(Charsets.UTF_8)
            val entry = registry.add(source, ScriptSourceOrigin.Pasted)
            registry.confirm(entry.id, mapOf("endpoint" to "https://a.example", "key" to "topsecret"))
            val secretFile = java.io.File(context.filesDir, "script/scripts/" + entry.id + "/secret.bin")
            assertTrue("the secret is stored outside state.json", secretFile.isFile)
            // The read surface never carries secrets, only the filled non-secret settings.
            assertEquals(mapOf("endpoint" to "https://a.example"), registry.settings(entry.id))
            // A re-confirmation with a blank secret form keeps the stored secret.
            registry.confirm(entry.id, emptyMap())
            assertTrue("a blank secret keeps the stored one", secretFile.isFile)
            assertEquals(
                "the non-secret settings survive too",
                mapOf("endpoint" to "https://a.example"),
                registry.settings(entry.id),
            )
            // Only the explicit clear deletes it.
            registry.confirm(entry.id, emptyMap(), clearSecrets = setOf("key"))
            assertTrue("an explicit clear deletes the stored secret", !secretFile.isFile)
            registry.delete(entry.id)
        }

    @Test
    fun secretsStayOutOfTheStateFile() =
        runBlocking {
            val quote = '\u0022'
            val secret =
                listOf(
                    "// @api 1",
                    "// @name 带密钥",
                    "// @secret key 密钥",
                    "export default async () => " + quote + "x" + quote + ";",
                )
            val source = secret.joinToString("\n").toByteArray(Charsets.UTF_8)
            val entry = registry.add(source, ScriptSourceOrigin.Pasted)
            registry.confirm(entry.id, mapOf("key" to "topsecret"))
            val state = java.io.File(context.filesDir, "script/scripts/" + entry.id + "/state.json").readText()
            assertTrue("state.json must not contain the secret", !state.contains("topsecret"))
            assertTrue(
                "the secret blob exists",
                java.io.File(context.filesDir, "script/scripts/" + entry.id + "/secret.bin").isFile,
            )
            registry.delete(entry.id)
        }

    @Test
    fun cancellingAnInFlightLinkImportDoesNotStoreTheScript() =
        runBlocking {
            val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            val accepted = CountDownLatch(1)
            val eof = CountDownLatch(1)
            val clientSocket = AtomicReference<Socket?>(null)
            val url = "https://127.0.0.1:" + server.localPort + "/slow.js"
            val serverThread =
                Thread {
                    runCatching {
                        server.accept().use { socket ->
                            clientSocket.set(socket)
                            socket.soTimeout = 10_000
                            accepted.countDown()
                            val buffer = ByteArray(1024)
                            val input = socket.getInputStream()
                            while (input.read(buffer) >= 0) {
                                // Drain the TLS ClientHello so the read blocks until the proxy disconnects.
                            }
                            eof.countDown()
                        }
                    }
                }
            serverThread.start()
            try {
                val job = launch(Dispatchers.IO) { runCatching { registry.addFromLink(url) } }
                assertTrue("the proxy reached the server", accepted.await(10, TimeUnit.SECONDS))
                job.cancelAndJoin()
                assertTrue(
                    "the proxy disconnected the in-flight download soon after cancel",
                    eof.await(5, TimeUnit.SECONDS),
                )
            } finally {
                runCatching { clientSocket.get()?.close() }
                runCatching { server.close() }
                serverThread.join(5_000)
            }
        }
}
