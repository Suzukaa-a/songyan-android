package app.songyan.ime.ime

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.content.CommonPhrase
import app.songyan.ime.content.SymbolCatalog
import app.songyan.ime.ime.panels.QuickContentPanelContent
import app.songyan.ime.ime.panels.QuickContentPanelDataSource
import app.songyan.ime.ime.panels.QuickInsertHost
import app.songyan.ime.ime.voice.VoiceInputHost
import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.keyboard.engine.PublishedKeyboard
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.layout.LayoutAction
import app.songyan.ime.layout.LayoutActionKind
import app.songyan.ime.layout.LayoutLanguageSwitchBehavior
import app.songyan.ime.layout.LayoutPageTarget
import app.songyan.ime.layout.UserKeyboards
import app.songyan.ime.rime.AssetTrees
import app.songyan.ime.rime.EngineOptionPreferences
import app.songyan.ime.rime.RimeDeployment
import app.songyan.ime.rime.RimeEngine
import app.songyan.ime.rime.RimeEngineBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import java.io.File

/**
 * The shipped engine with the bundled schemes, deployed once per [name]: [english] adds an English
 * dictionary to the full-pinyin scheme the way an imported scheme package mounts one, because the
 * bundled dictionary has no English words. [patch] edits the copied source tree before deployment.
 */
internal class DeployedEngine(
    name: String,
    english: Boolean,
    patch: (File) -> Unit = {},
) {
    val root: File
    val source: File
    val compiled: File

    init {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(context.cacheDir, "feature-engine-$name").also { it.deleteRecursively() }
        source = File(root, "source")
        AssetTrees.copy(context.assets, "rime/builtin", source)
        if (english) addEnglish(source)
        patch(source)
        val deployment =
            runBlocking {
                RimeDeployment.deploy(
                    sharedDataDir = source,
                    userDataDir = File(root, "deploy"),
                    appName = RimeEngine.DEFAULT_APP_NAME,
                    appVersion = "test",
                )
            }
        assertTrue("deployment failed: ${deployment.lastError}", deployment.success)
        assertNotEquals(0, deployment.schemaIds.size)
        compiled = deployment.compiledDir
    }

    /** [optionsDir] keeps the user's schema switch choices; a second backend over it is a restart. */
    fun backend(optionsDir: File? = null): EngineBackend {
        val user = File(root, "user-" + SystemClock.uptimeMillis())
        return runBlocking {
            RimeEngineBackend.create(
                source,
                user,
                compiled,
                RimeEngine.DEFAULT_APP_NAME,
                "test",
                optionPreferences = optionsDir?.let { EngineOptionPreferences(it) },
                optionResourceID = "test",
            )
        }
    }

    fun delete() {
        root.deleteRecursively()
    }

    private companion object {
        const val SOURCE_ID = "  schema_id: songyan_quanpin\n"
        const val DEPENDS_ON_ENGLISH = "  dependencies:\n    - english\n"
    }

    private fun addEnglish(source: File) {
        File(source, "english.dict.yaml").writeText(
            """
            # Rime dictionary
            ---
            name: english
            version: "1"
            sort: by_weight
            use_preset_vocabulary: false
            ...
            the	the	1000
            that	that	900
            then	then	800
            there	there	700
            thanks	thanks	600
            apple	apple	500
            """.trimIndent() + "\n",
        )
        // The way an imported package mounts one: a schema of its own that the main scheme depends on,
        // so the deployer compiles its dictionary, and a translator namespace that points at it.
        File(source, "english.schema.yaml").writeText(
            """
            schema:
              schema_id: english
              name: English
              version: "1"
            engine:
              processors:
                - speller
                - selector
                - express_editor
              segmentors:
                - abc_segmentor
              translators:
                - table_translator
            speller:
              alphabet: zyxwvutsrqponmlkjihgfedcba
            translator:
              dictionary: english
              enable_completion: true
              enable_sentence: false
              enable_user_dict: false
              initial_quality: 0.5
            """.trimIndent() + "\n",
        )
        val schema = File(source, "songyan_quanpin.schema.yaml")
        val patched =
            schema
                .readText()
                .replace("    - script_translator\n", "    - script_translator\n    - table_translator@english\n")
                .replace(SOURCE_ID, SOURCE_ID + DEPENDS_ON_ENGLISH)
                .trimEnd() +
                """

                english:
                  dictionary: english
                  enable_completion: true
                  enable_sentence: false
                  enable_user_dict: false
                  initial_quality: 0.5
                """.trimIndent() + "\n"
        assertNotEquals("the translators moved", schema.readText(), patched)
        schema.writeText(patched)
    }
}

