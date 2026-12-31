package app.songyan.ime.ime

import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.songyan.ime.ime.panels.PhraseClipboardPanelView
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/** The clipboard page of the quick-content panel, entered from the idle toolbar. */
@RunWith(AndroidJUnit4::class)
class ClipboardPanelDeviceTest {
    @Test
    fun turningClipboardHistoryOnStaysInTheKeyboard() =
        withHost { host ->
            host.start()
            host.tapToolbar(host.string(R.string.ime_panel_clipboard))
            val panel = PhraseClipboardPanelView::class.java
            host.awaitIdle()
            val before = host.labelsOf(panel)
            assertTrue(before.toString(), host.string(R.string.ime_panel_clipboard_enable) in before)
            host.tap(host.string(R.string.ime_panel_clipboard_enable), panel)
            host.awaitIdle()
            assertTrue(host.clipboardEnabled)
            assertEquals("settings were not opened", 0, host.settingsOpened)
            assertTrue("the panel stays open", host.backOwned)
            val labels = host.labelsOf(panel)
            assertTrue(labels.toString(), host.string(R.string.ime_panel_open_settings) in labels)
            assertFalse(host.string(R.string.ime_panel_clipboard_enable) in labels)
        }

    @Test
    fun aClipboardEntryHasASeparateAccessibilityDeleteNodeThatDoesNotPasteIt() =
        withHost { host ->
            host.clipboardEnabled = true
            host.clipboardEntries = listOf("first clip", "second clip")
            host.start()
            host.tapToolbar(host.string(R.string.ime_panel_clipboard))
            val type = PhraseClipboardPanelView::class.java
            val labels = host.labelsOf(type)
            val index = labels.indexOf("first clip")
            assertTrue(index >= 0)
            val deleteIndex = index + 1
            assertEquals(host.string(R.string.ime_delete), labels[deleteIndex])
            host.main {
                val provider = host.find(type).accessibilityNodeProvider
                val pasteNode = provider.createAccessibilityNodeInfo(index)!!
                val redundantAction = pasteNode.actionList.firstOrNull { it.label == host.string(R.string.ime_delete) }
                assertTrue(
                    "paste node should not duplicate the delete node as a custom action",
                    redundantAction == null,
                )
                assertTrue(provider.performAction(deleteIndex, AccessibilityNodeInfo.ACTION_CLICK, null))
            }
            host.awaitIdle()
            assertEquals(listOf("second clip"), host.clipboardEntries)
            assertFalse("first clip" in host.labelsOf(type))
            assertEquals("", host.text())
        }

    @Test
    fun accessibilityClickAfterTouchDeletionPastesTheNextEntryInsteadOfDeletingIt() =
        withHost { host ->
            host.clipboardEnabled = true
            host.clipboardEntries = listOf("first clip", "second clip")
            host.start()
            host.tapToolbar(host.string(R.string.ime_panel_clipboard))
            val type = PhraseClipboardPanelView::class.java
            val labels = host.labelsOf(type)
            val index = labels.indexOf("first clip")
            assertTrue(index >= 0)
            val deleteIndex = index + 1
            assertEquals(host.string(R.string.ime_delete), labels[deleteIndex])
            host.main {
                val panel = host.find(type)
                val bounds = Rect()
                panel.accessibilityNodeProvider.createAccessibilityNodeInfo(deleteIndex)!!.getBoundsInParent(bounds)
                dispatchTap(panel, bounds.exactCenterX(), bounds.exactCenterY())
            }
            host.awaitIdle()
            assertEquals(listOf("second clip"), host.clipboardEntries)
            host.tap("second clip", type)
            assertEquals("second clip", host.text())
            assertEquals(listOf("second clip"), host.clipboardEntries)
        }

