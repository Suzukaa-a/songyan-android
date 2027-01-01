package app.songyan.ime.ime

import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.candidate.FloatingGeometry
import app.songyan.ime.candidate.FloatingKeyboardPolicy
import app.songyan.ime.candidate.FloatingPositions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class FloatingKeyboardContainerDeviceTest {
    private fun createAndLayout(
        layoutDirection: Int,
        displayWidthDp: Float = 411f,
        displayHeightDp: Float = 891f,
        bottomInsetDp: Float = 48f,
        savedPositions: FloatingPositions = FloatingPositions(),
    ): FloatingKeyboardContainer {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val density = context.resources.displayMetrics.density
        lateinit var container: FloatingKeyboardContainer
        instrumentation.runOnMainSync {
            val keyboardStub =
                View(context).apply {
                    minimumHeight = (220f * density).roundToInt()
                }
            container = FloatingKeyboardContainer(context, keyboardStub)
            container.layoutDirection = layoutDirection
            container.updateSafeInsets(
                leftPx = (16f * density).roundToInt(),
                topPx = (24f * density).roundToInt(),
                rightPx = (16f * density).roundToInt(),
                bottomPx = (bottomInsetDp * density).roundToInt(),
            )
            container.updateSavedPositions(savedPositions)
            container.floating = true

            val wPx = (displayWidthDp * density).roundToInt()
            val hPx = (displayHeightDp * density).roundToInt()
            container.measure(
                View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY),
            )
            container.layout(0, 0, wPx, hPx)
            // Re-measure/layout once after restoreForOrientation updates card width.
            container.measure(
                View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY),
            )
            container.layout(0, 0, wPx, hPx)
        }
        return container
    }

    @Test
    fun cardUsesPhysicalLeftGravityAndStaysInsideHorizontalSafeBoundsInRtl() {
        val container = createAndLayout(View.LAYOUT_DIRECTION_RTL)
        val density = container.resources.displayMetrics.density
        val cardParams = container.card.layoutParams as FrameLayout.LayoutParams
        assertEquals(Gravity.TOP or Gravity.LEFT, cardParams.gravity)
        assertEquals(0, container.card.left)

        val visualLeft = container.card.left + container.card.translationX
        val visualRight = container.card.right + container.card.translationX
        val leftInsetPx = 16f * density
        val rightInsetPx = 16f * density
        assertTrue("card left $visualLeft should be >= $leftInsetPx", visualLeft >= leftInsetPx - 1f)
        assertTrue(
            "card right $visualRight should be <= ${container.width - rightInsetPx}",
            visualRight <= container.width - rightInsetPx + 1f,
        )
    }

    @Test
    fun handleStripUses48dpTargetsWithZeroOverlapInLtrAndRtl() {
        for (dir in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val container =
                createAndLayout(
                    layoutDirection = dir,
                    savedPositions =
                        FloatingPositions(
                            portrait =
                                FloatingGeometry(
                                    xDp = 40f,
                                    yDp = 300f,
                                    widthDp = FloatingKeyboardPolicy.MIN_WIDTH_DP,
                                ),
                        ),
                )
            val density = container.resources.displayMetrics.density
            val minTargetPx = (48f * density).roundToInt()

            assertEquals(LinearLayout.HORIZONTAL, container.handleStrip.orientation)
            assertTrue(container.handleStrip.height >= minTargetPx)
            assertTrue(container.dockButton.width >= minTargetPx)
            assertTrue(container.dockButton.height >= minTargetPx)
            assertTrue(container.resizeGrip.width >= minTargetPx)
            assertTrue(container.resizeGrip.height >= minTargetPx)
            assertTrue(container.dragGrip.height >= minTargetPx)
            assertTrue(container.dragGrip.width >= (184f * density).roundToInt() - 1)

            if (dir == View.LAYOUT_DIRECTION_LTR) {
                assertTrue(container.dragGrip.right <= container.dockButton.left)
                assertTrue(container.dockButton.right <= container.resizeGrip.left)
            } else {
                assertTrue(container.resizeGrip.right <= container.dockButton.left)
                assertTrue(container.dockButton.right <= container.dragGrip.left)
            }
        }
    }

    @Test
    fun draggingResizeGripOutwardInRtlWidensCardWithRightEdgeAnchored() {
        val startGeom = FloatingGeometry(xDp = 70f, yDp = 300f, widthDp = 300f)
        val container =
            createAndLayout(
                layoutDirection = View.LAYOUT_DIRECTION_RTL,
                savedPositions = FloatingPositions(portrait = startGeom),
            )
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val density = container.resources.displayMetrics.density
        val touchSlop = ViewConfiguration.get(container.context).scaledTouchSlop.toFloat()

        val initialRight = container.card.translationX + container.card.layoutParams.width
        val dragPx = -(40f * density + touchSlop)

        instrumentation.runOnMainSync {
            val downTime = SystemClock.uptimeMillis()
            val startX = 200f
            val startY = 400f
            container.resizeGrip.dispatchTouchEvent(
                MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, startY, 0),
            )
            container.resizeGrip.dispatchTouchEvent(
                MotionEvent.obtain(downTime, downTime + 16, MotionEvent.ACTION_MOVE, startX + dragPx, startY, 0),
            )
            container.resizeGrip.dispatchTouchEvent(
                MotionEvent.obtain(downTime, downTime + 32, MotionEvent.ACTION_UP, startX + dragPx, startY, 0),
            )
        }

        val newWidth = container.card.layoutParams.width
        val newRight = container.card.translationX + newWidth
        assertTrue("expected card to widen in RTL, newWidth=$newWidth", newWidth > (300f * density).roundToInt())
        assertEquals(initialRight, newRight, density)
    }

    @Test
    fun draggingDownTriggersDockAboveBottomInsetAndPreservesAccessibilityActions() {
        val bottomInsetDp = 48f
        val container = createAndLayout(View.LAYOUT_DIRECTION_RTL, bottomInsetDp = bottomInsetDp)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val density = container.resources.displayMetrics.density

        // Verify snapPreview aligns with the interior proximity zone above bottomInsetDp.
        val snapParams = container.snapPreview.layoutParams as FrameLayout.LayoutParams
        assertEquals((FloatingKeyboardPolicy.SNAP_DOCK_ZONE_DP * density).roundToInt(), snapParams.height)
        assertEquals((bottomInsetDp * density).roundToInt(), snapParams.bottomMargin)

        // Verify TalkBack accessibility actions are preserved.
        assertTrue(ViewCompat.getAccessibilityDelegate(container.dragGrip) != null)
        assertTrue(ViewCompat.getAccessibilityDelegate(container.resizeGrip) != null)

        var docked = false
        container.onDockRequested = { docked = true }

        // Drag downward 16dp from default (32dp above lowest -> 16dp above lowest, inside 20dp band).
        val dragDownPx = 16f * density
        instrumentation.runOnMainSync {
            val downTime = SystemClock.uptimeMillis()
            val startX = 200f
            val startY = 400f
            container.dragGrip.dispatchTouchEvent(
                MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, startY, 0),
            )
            container.dragGrip.dispatchTouchEvent(
                MotionEvent.obtain(downTime, downTime + 16, MotionEvent.ACTION_MOVE, startX, startY + dragDownPx, 0),
            )
            assertFalse("should not dock before release", docked)
            container.dragGrip.dispatchTouchEvent(
                MotionEvent.obtain(downTime, downTime + 32, MotionEvent.ACTION_UP, startX, startY + dragDownPx, 0),
            )
        }
        assertTrue("expected release inside safe-area dock band to invoke onDockRequested", docked)
    }
}
