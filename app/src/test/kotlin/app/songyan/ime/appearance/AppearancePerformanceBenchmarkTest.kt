package app.songyan.ime.appearance

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.zip.CRC32

/**
 * JVM micro-benchmark over 10 image-backed themes (~250 KiB PNG payload each) measuring
 * setDynamicColor(), select(), decodeSnapshot() (via readSnapshot()), and list().
 */
class AppearancePerformanceBenchmarkTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun buildValidPng(payloadBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(payloadBytes + 128)
        // PNG signature
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

        fun writeChunk(
            type: String,
            data: ByteArray,
        ) {
            val len = data.size
            out.write(byteArrayOf((len shr 24).toByte(), (len shr 16).toByte(), (len shr 8).toByte(), len.toByte()))
            val typeBytes = type.toByteArray(Charsets.US_ASCII)
            out.write(typeBytes)
            out.write(data)
            val crc = CRC32()
            crc.update(typeBytes)
            crc.update(data)
            val v = crc.value.toInt()
            out.write(byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte()))
        }

        // IHDR: 64x64, 8-bit RGB
        val ihdr = byteArrayOf(0, 0, 0, 64, 0, 0, 0, 64, 8, 2, 0, 0, 0)
        writeChunk("IHDR", ihdr)
        // IDAT with deterministic pseudo-random bytes to reach target payload size
        val idat = ByteArray(payloadBytes) { i -> ((i * 31 + 17) and 0xFF).toByte() }
        writeChunk("IDAT", idat)
        // IEND
        writeChunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun imageTheme(
        id: String,
        name: String,
        dataUrl: String,
    ): AppearanceDocument {
        val base = AppearancePresets.androidDefault
        val light =
            base.skin.variants.light!!.copy(
                background = SkinDefinition.Background(type = "image", image = dataUrl, align = "center"),
            )
        val skin = base.skin.copy(variants = base.skin.variants.copy(light = light))
        return AppearanceDocument
            .create(
                id = id,
                name = name,
                skin = skin,
                candidateBar = base.candidateBar,
            ).normalized()
    }

    private class TestFilesContext(
        private val filesDirectory: File,
    ) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getFilesDir(): File = filesDirectory

        override fun getPackageName(): String = "app.songyan.ime.test"

        override fun sendBroadcast(intent: Intent?) = Unit
    }

    @Test
    fun benchmarkTenImageBackedThemes() =
        runBlocking {
            val appearanceDir = temporary.newFolder("appearance")
            val filesDir = temporary.newFolder("files")
            val pngBytes = buildValidPng(240 * 1024)
            val dataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(pngBytes)

            val store = AppearanceStore(appearanceDir.absolutePath)
            val themes =
                (1..10).map { i ->
                    imageTheme("img-theme-%02d".format(i), "Image Theme %02d".format(i), dataUrl)
                }
            for (theme in themes) {
                store.save(theme)
            }
            store.apply(themes.first())

            val controller = AppearanceStoreController(store)
            val context = TestFilesContext(filesDir)
            val preferences = AppearancePreferences(context)
            val repository =
                AppearanceRepository(
                    context = context,
                    preferences = preferences,
                    controller = controller,
                    io = Dispatchers.IO,
                )
            repository.start()
            // Wait for initial start() load to finish.
            val deadline = System.currentTimeMillis() + 10_000
            while (repository.appearances.value.size < AppearancePresets.ALL_BUILT_IN.size + 10 &&
                System.currentTimeMillis() < deadline
            ) {
                delay(20)
            }

            fun measureMs(
                warmup: Int,
                iterations: Int,
                block: suspend () -> Unit,
            ): Double {
                runBlocking {
                    repeat(warmup) { block() }
                }
                val start = System.nanoTime()
                runBlocking {
                    repeat(iterations) { block() }
                }
                val elapsedNs = System.nanoTime() - start
                return elapsedNs / 1_000_000.0 / iterations
            }

            var toggle = false
            val setDynamicColorMs =
                measureMs(warmup = 1, iterations = 5) {
                    toggle = !toggle
                    repository.setDynamicColor(toggle)
                }

            var idx = 0
            val selectMs =
                measureMs(warmup = 1, iterations = 5) {
                    idx = (idx + 1) % themes.size
                    repository.select(themes[idx].id)
                }

            val decodeSnapshotMs =
                measureMs(warmup = 2, iterations = 10) {
                    store.readSnapshot()
                }

            val listMs =
                measureMs(warmup = 1, iterations = 5) {
                    store.list()
                }

            println(
                "BENCHMARK_RESULT: " +
                    "setDynamicColor=%.2fms, select=%.2fms, decodeSnapshot=%.2fms, list=%.2fms".format(
                        setDynamicColorMs,
                        selectMs,
                        decodeSnapshotMs,
                        listMs,
                    ),
            )
        }
}
