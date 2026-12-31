package app.songyan.ime.settings.state

import app.songyan.ime.candidate.KeyboardOneHandLayoutPolicy
import app.songyan.ime.keyboard.engine.PublishedKeyboard
import app.songyan.ime.keyboard.support.CandidateTextSize
import app.songyan.ime.keyboard.support.KeyFeedbackSettings
import app.songyan.ime.layout.UserKeyboards
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User choices the keyboard and the settings screens share. The app module implements this on
 * top of its persisted preferences; settings only reads flows and writes through the setters.
 */
interface SettingsPreferences {
    /** Engine schema the keyboard activates. */
    val activeSchemaId: Flow<String>

    /** The shape of the keyboard in use: qwerty26, merged14, merged18 or phone9. */
    val layoutId: Flow<String>

    /** The layout the keyboard in use names; null for a selection that follows its shape's pairing. */
    val layoutDefinitionId: Flow<String?>

    /** The keyboards the user edited and the input methods they speak for. */
    val myKeyboards: Flow<UserKeyboards.Stored>

    /** Portrait key row pitch: compact (52 dp), standard (56 dp) or tall (60 dp). */
    val keyHeight: Flow<String>

    /** Extra empty band below the keys in dp, 0..[BOTTOM_GAP_MAX_DP] in [BOTTOM_GAP_STEP_DP] steps; null is automatic. */
    val bottomGapDp: Flow<Int?>

    /** Key area width in dp above which the automatic split shows, in the [SPLIT_WIDTH_MIN_DP]..[SPLIT_WIDTH_MAX_DP] range. */
    val splitWidthDp: Flow<Int>

    /** Key area width in dp above which the side margin shows, in the split width's range. */
    val marginWidthDp: Flow<Int>

    /** The wide-screen middle gap in percent at a 1000 dp keyboard ([app.songyan.ime.layout.WideMiddleGap]). */
    val middleGapPercent: Flow<Int>

    /** Where the 9-key candidates show on a wide screen: "left", "right" or "off". */
    val nineKeyCandidateSide: Flow<String>

    /** Blank margin on each side of a large surface in per mille of its width, 0..[SIDE_MARGIN_MAX_PER_MILLE] in [SIDE_MARGIN_STEP_PER_MILLE] steps. */
    val sideMarginPerMille: Flow<Int>

    /** Key hold delay in ms, [LONG_PRESS_MIN_MS]..[LONG_PRESS_MAX_MS]; null follows the system. */
    val longPressDelayMs: Flow<Int?>

    /** Whether the keyboard draws the input-method switch key; off unless the user wants it. */
    val showSwitchKey: Flow<Boolean>

    /** Which vertical flick types the hint drawn on a key: one of [FLICK_DIRECTIONS], up by default. */
    val keyFlickDirection: Flow<String>

    suspend fun setKeyFlickDirection(value: String)

    /** Two quick spaces after an English word type a period and a space (on by default). */
    val doubleSpacePeriod: Flow<Boolean>

    suspend fun setDoubleSpacePeriod(value: Boolean)

    /** Swipe left on Delete selects text before the caret and deletes it on release (off by default). */
    val deleteSwipe: Flow<Boolean>

    suspend fun setDeleteSwipe(value: Boolean)

    val swipeUpDeleteClearsPreedit: Flow<Boolean>

    suspend fun setSwipeUpDeleteClearsPreedit(value: Boolean)

    val commitUndo: Flow<Boolean>

    suspend fun setCommitUndo(value: Boolean)

    /** Magnified preview above a pressed key. */
    val keyPreview: Flow<Boolean>

    /** Whether the idle candidate row hides its toolbar (off by default). */
    val hideIdleToolbar: Flow<Boolean>

    suspend fun setHideIdleToolbar(value: Boolean)

    /** The idle toolbar's entries in order ([app.songyan.ime.candidate.ToolbarLayout.toWire]); empty is the default. */
    val toolbarLayout: Flow<String>

    /** Null returns to the default entries. */
    suspend fun setToolbarLayout(wire: String?)

    /** Haptic tick when a key is released (off by default). */
    val releaseHaptic: Flow<Boolean>

    /** One-handed mode: off, left or right. */
    val oneHand: Flow<String>

    /** The one-handed keyboard's width in percent of the panel. */
    val oneHandWidthPercent: Flow<Int>

