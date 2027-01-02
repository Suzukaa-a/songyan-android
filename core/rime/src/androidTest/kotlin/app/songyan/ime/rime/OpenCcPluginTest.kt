package app.songyan.ime.rime

import android.os.FileObserver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.rime.EngineTestSupport.candidateTexts
import app.songyan.ime.rime.EngineTestSupport.type
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * An OpenCC configuration can name a native library as its segmentation plugin. Configurations come
 * with imported schemes, so the engine must never open that library, and the scheme's other
 * conversions keep working.
 */
@RunWith(AndroidJUnit4::class)
class OpenCcPluginTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var root: File

    @Before
    fun prepareRoot() {
        root = File(instrumentation.targetContext.cacheDir, "opencc-plugin").also { it.deleteRecursively() }
    }

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun aSchemesOpenCcConfigurationCannotLoadANativeLibrary() =
        runBlocking {
            val shared = File(root, "shared")
            val opencc = File(shared, "opencc").apply { mkdirs() }
            val plugins = File(root, "plugins").apply { mkdirs() }
            val library = File(plugins, "libplugin.so").apply { writeText("not loaded") }
            val last = File(plugins, "last").apply { writeText("") }
            File(opencc, "words.txt").writeText("你好\t您好\n")
            File(opencc, "plain.json").writeText(config("""{"type":"mmseg","dict":$WORDS}"""))
            File(opencc, "native.json").writeText(
                config("""{"type":"fixture","__plugin_library":"${library.path}"}"""),
            )
            File(shared, "default.yaml").writeText("schema_list:\n  - schema: probe\n")
            File(shared, "probe.dict.yaml").writeText(
                "---\nname: probe\nversion: \"1\"\nsort: original\n...\n你好\tnihao\n",
            )
            File(shared, "probe.schema.yaml").writeText(
                """
                schema:
                  schema_id: probe
                  name: probe
                  version: "1"
                engine:
                  processors: [speller, selector, express_editor]
                  segmentors: [abc_segmentor]
                  translators: [table_translator]
                  filters: [simplifier@native, simplifier@plain]
                switches:
                  - name: convert
                    reset: 1
                speller:
                  alphabet: abcdefghijklmnopqrstuvwxyz
                translator:
                  dictionary: probe
                native:
                  option_name: convert
                  opencc_config: native.json
                plain:
                  option_name: convert
                  opencc_config: plain.json
                """.trimIndent() + "\n",
            )

            val opened = LinkedBlockingQueue<String>()
            val observer =
                @Suppress("DEPRECATION")
                object : FileObserver(plugins.path, OPEN) {
                    override fun onEvent(
                        event: Int,
                        path: String?,
                    ) {
                        path?.let(opened::put)
                    }
                }
            observer.startWatching()
            try {
                val user = File(root, "user")
                val deployment = RimeDeployment.deploy(shared, user, appVersion = "test")
                assertTrue("deployment failed: ${deployment.lastError}", deployment.success)
                val engine =
                    RimeEngine.createPrebuilt(shared, user, appVersion = "test", compiledDir = deployment.compiledDir)
                try {
                    assertTrue(engine.selectSchema("probe"))
                    type(engine, "nihao")
                    assertEquals("the scheme's other conversion works", "您好", candidateTexts(engine).firstOrNull())
                } finally {
                    engine.close()
                }
                // Events arrive in order: the first one is this read unless the engine opened the library.
                last.readText()
                assertEquals("the first file opened", last.name, opened.poll(10, TimeUnit.SECONDS))
            } finally {
                observer.stopWatching()
            }
        }

    private fun config(segmentation: String) =
        """{"name":"probe","segmentation":$segmentation,"conversion_chain":[{"dict":$WORDS}]}"""

    private companion object {
        const val WORDS = """{"type":"text","file":"words.txt"}"""
    }
}
