package app.songyan.ime.ime

import app.songyan.ime.keyboard.engine.KeyboardSchemaDescriptor
import app.songyan.ime.keyboard.glide.SongyanGlideProfile
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlideArbitrationTest {
    @Test
    fun crossesIntoNeighborLetterEngagesGlideImmediately() {
        assertTrue(
            GlideArbitration.shouldStart(
                glideEnabled = true,
                startedOnLetter = true,
                enteredDifferentLetter = true,
                flickEnabled = true,
                flickArmed = false,
                flickVoid = false,
                dxDp = 18f,
                dyDp = 4f,
            ),
        )
    }

    @Test
    fun shortPureVerticalFlickYieldsToKeyFlickWhenEnabled() {
        assertFalse(
            GlideArbitration.shouldStart(
                glideEnabled = true,
                startedOnLetter = true,
                enteredDifferentLetter = true,
                flickEnabled = true,
                flickArmed = false,
                flickVoid = false,
                dxDp = 2f,
                dyDp = -18f,
            ),
        )
        // Top-row upward flick (no letter key above) stays flick even with long vertical travel.
        assertFalse(
            GlideArbitration.shouldStart(
                glideEnabled = true,
                startedOnLetter = true,
                enteredDifferentLetter = false,
                enteredSecondLetter = false,
                flickEnabled = true,
                flickArmed = true,
                flickVoid = false,
                dxDp = 4f,
                dyDp = -64f,
            ),
        )
        // Short straight-up flick on a middle-row key stays flick when user lifts without turning.
        assertFalse(
            GlideArbitration.shouldStart(
                glideEnabled = true,
                startedOnLetter = true,
                enteredDifferentLetter = true,
                enteredSecondLetter = false,
                flickEnabled = true,
                flickArmed = true,
                flickVoid = false,
                dxDp = 3f,
                dyDp = -32f,
            ),
        )
    }

    @Test
    fun verticalGlidePromotesPastFlickArmedAndIgnoresFlickVoid() {
        // Downward drag opposite to keyFlick=UP (e.g. e -> d -> i -> t) is never blocked by flickVoid.
        assertTrue(
            GlideArbitration.shouldStart(
                glideEnabled = true,
                startedOnLetter = true,
                enteredDifferentLetter = true,
                flickEnabled = true,
                flickArmed = false,
                flickVoid = true,
                dxDp = 1f,
                dyDp = 26f,
            ),
        )
        // Continuing from l -> o -> v promotes a transiently armed vertical flick into glide.
        assertTrue(
            GlideArbitration.shouldStart(
                glideEnabled = true,
                startedOnLetter = true,
                enteredDifferentLetter = true,
                enteredSecondLetter = true,
                flickEnabled = true,
                flickArmed = true,
                flickVoid = false,
                dxDp = 8f,
                dyDp = -38f,
            ),
        )
        // Turning sideways after moving up onto a neighbor promotes flickArmed into glide.
        assertTrue(
            GlideArbitration.shouldStart(
                glideEnabled = true,
                startedOnLetter = true,
                enteredDifferentLetter = true,
                enteredSecondLetter = false,
                flickEnabled = true,
                flickArmed = true,
                flickVoid = false,
                dxDp = 22f,
                dyDp = -30f,
            ),
        )
    }

    @Test
    fun glideProfileGateMatchesOnlySongyanPinyinSchemasAndPackage() {
        assertEquals(SongyanGlideProfile.QUANPIN, SongyanGlideProfile.fromSchemaId("songyan_pinyin"))
        assertEquals(SongyanGlideProfile.FLYPY, SongyanGlideProfile.fromSchemaId("songyan_flypy"))
        assertEquals(SongyanGlideProfile.ZIRANMA, SongyanGlideProfile.fromSchemaId("songyan_double_pinyin"))
        assertEquals(SongyanGlideProfile.MSPY, SongyanGlideProfile.fromSchemaId("songyan_mspy"))
        assertNull(SongyanGlideProfile.fromSchemaId("songyan_quanpin"))
        assertNull(SongyanGlideProfile.fromSchemaId("rime_ice"))
        assertNull(SongyanGlideProfile.fromSchemaId("double_pinyin_flypy"))
        assertNull(SongyanGlideProfile.fromSchemaId("wubi86"))
        assertNull(SongyanGlideProfile.fromSchemaId("cangjie5"))
        assertNull(SongyanGlideProfile.fromSchemaId("kagiroi"))

        fun schemas(vararg ids: String) = ids.map { KeyboardSchemaDescriptor(id = it, name = it) }
        assertTrue(SongyanGlideProfile.isSongyanPinyinPackage(schemas("songyan_pinyin", "songyan_flypy")))
        assertFalse(SongyanGlideProfile.isSongyanPinyinPackage(schemas("songyan_quanpin", "songyan_flypy")))
        assertFalse(SongyanGlideProfile.isSongyanPinyinPackage(schemas("rime_ice")))
    }

    @Test
    fun verticalCrossKeyWorksOnceTravelPassesFlickZoneOrFlickOff() {
        assertTrue(
            GlideArbitration.shouldStart(
                glideEnabled = true,
                startedOnLetter = true,
                enteredDifferentLetter = true,
                flickEnabled = true,
                flickArmed = false,
                flickVoid = false,
                dxDp = 2f,
                dyDp = 32f,
            ),
        )
        assertTrue(
            GlideArbitration.shouldStart(
                glideEnabled = true,
                startedOnLetter = true,
                enteredDifferentLetter = true,
                flickEnabled = false,
                flickArmed = false,
                flickVoid = false,
                dxDp = 0f,
                dyDp = -18f,
            ),
        )
    }

    @Test
    fun nonLetterOrDisabledNeverStartsGlide() {
        assertFalse(
            GlideArbitration.shouldStart(
                glideEnabled = false,
                startedOnLetter = true,
                enteredDifferentLetter = true,
                flickEnabled = false,
                flickArmed = false,
                flickVoid = false,
                dxDp = 40f,
                dyDp = 0f,
            ),
        )
        assertFalse(
            GlideArbitration.shouldStart(
                glideEnabled = true,
                startedOnLetter = false,
                enteredDifferentLetter = true,
                flickEnabled = false,
                flickArmed = false,
                flickVoid = false,
                dxDp = 40f,
                dyDp = 0f,
            ),
        )
    }

    @Test
    fun autoSpacePolicyInsertsSpaceAfterWordOrClosingPunctuationOnly() {
        assertTrue(shouldAutoSpaceBeforeGlide('a'))
        assertTrue(shouldAutoSpaceBeforeGlide('.'))
        assertTrue(shouldAutoSpaceBeforeGlide(','))
        assertFalse(shouldAutoSpaceBeforeGlide(' '))
        assertFalse(shouldAutoSpaceBeforeGlide('\n'))
        assertFalse(shouldAutoSpaceBeforeGlide('('))
    }

    @Test
    fun travelAloneNeverStartsAGlide() {
        // A sloppy tap that slides far off its key without entering another letter stays a tap,
        // in any direction and with or without key flicks.
        for ((dx, dy) in listOf(40f to 0f, 0f to 40f, -30f to 30f, 80f to 5f)) {
            for (flick in listOf(true, false)) {
                assertFalse(
                    "travel ($dx, $dy) flick=$flick",
                    GlideArbitration.shouldStart(
                        glideEnabled = true,
                        startedOnLetter = true,
                        enteredDifferentLetter = false,
                        flickEnabled = flick,
                        flickArmed = false,
                        flickVoid = false,
                        dxDp = dx,
                        dyDp = dy,
                    ),
                )
            }
        }
    }

    @Test
    fun enteringAnotherLetterIsStickyForTheRestOfThePress() {
        // g -> h -> back onto g: the press has entered h, and that stays true.
        var first = GlideArbitration.firstOtherLetter(null, 'g', 'g')
        assertNull(first)
        first = GlideArbitration.firstOtherLetter(first, 'g', 'h')
        assertEquals('h', first)
        first = GlideArbitration.firstOtherLetter(first, 'g', 'g')
        assertEquals('h', first)
        first = GlideArbitration.firstOtherLetter(first, 'g', null)
        assertEquals("off the letters it still counts", 'h', first)
        assertTrue(
            "back on the start key, the glide still starts",
            GlideArbitration.shouldStart(
                glideEnabled = true,
                startedOnLetter = true,
                enteredDifferentLetter = first != null,
                flickEnabled = true,
                flickArmed = false,
                flickVoid = false,
                dxDp = 16f,
                dyDp = 3f,
            ),
        )

        assertFalse(GlideArbitration.entersSecondLetter(null, 'l', 'o'))
        assertFalse(GlideArbitration.entersSecondLetter('o', 'l', 'o'))
        assertFalse(GlideArbitration.entersSecondLetter('o', 'l', 'l'))
        assertTrue(GlideArbitration.entersSecondLetter('o', 'l', 'v'))
    }

    @Test
    fun phone9DisablesChineseGlideWhileKeepingEnglishAndOtherLayoutsEligible() {
        assertFalse(SongyanGlideProfile.supportsLayout(KeyboardLayoutKind.PHONE9, isEnglishMode = false))
        assertTrue(SongyanGlideProfile.supportsLayout(KeyboardLayoutKind.PHONE9, isEnglishMode = true))
        for (layout in listOf(KeyboardLayoutKind.QWERTY26, KeyboardLayoutKind.MERGED18, KeyboardLayoutKind.MERGED14)) {
            assertTrue(SongyanGlideProfile.supportsLayout(layout, isEnglishMode = false))
            assertTrue(SongyanGlideProfile.supportsLayout(layout, isEnglishMode = true))
        }
    }
}
