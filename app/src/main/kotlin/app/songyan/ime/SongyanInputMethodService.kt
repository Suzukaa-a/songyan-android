package app.songyan.ime

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import app.songyan.ime.addons.AddonEditorAccess
import app.songyan.ime.addons.AddonMenu
import app.songyan.ime.addons.AddonPanelController
import app.songyan.ime.addons.AddonRegistryHolder
import app.songyan.ime.addons.AddonToolCatalog
import app.songyan.ime.addons.AddonToolExecutor
import app.songyan.ime.addons.CombinedToolExecutor
import app.songyan.ime.appearance.AppearanceRepository
import app.songyan.ime.audio.VoiceInputHostImpl
import app.songyan.ime.audio.VoiceRecorder
import app.songyan.ime.content.ClipboardHistoryRecorder
import app.songyan.ime.content.EnglishMemoryStore
import app.songyan.ime.content.QuickContentEvents
import app.songyan.ime.content.QuickContentRepository
import app.songyan.ime.content.QuickInsertCore
import app.songyan.ime.content.QuickInsertDateFormat
import app.songyan.ime.content.QuickInsertPolicy
import app.songyan.ime.content.RepositoryQuickContentPanelDataSource
import app.songyan.ime.content.SharedPreferencesQuickInsertFormatPreferences
import app.songyan.ime.content.quickInsertState
import app.songyan.ime.deploy.BuildStamps
import app.songyan.ime.deploy.DeployContract
import app.songyan.ime.deploy.DeployProcess
import app.songyan.ime.deploy.DeployStatusStore
import app.songyan.ime.deploy.DeploymentStarter
import app.songyan.ime.engine.EngineRuntimeState
import app.songyan.ime.engine.EngineStartGuard
import app.songyan.ime.engine.ImeEngineRuntime
import app.songyan.ime.engine.NeuralContextAction
import app.songyan.ime.engine.NeuralContextSyncPolicy
import app.songyan.ime.engine.ProcessExits
import app.songyan.ime.engine.SystemInputMethods
import app.songyan.ime.engine.engineNoticeFor
import app.songyan.ime.ime.ColorMode
import app.songyan.ime.ime.CopiedChipSource
import app.songyan.ime.ime.EditorConnection
import app.songyan.ime.ime.EditorPolicy
import app.songyan.ime.ime.EditorToolGatewayBridge
import app.songyan.ime.ime.EngineNoticeAction
import app.songyan.ime.ime.FieldKind
import app.songyan.ime.ime.FloatingKeyboardContainer
import app.songyan.ime.ime.ImePerf
import app.songyan.ime.ime.ImeViewOwners
import app.songyan.ime.ime.InlineAutofill
import app.songyan.ime.ime.KeyboardBackgroundDrawable
import app.songyan.ime.ime.KeyboardController
import app.songyan.ime.ime.KeyboardGeometry
import app.songyan.ime.ime.KeyboardPalette
import app.songyan.ime.ime.KeyboardPreferencesSource
import app.songyan.ime.ime.OtherInputMethod
import app.songyan.ime.ime.keyboardCallbacks
import app.songyan.ime.ime.panels.QuickInsertHost
import app.songyan.ime.ime.panels.QuickInsertState
import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.keyboard.engine.InputLanguage
import app.songyan.ime.keyboard.engine.PublishedKeyboard
import app.songyan.ime.keyboard.support.KeyFeedbackSettings
import app.songyan.ime.keyboard.support.SettingsTarget
import app.songyan.ime.prefs.LogAndContinue
import app.songyan.ime.prefs.reconcileWith
import app.songyan.ime.rime.RimeBindings
import app.songyan.ime.script.ScriptCatalogCache
import app.songyan.ime.script.ScriptRegistryHolder
import app.songyan.ime.scripttools.PreloadedToolCatalog
import app.songyan.ime.scripttools.ScriptToolCatalog
import app.songyan.ime.scripttools.ScriptToolExecutor
import app.songyan.ime.scripttools.ToolPipelineLimits
import app.songyan.ime.settings.ui.theme.ThemeMode
import app.songyan.ime.storage.AppStorage
import app.songyan.ime.storage.GenerationPublisher
import app.songyan.ime.storage.SourceCatalog
import app.songyan.ime.storage.SwitchTargets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** How long a first deployment may take before the engine notice offers the settings path. */
private const val SETTINGS_ACTION_DELAY_MS = 2_000L

// A switch to a stored package is ready in about 150 ms; only one that takes clearly longer
// (a package rebuilt after an update) says it is preparing, instead of flashing the notice.
private const val SWITCH_NOTICE_GRACE_MS = 300L
private const val NO_INPUT = -1
private const val SNAPSHOT_QUIET_MS = 5_000L
private const val ENGLISH_MEMORY_SAVE_DEBOUNCE_MS = 2_000L
private const val NEURAL_CONTEXT_WINDOW = 96
private const val NEURAL_CONTEXT_EXTERNAL_DEBOUNCE_MS = 48L
private const val NEURAL_CONTEXT_COMMIT_DEBOUNCE_MS = 80L

// Long enough for a stored generation to be swapped in, deploy process start included.
private const val TAG = "SongyanIme"

// One keyboard refresh pass: package discovery plus two small file reads. A pass that takes
// longer than this is stuck; the next keyboard show starts a fresh one instead of queueing forever.
private const val KEYBOARD_REFRESH_TIMEOUT_MS = 15_000L

