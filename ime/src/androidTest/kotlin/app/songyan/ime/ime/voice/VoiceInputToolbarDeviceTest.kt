package app.songyan.ime.ime.voice

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.SurroundingText
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.ime.ControlKey
import app.songyan.ime.ime.DeployedEngine
import app.songyan.ime.ime.EditorConnection
import app.songyan.ime.ime.EditorPolicy
import app.songyan.ime.ime.FeatureHost
import app.songyan.ime.ime.KeyboardController
import app.songyan.ime.ime.KeyboardLayoutCatalog
import app.songyan.ime.ime.KeyboardPreferencesSource
import app.songyan.ime.ime.R
import app.songyan.ime.ime.ToolbarView
import app.songyan.ime.ime.keyboardCallbacks
import app.songyan.ime.ime.syncBand
import app.songyan.ime.keyboard.engine.Candidate
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.layout.BuiltinTemplateSchemas
import app.songyan.ime.keyboard.support.SettingsTarget
import app.songyan.ime.layout.BuiltinLayouts
import app.songyan.ime.layout.KeyboardComposition
import app.songyan.ime.layout.KeyboardCompositionKey
import app.songyan.ime.layout.LayoutAction
import app.songyan.ime.layout.LayoutActionKind
import app.songyan.ime.layout.LayoutInput
import app.songyan.ime.layout.LayoutKey
import app.songyan.ime.layout.LayoutKeyTitleMode
import app.songyan.ime.layout.LayoutOption
import app.songyan.ime.layout.LayoutRegistry
import app.songyan.ime.layout.LayoutRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole keyboard window chain for voice input, without the microphone: a real
 * [KeyboardController], the real toolbar view and its click routing, the real controller over a
 * platform [EditText] editor, and a stand-in host whose recording, permission answer and script are
 * controlled by the test.
 *
 * The hardware path (AudioRecord, RECORD_AUDIO, the script proxy) is covered by the app module's
 * voice device tests; this one proves the microphone appears in the toolbar exactly when voice is
 * on and a script is picked, that pressing it records, that a granted permission answer starts the
 * take it was waiting for, that a refused one leaves a message, that the host's cap transcribes a
 * take by itself, and that the undo slot takes the committed text back.
 */
