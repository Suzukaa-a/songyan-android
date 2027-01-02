package app.songyan.ime.packages

import app.songyan.ime.keyboard.layout.CompactFold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Schemes written for librime-predict, which the engine does not include: their components and
 * database are carried along unread, and nothing else about them changes.
 */
class PredictionTest {
    private fun compiled(
        id: String,
        processors: List<String> = listOf("speller", "selector", "express_editor"),
        translators: List<String> = listOf("script_translator"),
        alphabet: String? = "zyxwvutsrqponmlkjihgfedcba",
        extra: String = "",
    ): ByteArray {
        val lines = mutableListOf("schema:", "  schema_id: $id", "  name: Test", "engine:", "  processors:")
        lines += processors.map { "    - \"$it\"" }
        lines.add("  translators:")
        lines += translators.map { "    - \"$it\"" }
        lines.add("speller:")
        if (alphabet != null) lines.add("  alphabet: $alphabet")
        lines += listOf("translator:", "  dictionary: test_dict")
        if (extra.isNotEmpty()) lines.add(extra)
        return (lines.joinToString("\n") + "\n").toByteArray()
    }

    /** Companions are generated from the compiled source and keep its prediction wiring unchanged. */
    @Test
    fun companionsInheritThePredictionWiring() {
        val source =
            compiled(
                "src",
                processors = listOf("predictor", "speller", "selector", "express_editor"),
                translators = listOf("predict_translator", "script_translator"),
                extra = "predictor:\n  db: predict.db\nswitches:\n  - name: prediction\n    reset: 1",
            )
        for (fold in listOf(CompactFold.PHONE9, CompactFold.MERGED14)) {
            val data = CompactSchemaAdapter.generate(source, "src", fold, displayCapability = null)
            val root = requireNotNull(YamsYaml.loadMap(String(data)))
            val engine = requireNotNull(root["engine"].asStringMap())
            assertEquals("predictor", engine["processors"].asStringList()?.first())
            assertEquals("predict_translator", engine["translators"].asStringList()?.first())
            assertEquals("predict.db", root["predictor"].asStringMap()?.get("db"))
        }
        val plain = CompactSchemaAdapter.generate(compiled("src"), "src", CompactFold.PHONE9, displayCapability = null)
        assertFalse(String(plain).contains("predict"))
    }

    @Test
    fun onlyRootLevelDatabasesAreFileResources() {
        assertTrue(RecipeResourceBudget.isModel("predict.db"))
        assertTrue(RecipeResourceBudget.isDatabase("my_predict.db"))
        assertFalse(RecipeResourceBudget.isDatabase("lua/predict.db"))
        assertFalse(RecipeResourceBudget.isDatabase(".db"))
        assertFalse(RecipeResourceBudget.isDatabase("predict.db.yaml"))
    }
}
