package app.songyan.ime

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import app.songyan.ime.ime.KeyHeight
import app.songyan.ime.ime.KeyboardGeometry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import app.songyan.ime.ime.R as ImeR
import app.songyan.ime.settings.R as SettingsR

/**
 * The real keyboard, raised by a real text field, on whatever device runs the test. The insets
 * the app receives and the touchable region the window manager holds must both start at the
 * keyboard's top: the app above stays visible and keeps its touches.
 */
@RunWith(AndroidJUnit4::class)
class ImeWindowInsetsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val density = context.resources.displayMetrics.density
    private val preferences = (context.applicationContext as SongyanApplication).keyboardPreferences
    private var previousIme: String? = null
    private var wasEnabled = false
    private var host: Activity? = null

    @Before
    fun setUp() {
        ensureAnInputMethod(context)
        previousIme = shell("settings get secure default_input_method")
        wasEnabled = shell("ime list -s").lines().contains(KEYBOARD_ID)
        shell("ime enable $KEYBOARD_ID")
        shell("ime set $KEYBOARD_ID")
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (shell("settings get secure default_input_method") != KEYBOARD_ID) {
            check(SystemClock.elapsedRealtime() < deadline) { "$KEYBOARD_ID did not become the default keyboard" }
            Thread.sleep(100)
        }
        val automation = instrumentation.uiAutomation
        automation.serviceInfo =
            automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
    }

    @After
    fun tearDown() {
        runCatching {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
        host?.let { activity -> instrumentation.runOnMainSync { activity.finish() } }
        runBlocking {
            preferences.setBottomGapDp(null)
            preferences.setFloating(false)
            preferences.setFloatingGeometry("")
            preferences.setKeyHeight(KeyHeight.DEFAULT.wire)
        }
        previousIme?.takeIf { it.isNotEmpty() && it != "null" }?.let { shell("ime set $it") }
        if (!wasEnabled) shell("ime disable $KEYBOARD_ID")
    }

    @Test
    fun insetsAndTouchableRegionStartAtTheKeyboardsTop() {
        raiseKeyboardInTryOutField()
        val activity = requireNotNull(host)
        val keys = awaitKeysAtImeInset(activity)
        val keyboardTop = keys.minOf { it.top }
        val keyboardBottom = keys.maxOf { it.bottom }

        val imeTop = imeTop(activity)
        val screenBottom = screenBottom(activity)
        var navigationBottom = 0
        instrumentation.runOnMainSync {
            val insets = requireNotNull(activity.window.decorView.rootWindowInsets)
            navigationBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
        }
        val slack = (16 * density).toInt()
        val report = "keys [$keyboardTop, $keyboardBottom], ime top $imeTop, screen bottom $screenBottom"

        // What the app sees: the keyboard starts where its top row starts, not at the status bar.
        assertTrue("the app's ime inset does not start at the keyboard: $report", abs(imeTop - keyboardTop) <= 1)
        // Below the keys there is only the navigation area, not an opaque empty sheet. On Android 16+
        // the keyboard's own bar (back / switch buttons) is 48 dp, taller than the app's gesture bar.
        val navigation = maxOf(navigationBottom, (IME_NAVIGATION_DP * density).toInt())
        assertTrue(
            "the keyboard window reaches far below its keys: $report, navigation $navigationBottom",
            screenBottom - keyboardBottom <= navigation + slack,
        )

        // What the window manager holds: only the keyboard takes touches.
        val window = imeWindowDump()
        val region =
            Regex("""touchable region=SkRegion\(\((-?\d+),(-?\d+),(-?\d+),(-?\d+)\)\)""")
                .find(window)
                ?.groupValues
                ?.drop(1)
                ?.map(String::toInt)
        requireNotNull(region) { "no single-rectangle touchable region in:\n$window" }
        assertEquals("touchable region top, $report:\n$window", keyboardTop, region[1])
        assertEquals("touchable region bottom, $report", screenBottom, region[3])
    }

    /**
     * The keyboard is drawn at its final height from its first frame. Android 14 can leave a window that
     * grows while it slides in at its old position, with the bottom row under the navigation bar.
     */
    @Test
    fun theFirstFrameHasTheFinalHeight() = assertDrawnAtOneHeight()

    /** The system can report no navigation bar before the real one, which changes the automatic gap below the keys. */
    @Test
    fun theFirstFrameHasTheFinalAutomaticGap() {
        runBlocking { preferences.setBottomGapDp(null) }
        KeyboardGeometry.systemBottomInsetDp = 0f
        assertDrawnAtOneHeight()
    }

    private fun assertDrawnAtOneHeight() {
        val drawn = mutableListOf<Int>()
        val watched = mutableSetOf<View>()
        val frames =
            object : Choreographer.FrameCallback {
                // Runs before the frame's layout, so a new window is found before its first draw.
                override fun doFrame(frameTimeNanos: Long) {
                    for (view in WindowInspector.getGlobalWindowViews()) {
                        val type = (view.layoutParams as? WindowManager.LayoutParams)?.type
                        if (type == WindowManager.LayoutParams.TYPE_INPUT_METHOD && watched.add(view)) {
                            view.viewTreeObserver.addOnDrawListener { drawn += view.height }
                        }
                    }
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
        instrumentation.runOnMainSync { Choreographer.getInstance().postFrameCallback(frames) }
        try {
            raiseKeyboardInTryOutField()
            awaitKeysAtImeInset(requireNotNull(host))
        } finally {
            instrumentation.runOnMainSync { Choreographer.getInstance().removeFrameCallback(frames) }
        }
        var heights = emptyList<Int>()
        instrumentation.runOnMainSync { heights = drawn.distinct() }
        assertEquals("the keyboard was drawn at $heights", 1, heights.size)
    }

    /** A bottom gap puts the keys higher above the screen's bottom, and the insets and touches still start at the top. */
    @Test
    fun theBottomGapRaisesTheKeysAndTheInsetsFollow() {
        runBlocking { preferences.setBottomGapDp(0) }
        raiseKeyboardInTryOutField()
        val activity = requireNotNull(host)
        val baseline = awaitKeyboardNodes()
        val screenBottom = screenBottom(activity)
        val below = screenBottom - baseline.maxOf { it.bottom }
        val gap = 32
        runBlocking { preferences.setBottomGapDp(gap) }

        val wanted = below + ((gap - 2) * density).toInt()
        val deadline = SystemClock.elapsedRealtime() + SETTLE_TIMEOUT_MS
        var keys = imeLeaves()
        while (keys.isEmpty() || screenBottom - keys.maxOf { it.bottom } < wanted) {
            check(SystemClock.elapsedRealtime() < deadline) {
                "the keys did not rise by the gap: below $below px, wanted $wanted, leaves $keys, screen $screenBottom"
            }
            Thread.sleep(250)
            keys = imeLeaves()
        }
        val keyboardTop = awaitKeysAtImeInset(activity).minOf { it.top }
        assertTrue(
            "the keyboard's top did not rise: ${baseline.minOf { it.top }} to $keyboardTop",
            baseline.minOf { it.top } - keyboardTop >= ((gap - 2) * density).toInt(),
        )

        val imeTop = imeTop(activity)
        assertTrue(
            "the app's ime inset does not start at the keyboard: $imeTop vs $keyboardTop",
            abs(imeTop - keyboardTop) <= 1,
        )
        val region =
            Regex("""touchable region=SkRegion\(\((-?\d+),(-?\d+),(-?\d+),(-?\d+)\)\)""")
                .find(imeWindowDump())
                ?.groupValues
                ?.drop(1)
                ?.map(String::toInt)
        requireNotNull(region) { "no single-rectangle touchable region" }
        assertEquals("touchable region top", keyboardTop, region[1])
        assertEquals("touchable region bottom", screenBottom, region[3])
    }

    /** Turning floating on places the card near the bottom, clears app IME insets, and restricts touches to the card. */
    @Test
    fun floatingPositionTouchableRegionAndAppInsets() {
        raiseKeyboardInTryOutField()
        val activity = requireNotNull(host)
        val screenBottom = screenBottom(activity)
        val displayWidth = device.displayWidth

        runBlocking {
            preferences.setFloatingGeometry("")
            preferences.setFloating(true)
        }
        val handle = awaitAccessibilityNode(context.getString(ImeR.string.ime_floating_drag_handle))
        val keys = awaitKeyboardNodes()
        val keysTop = keys.minOf { it.top }
        val keysLeft = keys.minOf { it.left }
        val keysRight = keys.maxOf { it.right }

        // Restored near the bottom, not stuck at the top of the screen.
        assertTrue(
            "floating card started too high: keysTop=$keysTop, screenBottom=$screenBottom",
            keysTop > screenBottom / 3,
        )
        assertTrue(
            "floating card should be narrower than the display: [$keysLeft, $keysRight] in $displayWidth",
            keysRight - keysLeft < displayWidth - (16 * density).toInt(),
        )

        var appImeBottom = -1
        var navigationBottom = 0
        instrumentation.runOnMainSync {
            val insets = requireNotNull(activity.window.decorView.rootWindowInsets)
            appImeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
            navigationBottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom
        }
        // The system never reports less than the navigation bar's frame, which is 48 dp even with
        // gesture navigation, where the bar's own inset is smaller.
        val systemMinimum = maxOf(navigationBottom, (48 * density).toInt() + 1)
        assertTrue(
            "floating keyboard must not push the app up: ime=$appImeBottom, minimum=$systemMinimum",
            appImeBottom <= systemMinimum,
        )

        val region = floatingTouchableRect(displayWidth)
        assertTrue("touchable region left should match card, not screen edge: $region", region[0] > 0)
        assertTrue("touchable region right should match card, not screen edge: $region", region[2] < displayWidth)
        assertTrue("touchable region top ($region) should enclose keys top ($keysTop)", region[1] <= keysTop)
        assertTrue(
            "touchable region bottom ($region) should enclose handle (${handle.bottom})",
            region[3] >= handle.bottom,
        )
    }

    /** A short sideways drag from the default position moves the card instead of docking it. */
    @Test
    fun shortSidewaysDragMovesCardWithoutDocking() {
        raiseKeyboardInTryOutField()
        runBlocking {
            preferences.setFloatingGeometry("")
            preferences.setFloating(true)
        }
        val handleBefore = awaitAccessibilityNode(context.getString(ImeR.string.ime_floating_drag_handle))
        val startX = handleBefore.centerX()
        val startY = handleBefore.centerY()
        val shiftPx = 60
        device.swipe(startX, startY, startX + shiftPx, startY, 10)

        val deadline = SystemClock.elapsedRealtime() + SETTLE_TIMEOUT_MS
        var handleAfter = findAccessibilityNode(context.getString(ImeR.string.ime_floating_drag_handle))
        while (SystemClock.elapsedRealtime() < deadline &&
            (handleAfter == null || abs(handleAfter.centerX() - startX) < 10)
        ) {
            Thread.sleep(200)
            handleAfter = findAccessibilityNode(context.getString(ImeR.string.ime_floating_drag_handle))
        }
        assertTrue("short sideways drag must not dock the keyboard", runBlocking { preferences.floating.first() })
        requireNotNull(handleAfter) { "floating handle disappeared after sideways drag" }
        assertTrue(
            "expected card to move right from $startX, got ${handleAfter.centerX()}",
            handleAfter.centerX() > startX + 10,
        )
    }

    /** Changing key height while floating stays in effect immediately after docking. */
    @Test
    fun dockingKeepsChangedKeyHeight() {
        runBlocking { preferences.setKeyHeight(KeyHeight.DEFAULT.wire) }
        raiseKeyboardInTryOutField()
        val defaultDocked = awaitKeyboardNodes()
        val defaultHeight = defaultDocked.maxOf { it.bottom } - defaultDocked.minOf { it.top }

        runBlocking {
            preferences.setFloating(true)
            preferences.setKeyHeight(KeyHeight.fromPercent(147).wire)
        }
        val dockButton = awaitAccessibilityNode(context.getString(ImeR.string.ime_floating_dock))
        device.click(dockButton.centerX(), dockButton.centerY())

        val deadline = SystemClock.elapsedRealtime() + SETTLE_TIMEOUT_MS
        while (runBlocking { preferences.floating.first() }) {
            check(SystemClock.elapsedRealtime() < deadline) { "keyboard did not dock after tapping dock button" }
            Thread.sleep(200)
        }
        val dockedTall = awaitKeyboardNodes()
        val tallHeight = dockedTall.maxOf { it.bottom } - dockedTall.minOf { it.top }
        assertFalse(runBlocking { preferences.floating.first() })
        assertTrue(
            "docked keyboard should keep 147% height immediately: default=$defaultHeight, afterDock=$tallHeight",
            tallHeight > (defaultHeight * 1.15f).toInt(),
        )
    }

    /** Rotating to landscape and back restores the portrait floating position. */
    @Test
    fun rotationKeepsFloatingAndRestoresPortraitPosition() {
        raiseKeyboardInTryOutField()
        runBlocking {
            preferences.setFloatingGeometry("")
            preferences.setFloating(true)
        }
        val initialHandle = awaitAccessibilityNode(context.getString(ImeR.string.ime_floating_drag_handle))
        val liftPx = (120 * density).toInt()
        device.swipe(
            initialHandle.centerX(),
            initialHandle.centerY(),
            initialHandle.centerX(),
            (initialHandle.centerY() - liftPx).coerceAtLeast(100),
            12,
        )
        val movedHandle = awaitAccessibilityNode(context.getString(ImeR.string.ime_floating_drag_handle))
        val savedPortraitY = movedHandle.centerY()

        device.setOrientationLeft()
        val landscapeHandle = awaitAccessibilityNode(context.getString(ImeR.string.ime_floating_drag_handle))
        assertTrue("floating handle must stay on screen in landscape", landscapeHandle.bottom <= device.displayHeight)

        device.setOrientationNatural()
        val restoredHandle = awaitAccessibilityNode(context.getString(ImeR.string.ime_floating_drag_handle))
        assertTrue(
            "portrait Y should restore near $savedPortraitY, got ${restoredHandle.centerY()}",
            abs(restoredHandle.centerY() - savedPortraitY) <= (24 * density).toInt(),
        )
    }

    /**
     * The card's part of the touchable region. With gesture navigation the system adds the full-width
     * strip that holds the keyboard's own navigation buttons.
     */
    private fun floatingTouchableRect(displayWidth: Int): List<Int> {
        val dump = imeWindowDump()
        val region = Regex("""touchable region=SkRegion\((.*)\)""").find(dump)?.groupValues?.get(1)
        val rects =
            Regex("""\((-?\d+),(-?\d+),(-?\d+),(-?\d+)\)""")
                .findAll(region.orEmpty())
                .map { match -> match.groupValues.drop(1).map(String::toInt) }
                .toList()
        return requireNotNull(rects.singleOrNull { it[2] - it[0] < displayWidth }) {
            "expected one card in the touchable region, got $region"
        }
    }

    private fun awaitAccessibilityNode(description: String): Rect {
        val deadline = SystemClock.elapsedRealtime() + SETTLE_TIMEOUT_MS
        var last: Rect? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            val found = findAccessibilityNode(description)
            if (found != null && found == last) return found
            last = found
            Thread.sleep(300)
        }
        throw AssertionError("accessibility node '$description' did not appear")
    }

    private fun findAccessibilityNode(description: String): Rect? {
        val root = keyboardWindow()?.root ?: return null
        return findNodeByDescription(root, description)
    }

    private fun findNodeByDescription(
        node: AccessibilityNodeInfo,
        description: String,
    ): Rect? {
        if (!node.isVisibleToUser) return null
        if (node.contentDescription?.toString() == description) {
            if (!node.refresh()) return null
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (!bounds.isEmpty) return bounds
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findNodeByDescription(child, description)?.let { return it }
        }
        return null
    }

    /**
     * The keys once their top is where the app's ime inset starts, or as last read when the time is up.
     * The navigation bar's inset can arrive after the keys look settled and move both.
     */
    private fun awaitKeysAtImeInset(activity: Activity): List<Rect> {
        val deadline = SystemClock.elapsedRealtime() + SETTLE_TIMEOUT_MS
        var keys = awaitKeyboardNodes()
        while (abs(keys.minOf { it.top } - imeTop(activity)) > 1 && SystemClock.elapsedRealtime() < deadline) {
            keys = awaitKeyboardNodes()
        }
        return keys
    }

    private fun imeTop(activity: Activity): Int {
        var imeBottom = 0
        instrumentation.runOnMainSync {
            val insets = requireNotNull(activity.window.decorView.rootWindowInsets)
            imeBottom = insets.getInsets(WindowInsets.Type.ime()).bottom
        }
        return screenBottom(activity) - imeBottom
    }

    private fun screenBottom(activity: Activity): Int {
        var bottom = 0
        instrumentation.runOnMainSync {
            val decor = activity.window.decorView
            val location = IntArray(2)
            decor.getLocationOnScreen(location)
            bottom = location[1] + decor.height
        }
        return bottom
    }

    private fun raiseKeyboardInTryOutField() {
        context.startActivity(
            Intent(context, SongyanSettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val tryOut = context.getString(SettingsR.string.row_tryout_title)
        openTryOutField(tryOut)
        awaitKeyboardReady()
        instrumentation.runOnMainSync {
            host =
                ActivityLifecycleMonitorRegistry
                    .getInstance()
                    .getActivitiesInStage(Stage.RESUMED)
                    .firstOrNull { it is SongyanSettingsActivity }
        }
    }

    /** The keyboard's leaf nodes (toolbar buttons and keys) once the engine is ready and the window settled. */
    private fun awaitKeyboardNodes(): List<Rect> {
        val deadline = SystemClock.elapsedRealtime() + READY_TIMEOUT_MS
        var last: List<Rect> = emptyList()
        while (SystemClock.elapsedRealtime() < deadline) {
            val leaves = imeLeaves()
            // Two equal reads in a row: the show animation is over.
            if (leaves.size >= MIN_KEYS && leaves == last) return leaves
            last = leaves
            Thread.sleep(500)
        }
        throw AssertionError("the keyboard did not show its keys; last read ${last.size} nodes")
    }

    private fun imeLeaves(): List<Rect> {
        val root = keyboardWindow()?.root ?: return emptyList()
        val out = mutableListOf<Rect>()
        collectLeaves(root, out)
        return out.sortedWith(compareBy({ it.top }, { it.left }))
    }

    private fun collectLeaves(
        node: AccessibilityNodeInfo,
        out: MutableList<Rect>,
    ) {
        if (!node.isVisibleToUser) return
        if (node.childCount == 0) {
            // The cached node can still hold the place it had before the navigation bar's inset arrived.
            if (!node.refresh()) return
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (!bounds.isEmpty && node.className == "android.widget.Button") out += bounds
            return
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let { collectLeaves(it, out) }
    }

    /** This keyboard's section of `dumpsys window windows`. */
    private fun imeWindowDump(): String =
        shell("dumpsys window windows")
            .split(Regex("""(?m)^\s+Window #\d+ """))
            .firstOrNull {
                it.startsWith("Window{") &&
                    it.contains(" InputMethod}") &&
                    it.contains("package=${context.packageName} ")
            }
            ?: throw AssertionError("no input method window of ${context.packageName}")

    private fun shell(command: String): String = device.executeShellCommand(command).trim()

    private companion object {
        /** Debug builds add `.debug` to the package, not to the class. */
        const val KEYBOARD_ID = "app.songyan.ime.debug/app.songyan.ime.SongyanInputMethodService"

        /** A first deployment on a fresh install has to finish before the keys appear. */
        const val READY_TIMEOUT_MS = 120_000L
        const val MIN_KEYS = 20
        const val IME_NAVIGATION_DP = 48
        const val SETTLE_TIMEOUT_MS = 15_000L
    }
}
