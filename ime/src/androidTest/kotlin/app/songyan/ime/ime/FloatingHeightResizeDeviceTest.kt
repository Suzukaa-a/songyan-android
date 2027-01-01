package app.songyan.ime.ime

import android.content.Context
import android.view.View
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.songyan.ime.candidate.FloatingGeometry
import app.songyan.ime.candidate.FloatingPositions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

/**
 * Layout tests for [FloatingKeyboardContainer] bottom-anchored height resize: verifies that growing
 * keyboard height moves the floating card's top edge upward while keeping its bottom edge fixed,
 * clamps at top safe insets, commits updated geometry, and restores pre-resize vertical position on
 * cancellation.
 */
@RunWith(AndroidJUnit4::class)
class FloatingHeightResizeDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val density: Float = context.resources.displayMetrics.density

    private fun dp(value: Float): Int = (value * density).roundToInt()

    private fun layoutContainer(
        container: FloatingKeyboardContainer,
        widthDp: Float,
        heightDp: Float,
    ) {
        val w = dp(widthDp)
        val h = dp(heightDp)
        val widthSpec = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
        val heightSpec = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        repeat(2) {
            container.forceLayout()
            container.measure(widthSpec, heightSpec)
            container.layout(0, 0, w, h)
        }
    }

    private fun cardView(container: FloatingKeyboardContainer): View = container.panelContainer.parent as View

    @Test
    fun bottomAnchoredResizeKeepsBottomFixedAndCommitsUpdatedGeometry() {
        val keyboard = View(context)
        var committed: FloatingGeometry? = null
        val container =
            FloatingKeyboardContainer(context, keyboard).apply {
                onGeometryCommitted = { _, geometry -> committed = geometry }
                floating = true
                updateSafeInsets(0, dp(24f), 0, dp(16f))
                updateSavedPositions(
                    FloatingPositions(portrait = FloatingGeometry(xDp = 24f, yDp = 420f, widthDp = 340f)),
                )
            }
        keyboard.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(240f))
        layoutContainer(container, widthDp = 411f, heightDp = 891f)
        val card = cardView(container)
        val startTopPx = card.translationY
        val startBottomPx = card.translationY + card.height

        container.beginBottomAnchoredResize()
        keyboard.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(300f))
        layoutContainer(container, widthDp = 411f, heightDp = 891f)

        assertEquals(startBottomPx, card.translationY + card.height, density)
        assertEquals(startTopPx - dp(60f), card.translationY, density)

        container.commitBottomAnchoredResize()
        val saved = committed
        assertNotNull(saved)
        assertEquals(card.translationY / density, saved!!.yDp, 0.5f)
    }

    @Test
    fun bottomAnchoredResizeClampsAtTopSafeInsetAndCancelRestoresStartPosition() {
        val keyboard = View(context)
        val container =
            FloatingKeyboardContainer(context, keyboard).apply {
                floating = true
                updateSafeInsets(0, dp(48f), 0, dp(16f))
                updateSavedPositions(
                    FloatingPositions(portrait = FloatingGeometry(xDp = 24f, yDp = 68f, widthDp = 340f)),
                )
            }
        keyboard.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(240f))
        layoutContainer(container, widthDp = 411f, heightDp = 891f)
        val card = cardView(container)
        val startTopPx = card.translationY

        container.beginBottomAnchoredResize()
        keyboard.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(320f))
        layoutContainer(container, widthDp = 411f, heightDp = 891f)
        assertEquals(dp(48f).toFloat(), card.translationY, density)

        keyboard.layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(240f))
        container.cancelBottomAnchoredResize()
        layoutContainer(container, widthDp = 411f, heightDp = 891f)
        assertEquals(startTopPx, card.translationY, density)
    }
}
