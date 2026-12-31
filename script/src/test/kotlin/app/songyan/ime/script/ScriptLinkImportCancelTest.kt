package app.songyan.ime.script

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

/**
 * Verifies [LinkImportCoordinator] against a real [ScriptStore]: cancelling a link import before,
 * during, or right after download must stop it from calling `store.add`, even when the download
 * still returns valid script bytes.
 */
class ScriptLinkImportCancelTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var store: ScriptStore

    private val plainWrap =
        object : ScriptStore.KeyWrap {
            override fun wrap(key: SecretKey): ByteArray = key.encoded

            override fun unwrap(bytes: ByteArray): SecretKey = SecretKeySpec(bytes, "AES")
        }

    private val validSource =
        "// @api 1\n// @name Link Script\nexport default async () => \"ok\";\n".toByteArray(Charsets.UTF_8)

    private val parsedHeader =
        ScriptHeader.Parsed(
            apiVersion = 1,
            name = "Link Script",
            description = null,
            connects = emptyList(),
            settings = emptyList(),
            needsAudio = false,
        )

    private val linkOrigin =
        ScriptSourceOrigin.Link("https://example.com/slow.js", "https://example.com/slow.js")

    @Before
    fun setUp() {
        store = ScriptStore(folder.newFolder("scripts-root"), plainWrap)
    }

    @Test
    fun cancellingDuringDownloadSkipsStoreAddEvenWhenDownloadReturnsBytes() {
        val coordinator = LinkImportCoordinator()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val sawCancelled = AtomicBoolean(false)
        val reply = AtomicReference<String>()

        val worker =
            Thread {
                reply.set(
                    coordinator.run(
                        token = "req-1",
                        download = { active ->
                            started.countDown()
                            assertTrue(release.await(5, TimeUnit.SECONDS))
                            sawCancelled.set(active.cancelled)
                            validSource
                        },
                        parse = { parsedHeader },
                        findExisting = { null },
                        addToStore = { bytes, header -> store.add(bytes, header, linkOrigin) },
                    ),
                )
            }
        worker.start()
        assertTrue(started.await(5, TimeUnit.SECONDS))

        coordinator.cancel("req-1")
        release.countDown()
        worker.join(5_000)
        assertFalse(worker.isAlive)

        assertTrue("cancel must mark the active download cancelled", sawCancelled.get())
        assertEquals("cancelled", ScriptProxyProto.parseError(reply.get()))
        assertTrue("a cancelled download must never be stored", store.list().isEmpty())
    }

    @Test
    fun cancellingBeforeDownloadStartsSkipsDownloadAndStoreAdd() {
        val coordinator = LinkImportCoordinator()
        val downloadCalled = AtomicBoolean(false)

        coordinator.cancel("req-early")
        val reply =
            coordinator.run(
                token = "req-early",
                download = {
                    downloadCalled.set(true)
                    validSource
                },
                parse = { parsedHeader },
                findExisting = { null },
                addToStore = { bytes, header -> store.add(bytes, header, linkOrigin) },
            )

        assertFalse("pre-cancelled import must not download", downloadCalled.get())
        assertEquals("cancelled", ScriptProxyProto.parseError(reply))
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun cancellingDuringHeaderParseSkipsStoreAdd() {
        val coordinator = LinkImportCoordinator()
        val reply =
            coordinator.run(
                token = "req-parse",
                download = { validSource },
                parse = {
                    coordinator.cancel("req-parse")
                    parsedHeader
                },
                findExisting = { null },
                addToStore = { bytes, header -> store.add(bytes, header, linkOrigin) },
            )

        assertEquals("cancelled", ScriptProxyProto.parseError(reply))
        assertTrue("cancel during header parse must still skip store.add", store.list().isEmpty())
    }

    @Test
    fun uncancelledDownloadStoresScript() {
        val coordinator = LinkImportCoordinator()
        val reply =
            coordinator.run(
                token = "req-ok",
                download = { validSource },
                parse = { parsedHeader },
                findExisting = { null },
                addToStore = { bytes, header -> store.add(bytes, header, linkOrigin) },
            )

        val entry = ScriptProxyProto.parseEntry(reply)
        assertEquals("Link Script", entry.name)
        assertEquals(listOf(entry.id), store.list().map { it.id })
    }
}
