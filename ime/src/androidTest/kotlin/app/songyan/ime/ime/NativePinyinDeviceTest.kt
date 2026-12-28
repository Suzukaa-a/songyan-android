package app.songyan.ime.ime

import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.songyan.ime.keyboard.engine.EncodingAdapterRegistry
import app.songyan.ime.keyboard.engine.KeyboardResourceSet
import app.songyan.ime.keyboard.layout.BuiltinTemplateSchemas
import app.songyan.ime.keyboard.layout.CompactFold
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.packages.CompactSchemaAdapter
import app.songyan.ime.rime.RimeEngineBackend
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class NativePinyinDeviceTest {
    @Test
    fun livingDoesNotHideTheReadingRailAfterSixKeys() =
        withHost("phone9") { host ->
            assertTrue(
                "Nine-key layout unavailable. Schemas ${host.backend.availableSchemas}, " +
                    "keyboards ${host.backend.encodingAdapters}, files ${engine.compiled.list()?.toList()}",
                host.await { host.labelsOf(KeyboardView::class.java).any { it.startsWith("JKL") } },
            )
            host.digits("548464")
            host.selectArcade()
        }

    @Test
    fun partialChoiceKeepsTheFollowingSyllableLocked() =
        withHost("phone9") { host ->
            host.digits("6464264")
            host.tap("min")
            host.tap("hang")
            host.tapBar("民")
            assertEquals("航", host.barLabels().first())
            host.tapControl(ControlKey.SPACE)
            host.assertText("民航")
        }

    @Test
    fun punctuationKeepsAnUnresolvedReadingAfterAPartialChoice() =
        withUnresolvedReading { host ->
            val before = host.backend.currentSnapshot()
            val after = runBlocking { host.backend.processKey(",") }
            assertEquals("", after.committed)
            assertTrue(after.isComposing)
            assertEquals(before.preedit, after.preedit)
        }

    @Test
    fun spaceDoesNotCommitTheDigitsOfAnUnresolvedReading() =
        withUnresolvedReading { host ->
            host.tapControl(ControlKey.SPACE)
        }

    @Test
    fun insertingASymbolDoesNotConfirmAnUnresolvedReading() =
        withUnresolvedReading { host ->
            host.main { host.controller.insertText("，") }
            host.awaitIdle()
        }

    private fun withUnresolvedReading(confirm: (FeatureHost) -> Unit) =
        withHost("phone9") { host ->
            // Both readings use 48. This dictionary has 湖 (hu) but no entry for gu.
            host.digits("6448")
            host.tapBar("你")
            host.tap("gu")
            val before = host.backend.currentSnapshot()
            assertTrue(before.isComposing && before.candidates.isEmpty())
            confirm(host)
            assertEquals(before.preedit, host.backend.currentSnapshot().preedit)
            host.tapControl(ControlKey.DELETE)
            host.tap("hu")
            host.tapBar("湖")
            host.assertText("你湖")
        }

    @Test
    fun onlyReachableReadingStillAcceptsTheNextSelection() =
        withHost("phone9") { host ->
            host.digits("6642848748662")
            assertTrue(host.await { "o" in host.labelsOf(KeyboardView::class.java) })
            host.tap("o")
            assertTrue(host.await { "ni" in host.labelsOf(KeyboardView::class.java) })
            host.tap("ni")
            assertTrue(host.await { "bu" in host.labelsOf(KeyboardView::class.java) })
        }

    @Test
    fun combinedFinalPresetFindsAnAngCandidate() =
        withHost("qwerty26") { host ->
            host.type("sanhai")
            assertTrue(host.backend.isNativeImeActive)
            assertTrue(host.barLabels().toString(), host.await { "桑海" in host.barLabels() })
            host.tapBar("桑海")
            host.assertText("桑海")
        }

    @Test
    fun privateEditorHidesTheLearnedChoiceUntilTheNextOrdinaryEditor() {
        for (layout in listOf("qwerty26", "phone9")) {
            withHost(layout) { host ->
                fun changeEditor(privateField: Boolean) {
                    host.main {
                        host.controller.finishInput()
                        host.editor.finishInput(host.info)
                        host.info.imeOptions = if (privateField) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0
                        val keep = host.editor.startInput(host.info, false)
                        val policy = EditorPolicy.from(host.info)
                        host.controller.configure(policy)
                        host.controller.startInput(policy, keep, newEditor = true)
                    }
                    host.awaitIdle()
                    host.setText("")
                }

                fun firstChoice(): String {
                    if (layout == "phone9") {
                        host.digits("548464")
                        host.tap("ji")
                        host.tap("ting")
                    } else {
                        host.type("jiting")
                    }
                    assertTrue(host.backend.isNativeImeActive)
                    assertTrue(host.await { "急停" in host.barLabels() && "机厅" in host.barLabels() })
                    return host.barLabels().first()
                }

                assertEquals("急停", firstChoice())
                host.tapBar("机厅")
                host.assertText("机厅")
                changeEditor(privateField = false)
                assertEquals("机厅", firstChoice())
                changeEditor(privateField = true)
                assertEquals("急停", firstChoice())
                host.main { host.controller.enqueue { host.controller.session?.setOption("emoji", true) } }
                host.awaitIdle()
                assertEquals("急停", host.barLabels().first())
                host.tapBar("急停")
                host.assertText("急停")
                changeEditor(privateField = false)
                assertEquals("机厅", firstChoice())
            }
        }
    }

    @Test
    fun contextSurvivesRestartButNotAChangeOfEditor() {
        val model = File("/data/local/tmp/songyan-neural/songyan_lm.sylm")
        assumeTrue("Supply the typing model at $model", model.isFile)
        withHost("qwerty26") { host ->
            runBlocking { assertTrue((host.backend as RimeEngineBackend).loadNeuralModel(model)) }

            fun start(restarting: Boolean) {
                host.main {
                    if (!restarting) {
                        host.controller.finishInput()
                        host.editor.finishInput(host.info)
                    }
                    val keep = host.editor.startInput(host.info, restarting)
                    host.controller.startInput(EditorPolicy.from(host.info), keep, newEditor = !restarting)
                }
                host.awaitIdle()
            }

            fun topWord(): String {
                host.type("xue")
                host.awaitIdle()
                assertTrue(host.backend.isNativeImeActive)
                val candidates = host.backend.currentSnapshot().candidates
                val first = candidates.first().text
                assertTrue(first in host.barLabels())
                return first
            }

            val fresh = topWord()
            start(restarting = false)
            host.main { host.controller.setNeuralContext("昨天晚上下了一场大") }
            host.awaitIdle()
            start(restarting = true)
            assertEquals("雪", topWord())
            assertTrue(fresh != "雪")
            // No cursor sync follows when the next editor declines getTextBeforeCursor.
            start(restarting = false)
            assertEquals(fresh, topWord())
        }
    }

    private fun withHost(
        layout: String,
        block: (FeatureHost) -> Unit,
    ) {
        val host = FeatureHost(engine.backend(), layout, SOURCE_ID)
        try {
            host.start()
            block(host)
        } finally {
            host.close()
            runBlocking { host.backend.shutdown() }
        }
    }

    companion object {
        private const val SOURCE_ID = "songyan_pinyin"
        private lateinit var engine: DeployedEngine

        @JvmStatic
        @BeforeClass
        fun deploy() {
            val layout = KeyboardLayoutKind.PHONE9
            val template = checkNotNull(BuiltinTemplateSchemas.defaultSchemaID(layout))
            val companion = CompactSchemaAdapter.identifier(SOURCE_ID, CompactFold.PHONE9)
            engine =
                DeployedEngine("native-pinyin", english = true) { source ->
                    // A non-basic dictionary and a deployed companion exercise the production binding.
                    File(source, "songyan_pinyin.dict.yaml").writeText(
                        File(source, "songyan_basic.dict.yaml")
                            .readText()
                            .replace("name: songyan_basic", "name: songyan_pinyin") +
                            "\n力挺\tli ting\t7500\n机厅\tji ting\t6400\n桑海\tsang hai\t4800\n三海\tsan hai\t5000\n" +
                            "民\tmin\t800\n刚\tgang\t9000\n航\thang\t1200\n急停\tji ting\t7000\n",
                    )
                    File(source, "english.dict.yaml").appendText("\nliving\tliving\t100000\n")
                    val english = "\nsongyan_en:\n  dictionary: english\n  tag: songyan_en\n"
                    File(source, "songyan_pinyin.schema.yaml").writeText(
                        File(source, "songyan_quanpin.schema.yaml")
                            .readText()
                            .replace("songyan_quanpin", SOURCE_ID)
                            .replace("songyan_basic", SOURCE_ID)
                            .replace("    - english\n", "    - english\n    - $companion\n")
                            .replace("algebra: []", "algebra: ['fuzz/an(?!g)/ang/', 'fuzz/ang/an/']") +
                            english,
                    )
                    File(source, "$companion.schema.yaml").writeText(
                        File(source, "$template.schema.yaml")
                            .readText()
                            .replace(template, companion)
                            .replace("songyan_quanpin", SOURCE_ID)
                            .replace("songyan_basic", SOURCE_ID) +
                            english,
                    )
                    val defaults = File(source, "default.yaml")
                    defaults.writeText("config_version: '1'\nschema_list:\n  - schema: $SOURCE_ID\n")
                }
            val adapter = KeyboardResourceSet.EncodingAdapter(SOURCE_ID, companion, layout)
            File(engine.compiled, EncodingAdapterRegistry.FILE_NAME).writeText(
                EncodingAdapterRegistry.encode(listOf(adapter)),
            )
        }

        @JvmStatic
        @AfterClass
        fun cleanUp() {
            if (::engine.isInitialized) engine.delete()
        }
    }
}