    @Test
    fun trimmingMemoryReleasesTheRowsOfAClosedPanelAndReopeningLoadsThemAgain() =
        withHost { host ->
            host.clipboardEnabled = true
            host.clipboardEntries = listOf("first clip", "second clip")
            host.start()
            val type = PhraseClipboardPanelView::class.java
            host.tapToolbar(host.string(R.string.ime_panel_clipboard))
            assertTrue(host.await { "first clip" in host.labelsOf(type) })
            val panel = host.main2 { host.find(type) }
            assertTrue("the held view shows the rows", "first clip" in host.main2 { labels(panel) })

            // The open panel keeps what it shows, so a trim does not take the rows from under the user.
            host.main { host.controller.trimMemory() }
            host.awaitIdle()
            assertTrue("the open panel keeps its rows", "first clip" in host.labelsOf(type))
            host.tap("first clip", type)
            host.assertText("first clip")
            host.awaitIdle()
            assertFalse("inserting an entry closes the panel", host.backOwned)
            assertTrue("the panel leaves the window", host.await { host.main2 { host.findOrNull(type) == null } })

            // The view outlives the close: once trimmed while hidden it must hold no rows of its own,
            // however it was closed (the title's close button leaves the panel through the host).
            host.tapToolbar(host.string(R.string.ime_panel_clipboard))
            assertTrue(host.await { "second clip" in host.labelsOf(type) })
            host.tap(host.string(R.string.ime_panel_close), type)
            assertTrue("the panel leaves the window", host.await { host.main2 { host.findOrNull(type) == null } })
            host.awaitIdle()
            assertFalse("the close button closes the panel", host.backOwned)
            host.main { host.controller.trimMemory() }
            host.awaitIdle()
            val kept = host.main2 { labels(panel) }
            assertTrue("the closed panel view still answers", kept.isNotEmpty())
            assertFalse("a trimmed closed panel keeps no rows: $kept", "first clip" in kept || "second clip" in kept)

            // Opening it again loads the rows from the store, and they still insert.
            host.tapToolbar(host.string(R.string.ime_panel_clipboard))
            assertTrue(host.await { "second clip" in host.labelsOf(type) })
            host.tap("second clip", type)
            host.assertText("first clipsecond clip")
        }

    @Test
    fun pasteCardNearEdgeInsertsAndSeparatedDeleteButtonSupportsUndoAtPriorIndex() =
        withHost { host ->
            host.clipboardEnabled = true
            host.clipboardEntries = listOf("first clip", "second clip", "third clip")
            host.start()
            val type = PhraseClipboardPanelView::class.java
            host.tapToolbar(host.string(R.string.ime_panel_clipboard))
            assertTrue(host.await { "second clip" in host.labelsOf(type) })

            val labels = host.labelsOf(type)
            val secondIndex = labels.indexOf("second clip")
            assertTrue(secondIndex >= 0)
            val deleteIndex = secondIndex + 1
            assertEquals(host.string(R.string.ime_delete), labels[deleteIndex])

            // Tap in the gap between the paste card and the 48dp delete button: neither pastes nor deletes.
            host.main {
                val panel = host.find(type)
                val provider = panel.accessibilityNodeProvider
                val pasteBounds = Rect()
                val deleteBounds = Rect()
                provider.createAccessibilityNodeInfo(secondIndex)!!.getBoundsInParent(pasteBounds)
                provider.createAccessibilityNodeInfo(deleteIndex)!!.getBoundsInParent(deleteBounds)
                assertTrue("gap must separate paste and delete", deleteBounds.left > pasteBounds.right)
                val gapX = (pasteBounds.right + deleteBounds.left) / 2f
                dispatchTap(panel, gapX, pasteBounds.exactCenterY())
            }
            host.awaitIdle()
            assertEquals(listOf("first clip", "second clip", "third clip"), host.clipboardEntries)
            assertEquals("", host.text())

            // Tap inside the separated 48dp delete button container.
            host.main {
                val panel = host.find(type)
                val provider = panel.accessibilityNodeProvider
                val deleteBounds = Rect()
                provider.createAccessibilityNodeInfo(deleteIndex)!!.getBoundsInParent(deleteBounds)
                dispatchTap(panel, deleteBounds.exactCenterX(), deleteBounds.exactCenterY())
            }
            host.awaitIdle()
            assertEquals(listOf("first clip", "third clip"), host.clipboardEntries)
            assertEquals("", host.text())
            val undoLabels = host.labelsOf(type)
            val undoIndex = undoLabels.indexOf(host.string(R.string.ime_panel_clipboard_undo))
            assertTrue("undo action should be shown after deleting a clip", undoIndex >= 0)
            host.main {
                val undoNode = host.find(type).accessibilityNodeProvider.createAccessibilityNodeInfo(undoIndex)!!
                assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, undoNode.liveRegion)
            }

