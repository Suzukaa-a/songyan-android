package app.songyan.ime.keyboard.session

import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.keyboard.engine.EngineBackendKind
import app.songyan.ime.keyboard.engine.EngineOptionState
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.engine.KeyboardResourceSet
import app.songyan.ime.keyboard.engine.KeyboardSchemaDescriptor
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies that [InputSession] never skips switching the engine's schema when its logical
 * (layout, sourceSchemaID) matches the requested target while the engine itself is running a
 * different schema (for example, a 26-key source schema after an engine restart under a 9-key UI).
 */
class SessionEngineAlignmentTest {
    private class TrackingEngine(
        var schema: String,
    ) : EngineBackend {
        override val kind = EngineBackendKind.DEMO_SIMULATOR
        override val inputUnavailableReason: String? = null
        override var spellingDemand: (() -> Boolean)? = null
        val selectedSchemas = mutableListOf<String>()

        override val availableSchemas =
            listOf(
                KeyboardSchemaDescriptor(SOURCE, "松烟拼音", "abcdefghijklmnopqrstuvwxyz"),
            )

        override val encodingAdapters =
            listOf(
                KeyboardResourceSet.EncodingAdapter(SOURCE, COMPANION_9, KeyboardLayoutKind.PHONE9, "松烟拼音"),
                KeyboardResourceSet.EncodingAdapter(SOURCE, COMPANION_14, KeyboardLayoutKind.MERGED14, "松烟拼音"),
            )

        override suspend fun setup(
            sharedDirectory: String,
            userDirectory: String,
        ) = Unit

        override suspend fun selectSchema(schemaID: String) {
            selectedSchemas += schemaID
            schema = schemaID
        }

        override suspend fun processKey(keyValue: String): EngineSnapshot = currentSnapshot()

        override suspend fun selectCandidate(index: Int): EngineSnapshot = currentSnapshot()

        override suspend fun nextPage(): EngineSnapshot = currentSnapshot()

        override suspend fun previousPage(): EngineSnapshot = currentSnapshot()

        override fun currentSnapshot(): EngineSnapshot = EngineSnapshot(schemaID = schema)

        override suspend fun shutdown() = Unit

        override val statusSummary: String get() = "tracking"

        override suspend fun spellerAlphabet(schemaID: String): String? =
            if (schemaID == COMPANION_9) "23456789" else "abcdefghijklmnopqrstuvwxyz"

        override suspend fun optionStates(): List<EngineOptionState> = emptyList()
    }

    private companion object {
        const val SOURCE = "songyan_pinyin"
        const val COMPANION_9 = "keyboard_0123456789abcdef0123_9"
        const val COMPANION_14 = "keyboard_0123456789abcdef0123_14"
    }

    private fun resources(engine: TrackingEngine) =
        KeyboardResourceSet(
            id = "test",
            name = "测试方案",
            sharedDirectory = "/shared",
            userDirectory = "/user",
            layoutEntries = listOf(KeyboardResourceSet.LayoutEntry(KeyboardLayoutKind.QWERTY26, SOURCE)),
            schemas = engine.availableSchemas,
            encodingAdapters = engine.encodingAdapters,
        )

    @Test
    fun boundSelectAlignsEngineWhenFoldedLayoutStartsOn26KeySchema() =
        runTest {
            val engine = TrackingEngine(SOURCE)
            val session = InputSession(engine, KeyboardLayoutKind.PHONE9, resources(engine))

            assertEquals(KeyboardLayoutKind.PHONE9, session.layout)
            assertEquals(SOURCE, session.selectedSchemaID)
            assertFalse(session.isEngineAligned(KeyboardLayoutKind.PHONE9, SOURCE))

            session.selectLayout(KeyboardLayoutKind.PHONE9, SOURCE)

            assertEquals(listOf(COMPANION_9), engine.selectedSchemas)
            assertEquals(COMPANION_9, engine.schema)
            assertTrue(session.isEngineAligned(KeyboardLayoutKind.PHONE9, SOURCE))
        }

    @Test
    fun boundSelectAlignsEngineWhen26KeyLayoutStartsOnCompanionSchema() =
        runTest {
            val engine = TrackingEngine(COMPANION_9)
            val session = InputSession(engine, KeyboardLayoutKind.QWERTY26, resources(engine))

            assertEquals(KeyboardLayoutKind.QWERTY26, session.layout)
            assertEquals(SOURCE, session.selectedSchemaID)
            assertFalse(session.isEngineAligned(KeyboardLayoutKind.QWERTY26, SOURCE))

            session.selectLayout(KeyboardLayoutKind.QWERTY26, SOURCE)

            assertEquals(listOf(SOURCE), engine.selectedSchemas)
            assertEquals(SOURCE, engine.schema)
            assertTrue(session.isEngineAligned(KeyboardLayoutKind.QWERTY26, SOURCE))
        }

    @Test
    fun layoutOnlyAndSchemaOnlySelectsAlsoAlignMismatchedEngine() =
        runTest {
            val engineForLayout = TrackingEngine(SOURCE)
            val layoutSession = InputSession(engineForLayout, KeyboardLayoutKind.MERGED14, resources(engineForLayout))
            layoutSession.selectLayout(KeyboardLayoutKind.MERGED14)
            assertEquals(listOf(COMPANION_14), engineForLayout.selectedSchemas)

            val engineForSchema = TrackingEngine(SOURCE)
            val schemaSession = InputSession(engineForSchema, KeyboardLayoutKind.PHONE9, resources(engineForSchema))
            schemaSession.selectSchema(SOURCE)
            assertEquals(listOf(COMPANION_9), engineForSchema.selectedSchemas)
        }

    @Test
    fun selectingAlreadyAlignedLayoutIsANoOp() =
        runTest {
            val engine = TrackingEngine(COMPANION_9)
            val session = InputSession(engine, KeyboardLayoutKind.PHONE9, resources(engine))
            session.compactSpellingLayout = true

            assertTrue(session.isEngineAligned(KeyboardLayoutKind.PHONE9, SOURCE))
            session.selectLayout(KeyboardLayoutKind.PHONE9, SOURCE)
            session.selectLayout(KeyboardLayoutKind.PHONE9)
            session.selectSchema(SOURCE)

            assertTrue("no redundant schema switch when aligned", engine.selectedSchemas.isEmpty())
            assertTrue("compactSpellingLayout stays intact on no-op", session.compactSpellingLayout)
        }
}