    suspend fun setOneHandWidthPercent(value: Int)

    /** Whether the keyboard floats as a draggable, resizable card instead of docking to the bottom. */
    val floating: Flow<Boolean>

    suspend fun setFloating(value: Boolean)

    /** Saved floating card coordinates and size per display width bucket ([app.songyan.ime.candidate.FloatingKeyboardPolicy]). */
    val floatingGeometry: Flow<String>

    suspend fun setFloatingGeometry(wire: String)

    /** Sliding sideways over the keys moves the cursor while nothing is being typed (off by default). */
    val cursorSwipeAnywhere: Flow<Boolean>

    suspend fun setCursorSwipeAnywhere(value: Boolean)

    /** Glide typing across 26-key letter keys; mutually exclusive with [cursorSwipeAnywhere]. */
    val glideTyping: Flow<Boolean>

    suspend fun setGlideTyping(value: Boolean)

    /** Wide boards widen the skin's key gaps with their columns (on by default). */
    val keyGapScaling: Flow<Boolean>

    /** Days between automatic learning copies, one of [LEARNING_SNAPSHOT_DAY_CHOICES]; 0 is off. */
    val learningSnapshotDays: Flow<Int>

    suspend fun setLearningSnapshotDays(value: Int)

    suspend fun setKeyGapScaling(value: Boolean)

    /** Where the key area sits on a wide surface: left, center, right or custom (the number in [widePositionCustom]). */
    val widePosition: Flow<String>

    /** The custom position, percent 0..100 of the free space before the key area; kept while another choice is in use. */
    val widePositionCustom: Flow<Int>

    /** Whether layouts split into two halves on a wide surface: layout (each layout decides), on or off. */
    val splitMode: Flow<String>

    /** Where 14 / 18-key readings show while composing: row (own row above the candidates) or inline. */
    val readingPlacement: Flow<String>

    suspend fun setReadingPlacement(value: String)

    /** The shuangpin hint settings document (the iOS hints.json format); null until the user changes them. */
    val shuangpinHintDocument: Flow<String?>

    /** Null returns to the default: hints off, the built-in preset only. */
    suspend fun setShuangpinHintDocument(text: String?)

    /** The nine-key quick symbols in order; empty follows the default sequence. */
    val t9QuickSymbols: Flow<String>

    /** Null returns to the default sequence. */
    suspend fun setT9QuickSymbols(symbols: String?)

    /** Engine ids of the input methods the keyboard menu leaves out; a new one shows until hidden. */
    val menuHiddenSchemas: Flow<Set<String>>

    /** Layout ids ([KeyboardLayoutOption.id]) the keyboard menu leaves out. */
    val menuHiddenLayouts: Flow<Set<String>>

    suspend fun setMenuHiddenSchemas(ids: Set<String>)

    suspend fun setMenuHiddenLayouts(ids: Set<String>)

    suspend fun setWidePosition(value: String)

    suspend fun setWidePositionCustom(percent: Int)

    suspend fun setSplitMode(value: String)

    suspend fun setKeyHeight(value: String)

    suspend fun setBottomGapDp(value: Int?)

    suspend fun setSplitWidthDp(value: Int)

    suspend fun setMarginWidthDp(value: Int)

    suspend fun setMiddleGapPercent(value: Int)

    suspend fun setNineKeyCandidateSide(value: String)

    suspend fun setSideMarginPerMille(value: Int)

    /** Null returns to following the system. */
    suspend fun setLongPressDelayMs(value: Int?)

    suspend fun setShowSwitchKey(value: Boolean)

    suspend fun setKeyPreview(value: Boolean)

    suspend fun setReleaseHaptic(value: Boolean)

    suspend fun setOneHand(value: String)

    /** Candidate text size choice; [CandidateTextSize.id]. */
    val candidateTextSize: Flow<String>

    /** Whether the candidate bar shows comments at all; off hides them in the row and when expanded. */
    val showCandidateComments: Flow<Boolean>

    /** Whether the single-row candidate bar shows comments. */
    val collapsedCandidateComments: Flow<Boolean>

    /** The user's key sound / vibration choices; unset fields follow the system. */
    val keyFeedback: Flow<KeyFeedbackSettings>

    /** Whether the first-launch guide has already been shown. */
    val onboardingShown: Flow<Boolean>

