package app.songyan.ime.ime

import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.keyboard.engine.EngineBackendKind
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.engine.KeyboardResourceSet
import app.songyan.ime.keyboard.engine.KeyboardSchemaDescriptor
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActualLayoutOfTest {
    private class FixedSchemaBackend(
        private val runningSchema: String,
    ) : EngineBackend {
        override val kind = EngineBackendKind.DEMO_SIMULATOR
        override val inputUnavailableReason: String? = null
        override val availableSchemas = listOf(KeyboardSchemaDescriptor("songyan_pinyin", "松烟拼音"))
        override var spellingDemand: (() -> Boolean)? = null
        override val statusSummary: String = "fixed"

        override suspend fun setup(
            sharedDirectory: String,
            userDirectory: String,
        ) = Unit

        override suspend fun selectSchema(schemaID: String) = Unit

        override suspend fun processKey(keyValue: String): EngineSnapshot = currentSnapshot()

        override suspend fun selectCandidate(index: Int): EngineSnapshot = currentSnapshot()

        override suspend fun nextPage(): EngineSnapshot = currentSnapshot()

        override suspend fun previousPage(): EngineSnapshot = currentSnapshot()

        override fun currentSnapshot(): EngineSnapshot = EngineSnapshot(schemaID = runningSchema)

        override suspend fun shutdown() = Unit
    }

    @Test
    fun resolvesActualLayoutFromRunningEngineSchema() {
        val companion9 = "keyboard_0123456789abcdef0123_9"
        val companion14 = "keyboard_0123456789abcdef0123_14"
        val customFold9 = "keyboard_0123456789abcdef0123_9u1a2b3c4d"
        val resources =
            KeyboardResourceSets.forEngineSchemas(
                schemas = listOf(KeyboardSchemaDescriptor("songyan_pinyin", "松烟拼音")),
                adapters =
                    listOf(
                        KeyboardResourceSet.EncodingAdapter("songyan_pinyin", companion9, KeyboardLayoutKind.PHONE9),
                        KeyboardResourceSet.EncodingAdapter("songyan_pinyin", companion14, KeyboardLayoutKind.MERGED14),
                    ),
            )

        assertNull(actualLayoutOf(FixedSchemaBackend(""), resources))
        assertEquals(KeyboardLayoutKind.QWERTY26, actualLayoutOf(FixedSchemaBackend("songyan_pinyin"), resources))
        assertEquals(KeyboardLayoutKind.PHONE9, actualLayoutOf(FixedSchemaBackend(companion9), resources))
        assertEquals(KeyboardLayoutKind.MERGED14, actualLayoutOf(FixedSchemaBackend(companion14), resources))
        assertEquals(KeyboardLayoutKind.PHONE9, actualLayoutOf(FixedSchemaBackend(customFold9), resources))
    }
}
