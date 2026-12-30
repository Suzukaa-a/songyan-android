package app.songyan.ime.ime

import android.os.Trace
import app.songyan.ime.candidate.AmbiguitySpellingPicker
import app.songyan.ime.keyboard.layout.KeyAction
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.keyboard.session.InputMode
import app.songyan.ime.keyboard.session.InputSession
import app.songyan.ime.keyboard.support.ShiftState
import app.songyan.ime.layout.KeyboardPageKind
import app.songyan.ime.layout.LayoutAction
import app.songyan.ime.layout.LayoutActionKind
import app.songyan.ime.layout.LayoutLanguageSwitchBehavior
import app.songyan.ime.layout.LayoutPageJump
import app.songyan.ime.layout.LayoutPageTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal suspend fun KeyboardController.toggleInputMode(active: InputSession?) {
    if (active == null || policy.ascii || privateDirectInput) return
    if (active.mode == InputMode.CHINESE && active.snapshot.isAsciiMode) {
        // The engine owns ASCII mode (a schema switch or a key binding put it there): turn it off.
        try {
            active.setOption("ascii_mode", false)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            callbacks.error(error)
        }
    } else {
        val target = if (active.mode == InputMode.ENGLISH) InputMode.CHINESE else InputMode.ENGLISH
        active.setMode(target)
        active.setAutomaticShift(automaticShift)
        if (target == InputMode.ENGLISH) callbacks.automaticCapsWanted()
    }
    symbolMarksOverride = null
    updateSwipe(active)
    resetEnglishWord()
    render()
}

internal fun KeyboardController.toggleSymbolLock() {
    symbolLock = !symbolLock
    val locked = symbolLock
    scope.launch { preferences?.setSymbolLock(locked) }
    render()
}

internal fun KeyboardController.toggleSymbolMarks() {
    symbolMarksOverride = !asciiMarksNow
    render()
}

/** Opens [target] of the running layout; null (an unknown target) stays where it is. */
internal fun KeyboardController.openPage(target: LayoutPageTarget?) {
    if (policy.numericKind == NumericEditorKind.PHONE &&
        (target == LayoutPageTarget.SYMBOLS || target == LayoutPageTarget.NUMERIC)
    ) {
        // A phone pad has two pages of its own; the key area never leaves it for the symbol page.
        phoneSymbols = target == LayoutPageTarget.SYMBOLS
        render()
        return
    }
    if (target == LayoutPageTarget.SYMBOLS && page == KeyboardPageKind.SYMBOLS) {
        // The two row symbol pages share this switch in both directions.
        everydayMarksPage = !everydayMarksPage
        render()
        return
    }
    // The categorized symbol page is a panel over the key area, not a page of rows.
    if (target == LayoutPageTarget.SYMBOLS && openSymbolPage()) return
    // Every visit to the symbol page starts on its extra page, when it has one.
    everydayMarksPage = true
    page =
        when (target) {
            LayoutPageTarget.LETTERS -> null
            LayoutPageTarget.NUMERIC -> KeyboardPageKind.NUMERIC
            LayoutPageTarget.SYMBOLS -> KeyboardPageKind.SYMBOLS
            null -> page
        }
    if (page == null) symbolMarksOverride = null
    render()
}

/**
 * A jump key: the session runs the target layout for a visit (its input method follows, e.g. 9 键
 * runs its compact companion) and its page opens. The visit is not stored as the user's layout: 返回,
 * or a new editor, brings back the layout the user chose. A target the running input method cannot
 * use, or a switch the session refused, leaves the keyboard as it was.
 */
internal suspend fun KeyboardController.jumpToPage(jump: LayoutPageJump?) {
    val target = jump ?: return
    val kind = KeyboardLayoutKind.fromWire(target.layout.wire) ?: return
    if (kind !in jumpableLayouts()) return
    if (kind != layoutKind) {
        val active = session.takeIf { ready } ?: return
        active.selectLayout(kind, preferredSchema)
        syncSelection(active)
        updateSwipe(active)
        if (layoutKind != kind) return
        visitingLayout = kind != preferredLayout
        syncMenu()
    }
    openPage(target.page)
}