    /** Whether the notification permission explanation has already been shown. */
    val notificationRationaleShown: Flow<Boolean>

    /** Target `songyan-pinyin` package version whose home update card the user dismissed; null if none. */
    val dismissedSongyanPinyinUpdateVersion: Flow<String?>

    suspend fun setDismissedSongyanPinyinUpdateVersion(version: String?)

    /** Whether the keyboard offers its own voice input (the microphone in the toolbar). */
    val voiceInputEnabled: Flow<Boolean>

    /** The script the keyboard runs for voice input; null until one is picked. */
    val voiceInputScriptId: Flow<String?>

    val voiceInputReviewBeforeCommit: Flow<Boolean>

    suspend fun setVoiceInputReviewBeforeCommit(value: Boolean)

    suspend fun setVoiceInputEnabled(value: Boolean)

    suspend fun setVoiceInputScriptId(id: String?)

    suspend fun setActiveSchemaId(value: String)

    suspend fun setLayoutId(value: String)

    /** Switches the keyboard to [keyboard]: its input method, shape and layout in one write. */
    suspend fun setKeyboard(keyboard: PublishedKeyboard)

    suspend fun setMyKeyboards(value: UserKeyboards.Stored)

    suspend fun setCandidateTextSize(value: String)

    suspend fun setShowCandidateComments(value: Boolean)

    suspend fun setCollapsedCandidateComments(value: Boolean)

    suspend fun setOnboardingShown()

    suspend fun setNotificationRationaleShown()

    /** Replaces the stored feedback choices; null fields are removed so they follow the system again. */
    suspend fun setKeyFeedback(value: KeyFeedbackSettings)

    companion object {
        const val DEFAULT_SCHEMA_ID = "songyan_quanpin"
        const val DEFAULT_LAYOUT_ID = "qwerty26"

        val KEY_HEIGHTS = listOf("compact", "standard", "tall")
        const val DEFAULT_KEY_HEIGHT = "standard"
        const val KEY_HEIGHT_MIN_PERCENT = 50
        const val KEY_HEIGHT_MAX_PERCENT = 150
        const val KEY_HEIGHT_DEFAULT_PERCENT = 100

        fun isValidKeyHeight(value: String): Boolean {
            if (value in KEY_HEIGHTS) return true
            val pct = value.toIntOrNull() ?: return false
            return pct in KEY_HEIGHT_MIN_PERCENT..KEY_HEIGHT_MAX_PERCENT
        }

        fun keyHeightPercent(value: String): Int =
            when (value) {
                "compact" -> 93
                "standard" -> KEY_HEIGHT_DEFAULT_PERCENT
                "tall" -> 107
                else ->
                    (value.toIntOrNull() ?: KEY_HEIGHT_DEFAULT_PERCENT).coerceIn(
                        KEY_HEIGHT_MIN_PERCENT,
                        KEY_HEIGHT_MAX_PERCENT,
                    )
            }

        fun keyHeightWire(percent: Int): String {
            val clamped = percent.coerceIn(KEY_HEIGHT_MIN_PERCENT, KEY_HEIGHT_MAX_PERCENT)
            return when (clamped) {
                KEY_HEIGHT_DEFAULT_PERCENT -> DEFAULT_KEY_HEIGHT
                else -> clamped.toString()
            }
        }

        const val BOTTOM_GAP_MAX_DP = 96
        const val BOTTOM_GAP_STEP_DP = 4
        const val SPLIT_WIDTH_MIN_DP = 400
        const val SPLIT_WIDTH_MAX_DP = 1200
        const val SPLIT_WIDTH_STEP_DP = 20
        const val SPLIT_WIDTH_DEFAULT_DP = 600
        const val SIDE_MARGIN_MAX_PER_MILLE = 100
        const val SIDE_MARGIN_STEP_PER_MILLE = 5
        const val SIDE_MARGIN_DEFAULT_PER_MILLE = 50
        const val LONG_PRESS_MIN_MS = 150
        const val LONG_PRESS_MAX_MS = 1000
        const val LONG_PRESS_STEP_MS = 50

        val ONE_HAND_MODES = listOf("off", "left", "right")
        val WIDE_POSITIONS = listOf("left", "center", "right", "custom")
        const val WIDE_POSITION_MIN = 0
        const val WIDE_POSITION_MAX = 100
        const val WIDE_POSITION_CENTER = 50

        /** Snaps a typed or stored number to the 0..100 range. */
        fun clampWidePosition(percent: Int): Int = percent.coerceIn(WIDE_POSITION_MIN, WIDE_POSITION_MAX)

        /** The share of free space before the key area for a stored choice; unknown or missing means centred. */
        fun widePositionPercent(
            choice: String?,
            custom: Int?,
        ): Int =
            when (choice) {
                "left" -> WIDE_POSITION_MIN
                "right" -> WIDE_POSITION_MAX
                "custom" -> clampWidePosition(custom ?: WIDE_POSITION_CENTER)
                else -> WIDE_POSITION_CENTER
            }

        val SPLIT_MODES = listOf("layout", "on", "off")
        val FLICK_DIRECTIONS = listOf("off", "up", "down")
        const val DEFAULT_FLICK_DIRECTION = "up"

        /** Automatic learning copies: daily by default, every 3 days, weekly, or off (0). */
        const val LEARNING_SNAPSHOT_DEFAULT_DAYS = 1
        val LEARNING_SNAPSHOT_DAY_CHOICES = listOf(1, 3, 7, 0)
        val READING_PLACEMENTS = listOf("row", "inline")
        const val DEFAULT_READING_PLACEMENT = "row"
    }
}