            // Tapping Undo restores the deleted clip at its original position in time.
            host.tap(host.string(R.string.ime_panel_clipboard_undo), type)
            assertEquals(listOf("first clip", "second clip", "third clip"), host.clipboardEntries)
            assertFalse(host.string(R.string.ime_panel_clipboard_undo) in host.labelsOf(type))

            // If a new clip arrives between delete and undo, Undo restores the clip by time order.
            val secondDeleteAfterUndo = host.labelsOf(type).indexOf("second clip") + 1
            host.main {
                val provider = host.find(type).accessibilityNodeProvider
                assertTrue(provider.performAction(secondDeleteAfterUndo, AccessibilityNodeInfo.ACTION_CLICK, null))
            }
            host.awaitIdle()
            assertEquals(listOf("first clip", "third clip"), host.clipboardEntries)
            host.clipboardEntries = listOf("newest clip") + host.clipboardEntries
            host.tap(host.string(R.string.ime_panel_clipboard_undo), type)
            assertEquals(listOf("newest clip", "first clip", "second clip", "third clip"), host.clipboardEntries)
            assertFalse(host.string(R.string.ime_panel_clipboard_undo) in host.labelsOf(type))

            // Tapping near the right edge of the paste card inserts the clip and never deletes it.
            val firstIndex = host.labelsOf(type).indexOf("first clip")
            assertTrue(firstIndex >= 0)
            host.main {
                val panel = host.find(type)
                val pasteBounds = Rect()
                panel.accessibilityNodeProvider.createAccessibilityNodeInfo(firstIndex)!!.getBoundsInParent(pasteBounds)
                dispatchTap(panel, pasteBounds.right - 2f, pasteBounds.exactCenterY())
            }
            host.awaitIdle()
            assertEquals("first clip", host.text())
            assertEquals(listOf("newest clip", "first clip", "second clip", "third clip"), host.clipboardEntries)
        }

    @Test
    fun consecutiveDeletesKeepUndoForEachEntryAndRailSwitchDismissesUndo() =
        withHost { host ->
            host.clipboardEnabled = true
            host.clipboardEntries = listOf("alpha", "beta", "gamma")
            host.start()
            val type = PhraseClipboardPanelView::class.java
            host.tapToolbar(host.string(R.string.ime_panel_clipboard))
            assertTrue(host.await { "beta" in host.labelsOf(type) })

            // Delete "beta" (index 1) then "alpha" (index 0) within the undo window.
            val betaDeleteIndex = host.labelsOf(type).indexOf("beta") + 1
            host.main {
                val provider = host.find(type).accessibilityNodeProvider
                assertTrue(provider.performAction(betaDeleteIndex, AccessibilityNodeInfo.ACTION_CLICK, null))
            }
            host.awaitIdle()
            assertEquals(listOf("alpha", "gamma"), host.clipboardEntries)
            assertEquals("", host.text())
            assertTrue(host.string(R.string.ime_panel_clipboard_undo) in host.labelsOf(type))

            val alphaDeleteIndex = host.labelsOf(type).indexOf("alpha") + 1
            host.main {
                val provider = host.find(type).accessibilityNodeProvider
                assertTrue(provider.performAction(alphaDeleteIndex, AccessibilityNodeInfo.ACTION_CLICK, null))
            }
            host.awaitIdle()
            assertEquals(listOf("gamma"), host.clipboardEntries)
            assertEquals("", host.text())
            assertTrue(host.string(R.string.ime_panel_clipboard_undo) in host.labelsOf(type))

            // First Undo restores "alpha" and keeps the Undo bar for "beta".
            host.tap(host.string(R.string.ime_panel_clipboard_undo), type)
            assertEquals(listOf("alpha", "gamma"), host.clipboardEntries)
            assertTrue(host.string(R.string.ime_panel_clipboard_undo) in host.labelsOf(type))

            // Second Undo restores "beta" at its original index and dismisses the Undo bar.
            host.tap(host.string(R.string.ime_panel_clipboard_undo), type)
            assertEquals(listOf("alpha", "beta", "gamma"), host.clipboardEntries)
            assertFalse(host.string(R.string.ime_panel_clipboard_undo) in host.labelsOf(type))

            // Switching rail sections dismisses an active Undo bar.
            val firstDeleteIndex = host.labelsOf(type).indexOf("alpha") + 1
            host.main {
                val provider = host.find(type).accessibilityNodeProvider
                assertTrue(provider.performAction(firstDeleteIndex, AccessibilityNodeInfo.ACTION_CLICK, null))
            }
            host.awaitIdle()
            assertTrue(host.string(R.string.ime_panel_clipboard_undo) in host.labelsOf(type))
            host.tap(host.string(R.string.ime_panel_phrases), type)
            host.tap(host.string(R.string.ime_panel_clipboard), type)
            assertFalse(host.string(R.string.ime_panel_clipboard_undo) in host.labelsOf(type))
        }

    @Test
    fun usingLastUndoClampsScrollOffsetWhenListScrolledToEnd() =
        withHost { host ->
            host.clipboardEnabled = true
            host.clipboardEntries = (1..12).map { "clip $it" }
            host.start()
            val type = PhraseClipboardPanelView::class.java
            host.tapToolbar(host.string(R.string.ime_panel_clipboard))
            assertTrue(host.await { "clip 1" in host.labelsOf(type) })

            val firstDeleteIndex = host.labelsOf(type).indexOf("clip 1") + 1
            host.main {
                val provider = host.find(type).accessibilityNodeProvider
                assertTrue(provider.performAction(firstDeleteIndex, AccessibilityNodeInfo.ACTION_CLICK, null))
            }
            host.awaitIdle()
            assertTrue(host.string(R.string.ime_panel_clipboard_undo) in host.labelsOf(type))

            // Drag the list to the end while the 48 dp undo bar is showing.
            host.main {
                val panel = host.find(type)
                val x = panel.width * 0.6f
                repeat(4) { dispatchDrag(panel, x, panel.height * 0.7f, panel.height * 0.2f) }
            }
            host.awaitIdle()

            // Using the last undo removes the 48 dp bar; the scroll offset must clamp immediately so no blank gap remains.
            val undoIndex = host.labelsOf(type).indexOf(host.string(R.string.ime_panel_clipboard_undo))
            val lastIndex = host.labelsOf(type).indexOf("clip 12")
            assertTrue(undoIndex >= 0 && lastIndex >= 0)
            host.main {
                val panel = host.find(type)
                val provider = panel.accessibilityNodeProvider
                assertTrue(provider.performAction(undoIndex, AccessibilityNodeInfo.ACTION_CLICK, null))
                val bounds = Rect()
                provider.createAccessibilityNodeInfo(lastIndex)!!.getBoundsInParent(bounds)
                assertTrue(
                    "last row should sit flush with the panel bottom (${bounds.bottom} vs ${panel.height})",
                    bounds.bottom >= panel.height - 2,
                )
            }
            host.awaitIdle()
            assertEquals((1..12).map { "clip $it" }, host.clipboardEntries)
        }

    @Test
    fun accessibilityFocusScrollsLowerHalfClipboardRowIntoView() =
        withHost { host ->
            host.clipboardEnabled = true
            host.clipboardEntries = (1..12).map { "clip $it" }
            host.start()
            val type = PhraseClipboardPanelView::class.java
            host.tapToolbar(host.string(R.string.ime_panel_clipboard))
            assertTrue(host.await { "clip 1" in host.labelsOf(type) })

            val labels = host.labelsOf(type)
            val targetPasteIndex = labels.indexOf("clip 11")
            val targetDeleteIndex = targetPasteIndex + 1
            assertTrue("found lower-half clip node", targetPasteIndex >= 0)
            assertEquals(host.string(R.string.ime_delete), labels[targetDeleteIndex])

            host.main {
                val panel = host.find(type)
                val provider = panel.accessibilityNodeProvider
                val pasteBefore = Rect()
                val pasteNodeBefore = provider.createAccessibilityNodeInfo(targetPasteIndex)!!
                pasteNodeBefore.getBoundsInParent(pasteBefore)
                assertTrue("lower-half paste card starts off-screen: $pasteBefore", pasteBefore.isEmpty)
                assertFalse("lower-half paste card starts invisible to user", pasteNodeBefore.isVisibleToUser)

                assertTrue(
                    provider.performAction(
                        targetPasteIndex,
                        AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
                        null,
                    ),
                )
                val pasteAfter = Rect()
                val pasteNodeAfter = provider.createAccessibilityNodeInfo(targetPasteIndex)!!
                pasteNodeAfter.getBoundsInParent(pasteAfter)
                assertFalse("focused lower-half paste card has non-empty bounds: $pasteAfter", pasteAfter.isEmpty)
                assertTrue("focused lower-half paste card is visible to user", pasteNodeAfter.isVisibleToUser)

                val lastDeleteIndex = labels.indexOf("clip 12") + 1
                val lastDeleteBefore = Rect()
                provider.createAccessibilityNodeInfo(lastDeleteIndex)!!.getBoundsInParent(lastDeleteBefore)
                assertTrue("last row delete button starts off-screen: $lastDeleteBefore", lastDeleteBefore.isEmpty)
                assertTrue(
                    provider.performAction(
                        lastDeleteIndex,
                        AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
                        null,
                    ),
                )
                val lastDeleteAfter = Rect()
                val lastDeleteNodeAfter = provider.createAccessibilityNodeInfo(lastDeleteIndex)!!
                lastDeleteNodeAfter.getBoundsInParent(lastDeleteAfter)
                assertFalse(
                    "focused lower-half delete button has non-empty bounds: $lastDeleteAfter",
                    lastDeleteAfter.isEmpty,
                )
                assertTrue("focused lower-half delete button is visible to user", lastDeleteNodeAfter.isVisibleToUser)
            }
        }

    private fun dispatchDrag(
        view: View,
        x: Float,
        fromY: Float,
        toY: Float,
    ) {
        val down = SystemClock.uptimeMillis()
        val steps = 8
        val downEvent = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, fromY, 0)
        view.dispatchTouchEvent(downEvent)
        downEvent.recycle()
        for (step in 1..steps) {
            val y = fromY + (toY - fromY) * (step.toFloat() / steps)
            val moveEvent = MotionEvent.obtain(down, down + step * 16L, MotionEvent.ACTION_MOVE, x, y, 0)
            view.dispatchTouchEvent(moveEvent)
            moveEvent.recycle()
        }
        val upEvent = MotionEvent.obtain(down, down + (steps + 1) * 16L, MotionEvent.ACTION_UP, x, toY, 0)
        view.dispatchTouchEvent(upEvent)
        upEvent.recycle()
    }

    private fun dispatchTap(
        view: View,
        x: Float,
        y: Float,
    ) {
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, time, action, x, y, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    /**
     * The accessibility labels of a panel view, also after it left the window: the provider reads the
     * view's own rows, which a kept reference must no longer hold after the panel was trimmed.
     */
    private fun labels(view: View): List<String> {
        val provider = view.accessibilityNodeProvider
        val result = ArrayList<String>()
        var id = 0
        while (true) {
            val node = provider.createAccessibilityNodeInfo(id) ?: break
            result += (node.contentDescription ?: node.text ?: "").toString()
            id++
        }
        return result
    }

    private fun <T> withHost(block: (FeatureHost) -> T): T {
        val host = FeatureHost(engine.backend())
        try {
            return block(host)
        } finally {
            host.close()
            kotlinx.coroutines.runBlocking { host.backend.shutdown() }
        }
    }

    companion object {
        private lateinit var engine: DeployedEngine

        @BeforeClass
        @JvmStatic
        fun deploy() {
            engine = DeployedEngine("clipboard-panel", english = false)
        }

        @AfterClass
        @JvmStatic
        fun cleanUp() {
            engine.delete()
        }
    }
}
