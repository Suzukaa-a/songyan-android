package app.songyan.ime.ime

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.candidate.KeyboardOneHandMode
import app.songyan.ime.layout.BuiltinLayouts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The keyboard surfaces are Canvas views, so accessibility depends entirely on the virtual node
 * provider in [AccessibleCanvasView]. This checks the provider directly: the root must expose one
 * child per drawn item, and each child must be a labelled, clickable node whose action reaches the
 * view.
 */
@RunWith(AndroidJUnit4::class)
class AccessibleCanvasViewTest {
    private open class FakeView(
        context: Context,
        private val emptyIndices: Set<Int> = emptySet(),
        private val disabledIndices: Set<Int> = emptySet(),
    ) : AccessibleCanvasView(context) {
        var clicked = -1
        val activations = mutableListOf<Int>()
        var labels = listOf("q", "空格", "换行")
        var infoIndices: Set<Int> = emptySet()

        override val itemCount: Int get() = labels.size

        override fun itemBounds(index: Int): Rect =
            if (index in emptyIndices) {
                Rect(index * 100, 0, (index + 1) * 100, 0)
            } else {
                Rect(index * 100, 0, (index + 1) * 100, 100)
            }

        override fun itemLabel(index: Int): String = labels[index]

        override fun itemEnabled(index: Int): Boolean = index !in disabledIndices

        override fun itemClickable(index: Int): Boolean = index !in infoIndices && super.itemClickable(index)

        override fun itemClassName(index: Int): CharSequence =
            if (index in infoIndices) "android.widget.TextView" else super.itemClassName(index)

        fun replaceLabels(newLabels: List<String>) {
            labels = newLabels
            announceItemsChanged()
        }

        val focusedItem: Int get() = accessibilityFocusedItem

        override fun activateItem(index: Int) {
            clicked = index
            activations += index
        }

        override fun itemAt(
            x: Float,
            y: Float,
        ): Int = (x / 100).toInt().coerceIn(0, labels.lastIndex)

        fun sendHover(
            action: Int,
            x: Float,
            y: Float,
        ): Boolean {
            val now = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            return try {
                dispatchHoverEvent(event)
            } finally {
                event.recycle()
            }
        }
    }

    private class LiftToActivateFakeView(
        context: Context,
        emptyIndices: Set<Int> = emptySet(),
        disabledIndices: Set<Int> = emptySet(),
    ) : FakeView(context, emptyIndices = emptyIndices, disabledIndices = disabledIndices) {
        override val activateOnHoverExit: Boolean = true
    }

