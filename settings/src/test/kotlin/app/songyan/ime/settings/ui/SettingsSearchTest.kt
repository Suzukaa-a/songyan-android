package app.songyan.ime.settings.ui

import app.songyan.ime.settings.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    private val index =
        listOf(
            SearchResult("options", "输入选项", "键盘", "输入显示与按键反馈"),
            SearchResult("features", "模糊音", "纠错与联想"),
            SearchResult("features", "错键纠正", "纠错与联想"),
            SearchResult("options", "按键音", "输入选项"),
            SearchResult("about", "Export diagnostics", "关于"),
        )

    private fun titles(query: String) = SettingsSearch.filter(index, query).map { it.title }

    @Test
    fun aBlankQueryFindsNothing() {
        assertTrue(titles("").isEmpty())
        assertTrue(titles("   ").isEmpty())
    }

    @Test
    fun everyWordMustMatchSomewhereAndCaseIsIgnored() {
        assertEquals(listOf("模糊音"), titles("模糊"))
        assertEquals(listOf("Export diagnostics"), titles("EXPORT diag"))
        assertEquals(listOf("错键纠正"), titles("纠错 错键"))
    }

    @Test
    fun titleMatchesComeBeforeMatchesInTheSectionOrKeywords() {
        // "输入选项" is the title of one entry and the section of another.
        assertEquals(listOf("输入选项", "按键音"), titles("输入选项"))
    }

    @Test
    fun theSectionAndTheKeywordsAreSearchedToo() {
        assertEquals(listOf("按键音"), titles("输入选项").drop(1))
        assertEquals(listOf("输入选项"), titles("按键反馈"))
    }

    @Test
    fun theIdleToolbarSwitchIsFoundByItsName() {
        assertTrue(SettingsSearch.entries.any { it.route == SettingsRoutes.CANDIDATE_BAR })
    }

    @Test
    fun theIndexPointsAtRealPagesOnly() {
        val routes =
            setOf(
                SettingsRoutes.APPEARANCE,
                SettingsRoutes.OPTIONS,
                SettingsRoutes.LARGE_SCREEN,
                SettingsRoutes.FEATURES,
                SettingsRoutes.CANDIDATE_BAR,
                SettingsRoutes.FONTS,
                SettingsRoutes.TOOLBAR,
                SettingsRoutes.SHUANGPIN,
                SettingsRoutes.NINE_KEY_EDITOR,
                SettingsRoutes.TRY_OUT,
                SettingsRoutes.SCHEMES,
                SettingsRoutes.RIME_CONFIG,
                SettingsRoutes.DICTIONARIES,
                SettingsRoutes.MODELS,
                SettingsRoutes.ADD_SCHEME,
                SettingsRoutes.KEYBOARDS,
                SettingsRoutes.LAYOUTS,
                SettingsRoutes.PAGES,
                SettingsRoutes.COMPOSITION,
                SettingsRoutes.LEARNING,
                SettingsRoutes.quickContent(),
                SettingsRoutes.VOICE_INPUT,
                SettingsRoutes.SCRIPTS,
                SettingsRoutes.EXTENSIONS,
                SettingsRoutes.ONBOARDING,
                SettingsRoutes.ABOUT,
                SettingsRoutes.LICENSES,
            )
        assertTrue(SettingsSearch.entries.all { it.route in routes })
    }

    @Test
    fun theNineKeyQuickSymbolsAreFoundUnderMyKeyboards() {
        val entry = SettingsSearch.entries.single { it.route == SettingsRoutes.NINE_KEY_EDITOR }
        assertEquals(SettingsRoutes.KEYBOARDS, SettingsRoutes.topLevelOf(entry.route))
        assertEquals(R.string.layouts_title, entry.section)
    }

    @Test
    fun everydayWordsFindHapticsAndTheSwitchKey() {
        // People say 震动 and 切换输入法 rather than the titles 振动 and 显示切换输入法键.
        val keywords = SettingsSearch.entries.associate { it.title to it.keywords }
        assertEquals(R.string.search_keywords_haptics, keywords[R.string.options_haptics_title])
        assertEquals(R.string.search_keywords_switch_key, keywords[R.string.layouts_switch_key_title])
    }

    @Test
    fun theKeyGestureOptionsAreFoundByName() {
        val titles = SettingsSearch.entries.map { it.title }
        assertTrue(R.string.options_key_flick_title in titles)
        assertTrue(R.string.options_double_space_title in titles)
        assertTrue(R.string.options_long_press_title in titles)
    }

    @Test
    fun voiceSearchOpensTheDedicatedSettingsPage() {
        val entry = SettingsSearch.entries.single { it.title == R.string.voice_title }
        assertEquals(SettingsRoutes.VOICE_INPUT, entry.route)
        assertEquals(R.string.search_keywords_voice, entry.keywords)
    }

    @Test
    fun grammarAndLanguageModelsAreFoundOnTheModelsPage() {
        val grammar = SettingsSearch.entries.single { it.title == R.string.features_grammar_title }
        val neural = SettingsSearch.entries.single { it.title == R.string.features_neural_title }
        assertEquals(SettingsRoutes.MODELS, grammar.route)
        assertEquals(SettingsRoutes.MODELS, neural.route)
    }

    @Test
    fun luaFunctionsAreIndexedUnderInputOptionsAndFoundBySearch() {
        val entry = SettingsSearch.entries.single { it.route == SettingsRoutes.FEATURES }
        assertEquals(R.string.features_title, entry.title)
        assertEquals(R.string.row_options_title, entry.section)

        val resolved =
            listOf(
                SearchResult(SettingsRoutes.FEATURES, "Lua functions", "Input options"),
                SearchResult(SettingsRoutes.OPTIONS, "Input options", "Keyboard"),
            )
        val hits = SettingsSearch.filter(resolved, "Lua functions")
        assertEquals(listOf(SettingsRoutes.FEATURES), hits.map { it.route })
    }

    @Test
    fun rimeConfigurationSearchOpensTheDedicatedRimeConfigPage() {
        val entry = SettingsSearch.entries.single { it.title == R.string.rime_config_section }
        assertEquals(SettingsRoutes.RIME_CONFIG, entry.route)
        assertEquals(SettingsRoutes.SCHEMES, SettingsRoutes.topLevelOf(entry.route))
    }

    @Test
    fun songyanPinyinControlsAreIndexedUnderSongyanPinyinRoute() {
        val titles = SettingsSearch.songyanPinyinEntries.map { it.title }.toSet()
        assertTrue(SettingsSearch.songyanPinyinEntries.all { it.route == SettingsRoutes.SONGYAN_PINYIN })
        assertTrue(R.string.songyan_pinyin_title in titles)
        assertTrue(R.string.songyan_pinyin_perf_title in titles)
        assertTrue(R.string.songyan_pinyin_script_section in titles)
        assertTrue(R.string.songyan_pinyin_english_title in titles)
        assertTrue(R.string.songyan_pinyin_emoji_title in titles)
        assertTrue(R.string.songyan_pinyin_cantonese_title in titles)
        assertTrue(R.string.songyan_pinyin_punctuation_section in titles)
    }

    @Test
    fun modelAndSongyanPinyinQueriesRouteToSongyanPinyinWhenActive() {
        val base =
            listOf(
                SearchResult(SettingsRoutes.MODELS, "Grammar & Language Models", "Content", "model grammar language"),
                SearchResult(SettingsRoutes.MODELS, "Grammar model", "Grammar & Language Models", "model grammar"),
                SearchResult(SettingsRoutes.MODELS, "Language model", "Grammar & Language Models", "model neural"),
                SearchResult(SettingsRoutes.MODELS, "Next-word prediction", "Grammar & Language Models"),
                SearchResult(SettingsRoutes.OPTIONS, "Input Options", "Keyboard"),
            )
        val songyanControls =
            listOf(
                SearchResult(SettingsRoutes.SONGYAN_PINYIN, "Songyan Pinyin settings", "Keyboard"),
                SearchResult(
                    SettingsRoutes.SONGYAN_PINYIN,
                    "Performance tier",
                    "Songyan Pinyin settings",
                    "Smart model",
                ),
                SearchResult(SettingsRoutes.SONGYAN_PINYIN, "Simplified & Traditional", "Songyan Pinyin settings"),
                SearchResult(SettingsRoutes.SONGYAN_PINYIN, "Cantonese lexicon", "Songyan Pinyin settings"),
            )
        val activeRoute = "schemes/songyan-pinyin/songyanPinyin"

        val activeIndex = SettingsSearch.indexForActiveScheme(base, activeRoute, songyanControls)
        val modelHits = SettingsSearch.filter(activeIndex, "grammar")
        assertTrue(modelHits.isNotEmpty())
        assertTrue(modelHits.all { it.route == activeRoute })

        val neuralHits = SettingsSearch.filter(activeIndex, "prediction")
        assertEquals(listOf(activeRoute), neuralHits.map { it.route })

        val cantoneseHits = SettingsSearch.filter(activeIndex, "cantonese")
        assertEquals(listOf(activeRoute), cantoneseHits.map { it.route })

        val tierHits = SettingsSearch.filter(activeIndex, "performance tier")
        assertEquals(listOf(activeRoute), tierHits.map { it.route })

        val inactiveIndex = SettingsSearch.indexForActiveScheme(base, null, songyanControls)
        assertEquals(SettingsRoutes.MODELS, SettingsSearch.filter(inactiveIndex, "grammar").first().route)
        assertTrue(SettingsSearch.filter(inactiveIndex, "cantonese").isEmpty())
    }
}
