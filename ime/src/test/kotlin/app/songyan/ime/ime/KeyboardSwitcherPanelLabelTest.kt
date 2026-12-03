package app.songyan.ime.ime

import app.songyan.ime.keyboard.layout.BuiltinTemplateSchemas
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardSwitcherPanelLabelTest {
    @Test
    fun importedSchemaSharingFlypyIdKeepsItsDeclaredName() {
        assertEquals(
            "松烟双拼·小鹤",
            resolveSchemaLabel(
                id = BuiltinTemplateSchemas.FLYPY,
                declaredName = "松烟双拼·小鹤",
                builtinQuanpin = "内置全拼",
                builtinFlypy = "内置小鹤双拼",
            ),
        )
    }

    @Test
    fun builtinSchemaWithoutCustomNameUsesLocalizedBuiltinLabel() {
        assertEquals(
            "Built-in Xiaohe Shuangpin",
            resolveSchemaLabel(
                id = BuiltinTemplateSchemas.FLYPY,
                declaredName = "内置小鹤双拼",
                builtinQuanpin = "Built-in Full Pinyin",
                builtinFlypy = "Built-in Xiaohe Shuangpin",
            ),
        )
        assertEquals(
            "Built-in Xiaohe Shuangpin",
            resolveSchemaLabel(
                id = BuiltinTemplateSchemas.FLYPY,
                declaredName = "",
                builtinQuanpin = "Built-in Full Pinyin",
                builtinFlypy = "Built-in Xiaohe Shuangpin",
            ),
        )
    }
}
