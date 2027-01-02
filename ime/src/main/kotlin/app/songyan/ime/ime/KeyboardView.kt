package app.songyan.ime.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.SparseArray
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.OverScroller
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import app.songyan.ime.candidate.KeyboardContentDock
import app.songyan.ime.ime.voice.VoicePress
import app.songyan.ime.keyboard.engine.InputLanguage
import app.songyan.ime.keyboard.glide.GlideKeyCenter
import app.songyan.ime.keyboard.glide.GlidePoint
import app.songyan.ime.layout.KeyboardPageKind
import app.songyan.ime.layout.LayoutAction
import app.songyan.ime.layout.LayoutActionKind
import app.songyan.ime.layout.LayoutDefinition
import app.songyan.ime.layout.LayoutKey
import app.songyan.ime.layout.LayoutOption
import app.songyan.ime.layout.LetterSwipeTracker

/** What the key faces must reflect beyond the layout data itself. */
data class KeyboardFaces(
    /** English direct input: Shift applies and the language key names the other language. */
    val english: Boolean = false,
    /** The page above the letters (123 / symbols); null is the letter page. */
    val page: KeyboardPageKind? = null,
    /** The symbol branch the 123 / symbol pages are drawn in. */
    val symbolMarksAscii: Boolean = false,
    /** The nine-key shell: a digit key's corner badge is part of its spoken label. */
    val phone: Boolean = false,
    /** The symbol page's corner lock is on. */
    val symbolLocked: Boolean = false,
    /** Input language of the running schema; it decides the automatic key names. */
    val language: InputLanguage = InputLanguage.ZH_HANS,
    /** A composition is open: the space and return keys name what they do next. */
    val composing: Boolean = false,
    /** The main layout the keyboard draws, so a jump name can say which board its page belongs to. */
    val mainLayoutId: String? = null,
    /** The keyboard just switched to, named on the space bar for a moment; null shows its usual face. */
    val switchNotice: String? = null,
)

