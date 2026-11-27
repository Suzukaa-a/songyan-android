package app.songyan.ime.rime

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.rime.EngineTestSupport.type
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.system.measureNanoTime

/**
 * End-to-end on-device verification of SongyanLM inside real `libsongyan_rime.so`:
 * - mmap loading of a `.sylm` model
 * - `songyan_lm_filter` live candidate reranking inside `librime`
 * - post-commit next-word / phrase / smart-punctuation prediction & chaining
 * - fail-closed privacy disable & KV-cache memory trimming
 *
 * Provision the model on device with:
 * `adb push songyan_lm_stage2_q4.sylm /data/local/tmp/songyan-neural/songyan_lm.sylm`
 * Without the model file, tests are skipped rather than faked.
 */
@RunWith(AndroidJUnit4::class)
class SongyanLmDeviceTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var root: File

    @Before
    fun setUp() {
        root = File(instrumentation.targetContext.cacheDir, "songyan-lm-device").also { it.deleteRecursively() }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun neuralPredictionChainingPrivacyAndMemoryTrim() =
        runBlocking {
            val model = File(MODEL_DEVICE_PATH)
            assumeTrue("neural model not provisioned at $MODEL_DEVICE_PATH", model.isFile)

            withEngine(enableFilter = false) { engine ->
                fun memSummary(label: String): String {
                    val mi = Debug.MemoryInfo()
                    Debug.getMemoryInfo(mi)
                    return "$label: totalPss=${mi.totalPss}KB nativeDirty=${mi.nativePrivateDirty}KB " +
                        "otherDirty=${mi.otherPrivateDirty}KB totalPrivateDirty=${mi.totalPrivateDirty}KB " +
                        "totalPrivateClean=${mi.totalPrivateClean}KB"
                }

                Log.i(TAG, "MEM " + memSummary("before_load"))
                val loadMs =
                    measureNanoTime {
                        assertTrue("failed to load neural model", engine.loadNeuralModel(model))
                    } / 1_000_000.0
                assertTrue(engine.isNeuralModelLoaded())
                Log.i(TAG, "Loaded ${model.length()} bytes in %.2f ms".format(loadMs))
                Log.i(TAG, "MEM " + memSummary("after_load_lazy"))

                val contexts =
                    listOf(
                        "今天天气",
                        "你吃饭了",
                        "我觉得这个",
                        "不好意思",
                        "我们明天去",
                        "帮我看一下这个PR",
                        "这个问题我有点",
                        "收到",
                    )

                // Warm up once
                engine.setNeuralContext("你好")
                engine.predictNeuralNext(beamWidth = 4, maxSteps = 2, topK = 6)

                val latenciesMs = mutableListOf<Double>()
                for (ctx in contexts) {
                    var preds: List<String> = emptyList()
                    val elapsedMs =
                        measureNanoTime {
                            engine.setNeuralContext(ctx)
                            preds = engine.predictNeuralNext(beamWidth = 4, maxSteps = 2, topK = 6)
                        } / 1_000_000.0
                    latenciesMs += elapsedMs
                    Log.i(TAG, "PREDICT [$ctx] -> $preds (%.2f ms)".format(elapsedMs))
                    assertTrue("expected non-empty predictions for '$ctx'", preds.isNotEmpty())
                    assertTrue("no blank prediction allowed for '$ctx'", preds.none { it.isBlank() })
                    if (ctx.endsWith("PR")) {
                        assertTrue(
                            "post-commit prediction after ASCII word should not emit mid-word fragment: $preds",
                            preds.none { it.first().isLetterOrDigit() && it.first().code < 128 },
                        )
                    }
                    // No duplicate fullwidth/halfwidth comma in the same candidate bar
                    assertFalse(
                        "duplicate comma forms in $preds",
                        "，" in preds && "," in preds,
                    )
                }
                Log.i(
                    TAG,
                    "PREDICT latency avg=%.2f ms, max=%.2f ms".format(
                        latenciesMs.average(),
                        latenciesMs.max(),
                    ),
                )

                // Multi-step chaining
                var chain = "今天天气"
                for (step in 1..3) {
                    engine.setNeuralContext(chain)
                    val next = engine.predictNeuralNext(beamWidth = 4, maxSteps = 2, topK = 6)
                    assertTrue("chain step $step empty for '$chain'", next.isNotEmpty())
                    Log.i(TAG, "CHAIN step $step [$chain] -> ${next.first()} (all=$next)")
                    chain += next.first()
                }
                Log.i(TAG, "MEM " + memSummary("after_inference"))

                engine.trimNeuralMemory()
                Log.i(TAG, "MEM " + memSummary("after_trim"))

                // Privacy disable must fail closed immediately
                engine.setNeuralEnabled(false)
                engine.setNeuralContext("今天天气")
                assertEquals(emptyList<String>(), engine.predictNeuralNext())

                // Re-enable and verify trimNeuralMemory keeps subsequent calls healthy
                engine.setNeuralEnabled(true)
                engine.trimNeuralMemory()
                engine.setNeuralContext("今天天气")
                val afterTrim = engine.predictNeuralNext(beamWidth = 4, maxSteps = 2, topK = 6)
                Log.i(TAG, "AFTER TRIM [今天天气] -> $afterTrim")
                assertTrue("expected predictions after trimNeuralMemory", afterTrim.isNotEmpty())

                engine.unloadNeuralModel()
                assertFalse(engine.isNeuralModelLoaded())
            }
        }

    @Test
    fun songyanLmFilterReranksLiveRimeCandidates() =
        runBlocking {
            val model = File(MODEL_DEVICE_PATH)
            assumeTrue("neural model not provisioned at $MODEL_DEVICE_PATH", model.isFile)

            val codes =
                listOf(
                    "woshi",
                    "women",
                    "zhongguo",
                    "nihao",
                    "xuesheng",
                    "xuexi",
                )

            val baseline = LinkedHashMap<String, List<String>>()
            withEngine(enableFilter = false) { engine ->
                for (code in codes) {
                    engine.clearComposition()
                    type(engine, code)
                    baseline[code] =
                        engine
                            .readSnapshot()
                            .candidates
                            .map { it.text }
                            .take(5)
                    engine.clearComposition()
                }
            }

            val reranked = LinkedHashMap<String, List<String>>()
            val latenciesMs = mutableListOf<Double>()
            withEngine(enableFilter = true) { engine ->
                assertTrue("failed to load neural model", engine.loadNeuralModel(model))
                engine.setNeuralEnabled(true)

                // Warm up
                engine.setNeuralContext("")
                type(engine, "ni")
                engine.clearComposition()

                for (code in codes) {
                    engine.clearComposition()
                    engine.setNeuralContext("")
                    val elapsedMs =
                        measureNanoTime {
                            type(engine, code)
                            reranked[code] =
                                engine
                                    .readSnapshot()
                                    .candidates
                                    .map { it.text }
                                    .take(5)
                        } / 1_000_000.0
                    latenciesMs += elapsedMs
                    Log.i(
                        TAG,
                        "RERANK [$code] base=${baseline[code]} -> lm=${reranked[code]} (%.2f ms)".format(elapsedMs),
                    )
                    engine.clearComposition()
                }
                Log.i(
                    TAG,
                    "RERANK total-type latency avg=%.2f ms, max=%.2f ms".format(
                        latenciesMs.average(),
                        latenciesMs.max(),
                    ),
                )

                // Verify top-1 improvements on the fixture dictionary (where dictionary puts 我门/中果/泥好/雪生/学西 first).
                // For `woshi`, the fixture dictionary has no 2-char `我是` entry without `.gram`, so verify the 1-char span promotes `我`.
                assertEquals("我", reranked.getValue("woshi")[1])
                assertEquals("我们", reranked.getValue("women").first())
                assertEquals("中国", reranked.getValue("zhongguo").first())
                assertEquals("你好", reranked.getValue("nihao").first())
                assertEquals("学生", reranked.getValue("xuesheng").first())
                assertEquals("学习", reranked.getValue("xuexi").first())

                // Privacy disable must make songyan_lm_filter pass through baseline order untouched.
                engine.setNeuralEnabled(false)
                engine.clearComposition()
                type(engine, "women")
                assertEquals(
                    baseline.getValue("women").first(),
                    engine
                        .readSnapshot()
                        .candidates
                        .first()
                        .text,
                )
                engine.clearComposition()
                engine.setNeuralEnabled(true)

                engine.unloadNeuralModel()
            }
        }

    private suspend fun withEngine(
        enableFilter: Boolean,
        block: suspend (RimeEngine) -> Unit,
    ) {
        val caseDir = File(root, if (enableFilter) "with-filter" else "no-filter").also { it.deleteRecursively() }
        val shared = File(caseDir, "shared")
        AssetTrees.copy(instrumentation.context.assets, FIXTURE_DIR, shared)
        File(shared, "wanxiang-lts-zh-hans.json").delete()
        val filtersPatch =
            if (enableFilter) {
                "  engine/filters: [uniquifier, songyan_lm_filter]\n"
            } else {
                ""
            }
        File(shared, "songyan_quanpin.custom.yaml").writeText(
            "patch:\n  grammar/language: \"\"\n$filtersPatch",
        )
        val user = File(caseDir, "user").also { it.mkdirs() }
        File(shared, "rime.lua").copyTo(File(user, "rime.lua"))
        val deployment = RimeDeployment.deploy(shared, user, appVersion = "test")
        assertTrue("deployment failed: ${deployment.lastError}", deployment.success)
        val engine = RimeEngine.createPrebuilt(shared, user, appVersion = "test", compiledDir = deployment.compiledDir)
        try {
            assertTrue(engine.selectSchema("songyan_quanpin"))
            block(engine)
        } finally {
            engine.close()
        }
    }

    private companion object {
        const val TAG = "SongyanLmDeviceTest"
        const val FIXTURE_DIR = "${EngineTestSupport.FIXTURE_ASSET_ROOT}/grammar-ranking"
        const val MODEL_DEVICE_PATH = "/data/local/tmp/songyan-neural/songyan_lm.sylm"
    }
}
