package app.songyan.ime.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.os.Vibrator
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.content.QuickContentPanelLayout
import app.songyan.ime.ime.panels.PanelBox
import app.songyan.ime.ime.panels.QuickContentPanelView
import app.songyan.ime.keyboard.engine.Candidate
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.layout.BuiltinTemplateSchemas
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.keyboard.support.KeyFeedbackSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Candidates, readings, toolbar entries and secondary panels route feedback through KeyboardFeedback. */
@RunWith(AndroidJUnit4::class)
class PressFeedbackTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private class RecordingQuickContentPanelView(
        context: Context,
    ) : QuickContentPanelView(context) {
        val haptics = mutableListOf<Pair<Int, Int>>()
        var repeatedCellCount = 0
        var repeatedBottomCount = 0

        override val titleText: String = "Test"

        override fun cellCount(): Int = 2

        override fun contentColumns(layout: QuickContentPanelLayout): Int = 2

        override fun drawCell(
            canvas: Canvas,
            cell: PanelBox,
            index: Int,
        ) = Unit

        override fun cellAccessibilityLabel(index: Int): String = "cell_$index"

        override fun onCellLongPressed(index: Int): Boolean = index == 0

        override fun cellRepeatsWhenHeld(index: Int): Boolean = index == 1

        override fun cellRepeatDelayMs(): Long = 10L

        override fun cellRepeatIntervalMs(): Long = 10L

        override fun onCellRepeated(
            index: Int,
            stillHeld: () -> Boolean,
        ) {
            repeatedCellCount++
        }

        override fun bottomKeys(): List<BottomKey> =
            listOf(
                BottomKey(
                    label = "Del",
                    spokenLabel = "Delete",
                    weight = 1.0,
                    repeatable = true,
                    action = { repeatedBottomCount++ },
                ),
            )

        fun firstCellItemIndex(): Int = cellItemBase()

        fun secondCellItemIndex(): Int = cellItemBase() + 1

        fun firstBottomItemIndex(): Int = cellItemBase() + cellCount()

        fun triggerItem(index: Int) = activateItem(index)

        fun boundsOf(index: Int): Rect = itemBounds(index)

        override fun performHapticFeedback(feedbackConstant: Int): Boolean {
            haptics += feedbackConstant to 0
            return true
        }

        override fun performHapticFeedback(
            feedbackConstant: Int,
            flags: Int,
        ): Boolean {
            haptics += feedbackConstant to flags
            return true
        }
    }

    private fun View.sized(
        width: Int,
        height: Int,
    ) {
        measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, width, height)
    }

    private fun View.press(
        x: Float,
        y: Float,
    ) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, time, action, x, y, 0)
            dispatchTouchEvent(event)
            event.recycle()
        }
    }

    private fun View.sendTouch(
        action: Int,
        x: Float,
        y: Float,
    ) {
        val time = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(time, time, action, x, y, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }

    private fun clickables(view: View): List<View> =
        buildList {
            if (view.visibility != View.VISIBLE) return@buildList
            if (view.isClickable) add(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) addAll(clickables(view.getChildAt(i)))
        }

    private fun awaitCondition(
        timeoutMs: Long,
        condition: () -> Boolean,
    ): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            SystemClock.sleep(10L)
        }
        return condition()
    }

    @Test
    fun tappingACandidateTicks() {
        var ticks = 0
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val bar = CandidateBarView(context)
            bar.onPressFeedback = { ticks++ }
            bar.sized(1080, 150)
            bar.update(
                EngineSnapshot(
                    schemaID = "s",
                    rawInput = "ni",
                    isComposing = true,
                    candidates = List(3) { Candidate(it, "你$it") },
                    pageSize = 5,
                    isLastPage = true,
                ),
            )
            bar.sized(1080, 150)
            bar.press(60f, 75f)
        }
        assertEquals(1, ticks)
    }

    @Test
    fun candidateLongPressUsesHoldFeedback() {
        var holds = 0
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            fun bar() =
                CandidateBarView(context).apply {
                    onHoldFeedback = { holds++ }
                    sized(1080, 150)
                    update(
                        EngineSnapshot(
                            schemaID = "s",
                            rawInput = "ni",
                            isComposing = true,
                            candidates = List(3) { Candidate(it, "你好$it") },
                            pageSize = 5,
                            isLastPage = true,
                        ),
                    )
                    sized(1080, 150)
                }
            bar().apply {
                sendTouch(MotionEvent.ACTION_DOWN, 60f, 75f)
                longPress.run()
                sendTouch(MotionEvent.ACTION_UP, 60f, 75f)
            }
            assertEquals(1, holds)
            // A bar of its own: the popup the touch opened has taken over the first one's items.
            assertTrue(bar().accessibilityNodeProvider.performAction(0, AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        }
        assertEquals(2, holds)
    }

    @Test
    fun switcherPanelClicksUsePressFeedback() {
        var presses = 0
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val panel = KeyboardSwitcherPanel(context, BuiltinTemplateSchemas.QUANPIN, KeyboardLayoutKind.QWERTY26)
            panel.onPressFeedback = { presses++ }
            panel.sized(1080, 800)
            val targets = clickables(panel)
            val chip = targets.first { it is TextView }
            val closeButton = targets.first { it is ImageView }
            val actionRow = targets.first { it is LinearLayout }
            chip.performClick()
            closeButton.performClick()
            actionRow.performClick()
        }
        assertEquals(3, presses)
    }

    @Test
    fun quickContentPanelRoutesPressHoldAndRepeatWithoutDirectHaptics() {
        val events = mutableListOf<FeedbackKind>()
        lateinit var panel: RecordingQuickContentPanelView
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            panel = RecordingQuickContentPanelView(context)
            panel.onFeedback = { events += it }
            panel.sized(1080, 720)
            // Item activation -> PRESS.
            panel.triggerItem(panel.firstCellItemIndex())
        }
        assertEquals(listOf(FeedbackKind.PRESS), events)

        // Long-press on cell 0 -> HOLD.
        events.clear()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val box = panel.boundsOf(panel.firstCellItemIndex())
            panel.sendTouch(MotionEvent.ACTION_DOWN, box.centerX().toFloat(), box.centerY().toFloat())
        }
        assertTrue(
            "expected HOLD feedback on cell long-press",
            awaitCondition(ViewConfiguration.getLongPressTimeout() + 500L) {
                FeedbackKind.HOLD in events
            },
        )
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val box = panel.boundsOf(panel.firstCellItemIndex())
            panel.sendTouch(MotionEvent.ACTION_UP, box.centerX().toFloat(), box.centerY().toFloat())
        }

        // Held repeatable cell -> PRESS then REPEAT.
        events.clear()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val box = panel.boundsOf(panel.secondCellItemIndex())
            panel.sendTouch(MotionEvent.ACTION_DOWN, box.centerX().toFloat(), box.centerY().toFloat())
        }
        assertTrue(
            "expected REPEAT feedback on held repeatable cell",
            awaitCondition(500L) { FeedbackKind.REPEAT in events },
        )
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val box = panel.boundsOf(panel.secondCellItemIndex())
            panel.sendTouch(MotionEvent.ACTION_UP, box.centerX().toFloat(), box.centerY().toFloat())
        }
        assertEquals(FeedbackKind.PRESS, events.first())

        // Held repeatable bottom key -> PRESS then REPEAT.
        events.clear()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val box = panel.boundsOf(panel.firstBottomItemIndex())
            panel.sendTouch(MotionEvent.ACTION_DOWN, box.centerX().toFloat(), box.centerY().toFloat())
        }
        assertTrue(
            "expected REPEAT feedback on held repeatable bottom key",
            awaitCondition(1_000L) { FeedbackKind.REPEAT in events },
        )
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val box = panel.boundsOf(panel.firstBottomItemIndex())
            panel.sendTouch(MotionEvent.ACTION_UP, box.centerX().toFloat(), box.centerY().toFloat())
        }
        assertEquals(FeedbackKind.PRESS, events.first())
        assertTrue("QuickContentPanelView must not call performHapticFeedback directly", panel.haptics.isEmpty())
    }

    @Test
    fun keyboardFeedbackOnSecondaryPanelHonorsDisabledOverrideAndStrength() {
        val vibrator = context.getSystemService(Vibrator::class.java)
        val hasVibrator = vibrator?.hasVibrator() == true
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val feedback = KeyboardFeedback(context)
            try {
                val panel = RecordingQuickContentPanelView(context)
                panel.onFeedback = { kind ->
                    when (kind) {
                        FeedbackKind.PRESS -> feedback.press(panel)
                        FeedbackKind.REPEAT -> feedback.repeat(panel)
                        FeedbackKind.HOLD -> feedback.hold(panel)
                        FeedbackKind.TICK -> feedback.tick(panel)
                    }
                }

                // Haptics disabled: no haptic feedback emitted for any kind.
                feedback.settings = KeyFeedbackSettings(hapticsEnabled = false)
                for (kind in FeedbackKind.entries) panel.onFeedback(kind)
                assertTrue("disabled haptics must emit nothing", panel.haptics.isEmpty())

                // Explicit haptics-on override without custom strength: uses platform constants with ignore flag.
                feedback.settings = KeyFeedbackSettings(hapticsEnabled = true, hapticStrength = null)
                for (kind in FeedbackKind.entries) panel.onFeedback(kind)
                val flag = HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                assertEquals(
                    listOf(
                        KeyHaptics.press(Build.VERSION.SDK_INT) to flag,
                        KeyHaptics.REPEAT to flag,
                        KeyHaptics.HOLD to flag,
                        KeyHaptics.REPEAT to flag,
                    ),
                    panel.haptics,
                )

                // Custom hapticStrength: routes through Vibrator when hardware exists instead of performHapticFeedback.
                panel.haptics.clear()
                feedback.settings = KeyFeedbackSettings(hapticsEnabled = true, hapticStrength = 0.5f)
                panel.onFeedback(FeedbackKind.PRESS)
                if (hasVibrator) {
                    assertTrue(
                        "custom hapticStrength drives Vibrator rather than performHapticFeedback",
                        panel.haptics.isEmpty(),
                    )
                } else {
                    assertEquals(listOf(KeyHaptics.press(Build.VERSION.SDK_INT) to flag), panel.haptics)
                }
            } finally {
                feedback.close()
            }
        }
    }

    @Test
    fun tappingAToolbarEntryTicks() {
        var ticks = 0
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val toolbar = ToolbarView(context)
            toolbar.onPressFeedback = { ticks++ }
            toolbar.sized(1080, 150)
            toolbar.press(60f, 75f)
        }
        assertEquals(1, ticks)
    }

    @Test
    fun tappingAReadingTicksButAChosenOneDoesNot() {
        var chosen = 0
        var tappable = 0
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val row = ReadingRowView(context)
            row.onPressFeedback = { chosen++ }
            row.setItems(listOf(RailItem("ni", RailKind.LOCKED)))
            row.sized(1080, 100)
            for (x in 0 until 1080 step 20) row.press(x.toFloat(), 50f)
            row.onPressFeedback = { tappable++ }
            row.setItems(listOf(RailItem("hao", RailKind.READING)))
            row.sized(1080, 100)
            for (x in 0 until 1080 step 20) row.press(x.toFloat(), 50f)
        }
        assertEquals("a chosen reading does nothing", 0, chosen)
        assertTrue("a reading the finger can pick ticks", tappable > 0)
    }
}