class KeyboardView(
    context: Context,
) : AccessibleCanvasView(context) {
    internal val density = resources.displayMetrics.density
    internal var palette = KeyboardPalette.from(context)
    internal val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).also {
            it.typeface =
                KeyboardTypefaces.keys(palette.tokens.fontFamily, palette.tokens.fontWeight)
        }
    internal val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    internal val iconPath = Path()
    internal var textScale = ImeText.scale(resources)
    internal var metrics = palette.tokens
    internal val drawBounds = RectF()
    internal val pointers = SparseArray<Press>()
    internal var keys = emptyList<LayoutKey>()
    internal var bounds = emptyList<KeyBounds>()

    /** Touch targets: the same slots grown to tile the key area with no dead strip. */
    internal var hitBounds = emptyList<KeyBounds>()
    internal var labels = emptyList<String>()
    internal var spokenLabels = emptyList<String>()
    internal var identities = emptyList<String>()
    internal var swipeCodes = emptyList<List<String>?>()
    internal var swipeLetters = emptyList<List<String>?>()
    internal var layout: LayoutDefinition? = null

    /** The twelve-key kana surface the selected layout describes; null for every other layout. */
    internal var kana12: Kana12Surface? = null

    /** The kana row each placed key types, aligned with [keys]; null for the surface's controls. */
    internal var kana12RowIds: List<String?> = emptyList()

    /** Where the kana surface's own dp coordinates sit in this view. */
    internal var kana12Frame: Kana12Frame? = null

    /** The authored side rails drawn beside [layout]'s rows; null for every page without any. */
    internal var rails: KeyboardPages.PageRails? = null

    /** Where the key area sits on a surface wider than a phone. */
    var dock: KeyboardContentDock = KeyboardContentDock.CENTER
        set(value) {
            if (field == value) return
            field = value
            relayout()
        }

    /** The key area width (dp) above which an automatic split shows. */
    var splitWidthDp: Int = KeyboardGeometry.SPLIT_WIDTH_DEFAULT_DP
        set(value) {
            if (field == value) return
            field = value
            relayout()
        }

    /** Where the 9-key keyboard shows its candidates on a wide screen; off keeps the keys whole. */
    var nineKeyCandidateSide: app.songyan.ime.candidate.NineKeyCandidateSide =
        app.songyan.ime.candidate.NineKeyCandidateSide.LEFT
        set(value) {
            if (field == value) return
            field = value
            relayout()
        }

    /**
     * Where the 9-key side candidates go in this view (px) and the plan they follow; null when they
     * do not show. Called after each layout that changes them.
     */
    var onSideCandidates: (android.graphics.RectF?, app.songyan.ime.candidate.NineKeySideCandidatePlan?) -> Unit =
        { _, _ -> }
    private var reportedSide: Pair<android.graphics.RectF?, app.songyan.ime.candidate.NineKeySideCandidatePlan?> =
        null to null

    /** The key area was shown or hidden (a panel, the menu or the expanded list took its place). */
    var onShownChanged: () -> Unit = {}

    // Not onVisibilityChanged: the framework skips that callback in some window states, and the
    // views that follow the key area must hear every change.
    override fun setVisibility(visibility: Int) {
        val changed = visibility != this.visibility
        super.setVisibility(visibility)
        if (changed) onShownChanged()
    }

    internal fun reportSideCandidates(
        rect: android.graphics.RectF?,
        plan: app.songyan.ime.candidate.NineKeySideCandidatePlan?,
    ) {
        if (reportedSide == rect to plan) return
        reportedSide = rect to plan
        onSideCandidates(rect, plan)
    }

    /** The wide-screen middle gap in percent ([app.songyan.ime.layout.WideMiddleGap]); splits read it as they resolve. */
    var middleGapPercent: Int = app.songyan.ime.layout.WideMiddleGap.DEFAULT_PERCENT
        set(value) {
            app.songyan.ime.layout.WideMiddleGap.percent = value
            if (field == value) return
            field = value
            relayout()
        }

    /** The key area width (dp) above which the side margin shows when laid out standalone. */
    var marginWidthDp: Int = KeyboardGeometry.SPLIT_WIDTH_DEFAULT_DP
        set(value) {
            if (field == value) return
            field = value
            relayout()
        }

    /** The blank margin on each side when laid out standalone without [OneHandShell] margins. */
    var sideMarginPerMille: Int = KeyboardGeometry.SIDE_MARGIN_DEFAULT_PER_MILLE
        set(value) {
            if (field == value) return
            field = value
            relayout()
        }

    /**
     * Symmetric side margin (dp) already applied outside this view by [OneHandShell]. Added back
     * when judging wide-surface split and 9-key side-candidate thresholds so a global margin never
     * undoes them, while avoiding a second margin inside this view.
     */
    internal var appliedOuterSideMarginDp: Double = 0.0
        set(value) {
            if (field == value) return
            field = value
            if (width > 0) relayout()
        }

    /** Whether pages split into two halves on a wide surface. */
    var splitMode: SplitMode = SplitMode.LAYOUT
        set(value) {
            if (field == value) return
            field = value
            relayout()
        }

    /** While floating, split-keyboard mode and wide-surface capping/margins are disabled. */
    var floating: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            relayout()
        }

    /** Wide boards grow the skin's gaps, labels and corners with their columns ([KeyGapScale]); on by default. */
    var keyGapScaling: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            relayout()
        }

    /** The widest an unsplit key area grows on a tablet (dp); see [WideSurface.contentCapDp]. */
    var wideContentCapDp: Double = Double.POSITIVE_INFINITY
        set(value) {
            if (field == value) return
            field = value
            relayout()
        }

    /** The column scale of the board last laid out ([columnScale]); labels and corners follow it. */
    internal var boardColumnScale = 1.0
        set(value) {
            if (field == value) return
            field = value
            onBoardScaleChanged(effectiveLabelScale())
        }

    /** Proportional label shrink while narrowed in one-handed mode (1f at full width). */
    internal var narrowLabelScale = 1f
        set(value) {
            val clamped = value.coerceIn(0.72f, 1f)
            if (kotlin.math.abs(field - clamped) < 0.005f) return
            field = clamped
            onBoardScaleChanged(effectiveLabelScale())
            fitLabels()
            invalidate()
        }

    internal fun effectiveLabelScale(): Float = KeyGapScale.label(boardColumnScale).toFloat() * narrowLabelScale

    /** The labels' growth on this board changed ([KeyGapScale.label]); the candidate bar follows it. */
    var onBoardScaleChanged: (Float) -> Unit = {}

    /** The keycap corner radius in px on this board. */
    internal fun keyRadiusPx(): Float = (metrics.keyRadiusDp * KeyGapScale.corner(boardColumnScale)).toFloat() * density

    /** The globe icon, loaded when the first switch key draws. */
    internal val globeIcon: Drawable? by lazy {
        ContextCompat.getDrawable(context, R.drawable.ic_toolbar_globe)?.mutate()
    }

    /** Whether a layout's input-method switch key is drawn; off unless the user turned it on. */
    var showsGlobe: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            relayout()
        }

    private fun relayout() {
        rebuild()
        invalidate()
    }

    internal val keyNames = KeyNames(context)
    internal var faces = KeyboardFaces()

    /** Input language the key paints last applied; null until the first face pass. */
    internal var textLanguage: InputLanguage? = null
    internal var shifted = false
    internal var capsLocked = false
    internal var releases = LongArray(0)
    internal var actionLabel = context.getString(R.string.ime_enter)
    internal var lastShift = 0L

    /** Drawn keycap inset inside its slot; it turns the slot gutter into the visual gutter (px). */
    internal var insetX = 0f
    internal var insetY = 0f

    /** Half the band kept below the last row, so the key area is optically centred (px). */
    internal var rowOffsetY = 0f

    /** Signature of the physical key set; a change means a page or layout switch, not a relabel. */
    internal var keySet: KeySetSignature? = null

    /** Space cursor-drag cue; driven by the view while a space press moves the caret. */
    internal var cursorDragging = false

    /** Where the preview, the long-press popup and the swipe letter are drawn; null draws none. */
    internal var popupLayer: KeyPopupLayer? = null

    /** The user's key hold delay in ms, or null to follow the system; backspace repeat ignores it. */
    var longPressOverrideMs: Int? = null

    /** Sliding sideways over any key moves the cursor while nothing is being typed (a user choice). */
    var cursorSwipeAnywhere = false

    /** Glide / swipe typing across letter keys; on those keys it takes the place of [cursorSwipeAnywhere]. */
    var glideTypingEnabled = false
        set(value) {
            if (field == value) return
            field = value
            if (!value) {
                var wasGliding = false
                for (i in pointers.size() - 1 downTo 0) {
                    val press = pointers.valueAt(i)
                    if (press.gliding) {
                        press.gliding = false
                        pointers.removeAt(i)
                        wasGliding = true
                    }
                }
                glideTrail.cancel()
                activeGlideCenters = emptyList()
                if (wasGliding) {
                    onGlideCancel()
                    invalidate()
                }
            }
        }

    /** Zero-GC comet-ribbon trail drawn over keys during and right after a glide gesture. */
    internal val glideTrail = GlideTrail(density)

    /** Called once when a touch promotes into an active glide gesture. */
    var onGlideBegin: () -> Unit = {}

    /** Throttled in-progress glide trajectory for live candidate preview while sliding. */
    var onGlideUpdate: (points: List<GlidePoint>, keyCenters: List<GlideKeyCenter>) -> Unit = { _, _ -> }

    /** Called when an in-progress glide gesture is cancelled without lifting cleanly. */
    var onGlideCancel: () -> Unit = {}

    /** Timestamp (uptimeMillis) of the last live glide preview dispatch. */
    internal var lastGlidePreviewAt: Long = 0L

    /** [keys] the glide letters of [glideSlotLetters] were read from; rebuilt when the keys change. */
    internal var glideLettersKeys: List<LayoutKey>? = null

    /** Glide letters of each slot, so a move never re-derives them from the key's codes and label. */
    internal var glideSlotLetters: Array<List<Char>> = emptyArray()

    /** Cached key centers for the active glide stroke (avoids rebuilding on every move tick). */
    internal var activeGlideCenters: List<GlideKeyCenter> = emptyList()

    /** Completed glide trajectory and current letter key centers for geometric decoding. */
    var onGlideFinish: (points: List<GlidePoint>, keyCenters: List<GlideKeyCenter>) -> Unit = { _, _ -> }

    /** Which vertical flick types the hint drawn on a character key; off leaves only taps and long presses. */
    var flickDirection = FlickDirection.UP

    /** The flicked key turning into its hint; the popup layer's bubble reads the same progress. */
    internal val flickMorph = FlickMorph()

    /** Fades every label while the space bar drags the caret. */
    internal val labelFade = LabelFade()

    /** Magnified preview of a tapped key; the keyboard turns it off in a private editor. */
    var keyPreviewEnabled = true

    /** True while the editor must not echo what is typed (a password field): no preview. */
    var previewSuppressed = false

    internal var popupKey = -1
    internal var popupOwner = NO_POINTER
    internal var popupIndex = -1
    internal var popupOptions: List<LayoutOption> = emptyList()
    internal var popupBounds = KeyBounds(0f, 0f, 0f, 0f)
    internal var popupMirrored = false

    /** Layer position of this view, for converting key bounds into the popup layer's coordinates. */
    internal val layerOffset = IntArray(2)
    internal val ownLocation = IntArray(2)
    internal val layerLocation = IntArray(2)

    /** Fitted label size of every key (px), solved once per layout instead of every frame. */
    internal var labelSizes = FloatArray(0)

    /**
     * Ink-centring of a full-width punctuation label (，。？): its glyph sits in one corner of
     * a square em box, so centring the box leaves the mark off-centre. NaN when the label is
     * drawn centred on its advance like any other text.
     */
    internal var labelInkX = FloatArray(0)
    internal var labelInkY = FloatArray(0)
    internal var hintSizes = FloatArray(0)

    /** Where a corner hint too wide for one line breaks onto a second (after its '/'), or -1. */
    internal var hintBreaks = IntArray(0)

    /**
     * The user's shuangpin hints, drawn as a small line under each letter (one column per letter on
     * a merged key) with the letter lifted above it; the corner keeps the long-press mark.
     */
    var syllableHints: Map<Char, String> = emptyMap()
        set(value) {
            if (field == value) return
            field = value
            fitLabels()
            invalidate()
        }

    private val liftedBounds = RectF()

    /** Per key: the solved shuangpin hint line, or null when the key carries none. */
    internal var syllableLines: Array<SyllableHintLine?> = emptyArray()

    /** Black shadow under a resting keycap; only its alpha changes per key, so nothing allocates in onDraw. */
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).also { it.color = Color.BLACK }
    private val shadowBounds = RectF()
    private val strokeBounds = RectF()

    private fun applyTypeface() {
        val face = KeyboardTypefaces.keys(metrics.fontFamily, metrics.fontWeight)
        paint.typeface = face
        measurePaint.typeface = face
    }

    internal val measurePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).also {
            it.typeface =
                KeyboardTypefaces.keys(palette.tokens.fontFamily, palette.tokens.fontWeight)
        }
    internal var pressedFlags = BooleanArray(0)

    /**
     * Press timers (long press, repeat). A plain Handler rather than View.postDelayed: the view queue
     * only runs while attached to a window, and a hold must also work for a view that is laid out
     * off-window.
     */
    internal val timers = android.os.Handler(android.os.Looper.getMainLooper())
    private val clipRect = Rect()
    internal var lastTick = 0L

    /** Accessibility-only caret mode: a virtual space node cannot be held and dragged. */
    private var accessibleCursorMode = false

    /** Accessibility-only repeat of the Backspace key; a virtual node cannot hold a finger. */
    private var accessibleRepeatKey = -1
    private var accessibleRepeatSteps = 0

    /** Bumped by every burst start and stop: a queued step only runs for the burst that queued it. */
    private var accessibleRepeatToken = 0

    /** Whether the composition the burst started in was still there; the burst stops when it ends. */
    private var accessibleRepeatComposing = false
    private val accessibleRepeat =
        object : Runnable {
            override fun run() {
                val index = accessibleRepeatKey
                if (index !in keys.indices ||
                    accessibleRepeatSteps >= MAX_ACCESSIBILITY_REPEAT_STEPS ||
                    (accessibleRepeatComposing && !composing())
                ) {
                    stopAccessibilityRepeat()
                    return
                }
                accessibleRepeatSteps += 1
                // A step belongs to the burst that queued it: once that burst is stopped (another
                // action, touch exploration, its composition gone) a newer burst on the same key
                // must not run it, and it must not delete text the composition left behind.
                val token = accessibleRepeatToken
                val startedComposing = accessibleRepeatComposing
                onRepeatAction(keySnapshot(index).action) {
                    token == accessibleRepeatToken &&
                        !(startedComposing && !composing())
                }
                timers.postDelayed(this, BACKSPACE_REPEAT_MS)
            }
        }

    var onAction: (LayoutAction) -> Unit = {}

    /** Whether [onTypeOnPress] may type this key's letter before the finger lifts. */
    var typesOnPress: (LayoutAction) -> Boolean = { false }

    /** A letter typed at its press; [onTakeBack] follows if the press turns out to be another gesture. */
    var onTypeOnPress: (LayoutAction) -> Unit = {}

    /** Removes the letter of the last [onTypeOnPress]. */
    var onTakeBack: () -> Unit = {}
    var onTouchOffset: (Char, Int, Int) -> Unit = { _, _, _ -> }
    var onT9FirstKey: (LayoutAction) -> Unit = { onAction(it) }

    /**
     * One press on the twelve-key kana surface, emitted once per release (Delete once per press and
     * once per repeat tick, like every other page's Delete). The surface never touches the engine:
     * the caller's kana model decides what to send, the same way [onAction] carries other pages.
     */
    var onKana12Action: (Kana12Action) -> Unit = {}

    /**
     * One step of a held key. [stillHeld] is asked when the step runs, so a hold that ended while
     * the step was queued (a release, a cancel, a second finger, the composition it was deleting)
     * types nothing more. The default treats a step as a plain press.
     */
    var onRepeatAction: (action: LayoutAction, stillHeld: () -> Boolean) -> Unit =
        { action, _ -> onAction(action) }
    internal var t9FirstKeyIndex = -1
    var onCursor: (Int) -> Unit = {}

    /** Whether a Delete swipe may select now (a bare caret in a text editor, nothing composed). */
    var deleteSwipeAvailable: () -> Boolean = { false }

    /** How many characters a swipe can select at most, so the count stops where the text does. */
    var deleteSwipeReach: () -> Int = { Int.MAX_VALUE }

    /** The setting: without it a slide on Delete does nothing beyond the ordinary press. */
    var deleteSwipeEnabled = false

    /** Optional gesture (default off): swiping up on Delete while composing clears uncommitted preedit. */
    var swipeUpDeleteClearsPreedit = false

    /** A Delete swipe began; it selects nothing yet. */
    var onDeleteSwipeBegin: () -> Unit = {}

    /** The swipe now selects [count] characters before the caret. */
    var onDeleteSwipe: (count: Int) -> Unit = {}

    /** The swipe ended: [delete] on release, otherwise the selection is given back. */
    var onDeleteSwipeEnd: (delete: Boolean) -> Unit = {}

    /** What a key event feels like: [FeedbackKind] says which tick, the action picks the sound. */
    var onFeedback: (LayoutAction, FeedbackKind) -> Unit = { _, _ -> }

    /** True while the engine holds a composition; a held delete stops when it has erased one. */
    var composing: () -> Boolean = { false }

    /** True while anything is being typed, including raw input with no composition yet. */
    var typing: () -> Boolean = { false }

    // Panels and menus own their touches even while the underlying keys remain in the view tree.
    internal var cursorDragIdle: () -> Boolean = { true }
    var onDoubleShift: () -> Unit = {}
    var onLanguageMenu: () -> Unit = {}

    /** Long press on the input-method switch key: the system's picker. */
    var onPickInputMethod: () -> Unit = {}

    /** Long press on the 符号 key: the quick-content symbol panel instead of another page. */
    var onSymbolPanel: () -> Unit = {}
    var onReleaseFeedback: () -> Unit = {}

    /** Hands a finger on a dictation key to the microphone; null when it takes taps only. */
    internal var voicePress: VoicePress? = null

    /** A nine-key rail choice: its place in the whole reading list and its label, as drawn. */
    var onRailChoice: (position: Int, label: String) -> Unit = { _, _ -> }

    /** The alternates popup opened or closed: Back must close it before hiding the keyboard. */
    var onPopupChanged: () -> Unit = {}

    /** True while an alternates popup is open. */
    val popupOpen: Boolean get() = popupKey >= 0

    /** Non-null while the 9-key shell draws instead of the row-based pages. */
    internal var shell: ShellModel? = null

    /** Screen position the key boxes were last logged at; see [logKeyBoundsIfMoved]. */
    internal var loggedBoundsAt = Long.MIN_VALUE

    /**
     * Rows added on top of the usual four: a password field's digit row gets room of its own
     * instead of squeezing the letter rows. Only that page is taller; 123 and symbols keep their
     * own height rather than stretching their keys.
     */
    var extraRows: Int = 0
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    /** The rows the key area is tall. */
    internal val heightRows: Int get() = PHONE_ROWS + extraRows

    /** A shell of placed keys: the nine-key shell or a dial pad. [key] identifies it for equality. */
    internal class ShellModel(
        val key: Any,
        val numeric: Boolean,
        val build: (widthDp: Float, heightDp: Float) -> PhoneKeypadLayout.Shell?,
    )

    internal var railIndices: Set<Int> = emptySet()

    /** The shell region of each of [keys] while the phone shell is drawn, index for index. */
    internal var shellRegions: List<PhoneKeypadLayout.Region> = emptyList()

    /** True only when the active phone shell renders its idle leading rail as one unified card. */
    internal var unifiedIdleLeadingRail: Boolean = false

    /** Every engine-backed rail choice, top to bottom; the column scrolls through them. */
    internal var railChoices: List<String> = emptyList()

    /** The column's scroll in pixels: 0 shows the first reading at the top. */
    internal var railOffset: Float = 0f
    internal val railScroller = OverScroller(context)

    /** Each reading's fitted text size; see [fitRailLabels]. */
    internal var railLabelSizes: FloatArray = FloatArray(0)

    /** The controller's [KeyboardController.railEpoch] this scroll belongs to. */
    private var railEpochSeen: Int = 0

    /** The reading under a finger that has not started scrolling, drawn pressed; -1 for none. */
    internal var railPressedItem: Int = -1

    /** How many leading rail choices are already applied: drawn as chosen, not tappable. */
    internal var railSelectedCount: Int = 0
    internal var swipeConfig: MergedSwipeConfig? = null

    internal class Press(
        val pointerId: Int,
        val snapshot: KeyPressSnapshot,
        val startedAt: Long,
        val startX: Float,
        val startY: Float,
        var key: Int,
        var lastX: Float,
        var moved: Boolean = false,
        var held: Boolean = false,
        /** Caret mode is on for this press: a hold armed it, or a deliberate sideways drag started it. */
        var cursorEntered: Boolean = false,
        // Closing an overlay must not let the same finger start or resume a caret drag.
        var cursorDragBlocked: Boolean = false,
        /** A hold gave the finger to the cursor; it may slide on past the key. */
        var holdsCursor: Boolean = false,
        /** The finger rose from a key whose hold also moves the cursor, so it now picks from the popup. */
        var choosing: Boolean = false,
        /** The caret drag's last speed sample: where and when, and whether it was fast. */
        var cursorSampleX: Float = 0f,
        var cursorSampleAt: Long = 0L,
        var cursorFast: Boolean = false,
        /** What this key's flick types (its drawn hint), fixed at the press; null when it has none. */
        var flickTarget: LayoutOption? = null,
        /** The flick is past its threshold: release types [flickTarget]. */
        var flickArmed: Boolean = false,
        /**
         * A vertical flick past the threshold that has nothing to type that way: the release types
         * nothing, not the key the finger ended on.
         */
        var flickVoid: Boolean = false,
        /** A rail press that turned into a vertical scroll: it never selects on release. */
        var railDragged: Boolean = false,
        /** The column's scroll when this press landed; the drag moves it by the finger's travel. */
        var railStartOffset: Float = 0f,
        /** The last drag sample and the speed it gave, in pixels per second (positive moving down). */
        var railSampleY: Float = 0f,
        var railSampleAt: Long = 0L,
        var railVelocity: Float = 0f,
        var task: Runnable? = null,
        var tracker: LetterSwipeTracker? = null,
        /** A Delete press deleted at its DOWN while a composition was in progress (see [handleDown]). */
        var startedComposing: Boolean = false,
        /** The key's letter was typed at its DOWN; any gesture that types something else takes it back. */
        var typed: Boolean = false,
        /** The flick direction a kana press currently resolves to, for the cross preview. */
        var kanaDirection: Kana12Direction = Kana12Direction.Center,
        /** A left swipe on Delete took the press over: the release deletes the characters it selected. */
        var deleteSwipe: Boolean = false,
        var deleteSwipeCount: Int = 0,
        var deleteSwipeAnchorX: Float = 0f,
        var deleteSwipeUpTriggered: Boolean = false,
        /** ASCII letter of the starting key when eligible for glide typing; null otherwise. */
        val glideStartLetter: Char? = null,
        /** First non-start letter the press entered; once set the press has left its letter for good. */
        var preGlideOtherLetter: Char? = null,
        /** This press transitioned into a continuous glide typing gesture. */
        var gliding: Boolean = false,
        /** The microphone follows this finger; the key itself types nothing. */
        var voice: Boolean = false,
    ) {
        /** Re-points the pressed visual after a rebuild that only relabelled the same keys. */
        fun rebase(index: Int) {
            key = index
        }
    }

    override val itemCount: Int get() = if (notice != null) 1 else keys.size

    internal fun update(
        definition: LayoutDefinition,
        rails: KeyboardPages.PageRails? = null,
        shift: Boolean,
        enterLabel: String,
        locked: Boolean = false,
        faces: KeyboardFaces = KeyboardFaces(),
        swipe: MergedSwipeConfig? = null,
    ) {
        // An opening or closing composition, or the switch notice, only renames keys; it must not
        // solve the rows again.
        val sameKeys =
            shell == null &&
                layout === definition &&
                this.faces.copy(composing = faces.composing, switchNotice = faces.switchNotice) == faces &&
                swipeConfig === swipe
        if (sameKeys &&
            this.faces.composing == faces.composing &&
            this.faces.switchNotice == faces.switchNotice &&
            shifted == shift &&
            capsLocked == locked &&
            actionLabel == enterLabel
        ) {
            // The controller renders after every key; an unchanged page must cost nothing.
            return
        }
        shifted = shift
        capsLocked = locked
        actionLabel = enterLabel
        if (sameKeys) {
            // Only the faces changed (shift, caps lock, the editor's action label, the composition, the
            // switch notice):
            // the same keys in the same places, so there is nothing to solve again.
            this.faces = faces
            applyKeyFaces()
            invalidate()
            announceItemsChanged()
            return
        }
        shell = null
        shellRegions = emptyList()
        unifiedIdleLeadingRail = false
        t9FirstKeyIndex = -1
        railIndices = emptySet()
        railChoices = emptyList()
        railSelectedCount = 0
        railOffset = 0f
        railScroller.forceFinished(true)
        layout = definition
        this.faces = faces
        // A twelve-key kana board is placed slot by slot from its authored grid and rails; every
        // other page keeps the row solver.
        val kanaSurface = kana12SurfaceFor(definition)
        kana12 = kanaSurface
        this.rails = if (kanaSurface == null) rails else null
        swipeConfig = swipe
        keys =
            if (kanaSurface == null) {
                KeyRowSolver.columns(definition.rows, showsGlobe).flatten()
            } else {
                emptyList()
            }
        rebuild()
        logKeyBoundsOnce()
        invalidate()
        announceItemsChanged()
    }

    /**
     * Draws the nine-key shell: one 3x3 grid, both rails and the phone bottom row, all positioned by
     * [PhoneKeypadLayout]. [railChoices] replace the leading-rail symbol slots while composing.
     */
    fun updatePhone(
        config: PhoneKeypadLayout.Config,
        shift: Boolean,
        enterLabel: String,
        locked: Boolean = false,
        faces: KeyboardFaces = KeyboardFaces(),
        railChoices: List<String> = emptyList(),
        railSelected: Int = 0,
        railEpoch: Int = 0,
    ) {
        if (shell?.key == config &&
            layout == null &&
            this.railChoices == railChoices &&
            railSelectedCount == railSelected &&
            railEpochSeen == railEpoch &&
            shifted == shift &&
            capsLocked == locked &&
            actionLabel == enterLabel &&
            this.faces == faces
        ) {
            return
        }
        // Only the reading column changed: the shell, its slots and every other key stay, so the
        // rail keys are relabelled in place instead of solving the whole keypad again.
        if (shell?.key == config &&
            layout == null &&
            this.railChoices.isNotEmpty() &&
            railChoices.isNotEmpty() &&
            railIndices.isNotEmpty() &&
            bounds.size == keys.size &&
            shifted == shift &&
            capsLocked == locked &&
            actionLabel == enterLabel &&
            this.faces == faces
        ) {
            if (railEpochSeen != railEpoch) resetRailScroll()
            railEpochSeen = railEpoch
            this.railChoices = railChoices
            railSelectedCount = railSelected
            fitRailLabels()
            // A longer or shorter list of the same input keeps its place, within the new end.
            setRailOffset(railOffset)
            relabelRail()
            invalidate()
            announceItemsChanged()
            return
        }
        layout = null
        kana12 = null
        rails = null
        shell =
            ShellModel(config, config.numeric) { width, height ->
                PhoneKeypadLayout.build(config.copy(width = width, height = height))
            }
        if (railEpochSeen != railEpoch) resetRailScroll()
        railEpochSeen = railEpoch
        this.railChoices = railChoices
        railSelectedCount = railSelected
        shifted = shift
        capsLocked = locked
        actionLabel = enterLabel
        this.faces = faces
        swipeConfig = null
        rebuild()
        logKeyBoundsOnce()
        invalidate()
        announceItemsChanged()
    }

    /** Draws the dial pad of a number, phone or date editor. */
    fun updateDial(
        pad: EditorDigitLayouts.Pad,
        enterLabel: String,
        faces: KeyboardFaces = KeyboardFaces(),
    ) {
        if (shell?.key == pad && layout == null && actionLabel == enterLabel && this.faces == faces) return
        layout = null
        kana12 = null
        rails = null
        shell = ShellModel(pad, numeric = true) { width, height -> EditorDigitLayouts.build(pad, width, height) }
        shellRegions = emptyList()
        unifiedIdleLeadingRail = false
        t9FirstKeyIndex = -1
        railIndices = emptySet()
        railChoices = emptyList()
        railSelectedCount = 0
        railOffset = 0f
        railScroller.forceFinished(true)
        shifted = false
        capsLocked = false
        actionLabel = enterLabel
        this.faces = faces
        swipeConfig = null
        rebuild()
        logKeyBoundsOnce()
        invalidate()
        announceItemsChanged()
    }

    /**
     * Space cursor-drag mode, for a host that wants to force the cue (tests); the view normally
     * drives it itself while a held space press moves the caret. Decorative only: it changes no
     * layout, size, key set or touch route.
     */
    fun setCursorDragging(active: Boolean) {
        if (cursorDragging == active) return
        cursorDragging = active
        labelFade.set(active, SystemClock.uptimeMillis(), motionScale())
        invalidate()
    }

    override fun onMeasure(
        widthSpec: Int,
        heightSpec: Int,
    ) {
        val w = MeasureSpec.getSize(widthSpec)
        // Every page has the height of four rows (five with a password digit row); a page with more
        // rows than that splits it.
        val heightDp = keyAreaHeightDp(heightRows) + metrics.keyAreaBottomGapDp + metrics.keyAreaExtraBottomDp
        setMeasuredDimension(w, (heightDp * density).toInt())
    }

    override fun onSizeChanged(
        w: Int,
        h: Int,
        oldw: Int,
        oldh: Int,
    ) {
        rebuild()
        logKeyBoundsOnce()
    }

    /**
     * The system's animator duration scale: 0 draws every final state immediately and starts no
     * frame loop, 0.5 halves every duration, 1 is normal.
     */
    private fun motionScale(): Float = ImeMotion.scale

    /**
     * What stands in place of the keys while the engine cannot take input, or null. Keys are neither
     * drawn, touched nor announced then, so nothing can be typed; the notice text is exposed as a
     * non-clickable informational node while the height stays the key area's.
     */
    var notice: String? = null
        set(value) {
            if (field == value) return
            field = value
            cancelTouches()
            stopAccessibilityRepeat()
            announceItemsChanged()
            invalidate()
        }

    private fun drawNotice(
        canvas: Canvas,
        text: String,
    ) {
        val noticePaint =
            TextPaint(paint).apply {
                style = Paint.Style.FILL
                color = palette.muted
                textAlign = Paint.Align.LEFT
                textSize = metrics.candidateTextSizeSp * resources.configuration.fontScale * this@KeyboardView.density
            }
        val inset = 16f * density
        val textWidth = (width - 2 * inset).toInt().coerceAtLeast(1)
        val layout =
            StaticLayout.Builder
                .obtain(text, 0, text.length, noticePaint, textWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .build()
        val saved = canvas.save()
        canvas.translate(inset, ((height - layout.height) / 2f).coerceAtLeast(0f))
        layout.draw(canvas)
        canvas.restoreToCount(saved)
    }

    override fun onDraw(canvas: Canvas) {
        if (ImePerf.isLogging) logKeyBoundsIfMoved()
        canvas.drawColor(palette.surface)
        notice?.let {
            drawNotice(canvas, it)
            return
        }
        val now = SystemClock.uptimeMillis()
        val motionScale = motionScale()
        canvas.getClipBounds(clipRect)
        java.util.Arrays.fill(pressedFlags, false)
        for (p in 0 until pointers.size()) {
            val key = pointers.valueAt(p).key
            if (key in pressedFlags.indices) pressedFlags[key] = true
        }
        var animating = false
        drawRailColumn(canvas)
        var idleRailTop = Float.POSITIVE_INFINITY
        var idleRailBottom = Float.NEGATIVE_INFINITY
        var idleRailCount = 0
        if (unifiedIdleLeadingRail && railChoices.isEmpty() && shellRegions.isNotEmpty()) {
            for (r in shellRegions.indices) {
                if (r >= bounds.size || shellRegions[r] != PhoneKeypadLayout.Region.LEADING_RAIL) continue
                val rb = bounds[r]
                idleRailTop = minOf(idleRailTop, rb.top)
                idleRailBottom = maxOf(idleRailBottom, rb.bottom)
                idleRailCount++
            }
        }
        var idleRailOrdinal = 0
        for (i in keys.indices) {
            if (i >= bounds.size) break
            val box = bounds[i]
            val isIdleLeadingRail =
                idleRailCount > 0 &&
                    shellRegions.getOrNull(i) == PhoneKeypadLayout.Region.LEADING_RAIL
            val idleSlotIndex = if (isIdleLeadingRail) idleRailOrdinal++ else -1
            // Frames are requested per animating key, drawn or not, so a culled key cannot stall.
            if (!pressedFlags[i] && KeyMotion.releaseAnimating(now, releases[i], motionScale)) {
                animating = true
                dirtyUnion(box)
            }
            if (labelFade.animating(now, motionScale)) {
                animating = true
                dirtyUnion(box)
            }
            val flicked = i == flickMorph.key
            if (flicked && flickMorph.animating(now, motionScale)) {
                animating = true
                dirtyUnion(box)
            }
            // A dirty-rect invalidate (one key pressed or released) skips the keys outside it.
            if (box.right < clipRect.left ||
                box.left > clipRect.right ||
                box.bottom < clipRect.top ||
                box.top > clipRect.bottom
            ) {
                continue
            }
            // The rail slots only mark the reading column; drawRailColumn draws the readings.
            if (i in railIndices) continue
            val key = keys[i]
            val pressed = pressedFlags[i]
            val isLetter =
                (key.action.type == LayoutActionKind.CODE && !KeyboardPages.isMergedSeparator(key)) ||
                    key.action.type == LayoutActionKind.LITERAL ||
                    isKana12KeyFace(key.action)
            val isSpace = key.action.type == LayoutActionKind.SPACE
            val emphasized =
                key.action.type == LayoutActionKind.ENTER ||
                    (key.action.type == LayoutActionKind.SHIFT && shifted) ||
                    (key.action.type == LayoutActionKind.SYMBOL_LOCK && faces.symbolLocked)
            val railKey = i in railIndices
            val railChosen = railKey && railPosition(i) < railSelectedCount
            val baseColor =
                when {
                    railChosen || emphasized -> palette.accent
                    !isLetter && !isSpace -> palette.control
                    else -> palette.key
                }
            // The pressed fill appears with the finger and fades out over 120 ms after the release.
            val fade = if (pressed) 1f else KeyMotion.releaseColor(now, releases[i], motionScale)
            // A reading or idle 9-key quick symbol sits on the rail column's unified card surface;
            // only a press or chosen reading gets a cap of its own.
            val onUnifiedCard = (railKey && !railChosen) || isIdleLeadingRail
            val columnBase = if (onUnifiedCard) Color.TRANSPARENT else baseColor
            val fill = if (pressed) palette.pressed else ColorUtils.blendARGB(columnBase, palette.pressed, fade)
            if (isIdleLeadingRail) {
                // Distribute the 4 idle quick symbols inside the card's padded inner vertical span
                // so the top and bottom marks never crowd the card's rounded corners.
                val cardTop = idleRailTop + insetY
                val cardBottom = idleRailBottom - insetY
                val pad = railCardVerticalPadding(cardBottom - cardTop)
                val slotHeight = ((cardBottom - cardTop - 2 * pad) / idleRailCount).coerceAtLeast(1f)
                val slotTop = cardTop + pad + idleSlotIndex * slotHeight
                drawBounds.set(box.left + insetX, slotTop, box.right - insetX, slotTop + slotHeight)
            } else {
                drawBounds.set(
                    box.left + insetX,
                    box.top + insetY,
                    box.right - insetX,
                    box.bottom - insetY,
                )
            }
            // The keycap is pressed the instant the finger lands and springs back on release; the
            // touch target and the dispatch never move.
            val scale = if (pressed) KeyMotion.pressScale() else KeyMotion.releaseScale(now, releases[i], motionScale)
            if (scale < 1f) scaleAroundCenter(drawBounds, scale)
            val radius = keyRadiusPx()
            // A translucent cap would show its own shadow through itself.
            if (metrics.keyShadowOpacity > 0f && !onUnifiedCard && Color.alpha(baseColor) == 0xFF) {
                // The shadow tightens while the key is pressed, as on iOS: less opacity, half the offset.
                val tighten = if (pressed) 1f else fade
                val alpha = (metrics.keyShadowOpacity * (1f - SHADOW_PRESS_OPACITY_DROP * tighten) * 255f).toInt()
                if (alpha > 0) {
                    shadowPaint.alpha = alpha
                    shadowBounds.set(drawBounds)
                    shadowBounds.offset(0f, density * (1f - SHADOW_PRESS_OFFSET_DROP * tighten))
                    canvas.drawRoundRect(shadowBounds, radius, radius, shadowPaint)
                }
            }
            if (!onUnifiedCard || pressed || fade > 0f) {
                paint.style = Paint.Style.FILL
                paint.color = fill
                canvas.drawRoundRect(drawBounds, radius, radius, paint)
            }
            val border = if (isLetter || isSpace) palette.keyBorder else palette.controlBorder
            if (border != 0 && !onUnifiedCard) {
                paint.style = Paint.Style.STROKE
                val stroke = metrics.keyBorderWidthDp * density
                paint.strokeWidth = stroke
                paint.color = border
                // Inside the cap, as iOS layer borders and the web editor's CSS borders are, so the
                // gap between keys keeps the skin's width.
                strokeBounds.set(drawBounds)
                strokeBounds.inset(stroke / 2f, stroke / 2f)
                val strokeRadius = (radius - stroke / 2f).coerceAtLeast(0f)
                canvas.drawRoundRect(strokeBounds, strokeRadius, strokeRadius, paint)
                paint.style = Paint.Style.FILL
            }
            val labelAlpha = labelFade.value(now, motionScale)
            if (labelAlpha <= 0f) continue
            val fadeLayer = if (labelAlpha < 1f) canvas.saveLayerAlpha(drawBounds, (labelAlpha * 255).toInt()) else -1
            val onAccent = (emphasized || railChosen) && !pressed
            val contentColor = if (onAccent) palette.accentText else palette.text
            val morph = if (flicked) flickMorph.value(now, motionScale) else 0f
            // A flick turns the key into its hint; a merged key's sideways swipe into one of its letters.
            val flick = if (flickMorph.towardY != 0) morph else 0f
            val swipe = if (flickMorph.towardY == 0) morph else 0f
            val labelLayer = if (flick > 0f) beginFlickLabel(canvas, drawBounds, flick) else -1
            when {
                key.action.type == LayoutActionKind.SHIFT && !railKey -> drawShiftIcon(canvas, drawBounds, contentColor)
                key.action.type == LayoutActionKind.BACKSPACE && !railKey ->
                    drawBackspaceIcon(canvas, drawBounds, contentColor)
                key.action.type == LayoutActionKind.GLOBE -> drawGlobeIcon(canvas, drawBounds, contentColor)
                key.action.type == LayoutActionKind.LANGUAGE_SWITCH && '/' in labels[i] ->
                    drawLanguageLabel(canvas, i, drawBounds, contentColor)
                else -> {
                    val syllable = syllableLines.getOrNull(i)
                    if (syllable == null) {
                        if (swipe > 0f) {
                            drawSwipeLetters(canvas, i, drawBounds, contentColor, false, flickMorph.towardX, swipe)
                        } else {
                            drawKeyLabel(canvas, i, drawBounds, contentColor)
                        }
                    } else {
                        // The letter moves up so the hint line under it reads as its own.
                        liftedBounds.set(drawBounds)
                        liftedBounds.offset(0f, -SYLLABLE_LIFT_DP * density)
                        if (syllable.columns.size > 1 && labels[i].length == syllable.columns.size) {
                            if (swipe > 0f) {
                                drawSwipeLetters(canvas, i, liftedBounds, contentColor, true, flickMorph.towardX, swipe)
                            } else {
                                drawSpreadLetters(canvas, i, liftedBounds, contentColor)
                            }
                        } else {
                            if (swipe > 0f) {
                                drawSwipeLetters(
                                    canvas,
                                    i,
                                    liftedBounds,
                                    contentColor,
                                    false,
                                    flickMorph.towardX,
                                    swipe,
                                )
                            } else {
                                drawKeyLabel(canvas, i, liftedBounds, contentColor)
                            }
                        }
                        drawSyllableHint(canvas, syllable, drawBounds)
                    }
                }
            }
            if (labelLayer >= 0) canvas.restoreToCount(labelLayer)
            val hint = key.secondaryLabel
            if (!hint.isNullOrEmpty()) {
                if (flick > 0f) {
                    drawFlickHint(canvas, i, hint, drawBounds, contentColor, flick)
                } else {
                    drawHint(canvas, i, hint, drawBounds)
                }
            }
            if (fadeLayer >= 0) canvas.restoreToCount(fadeLayer)
        }
        drawKana12Preview(canvas)
        drawCursorCue(canvas)
        if (glideTrail.draw(canvas, palette.accent, now, animationDirty)) {
            animating = true
        }
        if (animating) {
            val dirty = animationDirty
            postInvalidateOnAnimation(dirty.left, dirty.top, dirty.right, dirty.bottom)
            dirty.setEmpty()
        }
    }

    /** Inner top/bottom padding of the 9-key unified leading rail card so edge items have breathing room. */
    internal fun railCardVerticalPadding(cardHeight: Float): Float =
        minOf(RAIL_CARD_VERTICAL_PADDING_DP * density, cardHeight * RAIL_CARD_VERTICAL_PADDING_MAX_SHARE)
            .coerceAtLeast(0f)

    /**
     * Draws the nine-key leading rail as one unified control-colored rounded card in both idle
     * (4 quick symbols) and composing (scrollable readings) states, so starting to type never
     * flashes the rail from key white to the control tint.
     */
    private fun drawRailColumn(canvas: Canvas) {
        val card = railCardColumn()
        val column = railColumn()
        if (card != null && column != null) {
            drawUnifiedRailCard(canvas, card.left, card.top, card.right, card.bottom)
            drawRailItems(canvas, column, card, railPressedItem, paint, drawBounds)
            return
        }
        if (!unifiedIdleLeadingRail || railChoices.isNotEmpty() || shellRegions.isEmpty()) return
        var left = Float.POSITIVE_INFINITY
        var top = Float.POSITIVE_INFINITY
        var right = Float.NEGATIVE_INFINITY
        var bottom = Float.NEGATIVE_INFINITY
        var found = false
        for (i in shellRegions.indices) {
            if (i >= bounds.size || shellRegions[i] != PhoneKeypadLayout.Region.LEADING_RAIL) continue
            val box = bounds[i]
            left = minOf(left, box.left)
            top = minOf(top, box.top)
            right = maxOf(right, box.right)
            bottom = maxOf(bottom, box.bottom)
            found = true
        }
        if (!found) return
        drawUnifiedRailCard(canvas, left, top, right, bottom)
    }

    private fun drawUnifiedRailCard(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ) {
        drawBounds.set(left + insetX, top + insetY, right - insetX, bottom - insetY)
        val radius = keyRadiusPx()
        if (metrics.keyShadowOpacity > 0f && Color.alpha(palette.control) == 0xFF) {
            val alpha = (metrics.keyShadowOpacity * 255f).toInt()
            if (alpha > 0) {
                shadowPaint.alpha = alpha
                shadowBounds.set(drawBounds)
                shadowBounds.offset(0f, density)
                canvas.drawRoundRect(shadowBounds, radius, radius, shadowPaint)
            }
        }
        paint.style = Paint.Style.FILL
        paint.color = palette.control
        canvas.drawRoundRect(drawBounds, radius, radius, paint)
        if (palette.controlBorder != 0) {
            paint.style = Paint.Style.STROKE
            val stroke = metrics.keyBorderWidthDp * density
            paint.strokeWidth = stroke
            paint.color = palette.controlBorder
            strokeBounds.set(drawBounds)
            strokeBounds.inset(stroke / 2f, stroke / 2f)
            val strokeRadius = (radius - stroke / 2f).coerceAtLeast(0f)
            canvas.drawRoundRect(strokeBounds, strokeRadius, strokeRadius, paint)
            paint.style = Paint.Style.FILL
        }
    }

    override fun computeScroll() {
        stepRailFling()
    }

    /** A new list starts at its first reading; a fling of the old list stops. */
    private fun resetRailScroll() {
        railOffset = 0f
        railScroller.forceFinished(true)
        railPressedItem = -1
    }

    /** The union of the keys that still animate this frame: the next frame redraws only that. */
    private val animationDirty = Rect()

    private fun dirtyUnion(box: KeyBounds) {
        animationDirty.union(
            box.left.toInt() - 1,
            box.top.toInt() - 1,
            box.right.toInt() + 2,
            box.bottom.toInt() + 2 + shadowExtentPx(),
        )
    }

    /** Room below a key's slot that its shadow can reach. */
    private fun shadowExtentPx(): Int = if (metrics.keyShadowOpacity > 0f) kotlin.math.ceil(density).toInt() else 0

    /** Redraws only [index]'s slot; a press never repaints the whole keyboard. */
    internal fun invalidateKey(index: Int) {
        val box = bounds.getOrNull(index)
        if (box == null) {
            invalidate()
            return
        }
        invalidate(
            box.left.toInt() - 1,
            box.top.toInt() - 1,
            box.right.toInt() + 2,
            box.bottom.toInt() + 2 + shadowExtentPx(),
        )
    }

    /** Picks up a day/night or font-scale change: colors and text scale are read at draw time only. */
    fun refreshAppearance() {
        palette = KeyboardPalette.from(context)
        metrics = palette.tokens
        applyTypeface()
        textScale = ImeText.scale(resources)
        labels = keys.map { face(it, false) }
        spokenLabels = keys.map { face(it, true) }
        identities = KeyIdentity.list(keys, railIndices, labels)
        rebuild()
        requestLayout()
        invalidate()
    }

    override fun itemBounds(index: Int): Rect {
        if (notice != null) return if (index == 0) Rect(0, 0, width, height) else Rect()
        return hitBounds.getOrElse(index) { bounds[index] }.let {
            Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt())
        }
    }

    override fun itemLabel(index: Int): String {
        notice?.let { return if (index == 0) it else "" }
        return spokenLabels.getOrElse(index) { "" }
    }

    override fun itemClickable(index: Int): Boolean = notice == null

    override fun itemClassName(index: Int): CharSequence =
        if (notice != null) "android.widget.TextView" else super.itemClassName(index)

    override fun itemAt(
        x: Float,
        y: Float,
    ): Int {
        if (notice != null) return if (x >= 0f && x < width && y >= 0f && y < height) 0 else -1
        return KeyGeometry.hit(hitBounds, x, y)
    }

    override fun activateItem(index: Int) {
        if (notice != null || index !in keys.indices) return
        // An accessibility or slide activation on a new key ends an open popup without committing it.
        if (popupKey >= 0 && popupOwner == NO_POINTER) dismissPopup(animated = false)
        val snapshot = keySnapshot(index)
        // No touch DOWN happens on this path, so the tick belongs to the acceptance itself.
        feedback(snapshot)
        if (snapshot.isBackspace) BackspaceTrace.record(BackspaceTrace.Event.ACCESSIBILITY_DELETE, composing())
        activate(snapshot)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (notice != null) return true
        val index = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> handleDown(event, index)
            MotionEvent.ACTION_MOVE -> handleMove(event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> handleUp(event, index)
            MotionEvent.ACTION_CANCEL -> cancelTouches()
        }
        return true
    }

    fun closePopup(): Boolean {
        val open = popupKey >= 0
        if (open) {
            dismissPopup(animated = false)
            cancelTouches()
        }
        return open
    }

    override fun onDetachedFromWindow() {
        cancelTouches()
        accessibleCursorMode = false
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /** The long-press behaviour a virtual key node can advertise, if any. */
    private enum class LongAction {
        VOICE,
        LANGUAGE_MENU,
        PICK_INPUT_METHOD,
        SYMBOL_PANEL,
        ALTERNATES,
        BACKSPACE_REPEAT,
        CURSOR_MODE,
    }

    private fun longAction(index: Int): LongAction? {
        val key = keys.getOrNull(index) ?: return null
        val snapshot = keySnapshot(index)
        return when {
            key.action.type == LayoutActionKind.BACKSPACE -> LongAction.BACKSPACE_REPEAT
            snapshot.holdsVoice -> LongAction.VOICE
            snapshot.choices.isNotEmpty() -> LongAction.ALTERNATES
            snapshot.movesCursor -> LongAction.CURSOR_MODE
            key.action.type == LayoutActionKind.LANGUAGE_SWITCH -> LongAction.LANGUAGE_MENU
            key.action.type == LayoutActionKind.GLOBE -> LongAction.PICK_INPUT_METHOD
            snapshot.isSymbolPanelKey -> LongAction.SYMBOL_PANEL
            else -> null
        }
    }

    override fun itemLongClickable(index: Int): Boolean = notice == null && longAction(index) != null

    override fun performItemLongClick(index: Int): Boolean {
        if (notice != null) return false
        val action = longAction(index) ?: return false
        stopAccessibilityRepeat()
        if (popupKey >= 0) {
            val sameKey = popupKey == index
            dismissPopup(animated = false)
            if (sameKey) return true
        }
        when (action) {
            LongAction.VOICE -> onAction(LayoutAction(LayoutActionKind.VOICE))
            LongAction.LANGUAGE_MENU -> onLanguageMenu()
            LongAction.PICK_INPUT_METHOD -> onPickInputMethod()
            LongAction.SYMBOL_PANEL -> onSymbolPanel()
            LongAction.ALTERNATES -> openAccessiblePopup(index)
            LongAction.BACKSPACE_REPEAT -> startAccessibilityRepeat(index)
            LongAction.CURSOR_MODE -> setAccessibleCursorMode(!accessibleCursorMode)
        }
        return true
    }

    /** Opens the alternates popup for a virtual node; its options become custom actions. */
    private fun openAccessiblePopup(index: Int) {
        // Every option is a named action here, the cursor too: there is no finger to slide.
        val options = keys.getOrNull(index)?.holdOptions.orEmpty()
        val slot = bounds.getOrNull(index) ?: return
        if (options.isEmpty()) return
        popupKey = index
        popupOwner = NO_POINTER
        showPopup(slot, options)
        // The key node just grew custom actions (one per alternate); services must re-read it.
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        onPopupChanged()
    }

    /** Accessibility caret mode: while on, the space node offers one-step cursor moves. */
    private fun setAccessibleCursorMode(active: Boolean) {
        if (accessibleCursorMode == active) return
        accessibleCursorMode = active
        invalidate()
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    /**
     * The nine-key rail shows three slots of a longer engine-backed list. Assistive technology cannot
     * drag it, so the surface offers the same one-slot step a finger takes: forward only while a whole
     * window is still hidden, backward only once the window has left the first choice.
     */
    override fun hostScrollActions(): List<AccessibilityNodeInfo.AccessibilityAction> {
        if (notice != null || railChoices.isEmpty()) return emptyList()
        return buildList {
            if (railCanScroll(forward = false)) add(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            if (railCanScroll(forward = true)) add(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        }
    }

    /**
     * Scrolls the reading column by one column of readings, then re-reads the labels the slots
     * were given. A scroll the column cannot take reports failure.
     */
    override fun performHostAction(action: Int): Boolean {
        if (notice != null) return false
        val forward =
            when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> true
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> false
                else -> return false
            }
        if (!pageRail(forward)) return false
        // Every slot swapped the reading it names; clients must not reuse the labels they cached.
        announceItemsChanged()
        invalidate()
        return true
    }

    override fun itemCustomActions(index: Int): List<AccessibilityNodeInfo.AccessibilityAction> {
        if (notice != null) return emptyList()
        // A kana key offers each flick direction the row carries as a named action.
        val kanaActions = kana12CustomActions(index)
        if (kanaActions.isNotEmpty()) return kanaActions
        val key = keys.getOrNull(index) ?: return emptyList()
        if (popupKey == index) {
            return popupOptions.mapIndexed { ordinal, option ->
                AccessibilityNodeInfo.AccessibilityAction(A11Y_ALTERNATE_ACTION_IDS[ordinal], option.label)
            }
        }
        if (accessibleCursorMode && key.action.type == LayoutActionKind.SPACE) {
            return listOf(
                AccessibilityNodeInfo.AccessibilityAction(
                    R.id.ime_cursor_left_action,
                    context.getString(R.string.ime_cursor_left),
                ),
                AccessibilityNodeInfo.AccessibilityAction(
                    R.id.ime_cursor_right_action,
                    context.getString(R.string.ime_cursor_right),
                ),
            )
        }
        return emptyList()
    }

    override fun performItemCustomAction(
        index: Int,
        actionId: Int,
    ): Boolean {
        if (notice != null) return false
        if (performKana12CustomAction(index, actionId)) return true
        if (actionId == R.id.ime_cursor_left_action || actionId == R.id.ime_cursor_right_action) {
            if (keys.getOrNull(index)?.action?.type != LayoutActionKind.SPACE) return false
            onCursor(if (actionId == R.id.ime_cursor_left_action) -1 else 1)
            return true
        }
        if (popupKey != index) return false
        val ordinal = A11Y_ALTERNATE_ACTION_IDS.indexOf(actionId)
        val option = popupOptions.getOrNull(ordinal) ?: return false
        dismissPopup(animated = true)
        onFeedback(option.action, FeedbackKind.PRESS)
        if (option.action.type == LayoutActionKind.MOVE_CURSOR) {
            setAccessibleCursorMode(true)
        } else {
            onAction(option.action)
        }
        onReleaseFeedback()
        return true
    }

    /**
     * Backspace repeat for a virtual node. At most [MAX_ACCESSIBILITY_REPEAT_STEPS] deletes, and
     * any further touch, action or detach stops it: the node cannot be held, so the burst must
     * always end on its own.
     */
    private fun startAccessibilityRepeat(index: Int) {
        stopAccessibilityRepeat()
        val key = keys.getOrNull(index) ?: return
        if (key.action.type != LayoutActionKind.BACKSPACE) return
        accessibleRepeatKey = index
        accessibleRepeatSteps = 0
        accessibleRepeatToken++
        accessibleRepeatComposing = composing()
        timers.post(accessibleRepeat)
    }

    internal fun stopAccessibilityRepeat() {
        if (accessibleRepeatKey < 0) return
        accessibleRepeatKey = -1
        accessibleRepeatSteps = 0
        // Invalidates steps of this burst that are still queued.
        accessibleRepeatToken++
        timers.removeCallbacks(accessibleRepeat)
    }

    override val activateOnHoverExit: Boolean = true

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        // Touch exploration moving on is the accessibility equivalent of lifting the finger.
        stopAccessibilityRepeat()
        return super.dispatchHoverEvent(event)
    }

    internal companion object {
        /** Every row page and the phone shell keep the same four-row key area. */
        const val PHONE_ROWS = 4

        /** The key count a split gutter is solved for when no character row says otherwise. */
        const val SPLIT_REFERENCE_KEYS = 10

        /** The least height of an authored rail key, as a share of a row, before the rail shrinks to fit. */
        const val RAIL_MIN_KEY_ROWS = 0.6f

        /** Stroke width shared by the Shift and Backspace icons (dp). */
        const val ICON_STROKE_WIDTH_DP = 1.7f

        /** Floor of the label fit loop; below this the text would be unreadable anyway. */
        const val MIN_LABEL_TEXT_SIZE_SP = 9f

        /** Corner hints are the secondary text colour at 60% (alpha channel). */
        const val HINT_ALPHA = 153

        /** A shuangpin hint is read, not glanced at, so it is darker than a corner mark. */
        const val SYLLABLE_HINT_ALPHA = 217

        /** Floor of the corner-hint fit loop. */
        const val MIN_HINT_TEXT_SIZE_SP = 8f

        /** How far a letter rises over its shuangpin hint; one value so a row keeps one baseline. */
        const val SYLLABLE_LIFT_DP = 4f

        /** A pressed key's shadow keeps this share less opacity and offset (iOS: 0.35 and 0.5 of rest). */
        const val SHADOW_PRESS_OPACITY_DROP = 0.65f
        const val SHADOW_PRESS_OFFSET_DROP = 0.5f

        /** A shuangpin hint shrinks to this before it wraps onto a second line. */
        const val MIN_SYLLABLE_TEXT_SIZE_SP = 7f

        const val STACK_SCALE_STEP = 0.05f

        /** No pointer owns the popup while an accessibility node opened it. */
        const val NO_POINTER = -1

        /** Marker for "no finger is on this slot". */
        const val NO_PRESS_TIME = 0L

        /** Layout-defined long-press delay when the page does not override it (s). */
        const val DEFAULT_LONG_PRESS_DELAY_S = 0.35

        /** First Backspace delete after the hold delay, then one every repeat tick (ms). */
        const val BACKSPACE_FIRST_DELAY_MS = 350L
        const val BACKSPACE_REPEAT_MS = 65L

        /** A virtual Backspace node deletes at most this many times before it stops itself. */
        const val MAX_ACCESSIBILITY_REPEAT_STEPS = 40

        /** Sideways finger travel that turns a press on the space bar into a caret drag (dp). */
        const val CURSOR_START_DP = 14f
        const val BACKSPACE_CLEAR_UP_DP = 28f

        /** A flick: travel needed (dp), share of the key's height, and the way back that disarms it (dp). */
        const val FLICK_DISTANCE_DP = 24f
        const val FLICK_KEY_SHARE = 0.4f
        const val FLICK_RETURN_DP = 10f

        /** A character key's preview is shown for faces up to this long. */
        const val PREVIEW_MAX_CHARS = 2

        /** The preview grows this much beyond the keycap on each side (dp). */
        const val PREVIEW_GROW_DP = 4f

        /** Finger travel that turns a tap into a slide (dp). */
        const val TOUCH_SLOP_DP = 8f

        /** Cursor cue outline: inset into the space key and stroke width (dp). */
        const val CURSOR_CUE_INSET_DP = 2f
        const val CURSOR_CUE_STROKE_DP = 1.5f

        /** Vertical breathing room inside the 9-key unified leading rail card (dp / height cap). */
        const val RAIL_CARD_VERTICAL_PADDING_DP = 6f
        const val RAIL_CARD_VERTICAL_PADDING_MAX_SHARE = 0.08f

        // Android 10 requires resource ids; automatic punctuation can extend authored alternates.
        private val A11Y_ALTERNATE_ACTION_IDS =
            intArrayOf(
                R.id.ime_alternate_action_0,
                R.id.ime_alternate_action_1,
                R.id.ime_alternate_action_2,
                R.id.ime_alternate_action_3,
                R.id.ime_alternate_action_4,
                R.id.ime_alternate_action_5,
                R.id.ime_alternate_action_6,
                R.id.ime_alternate_action_7,
                R.id.ime_alternate_action_8,
                R.id.ime_alternate_action_9,
                R.id.ime_alternate_action_10,
                R.id.ime_alternate_action_11,
                R.id.ime_alternate_action_12,
                R.id.ime_alternate_action_13,
                R.id.ime_alternate_action_14,
                R.id.ime_alternate_action_15,
                R.id.ime_alternate_action_16,
                R.id.ime_alternate_action_17,
                R.id.ime_alternate_action_18,
                R.id.ime_alternate_action_19,
                R.id.ime_alternate_action_20,
                R.id.ime_alternate_action_21,
                R.id.ime_alternate_action_22,
                R.id.ime_alternate_action_23,
                R.id.ime_alternate_action_24,
                R.id.ime_alternate_action_25,
                R.id.ime_alternate_action_26,
                R.id.ime_alternate_action_27,
                R.id.ime_alternate_action_28,
                R.id.ime_alternate_action_29,
                R.id.ime_alternate_action_30,
                R.id.ime_alternate_action_31,
            )
    }
}
