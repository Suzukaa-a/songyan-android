package app.songyan.ime.rime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A scheme that is installed again lives in a new directory, with its grammar model under the same
 * name. An engine opened later in the same process has to read the model of its own directory.
 */
@RunWith(AndroidJUnit4::class)
class GrammarReloadTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var root: File

    @Before
    fun prepare() {
        root = File(instrumentation.targetContext.cacheDir, "grammar-reload").also { it.deleteRecursively() }
    }

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun aLaterEngineReadsTheModelOfItsOwnDirectory() =
        runBlocking {
            val first = install("first")
            open(first) { engine ->
                assertTrue("the first model is not attached", engine.grammarSessionLoaded(model(first).path))
            }
            val second = install("second")
            open(second) { engine ->
                assertTrue("the second model is not attached", engine.grammarSessionLoaded(model(second).path))
                assertFalse("the first model is still in use", engine.grammarSessionLoaded(model(first).path))
                EngineTestSupport.type(engine, "nihao")
                assertTrue(engine.readSnapshot().candidates.isNotEmpty())
            }
            open(first) { engine ->
                assertTrue("going back keeps the wrong model", engine.grammarSessionLoaded(model(first).path))
            }
        }

    private fun model(home: File) = File(home, "shared/$MODEL_NAME.gram")

    private fun install(name: String): File {
        val home = File(root, name)
        val shared = File(home, "shared")
        AssetTrees.copy(instrumentation.context.assets, FIXTURE_DIR, shared)
        File(shared, "wanxiang-lts-zh-hans.json").delete()
        File(shared, "songyan_quanpin.custom.yaml").writeText("patch:\n  grammar/language: $MODEL_NAME\n")
        model(home).writeBytes(emptyModel())
        val user = File(home, "user").also { it.mkdirs() }
        File(shared, "rime.lua").copyTo(File(user, "rime.lua"))
        return home
    }

    private suspend fun open(
        home: File,
        check: suspend (RimeEngine) -> Unit,
    ) {
        val shared = File(home, "shared")
        val user = File(home, "user")
        val deployment = RimeDeployment.deploy(shared, user, appVersion = "test")
        assertTrue("deployment failed: ${deployment.lastError}", deployment.success)
        val engine = RimeEngine.createPrebuilt(shared, user, appVersion = "test", compiledDir = deployment.compiledDir)
        try {
            assertTrue(engine.selectSchema("songyan_quanpin"))
            check(engine)
        } finally {
            engine.close()
        }
    }

    /** The smallest file the engine accepts as a grammar model: a header and one block without entries. */
    private fun emptyModel(): ByteArray {
        val header = 44
        val units = 256
        val bytes = ByteBuffer.allocate(header + units * Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("Rime::Grammar/1.0".toByteArray())
        bytes.putInt(36, units)
        // Relative to its own position, as librime stores offsets.
        bytes.putInt(40, header - 40)
        return bytes.array()
    }

    private companion object {
        const val FIXTURE_DIR = "${EngineTestSupport.FIXTURE_ASSET_ROOT}/grammar-ranking"
        const val MODEL_NAME = "reload_model"
    }
}
