package app.songyan.ime.ime.panels

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhraseClipboardPanelDrawingTest {
    @Test
    fun aPressedTabKeepsItsLabel() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val panel = laidOutPanel()
            panel.update(phrases = listOf("短语"), clipboard = listOf("剪贴"), clipboardEnabled = true)
            val tab = clipboardTab(panel)
            val idle = tabPixels(panel)
            val now = SystemClock.uptimeMillis()
            val down =
                MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, tab.exactCenterX(), tab.exactCenterY(), 0)
            panel.dispatchTouchEvent(down)
            down.recycle()
            val pressed = tabPixels(panel)

            assertNotEquals("the press must show", idle.toList(), pressed.toList())
            val colors = pressed.toSet().size
            assertTrue("the label must stay visible under the press, got $colors colors", colors > 1)
        }
    }

    @Test
    fun aPanelStillLoadingDoesNotSayItIsEmpty() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val panel = laidOutPanel()
            panel.openSection(clipboard = true)
            assertEquals("only the close button", 1, itemCount(panel))

            panel.update(phrases = emptyList(), clipboard = emptyList(), clipboardEnabled = true)
            assertEquals("close, the empty state's button and three tabs", 5, itemCount(panel))
        }
    }

    private fun laidOutPanel(): PhraseClipboardPanelView =
        PhraseClipboardPanelView(InstrumentationRegistry.getInstrumentation().targetContext).apply {
            measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, 1080, 720)
        }

    private fun itemCount(panel: PhraseClipboardPanelView): Int =
        requireNotNull(panel.accessibilityNodeProvider.createAccessibilityNodeInfo(View.NO_ID)).childCount

    /** Item 0 is the close button; the rail follows, and its second tab is the clipboard. */
    private fun clipboardTab(panel: PhraseClipboardPanelView): Rect =
        Rect().also {
            requireNotNull(
                panel.accessibilityNodeProvider.createAccessibilityNodeInfo(2),
            ).getBoundsInParent(it)
        }

    /** The middle of the clipboard tab, inside the pressed layer's edges. */
    private fun tabPixels(panel: PhraseClipboardPanelView): IntArray {
        val bitmap = Bitmap.createBitmap(panel.width, panel.height, Bitmap.Config.ARGB_8888)
        panel.draw(Canvas(bitmap))
        val box = clipboardTab(panel)
        box.inset(box.width() / 5, box.height() / 5)
        return IntArray(box.width() * box.height()).also {
            bitmap.getPixels(it, 0, box.width(), box.left, box.top, box.width(), box.height())
        }
    }
}