private class Recording(
    target: InputConnection,
    private val events: MutableList<android.view.KeyEvent>,
) : android.view.inputmethod.InputConnectionWrapper(target, false) {
    override fun sendKeyEvent(event: android.view.KeyEvent): Boolean {
        events += event
        return super.sendKeyEvent(event)
    }
}

/** A keyboard control key by what it does, independent of the face the input language gives it. */
internal enum class ControlKey {
    SPACE,
    DELETE,
    ENTER,
    SHIFT,
    GLOBE,
    LANGUAGE_TOGGLE,
    RETURN_TO_LETTERS,
    CLEAR_INPUT,
}

/** An editor, the keyboard over the real engine and the editor wiring the input method service uses. */
internal class FeatureHost(
    val backend: EngineBackend,
    layout: String = "qwerty26",
    schemaID: String = "",
    private val voice: VoiceInputHost = VoiceInputHost.NONE,
) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context: Context = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var field: EditText
    lateinit var connection: InputConnection
    lateinit var info: EditorInfo
    lateinit var controller: KeyboardController
    val editor = EditorConnection { connection }
    val recentEmoji = mutableListOf<String>()

    /** Every key event the keyboard sent to the editor (the edit panel must send none for movement). */
    val keyEvents = mutableListOf<android.view.KeyEvent>()
    var backOwned = false

    /** Turns the copied-text chip on (off by default so earlier clipboard use never changes other tests). */
    var chips = false
    var chipTtlMs = ToolbarChipPolicy.DEFAULT_TTL_MS
    private var hostWidth = 0

    /** The app's quick-insert seam; null leaves the rows the panel has without it. */
    @Volatile var quickInsert: QuickInsertHost? = null

    /** The window the keyboard surface lives in, once [attachTo] was called. */
    private var attachedWindow: Activity? = null

    /** Clipboard history as the panel stored it; off like a fresh install. */
    @Volatile var clipboardEnabled = false

    @Volatile var clipboardEntries = emptyList<String>()

    /** What the symbol panel and the keyboard's symbol search look in; empty like a fresh install. */
    @Volatile var symbolCatalog = SymbolCatalog()

    /** The phrases the phrase panel and the keyboard's phrase search look in. */
    @Volatile var phrases = emptyList<CommonPhrase>()
    val recentSymbols = mutableListOf<String>()

    /** A stale full snapshot lets tests distinguish saved results from unrelated reloads. */
    @Volatile private var pinnedFullRead: QuickContentPanelContent? = null

    /** Freezes what full reads answer with as it is now. */
    fun pinFullReads() {
        pinnedFullRead =
            QuickContentPanelContent(
                symbolCatalog,
                recentSymbols.toList(),
                phrases,
                clipboardEntries,
                clipboardEnabled,
            )
    }

    private val data =
        object : QuickContentPanelDataSource {
            override suspend fun loadContent(): QuickContentPanelContent =
                pinnedFullRead
                    ?: QuickContentPanelContent(
                        symbolCatalog,
                        recentSymbols.toList(),
                        phrases,
                        clipboardEntries,
                        clipboardEnabled,
                    )

            override suspend fun setClipboardEnabled(enabled: Boolean) {
                clipboardEnabled = enabled
            }

            override suspend fun recordRecentSymbol(text: String): List<String> {
                recentSymbols.remove(text)
                recentSymbols.add(0, text)
                return recentSymbols.toList()
            }

            override suspend fun deleteClipboardEntry(text: String) {
                clipboardEntries = clipboardEntries.filterNot { it == text }
            }

            override suspend fun clearClipboard() {
                clipboardEntries = emptyList()
            }

            override suspend fun restoreClipboardEntry(
                text: String,
                index: Int,
            ) {
                if (text in clipboardEntries) return
                val updated = clipboardEntries.toMutableList()
                updated.add(index.coerceIn(0, updated.size), text)
                clipboardEntries = updated
            }

            override suspend fun restoreClipboardEntries(entries: List<String>) {
                clipboardEntries = (clipboardEntries + entries).distinct()
            }

            override suspend fun clearRecentSymbols() = Unit

            override suspend fun loadRecentEmoji(): List<String> = recentEmoji.toList()

            override suspend fun recordRecentEmoji(text: String) {
                recentEmoji.remove(text)
                recentEmoji.add(0, text)
            }
        }

    /** What the keyboard settings panel stored, as the settings app would read it back. */
    val oneHandFlow = MutableStateFlow("off")
    val keyHeightFlow = MutableStateFlow("standard")
    val colorModeFlow = MutableStateFlow("system")
    val hideToolbarFlow = MutableStateFlow(false)
    val toolbarLayoutFlow = MutableStateFlow("")
    val bottomGapFlow = MutableStateFlow<Int?>(0)
    val longPressFlow = MutableStateFlow<Int?>(null)
    val switchKeyFlow = MutableStateFlow(false)
    val keyFlickFlow = MutableStateFlow(FlickDirection.UP.wire)
    val doubleSpacePeriodFlow = MutableStateFlow(true)
    val commitUndoFlow = MutableStateFlow(false)

    /** The user's nine-key quick symbols as the store would hold them; empty is the default sequence. */
    val quickSymbolsFlow = MutableStateFlow("")

    /** What the keyboard asked of the system's input method machinery: "switch" or "pick". */
    val inputMethodCalls = mutableListOf<String>()

    private val inputMethods =
        object : InputMethodAccess {
            override fun options() = InputMethodOptions()

            override fun switchToOther() {
                inputMethodCalls += "switch"
            }

            override fun pick() {
                inputMethodCalls += "pick"
            }

            override fun startVoice() = false
        }

    /** How many times the keyboard asked to open the settings app. */
    var settingsOpened = 0

    /** The layouts the user turned off before keyboards were listed, as the store's `menuHiddenLayouts` holds them. */
    val hiddenLayoutsFlow = MutableStateFlow<Set<String>>(emptySet())
    val displayFontsFlow = MutableStateFlow(DisplayFontSpec.SYSTEM)

    /** The layout the keyboard in use names, as the store's `layout_definition_id` would hold it. */
    val layoutDefinitionFlow = MutableStateFlow<String?>(null)

    /** The keyboards the user edited in 我的键盘, as the store would hold them. */
    val myKeyboardsFlow = MutableStateFlow(UserKeyboards.Stored())

    /** The keyboard of the running input method on the bundled layout of [kind], as a menu chip names it. */
    fun keyboardOf(kind: KeyboardLayoutKind) = PublishedKeyboard(controller.schemaId, kind, kind.wire)

    private val preferences =
        object : KeyboardPreferencesSource {
            override val layoutId = MutableStateFlow(layout)
            override val activeSchemaId = MutableStateFlow(schemaID)
            override val oneHand = oneHandFlow
            override val keyHeight = keyHeightFlow
            override val bottomGapDp = bottomGapFlow
            override val longPressDelayMs = longPressFlow
            override val showSwitchKey = switchKeyFlow
            override val keyFlickDirection = keyFlickFlow
            override val doubleSpacePeriod = doubleSpacePeriodFlow
            override val commitUndo = commitUndoFlow
            override val voiceInputEnabled = MutableStateFlow(voice !== VoiceInputHost.NONE)
            override val voiceInputScriptId = MutableStateFlow("offline")
            override val t9QuickSymbols = quickSymbolsFlow
            override val colorMode = colorModeFlow
            override val hideIdleToolbar = hideToolbarFlow
            override val toolbarLayout = toolbarLayoutFlow
            override val menuHiddenLayouts = hiddenLayoutsFlow
            override val displayFonts = displayFontsFlow

            override suspend fun setOneHand(value: String) {
                oneHandFlow.value = value
            }

            override suspend fun setKeyHeight(value: String) {
                keyHeightFlow.value = value
            }

            override suspend fun setColorMode(value: String) {
                colorModeFlow.value = value
            }

            override suspend fun setLayoutId(id: String) {
                layoutId.value = id
            }

            override suspend fun setActiveSchemaId(id: String) {
                activeSchemaId.value = id
            }

            override val layoutDefinitionId = layoutDefinitionFlow
            override val myKeyboards = myKeyboardsFlow

            override suspend fun setKeyboard(keyboard: PublishedKeyboard) {
                activeSchemaId.value = keyboard.schemaID
                layoutId.value = keyboard.layout.wire
                layoutDefinitionFlow.value = keyboard.board
            }
        }

    fun string(id: Int): String = context.getString(id)

    /**
     * The test app has no focused window, so the system would refuse it the clipboard the way it refuses any
     * background app; the input method service is the default input method and always may read it.
     */
    fun allowClipboardReads() {
        instrumentation.uiAutomation.adoptShellPermissionIdentity("android.permission.READ_CLIPBOARD_IN_BACKGROUND")
        shellIdentityAdopted = true
    }

    private var shellIdentityAdopted = false

    fun clearClipboard() {
        context.getSystemService(android.content.ClipboardManager::class.java).clearPrimaryClip()
    }

    fun start(
        initial: String = "",
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        width: Int = context.resources.displayMetrics.widthPixels,
        imeOptions: Int = 0,
    ) {
        main {
            field = EditText(context)
            // Before Android 10 the text view's paste and copy actions act on the whole text unless it has focus.
            field.requestFocus()
            field.inputType = inputType
            field.imeOptions = imeOptions
            field.setText(initial)
            field.setSelection(initial.length)
            info = EditorInfo()
            connection = Recording(requireNotNull(field.onCreateInputConnection(info)), keyEvents)
            controller =
                KeyboardController(
                    context,
                    scope,
                    editor.keyboardCallbacks(
                        action = { editor.performAction(EditorPolicy.from(info), info.actionId) },
                        onCommitted = { controller.onTextInserted() },
                        panelsChanged = { backOwned = it },
                        openSettings = { settingsOpened++ },
                        clipboard = context.getSystemService(android.content.ClipboardManager::class.java),
                        inputMethods = inputMethods,
                    ),
                    preferences,
                    voiceInputHost = voice,
                    quickContentDataSource = data,
                    quickInsert = quickInsert,
                    copiedChipSource =
                        if (chips) {
                            CopiedChipSource(
                                context.getSystemService(android.content.ClipboardManager::class.java),
                                chipTtlMs,
                            )
                        } else {
                            null
                        },
                )
            hostWidth = width
            relayout()
            controller.bind(backend)
            val keep = editor.startInput(info, false)
            val policy = EditorPolicy.from(info)
            controller.configure(policy)
            controller.startInput(policy, keep)
            controller.onWindowShown()
        }
        awaitIdle()
    }

    fun relayout() {
        // An attached surface is laid out by its window; measuring it by hand would fight it.
        if (attachedWindow != null) return
        controller.view.measure(
            View.MeasureSpec.makeMeasureSpec(hostWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.AT_MOST),
        )
        controller.view.layout(0, 0, hostWidth, controller.view.measuredHeight)
    }

    /**
     * Shows the keyboard in [activity]'s window. Accessibility clients — UiAutomation among them —
     * only read a view tree attached to a window, and a view only announces a changed subtree from
     * one, so a test of what a screen reader reads must attach before it opens a panel.
     */
    fun attachTo(activity: Activity) {
        attachedWindow = activity
        main { activity.setContentView(controller.view) }
        assertTrue(
            "the window never laid the keyboard surface out",
            await {
                main2 {
                    controller.view.isAttachedToWindow &&
                        controller.view.width > 0 &&
                        controller.view.height > 0
                }
            },
        )
    }

    fun text(): String = main2 { field.text.toString() }

    fun selection(): Pair<Int, Int> = main2 { field.selectionStart to field.selectionEnd }

    fun setText(
        text: String,
        start: Int = text.length,
        end: Int = start,
    ) {
        main {
            field.setText(text)
            field.setSelection(start, end)
        }
        // The framework reports the selection to the input method; the test plays that part.
        main {
            editor.onUpdateSelection(0, 0, start, end, -1, -1)
        }
        awaitIdle()
    }

    fun tap(
        label: String,
        view: Class<out View> = KeyboardView::class.java,
        prefix: Boolean = false,
    ) {
        // The toolbar comes back once typing has rested, not in the frame that ends a word.
        if (view == ToolbarView::class.java) assertTrue(await { toolbarLabels().isNotEmpty() })
        main {
            val target = find(view)
            val labels = labels(target)
            val index = labels.indexOfFirst { if (prefix) it.startsWith(label) else it.equals(label, true) }
            assertTrue("no item '$label' in $labels", index >= 0)
            assertTrue(target.accessibilityNodeProvider.performAction(index, AccessibilityNodeInfo.ACTION_CLICK, null))
        }
        awaitIdle()
    }

    fun tapBar(label: String) = tap(label, CandidateBarView::class.java)

    /** Exercise hit testing and key dispatch, including the timing path skipped by accessibility clicks. */
    fun pressKey(
        label: String,
        prefix: Boolean = false,
    ) {
        main {
            val view = find(KeyboardView::class.java)
            val labels = labels(view)
            val index = labels.indexOfFirst { if (prefix) it.startsWith(label) else it.equals(label, true) }
            assertTrue("no key '$label' in $labels", index >= 0)
            touchItem(KeyboardView::class.java, index)
        }
        awaitIdle()
    }

    /** Send the down/up pair on the main thread without waiting for the engine queue. */
    fun touchItem(
        type: Class<out View>,
        index: Int,
    ) {
        val point = keyCenter(find(type), index)
        val start = SystemClock.uptimeMillis()
        touch(type, start, MotionEvent.ACTION_DOWN, point, start)
        touch(type, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, point, start)
    }

    /**
     * The virtual index of the first drawn key whose stable action matches [match]; -1 when the
     * action is not on screen. Keys are located by what they do, never by their current face: the
     * automatic key names follow the schema's input language, not the app UI language.
     */
    fun actionIndex(match: (LayoutAction) -> Boolean): Int =
        main2 {
            val view = find(KeyboardView::class.java)
            view.keys.indexOfFirst { match(it.action) }
        }

    fun hasAction(match: (LayoutAction) -> Boolean): Boolean = actionIndex(match) >= 0

    /** The real bounds of the first key whose action matches [match]. */
    fun actionBounds(match: (LayoutAction) -> Boolean): Rect =
        main2 {
            val view = find(KeyboardView::class.java)
            val index = view.keys.indexOfFirst { match(it.action) }
            assertTrue("no key matching the action among ${view.keys.map { it.action }}", index >= 0)
            Rect().also { view.accessibilityNodeProvider.createAccessibilityNodeInfo(index)!!.getBoundsInParent(it) }
        }

    /** The real bounds of every key whose action matches [match], in draw order. */
    fun actionBoundsOf(match: (LayoutAction) -> Boolean): List<KeyBounds> =
        main2 {
            val view = find(KeyboardView::class.java)
            view.keys.indices
                .filter { match(view.keys[it].action) }
                .map { view.bounds[it] }
        }

    fun tapAction(match: (LayoutAction) -> Boolean) {
        main {
            val view = find(KeyboardView::class.java)
            val index = view.keys.indexOfFirst { match(it.action) }
            assertTrue("no key matching the action among ${view.keys.map { it.action }}", index >= 0)
            assertTrue(view.accessibilityNodeProvider.performAction(index, AccessibilityNodeInfo.ACTION_CLICK, null))
        }
        awaitIdle()
    }

    fun tapAction(
        kind: LayoutActionKind,
        value: String? = null,
    ) = tapAction { it.type == kind && (value == null || it.value == value) }

    /** Taps the page switch key for [target] (123 / symbols / letters). */
    fun tapPage(target: LayoutPageTarget) = tapAction { it.pageSwitchTarget == target }

    fun tapNumbersPage() = tapPage(LayoutPageTarget.NUMERIC)

    fun tapSymbolsPage() = tapPage(LayoutPageTarget.SYMBOLS)

    fun tapControl(control: ControlKey) = tapAction(controlMatch(control))

    fun hasControl(control: ControlKey): Boolean = hasAction(controlMatch(control))

    fun controlBounds(control: ControlKey): Rect = actionBounds(controlMatch(control))

    fun <R> holdControl(
        control: ControlKey,
        holdMs: Long,
        observe: () -> R,
    ): R = holdAction(controlMatch(control), holdMs, observe)

    /** Holds the first key whose action matches [match], reads [observe] while down, then lifts it. */
    fun <R> holdAction(
        match: (LayoutAction) -> Boolean,
        holdMs: Long,
        observe: () -> R,
    ): R {
        var center = 0f to 0f
        main {
            val view = find(KeyboardView::class.java)
            val index = view.keys.indexOfFirst { match(it.action) }
            assertTrue("no key matching the action among ${view.keys.map { it.action }}", index >= 0)
            center = keyCenter(view, index)
        }
        val start = SystemClock.uptimeMillis()
        main { touch(KeyboardView::class.java, start, MotionEvent.ACTION_DOWN, center, start) }
        SystemClock.sleep(holdMs)
        val seen = main2(observe)
        main { touch(KeyboardView::class.java, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, center, start) }
        awaitIdle()
        return seen
    }

    /** Holds the first key whose action matches [match] past the long-press time, then lifts it. */
    fun longPressAction(match: (LayoutAction) -> Boolean) {
        var center = 0f to 0f
        main {
            val view = find(KeyboardView::class.java)
            val index = view.keys.indexOfFirst { match(it.action) }
            assertTrue("no key matching the action among ${view.keys.map { it.action }}", index >= 0)
            center = keyCenter(view, index)
        }
        val start = SystemClock.uptimeMillis()
        main { touch(KeyboardView::class.java, start, MotionEvent.ACTION_DOWN, center, start) }
        SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout() + LONG_HOLD_MARGIN_MS)
        main { touch(KeyboardView::class.java, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, center, start) }
        awaitIdle()
    }

    fun longPressControl(control: ControlKey) = longPressAction(controlMatch(control))

    private fun controlMatch(control: ControlKey): (LayoutAction) -> Boolean =
        when (control) {
            ControlKey.SPACE -> { action -> action.type == LayoutActionKind.SPACE }
            ControlKey.DELETE -> { action -> action.type == LayoutActionKind.BACKSPACE }
            ControlKey.ENTER -> { action -> action.type == LayoutActionKind.ENTER }
            ControlKey.SHIFT -> { action -> action.type == LayoutActionKind.SHIFT }
            ControlKey.GLOBE -> { action -> action.type == LayoutActionKind.GLOBE }
            ControlKey.LANGUAGE_TOGGLE ->
                { action -> action.type == LayoutActionKind.LANGUAGE_SWITCH && action.value == null }
            ControlKey.RETURN_TO_LETTERS ->
                { action ->
                    action.pageSwitchTarget == LayoutPageTarget.LETTERS ||
                        action.languageSwitchBehavior == LayoutLanguageSwitchBehavior.LETTERS
                }
            ControlKey.CLEAR_INPUT -> { action -> action.type == LayoutActionKind.CLEAR_INPUT }
        }

    private fun keyCenter(
        view: View,
        index: Int,
    ): Pair<Float, Float> {
        val bounds = Rect()
        view.accessibilityNodeProvider.createAccessibilityNodeInfo(index)!!.getBoundsInParent(bounds)
        return bounds.exactCenterX() to bounds.exactCenterY()
    }

    fun tapToolbar(label: String) = tap(label, ToolbarView::class.java)

    fun type(letters: String) = letters.forEach { tap(it.toString()) }

    fun labelsOf(type: Class<out View>): List<String> = main2 { findOrNull(type)?.let(::labels).orEmpty() }

    fun barLabels(): List<String> = labelsOf(CandidateBarView::class.java)

    fun toolbarLabels(): List<String> = labelsOf(ToolbarView::class.java)

    /** Holds a finger on one item of [type] past the long-press time, then lifts it. */
    fun longPress(
        label: String,
        type: Class<out View>,
    ) {
        var center = 0f to 0f
        main {
            val view = find(type)
            val labels = labels(view)
            val index = labels.indexOfFirst { it == label }
            assertTrue("no item '$label' in $labels", index >= 0)
            val bounds = Rect()
            view.accessibilityNodeProvider.createAccessibilityNodeInfo(index)!!.getBoundsInParent(bounds)
            center = bounds.exactCenterX() to bounds.exactCenterY()
        }
        val start = SystemClock.uptimeMillis()
        main { touch(type, start, MotionEvent.ACTION_DOWN, center, start) }
        SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout() + LONG_HOLD_MARGIN_MS)
        main { touch(type, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, center, start) }
        awaitIdle()
    }

    /** Holds a finger on one key for [holdMs], reads [observe] while it is still down, then lifts it. */
    fun <R> hold(
        label: String,
        holdMs: Long,
        observe: () -> R,
    ): R {
        var center = 0f to 0f
        main {
            val view = find(KeyboardView::class.java)
            val labels = labels(view)
            val index = labels.indexOfFirst { it.equals(label, true) }
            assertTrue("no key '$label' in $labels", index >= 0)
            val bounds = Rect()
            view.accessibilityNodeProvider.createAccessibilityNodeInfo(index)!!.getBoundsInParent(bounds)
            center = bounds.exactCenterX() to bounds.exactCenterY()
        }
        val start = SystemClock.uptimeMillis()
        main { touch(KeyboardView::class.java, start, MotionEvent.ACTION_DOWN, center, start) }
        SystemClock.sleep(holdMs)
        val seen = main2(observe)
        main { touch(KeyboardView::class.java, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, center, start) }
        awaitIdle()
        return seen
    }

    /**
     * Holds a key until its popup opens, then moves the finger by each offset (px, from the key's
     * centre) in turn, reading [observe] after every move, and lifts it at the last one.
     */
    fun <R> holdAndSlide(
        label: String,
        offsets: List<Pair<Float, Float>>,
        observe: () -> R,
    ): List<R> {
        var center = 0f to 0f
        main {
            val view = find(KeyboardView::class.java)
            val labels = labels(view)
            val index = labels.indexOfFirst { it.equals(label, true) }
            assertTrue("no key '$label' in $labels", index >= 0)
            val bounds = Rect()
            view.accessibilityNodeProvider.createAccessibilityNodeInfo(index)!!.getBoundsInParent(bounds)
            center = bounds.exactCenterX() to bounds.exactCenterY()
        }
        val start = SystemClock.uptimeMillis()
        main { touch(KeyboardView::class.java, start, MotionEvent.ACTION_DOWN, center, start) }
        SystemClock.sleep(android.view.ViewConfiguration.getLongPressTimeout() + LONG_HOLD_MARGIN_MS)
        var point = center
        val seen =
            offsets.map { (dx, dy) ->
                point = center.first + dx to center.second + dy
                main {
                    touch(
                        KeyboardView::class.java,
                        SystemClock.uptimeMillis(),
                        MotionEvent.ACTION_MOVE,
                        point,
                        start,
                    )
                }
                main2(observe)
            }
        main { touch(KeyboardView::class.java, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, point, start) }
        awaitIdle()
        return seen
    }

    private fun touch(
        type: Class<out View>,
        time: Long,
        action: Int,
        point: Pair<Float, Float>,
        downTime: Long,
    ) {
        val event = MotionEvent.obtain(downTime, time, action, point.first, point.second, 0)
        find(type).dispatchTouchEvent(event)
        event.recycle()
    }

    fun <R> main2(block: () -> R): R {
        var result: Any? = null
        main { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as R
    }

    fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    fun <V : View> find(type: Class<V>): V = requireNotNull(findOrNull(type)) { "no visible ${type.simpleName}" }

    fun <V : View> findOrNull(type: Class<V>): V? {
        relayout()

        fun search(view: View): V? {
            if (type.isInstance(view) && view.isShownIn(controller.view)) return type.cast(view)
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) search(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        return search(controller.view)
    }

    private fun View.isShownIn(root: View): Boolean {
        var current: View? = this
        while (current != null) {
            if (current.visibility != View.VISIBLE) return false
            if (current === root) return true
            current = current.parent as? View
        }
        return true
    }

    private fun labels(view: View): List<String> {
        val provider = view.accessibilityNodeProvider
        val result = ArrayList<String>()
        var id = 0
        while (true) {
            val node = provider.createAccessibilityNodeInfo(id) ?: break
            result += (node.contentDescription ?: node.text ?: "").toString()
            id++
            if (id > 600) break
        }
        return result
    }

    /** Nothing changes for a few polls: the keys queued so far were answered by the engine. */
    fun awaitIdle() {
        var last = ""
        var stable = 0
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        while (stable < STABLE_POLLS && SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            SystemClock.sleep(POLL_MS)
            var state = ""
            main { state = field.text.toString() + "|" + (findOrNull(CandidateBarView::class.java)?.let(::labels)) }
            if (state == last) stable++ else stable = 0
            last = state
        }
    }

    /**
     * Switches the running session to [schemaID]. The session is created after [start] returns, and
     * [awaitIdle] cannot see that, so the switch waits for it; a switch that did not take fails here
     * instead of leaving the test on the previous scheme.
     */
    fun selectSchema(schemaID: String) {
        assertTrue("the engine never became ready", await { main2 { controller.session != null && controller.ready } })
        main { runBlocking { controller.session?.selectSchema(schemaID) } }
        assertEquals("the selected scheme", schemaID, main2 { controller.session?.selectedSchemaID })
        awaitIdle()
    }

    /** Polls [condition] until it holds or the time is up; the last answer is the result. */
    fun await(condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(POLL_MS)
        }
        return condition()
    }

    fun assertText(expected: String) {
        await { text() == expected }
        assertEquals(expected, text())
    }

    fun close() {
        try {
            if (shellIdentityAdopted) instrumentation.uiAutomation.dropShellPermissionIdentity()
        } finally {
            closeController()
        }
    }

    private fun closeController() =
        main {
            if (::controller.isInitialized) controller.retire()
            scope.cancel()
        }

    companion object {
        const val TIMEOUT_MS = 5_000L
        const val POLL_MS = 40L
        const val STABLE_POLLS = 3
        const val LONG_HOLD_MARGIN_MS = 300L
    }
}
