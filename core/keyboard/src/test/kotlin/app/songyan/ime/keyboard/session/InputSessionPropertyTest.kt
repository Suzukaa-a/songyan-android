package app.songyan.ime.keyboard.session

import app.songyan.ime.keyboard.engine.Candidate
import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.keyboard.engine.EngineBackendKind
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.engine.KeyboardSchemaDescriptor
import app.songyan.ime.keyboard.layout.KeyAction
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies [InputSession.setProperty] (used by the 100 ms on-demand Tier-3 typing-pause trigger):
 * refreshes candidates while composing, never replays stale commits, and fails closed when idle.
 */
class InputSessionPropertyTest {
    private class PropertyBackend(
        override val supportsOnDemandTier3: Boolean = true,
    ) : EngineBackend {
        override val kind: EngineBackendKind = EngineBackendKind.DEMO_SIMULATOR
        override val inputUnavailableReason: String? = null
        override val availableSchemas: List<KeyboardSchemaDescriptor> =
            listOf(KeyboardSchemaDescriptor("songyan_pinyin", "松烟拼音"))
        override val statusSummary: String = "test"
        override var spellingDemand: (() -> Boolean)? = null

        var snapshot = EngineSnapshot(schemaID = "songyan_pinyin")
        val properties = mutableListOf<Pair<String, String>>()

        override suspend fun setup(
            sharedDirectory: String,
            userDirectory: String,
        ) = Unit

        override suspend fun selectSchema(schemaID: String) = Unit

        override suspend fun processKey(keyValue: String): EngineSnapshot {
            val nextInput = snapshot.rawInput + keyValue
            snapshot =
                snapshot.copy(
                    rawInput = nextInput,
                    preedit = nextInput,
                    isComposing = true,
                    committed = "",
                    candidates = listOf(Candidate(0, "初始候选")),
                    highlightedIndex = 0,
                )
            return snapshot
        }

        override suspend fun selectCandidate(index: Int): EngineSnapshot = snapshot

        override suspend fun nextPage(): EngineSnapshot = snapshot

        override suspend fun previousPage(): EngineSnapshot = snapshot

        override fun currentSnapshot(): EngineSnapshot = snapshot

        override suspend fun shutdown() = Unit

        override suspend fun setProperty(
            name: String,
            value: String,
        ): EngineSnapshot {
            properties += name to value
            snapshot =
                snapshot.copy(
                    candidates = listOf(Candidate(0, "补全候选"), Candidate(1, "初始候选")),
                    committed = "stale-commit-must-be-stripped",
                )
            return snapshot
        }
    }

    @Test
    fun setPropertyRefreshesCandidatesWhileComposingWithoutCommitting() =
        runBlocking {
            val backend = PropertyBackend()
            val session = InputSession(backend, KeyboardLayoutKind.QWERTY26)
            val commits = mutableListOf<String>()
            var updates = 0
            session.onDispatchCommit = {
                commits += it
                true
            }
            session.onUpdate = { updates++ }

            // Idle session: setProperty fails closed and never calls the backend.
            assertFalse(session.setProperty("songyan_lm.tier3_trigger", "1"))
            assertTrue(backend.properties.isEmpty())

            // After typing a code, setProperty triggers backend refresh and updates candidates.
            session.tap(KeyAction.Code("n"))
            assertEquals(
                "初始候选",
                session.snapshot.candidates
                    .first()
                    .text,
            )
            val beforeUpdates = updates

            assertTrue(session.setProperty("songyan_lm.tier3_trigger", "1"))
            assertEquals(listOf("songyan_lm.tier3_trigger" to "1"), backend.properties)
            assertEquals(
                "补全候选",
                session.snapshot.candidates
                    .first()
                    .text,
            )
            assertTrue(commits.isEmpty())
            assertTrue(updates > beforeUpdates)
        }
}
