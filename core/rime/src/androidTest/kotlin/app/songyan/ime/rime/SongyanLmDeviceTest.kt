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
 * `adb push songyan_lm_18m_q4.sylm /data/local/tmp/songyan-neural/songyan_lm.sylm` and
 * `adb push songyan_gram_2m.sygr /data/local/tmp/songyan-neural/songyan_gram.sygr`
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

    @Test
    fun flypyTypoCorrectionAndPredictionChaining() =
        runBlocking {
            val model = File(MODEL_DEVICE_PATH)
            assumeTrue("neural model not provisioned at $MODEL_DEVICE_PATH", model.isFile)

            val caseDir = File(root, "flypy-e2e").also { it.deleteRecursively() }
            val shared = File(caseDir, "shared")
            AssetTrees.copy(instrumentation.context.assets, "rime/builtin", shared)
            // Mirror songyan_starter weights for `地/的/算/酸/蒜` so typo correction (`sr` -> `de`)
            // exercises the exact production ranking path.
            File(shared, "songyan_basic.dict.yaml").appendText(
                "\n地\tde\t82264\n地\tdi\t55362\n算\tsuan\t30805\n酸\tsuan\t3604\n蒜\tsuan\t1000\n",
            )
            File(shared, "songyan_flypy.custom.yaml").writeText(
                """
                patch:
                  translator/enable_correction: true
                  engine/processors/@before 0: songyan_lm_predictor
                  engine/translators/@before 0: songyan_lm_predict_translator
                  engine/filters/@after last: songyan_lm_filter
                  songyan_lm/prediction: true
                """.trimIndent() + "\n",
            )
            val user = File(caseDir, "user").also { it.mkdirs() }
            val deployment = RimeDeployment.deploy(shared, user, appVersion = "test")
            assertTrue("deployment failed: ${deployment.lastError}", deployment.success)
            val engine =
                RimeEngine.createPrebuilt(shared, user, appVersion = "test", compiledDir = deployment.compiledDir)
            try {
                assertTrue(engine.selectSchema("songyan_flypy"))
                assertTrue("failed to load neural model", engine.loadNeuralModel(model))
                engine.setNeuralEnabled(true)

                // 1. Flypy 26-key `sr` (suan) with typo correction enabled in an empty box:
                // exact match `算` must be #1, never a neighbor-key typo correction like `地`/`的`.
                engine.clearComposition()
                engine.setNeuralContext("")
                type(engine, "sr")
                val srEmpty =
                    engine
                        .readSnapshot()
                        .candidates
                        .map { it.text }
                        .take(8)
                Log.i(TAG, "FLYPY sr (empty ctx) -> $srEmpty")
                assertEquals("empty-box `sr` must rank exact match 算 first, got $srEmpty", "算", srEmpty.first())
                engine.clearComposition()

                // 2. Flypy `sr` after existing text (including `慢慢`, which strongly predicts `地`):
                // exact match `算` must still stay ahead of typo-corrected `地`.
                for (ctx in listOf("我", "慢慢")) {
                    engine.setNeuralContext(ctx)
                    type(engine, "sr")
                    val cands =
                        engine
                            .readSnapshot()
                            .candidates
                            .map { it.text }
                            .take(8)
                    Log.i(TAG, "FLYPY sr (ctx=$ctx) -> $cands")
                    assertEquals("`sr` after $ctx must rank exact match 算 first, got $cands", "算", cands.first())
                    engine.clearComposition()
                }

                // 3. First prediction selection must immediately refresh predictions (even after host
                // calls setNeuralContext following the first commit, as SongyanInputMethodService does).
                engine.setNeuralContext("")
                type(engine, "ni")
                val niCands = engine.readSnapshot().candidates.map { it.text }
                val niIdx = niCands.indexOf("你").coerceAtLeast(0)
                val commit1 = engine.selectCandidate(niIdx)
                assertEquals("你", commit1?.commitText)
                // Simulate onUpdateSelection pushing cursor text after commit1.
                engine.setNeuralContext("你")
                val preds1 =
                    engine
                        .readSnapshot()
                        .candidates
                        .map { it.text }
                        .take(6)
                Log.i(TAG, "PREDICT after 你 -> $preds1")
                assertTrue("expected post-commit predictions after 你", preds1.isNotEmpty())

                val commit2 = engine.selectCandidate(0)
                assertEquals(preds1.first(), commit2?.commitText)
                val preds2 =
                    engine
                        .readSnapshot()
                        .candidates
                        .map { it.text }
                        .take(6)
                Log.i(TAG, "PREDICT after 你+${preds1.first()} -> $preds2")
                assertTrue("expected chained predictions after first prediction tap", preds2.isNotEmpty())
                assertFalse(
                    "chained predictions must refresh immediately, still got $preds2",
                    preds2 == preds1,
                )

                // 4. Abandoning uncommitted pinyin (leave/return keyboard) must not leave stuck predictions.
                engine.clearComposition()
                type(engine, "ni")
                engine.clearComposition()
                assertTrue(
                    "clearComposition must leave no prediction candidates",
                    engine.readSnapshot().candidates.isEmpty(),
                )

                engine.unloadNeuralModel()
            } finally {
                engine.close()
            }
        }

    /**
     * The models live in the native library for the whole process, while each new build of the
     * keyboard gets a new backend. Turning a model off from that new backend must unload what an
     * earlier backend loaded.
     */
    @Test
    fun aNewBackendUnloadsTheModelsAnEarlierBackendLoaded() =
        runBlocking {
            val model = File(MODEL_DEVICE_PATH)
            val grammar = File(GRAMMAR_DEVICE_PATH)
            assumeTrue(
                "models not provisioned at $MODEL_DEVICE_PATH and $GRAMMAR_DEVICE_PATH",
                model.isFile && grammar.isFile,
            )
            // The grammar is configured but its file is absent, so only the one loaded here can apply.
            withEngine(
                "backend-swap",
                "patch:\n  grammar/language: \"\"\n  songyan_grammar/model: absent.sygr\n",
            ) { engine ->
                val baseline = GRAMMAR_INPUTS.map { firstCandidate(engine, it) }
                val earlier = RimeEngineBackend(engine)
                assertTrue(earlier.loadNeuralModel(model))
                assertTrue(earlier.loadSongyanGrammar(grammar))
                assertTrue(engine.isNeuralModelLoaded())
                val withGrammar = GRAMMAR_INPUTS.map { firstCandidate(engine, it) }
                Log.i(TAG, "GRAMMAR baseline=$baseline loaded=$withGrammar")
                assertTrue(
                    "the grammar must change some sentence for this test to mean anything",
                    withGrammar != baseline,
                )

                val next = RimeEngineBackend(engine)
                next.unloadNeuralModel()
                next.unloadSongyanGrammar()
                assertFalse("the language model is still loaded", engine.isNeuralModelLoaded())
                assertEquals("the grammar still applies", baseline, GRAMMAR_INPUTS.map { firstCandidate(engine, it) })
            }
        }

    /** An input method without a grammar (or with it turned off) ignores a grammar another one loaded. */
    @Test
    fun anInputMethodWithoutAGrammarIgnoresALoadedOne() =
        runBlocking {
            val grammar = File(GRAMMAR_DEVICE_PATH)
            assumeTrue("grammar not provisioned at $GRAMMAR_DEVICE_PATH", grammar.isFile)
            withEngine("grammar-off", "patch:\n  grammar/language: \"\"\n") { engine ->
                engine.unloadSongyanGrammar()
                val baseline = GRAMMAR_INPUTS.map { firstCandidate(engine, it) }
                assertTrue(engine.loadSongyanGrammar(grammar))
                try {
                    assertEquals(baseline, GRAMMAR_INPUTS.map { firstCandidate(engine, it) })
                } finally {
                    engine.unloadSongyanGrammar()
                }
            }
        }

    private suspend fun firstCandidate(
        engine: RimeEngine,
        input: String,
    ): String? {
        engine.clearComposition()
        type(engine, input)
        val first =
            engine
                .readSnapshot()
                .candidates
                .firstOrNull()
                ?.text
        engine.clearComposition()
        return first
    }

    private suspend fun withEngine(
        enableFilter: Boolean,
        block: suspend (RimeEngine) -> Unit,
    ) {
        val filtersPatch =
            if (enableFilter) {
                "  engine/filters: [uniquifier, songyan_lm_filter]\n"
            } else {
                ""
            }
        withEngine(
            if (enableFilter) "with-filter" else "no-filter",
            "patch:\n  grammar/language: \"\"\n$filtersPatch",
            block,
        )
    }

    private suspend fun withEngine(
        case: String,
        custom: String,
        block: suspend (RimeEngine) -> Unit,
    ) {
        val caseDir = File(root, case).also { it.deleteRecursively() }
        val shared = File(caseDir, "shared")
        AssetTrees.copy(instrumentation.context.assets, FIXTURE_DIR, shared)
        File(shared, "wanxiang-lts-zh-hans.json").delete()
        File(shared, "songyan_quanpin.custom.yaml").writeText(custom)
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
        const val GRAMMAR_DEVICE_PATH = "/data/local/tmp/songyan-neural/songyan_gram.sygr"
        val GRAMMAR_INPUTS =
            listOf(
                "zhegewentiwoyoudianbuqingchu",
                "womenmingtianqukaihui",
                "tamenzaitaolunzhegewenti",
                "jintiantianqihenhao",
                "woxiangquxuexiaokankan",
                "zhegedifanghenyouyisi",
            )
    }
}
