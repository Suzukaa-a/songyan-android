package app.songyan.ime.ime

import app.songyan.ime.layout.LayoutAction
import app.songyan.ime.layout.LayoutActionKind
import app.songyan.ime.layout.LayoutOption
import app.songyan.ime.layout.LayoutPageTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyFlickTest {
    private val first = LayoutOption("，", LayoutAction.literal("，"))
    private val second = LayoutOption(",", LayoutAction.literal(","))

    private fun snapshot(
        options: List<LayoutOption>,
        hint: String? = options.firstOrNull()?.label,
        kind: LayoutActionKind = LayoutActionKind.CODE,
        swipeCodes: List<String>? = null,
    ) = KeyPressSnapshot(
        identity = "k",
        action = LayoutAction(kind, "a"),
        railLabel = null,
        longPress = options,
        swipeCodes = swipeCodes,
        hint = hint,
    )

    private fun target(
        snapshot: KeyPressSnapshot,
        direction: FlickDirection = FlickDirection.UP,
        digit: String? = null,
    ) = KeyFlick.target(snapshot, direction, digit)

    @Test
    fun `the flick types the hint drawn on the key, either way it is set`() {
        val key = snapshot(listOf(first, second))
        assertEquals(first, target(key, FlickDirection.UP))
        assertEquals(first, target(key, FlickDirection.DOWN))
    }

    @Test
    fun `a hint that is not the first option still picks its own option`() {
        assertEquals(second, target(snapshot(listOf(first, second), hint = ",")))
    }

    @Test
    fun `a hint without a matching option types nothing`() {
        assertNull(target(snapshot(listOf(first, second), hint = "iang")))
        assertNull(target(snapshot(listOf(first, second), hint = null)))
    }

    @Test
    fun `a key without options has no flick`() {
        assertNull(target(snapshot(emptyList())))
    }

    @Test
    fun `a nine-key digit key types its digit`() {
        val digit = target(snapshot(emptyList(), hint = "5"), digit = "5")
        assertEquals(LayoutOption("5", LayoutAction.literal("5")), digit)
        assertNull(target(snapshot(emptyList(), hint = "5"), FlickDirection.OFF, digit = "5"))
    }

    @Test
    fun `a merged key flicks its hint as well as swiping`() {
        val partner = LayoutOption("w", LayoutAction.code("w"))
        val key = snapshot(listOf(partner, first, second), hint = "，", swipeCodes = listOf("q", "w"))
        assertEquals(first, target(key))
    }

    @Test
    fun `the setting off removes the flick`() {
        val key = snapshot(listOf(first, second))
        assertNull(target(key, FlickDirection.OFF))
        assertFalse(KeyFlick.eligible(key, FlickDirection.OFF))
        assertTrue(KeyFlick.eligible(key, FlickDirection.DOWN))
    }

    @Test
    fun `only keys that type text flick`() {
        assertNull(target(snapshot(listOf(first), kind = LayoutActionKind.SHIFT)))
        assertEquals(first, target(snapshot(listOf(first), kind = LayoutActionKind.LITERAL)))
    }

    @Test
    fun `stored directions resolve, and anything unknown flicks up`() {
        assertEquals(FlickDirection.OFF, FlickDirection.resolve("off"))
        assertEquals(FlickDirection.DOWN, FlickDirection.resolve("down"))
        assertEquals(FlickDirection.UP, FlickDirection.resolve(null))
        assertEquals(FlickDirection.UP, FlickDirection.resolve("sideways"))
    }

    @Test
    fun `progress starts past the slop and is whole at the threshold`() {
        assertEquals(0f, KeyFlick.progress(-20f, 8f, 24f))
        assertEquals(0f, KeyFlick.progress(8f, 8f, 24f))
        assertEquals(0.5f, KeyFlick.progress(16f, 8f, 24f))
        assertEquals(1f, KeyFlick.progress(40f, 8f, 24f))
    }

    @Test
    fun `the morph glides to a new target and lands on it`() {
        val morph = FlickMorph()
        morph.set(key = 3, towardX = 0, towardY = -1, target = 1f, now = 0L, motionScale = 1f)
        val halfway = morph.value(45L, 1f)
        assertTrue(halfway > 0f && halfway < 1f)
        assertTrue(morph.animating(45L, 1f))
        assertEquals(1f, morph.value(90L, 1f))
        assertFalse(morph.animating(90L, 1f))
        // Pulled back: it glides down from where it was, not from zero.
        morph.set(key = 3, towardX = 0, towardY = -1, target = 0.2f, now = 100L, motionScale = 1f)
        assertEquals(1f, morph.value(100L, 1f))
        assertEquals(0.2f, morph.value(190L, 1f), 1e-6f)
    }

    @Test
    fun `without system animations the morph jumps to its target`() {
        val morph = FlickMorph()
        morph.set(key = 0, towardX = 1, towardY = 0, target = 1f, now = 0L, motionScale = 0f)
        assertEquals(1f, morph.value(0L, 0f))
        assertFalse(morph.animating(0L, 0f))
        // A merged key's swipe to the right: the label leaves rightward.
        assertEquals(1, morph.towardX)
        assertEquals(0, morph.towardY)
    }

    @Test
    fun `another key starts its morph from rest, and clearing ends it`() {
        val morph = FlickMorph()
        morph.set(key = 1, towardX = 0, towardY = -1, target = 1f, now = 0L, motionScale = 0f)
        morph.set(key = 2, towardX = -1, towardY = 0, target = 0.5f, now = 10L, motionScale = 1f)
        assertEquals(0f, morph.value(10L, 1f))
        morph.clear()
        assertEquals(-1, morph.key)
        assertFalse(morph.animating(20L, 1f))
    }

    @Test
    fun aSymbolsKeyWithLongPressOptionsShowsThemInsteadOfTheSymbolPanel() {
        fun symbols(options: List<LayoutOption>) =
            KeyPressSnapshot(
                identity = "symbols",
                action = LayoutAction.pageSwitch(LayoutPageTarget.SYMBOLS),
                railLabel = null,
                longPress = options,
                swipeCodes = null,
            )
        assertTrue(symbols(emptyList()).isSymbolPanelKey)
        assertFalse(symbols(listOf(LayoutOption("0", LayoutAction.literal("0")))).isSymbolPanelKey)
    }

    @Test
    fun nineKeySymbolKeyFlicksCornerZeroWhenEnabled() {
        val shell =
            checkNotNull(
                PhoneKeypadLayout.build(
                    PhoneKeypadLayout.Config(
                        width = 1000f,
                        height = 240f,
                        numeric = false,
                        composing = false,
                        asciiPunctuation = false,
                        savedQuickSymbols = "",
                        languageSwitch = true,
                        lettersReachable = true,
                        definition = PhoneKeypadLayout.BUNDLED,
                        labels =
                            PhoneKeypadLayout.Labels(
                                page = "123",
                                language = "中/英",
                                space = "空格",
                                symbols = "符",
                                back = "返回",
                                zero = "0",
                                enter = "换行",
                                clear = "重输",
                                delete = "⌫",
                            ),
                    ),
                ),
            )
        val symKey =
            shell.keys
                .single {
                    it.region == PhoneKeypadLayout.Region.BOTTOM &&
                        it.key.action.type == LayoutActionKind.PAGE_SWITCH &&
                        it.key.action.pageSwitchTarget == LayoutPageTarget.SYMBOLS
                }.key
        val symSnapshot =
            KeyPressSnapshot(
                identity = "symbols",
                action = symKey.action,
                railLabel = null,
                longPress = symKey.longPress.orEmpty(),
                swipeCodes = null,
                hint = symKey.secondaryLabel,
            )

        assertTrue(KeyFlick.eligible(symSnapshot, FlickDirection.UP))
        assertTrue(KeyFlick.eligible(symSnapshot, FlickDirection.DOWN))
        assertFalse(KeyFlick.eligible(symSnapshot, FlickDirection.OFF))
        assertEquals(LayoutOption("0", LayoutAction.literal("0")), target(symSnapshot, FlickDirection.UP))
        assertEquals(LayoutOption("0", LayoutAction.literal("0")), target(symSnapshot, FlickDirection.DOWN))
        assertNull(target(symSnapshot, FlickDirection.OFF))
    }

    @Test
    fun pageSwitchWithoutLiteralHintAndControlKeysRemainIneligible() {
        val plainSymbols =
            KeyPressSnapshot(
                identity = "symbols26",
                action = LayoutAction.pageSwitch(LayoutPageTarget.SYMBOLS),
                railLabel = null,
                longPress = emptyList(),
                swipeCodes = null,
                hint = null,
            )
        assertFalse(KeyFlick.eligible(plainSymbols, FlickDirection.UP))
        assertNull(target(plainSymbols, FlickDirection.UP))

        val nonLiteralPageSwitch =
            KeyPressSnapshot(
                identity = "page-non-literal",
                action = LayoutAction.pageSwitch(LayoutPageTarget.NUMERIC),
                railLabel = null,
                longPress = listOf(LayoutOption("符", LayoutAction.pageSwitch(LayoutPageTarget.SYMBOLS))),
                swipeCodes = null,
                hint = "符",
            )
        assertFalse(KeyFlick.eligible(nonLiteralPageSwitch, FlickDirection.UP))
        assertNull(target(nonLiteralPageSwitch, FlickDirection.UP))

        for (kind in listOf(
            LayoutActionKind.SHIFT,
            LayoutActionKind.BACKSPACE,
            LayoutActionKind.SPACE,
            LayoutActionKind.GLOBE,
            LayoutActionKind.LANGUAGE_SWITCH,
        )) {
            val ctrl = snapshot(listOf(LayoutOption("0", LayoutAction.literal("0"))), hint = "0", kind = kind)
            assertFalse(KeyFlick.eligible(ctrl, FlickDirection.UP))
            assertNull(target(ctrl, FlickDirection.UP))
        }
    }
}
