package app.songyan.ime.ime

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.ImageButton
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.songyan.ime.appearance.AppearancePresets
import app.songyan.ime.appearance.SkinDefinition
import app.songyan.ime.ime.palette.ImePalettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import app.songyan.ime.appearance.KeyboardPalette as AppearancePalette

/** The navigation bar's icons follow what is drawn at the keyboard's bottom, not only the palette. */
@RunWith(AndroidJUnit4::class)
class KeyboardBackgroundDrawableTest {
    private fun lightPaletteWith(background: SkinDefinition.Background): KeyboardPalette {
        val base = AppearancePresets.androidDefault.skin
        val light = base.variants.light!!
        val skin = base.copy(variants = base.variants.copy(light = light.copy(background = background)))
        return ImePalettes.of(AppearancePalette.of(skin.normalized(), false))
    }

    @Test
    fun aGradientThatEndsDarkGivesLightIcons() {
        val palette =
            lightPaletteWith(
                SkinDefinition.Background(
                    type = "linearGradient",
                    colors = listOf("#FFFFFF", "#101010"),
                    direction = "vertical",
                ),
            )
        assertTrue(palette.isLight)
        val surface = KeyboardBackgroundDrawable(palette)
        var changes = 0
        surface.onBottomToneChanged = { changes++ }
        surface.setBounds(0, 0, 1080, 900)
        assertFalse(surface.bottomIsLight)
        assertTrue(changes >= 1)
    }

    @Test
    fun aPlainPaletteKeepsItsOwnTone() {
        val palette = ImePalettes.of(AppearancePalette.of(AppearancePresets.androidDefault, false))
        val surface = KeyboardBackgroundDrawable(palette)
        surface.setBounds(0, 0, 1080, 900)
        assertTrue(surface.bottomIsLight)
    }

    /** The floating keyboard's handles sit on the picture or gradient itself, so the palette's grey can vanish on it. */
    @Test
    fun floatingHandlesAreLightOnADarkBottom() {
        val palette =
            lightPaletteWith(
                SkinDefinition.Background(
                    type = "linearGradient",
                    colors = listOf("#FFFFFF", "#101010"),
                    direction = "vertical",
                ),
            )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val container = FloatingKeyboardContainer(context, View(context).apply { minimumHeight = 600 })
            container.refreshAppearance(palette)
            container.floating = true
            container.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
            )
            container.layout(0, 0, 1080, 2400)
            // Backgrounds take their view's size when it is drawn.
            container.draw(Canvas(Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)))
            val found = ArrayList<View>()
            val label = context.getString(R.string.ime_floating_dock)
            container.findViewsWithText(found, label, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            val dock = found.single() as ImageButton
            assertEquals(Color.WHITE, dock.imageTintList?.defaultColor)
        }
    }
}
