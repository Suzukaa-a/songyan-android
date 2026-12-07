package app.songyan.ime.engine

/** What the IME service should do to keep the neural language model's left context in step. */
enum class NeuralContextAction {
    /** Do nothing (private editor, mid-composition, or non-caret selection). */
    SKIP,

    /** The caret is at offset 0: clear context immediately with zero InputConnection IPC. */
    CLEAR_IMMEDIATE,

    /** Read `getTextBeforeCursor` asynchronously after the host frame settles. */
    READ_DEFERRED,
}

/**
 * Decides whether and how to sync neural left context without stalling host frames.
 *
 * Calling `InputConnection.getTextBeforeCursor` synchronously inside `onUpdateSelection` or
 * `onStartInputView` performs a blocking Binder round trip back to the host app's UI thread while
 * the host is clearing text on send (e.g. Telegram) or animating keyboard appearance. Clearing at
 * offset 0 needs no IPC at all, and non-zero reads are deferred past the active frame.
 */
object NeuralContextSyncPolicy {
    fun onStartInputView(
        privateInput: Boolean,
        initialSelStart: Int,
        initialSelEnd: Int,
    ): NeuralContextAction {
        if (privateInput) return NeuralContextAction.SKIP
        if (initialSelStart == 0 && initialSelEnd == 0) return NeuralContextAction.CLEAR_IMMEDIATE
        return NeuralContextAction.READ_DEFERRED
    }

    fun onSelectionUpdated(
        privateInput: Boolean,
        isComposing: Boolean,
        candidatesStart: Int,
        candidatesEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
    ): NeuralContextAction {
        if (privateInput || isComposing || candidatesStart >= 0 || candidatesEnd >= 0 || newSelStart != newSelEnd) {
            return NeuralContextAction.SKIP
        }
        if (newSelStart == 0) return NeuralContextAction.CLEAR_IMMEDIATE
        return NeuralContextAction.READ_DEFERRED
    }
}
