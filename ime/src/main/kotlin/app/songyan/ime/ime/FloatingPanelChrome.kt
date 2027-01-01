package app.songyan.ime.ime

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable

/**
 * Shared surface chrome for built-in panels and overlays hosted inside [FloatingKeyboardContainer].
 *
 * When docked, panels paint an opaque rectangular [KeyboardPalette.background]. When floating,
 * panels drop the square fill and use the floating card's inner [INNER_RADIUS_DP] corner radius:
 * fully transparent on solid themes (where the card already paints [KeyboardPalette.background])
 * and a translucent scrim when a custom gradient or image skin is active so text stays legible.
 */
internal object FloatingPanelChrome {
    const val INNER_RADIUS_DP = 18f

    /** ~65% alpha scrim over custom gradient/image skins to preserve WCAG AA text contrast. */
    const val SKIN_SCRIM_ALPHA = 0xA6

    fun panelSurfaceColor(
        palette: KeyboardPalette,
        floating: Boolean,
    ): Int =
        when {
            !floating -> palette.background
            palette.tokens.backgroundFill != null ->
                (palette.background and 0x00FFFFFF) or (SKIN_SCRIM_ALPHA shl 24)
            else -> Color.TRANSPARENT
        }

    fun panelBackground(
        palette: KeyboardPalette,
        floating: Boolean,
        density: Float,
    ): Drawable {
        val color = panelSurfaceColor(palette, floating)
        if (!floating) return ColorDrawable(color)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = INNER_RADIUS_DP * density
            setColor(color)
        }
    }
}
