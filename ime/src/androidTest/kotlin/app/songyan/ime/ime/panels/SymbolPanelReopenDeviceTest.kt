package app.songyan.ime.ime.panels

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.content.QuickInsertDateFormat
import app.songyan.ime.content.SymbolCatalog
import app.songyan.ime.content.SymbolCategory
import app.songyan.ime.content.SymbolItem
import app.songyan.ime.ime.EditAction
import app.songyan.ime.ime.R
import app.songyan.ime.keyboard.support.SettingsTarget
import app.songyan.ime.layout.LayoutAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Reopen behaviour of [SymbolPanelView] through [QuickContentPanels.openSymbols] and
 * [QuickContentPanels.close]: a chosen category survives close and reopen, while an empty Recent
 * tab is skipped on open.
 */
@RunWith(AndroidJUnit4::class)
class SymbolPanelReopenDeviceTest {
    private val catalog =
        SymbolCatalog(
            categories =
                listOf(
                    SymbolCategory(id = "math", name = "数学", order = 0),
                    SymbolCategory(id = "arrow", name = "箭头", order = 1),
                ),
            items =
                listOf(
                    SymbolItem(id = "plusminus", text = "±", name = "正负号", aliases = emptyList(), category = "math"),
                    SymbolItem(id = "times", text = "×", name = "乘号", aliases = emptyList(), category = "math"),
                    SymbolItem(id = "left", text = "←", name = "左箭头", aliases = emptyList(), category = "arrow"),
                    SymbolItem(id = "right", text = "→", name = "右箭头", aliases = emptyList(), category = "arrow"),
                ),
        )

