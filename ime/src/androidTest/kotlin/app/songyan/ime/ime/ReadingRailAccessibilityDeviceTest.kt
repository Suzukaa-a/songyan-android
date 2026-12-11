package app.songyan.ime.ime

import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.songyan.ime.layout.LayoutActionKind
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The nine-key rail shows four of its engine-backed choices. Touch scrolls it by dragging, but a
 * screen reader cannot drag, so the surface has to expose the same one-slot step as an accessibility
 * scroll action and report the choices the window then holds.
 *
 * The real full-pinyin engine proves more than four choices for `54264`, so scrolling forward
 * reveals hidden readings and scrolling back restores the initial four-slot window.
 */
@RunWith(AndroidJUnit4::class)
class ReadingRailAccessibilityDeviceTest {
    private fun withHost(block: (FeatureHost) -> Unit) {
        val host = FeatureHost(engine.backend(), "phone9")
        try {
            block(host)
        } finally {
            host.close()
            runBlocking { host.backend.shutdown() }
        }
    }

    /** Types [digits] on the digit keys by what they do, not by the face the language gives them. */
    private fun typeDigits(
        host: FeatureHost,
        digits: String,
    ) {
        for (digit in digits) host.tapAction(LayoutActionKind.CODE, digit.toString())
    }

    /** The labels the rail slots currently draw, as accessibility reads them. */
    private fun FeatureHost.railWindow(): List<String> {
        val indices = main2 { find(KeyboardView::class.java).railIndices.sorted() }
        val labels = labelsOf(KeyboardView::class.java)
        return indices.map { labels.getOrElse(it) { "" } }.filter { it.isNotBlank() }
    }

    /** Waits until the four-slot rail has filled with its initial window. */
    private fun FeatureHost.awaitInitialWindow(): Boolean = await { railWindow().size == T9RailPolicy.VISIBLE_SLOTS }

    /** The scroll actions the keyboard surface itself offers assistive technology. */
    private fun FeatureHost.surfaceScrollActions(): List<Int> =
        main2 {
            val view = find(KeyboardView::class.java)
            val node = view.accessibilityNodeProvider.createAccessibilityNodeInfo(View.NO_ID)
            requireNotNull(node) { "no keyboard accessibility node" }
            node.actionList.map { it.id }
        }

    /** Performs one action on the keyboard surface the way a screen reader does. */
    private fun FeatureHost.scrollRail(action: Int): Boolean =
        main2 {
            val view = find(KeyboardView::class.java)
            view.accessibilityNodeProvider.performAction(View.NO_ID, action, null)
        }

    @Test
    fun theRailOffersAccessibilityScrollingOnlyWhileAnotherChoiceIsHidden() =
        withHost { host ->
            host.start()
            typeDigits(host, "54264")
            assertTrue("initial 4-slot window: ${host.railWindow()}", host.awaitInitialWindow())
            val initialWindow = host.railWindow()
            val first = host.surfaceScrollActions()
            assertTrue(
                "the rail can scroll to its hidden choices: $first (window=$initialWindow)",
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in first,
            )
            assertFalse(
                "nothing is hidden before the first window: $first",
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in first,
            )
            assertTrue(
                "a screen reader scrolls the rail forward",
                host.scrollRail(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD),
            )
            assertTrue(
                "scrolled window shifted forward: ${host.railWindow()}",
                host.await {
                    val w = host.railWindow()
                    w.size == T9RailPolicy.VISIBLE_SLOTS && w != initialWindow && w.dropLast(1) == initialWindow.drop(1)
                },
            )
            val revealed = host.surfaceScrollActions()
            assertTrue(
                "the window can scroll back to the first choices: $revealed",
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in revealed,
            )
            assertTrue(
                "a screen reader scrolls the rail back",
                host.scrollRail(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD),
            )
            assertTrue(
                "first window again: ${host.railWindow()}",
                host.await { host.railWindow() == initialWindow },
            )
            assertFalse(
                "the first window has nothing before it",
                host.scrollRail(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD),
            )
        }

    @Test
    fun aRevealedReadingIsSelectableAndCommitsItsFirstWord() =
        withHost { host ->
            host.start()
            typeDigits(host, "54264")
            assertTrue("initial window: ${host.railWindow()}", host.awaitInitialWindow())
            val initialWindow = host.railWindow()
            assertTrue(
                "reveal the hidden reading",
                host.scrollRail(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD),
            )
            assertTrue(
                "revealed window: ${host.railWindow()}",
                host.await {
                    val w = host.railWindow()
                    w.size == T9RailPolicy.VISIBLE_SLOTS && w != initialWindow
                },
            )
            val newlyRevealed = host.railWindow().last()
            host.tap(newlyRevealed)
            host.awaitIdle()
            val topCandidate = host.barLabels().firstOrNull()
            assertTrue(
                "selecting $newlyRevealed yields a candidate: ${host.barLabels()}",
                !topCandidate.isNullOrEmpty(),
            )
            host.tapControl(ControlKey.SPACE)
            assertTrue(
                "committing $newlyRevealed inserts $topCandidate: ${host.text()}",
                host.await { host.text().startsWith(topCandidate!!) },
            )
        }

    companion object {
        private lateinit var engine: DeployedEngine

        @BeforeClass
        @JvmStatic
        fun deploy() {
            engine = DeployedEngine("reading-rail-a11y", english = false)
        }

        @AfterClass
        @JvmStatic
        fun cleanUp() {
            engine.delete()
        }
    }
}
