package app.songyan.ime.ime

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.songyan.ime.keyboard.engine.Candidate
import app.songyan.ime.keyboard.engine.EngineSnapshot
import org.junit.AfterClass
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end post-commit undo against the shipped Rime engine and a real Android EditText:
 * covers toolbar chip undo, delayed EditText delete selection reports, prediction-row compact
 * undo, and the user preference toggle.
 */
@RunWith(AndroidJUnit4::class)
class CommitUndoDeviceTest {
    private fun host(block: (FeatureHost) -> Unit) {
        val host = FeatureHost(engine.backend())
        try {
            block(host)
        } finally {
            host.close()
            kotlinx.coroutines.runBlocking { host.backend.shutdown() }
        }
    }

    @Test
    fun undoRestoresCompositionAndSurvivesDelayedDeleteSelectionReport() =
        host { host ->
            host.commitUndoFlow.value = true
            host.start()
            host.type("nihao")
            val candidates = host.barLabels()
            assertTrue("expected composing candidates", candidates.isNotEmpty())
            val first = candidates.first()
            host.tapControl(ControlKey.SPACE)
            host.assertText(first)
            val undoLabel = "${host.string(R.string.ime_tool_panel_undo)} $first"
            assertTrue(
                "expected undo chip in ${host.toolbarLabels()}",
                host.await { undoLabel in host.toolbarLabels() },
            )

            host.tapToolbar(undoLabel)
            // Real EditText dispatches the delete batch's selection update (len -> 0) asynchronously
            // after undo has already replayed the raw pinyin into the composing region.
            var movedAway = false
            host.main {
                movedAway = host.editor.onUpdateSelection(first.length, first.length, 0, 0, -1, -1)
                if (movedAway) host.controller.discardComposition()
                if (host.editor.selectionMovedExternally) host.controller.onSelectionMovedExternally()
            }
            host.awaitIdle()
            assertFalse("delayed delete selection echo must not discard restored composition", movedAway)
            assertTrue("composition must stay open after undo", host.controller.isComposing)
            val restored = host.barLabels()
            assertTrue("candidates must return after undo", restored.isNotEmpty())
            assertFalse("committed text must be removed", host.text() == first)

            // Confirm the restored composition (Space commits the top candidate cleanly again).
            host.tapControl(ControlKey.SPACE)
            host.assertText(first)
        }

    @Test
    fun disablingCommitUndoPreferencePreventsUndoChip() =
        host { host ->
            host.commitUndoFlow.value = false
            host.start()
            host.type("nihao")
            val first = host.barLabels().first()
            host.tapControl(ControlKey.SPACE)
            host.assertText(first)
            val undoLabel = "${host.string(R.string.ime_tool_panel_undo)} $first"
            assertFalse("undo chip must stay hidden when disabled", undoLabel in host.toolbarLabels())
        }

    @Test
    fun compactUndoButtonAppearsBesidePredictionsAndTriggersCallback() =
        host { host ->
            host.start()
            var triggered = false
            host.main {
                val bar = host.controller.candidates
                bar.onUndoCommit = { triggered = true }
                bar.update(
                    EngineSnapshot(
                        candidates = listOf(Candidate(0, "吗"), Candidate(1, "啊")),
                        isComposing = false,
                        isPrediction = true,
                    ),
                )
                bar.visibility = android.view.View.VISIBLE
                bar.commitUndoText = "你好"
                bar.rebuild()
            }
            host.relayout()
            val expectedLabel = "${host.string(R.string.ime_tool_panel_undo)} 你好"
            assertTrue(
                "expected compact undo button in ${host.barLabels()}",
                expectedLabel in host.barLabels(),
            )
            host.tapBar(expectedLabel)
            assertTrue("activating compact undo button must invoke callback", triggered)
        }

    companion object {
        private lateinit var engine: DeployedEngine

        @BeforeClass
        @JvmStatic
        fun deploy() {
            engine = DeployedEngine("commit-undo", english = false)
        }

        @AfterClass
        @JvmStatic
        fun clean() {
            engine.delete()
        }
    }
}
