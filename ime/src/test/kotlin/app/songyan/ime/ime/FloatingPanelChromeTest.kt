package app.songyan.ime.ime

import app.songyan.ime.appearance.BackgroundFill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class FloatingPanelChromeTest {
    @Test
    fun dockedModeAlwaysUsesOpaquePaletteBackground() {
        val plain = KeyboardPalette.fromTokens(KeyboardDesignTokens.light())
        val skinned =
            KeyboardPalette.fromTokens(
                KeyboardDesignTokens.light().copy(
                    backgroundFill =
                        BackgroundFill.Gradient(
                            colors = listOf(0xFFB3E5FC.toInt(), 0xFFE1BEE7.toInt()),
                            direction = BackgroundFill.Direction.VERTICAL,
                        ),
                ),
            )
        assertEquals(plain.background, FloatingPanelChrome.panelSurfaceColor(plain, floating = false))
        assertEquals(skinned.background, FloatingPanelChrome.panelSurfaceColor(skinned, floating = false))
    }

    @Test
    fun floatingModeWithoutSkinIsTransparent() {
        val light = KeyboardPalette.fromTokens(KeyboardDesignTokens.light())
        val dark = KeyboardPalette.fromTokens(KeyboardDesignTokens.dark())
        assertEquals(0, FloatingPanelChrome.panelSurfaceColor(light, floating = true))
        assertEquals(0, FloatingPanelChrome.panelSurfaceColor(dark, floating = true))
    }

    @Test
    fun floatingModeWithGradientOrImageSkinUsesTranslucentScrimWithWcagAaContrast() {
        val gradient =
            BackgroundFill.Gradient(
                colors = listOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt()),
                direction = BackgroundFill.Direction.VERTICAL,
            )
        val image =
            BackgroundFill.Image(
                cacheKey = "skin",
                dataUrl = "data:image/png;base64,iVBORw0KGgo=",
                align = BackgroundFill.Align.CENTER,
            )
        val lightSkinned = KeyboardPalette.fromTokens(KeyboardDesignTokens.light().copy(backgroundFill = gradient))
        val darkSkinned = KeyboardPalette.fromTokens(KeyboardDesignTokens.dark().copy(backgroundFill = image))

        val lightScrim = FloatingPanelChrome.panelSurfaceColor(lightSkinned, floating = true)
        val darkScrim = FloatingPanelChrome.panelSurfaceColor(darkSkinned, floating = true)
        assertEquals(FloatingPanelChrome.SKIN_SCRIM_ALPHA, (lightScrim ushr 24) and 0xFF)
        assertEquals(FloatingPanelChrome.SKIN_SCRIM_ALPHA, (darkScrim ushr 24) and 0xFF)

        // Worst-case underlying skin pixel: pure black behind light theme, pure white behind dark theme.
        val lightOverBlack = compositeOver(lightScrim, 0xFF000000.toInt())
        val darkOverWhite = compositeOver(darkScrim, 0xFFFFFFFF.toInt())
        val lightContrast = contrast(lightSkinned.text, lightOverBlack)
        val darkContrast = contrast(darkSkinned.text, darkOverWhite)
        assertTrue("expected light panel text contrast >= 4.5 over dark skin, got $lightContrast", lightContrast >= 4.5)
        assertTrue("expected dark panel text contrast >= 4.5 over bright skin, got $darkContrast", darkContrast >= 4.5)
    }

    private fun compositeOver(
        foreground: Int,
        background: Int,
    ): Int {
        val a = ((foreground ushr 24) and 0xFF) / 255.0
        val inv = 1.0 - a

        fun blend(shift: Int): Int {
            val fg = (foreground ushr shift) and 0xFF
            val bg = (background ushr shift) and 0xFF
            return (fg * a + bg * inv).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (blend(16) shl 16) or (blend(8) shl 8) or blend(0)
    }

    private fun contrast(
        foreground: Int,
        background: Int,
    ): Double {
        fun luminance(color: Int): Double {
            fun channel(shift: Int): Double {
                val value = ((color ushr shift) and 0xFF) / 255.0
                return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
        }
        val first = luminance(foreground)
        val second = luminance(background)
        return (maxOf(first, second) + 0.05) / (minOf(first, second) + 0.05)
    }
}
