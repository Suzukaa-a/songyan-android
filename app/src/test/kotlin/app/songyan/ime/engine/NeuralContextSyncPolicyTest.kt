package app.songyan.ime.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class NeuralContextSyncPolicyTest {
    @Test
    fun startInputViewSkipsPrivateField() {
        assertEquals(
            NeuralContextAction.SKIP,
            NeuralContextSyncPolicy.onStartInputView(
                privateInput = true,
                initialSelStart = 12,
                initialSelEnd = 12,
            ),
        )
    }

    @Test
    fun startInputViewClearsImmediatelyAtStartOfEmptyField() {
        assertEquals(
            NeuralContextAction.CLEAR_IMMEDIATE,
            NeuralContextSyncPolicy.onStartInputView(
                privateInput = false,
                initialSelStart = 0,
                initialSelEnd = 0,
            ),
        )
    }

    @Test
    fun startInputViewDefersReadWhenFieldHasTextOrUnknownSelection() {
        assertEquals(
            NeuralContextAction.READ_DEFERRED,
            NeuralContextSyncPolicy.onStartInputView(
                privateInput = false,
                initialSelStart = 8,
                initialSelEnd = 8,
            ),
        )
        assertEquals(
            NeuralContextAction.READ_DEFERRED,
            NeuralContextSyncPolicy.onStartInputView(
                privateInput = false,
                initialSelStart = -1,
                initialSelEnd = -1,
            ),
        )
    }

    @Test
    fun selectionClearedToZeroAvoidsBlockingIpc() {
        // Sending a message in chat apps (e.g. Telegram) clears the field to (0, 0).
        assertEquals(
            NeuralContextAction.CLEAR_IMMEDIATE,
            NeuralContextSyncPolicy.onSelectionUpdated(
                privateInput = false,
                isComposing = false,
                candidatesStart = -1,
                candidatesEnd = -1,
                newSelStart = 0,
                newSelEnd = 0,
            ),
        )
    }

    @Test
    fun selectionNonZeroDefersInsteadOfBlockingCallback() {
        assertEquals(
            NeuralContextAction.READ_DEFERRED,
            NeuralContextSyncPolicy.onSelectionUpdated(
                privateInput = false,
                isComposing = false,
                candidatesStart = -1,
                candidatesEnd = -1,
                newSelStart = 14,
                newSelEnd = 14,
            ),
        )
    }

    @Test
    fun selectionSkipsWhenPrivateComposingOrRangeSelected() {
        assertEquals(
            NeuralContextAction.SKIP,
            NeuralContextSyncPolicy.onSelectionUpdated(
                privateInput = true,
                isComposing = false,
                candidatesStart = -1,
                candidatesEnd = -1,
                newSelStart = 0,
                newSelEnd = 0,
            ),
        )
        assertEquals(
            NeuralContextAction.SKIP,
            NeuralContextSyncPolicy.onSelectionUpdated(
                privateInput = false,
                isComposing = true,
                candidatesStart = -1,
                candidatesEnd = -1,
                newSelStart = 5,
                newSelEnd = 5,
            ),
        )
        assertEquals(
            NeuralContextAction.SKIP,
            NeuralContextSyncPolicy.onSelectionUpdated(
                privateInput = false,
                isComposing = false,
                candidatesStart = 2,
                candidatesEnd = 6,
                newSelStart = 6,
                newSelEnd = 6,
            ),
        )
        assertEquals(
            NeuralContextAction.SKIP,
            NeuralContextSyncPolicy.onSelectionUpdated(
                privateInput = false,
                isComposing = false,
                candidatesStart = -1,
                candidatesEnd = -1,
                newSelStart = 2,
                newSelEnd = 5,
            ),
        )
    }
}