class SongyanInputMethodService : InputMethodService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + LogAndContinue)
    private val editor =
        EditorConnection { currentInputConnection }.also {
            it.onAfterEditorMutation = { syncNeuralContextAfterDelete() }
        }
    private val viewOwners by lazy { ImeViewOwners() }

    /** Scratch for [onComputeInsets], which runs on every traversal of the keyboard window. */
    private val insetsLocation = IntArray(2)
    private val floatingCardRect = Rect()
    private var floatingContainer: FloatingKeyboardContainer? = null
    private var dockedBackground: KeyboardBackgroundDrawable? = null
    private val preferences: KeyboardPreferencesSource by lazy {
        val store = (application as SongyanApplication).keyboardPreferences
        val appearance = (application as SongyanApplication).appearanceRepository
        object : KeyboardPreferencesSource {
            override val layoutId = store.layoutId
            override val activeSchemaId = store.activeSchemaId
            override val keyHeight = store.keyHeight
            override val bottomGapDp = store.bottomGapDp
            override val longPressDelayMs = store.longPressDelayMs
            override val showSwitchKey = store.showSwitchKey
            override val keyPreview = store.keyPreview
            override val keyFlickDirection = store.keyFlickDirection
            override val doubleSpacePeriod = store.doubleSpacePeriod
            override val deleteSwipe = store.deleteSwipe
            override val swipeUpDeleteClearsPreedit = store.swipeUpDeleteClearsPreedit
            override val commitUndo = store.commitUndo
            override val hideIdleToolbar = store.hideIdleToolbar
            override val toolbarLayout = store.toolbarLayout
            override val voiceInputEnabled = store.voiceInputEnabled
            override val voiceInputScriptId = store.voiceInputScriptId
            override val voiceInputReviewBeforeCommit = store.voiceInputReviewBeforeCommit
            override val releaseHaptic = store.releaseHaptic
            override val oneHand = store.oneHand
            override val nineKeyCandidateSide = store.nineKeyCandidateSide
            override val oneHandWidthPercent = store.oneHandWidthPercent
            override val floating = store.floating
            override val floatingGeometry = store.floatingGeometry
            override val cursorSwipeAnywhere = store.cursorSwipeAnywhere
            override val glideTyping = store.glideTyping
            override val keyGapScaling = store.keyGapScaling
            override val widePosition = store.widePositionPercent
            override val splitMode = store.splitMode
            override val splitWidthDp = store.splitWidthDp
            override val marginWidthDp = store.marginWidthDp
            override val middleGapPercent = store.middleGapPercent
            override val sideMarginPerMille = store.sideMarginPerMille
            override val readingPlacement = store.readingPlacement
            override val shuangpinHints = store.shuangpinHints
            override val t9QuickSymbols = store.t9QuickSymbols
            override val menuHiddenSchemas = store.menuHiddenSchemas
            override val menuHiddenLayouts = store.menuHiddenLayouts

            override suspend fun setOneHand(value: String) = store.setOneHand(value)

            override suspend fun setOneHandWidthPercent(value: Int) = store.setOneHandWidthPercent(value)

            override suspend fun setFloating(value: Boolean) = store.setFloating(value)

            override suspend fun setFloatingGeometry(wire: String) = store.setFloatingGeometry(wire)

            override suspend fun setNineKeyCandidateSide(value: String) = store.setNineKeyCandidateSide(value)

            override suspend fun setKeyHeight(value: String) = store.setKeyHeight(value)

            override suspend fun setKeyPreview(value: Boolean) = store.setKeyPreview(value)

            override suspend fun setKeyFeedback(value: KeyFeedbackSettings) = store.setKeyFeedback(value)

            // The appearance store owns the light/dark choice (the settings app writes it there too);
            // writing through it also repaints every keyboard view.
            override val colorMode =
                appearance.state
                    .map { state ->
                        when (state.themeMode) {
                            ThemeMode.SYSTEM -> ColorMode.SYSTEM
                            ThemeMode.LIGHT -> ColorMode.LIGHT
                            ThemeMode.DARK -> ColorMode.DARK
                        }.wire
                    }.distinctUntilChanged()

            override suspend fun setColorMode(value: String) =
                appearance.setThemeMode(
                    when (ColorMode.resolve(value)) {
                        ColorMode.SYSTEM -> ThemeMode.SYSTEM
                        ColorMode.LIGHT -> ThemeMode.LIGHT
                        ColorMode.DARK -> ThemeMode.DARK
                    },
                )

            override val symbolLock = store.symbolLock

            override suspend fun setSymbolLock(value: Boolean) = store.setSymbolLock(value)

            override val kana12FlickOnly = store.kana12FlickOnly

            override suspend fun setKana12FlickOnly(value: Boolean) = store.setKana12FlickOnly(value)

            override val candidateTextSize = store.candidateTextSize
            override val displayFonts = (application as SongyanApplication).fontStore.displayFonts
            override val showCandidateComments = store.showCandidateComments
            override val collapsedCandidateComments = store.collapsedCandidateComments
            override val keyFeedback = store.keyFeedback

            override suspend fun setLayoutId(id: String) = store.setLayoutId(id)

            override suspend fun setActiveSchemaId(id: String) = store.setActiveSchemaId(id)

            override val layoutDefinitionId = store.layoutDefinitionId
            override val myKeyboards = store.myKeyboards

            override suspend fun setKeyboard(keyboard: PublishedKeyboard) = store.setKeyboard(keyboard)
        }
    }

    /** Quick-content data of this process; every read and write happens on its own IO lane. */
    private val contentRepository by lazy {
        // The path comes from the application's storage: `filesDir` creates its directory, which the
        // first use on the main thread would turn into a disk write.
        QuickContentRepository((application as SongyanApplication).storage.contentDir)
    }
    private val englishMemoryStore by lazy {
        EnglishMemoryStore((application as SongyanApplication).storage.contentDir.toPath())
    }
    private var englishMemorySaveJob: Job? = null
    private var englishMemoryDirty = false

    // The controller whose memory has been read from disk; saving any other one would overwrite the
    // file with a model that has not seen it yet.
    private var englishMemoryLoadedInto: KeyboardController? = null

    // One writer, so an older snapshot can never land after a newer one.
    private val englishMemoryIo = Dispatchers.IO.limitedParallelism(1)
    private val panelDataSource by lazy {
        RepositoryQuickContentPanelDataSource(contentRepository) { clipboardRecorder.setHistoryEnabled(it) }
    }
    private val clipboardRecorder by lazy { ClipboardHistoryRecorder(this, contentRepository, scope) }

    /** Created on an IO thread: its preferences read is disk IO and must stay off the main thread. */
    @Volatile
    private var quickInsert: QuickInsertCore? = null

    /** What the in-keyboard settings panel can ask for; the core may still be warming up. */
    private val quickInsertHost =
        object : QuickInsertHost {
            /** Repeating is never offered in a password / no-personalized-learning editor. */
            override fun repeatLastInput(): Boolean =
                if (quickInsertPolicy.mayReplay()) quickInsert?.performRepeat() ?: false else false

            override fun insertDateFormat(format: QuickInsertDateFormat): Boolean =
                quickInsert?.insertDateFormat(format) ?: false

            override fun quickInsertState(): QuickInsertState =
                quickInsert
                    ?.let { quickInsertState(it) }
                    ?.let { state -> if (quickInsertPolicy.mayReplay()) state else state.copy(repeatPreview = null) }
                    ?: QuickInsertState()
        }

    private var controller: KeyboardController? = null

    /** A hardware key asked for the bar in this input view; it stays until the field ends or Back. */
    private var hardwareBar = false

    /** The system wants the on-screen keyboard (it is off while a hardware keyboard is attached). */
    private var softKeys = true

    /** The extension panel currently hosting a SurfaceView in this keyboard window. */
    private var addonPanel: AddonPanelController? = null

    /** The tool list read ahead of the view build; its sources are files, so never read on main. */
    private var toolCatalogCache: PreloadedToolCatalog? = null

    /** One refresh at a time; a request that arrives meanwhile is folded into a second pass. */
    private var toolRefreshJob: Job? = null
    private var toolRefreshQueued = false

    private val inputMethods by lazy { SystemInputMethods(this) }

    /** The script catalog snapshot: the tool catalog and voice input read it, the proxy writes it. */
    private val scriptCatalogCache by lazy { ScriptCatalogCache(this) }

    /** Voice input takes; one at a time, recorded in this process. */
    private val voiceRecorder by lazy { VoiceRecorder(this) }

    /** The app side of the keyboard's voice input: recording, RECORD_AUDIO and the audio script. */
    private val voiceInputHost by lazy { VoiceInputHostImpl(this, voiceRecorder, scriptCatalogCache) }

    /** Counts input starts, so a show never restarts the keyboard on an input it already started. */
    private var inputToken = 0
    private var controllerInput = NO_INPUT

    /** The restarted editor still shows the composition; the engine keeps it too. */
    private var keepComposition = false
    private var newEditorPending = false
    private var root: FrameLayout? = null
    private var policy = EditorPolicy(false, false, false, EditorInfo.IME_ACTION_NONE)

    /** The repeat-buffer rules that follow from [policy]; kept in step by [applyPolicy]. */
    private var quickInsertPolicy = QuickInsertPolicy()

    private fun applyPolicy(value: EditorPolicy) {
        policy = value
        quickInsertPolicy = QuickInsertPolicy.of(value)
    }

    private var backend: EngineBackend? = null
    private var backDispatcher: OnBackInvokedDispatcher? = null
    private var panelBack: OnBackInvokedCallback? = null
    private var runtime: ImeEngineRuntime? = null
    private var runtimeState = EngineRuntimeState.NO_PUBLICATION
    private var settingsOffered = false
    private var otherInputMethods: List<OtherInputMethod> = emptyList()
    private var otherMethodsJob: Job? = null

    /** The activation the keyboard menu asked for, until its finish broadcast arrives. */
    private var switchRequestId: String? = null

    /**
     * The keyboard prepares the input method the user picked in its menu. A failure brings the old
     * keyboard back, so the settings path is not offered meanwhile.
     */
    private var switchingSource = false

    /** The switch outlasted [SWITCH_NOTICE_GRACE_MS], so the keyboard says it is preparing. */
    private var switchSlow = false

    private var switchJob: Job? = null

    /** The system asked for the keyboard to carry its own input method switcher (API 35+). */
    private var customSwitcherRequested = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** The settings screen writes the quick-content files directly; re-read them when it says so. */
    private val quickContentReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                if (intent.action != QuickContentEvents.ACTION_CHANGED) return
                scope.launch {
                    val state = contentRepository.refresh()
                    // Keep the capture gate in step right away: history turned off must stop
                    // clipboard reads from the next change on, not from the next process start.
                    clipboardRecorder.setHistoryEnabled(state.clipboardEnabled)
                }
            }
        }

    /** Repaints an already visible keyboard when the appearance changes in settings. */
    private val appearanceReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                if (intent.action == AppearanceRepository.ACTION_APPEARANCE_CHANGED) {
                    controller?.refreshAppearance()
                    applyWindowAppearance()
                }
            }
        }

    private val deployReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                if (intent.action ==
                    DeployContract.ACTION_DEPLOY_FINISHED
                ) {
                    val requestId = intent.getStringExtra(DeployContract.EXTRA_REQUEST_ID)
                    val switched = requestId != null && requestId == switchRequestId
                    if (switched) {
                        switchRequestId = null
                        if (!intent.getBooleanExtra(DeployContract.EXTRA_SUCCESS, false)) abandonSwitch()
                    }
                    // Deferred by the runtime while the keys are on screen; repeated broadcasts are no-ops.
                    if (switched) runtime?.refreshAfterRequestedSwitch() else runtime?.refreshIfChanged()
                    refreshOtherInputMethods()
                }
            }
        }

    // The app applies the user's per-app locale to the service context. Language splits are
    // disabled in app/build.gradle.kts (bundle { language { enableSplit = false } }), which lint's
    // build-file scan does not read from the Kotlin DSL, so the warning is suppressed here.
    @SuppressLint("AppBundleLocaleChanges")
    override fun attachBaseContext(newBase: Context) {
        val locales =
            if (Build.VERSION.SDK_INT >= 33) {
                newBase.getSystemService(android.app.LocaleManager::class.java).applicationLocales
            } else {
                android.os.LocaleList.getEmptyLocaleList()
            }
        val localized =
            if (locales.isEmpty) {
                newBase
            } else {
                val configuration = android.content.res.Configuration()
                configuration.setLocales(locales)
                newBase.createConfigurationContext(configuration)
            }
        super.attachBaseContext(localized)
    }

    override fun onCreate() {
        super.onCreate()
        val app = application as SongyanApplication
        val factory = app.publishedEngineFactory
        if (factory == null) {
            runtimeState = EngineRuntimeState.FAILED
        } else {
            runtime =
                ImeEngineRuntime(
                    storage = app.storage,
                    publisher = GenerationPublisher(app.storage),
                    deployStatus = DeployStatusStore(app.storage),
                    factory = factory,
                    appName = app.rimeAppName,
                    appVersion = BuildConfig.VERSION_NAME,
                    // The runtime never holds a Context; the first deployment is started from here.
                    requestFirstDeploy = {
                        DeploymentStarter.requestEnsureDeployed(this@SongyanInputMethodService)
                    },
                    currentStamp = { BuildStamps.current() },
                    ownership = app.engineOwnership,
                    startGuard =
                        EngineStartGuard(
                            app.storage,
                            previousExit = { since -> ProcessExits.previousExit(app, since) },
                        ),
                    requestBuiltin = { DeploymentStarter.requestActivateBuiltin(this@SongyanInputMethodService) },
                    deployAlive = { DeployProcess.isAlive(app) },
                    beforeEngine = { record -> app.keyboardPreferences.reconcileWith(record) },
                    learningMerger = { record ->
                        RimeBindings.learningMerger(
                            generationDir = app.storage.generationDir(record.generation),
                            appName = app.rimeAppName,
                            appVersion = BuildConfig.VERSION_NAME,
                        )
                    },
                    callbacks =
                        object : ImeEngineRuntime.Callbacks {
                            override fun onState(state: EngineRuntimeState) {
                                runtimeState = state
                                renderRuntimeState()
                                if (state == EngineRuntimeState.READY) {
                                    controller?.settleSwitch()
                                    refreshOtherInputMethods()
                                }
                            }

                            override fun onEngine(backend: EngineBackend) {
                                bindBackend(backend)
                            }

                            override suspend fun awaitInputIdle() {
                                controller?.awaitIdle()
                            }

                            override fun onEngineReleased() {
                                backend = null
                                controller?.unbind()
                                editor.abandon()
                            }
                        },
                ).also { it.ensureStarted() }
            DeploymentStarter.completeCompanionsIfPending(this)
        }
        ContextCompat.registerReceiver(
            this,
            deployReceiver,
            IntentFilter(DeployContract.ACTION_DEPLOY_FINISHED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ContextCompat.registerReceiver(
            this,
            appearanceReceiver,
            IntentFilter(AppearanceRepository.ACTION_APPEARANCE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ContextCompat.registerReceiver(
            this,
            quickContentReceiver,
            IntentFilter(QuickContentEvents.ACTION_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        scope.launch(Dispatchers.IO) {
            contentRepository.refresh()
            quickInsert =
                QuickInsertCore(
                    preferences = SharedPreferencesQuickInsertFormatPreferences(this@SongyanInputMethodService),
                    confirmComposition = { confirmCompositionForInsert() },
                    insert = { text -> commitQuickText(text) },
                    onChange = { controller?.onTextInserted() },
                    // Dates follow the input language, so the text matches what the user types.
                    inputLanguage = { controller?.inputLanguage ?: InputLanguage.ZH_HANS },
                )
        }
        clipboardRecorder.start()
        // Read the tool list and the extension snapshot before the first view asks for them.
        ensureToolCatalog()
        refreshKeyboardTools()
    }

    /**
     * The keyboard confirms its composition through the engine before it asks for a quick insert;
     * text must never land inside (or ahead of) a spelling that is still in the field.
     */
    private fun confirmCompositionForInsert(): Boolean = !editor.composing

    /** Commits quick-insert text through the same editor path a candidate takes. */
    private fun commitQuickText(text: String): Boolean = editor.update("", listOf(text), false)

    /**
     * Shows the engine's state as the keyboard's notice. The keyboard window stays up, so the user can
     * switch input methods, but without a stand-in for the engine it draws no keys and commits nothing.
     */
    private fun renderRuntimeState() {
        mainHandler.removeCallbacks(showSettingsAction)
        // The settings path always works: starting the :deploy service from the IME process can be
        // rejected by background foreground-service restrictions on Android 12+.
        if (runtimeState != EngineRuntimeState.PREPARING) endSwitch()
        if (runtimeState == EngineRuntimeState.READY) {
            settingsOffered = false
        } else if (runtimeState == EngineRuntimeState.PREPARING && !settingsOffered && !switchingSource) {
            mainHandler.postDelayed(showSettingsAction, SETTINGS_ACTION_DELAY_MS)
        }
        val quietSwitch = switchingSource && !switchSlow && runtimeState == EngineRuntimeState.PREPARING
        controller?.setEngineNotice(
            if (quietSwitch) {
                null
            } else {
                engineNoticeFor(runtimeState, settingsOffered, keysType = backend?.directInputOnly == true)
            },
        )
    }

    private val showSwitchPreparing =
        Runnable {
            if (switchingSource) {
                switchSlow = true
                runtimeState = EngineRuntimeState.PREPARING
                renderRuntimeState()
            }
        }

    private fun endSwitch() {
        mainHandler.removeCallbacks(showSwitchPreparing)
        switchingSource = false
        switchSlow = false
    }

    /** A slow first deployment should offer the settings path, not only a retry button. */
    private val showSettingsAction =
        Runnable {
            if (runtimeState == EngineRuntimeState.PREPARING) {
                settingsOffered = true
                renderRuntimeState()
            }
        }

    /**
     * The input methods of the other stored packages, for the keyboard menu. Read on IO: the catalog
     * lists the sources directory and reads each manifest. Cheap enough to repeat on every show.
     */
    private fun refreshOtherInputMethods() {
        val storage = (application as SongyanApplication).storage
        otherMethodsJob?.cancel()
        otherMethodsJob =
            scope.launch {
                val methods = withContext(Dispatchers.IO) { readOtherInputMethods(storage) }
                otherInputMethods = methods
                controller?.setOtherInputMethods(methods)
            }
    }

    private fun readOtherInputMethods(storage: AppStorage): List<OtherInputMethod> {
        val catalog = SourceCatalog(storage)
        val active = GenerationPublisher(storage).readActive()?.sourceId
        val damaged = catalog.damaged().toSet()
        return SwitchTargets
            .of(catalog.list(), active)
            .filter { it.sourceId !in damaged }
            .flatMap { manifest ->
                manifest.schemes.map {
                    OtherInputMethod(
                        manifest.sourceId,
                        it.schemaId,
                        it.name.ifBlank { it.schemaId },
                        manifest.displayName,
                    )
                }
            }
    }

    /**
     * The user picked another package's input method in the menu: its choice is saved for the
     * reconciliation that follows, then the deploy process activates the package. The old keys fade
     * out at once, since they would type into the input method the user just left; the new keys fade
     * in the moment the package is ready, and only a wait past [SWITCH_NOTICE_GRACE_MS] says the
     * keyboard is preparing
     * (see [ImeEngineRuntime.allowNextSwapWhileShown]). A switch that fails leaves the running
     * engine, which never stopped, back on screen.
     */
    private fun switchSource(
        sourceId: String,
        schemaId: String,
    ) {
        val running = runtime ?: return
        val app = application as SongyanApplication
        val requestId = DeployContract.newRequestId()
        switchRequestId = requestId
        endSwitch()
        switchingSource = true
        mainHandler.postDelayed(showSwitchPreparing, SWITCH_NOTICE_GRACE_MS)
        switchJob?.cancel()
        switchJob =
            scope.launch {
                withContext(Dispatchers.IO) { app.keyboardPreferences.requestInputMethod(sourceId, schemaId) }
                running.allowNextSwapWhileShown()
                if (!DeploymentStarter.requestActivate(this@SongyanInputMethodService, sourceId, requestId)) {
                    switchRequestId = null
                    abandonSwitch()
                }
            }
    }

    private fun abandonSwitch() {
        val running = runtime ?: return
        running.allowNextSwapWhileShown(false)
        endSwitch()
        controller?.cancelPendingSwitch()
        if (running.isRunning && runtimeState == EngineRuntimeState.PREPARING) {
            runtimeState = EngineRuntimeState.READY
            renderRuntimeState()
        }
    }

    private fun retryEngine() {
        runtimeState = EngineRuntimeState.PREPARING
        renderRuntimeState()
        runtime?.rebuildRetried()
        // Rebuild what the user is typing with, never silently the built-in package.
        DeploymentStarter.requestRedeployActive(this)
    }

    /** The editor operations the extension panel may use, on top of the keyboard's EditorConnection. */
    private fun addonEditorAccess(): AddonEditorAccess =
        object : AddonEditorAccess {
            override val hasEditor: Boolean
                get() = currentInputConnection != null

            override val isPassword: Boolean
                get() = policy.fieldKind == FieldKind.PASSWORD

            override val isComposing: Boolean
                get() = editor.composing

            override val selection: IntRange?
                get() {
                    if (!editor.selection.known) return null
                    val start = minOf(editor.selection.start, editor.selection.end)
                    val end = maxOf(editor.selection.start, editor.selection.end)
                    return start until end
                }

            override fun selectedText(): String? = currentInputConnection?.getSelectedText(0)?.toString()

            override fun textBeforeCursor(maxUnits: Int): String? =
                currentInputConnection?.getTextBeforeCursor(maxUnits, 0)?.toString()

            override fun insert(text: String) {
                editor.update("", listOf(text))
            }

            override fun deleteBefore(units: Int) {
                editor.deleteBeforeCursor(units)
            }
        }

    /** Enabled extensions that offer their own panel, for the input-method menu's extension section. */
    private fun addonPanelEntries(): List<Pair<String, String>> = AddonMenu.entries(AddonRegistryHolder.current)

    /**
     * The one tool catalog of this service: scripts plus installed extensions, read ahead on IO.
     * Built once, before the first keyboard view exists, so the toolbar's first frame already sees
     * the preloaded list instead of waiting for the read that the view build starts.
     */
    private fun ensureToolCatalog(): PreloadedToolCatalog =
        toolCatalogCache
            ?: PreloadedToolCatalog(
                buildList {
                    add(ScriptToolCatalog { scriptCatalogCache.enabledEntries() })
                    AddonRegistryHolder.current?.let { add(AddonToolCatalog(it)) }
                },
            ).also { toolCatalogCache = it }

    /**
     * Re-reads the extension registry and the tool list off the main thread. Called when an input
     * view is built, when the keyboard shows and when the input-method menu opens: settings may
     * have enabled an extension since the last scan, and the script snapshot is a file.
     */
    private fun refreshKeyboardTools() {
        if (toolRefreshJob?.isActive == true) {
            toolRefreshQueued = true
            return
        }
        toolRefreshJob =
            scope.launch {
                do {
                    toolRefreshQueued = false
                    val finished =
                        withTimeoutOrNull(KEYBOARD_REFRESH_TIMEOUT_MS) {
                            AddonRegistryHolder.current?.let { registry ->
                                runCatching { registry.refreshOnKeyboardShow() }
                                    .onFailure { error ->
                                        if (error is CancellationException) throw error
                                        Log.w(TAG, "extension registry refresh failed", error)
                                    }
                            }
                            val toolsChanged =
                                toolCatalogCache?.let { catalog ->
                                    runCatching { catalog.refresh() }
                                        .onFailure { error ->
                                            if (error is CancellationException) throw error
                                            Log.w(TAG, "tool catalog refresh failed", error)
                                        }.getOrDefault(false)
                                } == true
                            // A menu opened while the scan was still running gets its rows now,
                            // and the toolbar shows the tool entry without waiting for a keystroke.
                            controller?.refreshExtensionMenu()
                            if (toolsChanged) controller?.onToolCatalogRefreshed()
                        }
                    if (finished == null) Log.w(TAG, "keyboard tool refresh timed out")
                } while (toolRefreshQueued && isActive)
            }
    }

    /**
     * Opens settings on [target]. CLEAR_TOP reuses a running settings screen instead of stacking a
     * second one, and the target makes it land on that page rather than wherever it was left.
     */
    private fun openSongyanSettings(target: SettingsTarget = SettingsTarget.HOME) {
        startActivity(SongyanSettingsActivity.intent(this, target))
    }

    private fun updatePanelBack(visible: Boolean) {
        if (Build.VERSION.SDK_INT < 33) return
        val callback =
            panelBack ?: OnBackInvokedCallback {
                if (addonPanel?.close() != true) controller?.closePanels()
            }.also { panelBack = it }
        backDispatcher?.unregisterOnBackInvokedCallback(callback)
        backDispatcher = null
        if (visible) {
            backDispatcher = root?.findOnBackInvokedDispatcher()
            backDispatcher?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        }
    }

    override fun onCreateInputView(): View {
        // Script tools: the catalog only reads the host's cached metadata (no proxy, no script bytes);
        // the executor starts the proxy and the engine only when the user runs a tool.
        // Cold-start metadata: one small snapshot file the proxy refreshes after every catalog
        // change; reading it binds nothing and never touches a script or the engine.
        // One tool list, three kinds of implementations: scripts, built-in modules and installed
        // extensions. The extension catalog only reads the cached handshake (no binding); its
        // executor binds on the press, enforces its own deadline and disconnects again.
        // The toolbar is built on the main thread: the catalog it asks for tools must answer from a
        // snapshot. It was built (and its IO read started) when the service was created; the show
        // refresh keeps it current and tools() itself never reads.
        val addons = AddonRegistryHolder.current
        val toolCatalog = ensureToolCatalog()
        val toolBridge =
            EditorToolGatewayBridge(
                editor = editor,
                catalog = toolCatalog,
                toolLimits = ToolPipelineLimits.PRODUCTION,
                info = { currentInputEditorInfo },
            )
        val scriptExecutor = ScriptToolExecutor { ScriptRegistryHolder.current }
        val toolExecutor =
            if (addons == null) {
                scriptExecutor
            } else {
                CombinedToolExecutor(
                    scriptExecutor,
                    AddonToolExecutor(
                        this,
                        addons,
                        timeoutMillis = ToolPipelineLimits.PRODUCTION.timeoutMillis - 500,
                    ),
                )
            }
        val richMediaCommitter =
            RichMediaCommitter(
                context = this,
                scope = scope,
                currentConnection = { currentInputConnection },
                currentEditorInfo = { currentInputEditorInfo },
            )
        val pad =
            KeyboardController(
                this,
                scope,
                editor
                    .keyboardCallbacks(
                        action = { currentInputEditorInfo?.let { editor.performAction(policy, it.actionId) } ?: false },
                        onCommitted = { text ->
                            // A private editor's text must not seed the repeat buffer: the buffer
                            // outlives the field and can be replayed into another app.
                            if (quickInsertPolicy.mayRecordCommit()) quickInsert?.recordCommitted(text)
                            controller?.onTextInserted()
                        },
                        panelsChanged = { updatePanelBack(it) },
                        openSettings = { openSongyanSettings() },
                        hideKeyboard = { requestHideSelf(0) },
                        automaticCapsWanted = { updateAutomaticCaps() },
                        openSettingsPage = { openSongyanSettings(it) },
                        clipboard = getSystemService(android.content.ClipboardManager::class.java),
                        inputMethods = inputMethods,
                        engineNoticeAction = { action ->
                            when (action) {
                                EngineNoticeAction.RETRY -> retryEngine()
                                EngineNoticeAction.SETTINGS ->
                                    openSongyanSettings(
                                        if (runtimeState == EngineRuntimeState.NEEDS_SCHEME) {
                                            SettingsTarget.ADD_SCHEME
                                        } else {
                                            SettingsTarget.HOME
                                        },
                                    )
                            }
                        },
                        switchSource = { sourceId, schemaId -> switchSource(sourceId, schemaId) },
                    ).copy(
                        commitContent = { uri, mimeType, description ->
                            richMediaCommitter.commit(uri, mimeType, description)
                            true
                        },
                    ),
                preferences,
                quickContentDataSource = panelDataSource,
                quickInsert = quickInsertHost,
                copiedChipSource =
                    CopiedChipSource(
                        clipboard = getSystemService(android.content.ClipboardManager::class.java),
                        scope = scope,
                        resolveUriMime = { uriString ->
                            withContext(Dispatchers.IO) {
                                runCatching { contentResolver.getType(android.net.Uri.parse(uriString)) }.getOrNull()
                            }
                        },
                    ),
                toolBridge = toolBridge,
                toolExecutor = toolExecutor,
                voiceInputHost = voiceInputHost,
                extensionPanels = ::addonPanelEntries,
                onOpenExtensionPanel = { packageName -> addonPanel?.open(packageName) },
                onMenuOpening = { refreshKeyboardTools() },
            )
        flushEnglishMemoryIfDirty()
        controller?.retire()
        controller = pad
        pad.setOnEnglishMemoryChanged { scheduleEnglishMemorySave() }
        scope.launch {
            val loaded = withContext(englishMemoryIo) { englishMemoryStore.read() }
            if (controller === pad) {
                pad.loadEnglishMemory(loaded)
                englishMemoryLoadedInto = pad
            }
        }
        pad.setCustomSwitcherRequested(customSwitcherRequested)
        pad.setOtherInputMethods(otherInputMethods)
        controllerInput = NO_INPUT
        val palette = KeyboardPalette.from(this)
        val surface =
            KeyboardBackgroundDrawable(palette).also {
                it.onBottomToneChanged = { applyWindowAppearance() }
            }
        dockedBackground = surface
        val floatingWrapper =
            FloatingKeyboardContainer(this, pad.view).apply {
                onDockRequested = { pad.exitFloatingMode() }
                onGeometryCommitted = { landscape, geometry -> pad.saveFloatingGeometry(landscape, geometry) }
                onCardBoundsChanged = { root?.invalidate() }
            }
        floatingContainer = floatingWrapper
        // A FrameLayout, not a column: the extension panel's SurfaceView and its loading/error chip
        // are drawn over the keyboard instead of beside it, so the IME window keeps its height while
        // the panel binds and the keyboard stays visible underneath (no blank window).
        val container =
            FrameLayout(this).apply {
                clipChildren = false
                clipToPadding = false
                background = if (pad.floatingEnabled) null else surface
            }
        container.addView(
            floatingWrapper,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        root = container
        pad.onFloatingStateChanged = { isFloating ->
            floatingWrapper.floating = isFloating
            if (isFloating) {
                floatingWrapper.updateSavedPositions(pad.floatingPositions)
            }
            container.background = if (isFloating) null else dockedBackground
            if (isFloating) container.setPadding(0, 0, 0, 0)
            applyWindowAppearance()
            updateFullscreenMode()
            container.requestApplyInsets()
            container.requestLayout()
        }
        pad.onFloatingPositionsChanged = { positions ->
            floatingWrapper.updateSavedPositions(positions)
        }
        pad.onFloatingHeightResizeEvent = { event ->
            when (event) {
                KeyboardController.FloatingHeightResizeEvent.BEGIN -> floatingWrapper.beginBottomAnchoredResize()
                KeyboardController.FloatingHeightResizeEvent.COMMIT -> floatingWrapper.commitBottomAnchoredResize()
                KeyboardController.FloatingHeightResizeEvent.CANCEL -> floatingWrapper.cancelBottomAnchoredResize()
            }
        }
        floatingWrapper.updateSavedPositions(pad.floatingPositions)
        floatingWrapper.floating = pad.floatingEnabled
        viewOwners.install(container)
        addonPanel?.destroy()
        addonPanel =
            AddonRegistryHolder.current?.let { registry ->
                AddonPanelController(
                    context = this,
                    container = floatingWrapper.panelContainer,
                    keyboardView = pad.view,
                    editorAccess = addonEditorAccess(),
                    editorInfo = { currentInputEditorInfo },
                    registry = registry,
                    onShownChanged = { shown -> updatePanelBack(shown) },
                    onFailed = {
                        Toast.makeText(this, R.string.addon_panel_failed, Toast.LENGTH_SHORT).show()
                    },
                )
            }
        // A view rebuilt for a configuration change continues the composition the editor still shows.
        backend?.let { pad.bind(it, keepComposition = editor.composing) }
        pad.configure(policy)
        pad.setBarOnly(!softKeys)
        window?.window?.setDecorFitsSystemWindows(false)
        applyWindowAppearance()
        container.setOnApplyWindowInsetsListener { view, insets ->
            // The cutout side is padded too, and the container's own background paints under it.
            val bars =
                insets.getInsets(
                    WindowInsets.Type.navigationBars() or
                        WindowInsets.Type.captionBar() or
                        WindowInsets.Type.displayCutout(),
                )
            val safeFloatingBars =
                insets.getInsets(
                    WindowInsets.Type.systemBars() or
                        WindowInsets.Type.displayCutout(),
                )
            floatingWrapper.updateSafeInsets(
                safeFloatingBars.left,
                safeFloatingBars.top,
                safeFloatingBars.right,
                safeFloatingBars.bottom,
            )
            if (pad.floatingEnabled) {
                if (view.paddingLeft != 0 ||
                    view.paddingTop != 0 ||
                    view.paddingRight != 0 ||
                    view.paddingBottom != 0
                ) {
                    view.setPadding(0, 0, 0, 0)
                }
            } else {
                if (view.paddingBottom != bars.bottom) layOutAgainBeforeDrawing(view)
                view.setPadding(bars.left, 0, bars.right, bars.bottom)
            }
            val bottomPx = bars.bottom
            val bottomDp = bottomPx / resources.displayMetrics.density
            val prevBottomDp = KeyboardGeometry.systemBottomInsetDp
            if (kotlin.math.abs(prevBottomDp - bottomDp) >= 0.5f) {
                val heightDp = resources.configuration.screenHeightDp
                val prevAuto = KeyboardGeometry.autoBottomGapDp(prevBottomDp, heightDp)
                val nextAuto = KeyboardGeometry.autoBottomGapDp(bottomDp, heightDp)
                KeyboardGeometry.systemBottomInsetDp = bottomDp
                if (KeyboardGeometry.bottomGapDp == null && prevAuto != nextAuto) {
                    layOutAgainBeforeDrawing(view) {
                        if (controller === pad && KeyboardGeometry.bottomGapDp == null) {
                            pad.refreshAppearance()
                        }
                    }
                }
            }
            insets
        }
        renderRuntimeState()
        refreshKeyboardTools()
        return container
    }

    /**
     * The first bars can arrive after the window took its height, and that layout pass only squeezes the
     * keys into it. Another pass lets the wrap-content window grow, and nothing is drawn before it:
     * Android 14 can leave a window that grows while it slides in at its old, lower position.
     */
    private fun layOutAgainBeforeDrawing(
        view: View,
        update: () -> Unit = {},
    ) {
        view.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    view.viewTreeObserver.removeOnPreDrawListener(this)
                    update()
                    view.requestLayout()
                    return false
                }
            },
        )
    }

    // No extract editor for a bar that stands alone or while floating mode is active.
    override fun onEvaluateFullscreenMode(): Boolean =
        controller?.floatingEnabled != true &&
            softKeys &&
            KeyboardGeometry.fullscreenEditor(super.onEvaluateFullscreenMode(), resources.configuration.screenHeightDp)

    /**
     * The system keeps the on-screen keyboard off while a hardware keyboard is attached, unless the
     * user turned "show on-screen keyboard" on. That decision is honoured for the keys; the candidate
     * bar alone is shown once a hardware key asked for it, because there is no other place for it.
     */
    override fun onEvaluateInputViewShown(): Boolean {
        // The platform's answer is always asked, even when the test value decides.
        val system = super.onEvaluateInputViewShown()
        softKeys = systemSoftKeysForTest ?: system
        controller?.setBarOnly(!softKeys)
        return softKeys || hardwareBar
    }

    /** The keyboard exists as soon as a hardware key needs it, before any show of the input view. */
    private fun ensureKeyboard(): KeyboardController? {
        if (controller == null) {
            onEvaluateInputViewShown()
            setInputView(onCreateInputView())
        }
        startControllerInput()
        return controller
    }

    /**
     * Hardware keys go to the engine through the keyboard's queue; what it leaves is sent to the
     * app again. System keys, a missing engine or connection, and key-event editors stay with the
     * platform.
     */
    private fun routeHardwareKey(event: KeyEvent): Boolean {
        if (event.isSystem ||
            KeyEvent.isGamepadButton(event.keyCode) ||
            event.flags and KeyEvent.FLAG_SOFT_KEYBOARD != 0 ||
            currentInputConnection == null ||
            backend == null ||
            runtimeState != EngineRuntimeState.READY ||
            editor.keyEventEditor
        ) {
            return false
        }
        val pad = ensureKeyboard() ?: return false
        val taken = pad.hardwareKey(event)
        // Whatever hid the window (Back, or the system keeping the keys off), a composition must not
        // run unseen: Space would commit a candidate the user never saw.
        if (taken && event.action == KeyEvent.ACTION_DOWN && pad.isTypingKey(event) && !isInputViewShown) {
            if (!softKeys) hardwareBar = true
            updateInputViewShown()
            requestShowSelf(0)
            showWindow(true)
        }
        return taken
    }

    /**
     * The window is wrap-content, so the keyboard's top is the window's top; the insets still come from
     * the keyboard view itself rather than from the window, the way AOSP LatinIME, Trime and FlorisBoard
     * do it: the app is resized to the keyboard's top, sees everything above it, and only the keyboard
     * takes touches. Fullscreen (extract) mode keeps the platform's own computation.
     */
    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val keyboard = root ?: return
        if (isFullscreenMode || !keyboard.isShown || keyboard.height == 0) return
        val pad = controller
        val floating = floatingContainer
        if (pad?.floatingEnabled == true && floating != null) {
            val windowHeight =
                window
                    ?.window
                    ?.decorView
                    ?.height
                    ?.takeIf { it > 0 } ?: keyboard.height
            outInsets.contentTopInsets = windowHeight
            outInsets.visibleTopInsets = windowHeight
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
            if (floating.cardBoundsInWindow(floatingCardRect)) {
                outInsets.touchableRegion.set(floatingCardRect)
            } else {
                outInsets.touchableRegion.setEmpty()
            }
            return
        }
        val location = insetsLocation
        keyboard.getLocationInWindow(location)
        val top = location[1]
        outInsets.contentTopInsets = top
        outInsets.visibleTopInsets = top
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
        outInsets.touchableRegion.set(location[0], top, location[0] + keyboard.width, top + keyboard.height)
    }

    /**
     * When the IME explicitly hides the system IME navigation bar, the system can request a replacement
     * switcher. This callback does not report whether a vendor provides a switcher in its navigation bar.
     */
    override fun onCustomImeSwitcherButtonRequestedVisible(visible: Boolean) {
        customSwitcherRequested = visible
        controller?.setCustomSwitcherRequested(visible)
    }

    /** Keeps the window bars in step with the keyboard palette in both themes. */
    private fun applyWindowAppearance() {
        val palette = KeyboardPalette.from(this)
        val floating = controller?.floatingEnabled == true
        val surface = dockedBackground
        surface?.palette = palette
        floatingContainer?.refreshAppearance(palette)
        val light = surface?.bottomIsLight ?: palette.isLight
        val systemLight =
            resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK !=
                android.content.res.Configuration.UI_MODE_NIGHT_YES
        val navLight = if (floating) systemLight else light
        window?.window?.apply {
            // While floating, the bar is transparent over the host app and follows system light/dark.
            // While docked, a gradient or picture runs under the bar and icons follow the keyboard surface.
            navigationBarColor = if (floating || palette.surface == 0) Color.TRANSPARENT else palette.background
            isNavigationBarContrastEnforced = !floating && palette.surface != 0
            insetsController?.setSystemBarsAppearance(
                if (navLight) WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0,
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        ServiceLocale.apply(resources, ServiceLocale.wanted(this))
        // The keyboard is a live window: a day/night or font-scale switch must not leave the
        // already-built views with yesterday's palette.
        controller?.refreshAppearance()
        applyWindowAppearance()
        addonPanel?.updatePanelContext()
        val attached =
            newConfig.keyboard != android.content.res.Configuration.KEYBOARD_NOKEYS &&
                newConfig.hardKeyboardHidden != android.content.res.Configuration.HARDKEYBOARDHIDDEN_YES
        controller?.setHardwareKeyboardAttached(attached)
        if (!attached) hardwareBar = false
        updateInputViewShown()
    }

    /** The application hands over its single prebuilt engine after asynchronous preparation. */
    fun bindBackend(value: EngineBackend) {
        backend = value
        controller?.bind(value)
        runtimeState = EngineRuntimeState.READY
        renderRuntimeState()
    }

    override fun onStartInput(
        info: EditorInfo,
        restarting: Boolean,
    ) {
        super.onStartInput(info, restarting)
        cancelNeuralContextSync()
        keepComposition = editor.startInput(info, restarting)
        if (!restarting) newEditorPending = true
        inputToken++
        applyPolicy(EditorPolicy.from(info))
        // The repeat target is session state: a new input connection, or a private editor, must
        // never be able to replay text typed into another field, host or app.
        if (quickInsertPolicy.mustResetOnNewSession(restarting)) quickInsert?.resetContext()
        clipboardRecorder.setCaptureAllowed(false)
        startControllerInput()
    }

    /** Starts the keyboard on the current input exactly once, however many shows follow. */
    private fun startControllerInput() {
        val pad = controller ?: return
        if (controllerInput == inputToken) return
        controllerInput = inputToken
        pad.startInput(policy, keepComposition, newEditor = newEditorPending)
        newEditorPending = false
    }

    override fun onStartInputView(
        info: EditorInfo,
        restarting: Boolean,
    ) {
        super.onStartInputView(info, restarting)
        // A panel belonged to the editor that was focused before; the new show starts on the keys.
        addonPanel?.close()
        // The Extensions page may have enabled an extension since the last scan; the next menu open must
        // show it without restarting the input-method process.
        refreshKeyboardTools()
        snapshotJob?.cancel()
        ImePerf.refresh()
        ImePerf.showStart()
        armShowMetric()
        viewOwners.show()
        runtime?.setInputViewShown(true)
        runtime?.refreshIfChanged()
        refreshOtherInputMethods()
        applyPolicy(EditorPolicy.from(info))
        // The keyboard window lives across shows: re-resolve the palette here so a change made in
        // settings (appearance, dynamic colour, light/dark) is in effect on the next show. The
        // resolution is cached per appearance revision, so an unchanged show costs two volatile reads.
        controller?.refreshAppearance()
        controller?.configure(policy)
        startControllerInput()
        // The clipboard is only read while the keyboard is on screen in a field that may be observed;
        // a clip copied while it was hidden is taken now.
        clipboardRecorder.setCaptureAllowed(!policy.privateInput)
        if (!policy.privateInput) {
            clipboardRecorder.catchUp()
            when (
                NeuralContextSyncPolicy.onStartInputView(
                    policy.privateInput,
                    info.initialSelStart,
                    info.initialSelEnd,
                )
            ) {
                NeuralContextAction.CLEAR_IMMEDIATE -> {
                    cancelNeuralContextSync()
                    controller?.setNeuralContext("")
                }

                NeuralContextAction.READ_DEFERRED -> scheduleNeuralContextRead(0L)
                NeuralContextAction.SKIP -> cancelNeuralContextSync()
            }
        } else {
            cancelNeuralContextSync()
            runtime?.trimNeuralMemory()
        }
        controller?.onWindowShown()
        updateAutomaticCaps()
        root?.requestApplyInsets()
    }

    /** Ends the show metric on the first pre-draw of the IME window, then detaches. */
    private fun armShowMetric() {
        val view = window?.window?.decorView ?: root ?: return
        val observer = view.viewTreeObserver
        if (!observer.isAlive) return
        observer.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (observer.isAlive) observer.removeOnPreDrawListener(this)
                    ImePerf.showFirstFrame()
                    return true
                }
            },
        )
    }

    private fun updateAutomaticCaps() {
        // Chinese input has no automatic capital: do not ask the editor on every selection update.
        if (controller?.wantsAutomaticShift != true) return
        val caps = editor.automaticCapsMode(currentInputEditorInfo?.inputType ?: 0)
        controller?.setAutomaticShift(caps != 0)
    }

    override fun onUpdateCursorAnchorInfo(cursorAnchorInfo: CursorAnchorInfo?) {
        super.onUpdateCursorAnchorInfo(cursorAnchorInfo)
        if (cursorAnchorInfo != null) {
            editor.onVoiceCursorAnchor(cursorAnchorInfo.selectionStart, cursorAnchorInfo.selectionEnd)
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        val movedAway =
            editor.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (movedAway) controller?.discardComposition()
        if (editor.selectionMovedExternally) controller?.onSelectionMovedExternally()
        controller?.onEditorSelectionChanged(newSelStart, newSelEnd)
        when (
            NeuralContextSyncPolicy.onSelectionUpdated(
                privateInput = policy.privateInput,
                isComposing = controller?.isComposing == true,
                candidatesStart = candidatesStart,
                candidatesEnd = candidatesEnd,
                newSelStart = newSelStart,
                newSelEnd = newSelEnd,
            )
        ) {
            NeuralContextAction.CLEAR_IMMEDIATE -> {
                cancelNeuralContextSync()
                controller?.setNeuralContext("")
            }

            NeuralContextAction.READ_DEFERRED -> {
                val debounceMs =
                    if (editor.selectionMovedExternally) {
                        NEURAL_CONTEXT_EXTERNAL_DEBOUNCE_MS
                    } else {
                        NEURAL_CONTEXT_COMMIT_DEBOUNCE_MS
                    }
                scheduleNeuralContextRead(debounceMs)
            }

            NeuralContextAction.SKIP -> cancelNeuralContextSync()
        }
        updateAutomaticCaps()
    }

    private var neuralContextSyncJob: Job? = null

    private fun cancelNeuralContextSync() {
        neuralContextSyncJob?.cancel()
        neuralContextSyncJob = null
    }

    /**
     * Coalesces post-delete / cursor-move context reads off the hot key/repeat/swipe frame so
     * held Backspace or spacebar cursor swipes never block the main thread on Binder IPC per tick.
     */
    private fun syncNeuralContextAfterDelete() {
        if (policy.privateInput || controller?.isComposing == true) return
        scheduleNeuralContextRead(delayMs = 40L)
    }

    /**
     * Reads left context off the active selection/show frame so a blocking `getTextBeforeCursor`
     * Binder round trip never stalls host send-clear animations (e.g. Telegram) or IME popup.
     */
    private fun scheduleNeuralContextRead(delayMs: Long) {
        neuralContextSyncJob?.cancel()
        val expectedToken = inputToken
        neuralContextSyncJob =
            scope.launch {
                if (delayMs > 0L) delay(delayMs) else yield()
                if (inputToken != expectedToken || policy.privateInput || controller?.isComposing == true) {
                    return@launch
                }
                // Preserve Rime's commit-tracked context within the same field when a host editor
                // (e.g. WebView/Flutter/custom Compose field) returns null from getTextBeforeCursor.
                val beforeCursor = currentInputConnection?.getTextBeforeCursor(NEURAL_CONTEXT_WINDOW, 0)?.toString()
                if (beforeCursor != null) {
                    controller?.setNeuralContext(beforeCursor)
                }
            }
    }

    override fun onFinishInput() {
        cancelNeuralContextSync()
        hardwareBar = false
        clipboardRecorder.setCaptureAllowed(false)
        controller?.onWindowHidden()
        editor.finishInput(currentInputEditorInfo)
        controller?.finishInput()
        quickInsert?.resetContext()
        super.onFinishInput()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        cancelNeuralContextSync()
        // Back or a finished input took the bar down; the next printable key brings it back.
        hardwareBar = false
        clipboardRecorder.setCaptureAllowed(false)
        addonPanel?.close()
        controller?.onWindowHidden()
        // Hidden while the editor stays (Back, a hardware keyboard): nothing may keep composing unseen.
        if (finishingInput) controller?.closeAll() else controller?.hideInput()
        // A generation published while the keys were on screen is loaded now.
        runtime?.setInputViewShown(false)
        viewOwners.hide()
        flushEnglishMemoryIfDirty()
        scheduleLearningSnapshot()
        super.onFinishInputView(finishingInput)
    }

    private fun scheduleEnglishMemorySave() {
        englishMemoryDirty = true
        englishMemorySaveJob?.cancel()
        englishMemorySaveJob =
            scope.launch {
                delay(ENGLISH_MEMORY_SAVE_DEBOUNCE_MS)
                flushEnglishMemoryIfDirty()
            }
    }

    private fun flushEnglishMemoryIfDirty() {
        if (!englishMemoryDirty) return
        val loaded = controller?.takeIf { it === englishMemoryLoadedInto } ?: return
        val snapshot = loaded.snapshotEnglishMemory()
        englishMemoryDirty = false
        englishMemorySaveJob?.cancel()
        englishMemorySaveJob = null
        // ATOMIC: the write still runs when onDestroy cancels the scope right after this call.
        scope.launch(start = CoroutineStart.ATOMIC) {
            withContext(englishMemoryIo + NonCancellable) {
                englishMemoryStore.write(snapshot)
            }
        }
    }

    private var snapshotJob: Job? = null

    /**
     * The keyboard is hidden: a quiet moment to keep a copy of what it learned (at most one a day,
     * only when the data changed). Waits a few seconds so a quick return to typing is never
     * disturbed; once the copy starts it runs to the end, because it sets the engine aside.
     */
    private fun scheduleLearningSnapshot() {
        snapshotJob?.cancel()
        val snapshots = (application as SongyanApplication).learningSnapshots
        snapshotJob =
            scope.launch {
                delay(SNAPSHOT_QUIET_MS)
                withContext(NonCancellable) {
                    try {
                        val days = (application as SongyanApplication).keyboardPreferences.learningSnapshotDays.first()
                        snapshots.snapshotIfDue(days)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "learning snapshot failed", error)
                    }
                }
            }
    }

    /** A language changed while the keyboard was hidden reaches the labels the next time it shows. */
    override fun onWindowShown() {
        super.onWindowShown()
        if (ServiceLocale.apply(resources, ServiceLocale.wanted(this))) controller?.refreshAppearance()
    }

    /** A hidden window takes no keys, whichever path hid it: a waiting engine swap may run. */
    override fun onWindowHidden() {
        super.onWindowHidden()
        runtime?.setInputViewShown(false)
    }

    /** Inline autofill (Android 11+): the system's password and one-time-code suggestions in the bar. */
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        val palette = KeyboardPalette.from(this)
        val width = resources.displayMetrics.widthPixels
        val heightDp =
            controller?.inlineSuggestions?.contentHeightDp
                ?: return InlineAutofill.buildRequest(this, palette, width)
        return InlineAutofill.buildRequest(this, palette, width, heightDp)
    }

    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        val strip = controller?.inlineSuggestions ?: return false
        return InlineAutofill.show(this, strip, response, ContextCompat.getMainExecutor(this))
    }

    /**
     * UI_HIDDEN and the levels above it (BACKGROUND and up) mean the process is no longer the one the
     * user is looking at; the RUNNING_* levels are deprecated from API 34 and ignored. Only what
     * rebuilds itself is released, so a composition in progress survives.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            controller?.trimMemory()
            runtime?.trimNeuralMemory()
        }
    }

    override fun onKeyDown(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (addonPanel?.close() == true) return true
            if (controller?.closePanels() == true) return true
        }
        if (routeHardwareKey(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(
        keyCode: Int,
        event: KeyEvent,
    ): Boolean = routeHardwareKey(event) || super.onKeyUp(keyCode, event)

    override fun onDestroy() {
        mainHandler.removeCallbacks(showSettingsAction)
        clipboardRecorder.stop()
        unregisterReceiver(deployReceiver)
        unregisterReceiver(appearanceReceiver)
        unregisterReceiver(quickContentReceiver)
        runtime?.shutdown()
        updatePanelBack(false)
        addonPanel?.destroy()
        addonPanel = null
        flushEnglishMemoryIfDirty()
        controller?.retire()
        scope.cancel()
        super.onDestroy()
        viewOwners.destroy()
    }

    companion object {
        /**
         * The emulators report no hardware keyboard configuration, so the end-to-end test decides
         * what the system says about the on-screen keyboard. Null follows the platform.
         */
        @VisibleForTesting
        @Volatile
        var systemSoftKeysForTest: Boolean? = null
    }
}
