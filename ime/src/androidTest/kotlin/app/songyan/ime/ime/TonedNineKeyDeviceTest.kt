package app.songyan.ime.ime

import android.text.Editable
import android.text.TextWatcher
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.keyboard.engine.EncodingAdapterRegistry
import app.songyan.ime.keyboard.engine.KeyboardResourceSet
import app.songyan.ime.keyboard.layout.CompactFold
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.packages.CompactSchemaAdapter
import app.songyan.ime.rime.RimeDeployment
import app.songyan.ime.rime.RimeEngine
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The 9-key keyboard of a scheme whose dictionary writes tones into its syllables, generated the way
 * the app generates it. Locking a reading there writes a private digit code into the engine input;
 * the field must show pinyin all the same, also while the choice is being applied.
 */
@RunWith(AndroidJUnit4::class)
class TonedNineKeyDeviceTest {
    @Test
    fun theFieldShowsPinyinBeforeAndAfterAReadingIsChosen() {
        val host = FeatureHost(engine.backend(), KeyboardLayoutKind.PHONE9.wire, SCHEMA)
        try {
            host.start()
            for (key in listOf("JKL", "GHI", "MNO", "TUV", "GHI", "ABC", "MNO")) host.tap(key, prefix = true)
            host.assertText("jin'tian")
            val rail = { host.labelsOf(KeyboardView::class.java) }
            assertTrue("the readings are offered: ${rail()}", host.await { "ji" in rail() })
            assertEquals("each reading once, whatever its tones: ${rail()}", 1, rail().count { it == "ji" })

            val drawn = CopyOnWriteArrayList<String>()
            host.main { host.field.addTextChangedListener(Recorder(drawn)) }
            host.tap("ji")
            assertTrue("the chosen reading leads: ${host.text()}", host.await { host.text().startsWith("ji'") })
            // Half a syllable after the chosen one: no word covers it, so nothing spells the whole input.
            host.tapControl(ControlKey.CLEAR_INPUT)
            for (key in listOf("JKL", "GHI")) host.tap(key, prefix = true)
            assertTrue("the readings are offered: ${rail()}", host.await { "ji" in rail() })
            host.tap("ji")
            host.tap("MNO", prefix = true)
            assertTrue("the chosen reading stays: ${host.text()}", host.await { host.text().startsWith("ji'") })
            val codes = drawn.filter { text -> text.any { it == '0' || it == '9' } }
            assertEquals("the field showed a private code", emptyList<String>(), codes)
        } finally {
            host.close()
            runBlocking { host.backend.shutdown() }
        }
    }

    private class Recorder(
        private val drawn: MutableList<String>,
    ) : TextWatcher {
        override fun beforeTextChanged(
            text: CharSequence?,
            start: Int,
            count: Int,
            after: Int,
        ) = Unit

        override fun onTextChanged(
            text: CharSequence?,
            start: Int,
            before: Int,
            count: Int,
        ) = Unit

        override fun afterTextChanged(text: Editable) {
            drawn += text.toString()
        }
    }

    companion object {
        private const val SCHEMA = "toned_test"
        private val COMPANION = CompactSchemaAdapter.identifier(SCHEMA, CompactFold.PHONE9)
        private lateinit var engine: DeployedEngine

        @BeforeClass
        @JvmStatic
        fun deploy() {
            engine = DeployedEngine("toned-nine", english = false, patch = ::addTonedScheme)
            val adapter = KeyboardResourceSet.EncodingAdapter(SCHEMA, COMPANION, KeyboardLayoutKind.PHONE9)
            File(engine.compiled, EncodingAdapterRegistry.FILE_NAME)
                .writeText(EncodingAdapterRegistry.encode(listOf(adapter)))
        }

        @AfterClass
        @JvmStatic
        fun cleanUp() {
            engine.delete()
        }

        private fun addTonedScheme(source: File) {
            File(source, "$SCHEMA.dict.yaml").writeText(DICTIONARY)
            File(source, "$SCHEMA.schema.yaml").writeText(SOURCE)
            File(source, "lua").mkdirs()
            File(source, "lua/toned_plain.lua").writeText(PLAIN_CANDIDATES)
            list(source, SCHEMA)
            // The companion is made from the compiled source, so the source is compiled once ahead.
            val ahead = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "toned-ahead")
            ahead.deleteRecursively()
            runBlocking {
                val built =
                    RimeDeployment.deploy(
                        sharedDataDir = source,
                        userDataDir = ahead,
                        appName = RimeEngine.DEFAULT_APP_NAME,
                        appVersion = "test",
                    )
                assertTrue("the source did not compile: ${built.lastError}", built.success)
                val reader = RimeEngine.create(source, ahead)
                val json =
                    try {
                        requireNotNull(reader.sourceProjectionJson(SCHEMA)) { "no spelling projection" }
                    } finally {
                        reader.close()
                    }
                val plan =
                    CompactSchemaAdapter.CompanionPlan(
                        File(built.compiledDir, "$SCHEMA.schema.yaml").readBytes(),
                        SCHEMA,
                        requireNotNull(CompactSchemaAdapter.SourceProjection.decode(json.toByteArray())),
                        " '",
                    )
                File(source, "$COMPANION.schema.yaml")
                    .writeBytes(requireNotNull(plan.companion(CompactFold.PHONE9)) { "no 9-key companion" })
            }
            ahead.deleteRecursively()
            list(source, COMPANION)
        }

        private fun list(
            source: File,
            schema: String,
        ) {
            val default = File(source, "default.yaml")
            default.writeText(default.readText().replace("schema_list:", "schema_list:\n  - schema: $schema"))
        }

        private val SOURCE =
            """
            schema: {schema_id: $SCHEMA, name: 帶調}
            menu: {page_size: 8}
            engine:
              processors: [speller, selector, express_editor]
              segmentors: [abc_segmentor]
              translators: [script_translator]
              filters: ["lua_filter@*toned_plain"]
            speller:
              alphabet: zyxwvutsrqponmlkjihgfedcba7890
              delimiter: " '"
              algebra:
                - xform/^([a-z]+)$/${'$'}1④/
                - xform/^(.*(ā|ī).*)$/${'$'}1①/
                - xform/^(.*í.*)$/${'$'}1②/
                - xform/^(.*(ǐ|ǎ).*)$/${'$'}1③/
                - xform/^(.*(ù|ì).*)$/${'$'}1④/
                - xlit/āǎīíǐìù/aaiiiiu/
                - xlit/①②③④/7890/
                - derive/(.+)(\d)/${'$'}1/
            translator: {dictionary: $SCHEMA, enable_user_dict: false}
            tone_preedit: {"7": "¹", "8": "²", "9": "³", "0": "⁴"}
            """.trimIndent() + "\n"

        /**
         * Rebuilds every candidate the way rime_wanxiang's filters do, which drops the pronunciation the
         * engine knew: the field can then only be spelled from the input, where the private code is.
         */
        private val PLAIN_CANDIDATES =
            """
            return function(input)
              for cand in input:iter() do
                local plain = Candidate("plain", cand.start, cand._end, cand.text, "")
                plain.preedit = cand.preedit
                yield(plain)
              end
            end
            """.trimIndent() + "\n"

        private val DICTIONARY =
            "---\nname: $SCHEMA\nversion: \"1\"\nsort: by_weight\n...\n" +
                "今天\tjīn tiān\t100\n" +
                listOf("今\tjīn", "天\ttiān", "机\tjī", "集\tjí", "几\tjǐ", "记\tjì", "里\tlǐ", "木\tmù", "好\thǎo", "汉\than")
                    .joinToString("") { "$it\t10\n" }
    }
}
