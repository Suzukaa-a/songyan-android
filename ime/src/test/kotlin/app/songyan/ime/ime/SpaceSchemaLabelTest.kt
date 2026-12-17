package app.songyan.ime.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Spacebar schema label policy: double-pinyin schemas keep their schema label visible while idle
 * in Chinese mode so a 26-key double-pinyin board cannot be confused with full pinyin, while full
 * pinyin keeps the standard space label unless a transient switch notice is active.
 */
class SpaceSchemaLabelTest {
    @Test
    fun doublePinyinSchemasShowLabelWhenIdleInChineseMode() {
        for (schemaId in DOUBLE_PINYIN_SPACE_LABEL_SCHEMAS) {
            assertEquals(
                "schema $schemaId",
                "松烟双拼·小鹤",
                resolveSpaceSchemaLabel(
                    schemaId = schemaId,
                    schemaLabel = "松烟双拼·小鹤",
                    switchNotice = false,
                    english = false,
                    composing = false,
                    onLettersPage = true,
                ),
            )
        }
    }

    @Test
    fun fullPinyinKeepsPlainSpaceWhenNoSwitchNotice() {
        assertNull(
            resolveSpaceSchemaLabel(
                schemaId = "songyan_pinyin",
                schemaLabel = "松烟拼音",
                switchNotice = false,
                english = false,
                composing = false,
                onLettersPage = true,
            ),
        )
    }

    @Test
    fun doublePinyinYieldsToEnglishModeComposingAndSymbolPages() {
        assertNull(
            resolveSpaceSchemaLabel(
                schemaId = "songyan_flypy",
                schemaLabel = "松烟双拼·小鹤",
                switchNotice = false,
                english = true,
                composing = false,
                onLettersPage = true,
            ),
        )
        assertNull(
            resolveSpaceSchemaLabel(
                schemaId = "songyan_flypy",
                schemaLabel = "松烟双拼·小鹤",
                switchNotice = false,
                english = false,
                composing = true,
                onLettersPage = true,
            ),
        )
        assertNull(
            resolveSpaceSchemaLabel(
                schemaId = "songyan_flypy",
                schemaLabel = "松烟双拼·小鹤",
                switchNotice = false,
                english = false,
                composing = false,
                onLettersPage = false,
            ),
        )
    }

    @Test
    fun transientSwitchNoticeShowsForAnySchemaUntilComposing() {
        assertEquals(
            "松烟拼音",
            resolveSpaceSchemaLabel(
                schemaId = "songyan_pinyin",
                schemaLabel = "松烟拼音",
                switchNotice = true,
                english = false,
                composing = false,
                onLettersPage = true,
            ),
        )
        assertNull(
            resolveSpaceSchemaLabel(
                schemaId = "songyan_pinyin",
                schemaLabel = "松烟拼音",
                switchNotice = true,
                english = false,
                composing = true,
                onLettersPage = true,
            ),
        )
    }
}
