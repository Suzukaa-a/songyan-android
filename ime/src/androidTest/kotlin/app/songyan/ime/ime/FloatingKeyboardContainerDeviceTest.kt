package app.songyan.ime.ime

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.candidate.FloatingPositions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class FloatingKeyboardContainerDeviceTest {
    @Test
    fun cardStaysOnScreenInRtlLayout() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val density = context.resources.displayMetrics.density
        val displayWidthDp = 411f
        val displayHeightDp = 891f
        val leftInsetDp = 16f
        val rightInsetDp = 16f
        lateinit var container: FloatingKeyboardContainer

        instrumentation.runOnMainSync {
            val keyboardStub =
                View(context).apply {
                    minimumHeight = (220f * density).roundToInt()
                }
            container = FloatingKeyboardContainer(context, keyboardStub)
            container.layoutDirection = View.LAYOUT_DIRECTION_RTL
            container.updateSafeInsets(
                leftPx = (leftInsetDp * density).roundToInt(),
                topPx = (24f * density).roundToInt(),
                rightPx = (rightInsetDp * density).roundToInt(),
                bottomPx = (48f * density).roundToInt(),
            )
            container.updateSavedPositions(FloatingPositions())
            container.floating = true

            val wPx = (displayWidthDp * density).roundToInt()
            val hPx = (displayHeightDp * density).roundToInt()
            repeat(2) {
                container.forceLayout()
                container.measure(
                    View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY),
                )
                container.layout(0, 0, wPx, hPx)
            }
        }

        val cardParams = container.card.layoutParams as FrameLayout.LayoutParams
        assertEquals(Gravity.TOP or Gravity.LEFT, cardParams.gravity)
        assertEquals(0, container.card.left)

        val visualLeft = container.card.left + container.card.translationX
        val visualRight = container.card.right + container.card.translationX
        val leftInsetPx = leftInsetDp * density
        val rightInsetPx = rightInsetDp * density
        assertTrue("card left $visualLeft should be >= $leftInsetPx", visualLeft >= leftInsetPx - 1f)
        assertTrue(
            "card right $visualRight should be <= ${container.width - rightInsetPx}",
            visualRight <= container.width - rightInsetPx + 1f,
        )
    }
}