    @Test
    fun chosenCategorySurvivesCloseAndReopenAndEmptyRecentIsSkipped() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val recentLabel = context.getString(R.string.ime_panel_recent)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val host = FakeHost()
        val dataSource = FakeDataSource(catalog)
        val panels = QuickContentPanels(context, host, scope, dataSource, FakeCallbacks())
        try {
            instrumentation.runOnMainSync {
                // First open with no recents skips Recent and lands on the first populated category.
                panels.openSymbols()
                val panel = host.current as? SymbolPanelView
                assertNotNull(panel)
                layoutPanel(panel!!)
                val firstOpenLabels = labelsOf(panel)
                assertTrue("first open shows first category: $firstOpenLabels", "正负号" in firstOpenLabels)
                assertFalse("arrow cells not yet shown: $firstOpenLabels", "左箭头" in firstOpenLabels)

                // Pick the second category, close, and reopen: the chosen category survives.
                clickLabel(panel, "箭头")
                assertTrue("switched to arrow: ${labelsOf(panel)}", "左箭头" in labelsOf(panel))
                assertTrue(panels.close())
                panels.openSymbols()
                layoutPanel(panel)
                val reopenedLabels = labelsOf(panel)
                assertTrue("chosen category survives reopen: $reopenedLabels", "左箭头" in reopenedLabels)
                assertFalse("did not reset to first category: $reopenedLabels", "正负号" in reopenedLabels)

                // Insert a symbol so Recent becomes non-empty, close, and reopen: chosen category still survives.
                clickLabel(panel, "左箭头")
                assertTrue("recent symbol recorded", dataSource.recents.contains("←"))
                assertTrue(panels.close())
                panels.openSymbols()
                layoutPanel(panel)
                val reopenedAfterInsertLabels = labelsOf(panel)
                assertTrue(
                    "chosen category survives reopen after insert: $reopenedAfterInsertLabels",
                    "左箭头" in reopenedAfterInsertLabels,
                )

                // Explicitly select an empty Recent tab, close, and reopen: empty Recent is skipped.
                dataSource.recents.clear()
                clickLabel(panel, recentLabel)
                assertTrue(panels.close())
                panels.openSymbols()
                layoutPanel(panel)
                val skippedRecentLabels = labelsOf(panel)
                assertTrue(
                    "empty Recent skipped on reopen: $skippedRecentLabels",
                    "正负号" in skippedRecentLabels,
                )
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun skippedRecentIsShownAgainOnceItHasSymbols() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val host = FakeHost()
        val panels =
            QuickContentPanels(instrumentation.targetContext, host, scope, FakeDataSource(catalog), FakeCallbacks())
        try {
            instrumentation.runOnMainSync {
                panels.openSymbols()
                val panel = host.current as SymbolPanelView
                layoutPanel(panel)
                clickLabel(panel, "正负号")
                assertTrue(panels.close())

                panels.openSymbols()
                layoutPanel(panel)
                val labels = labelsOf(panel)
                assertTrue("recent symbol shown: $labels", "±" in labels || "正负号" in labels)
                assertFalse("still on the first category: $labels", "乘号" in labels)
            }
        } finally {
            scope.cancel()
        }
    }

    private fun layoutPanel(panel: View) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)
        panel.measure(widthSpec, heightSpec)
        panel.layout(0, 0, 1080, 720)
    }

    private fun labelsOf(panel: SymbolPanelView): List<String> {
        val provider = panel.accessibilityNodeProvider
        val root = provider.createAccessibilityNodeInfo(View.NO_ID) ?: return emptyList()
        return buildList {
            for (index in 0 until root.childCount) {
                val node = provider.createAccessibilityNodeInfo(index) ?: continue
                node.contentDescription?.toString()?.let { add(it) }
            }
        }
    }

    private fun clickLabel(
        panel: SymbolPanelView,
        label: String,
    ) {
        val labels = labelsOf(panel)
        val index = labels.indexOf(label)
        assertTrue("expected '$label' in $labels", index >= 0)
        assertTrue(panel.accessibilityNodeProvider.performAction(index, AccessibilityNodeInfo.ACTION_CLICK, null))
    }

    private class FakeHost : QuickContentHost {
        var current: View? = null

        override fun show(panel: View) {
            current = panel
        }

        override fun hide() {
            current = null
        }

        override fun settle() = Unit

        override val isShowing: Boolean get() = current != null
    }

    private class FakeDataSource(
        private val catalog: SymbolCatalog,
    ) : QuickContentPanelDataSource {
        val recents = mutableListOf<String>()

        override suspend fun loadContent(): QuickContentPanelContent =
            QuickContentPanelContent(
                catalog = catalog,
                recentSymbols = recents.toList(),
                phrases = emptyList(),
                clipboard = emptyList(),
                clipboardEnabled = false,
            )

        override suspend fun recordRecentSymbol(text: String): List<String> {
            recents.remove(text)
            recents.add(0, text)
            return recents.toList()
        }

        override suspend fun deleteClipboardEntry(text: String) = Unit

        override suspend fun clearRecentSymbols() {
            recents.clear()
        }
    }

    private class FakeCallbacks : QuickContentPanels.Callbacks {
        override fun insert(text: String) = Unit

        override fun symbolPageInserted() = Unit

        override fun symbolPageAction(action: LayoutAction) = Unit

        override fun symbolPageLocked(): Boolean = false

        override fun repeatLastInput() = Unit

        override fun insertDateFormat(format: QuickInsertDateFormat) = Unit

        override fun deleteBackward() = Unit

        override fun openSettings() = Unit

        override fun openSettingsPage(target: SettingsTarget) = Unit

        override fun quickSettingsState(): QuickSettingsState = error("unused")

        override fun applyQuickSetting(change: QuickSettingChange) = Unit

        override fun openLayoutChooser() = Unit

        override fun quickInsertState(): QuickInsertState = error("unused")

        override fun edit(
            action: EditAction,
            extend: Boolean,
        ) = Unit

        override fun startSearch(kind: PanelSearchKind) = Unit

        override fun emojiMetadataVersion(): Int = 0
    }
}