    private fun layoutView(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 300, 100)
    }

    @Test
    fun providerExposesOneNodePerItem() {
        val view = FakeView(ApplicationProvider.getApplicationContext())
        layoutView(view)

        val provider = view.accessibilityNodeProvider
        assertNotNull("canvas views must publish a virtual node provider", provider)

        val root = provider!!.createAccessibilityNodeInfo(View.NO_ID)
        assertNotNull(root)
        assertEquals(3, root!!.childCount)

        val space = provider.createAccessibilityNodeInfo(1)
        assertNotNull(space)
        assertEquals("空格", space!!.contentDescription)
        assertTrue(space.isClickable)
        assertTrue(space.isFocusable)
        val bounds = Rect()
        space.getBoundsInParent(bounds)
        assertEquals(Rect(100, 0, 200, 100), bounds)

        assertTrue(provider.performAction(1, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(1, view.clicked)
    }

    @Test
    fun emptyBoundsNodeIsMarkedNotVisibleToUser() {
        val view = FakeView(ApplicationProvider.getApplicationContext(), emptyIndices = setOf(2))
        layoutView(view)

        val provider = requireNotNull(view.accessibilityNodeProvider)
        val clipped = requireNotNull(provider.createAccessibilityNodeInfo(2))
        val bounds = Rect()
        clipped.getBoundsInParent(bounds)
        assertTrue("clipped node has empty bounds: $bounds", bounds.isEmpty)
        assertFalse("clipped node must not report isVisibleToUser", clipped.isVisibleToUser)
    }

    @Test
    fun hoverExitDoesNotActivateByDefault() {
        val view = FakeView(ApplicationProvider.getApplicationContext())
        layoutView(view)
        view.touchExplorationOverride = true
        val events = mutableListOf<Pair<Int, Int>>()
        view.accessibilityEventObserver = { id, type -> events += id to type }

        assertTrue(view.sendHover(MotionEvent.ACTION_HOVER_ENTER, 150f, 50f))
        assertTrue(view.sendHover(MotionEvent.ACTION_HOVER_EXIT, 150f, 50f))

        assertTrue("hover exit must not activate by default", view.activations.isEmpty())
        assertEquals(
            listOf(
                1 to AccessibilityEvent.TYPE_VIEW_HOVER_ENTER,
                1 to AccessibilityEvent.TYPE_VIEW_HOVER_EXIT,
            ),
            events,
        )
    }

    @Test
    fun hoverExitActivatesEnabledItemWhenOptedIn() {
        val view = LiftToActivateFakeView(ApplicationProvider.getApplicationContext())
        layoutView(view)
        view.touchExplorationOverride = true
        val events = mutableListOf<Pair<Int, Int>>()
        view.accessibilityEventObserver = { id, type -> events += id to type }

        assertTrue(view.sendHover(MotionEvent.ACTION_HOVER_ENTER, 150f, 50f))
        assertTrue(view.sendHover(MotionEvent.ACTION_HOVER_EXIT, 150f, 50f))

        assertEquals(listOf(1), view.activations)
        assertEquals(
            listOf(
                1 to AccessibilityEvent.TYPE_VIEW_HOVER_ENTER,
                1 to AccessibilityEvent.TYPE_VIEW_CLICKED,
                1 to AccessibilityEvent.TYPE_VIEW_HOVER_EXIT,
            ),
            events,
        )
    }

    @Test
    fun hoverExitSkipsDisabledItemWhenOptedIn() {
        val view = LiftToActivateFakeView(ApplicationProvider.getApplicationContext(), disabledIndices = setOf(1))
        layoutView(view)
        view.touchExplorationOverride = true
        val events = mutableListOf<Pair<Int, Int>>()
        view.accessibilityEventObserver = { id, type -> events += id to type }

        assertTrue(view.sendHover(MotionEvent.ACTION_HOVER_ENTER, 150f, 50f))
        assertTrue(view.sendHover(MotionEvent.ACTION_HOVER_EXIT, 150f, 50f))

        assertTrue("disabled item must not activate on hover exit", view.activations.isEmpty())
        assertEquals(
            listOf(
                1 to AccessibilityEvent.TYPE_VIEW_HOVER_ENTER,
                1 to AccessibilityEvent.TYPE_VIEW_HOVER_EXIT,
            ),
            events,
        )
    }

    @Test
    fun hoverExitSkipsDisabledViewWhenOptedIn() {
        val view = LiftToActivateFakeView(ApplicationProvider.getApplicationContext())
        layoutView(view)
        view.isEnabled = false
        view.touchExplorationOverride = true
        val events = mutableListOf<Pair<Int, Int>>()
        view.accessibilityEventObserver = { id, type -> events += id to type }

        assertTrue(view.sendHover(MotionEvent.ACTION_HOVER_ENTER, 150f, 50f))
        assertTrue(view.sendHover(MotionEvent.ACTION_HOVER_EXIT, 150f, 50f))

        assertTrue("disabled view must not activate on hover exit", view.activations.isEmpty())
        assertEquals(
            listOf(
                1 to AccessibilityEvent.TYPE_VIEW_HOVER_ENTER,
                1 to AccessibilityEvent.TYPE_VIEW_HOVER_EXIT,
            ),
            events,
        )
    }

    @Test
    fun disabledItemIsNotClickableAndOmitsClickAction() {
        val view = FakeView(ApplicationProvider.getApplicationContext(), disabledIndices = setOf(1))
        layoutView(view)

        val provider = requireNotNull(view.accessibilityNodeProvider)
        val disabled = requireNotNull(provider.createAccessibilityNodeInfo(1))
        assertFalse(disabled.isEnabled)
        assertFalse(disabled.isClickable)
        assertFalse(disabled.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
        assertFalse(provider.performAction(1, AccessibilityNodeInfo.ACTION_CLICK, null))
    }

    @Test
    fun informationalItemUsesCustomClassNameAndOmitsClickAction() {
        val view =
            FakeView(ApplicationProvider.getApplicationContext()).apply {
                infoIndices = setOf(0)
            }
        layoutView(view)

        val provider = requireNotNull(view.accessibilityNodeProvider)
        val info = requireNotNull(provider.createAccessibilityNodeInfo(0))
        assertEquals("android.widget.TextView", info.className)
        assertTrue(info.isEnabled)
        assertFalse(info.isClickable)
        assertFalse(info.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
        assertFalse(provider.performAction(0, AccessibilityNodeInfo.ACTION_CLICK, null))
    }

    @Test
    fun announceItemsChangedClearsStaleAccessibilityFocus() {
        val view = FakeView(ApplicationProvider.getApplicationContext())
        layoutView(view)

        val provider = requireNotNull(view.accessibilityNodeProvider)
        assertTrue(provider.performAction(2, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
        assertEquals(2, view.focusedItem)

        view.replaceLabels(listOf("only"))
        assertEquals(-1, view.focusedItem)
    }

    private fun withHostedView(
        create: (Context) -> View,
        block: (View, MutableList<Pair<Int, Int>>) -> Unit,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Touching uiAutomation ensures AccessibilityManager.isEnabled is true for event dispatch.
        assertNotNull(instrumentation.uiAutomation)
        val context = instrumentation.targetContext
        val activity =
            instrumentation.startActivitySync(
                Intent(context, PanelHostActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        val events = mutableListOf<Pair<Int, Int>>()
        var view: View? = null
        try {
            instrumentation.runOnMainSync {
                val container =
                    object : FrameLayout(activity) {
                        override fun requestSendAccessibilityEvent(
                            child: View,
                            event: AccessibilityEvent,
                        ): Boolean {
                            events += event.eventType to event.contentChangeTypes
                            return super.requestSendAccessibilityEvent(child, event)
                        }
                    }
                val created = create(activity)
                view = created
                container.addView(created, FrameLayout.LayoutParams(1080, 300))
                activity.setContentView(container)
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                events.clear()
                block(requireNotNull(view), events)
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun hasSubtreeChange(events: List<Pair<Int, Int>>): Boolean =
        events.any { (type, change) ->
            type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
                (change and AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE) != 0
        }

    @Test
    fun toolbarViewEmitsSubtreeEventsAcrossActionsChipNoticeAndOneHand() {
        withHostedView(::ToolbarView) { raw, events ->
            val toolbar = raw as ToolbarView
            val provider = requireNotNull(toolbar.accessibilityNodeProvider)

            toolbar.actions = listOf(ToolbarView.Action.ONE_HAND, ToolbarView.Action.SETTINGS)
            assertTrue("changing actions must emit subtree event: $events", hasSubtreeChange(events))
            val initialLabel = requireNotNull(provider.createAccessibilityNodeInfo(0)).contentDescription?.toString()
            assertNotNull(initialLabel)

            events.clear()
            toolbar.oneHand = KeyboardOneHandMode.LEFT
            assertTrue("changing oneHand must notify accessibility: $events", hasSubtreeChange(events))
            val updatedLabel = requireNotNull(provider.createAccessibilityNodeInfo(0)).contentDescription?.toString()
            assertFalse("oneHand label should update", initialLabel == updatedLabel)

            events.clear()
            val chip = ToolbarChip(ToolbarChipKind.COPIED, "hello", clipTimestamp = 1L, expiresAt = Long.MAX_VALUE)
            toolbar.chip = chip
            assertTrue("setting chip must emit subtree event: $events", hasSubtreeChange(events))
            val chipLabel = requireNotNull(provider.createAccessibilityNodeInfo(0)).contentDescription?.toString()
            assertTrue("reused index 0 should expose chip label: $chipLabel", chipLabel?.contains("hello") == true)

            events.clear()
            toolbar.chip = chip
            assertFalse("setting equal chip must not emit redundant subtree event", hasSubtreeChange(events))

            events.clear()
            toolbar.notice = ToolbarView.Notice("准备中", listOf(ToolbarView.NoticeItem.RETRY))
            assertTrue("setting notice must emit subtree event: $events", hasSubtreeChange(events))
            assertEquals(
                toolbar.context.getString(R.string.ime_engine_retry),
                requireNotNull(provider.createAccessibilityNodeInfo(0)).contentDescription?.toString(),
            )
        }
    }

    @Test
    fun readingRowViewEmitsSubtreeEventsAndMarksAppliedReadingsDisabledSelected() {
        withHostedView(::ReadingRowView) { raw, events ->
            val row = raw as ReadingRowView
            val provider = requireNotNull(row.accessibilityNodeProvider)
            val first =
                listOf(
                    RailItem("ni", RailKind.LOCKED),
                    RailItem("hao", RailKind.READING),
                )
            row.setItems(first)
            assertTrue("setItems must emit subtree event: $events", hasSubtreeChange(events))

            val applied = requireNotNull(provider.createAccessibilityNodeInfo(0))
            assertTrue(applied.isSelected)
            assertFalse(applied.isEnabled)
            assertFalse(applied.isClickable)
            assertFalse(applied.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
            assertFalse(provider.performAction(0, AccessibilityNodeInfo.ACTION_CLICK, null))

            val candidate = requireNotNull(provider.createAccessibilityNodeInfo(1))
            assertFalse(candidate.isSelected)
            assertTrue(candidate.isEnabled)
            assertTrue(candidate.isClickable)
            assertTrue(candidate.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })

            events.clear()
            row.setItems(first)
            assertFalse("equal items must not emit redundant subtree event", hasSubtreeChange(events))
        }
    }

    @Test
    fun keyboardViewNoticeExposesInformationalNodeAndRestoresKeysOnClear() {
        withHostedView(::KeyboardView) { raw, events ->
            val keyboard = raw as KeyboardView
            keyboard.update(
                definition = BuiltinLayouts.qwerty26,
                shift = false,
                enterLabel = "换行",
            )
            val provider = requireNotNull(keyboard.accessibilityNodeProvider)
            val keyCount = requireNotNull(provider.createAccessibilityNodeInfo(View.NO_ID)).childCount
            assertTrue("expected populated keys", keyCount > 1)

            for (resId in listOf(
                R.string.ime_engine_needs_scheme_hint,
                R.string.ime_engine_failed_hint,
                R.string.ime_engine_preparing_hint,
            )) {
                events.clear()
                val hint = keyboard.context.getString(resId)
                keyboard.notice = hint
                assertTrue("setting notice must emit subtree event: $events", hasSubtreeChange(events))
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, keyboard.importantForAccessibility)

                val root = requireNotNull(provider.createAccessibilityNodeInfo(View.NO_ID))
                assertEquals(1, root.childCount)
                val noticeNode = requireNotNull(provider.createAccessibilityNodeInfo(0))
                assertEquals(hint, noticeNode.contentDescription?.toString())
                assertEquals("android.widget.TextView", noticeNode.className)
                assertFalse(noticeNode.isClickable)
                assertFalse(noticeNode.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
                assertNull(provider.createAccessibilityNodeInfo(1))
                assertFalse(provider.performAction(0, AccessibilityNodeInfo.ACTION_CLICK, null))
            }

            events.clear()
            keyboard.notice = null
            assertTrue("clearing notice must emit subtree event: $events", hasSubtreeChange(events))
            val restoredRoot = requireNotNull(provider.createAccessibilityNodeInfo(View.NO_ID))
            assertEquals(keyCount, restoredRoot.childCount)
        }
    }
}