@RunWith(AndroidJUnit4::class)
class VoiceInputToolbarDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val preferences = FakePreferences()
    private val messages = mutableListOf<String>()
    private val opened = mutableListOf<SettingsTarget>()

    private lateinit var activeConnection: InputConnection
    private val editor = EditorConnection { activeConnection }

    private inner class Field(
        val edit: EditText,
        val info: EditorInfo,
    )

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun field(
        text: String,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
    ): Field {
        lateinit var result: Field
        instrumentation.runOnMainSync {
            val edit = EditText(context)
            edit.setInputType(inputType)
            edit.setText(text)
            edit.setSelection(text.length)
            val info = EditorInfo()
            info.inputType = inputType
            info.packageName = context.packageName
            info.fieldId = 11
            info.initialSelStart = edit.selectionStart
            info.initialSelEnd = edit.selectionEnd
            activeConnection = requireNotNull(edit.onCreateInputConnection(info))
            result = Field(edit, info)
            editor.startInput(info, false)
        }
        return result
    }

    private fun controller(host: VoiceInputHost): KeyboardController {
        lateinit var created: KeyboardController
        instrumentation.runOnMainSync {
            created =
                KeyboardController(
                    context,
                    scope,
                    editor.keyboardCallbacks(action = { false }, openSettingsPage = { opened += it }),
                    preferences = preferences,
                    voiceInputHost = host,
                    onVoiceMessage = { messages += it },
                )
        }
        return created
    }

    private fun configure(
        controller: KeyboardController,
        target: Field,
        script: String? = "dictation",
    ) {
        instrumentation.runOnMainSync { controller.configure(EditorPolicy.from(target.info)) }
        preferences.scriptId.value = script
        preferences.enabled.value = true
    }

    private fun awaitAction(
        controller: KeyboardController,
        action: ToolbarView.Action,
    ): Boolean {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            if (controller.toolbar.actions.contains(action)) return true
            Thread.sleep(20)
        }
        return controller.toolbar.actions.contains(action)
    }

    private fun awaitText(
        target: Field,
        text: String,
    ) {
        val deadline = System.currentTimeMillis() + 6_000
        while (System.currentTimeMillis() < deadline && !target.edit.text.endsWith(text)) {
            instrumentation.waitForIdleSync()
            Thread.sleep(20)
        }
        assertTrue("the result must reach the editor, had: " + target.edit.text, target.edit.text.endsWith(text))
    }

    private fun awaitMessage(message: String) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && !messages.contains(message)) {
            instrumentation.waitForIdleSync()
            Thread.sleep(20)
        }
        assertTrue("the message must be shown: " + messages, messages.contains(message))
    }

    private fun offlineToolbar(
        host: FakeHost,
        target: Field,
    ): KeyboardController {
        val controller = controller(host)
        configure(controller, target, "offline")
        assertTrue(awaitAction(controller, ToolbarView.Action.VOICE_INPUT))
        instrumentation.runOnMainSync {
            controller.keyboard.longPressOverrideMs = 150
            controller.toolbar.layout(0, 0, 1200, 150)
        }
        return controller
    }

    private fun assertVoiceLabel(
        toolbar: ToolbarView,
        message: Int,
    ) {
        instrumentation.runOnMainSync {
            val index = toolbar.actionsForTest().indexOf(ToolbarView.Action.VOICE_INPUT)
            val item = requireNotNull(toolbar.accessibilityNodeProvider.createAccessibilityNodeInfo(index))
            assertEquals(context.getString(message), item.contentDescription.toString())
        }
    }

    private inner class Press(
        private val toolbar: ToolbarView,
    ) {
        private val down = SystemClock.uptimeMillis()
        private val distance = 64 * context.resources.displayMetrics.density
        private var x = 0f
        private var y = 0f

        init {
            instrumentation.runOnMainSync {
                val slot =
                    toolbar.actionsForTest().indexOfFirst {
                        it == ToolbarView.Action.VOICE_INPUT || it == ToolbarView.Action.VOICE_UNDO
                    }
                val bounds = Rect()
                val node = requireNotNull(toolbar.accessibilityNodeProvider.createAccessibilityNodeInfo(slot))
                node.getBoundsInScreen(bounds)
                assertFalse(bounds.isEmpty)
                x = bounds.exactCenterX()
                y = bounds.exactCenterY()
                send(MotionEvent.ACTION_DOWN)
            }
        }

        private fun send(action: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                toolbar.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }

        fun moveBy(dy: Float) {
            instrumentation.runOnMainSync {
                y += dy * distance
                send(MotionEvent.ACTION_MOVE)
            }
        }

        fun release(
            dx: Int = 0,
            dy: Int = 0,
        ) {
            instrumentation.runOnMainSync {
                x += dx * distance
                y += dy * distance
                if (dx != 0 || dy != 0) send(MotionEvent.ACTION_MOVE)
                send(MotionEvent.ACTION_UP)
            }
            instrumentation.waitForIdleSync()
        }
    }

    @Test
    fun predictionsKeepTheMicrophoneInItsOwnCellWithoutMovingTheWords() {
        val keyboard = offlineToolbar(FakeHost(), field("今天"))
        instrumentation.runOnMainSync {
            val row = keyboard.bandRow
            val bar = keyboard.candidates
            val mic = keyboard.toolbar

            fun layout() {
                row.measure(
                    View.MeasureSpec.makeMeasureSpec(1100, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST),
                )
                row.layout(0, 0, row.measuredWidth, row.measuredHeight)
            }

            bar.update(
                EngineSnapshot(
                    candidates = listOf(Candidate(0, "的"), Candidate(1, "我")),
                    isPrediction = true,
                ),
            )
            keyboard.bandIdle = false
            keyboard.syncBand()
            layout()
            assertEquals(View.VISIBLE, mic.visibility)
            assertEquals(View.VISIBLE, bar.visibility)
            assertEquals(listOf(ToolbarView.Action.VOICE_INPUT), mic.actionsForTest())
            // The words start and the expand control sits where they do without the microphone.
            val cell = bar.controlWidthPx.toInt()
            assertEquals(listOf(0, row.width), listOf(bar.left, bar.right))
            assertEquals(row.width - cell, bar.controlCells.single().left)
            assertEquals(listOf(row.width - 2 * cell, row.width - cell), listOf(mic.left, mic.right))
            assertTrue(bar.viewport.right <= mic.left)
            assertTrue("the microphone is drawn above the strip", row.indexOfChild(mic) > row.indexOfChild(bar))
            bar.setExpanded(true)
            layout()
            assertEquals(View.GONE, mic.visibility)
            assertEquals(row.width, bar.width)
            bar.collapse()
            layout()
            assertEquals(View.VISIBLE, mic.visibility)
        }
        val press = Press(keyboard.toolbar)
        assertVoiceLabel(keyboard.toolbar, R.string.ime_voice_opening)
        assertEquals(View.GONE, keyboard.candidates.visibility)
        press.release(dy = 1)
        assertEquals(View.VISIBLE, keyboard.candidates.visibility)
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun typingDuringHandsFreeDictationKeepsTheFirstKeyAndDiscardsTheTake() {
        val deployment = DeployedEngine("voice-typing", english = false)
        val mic = FakeHost()
        val host = FeatureHost(deployment.backend(), voice = mic)
        try {
            host.start()
            val keyboard = host.controller
            assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_INPUT))
            host.main {
                keyboard.keyboard.longPressOverrideMs = 150
                host.relayout()
            }
            val press = Press(keyboard.toolbar)
            assertTrue(host.await { host.main2 { mic.recording } })
            press.release(dy = -1)
            assertTrue(mic.recording)
            host.type("nihao")
            assertFalse(mic.recording)
            assertTrue(host.barLabels().toString(), host.await { "你好" in host.barLabels() })
            host.tapControl(ControlKey.SPACE)
            host.assertText("你好")
        } finally {
            host.close()
            kotlinx.coroutines.runBlocking { host.backend.shutdown() }
            deployment.delete()
        }
    }

    /** A board whose comma key dictates, whose G dictates when held and whose H lists it after a digit. */
    private fun withVoiceKeys(
        mic: FakeHost = FakeHost(),
        block: (FeatureHost, FakeHost) -> Unit,
    ) {
        val voice = LayoutAction(LayoutActionKind.VOICE)
        val rows =
            BuiltinLayouts.qwerty26.rows.map { row ->
                LayoutRow(
                    row.keys.map { key ->
                        when (key.action.value) {
                            "g" -> key.copy(longPress = listOf(LayoutOption("语音", voice)))
                            "h" ->
                                key.copy(
                                    longPress =
                                        listOf(LayoutOption("语音", voice), LayoutOption("6", LayoutAction.literal("6"))),
                                )
                            "p" -> LayoutKey("语音", action = voice, titleMode = LayoutKeyTitleMode.AUTOMATIC)
                            else -> key
                        }
                    },
                )
            }
        val board = BuiltinLayouts.qwerty26.copyWithId("voice-keys", "语音按键").copy(rows = rows)
        instrumentation.runOnMainSync {
            KeyboardLayoutCatalog.install(
                LayoutRegistry
                    .create()
                    .install(board.encoded())
                    .withComposition(
                        KeyboardComposition(mainLayoutID = board.id),
                        KeyboardCompositionKey(BuiltinTemplateSchemas.QUANPIN, LayoutInput.Builtin.QWERTY26).rawValue,
                    ),
            )
        }
        val deployment = DeployedEngine("voice-keys", english = false)
        val host = FeatureHost(deployment.backend(), voice = mic)
        try {
            // Nothing on the toolbar: the key has to bring its own recording row.
            host.hideToolbarFlow.value = true
            host.start()
            assertTrue(host.await { host.main2 { host.controller.voiceInput.available() } })
            host.main {
                host.controller.keyboard.longPressOverrideMs = 150
                host.relayout()
            }
            block(host, mic)
        } finally {
            host.close()
            kotlinx.coroutines.runBlocking { host.backend.shutdown() }
            deployment.delete()
            instrumentation.runOnMainSync { KeyboardLayoutCatalog.install(LayoutRegistry.create()) }
        }
    }

    private val voiceKey: (LayoutAction) -> Boolean = { it.type == LayoutActionKind.VOICE }

    @Test
    fun aDictationKeyRecordsWhileHeldAndShowsItWithoutAToolbarMicrophone() =
        withVoiceKeys { host, mic ->
            assertEquals(emptyList<ToolbarView.Action>(), host.controller.toolbar.actions)
            host.holdAction(voiceKey, 40) {}
            assertEquals("a tap opens nothing", 0, mic.starts)
            val shown =
                host.holdAction(voiceKey, 600) {
                    host.relayout()
                    mic.recording to host.controller.toolbar.actionsForTest()
                }
            assertEquals(true to listOf(ToolbarView.Action.VOICE_INPUT), shown)
            assertTrue(host.await { host.text() == "语音上屏" })
            assertEquals(1, mic.starts)
        }

    @Test
    fun holdingALetterDictatesOnlyWhenNothingIsBeingTyped() =
        withVoiceKeys { host, mic ->
            assertTrue(host.hold("g", 600) { mic.recording })
            assertTrue(host.await { host.text() == "语音上屏" })
            host.type("n")
            assertFalse(host.hold("g", 600) { mic.recording })
            assertTrue(
                host.barLabels().toString(),
                host.await { host.main2 { host.controller.candidates.snapshot.isComposing } },
            )
            assertEquals(1, mic.starts)
            assertEquals("语音上屏", host.text().take(4))
        }

    @Test
    fun aHeldLetterFollowsTheMicrophoneGestures() =
        withVoiceKeys { host, mic ->
            val step = 64 * context.resources.displayMetrics.density
            host.holdAndSlide("g", listOf(0f to step)) { }
            assertFalse(mic.recording)
            assertEquals("", host.text())
            host.holdAndSlide("g", listOf(0f to -step)) { }
            assertTrue("sliding up keeps listening", mic.recording)
            host.tapAction(voiceKey)
            assertFalse(mic.recording)
            assertTrue(host.await { host.text() == "语音上屏" })
        }

    @Test
    fun choosingDictationFromAListOfOptionsStartsAHandsFreeTake() =
        withVoiceKeys { host, mic ->
            host.hold("h", 600) { assertFalse(mic.recording) }
            assertTrue(host.await { host.main2 { mic.recording } })
            host.tapAction(voiceKey)
            assertTrue(host.await { host.text() == "语音上屏" })
        }

    @Test
    fun holdingTheOfflineMicrophoneWithoutPermissionAsksInPlaceAndWaitsForNextHold() {
        val target = field("你好")
        val host = FakeHost(permission = false, permissionResult = VoicePermissionResult.GRANTED)
        val keyboard = offlineToolbar(host, target)
        val first = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_tap_hint))
        first.release()
        assertEquals(1, host.waits)
        assertEquals("granting permission must not start recording after the finger left", 0, host.starts)
        assertFalse(host.recording)
        assertTrue(opened.isEmpty())
        assertEquals(context.getString(R.string.ime_voice_tap_hint), keyboard.toolbar.voiceStatus)

        messages.clear()
        val second = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        second.release()
        awaitText(target, host.transcript)
        assertEquals(1, host.starts)
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun refusingOrBlockingOfflineMicrophonePermissionShowsHintWithoutStartingRecording() {
        val target = field("你好")
        val deniedHost = FakeHost(permission = false, permissionResult = VoicePermissionResult.DENIED)
        val deniedKeyboard = offlineToolbar(deniedHost, target)
        val deniedPress = Press(deniedKeyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_permission_needed))
        deniedPress.release()
        assertEquals(1, deniedHost.waits)
        assertEquals(0, deniedHost.starts)
        assertTrue("normal denial must not leave the keyboard for settings", opened.isEmpty())
        instrumentation.runOnMainSync { deniedKeyboard.retire() }

        messages.clear()
        val blockedHost = FakeHost(permission = false, permissionResult = VoicePermissionResult.BLOCKED)
        val blockedKeyboard = offlineToolbar(blockedHost, target)
        val blockedPress = Press(blockedKeyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_permission_needed))
        blockedPress.release()
        assertEquals(1, blockedHost.waits)
        assertEquals(0, blockedHost.starts)
        assertTrue("MicrophonePermissionActivity owns opening settings on BLOCKED", opened.isEmpty())
        instrumentation.runOnMainSync { blockedKeyboard.retire() }
    }

    @Test
    fun permissionAnswerSurvivesWindowHideAndShowsHintWhenKeyboardReturns() {
        val target = field("你好")
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val requested = kotlinx.coroutines.CompletableDeferred<Unit>()
        val grantedHost =
            FakeHost(
                permission = false,
                permissionResult = VoicePermissionResult.GRANTED,
                onPermissionRequested = {
                    requested.complete(Unit)
                    gate.await()
                },
            )
        val keyboard = offlineToolbar(grantedHost, target)
        val press = Press(keyboard.toolbar)
        kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(3_000) { requested.await() } }
        // Android hides the window for the request, shows it for a moment, then hides it for the dialog.
        instrumentation.runOnMainSync {
            keyboard.onWindowHidden()
            keyboard.onWindowShown()
            keyboard.onWindowHidden()
        }
        press.release()
        gate.complete(Unit)
        Thread.sleep(100)
        assertTrue("hint waits until the keyboard window returns", messages.isEmpty())
        instrumentation.runOnMainSync { keyboard.onWindowShown() }
        awaitMessage(context.getString(R.string.ime_voice_tap_hint))
        assertEquals(1, grantedHost.waits)
        assertEquals(0, grantedHost.starts)
        assertEquals(context.getString(R.string.ime_voice_tap_hint), keyboard.toolbar.voiceStatus)
        instrumentation.runOnMainSync { keyboard.retire() }

        messages.clear()
        val deniedGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val deniedRequested = kotlinx.coroutines.CompletableDeferred<Unit>()
        val deniedHost =
            FakeHost(
                permission = false,
                permissionResult = VoicePermissionResult.DENIED,
                onPermissionRequested = {
                    deniedRequested.complete(Unit)
                    deniedGate.await()
                },
            )
        val deniedKeyboard = offlineToolbar(deniedHost, target)
        val deniedPress = Press(deniedKeyboard.toolbar)
        kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(3_000) { deniedRequested.await() } }
        instrumentation.runOnMainSync { deniedKeyboard.onWindowHidden() }
        deniedPress.release()
        deniedGate.complete(Unit)
        Thread.sleep(100)
        assertTrue("refusal waits until the keyboard window returns", messages.isEmpty())
        instrumentation.runOnMainSync { deniedKeyboard.onWindowShown() }
        awaitMessage(context.getString(R.string.ime_voice_permission_needed))
        assertEquals(1, deniedHost.waits)
        assertEquals(0, deniedHost.starts)
        instrumentation.runOnMainSync { deniedKeyboard.retire() }
    }

    @Test
    fun theNextHoldReplacesAnUnansweredPermissionRequest() {
        val target = field("你好")
        val firstRequested = kotlinx.coroutines.CompletableDeferred<Unit>()
        val firstCancelled = kotlinx.coroutines.CompletableDeferred<Unit>()
        val neverAnswers = kotlinx.coroutines.CompletableDeferred<Unit>()
        var calls = 0
        val host =
            FakeHost(
                permission = false,
                permissionResult = VoicePermissionResult.GRANTED,
                onPermissionRequested = {
                    calls += 1
                    if (calls == 1) {
                        firstRequested.complete(Unit)
                        try {
                            neverAnswers.await()
                        } finally {
                            firstCancelled.complete(Unit)
                        }
                    }
                },
            )
        val keyboard = offlineToolbar(host, target)
        val firstPress = Press(keyboard.toolbar)
        kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(3_000) { firstRequested.await() } }
        // Simulate pressing Home while the noHistory permission dialog is open: it ends with no answer.
        instrumentation.runOnMainSync { keyboard.onWindowHidden() }
        firstPress.release()
        // Keyboard appears again in another app before any timeout fires.
        instrumentation.runOnMainSync { keyboard.onWindowShown() }
        assertTrue("returning without an answer must not show a stale permission error", messages.isEmpty())

        val secondPress = Press(keyboard.toolbar)
        kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(3_000) { firstCancelled.await() } }
        awaitMessage(context.getString(R.string.ime_voice_tap_hint))
        secondPress.release()
        assertEquals(2, host.waits)
        assertEquals(0, host.starts)
        assertEquals(context.getString(R.string.ime_voice_tap_hint), keyboard.toolbar.voiceStatus)
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun dictationKeysAndLongPressAskForPermissionInPlaceWithoutStartingRecording() {
        val grantedMic = FakeHost(permission = false, permissionResult = VoicePermissionResult.GRANTED)
        withVoiceKeys(mic = grantedMic) { host, mic ->
            host.holdAction(voiceKey, 600) {}
            assertTrue(
                host.await {
                    host.main2 {
                        host.controller.toolbar.voiceStatus == context.getString(R.string.ime_voice_tap_hint)
                    }
                },
            )
            assertEquals(1, mic.waits)
            assertEquals(0, mic.starts)
            assertFalse(mic.recording)

            // Reset permission to verify held letter and long-press option list also ask in place.
            mic.permission = false
            host.hold("g", 600) {}
            assertTrue(host.await { mic.waits == 2 })
            assertEquals(0, mic.starts)
            assertFalse(mic.recording)

            mic.permission = false
            host.hold("h", 600) {}
            assertTrue(host.await { mic.waits == 3 })
            assertEquals(0, mic.starts)
            assertFalse(mic.recording)
        }
    }

    @Test
    fun liveWordsStayOnTheMicrophoneAndOnlyTheFinalTextReachesTheField() {
        val target = field("保留")
        val host = FakeHost()
        val keyboard = offlineToolbar(host, target)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        val show = kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(3_000) { host.preview.await() } }

        fun assertCaption(expected: String?) {
            instrumentation.runOnMainSync {
                val bar = keyboard.toolbar
                val index = bar.actionsForTest().indexOf(ToolbarView.Action.VOICE_INPUT)
                val node = requireNotNull(bar.accessibilityNodeProvider.createAccessibilityNodeInfo(index))
                assertEquals(expected, node.text?.toString())
                assertEquals("保留", target.edit.text.toString())
            }
        }

        kotlinx.coroutines.runBlocking { show("明天八") }
        assertCaption("明天八")
        press.release(dy = -1)
        kotlinx.coroutines.runBlocking { show("明天吧") }
        assertCaption("明天吧")
        Press(keyboard.toolbar).release(dy = 1)
        assertCaption(null)

        messages.clear()
        val next = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        kotlinx.coroutines.runBlocking { show("上一次的结果") }
        assertCaption(null)
        next.release()
        awaitText(target, host.transcript)
        assertEquals("保留" + host.transcript, target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun quickTapAndInterruptedHoldLeaveTheMicrophoneClosed() {
        val target = field("abc")
        val host = FakeHost()
        val keyboard = offlineToolbar(host, target)
        Press(keyboard.toolbar).release()
        assertEquals(context.getString(R.string.ime_voice_tap_hint), keyboard.toolbar.voiceStatus)
        assertFalse(host.recording)
        val hold = Press(keyboard.toolbar)
        instrumentation.runOnMainSync { keyboard.onWindowHidden() }
        hold.release()
        assertFalse(host.recording)
        awaitText(target, "abc")
    }

    @Test
    fun microphoneExpandsOnPressAndAnnouncesReadinessOnlyAfterFirstAudio() {
        val target = field("你好")
        val connected = java.util.concurrent.ArrayBlockingQueue<(ByteArray) -> Unit>(1)
        val host = FakeHost(streamReady = { connected.add(it) })
        val keyboard = offlineToolbar(host, target)
        val toolbar = keyboard.toolbar
        val before = toolbar.actionsForTest()
        val press = Press(toolbar)
        assertVoiceLabel(toolbar, R.string.ime_voice_opening)
        val deliver = requireNotNull(connected.poll(3, java.util.concurrent.TimeUnit.SECONDS))
        deliver(byteArrayOf())
        instrumentation.runOnMainSync {
            assertTrue(before.size > 1)
            assertEquals(listOf(ToolbarView.Action.VOICE_INPUT), toolbar.actionsForTest())
        }
        assertVoiceLabel(toolbar, R.string.ime_voice_opening)
        deliver(ByteArray(320))
        awaitMessage(context.getString(R.string.ime_voice_hold))
        assertVoiceLabel(toolbar, R.string.ime_voice_hold)
        instrumentation.runOnMainSync {
            assertEquals(listOf(ToolbarView.Action.VOICE_INPUT), toolbar.actionsForTest())
        }
        press.release()
        awaitText(target, host.transcript)
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun aModelFailureStopsTheMicrophoneBeforeItsFirstPacket() {
        val target = field("保留")
        val model = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val connected = java.util.concurrent.ArrayBlockingQueue<Unit>(1)
        val host = FakeHost(streamReady = { connected.add(Unit) }, loadModel = { model.await() })
        val keyboard = offlineToolbar(host, target)
        val press = Press(keyboard.toolbar)
        requireNotNull(connected.poll(3, java.util.concurrent.TimeUnit.SECONDS))
        assertVoiceLabel(keyboard.toolbar, R.string.ime_voice_opening)
        model.complete(false)
        awaitMessage(context.getString(R.string.ime_voice_model_failed))
        assertFalse(host.recording)
        press.release()
        assertEquals("保留", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun handsFreeInputCanStartWhileLoadingAndStopsIfTheModelFails() {
        val target = field("保留")
        val model = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val host = FakeHost(loadModel = { model.await() })
        val keyboard = offlineToolbar(host, target)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        press.release(dy = -1)
        assertVoiceLabel(keyboard.toolbar, R.string.ime_voice_locked)
        model.complete(false)
        awaitMessage(context.getString(R.string.ime_voice_model_failed))
        assertFalse(host.recording)
        assertEquals("保留", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun releaseWhileTheMicrophoneIsOpeningCannotStartALateRecording() {
        val target = field("你好")
        val opening = java.util.concurrent.CountDownLatch(1)
        val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
        val host =
            FakeHost(open = {
                opening.countDown()
                ready.await()
            })
        val keyboard = offlineToolbar(host, target)
        val press = Press(keyboard.toolbar)
        assertTrue(opening.await(3, java.util.concurrent.TimeUnit.SECONDS))
        press.release()
        ready.complete(Unit)
        instrumentation.waitForIdleSync()
        assertFalse(host.recording)
        assertEquals("你好", target.edit.text.toString())
        val second = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        second.release()
        awaitText(target, host.transcript)
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun aFailedMicrophoneLeavesTheEditorUntouchedWhenUsingAScript() {
        val target = field("保留")
        val host = FakeHost(monitor = { VoiceInputProblem.RECORDING_FAILED })
        val keyboard = controller(host)
        configure(keyboard, target)
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_INPUT))
        instrumentation.runOnMainSync { keyboard.toolbar.onAction(ToolbarView.Action.VOICE_INPUT) }
        awaitMessage(context.getString(R.string.ime_voice_failed))
        assertFalse(host.recording)
        assertFalse(messages.contains(context.getString(R.string.ime_voice_recording)))
        assertEquals("保留", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun aReaderThatAlreadyFailedWhileOpeningNeverAnnouncesReadiness() {
        val target = field("保留")
        val host = FakeHost(monitor = { VoiceInputProblem.NO_PERMISSION })
        val keyboard = offlineToolbar(host, target)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_permission_needed))
        assertFalse(messages.contains(context.getString(R.string.ime_voice_hold)))
        assertFalse(host.recording)
        press.release()
        assertEquals("保留", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun aReaderFailureStopsOnlyItsOwnHandsFreeTake() {
        val target = field("保留")
        val reports = java.util.concurrent.ArrayBlockingQueue<(VoiceInputProblem) -> Unit>(2)
        val host =
            FakeHost(monitor = {
                reports.add(it)
                null
            })
        val keyboard = offlineToolbar(host, target)
        val first = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        val old = requireNotNull(reports.poll(3, java.util.concurrent.TimeUnit.SECONDS))
        first.release(dy = 1)

        messages.clear()
        val second = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        second.release(dy = -1)
        val current = requireNotNull(reports.poll(3, java.util.concurrent.TimeUnit.SECONDS))
        old(VoiceInputProblem.NO_PERMISSION)
        instrumentation.waitForIdleSync()
        assertVoiceLabel(keyboard.toolbar, R.string.ime_voice_locked)
        assertFalse(messages.contains(context.getString(R.string.ime_voice_permission_needed)))
        current(VoiceInputProblem.RECORDING_FAILED)
        awaitMessage(context.getString(R.string.ime_voice_failed))
        assertFalse(host.recording)
        assertEquals("保留", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun movingTheCaretDuringRecognitionDropsTheTake() {
        val field = field("原文")
        val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
        val host = FakeHost(decode = { ready.await() })
        val keyboard = offlineToolbar(host, field)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        press.release()
        instrumentation.runOnMainSync {
            field.edit.setSelection(0)
            editor.onUpdateSelection(2, 2, 0, 0, -1, -1)
            if (editor.selectionMovedExternally) keyboard.onSelectionMovedExternally()
        }
        messages.clear()
        val next = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        ready.complete(Unit)
        next.release()
        awaitText(field, "原文")
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        assertEquals(host.transcript + "原文", field.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun aLateStopErrorFromTheOldEditorCannotCloseTheNewTake() {
        val first = field("旧输入框")
        val stop = java.util.concurrent.CompletableFuture<kotlin.coroutines.Continuation<Unit>>()
        val host =
            FakeHost(
                stopping = {
                    // The audio driver can return an error after its caller has been cancelled.
                    if (!stop.isDone) kotlin.coroutines.suspendCoroutine { stop.complete(it) }
                },
            )
        val keyboard = offlineToolbar(host, first)
        val oldPress = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        oldPress.release()
        val oldStop = stop.get(3, java.util.concurrent.TimeUnit.SECONDS)
        val second = field("新输入框")
        instrumentation.runOnMainSync {
            keyboard.startInput(EditorPolicy.from(second.info))
            messages.clear()
        }
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_INPUT))
        val next = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        instrumentation.runOnMainSync { oldStop.resumeWith(Result.failure(IllegalStateException())) }
        instrumentation.waitForIdleSync()
        assertVoiceLabel(keyboard.toolbar, R.string.ime_voice_hold)
        next.release()
        awaitText(second, host.transcript)
        assertEquals("旧输入框", first.edit.text.toString())
        assertEquals("新输入框" + host.transcript, second.edit.text.toString())
        assertFalse(host.recording)
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun tappingTheBusyMicrophoneCancelsRecognition() {
        val field = field("保留")
        val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
        val host = FakeHost(decode = { ready.await() })
        val keyboard = offlineToolbar(host, field)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        press.release()
        assertVoiceLabel(keyboard.toolbar, R.string.ime_voice_cancel_recognition)
        Press(keyboard.toolbar).release()
        messages.clear()
        val next = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        ready.complete(Unit)
        next.release()
        awaitText(field, host.transcript)
        assertEquals("保留" + host.transcript, field.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun continuingToTypeStopsHandsFreeRecording() {
        val target = field("保留")
        val host = FakeHost()
        val keyboard = offlineToolbar(host, target)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        press.release(dy = -1)
        assertTrue(host.recording)
        instrumentation.runOnMainSync { keyboard.insertText("！") }
        awaitText(target, "保留！")
        assertFalse(host.recording)
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun holdingTheOfflineMicrophoneInsertsOnReleaseAndATapUndoesIt() {
        val target = field("你好")
        val host = FakeHost()
        val keyboard = offlineToolbar(host, target)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        assertTrue(host.recording)
        assertEquals("你好", target.edit.text.toString())
        press.release()
        awaitText(target, host.transcript)
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        Press(keyboard.toolbar).release()
        assertEquals("你好", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun undoRestoresTheTextThatWasSelectedBeforeDictation() {
        val target = field("把绿茶换掉")
        instrumentation.runOnMainSync {
            target.edit.setSelection(1, 3)
            editor.onUpdateSelection(5, 5, 1, 3, -1, -1)
        }
        val keyboard = offlineToolbar(FakeHost().apply { transcript = "咖啡" }, target)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        press.release()
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        assertEquals("把咖啡换掉", target.edit.text.toString())
        Press(keyboard.toolbar).release()
        assertEquals("把绿茶换掉", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun refusingToRestoreASelectionKeepsTheDictationAndCaret() {
        val target = field("把绿茶换掉")
        instrumentation.runOnMainSync {
            target.edit.setSelection(1, 3)
            editor.onUpdateSelection(5, 5, 1, 3, -1, -1)
        }
        val keyboard = offlineToolbar(FakeHost().apply { transcript = "热咖啡" }, target)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        press.release()
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        assertEquals("把热咖啡换掉", target.edit.text.toString())
        instrumentation.runOnMainSync {
            activeConnection =
                object : InputConnectionWrapper(activeConnection, false) {
                    override fun commitText(
                        text: CharSequence?,
                        newCursorPosition: Int,
                    ) = false
                }
        }
        Press(keyboard.toolbar).release()
        assertEquals("把热咖啡换掉", target.edit.text.toString())
        assertEquals(4, target.edit.selectionStart)
        assertEquals(4, target.edit.selectionEnd)
        awaitMessage(context.getString(R.string.ime_voice_undo_unavailable))
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun refusingToDeleteDictationDoesNotAnnounceUndo() {
        val target = field("保留")
        val keyboard = offlineToolbar(FakeHost().apply { transcript = "咖啡" }, target)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        press.release()
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        instrumentation.runOnMainSync {
            activeConnection =
                object : InputConnectionWrapper(activeConnection, false) {
                    override fun deleteSurroundingText(
                        beforeLength: Int,
                        afterLength: Int,
                    ) = false
                }
        }
        Press(keyboard.toolbar).release()
        assertEquals("保留咖啡", target.edit.text.toString())
        assertEquals(context.getString(R.string.ime_voice_undo_unavailable), messages.last())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun undoCannotReplaceAnEarlierCopyBeforeTheCaretCallback() {
        val target = field("咖啡和绿茶")
        instrumentation.runOnMainSync {
            target.edit.setSelection(3, 5)
            editor.onUpdateSelection(5, 5, 3, 5, -1, -1)
        }
        val keyboard = offlineToolbar(FakeHost().apply { transcript = "咖啡" }, target)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        press.release()
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        assertEquals("咖啡和咖啡", target.edit.text.toString())

        // The editor has moved, but its selection notification has not reached the IME.
        instrumentation.runOnMainSync { target.edit.setSelection(2) }
        Press(keyboard.toolbar).release()
        assertEquals("咖啡和咖啡", target.edit.text.toString())
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_INPUT))
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    private class LimitedEditor(
        target: InputConnection,
        private val acceptsAnchors: Boolean = false,
    ) : InputConnectionWrapper(target, false) {
        var providesPosition = true

        override fun requestCursorUpdates(
            cursorUpdateMode: Int,
            cursorUpdateFilter: Int,
        ): Boolean = acceptsAnchors

        override fun getSurroundingText(
            beforeLength: Int,
            afterLength: Int,
            flags: Int,
        ): SurroundingText? = null

        override fun getExtractedText(
            request: ExtractedTextRequest,
            flags: Int,
        ): ExtractedText? = if (providesPosition) super.getExtractedText(request, flags) else null
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun undoWithoutSurroundingTextRequiresALiveCaretPosition() {
        val target = field("🎤")
        val limited = LimitedEditor(activeConnection)
        instrumentation.runOnMainSync { activeConnection = limited }
        val keyboard = offlineToolbar(FakeHost().apply { transcript = "咖啡🥤" }, target)

        fun dictate() {
            messages.clear()
            val press = Press(keyboard.toolbar)
            awaitMessage(context.getString(R.string.ime_voice_hold))
            press.release()
            assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
            assertEquals("🎤咖啡🥤", target.edit.text.toString())
        }
        dictate()
        Press(keyboard.toolbar).release()
        assertEquals("🎤", target.edit.text.toString())
        dictate()
        instrumentation.runOnMainSync { limited.providesPosition = false }
        Press(keyboard.toolbar).release()
        assertEquals("🎤咖啡🥤", target.edit.text.toString())
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_INPUT))
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun confirmingReviewCannotOverwriteANewSelectionBeforeTheEditorCallback() {
        checkSelectionBeforeConfirm(privateInput = false)
    }

    @Test
    fun confirmingPrivateReviewCannotOverwriteANewSelectionBeforeTheEditorCallback() {
        checkSelectionBeforeConfirm(privateInput = true)
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun privateReviewCannotInsertAtAMovedCaretBeforeTheEditorCallback() {
        checkSelectionBeforeConfirm(privateInput = true, end = 0)
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun reviewWithoutSurroundingTextCannotInsertAtAMovedCaretBeforeTheEditorCallback() {
        checkSelectionBeforeConfirm(privateInput = false, end = 0, limitedEditor = true)
    }

    private fun limitedPrivateField(acceptsAnchors: Boolean): Field {
        val target = field("保留原文")
        target.info.imeOptions = target.info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        instrumentation.runOnMainSync {
            activeConnection = LimitedEditor(activeConnection, acceptsAnchors).apply { providesPosition = false }
        }
        return target
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun privateReviewWithoutSurroundingTextRejectsAMovedCaretAndAcceptsAnUnchangedOneOnce() {
        preferences.voiceInputReviewBeforeCommit.value = true
        val target = limitedPrivateField(acceptsAnchors = true)
        val host = FakeHost()
        val keyboard = offlineToolbar(host, target)
        val insert = context.getString(R.string.ime_voice_review_insert)
        recordForReview(keyboard)
        instrumentation.runOnMainSync {
            target.edit.setSelection(0)
            keyboard.reviewButton(insert).performClick()
            // Deliver only the position, ahead of the ordinary selection notification.
            editor.onVoiceCursorAnchor(target.edit.selectionStart, target.edit.selectionEnd)
        }
        awaitMessage(context.getString(R.string.ime_voice_selection_changed))
        assertEquals("保留原文", target.edit.text.toString())
        instrumentation.runOnMainSync {
            target.edit.setSelection(4)
            messages.clear()
        }
        recordForReview(keyboard)
        instrumentation.runOnMainSync {
            val confirm = keyboard.reviewButton(insert)
            confirm.performClick()
            confirm.performClick()
            editor.onVoiceCursorAnchor(target.edit.selectionStart, target.edit.selectionEnd)
        }
        awaitText(target, host.transcript)
        assertEquals("保留原文" + host.transcript, target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    @SdkSuppress(minSdkVersion = 31)
    fun limitedPrivateDictationHonorsAQueuedSelectionChangeWithoutDisablingInput() {
        preferences.voiceInputReviewBeforeCommit.value = true
        val target = limitedPrivateField(acceptsAnchors = false)
        val host = FakeHost()
        val keyboard = offlineToolbar(host, target)
        val insert = context.getString(R.string.ime_voice_review_insert)
        recordForReview(keyboard)
        instrumentation.runOnMainSync {
            target.edit.setSelection(0)
            keyboard.reviewButton(insert).performClick()
            editor.onUpdateSelection(4, 4, 0, 0, -1, -1)
            if (editor.selectionMovedExternally) keyboard.onSelectionMovedExternally()
            messages.clear()
        }
        recordForReview(keyboard)
        instrumentation.runOnMainSync { keyboard.reviewButton(insert).performClick() }
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        assertEquals(host.transcript + "保留原文", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun aLateCursorUpdateCannotInsertThePreviousDraftIntoANewField() {
        preferences.voiceInputReviewBeforeCommit.value = true
        val first = limitedPrivateField(acceptsAnchors = true)
        val host = FakeHost()
        val keyboard = offlineToolbar(host, first)
        val insert = context.getString(R.string.ime_voice_review_insert)
        recordForReview(keyboard)
        instrumentation.runOnMainSync { keyboard.reviewButton(insert).performClick() }
        val second = field("新输入框")
        instrumentation.runOnMainSync {
            keyboard.startInput(EditorPolicy.from(second.info))
            editor.onVoiceCursorAnchor(first.edit.selectionStart, first.edit.selectionEnd)
            messages.clear()
        }
        recordForReview(keyboard)
        instrumentation.runOnMainSync { keyboard.reviewButton(insert).performClick() }
        awaitText(second, host.transcript)
        assertEquals("保留原文", first.edit.text.toString())
        assertEquals("新输入框" + host.transcript, second.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    private fun checkSelectionBeforeConfirm(
        privateInput: Boolean,
        end: Int = 2,
        limitedEditor: Boolean = false,
    ) {
        preferences.voiceInputReviewBeforeCommit.value = true
        val target = field("保留原文")
        if (limitedEditor) instrumentation.runOnMainSync { activeConnection = LimitedEditor(activeConnection) }
        if (privateInput) {
            target.info.imeOptions = target.info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        val keyboard = offlineToolbar(FakeHost(), target)
        recordForReview(keyboard)
        instrumentation.runOnMainSync {
            target.edit.setSelection(0, end)
            keyboard.reviewButton(context.getString(R.string.ime_voice_review_insert)).performClick()
            assertEquals("保留原文", target.edit.text.toString())
            keyboard.retire()
        }
    }

    @Test
    fun aPrivateSelectionStaysIntactAndDictationStillWorksAtACaret() {
        val target = field("保留")
        target.info.imeOptions = target.info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        instrumentation.runOnMainSync {
            target.edit.setSelection(0, 2)
            editor.onUpdateSelection(2, 2, 0, 2, -1, -1)
        }
        val host = FakeHost()
        val keyboard = offlineToolbar(host, target)
        val blocked = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_selection_unavailable))
        blocked.release()
        assertEquals("保留", target.edit.text.toString())
        instrumentation.runOnMainSync {
            target.edit.setSelection(2)
            editor.onUpdateSelection(0, 2, 2, 2, -1, -1)
            keyboard.onSelectionMovedExternally()
        }
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        press.release()
        awaitText(target, host.transcript)
        assertEquals("保留" + host.transcript, target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun slidingUpBeforeTheHoldDelayKeepsListeningAfterTheMicrophoneOpens() {
        val target = field("保留")
        val connected = java.util.concurrent.ArrayBlockingQueue<(ByteArray) -> Unit>(1)
        val host = FakeHost(streamReady = { connected.add(it) })
        val keyboard = offlineToolbar(host, target)
        instrumentation.runOnMainSync { keyboard.keyboard.longPressOverrideMs = 1_000 }
        Press(keyboard.toolbar).release(dy = -1)
        val deliver = requireNotNull(connected.poll(3, java.util.concurrent.TimeUnit.SECONDS))
        assertVoiceLabel(keyboard.toolbar, R.string.ime_voice_opening)
        deliver(ByteArray(320))
        awaitMessage(context.getString(R.string.ime_voice_hold))
        assertVoiceLabel(keyboard.toolbar, R.string.ime_voice_locked)
        assertEquals("保留", target.edit.text.toString())
        Press(keyboard.toolbar).release()
        awaitText(target, "保留" + host.transcript)
        assertFalse(host.recording)
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun tappingDuringHandsFreeStartupDiscardsAudioThatArrivesBeforeLift() {
        val target = field("保留")
        val connected = java.util.concurrent.ArrayBlockingQueue<(ByteArray) -> Unit>(1)
        val host = FakeHost(streamReady = { connected.add(it) })
        val keyboard = offlineToolbar(host, target)
        Press(keyboard.toolbar).release(dy = -1)
        val deliver = requireNotNull(connected.poll(3, java.util.concurrent.TimeUnit.SECONDS))
        assertVoiceLabel(keyboard.toolbar, R.string.ime_voice_opening)

        val stop = Press(keyboard.toolbar)
        instrumentation.runOnMainSync { deliver(ByteArray(320)) }
        stop.release()

        assertFalse(host.recording)
        assertEquals(VoiceInputController.State.IDLE, keyboard.voiceInput.state)
        assertEquals("保留", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun slidingUpFromUndoDictatesAnotherSentenceAndATapOnlyUndoesTheNewSentence() {
        val target = field("")
        val host = FakeHost().apply { transcript = "第一句" }
        val keyboard = offlineToolbar(host, target)
        val toolbar = keyboard.toolbar
        val first = Press(toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        first.release()
        awaitText(target, "第一句")
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))

        instrumentation.runOnMainSync { keyboard.keyboard.longPressOverrideMs = 1_000 }
        host.transcript = "第二句"
        messages.clear()
        val next = Press(toolbar)
        assertVoiceLabel(toolbar, R.string.ime_voice_opening)
        assertFalse(host.recording)
        next.moveBy(dy = -0.25f)
        next.release(dy = -1)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        assertVoiceLabel(toolbar, R.string.ime_voice_locked)
        assertEquals("第一句", target.edit.text.toString())
        Press(toolbar).release()
        awaitText(target, "第一句第二句")
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        Press(toolbar).release()
        assertEquals("第一句", target.edit.text.toString())
        assertFalse(host.recording)
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun slidingAwayFromUndoCannotEraseThePreviousSentenceOrOpenTheMicrophone() {
        val target = field("保留")
        val host = FakeHost()
        val keyboard = offlineToolbar(host, target)
        val toolbar = keyboard.toolbar
        val first = Press(toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        first.release()
        val inserted = "保留" + host.transcript
        awaitText(target, inserted)
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        Press(toolbar).release(dy = 1)
        assertEquals(inserted, target.edit.text.toString())
        assertFalse(host.recording)

        val cancelled = Press(toolbar)
        cancelled.moveBy(dy = 1f)
        // A finger can return to the button after the long-press threshold.
        Thread.sleep(300)
        assertFalse(host.recording)
        cancelled.release(dy = -1)
        assertEquals(inserted, target.edit.text.toString())
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        Press(toolbar).release()
        assertEquals("保留", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun slideUpKeepsListeningUntilATapAndHidingTheKeyboardDiscardsAnOpenTake() {
        val target = field("")
        val host = FakeHost()
        val keyboard = offlineToolbar(host, target)
        repeat(2) { index ->
            messages.clear()
            val press = Press(keyboard.toolbar)
            awaitMessage(context.getString(R.string.ime_voice_hold))
            assertVoiceLabel(keyboard.toolbar, R.string.ime_voice_hold)
            press.release(dy = -1)
            assertVoiceLabel(keyboard.toolbar, R.string.ime_voice_locked)
            assertTrue(host.recording)
            if (index == 0) {
                Press(keyboard.toolbar).release()
                awaitText(target, host.transcript)
            } else {
                instrumentation.runOnMainSync { keyboard.onWindowHidden() }
            }
            assertFalse(host.recording)
            assertEquals(host.transcript, target.edit.text.toString())
        }
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun slidingDownCancelsAndDriftingRightKeepsTheTake() {
        val target = field("保留")
        val host = FakeHost()
        val keyboard = offlineToolbar(host, target)
        for (down in listOf(true, false)) {
            messages.clear()
            val press = Press(keyboard.toolbar)
            awaitMessage(context.getString(R.string.ime_voice_hold))
            if (down) press.release(dy = 1) else press.release(dx = 1)
            assertFalse(host.recording)
            if (down) {
                assertEquals("保留", target.edit.text.toString())
            } else {
                awaitText(target, "保留" + host.transcript)
            }
            assertTrue(opened.isEmpty())
        }
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun narrowDictationKeepsBothSwipeDirectionsAndTheSpokenInstructions() {
        val keyboard = offlineToolbar(FakeHost(), field(""))
        val bar = keyboard.toolbar
        val press = Press(bar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        val labels = mutableListOf<String>()
        instrumentation.runOnMainSync {
            val density = context.resources.displayMetrics.density
            bar.layout(0, 0, (224 * density).toInt(), (42 * density).toInt())
            val bitmap = Bitmap.createBitmap(bar.width, bar.height, Bitmap.Config.ARGB_8888)
            bar.draw(
                object : Canvas(bitmap) {
                    override fun drawText(
                        text: String,
                        x: Float,
                        y: Float,
                        paint: Paint,
                    ) {
                        if (x >= 0f && x + paint.measureText(text) <= width) labels.add(text)
                        super.drawText(text, x, y, paint)
                    }
                },
            )
        }
        assertTrue(labels.toString(), context.getString(R.string.ime_voice_gestures_short) in labels)
        assertVoiceLabel(bar, R.string.ime_voice_hold)
        press.release(dy = 1)
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun aLongReviewFitsTheKeyboardAndKeepsShortWordsOnOneRow() {
        val target = field("保留")
        preferences.voiceInputReviewBeforeCommit.value = true
        val host =
            FakeHost().apply {
                transcript = "we go to a " + "明天下午去机场接小林，路上顺便买点咖啡和零食。".repeat(5)
            }
        val controller = offlineToolbar(host, target)
        val density = context.resources.displayMetrics.density

        fun layout(): Int {
            val view = controller.view
            view.measure(
                View.MeasureSpec.makeMeasureSpec((360 * density).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec((800 * density).toInt(), View.MeasureSpec.AT_MOST),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            return view.height
        }

        var height = 0
        instrumentation.runOnMainSync { height = layout() }
        recordForReview(controller)
        instrumentation.runOnMainSync {
            assertEquals(height, layout())
            val first = controller.reviewButton("we")
            assertEquals(first.top, controller.reviewButton("a").top)
            assertTrue(first.width >= (48 * density).toInt())
            first.performClick()
            assertEquals(height, layout())
            controller.reviewIcon(R.string.ime_delete).performClick()
            assertEquals(height, layout())
            assertEquals("保留", target.edit.text.toString())
            controller.reviewButton(context.getString(R.string.ime_voice_review_insert)).performClick()
        }
        awaitText(target, host.transcript.removePrefix("we "))
        instrumentation.runOnMainSync { controller.retire() }
    }

    @Test
    fun reviewingLetsTheUserChooseAWordAndCommitsOnlyOnce() {
        val target = field("原文")
        preferences.voiceInputReviewBeforeCommit.value = true
        val host =
            FakeHost().apply {
                transcript = "open file now"
                alternatives = """[{"start":5,"end":9,"replacement":"folder"}]"""
            }
        val keyboard = offlineToolbar(host, target)
        recordForReview(keyboard)
        instrumentation.runOnMainSync {
            assertEquals("原文", target.edit.text.toString())
            keyboard.reviewButton("file").performClick()
            keyboard.reviewButton("folder").performClick()
            assertEquals("原文", target.edit.text.toString())
            keyboard.reviewButton(context.getString(R.string.ime_voice_review_insert)).performClick()
        }
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        assertEquals("原文open folder now", target.edit.text.toString())
        Press(keyboard.toolbar).release()
        assertEquals("原文", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun aPhraseCanBeChosenFromEitherWordAndUndoneBeforeInsertingOnce() {
        preferences.voiceInputReviewBeforeCommit.value = true
        val target = field("原文")
        val host =
            FakeHost().apply {
                transcript = "go to New York."
                alternatives = """[{"start":6,"end":14,"replacement":"Newark","secondary":true}]"""
            }
        val keyboard = offlineToolbar(host, target)
        recordForReview(keyboard)
        instrumentation.runOnMainSync {
            val label = context.getString(R.string.ime_voice_review_phrase, "New York", "Newark")
            keyboard.reviewButton("York").performClick()
            keyboard.reviewButton(label).performClick()
            assertTrue(keyboard.reviewButton("Newark").isSelected)
            keyboard.reviewIcon(R.string.ime_tool_panel_undo).performClick()
            assertTrue(keyboard.reviewButton("York").isSelected)
            keyboard.reviewButton("New").performClick()
            keyboard.reviewButton(label).performClick()
            assertEquals("原文", target.edit.text.toString())
            val insert = keyboard.reviewButton(context.getString(R.string.ime_voice_review_insert))
            insert.performClick()
            insert.performClick()
        }
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        assertEquals("原文go to Newark.", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun cancellingAReplacementKeepsTheDraftAndBackDropsItWithoutInserting() {
        preferences.voiceInputReviewBeforeCommit.value = true
        val host = FakeHost().apply { transcript = "open file now" }
        val target = field("保留")
        val keyboard = offlineToolbar(host, target)
        recordForReview(keyboard)
        instrumentation.runOnMainSync { keyboard.reviewButton("file").performClick() }
        val discard = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_replace_hold))
        discard.release(dy = 1)
        instrumentation.runOnMainSync { assertTrue(keyboard.reviewButton("file").isSelected) }
        messages.clear()
        host.transcript = "folder"
        val replace = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_replace_hold))
        replace.release()
        awaitReview(keyboard)
        instrumentation.runOnMainSync {
            assertTrue(keyboard.reviewButton("folder").isSelected)
            assertTrue(keyboard.closePanels())
            assertFalse(keyboard.frame.descendants.any { it is VoiceReviewPanel })
            assertEquals("保留", target.edit.text.toString())
            keyboard.retire()
        }
    }

    @Test
    fun movingTheCaretClearsTheDraftBeforeAnotherFieldCanReceiveIt() {
        preferences.voiceInputReviewBeforeCommit.value = true
        val target = field("保留")
        val keyboard = offlineToolbar(FakeHost(), target)
        recordForReview(keyboard)
        instrumentation.runOnMainSync {
            target.edit.setSelection(0)
            keyboard.onSelectionMovedExternally()
            assertFalse(keyboard.frame.descendants.any { it is VoiceReviewPanel })
            assertEquals("保留", target.edit.text.toString())
            keyboard.retire()
        }
    }

    private fun KeyboardController.reviewButton(label: String): Button =
        frame.descendants
            .filterIsInstance<VoiceReviewPanel>()
            .single()
            .descendants
            .filterIsInstance<Button>()
            .first { it.text.toString() == label }

    private fun KeyboardController.reviewIcon(label: Int): ImageButton =
        requireNotNull(voiceReviewPanel)
            .descendants
            .filterIsInstance<ImageButton>()
            .single { it.contentDescription == context.getString(label) }

    private fun recordForReview(keyboard: KeyboardController) {
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_review_hold))
        press.release()
        awaitReview(keyboard)
    }

    private fun awaitReview(keyboard: KeyboardController) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            instrumentation.waitForIdleSync()
            if (keyboard.voiceInput.state == VoiceInputController.State.REVIEWING) return
            Thread.sleep(20)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("The transcript never became editable. Messages: $messages")
    }

    @Test
    fun driftingLeftWhileSpeakingStillInsertsOnRelease() {
        val target = field("")
        val host = FakeHost()
        val keyboard = offlineToolbar(host, target)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        press.release(dx = -1)
        awaitText(target, host.transcript)
        assertTrue(opened.isEmpty())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun theToolbarMicrophoneRecordsAndTheUndoSlotTakesTheTextBack() {
        val target = field("你好")
        val original = target.edit.text.toString()
        val host = FakeHost()
        val controller = controller(host)
        configure(controller, target)
        assertTrue("the microphone must appear in the toolbar", awaitAction(controller, ToolbarView.Action.VOICE_INPUT))

        instrumentation.runOnMainSync { controller.toolbar.onAction(ToolbarView.Action.VOICE_INPUT) }
        instrumentation.waitForIdleSync()
        assertEquals("the first press must start a take", 1, host.starts)

        instrumentation.runOnMainSync { controller.toolbar.onAction(ToolbarView.Action.VOICE_INPUT) }
        awaitText(target, host.transcript)
        assertEquals("the take must have been stopped", 1, host.stops)
        assertEquals("the script must have run", 1, host.runs)
        assertTrue(
            "after the commit the same slot offers undo",
            awaitAction(controller, ToolbarView.Action.VOICE_UNDO),
        )

        instrumentation.runOnMainSync { controller.toolbar.onAction(ToolbarView.Action.VOICE_UNDO) }
        instrumentation.waitForIdleSync()
        assertEquals("the undo must take the result back", original, target.edit.text.toString())
        assertTrue(
            "the microphone must come back after the undo",
            awaitAction(controller, ToolbarView.Action.VOICE_INPUT),
        )
        assertFalse(controller.toolbar.actions.contains(ToolbarView.Action.VOICE_UNDO))

        instrumentation.runOnMainSync { controller.retire() }
    }

    @Test
    fun aGrantedPermissionStartsTheTakeThatWasWaitingForIt() {
        val target = field("hey")
        val host = FakeHost(permission = false, grantsPermission = true)
        val controller = controller(host)
        configure(controller, target)

        instrumentation.runOnMainSync { controller.toolbar.onAction(ToolbarView.Action.VOICE_INPUT) }
        awaitMessage(context.getString(R.string.ime_voice_recording))
        assertEquals("the host must be asked for the permission once", 1, host.waits)
        assertEquals("the granted answer must start the take", 1, host.starts)

        instrumentation.runOnMainSync { controller.toolbar.onAction(ToolbarView.Action.VOICE_INPUT) }
        awaitText(target, host.transcript)
        instrumentation.runOnMainSync { controller.retire() }
    }

    @Test
    fun aRefusedPermissionLeavesTheReasonAndStartsNothing() {
        val target = field("hey")
        val host = FakeHost(permission = false, grantsPermission = false)
        val controller = controller(host)
        configure(controller, target)

        instrumentation.runOnMainSync { controller.toolbar.onAction(ToolbarView.Action.VOICE_INPUT) }
        awaitMessage(context.getString(R.string.ime_voice_permission_needed))
        assertEquals("the permission must be asked for", 1, host.waits)
        assertEquals("nothing may record without it", 0, host.starts)
        assertFalse(host.recording)

        instrumentation.runOnMainSync { controller.retire() }
    }

    @Test
    fun releasingAfterTheSecondTakeAutoCommitsKeepsBothSentencesUntilATap() {
        val target = field("")
        val host = FakeHost(maxTakeMillis = 250).apply { transcript = "第一句" }
        val keyboard = offlineToolbar(host, target)
        val toolbar = keyboard.toolbar
        val first = Press(toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        first.release()
        awaitText(target, "第一句")
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))

        host.transcript = "第二句"
        val next = Press(toolbar)
        awaitText(target, "第一句第二句")
        next.release()
        assertEquals("第一句第二句", target.edit.text.toString())
        assertTrue(awaitAction(keyboard, ToolbarView.Action.VOICE_UNDO))
        Press(toolbar).release()
        assertEquals("第一句", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun theRecordingLimitCannotInsertWhileTheFingerIsOverCancel() {
        val target = field("保留")
        val host = FakeHost(maxTakeMillis = 250)
        val keyboard = offlineToolbar(host, target)
        val press = Press(keyboard.toolbar)
        awaitMessage(context.getString(R.string.ime_voice_hold))
        press.moveBy(1f)
        assertVoiceLabel(keyboard.toolbar, R.string.ime_voice_release_cancel)
        val deadline = SystemClock.uptimeMillis() + 3_000
        while (host.recording && SystemClock.uptimeMillis() < deadline) {
            Thread.sleep(20)
            instrumentation.waitForIdleSync()
        }
        assertFalse(host.recording)
        assertEquals(VoiceInputController.State.IDLE, keyboard.voiceInput.state)
        press.release()
        assertEquals("保留", target.edit.text.toString())
        instrumentation.runOnMainSync { keyboard.retire() }
    }

    @Test
    fun theHostCapTranscribesTheTakeWithoutASecondPress() {
        val target = field("cap")
        val host = FakeHost(maxTakeMillis = 200)
        val controller = controller(host)
        configure(controller, target)

        instrumentation.runOnMainSync { controller.toolbar.onAction(ToolbarView.Action.VOICE_INPUT) }
        instrumentation.waitForIdleSync()
        assertEquals(1, host.starts)
        // The controller must collect the take the recorder ended at the cap, not stay "recording".
        awaitText(target, host.transcript)
        assertEquals("the take must be stopped once", 1, host.stops)
        assertFalse(host.recording)
        assertTrue(
            "the committed text must offer undo",
            awaitAction(controller, ToolbarView.Action.VOICE_UNDO),
        )
        instrumentation.runOnMainSync { controller.retire() }
    }

    @Test
    fun aPasswordFieldHasNoMicrophoneInTheToolbar() {
        val target = field("secret", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val host = FakeHost()
        val controller = controller(host)
        configure(controller, target)
        instrumentation.waitForIdleSync()
        Thread.sleep(200)
        instrumentation.waitForIdleSync()

        assertFalse(
            "a password field must not offer the microphone: " + controller.toolbar.actions,
            controller.toolbar.actions.contains(ToolbarView.Action.VOICE_INPUT),
        )
        assertFalse(controller.toolbar.actions.contains(ToolbarView.Action.VOICE_UNDO))
        instrumentation.runOnMainSync { controller.retire() }
    }

    @Test
    fun withoutAScriptOrWithVoiceOffTheToolbarHasNoMicrophone() {
        val target = field("hello")
        val host = FakeHost()
        val controller = controller(host)
        instrumentation.runOnMainSync { controller.configure(EditorPolicy.from(target.info)) }

        preferences.scriptId.value = "dictation"
        instrumentation.waitForIdleSync()
        Thread.sleep(200)
        instrumentation.waitForIdleSync()
        assertFalse(
            "voice off must leave no microphone",
            controller.toolbar.actions.contains(ToolbarView.Action.VOICE_INPUT),
        )

        preferences.enabled.value = true
        preferences.scriptId.value = null
        instrumentation.waitForIdleSync()
        Thread.sleep(200)
        instrumentation.waitForIdleSync()
        assertFalse(
            "no chosen script must leave no microphone",
            controller.toolbar.actions.contains(ToolbarView.Action.VOICE_INPUT),
        )
        instrumentation.runOnMainSync { controller.retire() }
    }

    /** The stored settings, reduced to what the voice input reads. */
    private class FakePreferences : KeyboardPreferencesSource {
        val enabled = MutableStateFlow(false)
        val scriptId = MutableStateFlow<String?>(null)
        override val voiceInputReviewBeforeCommit = MutableStateFlow(false)

        override val layoutId: Flow<String> = flowOf("qwerty26")
        override val activeSchemaId: Flow<String> = flowOf("songyan_quanpin")

        override suspend fun setLayoutId(id: String) = Unit

        override suspend fun setActiveSchemaId(id: String) = Unit

        override val voiceInputEnabled: Flow<Boolean> = enabled
        override val voiceInputScriptId: Flow<String?> = scriptId
    }

    /** Stands in for the app: recording, the permission answer and the transcript are controlled. */
    private class FakeHost(
        var permission: Boolean = true,
        private val grantsPermission: Boolean = true,
        private val permissionResult: VoicePermissionResult? = null,
        private val onPermissionRequested: suspend () -> Unit = {},
        override val maxTakeMillis: Long = 60_000,
        private val open: suspend () -> Unit = {},
        private val stopping: suspend () -> Unit = {},
        private val streamReady: ((ByteArray) -> Unit) -> Unit = { it(ByteArray(320)) },
        private val loadModel: suspend () -> Boolean = { true },
        private val monitor: ((VoiceInputProblem) -> Unit) -> VoiceInputProblem? = { null },
        private val decode: suspend () -> Unit = {},
    ) : VoiceInputHost {
        var transcript = "语音上屏"
        var alternatives: String? = null
        val preview = kotlinx.coroutines.CompletableDeferred<suspend (String) -> Unit>()
        var starts = 0
        var stops = 0
        var runs = 0
        var waits = 0
        private var streaming = false
        var recording = false

        override fun script(id: String): VoiceScript? = if (isOnDevice(id)) null else VoiceScript(id, "听写")

        override fun isOnDevice(id: String): Boolean = id == "offline"

        override suspend fun transcribeOnDevice(
            id: String,
            singleWord: Boolean,
            audio: Flow<ByteArray>,
            previewActive: () -> Boolean,
            receivedBytes: () -> Int,
            onAlternatives: ((String) -> Unit)?,
            onPreview: suspend (String) -> Unit,
        ): String? {
            if (!loadModel()) return null
            preview.complete(onPreview)
            audio.collect {}
            decode()
            alternatives?.let { onAlternatives?.invoke(it) }
            return transcript
        }

        override fun hasMicrophonePermission(): Boolean = permission

        override suspend fun requestMicrophonePermission(): VoicePermissionResult {
            waits += 1
            onPermissionRequested()
            delay(20)
            val result =
                permissionResult
                    ?: if (grantsPermission) VoicePermissionResult.GRANTED else VoicePermissionResult.DENIED
            if (result == VoicePermissionResult.GRANTED) permission = true
            return result
        }

        override suspend fun startRecording(onPcm: ((ByteArray) -> Unit)?): VoiceInputProblem? {
            starts += 1
            open()
            streaming = onPcm != null
            recording = true
            if (onPcm != null) streamReady(onPcm)
            return null
        }

        override fun monitorRecording(report: (VoiceInputProblem) -> Unit): VoiceInputProblem? = monitor(report)

        override suspend fun stopRecording(): VoiceRecordingResult {
            stops += 1
            recording = false
            stopping()
            if (streaming) return VoiceRecordingResult.Streamed
            return VoiceRecordingResult.Recorded(ByteArray(44 + 320), durationMs = 100)
        }

        override fun cancelRecording() {
            recording = false
        }

        override suspend fun runAudio(
            scriptId: String,
            wav: ByteArray,
        ): VoiceScriptResult {
            runs += 1
            assertTrue("the script must receive the take", wav.size > 0)
            return VoiceScriptResult.Text(transcript)
        }
    }
}