/**
 * Leaving the visited page (返回, or 符 on a visited 123 page): [target] opens on the user's own layout,
 * so a jump key on their symbol page and 符 on the visited page take them round in a loop. False when
 * not visiting, or when [target] is the visited layout's own page kind the user is already on.
 */
internal suspend fun KeyboardController.endLayoutVisit(target: LayoutPageTarget): Boolean {
    if (!visitingLayout) return false
    if (target == LayoutPageTarget.NUMERIC && page == KeyboardPageKind.NUMERIC) return false
    val active = session.takeIf { ready } ?: return false
    applyPreferences(active)
    updateSwipe(active)
    syncMenu()
    openPage(target)
    return true
}

/**
 * Whether a letter key may type at its press: only into a composition that is already open, at its
 * end, with an engine that can take the letter back exactly.
 */
internal fun KeyboardController.typesOnPress(action: LayoutAction): Boolean {
    val active = session.takeIf { ready } ?: return false
    val code = action.value?.singleOrNull() ?: return false
    val letter = code in 'a'..'z' || (layoutKind == KeyboardLayoutKind.PHONE9 && code in '2'..'9')
    val shown = active.snapshot
    return letter &&
        page == null &&
        active.mode == InputMode.CHINESE &&
        active.shiftState == ShiftState.OFF &&
        shown.isComposing &&
        !shown.isAsciiMode &&
        shown.preeditCaretByte == shown.preedit.toByteArray(Charsets.UTF_8).size &&
        ambiguityPicker.phase != AmbiguitySpellingPicker.Phase.LOCKED &&
        takesBackLetters(active)
}

/**
 * Whether Backspace right after a letter restores the composition the letter was typed into. Known
 * only for Songyan's own schemes: others may commit by themselves when a code is full. librime also
 * reopens an earlier choice when Backspace reaches it, so there nothing may be chosen yet.
 */
private fun takesBackLetters(active: InputSession): Boolean =
    active.engine.isNativeImeActive ||
        (active.selectedSchemaID.startsWith(SONGYAN_SCHEMA_PREFIX) && active.snapshot.preeditSelStart == 0)

private const val SONGYAN_SCHEMA_PREFIX = "songyan_"

/** Types the letter of a key that is still down, and remembers the input it gave. */
internal suspend fun KeyboardController.typeOnPress(action: LayoutAction) {
    val before = session?.snapshot?.rawInput
    pressedInput = null
    dispatch(action)
    val shown = session.takeIf { ready }?.snapshot ?: return
    if (before != null && shown.isComposing && shown.rawInput.length == before.length + 1) {
        pressedInput = shown.rawInput
    }
}

/** Takes the letter of [typeOnPress] back, unless the composition has changed since. */
internal suspend fun KeyboardController.takeBackPress() {
    val typed = pressedInput ?: return
    pressedInput = null
    val active = session.takeIf { ready } ?: return
    if (active.snapshot.isComposing && active.snapshot.rawInput == typed) active.tap(KeyAction.Backspace)
}

