package app.songyan.ime.ime

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
        private val labels = listOf("q", "空格", "换行")

        override val itemCount: Int get() = labels.size

        override fun itemBounds(index: Int): Rect =
            if (index in emptyIndices) {
                Rect(index * 100, 0, (index + 1) * 100, 0)
            } else {
                Rect(index * 100, 0, (index + 1) * 100, 100)
            }

        override fun itemLabel(index: Int): String = labels[index]

        override fun itemEnabled(index: Int): Boolean = index !in disabledIndices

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
}
