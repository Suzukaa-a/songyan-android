package app.songyan.ime.ime

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.ImageButton
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.ime.voice.VoiceInputController
import app.songyan.ime.ime.voice.VoiceInputHost
import app.songyan.ime.ime.voice.VoiceInputProblem
import app.songyan.ime.ime.voice.VoiceRecordingResult
import app.songyan.ime.ime.voice.VoiceReviewPanel
import app.songyan.ime.keyboard.engine.EncodingAdapterRegistry
import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.engine.KeyboardResourceSet
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.layout.LayoutAction
import app.songyan.ime.layout.LayoutActionKind
import app.songyan.ime.packages.CompactSchemaAdapter
import app.songyan.ime.packages.SchemePackageImportBuilder
import app.songyan.ime.packages.SongyanPinyinPatchContract
import app.songyan.ime.rime.RimeDeployment
import app.songyan.ime.rime.RimeEngine
import app.songyan.ime.rime.RimeEngineBackend
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files

/**
 * Pass -e pinyinPackage songyan-pinyin.zip and optionally -e pinyinModels 18,30,50.
 * Stage the archive and songyan_lm_<size>m_q4.sylm in the test app's files directory.
 * With -e pinyinGrammar 12, all runs use songyan_gram_12m.sygr from the same directory.
 * For an optional ranking replay pass -e pinyinReplay merged, with pinyin-replay.tsv in the same
 * directory. Each row is scheme, layout, case id, key sequence and target text, separated by tabs.
 * Pass -e pinyinReplay voice with a package offering Pinyin and Jyutping to exercise dictation review.
 */