internal suspend fun KeyboardController.dispatch(
    action: LayoutAction,
    t9FirstKey: Boolean = false,
    pressAt: Double = kana12Now(),
    confirmationIndex: Int? = null,
) {
    ImePerf.keyDispatchStart()
    val traceCookie = System.identityHashCode(action)
    if (android.os.Build.VERSION.SDK_INT >= 29) Trace.beginAsyncSection("Songyan.keyDispatch", traceCookie)
    try {
        val active = session.takeIf { ready }
        // Every key but the kana keys themselves ends the twelve-key model's claim on the
        // composition: what happens next is not the state the model predicted.
        if (action.type != LayoutActionKind.KANA &&
            action.type != LayoutActionKind.KANA_MODIFIER
        ) {
            kana12Reset()
        }
        // Any key but a second space ends the double-space window.
        val spaceArmedAt = doubleSpaceArmedAt
        doubleSpaceArmedAt = DoubleSpacePeriod.NOT_ARMED
        when (action.type) {
            LayoutActionKind.GLOBE -> callbacks.inputMethods.switchToOther()
            LayoutActionKind.PAGE_SWITCH -> {
                val target = action.pageSwitchTarget
                if (target == null || !endLayoutVisit(target)) openPage(target)
            }
            LayoutActionKind.LAYOUT_PAGE_SWITCH -> jumpToPage(action.layoutPageJump)
            LayoutActionKind.MODE_SWITCH ->
                if (action.value == KeyboardPages.SYMBOL_PANEL_MODE) openSymbolPanel() else cycleLayout()
            LayoutActionKind.LANGUAGE_SWITCH -> {
                when (action.languageSwitchBehavior) {
                    LayoutLanguageSwitchBehavior.LETTERS ->
                        if (!endLayoutVisit(LayoutPageTarget.LETTERS)) {
                            page = null
                            render()
                        }
                    LayoutLanguageSwitchBehavior.SYMBOLS -> toggleSymbolMarks()
                    null -> if (page == null) toggleInputMode(active) else toggleSymbolMarks()
                }
            }
            LayoutActionKind.SHIFT -> {
                if (active != null) {
                    active.tapShift()
                }
                render()
            }
            // Never queued as a key, see enqueueKey.
            LayoutActionKind.VOICE, LayoutActionKind.MOVE_CURSOR -> Unit
            LayoutActionKind.CLEAR_INPUT -> {
                lastGlideStrokeLengths.clear()
                settleGlideEnglishCommit()
                active?.discardComposition()
            }
            LayoutActionKind.BACKSPACE -> {
                if (active?.snapshot?.isComposing == true && undoRailChoice(active)) {
                    BackspaceTrace.record(BackspaceTrace.Event.RAIL_CHOICE_UNDONE, composing = true)
                    return
                }
                if (tryUndoGlideOnBackspace(active)) {
                    BackspaceTrace.record(
                        BackspaceTrace.Event.EDITOR_DELETE,
                        composing =
                            active?.snapshot?.isComposing == true,
                    )
                    return
                }
                if (active?.snapshot?.isComposing ==
                    true
                ) {
                    val before = active.snapshot
                    active.tap(KeyAction.Backspace)
                    BackspaceTrace.record(
                        if (active.snapshot !== before) {
                            BackspaceTrace.Event.ENGINE_DELETE
                        } else {
                            BackspaceTrace.Event.ENGINE_NO_CHANGE
                        },
                        composing = true,
                    )
                } else {
                    // A failed dismissal is reported by the session and must not swallow the delete;
                    // only an editor that changed meanwhile stops it.
                    active?.dismissPrediction()
                    if (!fieldStillCurrent()) return
                    BackspaceTrace.record(BackspaceTrace.Event.EDITOR_DELETE)
                    callbacks.delete()
                    noteBackspaceForEnglishWord()
                }
            }
            LayoutActionKind.ENTER -> {
                lastGlideStrokeLengths.clear()
                settleGlideEnglishCommit()
                if (active?.snapshot?.isComposing ==
                    true
                ) {
                    committingRawEnter = true
                    try {
                        if (confirmationIndex == null) {
                            active.tap(KeyAction.Enter)
                        } else {
                            active.selectCandidateAbsolute(confirmationIndex)
                        }
                    } finally {
                        committingRawEnter = false
                    }
                } else {
                    noteCommitForEnglishWord("\n")
                    active?.dismissPrediction()
                    if (!fieldStillCurrent()) return
                    if (callbacks.action() && active != null) updateLiteralContext(active, "\n")
                }
            }
            LayoutActionKind.SPACE -> {
                lastGlideStrokeLengths.clear()
                settleGlideEnglishCommit()
                if (active != null) {
                    typeSpace(active, spaceArmedAt, confirmationIndex)
                } else {
                    callbacks.commit(" ", false)
                }
            }
            LayoutActionKind.CODE -> {
                lastGlideStrokeLengths.clear()
                typePendingGlideSpace(active, action.value.orEmpty())
                val text = action.value ?: return
                // The merged pads' separator only splits a composition; idle, it types nothing.
                if (page == null &&
                    (layoutKind == KeyboardLayoutKind.MERGED14 || layoutKind == KeyboardLayoutKind.MERGED18) &&
                    text == "'" &&
                    active?.snapshot?.isComposing != true
                ) {
                    return
                }
                if (active != null) {
                    // Keep locked syllables across continued digits and `'`, inserting the schema's
                    // delimiter after an alias lock when needed so librime decodes both syllables.
                    prepareLockForContinuedCode(active, text)
                    active.tap(KeyAction.Code(text))
                } else if (policy.ascii) {
                    callbacks.commit(text, selectingCandidate)
                }
            }
            LayoutActionKind.LITERAL -> {
                lastGlideStrokeLengths.clear()
                val text = action.literalValue(asciiMarksNow)
                typePendingGlideSpace(active, text.orEmpty())
                if (text == null) return
                if (t9FirstKey &&
                    layoutKind == KeyboardLayoutKind.PHONE9 &&
                    t9FirstKeyCycles &&
                    page == null &&
                    active?.snapshot?.isComposing != true
                ) {
                    handleT9FirstKey()
                    return
                }
                val delivered = deliveredCommits
                if (active?.mode == InputMode.CHINESE) {
                    if (active.insertLiteral(text)) updateLiteralContext(active, text)
                } else if (active != null) {
                    active.tap(KeyAction.Literal(text))
                } else {
                    callbacks.commit(text, selectingCandidate)
                }
                if (page != null && deliveredCommits != delivered) typedOnSymbolPage = true
                // The row-shaped 123 and symbol pages keep their place until space: marks and
                // digits come in runs. Only the categorised symbol panel returns after one symbol
                // unless locked.
            }
            LayoutActionKind.SYMBOL_LOCK -> toggleSymbolLock()
            // The twelve-key kana actions resolve one row's kana into the engine codes it spells;
            // the cursor key moves the engine's own composition caret without confirming anything.
            LayoutActionKind.KANA -> {
                val rowID = action.value
                if (rowID != null) kana12Row(rowID, pressAt) else kana12Reset()
            }
            LayoutActionKind.KANA_MODIFIER -> kana12Modifier(pressAt)
            LayoutActionKind.CURSOR_LEFT -> kana12CursorLeft()
        }
    } finally {
        if (android.os.Build.VERSION.SDK_INT >=
            29
        ) {
            Trace.endAsyncSection("Songyan.keyDispatch", traceCookie)
        }
        ImePerf.keyDispatched()
    }
    session.takeIf { ready }?.let { enforceLostLearningProtection(it) }
    val mayTriggerTier3 =
        action.type == LayoutActionKind.CODE ||
            action.type == LayoutActionKind.BACKSPACE ||
            action.type == LayoutActionKind.KANA ||
            action.type == LayoutActionKind.KANA_MODIFIER
    if (mayTriggerTier3) {
        scheduleTier3PauseTriggerIfEligible(afterBackspace = action.type == LayoutActionKind.BACKSPACE)
    } else {
        cancelTier3PauseTrigger()
    }
}

// The next key can start composing before the editor reports the new
// selection. Preserve this direct edit in the same order as engine commits.
private suspend fun KeyboardController.updateLiteralContext(
    active: InputSession,
    text: String,
) {
    if (active.mode != InputMode.CHINESE || panelSearch != null) return
    if (policy.suppressesLearning || !fieldStillCurrent()) return
    active.engine.appendEditorText(text)
}