/** Fallback used before the app module installs its implementation; keeps the UI functional. */
class InMemorySettingsPreferences(
    schemaId: String = SettingsPreferences.DEFAULT_SCHEMA_ID,
    layoutId: String = SettingsPreferences.DEFAULT_LAYOUT_ID,
) : SettingsPreferences {
    private val schema = MutableStateFlow(schemaId)
    private val layout = MutableStateFlow(layoutId)
    private val definition = MutableStateFlow<String?>(null)
    private val keyboards = MutableStateFlow(UserKeyboards.Stored())
    private val textSize = MutableStateFlow(CandidateTextSize.DEFAULT.id)
    private val showComments = MutableStateFlow(true)
    private val collapsedComments = MutableStateFlow(true)
    private val feedback = MutableStateFlow(KeyFeedbackSettings())
    private val onboarding = MutableStateFlow(false)
    private val rationale = MutableStateFlow(false)

    override val activeSchemaId: Flow<String> = schema.asStateFlow()
    override val layoutId: Flow<String> = layout.asStateFlow()
    override val layoutDefinitionId: Flow<String?> = definition.asStateFlow()
    override val myKeyboards: Flow<UserKeyboards.Stored> = keyboards.asStateFlow()
    private val height = MutableStateFlow(SettingsPreferences.DEFAULT_KEY_HEIGHT)
    private val preview = MutableStateFlow(true)
    private val flick = MutableStateFlow(SettingsPreferences.DEFAULT_FLICK_DIRECTION)
    private val doubleSpace = MutableStateFlow(true)
    private val deleteSwipeState = MutableStateFlow(false)
    private val swipeUpDeleteClearsPreeditState = MutableStateFlow(false)
    private val commitUndoState = MutableStateFlow(false)
    private val hideToolbar = MutableStateFlow(false)
    private val release = MutableStateFlow(false)
    private val bottomGap = MutableStateFlow<Int?>(null)
    private val splitWidth = MutableStateFlow(SettingsPreferences.SPLIT_WIDTH_DEFAULT_DP)
    private val marginWidth = MutableStateFlow(SettingsPreferences.SPLIT_WIDTH_DEFAULT_DP)
    private val sideMargin = MutableStateFlow(SettingsPreferences.SIDE_MARGIN_DEFAULT_PER_MILLE)
    private val longPress = MutableStateFlow<Int?>(null)
    private val switchKey = MutableStateFlow(false)
    private val hand = MutableStateFlow("off")
    private val handWidth = MutableStateFlow(KeyboardOneHandLayoutPolicy.DEFAULT_WIDTH_PERCENT)
    private val floatingState = MutableStateFlow(false)
    private val floatingGeom = MutableStateFlow("")
    private val cursorSwipe = MutableStateFlow(false)
    private val glide = MutableStateFlow(false)

    private val wide = MutableStateFlow("center")
    private val wideCustom = MutableStateFlow(SettingsPreferences.WIDE_POSITION_CENTER)
    private val split = MutableStateFlow("layout")
    private val placement = MutableStateFlow(SettingsPreferences.DEFAULT_READING_PLACEMENT)

    override val readingPlacement: Flow<String> = placement.asStateFlow()

    private val hintDocument = MutableStateFlow<String?>(null)

    override val shuangpinHintDocument: Flow<String?> = hintDocument.asStateFlow()

    override suspend fun setShuangpinHintDocument(text: String?) {
        hintDocument.value = text
    }

    private val quickSymbols = MutableStateFlow("")

    override val t9QuickSymbols: Flow<String> = quickSymbols.asStateFlow()

    override suspend fun setT9QuickSymbols(symbols: String?) {
        quickSymbols.value = symbols.orEmpty()
    }

    private val hiddenSchemas = MutableStateFlow<Set<String>>(emptySet())
    private val hiddenLayouts = MutableStateFlow<Set<String>>(emptySet())

    override val menuHiddenSchemas: Flow<Set<String>> = hiddenSchemas.asStateFlow()
    override val menuHiddenLayouts: Flow<Set<String>> = hiddenLayouts.asStateFlow()

    override suspend fun setMenuHiddenSchemas(ids: Set<String>) {
        hiddenSchemas.value = ids
    }

    override suspend fun setMenuHiddenLayouts(ids: Set<String>) {
        hiddenLayouts.value = ids
    }

    override suspend fun setReadingPlacement(value: String) {
        require(value in SettingsPreferences.READING_PLACEMENTS) { "unknown reading placement: $value" }
        placement.value = value
    }

    override val widePosition: Flow<String> = wide.asStateFlow()
    override val widePositionCustom: Flow<Int> = wideCustom.asStateFlow()
    override val splitMode: Flow<String> = split.asStateFlow()

    override suspend fun setWidePositionCustom(percent: Int) {
        wideCustom.value = SettingsPreferences.clampWidePosition(percent)
    }

    override suspend fun setWidePosition(value: String) {
        require(value in SettingsPreferences.WIDE_POSITIONS) { "unknown wide position: $value" }
        wide.value = value
    }

    override suspend fun setSplitMode(value: String) {
        require(value in SettingsPreferences.SPLIT_MODES) { "unknown split mode: $value" }
        split.value = value
    }

    override val keyHeight: Flow<String> = height.asStateFlow()
    override val bottomGapDp: Flow<Int?> = bottomGap.asStateFlow()
    override val splitWidthDp: Flow<Int> = splitWidth.asStateFlow()
    override val marginWidthDp: Flow<Int> = marginWidth.asStateFlow()
    private val middleGap = MutableStateFlow(app.songyan.ime.layout.WideMiddleGap.DEFAULT_PERCENT)
    override val middleGapPercent: Flow<Int> = middleGap.asStateFlow()
    private val nineKeySide = MutableStateFlow("left")
    override val nineKeyCandidateSide: Flow<String> = nineKeySide.asStateFlow()
    override val sideMarginPerMille: Flow<Int> = sideMargin.asStateFlow()
    override val longPressDelayMs: Flow<Int?> = longPress.asStateFlow()
    override val showSwitchKey: Flow<Boolean> = switchKey.asStateFlow()

    override suspend fun setShowSwitchKey(value: Boolean) {
        switchKey.value = value
    }

    override val keyPreview: Flow<Boolean> = preview.asStateFlow()
    override val keyFlickDirection: Flow<String> = flick.asStateFlow()

    override suspend fun setKeyFlickDirection(value: String) {
        require(value in SettingsPreferences.FLICK_DIRECTIONS) { "unknown flick direction: $value" }
        flick.value = value
    }

    override val doubleSpacePeriod: Flow<Boolean> = doubleSpace.asStateFlow()

    override suspend fun setDoubleSpacePeriod(value: Boolean) {
        doubleSpace.value = value
    }

    override val deleteSwipe: Flow<Boolean> = deleteSwipeState.asStateFlow()

    override suspend fun setDeleteSwipe(value: Boolean) {
        deleteSwipeState.value = value
    }

    override val swipeUpDeleteClearsPreedit: Flow<Boolean> = swipeUpDeleteClearsPreeditState.asStateFlow()

    override suspend fun setSwipeUpDeleteClearsPreedit(value: Boolean) {
        swipeUpDeleteClearsPreeditState.value = value
    }

    override val commitUndo: Flow<Boolean> = commitUndoState.asStateFlow()

    override suspend fun setCommitUndo(value: Boolean) {
        commitUndoState.value = value
    }

    override val hideIdleToolbar: Flow<Boolean> = hideToolbar.asStateFlow()

    override suspend fun setHideIdleToolbar(value: Boolean) {
        hideToolbar.value = value
    }

    private val toolbar = MutableStateFlow("")

    override val toolbarLayout: Flow<String> = toolbar.asStateFlow()

    override suspend fun setToolbarLayout(wire: String?) {
        toolbar.value = wire.orEmpty()
    }

    override val releaseHaptic: Flow<Boolean> = release.asStateFlow()
    override val oneHand: Flow<String> = hand.asStateFlow()
    override val oneHandWidthPercent: Flow<Int> = handWidth.asStateFlow()
    override val floating: Flow<Boolean> = floatingState.asStateFlow()
    override val floatingGeometry: Flow<String> = floatingGeom.asStateFlow()
    override val cursorSwipeAnywhere: Flow<Boolean> = cursorSwipe.asStateFlow()
    override val glideTyping: Flow<Boolean> = glide.asStateFlow()
    private val snapshotDays = MutableStateFlow(SettingsPreferences.LEARNING_SNAPSHOT_DEFAULT_DAYS)
    override val learningSnapshotDays: Flow<Int> = snapshotDays.asStateFlow()

    override suspend fun setLearningSnapshotDays(value: Int) {
        snapshotDays.value = value
    }

    private val gapScaling = MutableStateFlow(true)
    override val keyGapScaling: Flow<Boolean> = gapScaling.asStateFlow()

    override suspend fun setKeyGapScaling(value: Boolean) {
        gapScaling.value = value
    }

    override suspend fun setOneHandWidthPercent(value: Int) {
        handWidth.value = KeyboardOneHandLayoutPolicy.clampedWidthPercent(value)
    }

    override suspend fun setFloating(value: Boolean) {
        floatingState.value = value
        if (value) hand.value = "off"
    }

    override suspend fun setFloatingGeometry(wire: String) {
        floatingGeom.value = wire
    }

    override suspend fun setCursorSwipeAnywhere(value: Boolean) {
        cursorSwipe.value = value
        if (value) glide.value = false
    }

    override suspend fun setGlideTyping(value: Boolean) {
        glide.value = value
        if (value) cursorSwipe.value = false
    }

    override suspend fun setKeyHeight(value: String) {
        require(SettingsPreferences.isValidKeyHeight(value)) { "unknown key height: $value" }
        height.value = value
    }

    override suspend fun setBottomGapDp(value: Int?) {
        if (value != null) {
            require(
                value in 0..SettingsPreferences.BOTTOM_GAP_MAX_DP &&
                    value % SettingsPreferences.BOTTOM_GAP_STEP_DP == 0,
            ) {
                "bad bottom gap: $value"
            }
        }
        bottomGap.value = value
    }

    override suspend fun setSplitWidthDp(value: Int) {
        require(
            value in SettingsPreferences.SPLIT_WIDTH_MIN_DP..SettingsPreferences.SPLIT_WIDTH_MAX_DP &&
                (value - SettingsPreferences.SPLIT_WIDTH_MIN_DP) % SettingsPreferences.SPLIT_WIDTH_STEP_DP == 0,
        ) {
            "bad split width: $value"
        }
        splitWidth.value = value
    }

    override suspend fun setMarginWidthDp(value: Int) {
        require(
            value in SettingsPreferences.SPLIT_WIDTH_MIN_DP..SettingsPreferences.SPLIT_WIDTH_MAX_DP &&
                (value - SettingsPreferences.SPLIT_WIDTH_MIN_DP) % SettingsPreferences.SPLIT_WIDTH_STEP_DP == 0,
        ) {
            "bad margin width: $value"
        }
        marginWidth.value = value
    }

    override suspend fun setMiddleGapPercent(value: Int) {
        require(
            value in app.songyan.ime.layout.WideMiddleGap.MIN_PERCENT..app.songyan.ime.layout.WideMiddleGap.MAX_PERCENT,
        ) {
            "bad middle gap: $value"
        }
        middleGap.value = value
    }

    override suspend fun setNineKeyCandidateSide(value: String) {
        require(value in listOf("left", "right", "off")) { "bad 9-key candidate side: $value" }
        nineKeySide.value = value
    }

    override suspend fun setSideMarginPerMille(value: Int) {
        require(
            value in 0..SettingsPreferences.SIDE_MARGIN_MAX_PER_MILLE &&
                value % SettingsPreferences.SIDE_MARGIN_STEP_PER_MILLE == 0,
        ) {
            "bad side margin: $value"
        }
        sideMargin.value = value
    }

    override suspend fun setLongPressDelayMs(value: Int?) {
        require(
            value == null || (value in SettingsPreferences.LONG_PRESS_MIN_MS..SettingsPreferences.LONG_PRESS_MAX_MS),
        ) {
            "bad long-press delay: $value"
        }
        longPress.value = value
    }

    override suspend fun setKeyPreview(value: Boolean) {
        preview.value = value
    }

    override suspend fun setReleaseHaptic(value: Boolean) {
        release.value = value
    }

    override suspend fun setOneHand(value: String) {
        require(value in SettingsPreferences.ONE_HAND_MODES) { "unknown one-hand mode: $value" }
        hand.value = value
        if (value != "off") floatingState.value = false
    }

    override val candidateTextSize: Flow<String> = textSize.asStateFlow()
    override val showCandidateComments: Flow<Boolean> = showComments.asStateFlow()
    override val collapsedCandidateComments: Flow<Boolean> = collapsedComments.asStateFlow()
    override val keyFeedback: Flow<KeyFeedbackSettings> = feedback.asStateFlow()
    override val onboardingShown: Flow<Boolean> = onboarding.asStateFlow()
    override val notificationRationaleShown: Flow<Boolean> = rationale.asStateFlow()

    private val dismissedSongyanPinyinUpdate = MutableStateFlow<String?>(null)

    override val dismissedSongyanPinyinUpdateVersion: Flow<String?> = dismissedSongyanPinyinUpdate.asStateFlow()

    override suspend fun setDismissedSongyanPinyinUpdateVersion(version: String?) {
        dismissedSongyanPinyinUpdate.value = version?.trim()?.takeIf { it.isNotEmpty() }
    }

    private val voiceEnabled = MutableStateFlow(false)
    private val voiceScript = MutableStateFlow<String?>(null)
    private val voiceReview = MutableStateFlow(false)

    override val voiceInputEnabled: Flow<Boolean> = voiceEnabled.asStateFlow()
    override val voiceInputScriptId: Flow<String?> = voiceScript.asStateFlow()
    override val voiceInputReviewBeforeCommit: Flow<Boolean> = voiceReview.asStateFlow()

    override suspend fun setVoiceInputReviewBeforeCommit(value: Boolean) {
        voiceReview.value = value
    }

    override suspend fun setVoiceInputEnabled(value: Boolean) {
        voiceEnabled.value = value
    }

    override suspend fun setVoiceInputScriptId(id: String?) {
        voiceScript.value = id
    }

    override suspend fun setActiveSchemaId(value: String) {
        schema.value = value
    }

    override suspend fun setLayoutId(value: String) {
        layout.value = value
        definition.value = null
    }

    override suspend fun setKeyboard(keyboard: PublishedKeyboard) {
        schema.value = keyboard.schemaID
        layout.value = keyboard.layout.wire
        definition.value = keyboard.board
    }

    override suspend fun setMyKeyboards(value: UserKeyboards.Stored) {
        keyboards.value = value
    }

    override suspend fun setShowCandidateComments(value: Boolean) {
        showComments.value = value
    }

    override suspend fun setCollapsedCandidateComments(value: Boolean) {
        collapsedComments.value = value
    }

    override suspend fun setCandidateTextSize(value: String) {
        textSize.value = CandidateTextSize.fromId(value).id
    }

    override suspend fun setKeyFeedback(value: KeyFeedbackSettings) {
        feedback.value = value
    }

    override suspend fun setOnboardingShown() {
        onboarding.value = true
    }

    override suspend fun setNotificationRationaleShown() {
        rationale.value = true
    }
}

/** Process-wide holder; the app module installs its DataStore-backed implementation once. */
object SettingsPreferencesHolder {
    private val fallback = InMemorySettingsPreferences()

    @Volatile
    private var installed: SettingsPreferences? = null

    val current: SettingsPreferences
        get() = installed ?: fallback

    fun install(preferences: SettingsPreferences) {
        installed = preferences
    }
}
