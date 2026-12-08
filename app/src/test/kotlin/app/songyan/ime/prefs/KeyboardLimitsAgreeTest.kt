package app.songyan.ime.prefs

import app.songyan.ime.ime.KeyHeight
import app.songyan.ime.ime.KeyboardGeometry
import app.songyan.ime.settings.state.SettingsPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

/** The settings module cannot see the keyboard module's geometry, so its copies of the limits are pinned here. */
class KeyboardLimitsAgreeTest {
    @Test
    fun keyHeightLimitsAgree() {
        assertEquals(KeyHeight.MIN_PERCENT, SettingsPreferences.KEY_HEIGHT_MIN_PERCENT)
        assertEquals(KeyHeight.MAX_PERCENT, SettingsPreferences.KEY_HEIGHT_MAX_PERCENT)
        assertEquals(KeyHeight.DEFAULT_PERCENT, SettingsPreferences.KEY_HEIGHT_DEFAULT_PERCENT)
        assertEquals(KeyHeight.DEFAULT.wire, SettingsPreferences.DEFAULT_KEY_HEIGHT)
    }

    @Test
    fun legacyPresetPercentsMatchTheKeyHeightPitches() {
        for (preset in KeyHeight.entries) {
            assertEquals(preset.wire, preset.percent, SettingsPreferences.keyHeightPercent(preset.wire))
        }
        assertEquals(SettingsPreferences.KEY_HEIGHTS, KeyHeight.entries.map { it.wire })
    }

    @Test
    fun bottomGapLimitsAgree() {
        assertEquals(KeyboardGeometry.BOTTOM_GAP_MAX_DP, SettingsPreferences.BOTTOM_GAP_MAX_DP)
        assertEquals(KeyboardGeometry.BOTTOM_GAP_STEP_DP, SettingsPreferences.BOTTOM_GAP_STEP_DP)
        assertEquals(KeyboardGeometry.BOTTOM_GAP_MAX_DP, KeyboardPreferences.BOTTOM_GAP_MAX_DP)
        assertEquals(KeyboardGeometry.BOTTOM_GAP_STEP_DP, KeyboardPreferences.BOTTOM_GAP_STEP_DP)
    }
}