@RunWith(AndroidJUnit4::class)
class SongyanPinyinPackageDeviceTest {
    @Test
    fun realDictionaryAndKeyboardKeepReadingsSelectableWithAndWithoutRescoring() {
        val args = InstrumentationRegistry.getArguments()
        val archive = args.getString("pinyinPackage")
        assumeNotNull(archive)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "pinyin").toFile()
        try {
            val prepared =
                SchemePackageImportBuilder.prepareArchives(
                    archives = listOf(File(context.filesDir, requireNotNull(archive))),
                    target = File(root, "source"),
                    supplement = { TraditionalSchemeFixture.supplement(context.assets, it) },
                )
            val source = prepared.root
            val work = File(root, "deploy").apply { mkdirs() }
            val grammar =
                if (args.getString("pinyinGrammar") == "12") {
                    File(context.filesDir, SongyanPinyinPatchContract.SONGYAN_GRAM_12M_FILE)
                } else {
                    null
                }
            // Compact companions inherit the app's filter from the source schema.
            // Loading a .sylm file alone only scores the native decoder.
            val grammarPatch = grammar?.let { "\n  songyan_grammar/model: ${it.name}" }.orEmpty()
            val review = args.getString("pinyinReplay") == "voice"
            val schemes = if (review) SCHEMES + JYUTPING else SCHEMES
            for (scheme in schemes) {
                File(work, "$scheme.custom.yaml").writeText(
                    """
                    patch:
                      engine/filters/@after last: songyan_lm_filter
                      translator/max_sentences: 5
                      songyan_lm/tier3: true
                      songyan_lm/tier3_on_demand: false
                    """.trimIndent() + grammarPatch,
                )
            }
            val deployment =
                runBlocking {
                    RimeDeployment.deploy(source, work) { engine ->
                        buildCompactSchemas(engine, work)
                        if (review) {
                            // Reuse the dictionary and model. Only the active schema should disallow review.
                            val plain = File(work, "$PLAIN.schema.yaml")
                            val dictionary = requireNotNull(engine.schemaValue(PINYIN, "translator/dictionary"))
                            plain.writeText(
                                """
                                schema: {schema_id: $PLAIN, name: Plain, version: "1"}
                                engine:
                                  processors: [speller, selector, navigator, express_editor]
                                  segmentors: [abc_segmentor, fallback_segmentor]
                                  translators: [script_translator]
                                translator: {dictionary: $dictionary, prism: $PLAIN}
                                """.trimIndent(),
                            )
                            check(engine.deploySchemaFile(plain))
                        }
                    }
                }
            check(deployment.success) { "Cannot deploy the full dictionary: ${deployment.lastError}" }
            val sizes = args.getString("pinyinModels").orEmpty()
            val models = sizes.split(',').filter(String::isNotEmpty)
            if (review) {
                assertTrue("The package must offer Songyan Jyutping", JYUTPING in prepared.schemaIds)
                assertTrue("Jyutping must be selectable after deployment", JYUTPING in deployment.schemaIds)
                val dictation = DictationFixture("🙂深真。", """[{"start":2,"end":4,"replacement":"深贞"}]""")
                for (size in listOf("") + models) {
                    val model =
                        size.takeIf(String::isNotEmpty)?.let { File(context.filesDir, "songyan_lm_${it}m_q4.sylm") }
                    keyboard(
                        source,
                        deployment.compiledDir,
                        JYUTPING,
                        KeyboardLayoutKind.QWERTY26,
                        model,
                        grammar,
                        voice = DictationFixture("我哋去飲查"),
                    ) { host ->
                        host.chooseCantoneseWord()
                    }
                    if (size == "30") {
                        // A previous pick must not mask an empty reading rail in a fresh editor.
                        for (afterReview in listOf(false, true)) {
                            for (prefix in listOf("", "我要去游戏")) {
                                keyboard(
                                    source,
                                    deployment.compiledDir,
                                    PINYIN,
                                    KeyboardLayoutKind.PHONE9,
                                    model,
                                    grammar,
                                    voice = dictation,
                                ) { host ->
                                    if (afterReview) host.chooseDictationWord()
                                    host.setText(prefix)
                                    host.main { host.controller.setNeuralContext(prefix) }
                                    host.awaitIdle()
                                    host.digits("548464")
                                    host.selectArcade(prefix)
                                }
                            }
                        }
                    }
                    for (layout in KeyboardLayoutKind.entries) {
                        keyboard(
                            source,
                            deployment.compiledDir,
                            PINYIN,
                            layout,
                            model,
                            grammar,
                            voice = dictation,
                        ) { host ->
                            host.chooseDictationWord()
                            if (size.isEmpty() || size == "30") host.checkDictationOrder(size == "30")
                            if (size == "30" &&
                                grammar != null &&
                                (layout == KeyboardLayoutKind.MERGED14 || layout == KeyboardLayoutKind.MERGED18)
                            ) {
                                host.setText("我要去游戏")
                                host.main { host.controller.setNeuralContext("我要去游戏") }
                                host.awaitIdle()
                                host.pressLetters(layout, "jiting")
                                val matched = host.await { host.barLabels().firstOrNull() == "机厅" }
                                assertTrue("${layout.wire} ${host.barLabels()}", matched)
                                host.tapControl(ControlKey.SPACE)
                                host.assertText("我要去游戏机厅")
                            }
                            if (layout == KeyboardLayoutKind.QWERTY26 && size == "30") {
                                runBlocking {
                                    host.backend.selectSchema(PLAIN)
                                    assertEquals(PLAIN, host.backend.currentSnapshot().schemaID)
                                    assertTrue(host.backend.voiceChoices("深真", 0, 2).isEmpty())
                                }
                            }
                        }
                    }
                }
                keyboard(
                    source,
                    deployment.compiledDir,
                    PINYIN,
                    KeyboardLayoutKind.QWERTY26,
                    null,
                    grammar,
                    imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
                    voice = dictation,
                ) { host -> host.chooseDictationWord(privateField = true) }
                return
            }
            val replay =
                if (args.getString("pinyinReplay") == "merged") {
                    File(context.filesDir, "pinyin-replay.tsv")
                        .readLines()
                        .map { line -> line.split('\t').also { require(it.size == 5) } }
                        .groupBy { it[0] to it[1] }
                } else {
                    null
                }
            InstrumentationRegistry.getInstrumentation().runOnMainSync { ImePerf.refresh() }
            if (replay == null && grammar != null && "30" in models) {
                val model = File(context.filesDir, "songyan_lm_30m_q4.sylm")
                val layout = KeyboardLayoutKind.QWERTY26
                keyboard(source, deployment.compiledDir, PINYIN, layout, model, grammar, multiline = true) { host ->
                    // The editor may report the new selection only after the next key.
                    val firstWords = mutableListOf<String>()
                    for (separator in listOf("", "。", "\n")) {
                        host.setText("今天开会")
                        host.main { host.controller.setNeuralContext("今天开会") }
                        host.awaitIdle()
                        when (separator) {
                            "\n" -> host.tapControl(ControlKey.ENTER)
                            "。" -> host.tap(separator)
                        }
                        host.assertText("今天开会$separator")
                        host.pressLetters(layout, "dsj")
                        firstWords += host.barLabels().first()
                        repeat(3) { host.tapControl(ControlKey.DELETE) }
                    }
                    assertEquals(listOf("的时间", "电视剧", "电视剧"), firstWords)
                }
            }
            if (replay == null) {
                // A private editor can be the last client of the process-wide filter.
                val layout = KeyboardLayoutKind.MERGED14
                val privateField = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                lateinit var retired: EngineBackend
                keyboard(source, deployment.compiledDir, FLYPY, layout, null, grammar, privateField) { host ->
                    assertTrue(host.backend.learningSuppressionIntact)
                    retired = host.backend
                }
                keyboard(source, deployment.compiledDir, FLYPY, layout, null, grammar) { host ->
                    host.selectDoublePinyinAlternative(layout)
                    // A queued press can complete after its editor has closed.
                    retired.setPendingKeyCount(4)
                    runBlocking {
                        for (key in "audmqu") host.backend.processKey(key.toString())
                        val candidates = host.backend.readCandidates(0, 9).map { it.text }
                        assertTrue(candidates.toString(), "充电器" in candidates)
                    }
                }
            }
            for (size in listOf("") + models) {
                val model = size.takeIf(String::isNotEmpty)?.let { File(context.filesDir, "songyan_lm_${it}m_q4.sylm") }
                for (scheme in SCHEMES) {
                    for (layout in KeyboardLayoutKind.entries) {
                        val rows = replay?.get(scheme to layout.wire)
                        if (replay != null && rows == null) continue
                        if (ImePerf.isLogging) {
                            Log.d(ImePerf.TAG, "fixture $scheme ${layout.wire} model=${size.ifEmpty { "off" }}")
                        }
                        keyboard(source, deployment.compiledDir, scheme, layout, model, grammar) { host ->
                            if (rows != null) {
                                host.replayRankings(size, rows)
                                return@keyboard
                            }
                            host.selectMixedPhrase(scheme, layout)
                            if (scheme == FLYPY) host.undoFirstReading(layout)
                            if (scheme != PINYIN) {
                                host.selectDoublePinyinAlternative(layout)
                            }
                            if (scheme == MSPY) {
                                host.typeMicrosoftIng(layout)
                                return@keyboard
                            }
                            val keys =
                                when (scheme) {
                                    PINYIN -> "nihao"
                                    FLYPY -> "nihc"
                                    else -> "nihk"
                                }
                            host.pressLetters(layout, keys)
                            host.tapControl(ControlKey.DELETE)
                            host.pressLetters(layout, keys.takeLast(1))
                            val name = "$scheme ${layout.wire} $size"
                            assertTrue("$name ${host.barLabels()}", host.await { "你好" in host.barLabels() })
                            assertTrue("$name ${host.text()}", host.text().none(Char::isDigit))
                            host.tapBar("你好")
                            host.assertText("你好")
                            host.clearEditor()
                            if (scheme == PINYIN &&
                                layout in listOf(KeyboardLayoutKind.QWERTY26, KeyboardLayoutKind.PHONE9)
                            ) {
                                host.pressLetters(layout, "n")
                                val key = if (layout == KeyboardLayoutKind.PHONE9) "GHI 4" else "i"
                                val typed = {
                                    val snapshot = host.backend.currentSnapshot()
                                    snapshot.rawInput.length
                                }
                                val shown = host.hold(key, PRESS_MS) { typed() }
                                assertEquals("$name typed before the finger lifted", 2, shown)
                                assertEquals(name, 2, typed())
                                host.main { host.controller.discardComposition() }
                            }
                            if (scheme == PINYIN && layout == KeyboardLayoutKind.QWERTY26) {
                                // Only the first word is abbreviated; it must not be taken for a stray key.
                                host.pressLetters(layout, "hyongdeya")
                                assertTrue(
                                    "$name ${host.barLabels()}",
                                    host.await { host.barLabels().firstOrNull() == "好用的呀" },
                                )
                                host.assertText("h yong de ya")
                                host.tapBar("好用的呀")
                                host.assertText("好用的呀")
                                host.clearEditor()
                            }
                            if (scheme == PINYIN &&
                                layout == KeyboardLayoutKind.MERGED18 &&
                                model != null &&
                                grammar != null
                            ) {
                                host.selectPinyinTerm(layout, "niho", "你好")
                                host.pressLetters(layout, "buzhid")
                                val completed = host.await { host.barLabels().firstOrNull() == "不知道" }
                                assertTrue("$name ${host.barLabels()}", completed)
                                host.tapControl(ControlKey.ENTER)
                                host.assertText("不知道")
                                host.clearEditor()
                            }
                            when {
                                scheme == PINYIN && layout == KeyboardLayoutKind.PHONE9 -> {
                                    host.digits("548464")
                                    host.selectArcade()
                                    if (model != null) {
                                        repeat(2) {
                                            host.clearEditor()
                                            host.digits("548464")
                                            host.selectArcade()
                                        }
                                        host.clearEditor()
                                        host.digits("548464")
                                        assertTrue(name, host.await { host.barLabels().firstOrNull() == "机厅" })
                                        host.tapControl(ControlKey.SPACE)
                                        host.assertText("机厅")
                                        host.clearEditor()
                                        host.selectPinyinTerm(layout, "zhetaijiqidecpuyizhizaimanzai", "这台机器的CPU一直在满载")
                                    }
                                }
                                scheme == PINYIN && layout == KeyboardLayoutKind.QWERTY26 -> {
                                    host.pressLetters(layout, "jintain")
                                    assertTrue(host.backend.isNativeImeActive)
                                    assertTrue(host.barLabels().toString(), host.await { "今天" in host.barLabels() })
                                    host.tapBar("今天")
                                    host.assertText("今天")
                                    host.clearEditor()
                                    host.selectPinyinTerm(layout, "zhdzhydsh", "值得注意的是")
                                    if (model != null) {
                                        host.selectPinyinTerm(layout, "yzm", "验证码")
                                        if (grammar != null) host.selectPinyinTerm(layout, "jttqzhbc", "今天天气真不错")
                                    }
                                }
                                else -> {
                                    host.pressLetters(layout, if (scheme == PINYIN) "zhongguo" else "vsgo")
                                    assertTrue("$name ${host.barLabels()}", host.await { "中国" in host.barLabels() })
                                    if (layout == KeyboardLayoutKind.QWERTY26) {
                                        host.tapBar("中国")
                                    } else {
                                        assertEquals(name, "中国", host.barLabels().first())
                                        host.tapControl(ControlKey.ENTER)
                                    }
                                    host.assertText("中国")
                                }
                            }
                        }
                    }
                }
            }
            if ("30" in models && grammar != null && replay == null) {
                val model = File(context.filesDir, "songyan_lm_30m_q4.sylm")

                fun checkRefresh(
                    scheme: String,
                    layout: KeyboardLayoutKind,
                    keys: String,
                    action: RefreshAction,
                ) {
                    if (ImePerf.isLogging) Log.d(ImePerf.TAG, "fixture refresh ${layout.wire} model=30")
                    val gate = DeferredRefresh()
                    keyboard(source, deployment.compiledDir, scheme, layout, model, grammar, gate = gate) { host ->
                        host.confirmDuringRefresh(keys, gate, action)
                    }
                }

                checkRefresh(PINYIN, KeyboardLayoutKind.MERGED14, "mubbabaaa", RefreshAction.TAP)
                checkRefresh(PINYIN, KeyboardLayoutKind.MERGED14, "mubbabaaa", RefreshAction.SPACE)
                checkRefresh(PINYIN, KeyboardLayoutKind.MERGED18, "xiyiaaa", RefreshAction.ENTER)
                checkRefresh(FLYPY, KeyboardLayoutKind.MERGED14, "ugjuaaa", RefreshAction.SPACE)
                checkRefresh(PINYIN, KeyboardLayoutKind.MERGED14, "qudaoaaa", RefreshAction.SECOND_PAGE)
                checkRefresh(PINYIN, KeyboardLayoutKind.MERGED18, "xiyiaaa", RefreshAction.KEEP_TYPING)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun fullKeyboardConfirmsTheVisibleWordAndKeepsEnterForRawInput() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("30" in args.getString("pinyinModels").orEmpty().split(','))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = File(context.filesDir, "songyan_lm_30m_q4.sylm")
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "pinyin").toFile()
        try {
            // An imported full keyboard uses the delayed Rime filter even with a 26-key layout.
            val source = File(root, "source").apply { mkdirs() }
            val work = File(root, "deploy").apply { mkdirs() }
            File(source, "default.yaml").writeText("config_version: '1'\nschema_list:\n  - schema: regular_pinyin\n")
            File(source, "regular_pinyin.schema.yaml").writeText(
                """
                schema: {schema_id: regular_pinyin, name: Plain, version: "1"}
                engine:
                  processors: [speller, selector, navigator, express_editor]
                  segmentors: [abc_segmentor, fallback_segmentor]
                  translators: [script_translator]
                  filters: [uniquifier, songyan_lm_filter]
                speller: {alphabet: abcdefghijklmnopqrstuvwxyz}
                translator: {dictionary: words, prism: regular_pinyin, max_sentences: 5, enable_user_dict: false}
                """.trimIndent(),
            )
            File(source, "words.dict.yaml").writeText(
                "---\nname: words\nversion: '1'\nsort: by_weight\nuse_preset_vocabulary: false\n...\n" +
                    "西医\txi yi\t200\n洗衣\txi yi\t199\n啊\ta\t1\n",
            )
            val deployment = runBlocking { RimeDeployment.deploy(source, work) }
            check(deployment.success) { deployment.lastError.orEmpty() }
            for (action in listOf(RefreshAction.RAW_ENTER, RefreshAction.SPACE, RefreshAction.TAP)) {
                val gate = DeferredRefresh()
                keyboard(
                    source,
                    deployment.compiledDir,
                    "regular_pinyin",
                    KeyboardLayoutKind.QWERTY26,
                    model,
                    null,
                    gate = gate,
                ) {
                    it.confirmDuringRefresh("xiyiaaa", gate, action)
                }
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private enum class RefreshAction { TAP, SPACE, ENTER, RAW_ENTER, SECOND_PAGE, KEEP_TYPING }

    // Hold only the delivery to the UI. The engine has already reordered the real menu.
    private class DeferredRefresh {
        val ranked = CompletableDeferred<EngineSnapshot>()
        val resume = CompletableDeferred<Unit>()

        fun wrap(engine: EngineBackend): EngineBackend =
            object : EngineBackend by engine {
                override suspend fun setProperty(
                    name: String,
                    value: String,
                ): EngineSnapshot? {
                    val snapshot = engine.setProperty(name, value)
                    if (name == TIER3_TRIGGER_PROPERTY && snapshot != null) {
                        ranked.complete(snapshot)
                        resume.await()
                    }
                    return snapshot
                }
            }
    }

    private fun FeatureHost.confirmDuringRefresh(
        keys: String,
        gate: DeferredRefresh,
        action: RefreshAction,
    ) {
        main {
            controller.tier3PauseDelayMs = 60_000L
            for (char in keys) controller.enqueueKey(LayoutAction(LayoutActionKind.CODE, char.toString()))
        }
        assertTrue(await { main2 { controller.session?.snapshot?.rawInput == keys } })
        // Queueing all three at once would suppress scoring even before the third backspace.
        repeat(3) { n ->
            main { controller.enqueueKey(LayoutAction(LayoutActionKind.BACKSPACE)) }
            assertTrue(await { main2 { controller.session?.snapshot?.rawInput == keys.dropLast(n + 1) } })
        }
        if (action == RefreshAction.SECOND_PAGE) tapBar(string(R.string.ime_expand))
        main {
            controller.tier3PauseDelayMs = 0L
            controller.scheduleTier3PauseTriggerIfEligible(afterBackspace = true)
        }
        val ranked = runBlocking { withTimeout(3_000) { gate.ranked.await() } }
        val displayed = barLabels()
        val next = CompletableDeferred<String>()
        val shown: String
        try {
            // A dictionary update can leave the first item on page two in place.
            // Tap a visible slot whose text has actually changed on that page.
            val secondPage = action == RefreshAction.SECOND_PAGE
            val start = if (secondPage) ranked.pageSize else 0
            val count = if (secondPage) ranked.pageSize else 1
            val refreshed = runBlocking { backend.readCandidates(start, count) }
            val changed =
                refreshed.indices.firstOrNull { offset ->
                    start + offset < displayed.size && displayed[start + offset] != refreshed[offset].text
                }
            val index =
                start +
                    checkNotNull(changed) {
                        "No visible candidate changed for $keys on page ${if (secondPage) 2 else 1}"
                    }
            shown = displayed[index]
            when (action) {
                RefreshAction.TAP, RefreshAction.SECOND_PAGE -> main { touchItem(CandidateBarView::class.java, index) }
                RefreshAction.SPACE, RefreshAction.ENTER, RefreshAction.RAW_ENTER -> {
                    val key = if (action == RefreshAction.SPACE) LayoutActionKind.SPACE else LayoutActionKind.ENTER
                    val cell = actionIndex { it.type == key }
                    main { touchItem(KeyboardView::class.java, cell) }
                }
                RefreshAction.KEEP_TYPING ->
                    main {
                        controller.enqueueKey(LayoutAction(LayoutActionKind.CODE, "a"))
                        controller.enqueue {
                            val menu = checkNotNull(controller.session).snapshot
                            next.complete(menu.candidates.first().text)
                        }
                        controller.enqueueKey(LayoutAction(LayoutActionKind.SPACE))
                    }
            }
        } finally {
            gate.resume.complete(Unit)
        }
        if (action == RefreshAction.KEEP_TYPING) {
            val latest = runBlocking { withTimeout(3_000) { next.await() } }
            assertTrue(latest != shown)
            assertText(latest)
        } else if (action == RefreshAction.RAW_ENTER) {
            assertText(keys.dropLast(3))
        } else {
            assertText(shown)
        }
    }

    private fun FeatureHost.replayRankings(
        model: String,
        rows: List<List<String>>,
    ) = runBlocking {
        val status = StringBuilder()
        for ((scheme, layout, id, keys, target) in rows) {
            backend.cancelComposition()
            for ((index, key) in keys.withIndex()) {
                backend.setPendingKeyCount(keys.lastIndex - index)
                backend.processKey(key.toString())
            }
            val words = backend.readCandidates(0, 24).map { it.text }
            val rank = words.indexOf(target) + 1
            val fields = listOf("replay", model.ifEmpty { "off" }, scheme, layout, id, rank, words.firstOrNull())
            status.appendLine(fields.joinToString("\t"))
        }
        val result = Bundle().apply { putString("stream", status.toString()) }
        InstrumentationRegistry.getInstrumentation().sendStatus(2, result)
    }

    private fun FeatureHost.clearEditor() {
        setText("")
        // The service also clears neural context when the caret returns to zero.
        main { controller.setNeuralContext("") }
        awaitIdle()
    }

    private fun FeatureHost.selectPinyinTerm(
        layout: KeyboardLayoutKind,
        spelling: String,
        target: String,
    ) {
        pressLetters(layout, spelling)
        val found = await { target in barLabels() }
        assertTrue("$spelling ${barLabels()}", found)
        tapBar(target)
        assertText(target)
        clearEditor()
    }

    private fun FeatureHost.selectMixedPhrase(
        scheme: String,
        layout: KeyboardLayoutKind,
    ) {
        val keys =
            when (layout) {
                KeyboardLayoutKind.MERGED14 -> "qodeauetag"
                KeyboardLayoutKind.MERGED18 -> "wiswairraf"
                KeyboardLayoutKind.PHONE9 -> if (scheme != PINYIN) "9633247824" else return
                else -> return
            }
        pressLetters(layout, keys)
        val target = "我的AirTag"
        val found = await { target in barLabels() }
        assertTrue("$scheme ${layout.wire} ${barLabels()}", found)
        tapBar(target)
        assertText(target)
        clearEditor()
    }

    private fun FeatureHost.undoFirstReading(layout: KeyboardLayoutKind) {
        if (layout != KeyboardLayoutKind.MERGED14 && layout != KeyboardLayoutKind.MERGED18) return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val row = ReadingRowView::class.java
        val ni = context.getString(R.string.ime_reading_lock, "ni")
        pressLetters(layout, "ni")
        val original = backend.currentSnapshot().rawInput
        assertTrue(labelsOf(row).toString(), await { ni in labelsOf(row) })
        tap(ni, row)
        pressLetters(layout, "hc")
        assertTrue(barLabels().toString(), await { "你好" in barLabels() })
        assertTrue(text(), text().none(Char::isDigit))
        // Delete both keys of hao, then undo the earlier choice without eating a key of ni.
        repeat(3) { tapControl(ControlKey.DELETE) }
        assertEquals(original, backend.currentSnapshot().rawInput)
        assertTrue(labelsOf(row).toString(), await { ni in labelsOf(row) })
        tapControl(ControlKey.DELETE)
        pressLetters(layout, "i")
        assertEquals(original, backend.currentSnapshot().rawInput)
        tap(ni, row)
        pressLetters(layout, "hc")
        tapBar("你好")
        assertText("你好")
        clearEditor()
    }

    private fun FeatureHost.selectDoublePinyinAlternative(layout: KeyboardLayoutKind) {
        val keys =
            when (layout) {
                KeyboardLayoutKind.MERGED14 -> "audmqu"
                KeyboardLayoutKind.MERGED18 -> "sismqi"
                else -> return
            }
        // Swapping the first pair is also a valid spelling. Preserve both choices.
        pressLetters(layout, keys)
        val found =
            await {
                val words = barLabels()
                "四点起" in words && "充电器" in words
            }
        assertTrue("${layout.wire} ${barLabels()}", found)
        tapBar("充电器")
        assertText("充电器")
        clearEditor()
    }

    private fun FeatureHost.typeMicrosoftIng(layout: KeyboardLayoutKind) {
        val initial = labelsOf(KeyboardView::class.java)
        pressLetters(layout, "t")
        if (InstrumentationRegistry.getArguments().getString("songyanScreenshots") == "true") {
            lateinit var image: Bitmap
            main {
                val view = controller.view
                image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(image))
            }
            context.filesDir.resolve("mspy-${layout.wire}.png").outputStream().use {
                image.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            image.recycle()
        }
        when (layout) {
            KeyboardLayoutKind.QWERTY26 -> {
                assertEquals(initial.toString(), 1, initial.count { it == ";" })
                assertEquals(initial.indexOf("l") + 1, initial.indexOf(";"))
                pressKey(";")
            }
            KeyboardLayoutKind.PHONE9 -> tap("ing")
            else -> {
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                tap(context.getString(R.string.ime_reading_pick, "ing"), ReadingRowView::class.java)
            }
        }
        assertTrue("${layout.wire} ${barLabels()}", await { "听" in barLabels() })
        tapBar("听")
        assertText("听")
    }

    private fun FeatureHost.pressLetters(
        layout: KeyboardLayoutKind,
        keys: String,
    ) {
        val fold = layout.compactFold
        val labels = labelsOf(KeyboardView::class.java)
        for (letter in keys) {
            val code = fold?.map?.get(letter) ?: letter
            if (code.isDigit()) {
                pressKey(PHONE_LABELS[code - '2'], prefix = true)
            } else {
                val key = labels.first { it.length in 1..2 && code in it && it.all { c -> c in 'a'..'z' } }
                pressKey(key)
            }
        }
    }

    private suspend fun buildCompactSchemas(
        engine: RimeEngine,
        work: File,
    ) {
        val build = File(work, "build")
        val adapters = mutableListOf<KeyboardResourceSet.EncodingAdapter>()
        val dictionaries =
            build
                .listFiles()
                .orEmpty()
                .mapNotNull { file -> file.name.takeIf { it.endsWith(".table.bin") }?.removeSuffix(".table.bin") }
                .toSet()
        for (source in SCHEMES) {
            val json = requireNotNull(engine.sourceProjectionJson(source))
            val projection = requireNotNull(CompactSchemaAdapter.SourceProjection.decode(json.toByteArray()))
            val compiled = File(build, "$source.schema.yaml").readBytes()
            val plan =
                CompactSchemaAdapter.CompanionPlan(
                    compiled,
                    source,
                    projection,
                    engine.schemaValue(source, "translator/delimiter")
                        ?: engine.schemaValue(source, "speller/delimiter"),
                )
            for (layout in KeyboardLayoutKind.entries) {
                val fold = layout.compactFold ?: continue
                val companion = CompactSchemaAdapter.identifier(source, fold)
                val aux = CompactSchemaAdapter.auxiliaryPrismCompanions(compiled, source, fold, dictionaries)
                val prisms =
                    aux.associate { item ->
                        val file = File(work, "${item.schemaId}.schema.yaml")
                        file.writeBytes(item.body)
                        check(engine.deploySchemaFile(file))
                        item.namespace to item.schemaId
                    }
                val schema = File(work, "$companion.schema.yaml")
                schema.writeBytes(requireNotNull(plan.companion(fold, prisms)))
                check(engine.deploySchemaFile(schema))
                adapters += KeyboardResourceSet.EncodingAdapter(source, companion, layout)
            }
        }
        File(build, EncodingAdapterRegistry.FILE_NAME).writeText(EncodingAdapterRegistry.encode(adapters))
    }

    // Supply only the recognizer output. Homophones come from the deployed engine and loaded model.
    private class DictationFixture(
        private val text: String,
        private val alternatives: String? = null,
    ) : VoiceInputHost by VoiceInputHost.NONE {
        override fun isOnDevice(id: String): Boolean = id == "offline"

        override fun hasMicrophonePermission(): Boolean = true

        override suspend fun startRecording(onPcm: ((ByteArray) -> Unit)?): VoiceInputProblem? {
            onPcm?.invoke(ByteArray(640))
            return null
        }

        override suspend fun stopRecording(): VoiceRecordingResult = VoiceRecordingResult.Streamed

        override suspend fun transcribeOnDevice(
            id: String,
            singleWord: Boolean,
            audio: Flow<ByteArray>,
            previewActive: () -> Boolean,
            receivedBytes: () -> Int,
            onAlternatives: ((String) -> Unit)?,
            onPreview: suspend (String) -> Unit,
        ): String {
            audio.collect {}
            alternatives?.let { onAlternatives?.invoke(it) }
            return text
        }
    }

    private fun FeatureHost.checkDictationOrder(rescored: Boolean) {
        suspend fun first(prefix: String): String {
            val text = "${prefix}权里。"
            val change = backend.voiceChoices(text, prefix.length, prefix.length + 2).first()
            return text.replaceRange(change.start, change.end, change.replacement)
        }
        runBlocking {
            val draft = "🙂深真。"
            val city = backend.voiceChoices(draft, 3, 4).first { it.label == "深圳" }
            assertEquals("圳", city.replacement)
            assertEquals("🙂深圳。", draft.replaceRange(city.start, city.end, city.replacement))
            assertEquals("每个公民都有投票的权利。", first("每个公民都有投票的"))
            val expected = if (rescored) "权力" else "权利"
            assertEquals("他手中掌握很大的$expected。", first("他手中掌握很大的"))
            val sentence = "医生挽救了他的声命。"
            val start = sentence.indexOf("声命")
            val changes = backend.voiceChoices(sentence, start, start + 2)
            val sentences = changes.map { sentence.replaceRange(it.start, it.end, it.replacement) }
            assertEquals("医生挽救了他的生命。", sentences.first())
            assertTrue(sentences.none { it.contains("她的生命") || it.contains("它的生命") })
        }
    }

    private fun FeatureHost.startReview(): VoiceInputController {
        val voice = controller.voiceInput
        main {
            voice.reviewBeforeCommit = true
            voice.onPressed()
        }
        assertTrue(await { main2 { voice.isRecording() } })
        main { voice.onPressed() }
        assertTrue(await { main2 { voice.state == VoiceInputController.State.REVIEWING } })
        return voice
    }

    private fun FeatureHost.button(label: String): Button =
        controller.frame.descendants
            .filterIsInstance<VoiceReviewPanel>()
            .single()
            .descendants
            .filterIsInstance<Button>()
            .single { it.text.toString() == label }

    private fun FeatureHost.undoReview() {
        val label = string(R.string.ime_tool_panel_undo)
        requireNotNull(controller.voiceReviewPanel)
            .descendants
            .filterIsInstance<ImageButton>()
            .single { it.contentDescription == label }
            .performClick()
    }

    private fun FeatureHost.chooseCantoneseWord() {
        pressLetters(KeyboardLayoutKind.QWERTY26, "hoenggong")
        assertTrue(await { "香港" in barLabels() })
        tapBar("香港")
        assertText("香港")
        val voice = startReview()
        main {
            val lastWord = requireNotNull(voice.review).words.last()
            button(lastWord.text).performClick()
        }
        runBlocking { controller.awaitIdle() }
        main {
            val draft = requireNotNull(voice.review)
            button("飲茶").performClick()
            assertEquals("我哋去飲茶", draft.text)
            undoReview()
            assertEquals("我哋去飲查", draft.text)
            assertEquals("香港", field.text.toString())
            button(draft.words.last().text).performClick()
            button(draft.words.last().text).performClick()
        }
        runBlocking { controller.awaitIdle() }
        main {
            button("飲茶").performClick()
            button(string(R.string.ime_voice_review_insert)).performClick()
        }
        assertText("香港我哋去飲茶")
        main { voice.undo() }
        assertText("香港")
        runBlocking {
            backend.setOption("simplification", true)
            val draft = "我哋去饮查"
            val choice = backend.voiceChoices(draft, 4, 5).first { it.label == "饮茶" }
            assertEquals("我哋去饮茶", draft.replaceRange(choice.start, choice.end, choice.replacement))
        }
    }

    private fun FeatureHost.chooseDictationWord(privateField: Boolean = false) {
        val voice = startReview()
        val initial = backend.currentSnapshot()
        main { button("深真").performClick() }
        runBlocking { controller.awaitIdle() }
        assertEquals(initial, backend.currentSnapshot())
        main {
            assertTrue(button("深贞").isEnabled)
            if (privateField) {
                assertTrue(requireNotNull(voice.review).keyboardChoices.isEmpty())
                return@main
            }
            button("深圳").performClick()
            assertTrue(button("深圳").isSelected)
            undoReview()
            assertTrue(button("深真").isSelected)
            assertEquals("", field.text.toString())
            button("深真").performClick()
            button("深真").performClick()
            controller.startInput(EditorPolicy.from(info))
        }
        if (privateField) return
        runBlocking { controller.awaitIdle() }
        main {
            assertEquals(null, voice.review)
            assertTrue(controller.frame.descendants.none { it is VoiceReviewPanel })
            assertEquals("", field.text.toString())
        }
    }

    private fun keyboard(
        source: File,
        build: File,
        scheme: String,
        layout: KeyboardLayoutKind,
        model: File?,
        grammar: File?,
        imeOptions: Int = 0,
        gate: DeferredRefresh? = null,
        multiline: Boolean = false,
        voice: VoiceInputHost = VoiceInputHost.NONE,
        run: (FeatureHost) -> Unit,
    ) {
        val start = System.nanoTime()
        val backend =
            runBlocking {
                RimeEngineBackend.create(
                    source,
                    Files.createTempDirectory(source.parentFile!!.toPath(), "user").toFile(),
                    build,
                    RimeEngine.DEFAULT_APP_NAME,
                    "test",
                )
            }
        val opened = System.nanoTime()
        val host = FeatureHost(gate?.wrap(backend) ?: backend, layout.wire, scheme, voice)
        try {
            // The app attaches the model before the editor seeds the session's initial context.
            val loading = System.nanoTime()
            runBlocking {
                if (model == null) backend.unloadNeuralModel() else check(backend.loadNeuralModel(model))
            }
            if (grammar != null) runBlocking { check(backend.loadSongyanGrammar(grammar)) }
            if (ImePerf.isLogging) {
                val prepared = System.nanoTime()
                val loadMicros = if (model == null && grammar == null) 0 else (prepared - loading) / 1_000
                Log.d(
                    ImePerf.TAG,
                    "prepare_us=${(prepared - start) / 1_000} open_us=${(opened - start) / 1_000} " +
                        "model_load_us=$loadMicros",
                )
            }
            val flags = if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0
            host.start(inputType = InputType.TYPE_CLASS_TEXT or flags, imeOptions = imeOptions)
            assertTrue("Keyboard did not become ready", host.await { host.main2 { host.controller.ready } })
            // start() polls the editor for stability. Use the ready event and the next key_us,
            // not the elapsed time around the test driver's polling and touch injection.
            if (ImePerf.isLogging) Log.d(ImePerf.TAG, "first_key")
            run(host)
        } finally {
            host.close()
            runBlocking { backend.shutdown() }
        }
    }

    private companion object {
        const val PINYIN = "songyan_pinyin"

        /** How long a finger usually rests on a key; far below a long press. */
        const val PRESS_MS = 80L
        const val JYUTPING = "songyan_jyutping"
        const val PLAIN = "review_plain"
        const val FLYPY = "songyan_flypy"
        const val MSPY = "songyan_mspy"
        val SCHEMES = listOf(PINYIN, FLYPY, "songyan_double_pinyin", MSPY)
    }
}

private val PHONE_LABELS = listOf("ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ")

internal fun FeatureHost.digits(value: String) {
    for (key in value) tap(PHONE_LABELS[key - '2'], prefix = true)
}

internal fun FeatureHost.selectArcade(prefix: String = "") {
    assertTrue(backend.isNativeImeActive)
    assertTrue(await { "ji" in labelsOf(KeyboardView::class.java) })
    val composing = text().removePrefix(prefix)
    assertTrue(text(), composing.isNotEmpty() && composing.none(Char::isDigit))
    tap("ji")
    assertTrue(await { "ting" in labelsOf(KeyboardView::class.java) })
    tap("ting")
    assertTrue(barLabels().toString(), await { "机厅" in barLabels() })
    tapBar("机厅")
    assertText("${prefix}机厅")
}
