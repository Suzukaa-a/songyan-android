package app.songyan.ime.ime.panels

import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.content.QuickInsertDateFormat
import app.songyan.ime.content.SymbolCatalog
import app.songyan.ime.content.SymbolCategory
import app.songyan.ime.content.SymbolItem
import app.songyan.ime.ime.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies [QuickContentPanelView]'s accessibility scroll, focus auto-scroll, off-screen visibility,
 * and selection hooks on real panel views.
 */
@RunWith(AndroidJUnit4::class)
class QuickContentPanelAccessibilityDeviceTest {
    private fun layoutPanel(
        panel: View,
        widthPx: Int = 1080,
        heightPx: Int = 720,
    ) {
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, widthPx, heightPx)
    }

    private fun largeCatalog(): SymbolCatalog {
        val categories =
            (0 until 12).map { index ->
                SymbolCategory(id = "cat$index", name = "分类$index", order = index)
            }
        // The panel leaves empty categories off the rail, so every category gets a symbol.
        val items =
            (0 until 91).map { index ->
                SymbolItem(
                    id = "sym$index",
                    text = "★",
                    name = "符号$index",
                    aliases = emptyList(),
                    category = "cat${maxOf(0, index - 79)}",
                )
            }
        return SymbolCatalog(categories = categories, items = items)
    }

    private fun nodeBounds(
        panel: QuickContentPanelView,
        id: Int,
    ): Rect {
        val node = requireNotNull(panel.accessibilityNodeProvider.createAccessibilityNodeInfo(id))
        return Rect().also(node::getBoundsInParent)
    }

    private fun indexOfLabel(
        panel: QuickContentPanelView,
        label: String,
    ): Int {
        val provider = panel.accessibilityNodeProvider
        val root = requireNotNull(provider.createAccessibilityNodeInfo(View.NO_ID))
        for (index in 0 until root.childCount) {
            val node = provider.createAccessibilityNodeInfo(index) ?: continue
            if (node.contentDescription?.toString() == label) return index
        }
        return -1
    }

    @Test
    fun symbolPanelScrollsContentAndRailAndAnnouncesSelectedRail() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val panel = SymbolPanelView(instrumentation.targetContext)
            panel.update(largeCatalog(), recents = emptyList())
            layoutPanel(panel)

            val provider = panel.accessibilityNodeProvider
            val rootStart = requireNotNull(provider.createAccessibilityNodeInfo(View.NO_ID))
            val startActions = rootStart.actionList.map { it.id }
            assertTrue("scrollable content reports isScrollable", rootStart.isScrollable)
            assertTrue(
                "forward scroll offered at top: $startActions",
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in startActions,
            )
            assertFalse(
                "backward scroll absent at top: $startActions",
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in startActions,
            )

            // Active rail tab is selected, others are not.
            val activeRailId = indexOfLabel(panel, "分类0")
            val otherRailId = indexOfLabel(panel, "分类1")
            assertTrue("found active rail", activeRailId >= 0)
            assertTrue("found inactive rail", otherRailId >= 0)
            assertTrue(requireNotNull(provider.createAccessibilityNodeInfo(activeRailId)).isSelected)
            assertFalse(requireNotNull(provider.createAccessibilityNodeInfo(otherRailId)).isSelected)

            // Off-screen last cell has empty bounds and isVisibleToUser = false before scrolling.
            val lastCellId = indexOfLabel(panel, "符号79")
            assertTrue("found last cell", lastCellId >= 0)
            val lastNodeBefore = requireNotNull(provider.createAccessibilityNodeInfo(lastCellId))
            assertTrue("off-screen cell starts with empty bounds", nodeBounds(panel, lastCellId).isEmpty)
            assertFalse("off-screen cell reports isVisibleToUser = false", lastNodeBefore.isVisibleToUser)

            // Performing ACTION_SCROLL_FORWARD advances content and enables ACTION_SCROLL_BACKWARD.
            assertTrue(provider.performAction(View.NO_ID, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            val rootAfterForward = requireNotNull(provider.createAccessibilityNodeInfo(View.NO_ID))
            val afterForwardActions = rootAfterForward.actionList.map { it.id }
            assertTrue(
                "backward scroll offered after scrolling forward: $afterForwardActions",
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in afterForwardActions,
            )

            // Focusing an off-screen cell brings it into view with non-empty bounds.
            assertTrue(provider.performAction(lastCellId, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
            val lastBoundsAfterFocus = nodeBounds(panel, lastCellId)
            assertFalse(
                "focused off-screen cell now has non-empty bounds: $lastBoundsAfterFocus",
                lastBoundsAfterFocus.isEmpty,
            )

            // Focusing an off-screen rail tab brings it into view with non-empty bounds and targets rail scroll.
            val lastRailId = indexOfLabel(panel, "分类11")
            assertTrue("found last rail tab", lastRailId >= 0)
            assertTrue("off-screen rail tab starts with empty bounds", nodeBounds(panel, lastRailId).isEmpty)
            assertTrue(provider.performAction(lastRailId, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
            val lastRailBoundsAfterFocus = nodeBounds(panel, lastRailId)
            assertFalse(
                "focused off-screen rail tab has non-empty bounds: $lastRailBoundsAfterFocus",
                lastRailBoundsAfterFocus.isEmpty,
            )

            // Rail is scrolled to bottom now, so backward scroll is offered on host while rail has focus.
            val rootOnRail = requireNotNull(provider.createAccessibilityNodeInfo(View.NO_ID))
            val railActions = rootOnRail.actionList.map { it.id }
            assertTrue(
                "rail can scroll backward from bottom: $railActions",
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in railActions,
            )
            assertTrue(provider.performAction(View.NO_ID, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
        }
    }

    @Test
    fun keyboardSettingsPanelPreservesCheckedOptionSelection() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val panel = KeyboardSettingsPanelView(instrumentation.targetContext)
            panel.update(QuickSettingsState())
            layoutPanel(panel)

            val provider = panel.accessibilityNodeProvider
            val appearanceLabel =
                instrumentation.targetContext.getString(
                    app.songyan.ime.ime.R.string.ime_qs_appearance,
                )
            val root = requireNotNull(provider.createAccessibilityNodeInfo(View.NO_ID))
            val appearanceId =
                (0 until root.childCount).firstOrNull { index ->
                    provider
                        .createAccessibilityNodeInfo(index)
                        ?.contentDescription
                        ?.toString()
                        ?.startsWith(appearanceLabel) == true
                } ?: -1
            assertTrue("found appearance tile", appearanceId >= 0)
            assertTrue(provider.performAction(appearanceId, AccessibilityNodeInfo.ACTION_CLICK, null))

            val optionRoot = requireNotNull(provider.createAccessibilityNodeInfo(View.NO_ID))
            val selectedOptions =
                (0 until optionRoot.childCount).count { index ->
                    provider.createAccessibilityNodeInfo(index)?.isSelected == true
                }
            assertTrue("checked option tile still reports isSelected = true", selectedOptions == 1)
        }
    }

    @Test
    fun editPanelRemainsNonScrollable() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val panel = EditPanelView(instrumentation.targetContext)
            layoutPanel(panel)

            val root = requireNotNull(panel.accessibilityNodeProvider.createAccessibilityNodeInfo(View.NO_ID))
            val actionIds = root.actionList.map { it.id }
            assertFalse("edit panel must not report isScrollable", root.isScrollable)
            assertFalse(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in actionIds)
            assertFalse(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in actionIds)
        }
    }

    @Test
    fun keyboardSettingsPanelExposesDisabledTilesAsNonClickable() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.runOnMainSync {
            val panel = KeyboardSettingsPanelView(context)
            panel.update(
                QuickSettingsState(
                    oneHandAvailable = false,
                    soundBlockedBySystem = true,
                ),
            )
            layoutPanel(panel)

            val provider = panel.accessibilityNodeProvider
            val root = requireNotNull(provider.createAccessibilityNodeInfo(View.NO_ID))
            for (prefixRes in listOf(R.string.ime_qs_one_hand, R.string.ime_qs_key_sound)) {
                val prefix = context.getString(prefixRes)
                val id =
                    (0 until root.childCount).firstOrNull { index ->
                        provider
                            .createAccessibilityNodeInfo(index)
                            ?.contentDescription
                            ?.toString()
                            ?.startsWith(prefix) == true
                    } ?: -1
                assertTrue("found disabled tile $prefix", id >= 0)
                val node = requireNotNull(provider.createAccessibilityNodeInfo(id))
                assertFalse("$prefix must report isEnabled = false", node.isEnabled)
                assertFalse("$prefix must report isClickable = false", node.isClickable)
                assertFalse(
                    "$prefix must omit ACTION_CLICK",
                    node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK },
                )
                assertFalse(provider.performAction(id, AccessibilityNodeInfo.ACTION_CLICK, null))
            }
        }
    }

    @Test
    fun phraseClipboardPanelExposesEmptyRepeatRowAsDisabledAndNonClickable() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.runOnMainSync {
            val panel = PhraseClipboardPanelView(context)
            panel.update(phrases = emptyList(), clipboard = emptyList(), clipboardEnabled = false)
            panel.updateQuickInsert(
                QuickInsertState(
                    repeatPreview = null,
                    dateRows = listOf(QuickInsertFormatRow(QuickInsertDateFormat.DATE, "2026-09-09")),
                ),
            )
            layoutPanel(panel)

            val provider = panel.accessibilityNodeProvider
            val quickRailId = indexOfLabel(panel, context.getString(R.string.ime_panel_quick_insert))
            assertTrue("found quick insert rail", quickRailId >= 0)
            assertTrue(provider.performAction(quickRailId, AccessibilityNodeInfo.ACTION_CLICK, null))

            val root = requireNotNull(provider.createAccessibilityNodeInfo(View.NO_ID))
            val repeatPrefix = context.getString(R.string.ime_panel_repeat)
            val repeatId =
                (0 until root.childCount).firstOrNull { index ->
                    provider
                        .createAccessibilityNodeInfo(index)
                        ?.contentDescription
                        ?.toString()
                        ?.startsWith(repeatPrefix) == true
                } ?: -1
            assertTrue("found empty repeat row", repeatId >= 0)
            val repeatNode = requireNotNull(provider.createAccessibilityNodeInfo(repeatId))
            assertFalse("empty repeat row must report isEnabled = false", repeatNode.isEnabled)
            assertFalse("empty repeat row must report isClickable = false", repeatNode.isClickable)
            assertFalse(
                "empty repeat row must omit ACTION_CLICK",
                repeatNode.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK },
            )
            assertFalse(provider.performAction(repeatId, AccessibilityNodeInfo.ACTION_CLICK, null))

            val dateId = indexOfLabel(panel, "2026-09-09")
            assertTrue("found date row", dateId >= 0)
            val dateNode = requireNotNull(provider.createAccessibilityNodeInfo(dateId))
            assertTrue("date row must remain enabled", dateNode.isEnabled)
            assertTrue("date row must remain clickable", dateNode.isClickable)
            assertTrue(
                "date row must include ACTION_CLICK",
                dateNode.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK },
            )
        }
    }
}
