package app.songyan.ime.ime

import android.media.AudioManager
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import app.songyan.ime.candidate.KeyboardOneHandMode
import app.songyan.ime.ime.panels.QuickSettingChange
import app.songyan.ime.ime.voice.VoiceButton
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.session.InputSession
import app.songyan.ime.layout.KeyboardPageKind
import app.songyan.ime.layout.LayoutAction
import app.songyan.ime.layout.LayoutActionKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The only way into the band row: a view must be a [BarContent], which places its content by the
 * shared rule ([BarContentBox]), so no kind of band content can skip it.
 */
internal fun <V> KeyboardController.addBandContent(view: V) where V : View, V : BarContent {
    bandRow.addView(view, FrameLayout.LayoutParams(-1, -2))
}

/** Connects the views, the panels and the candidate bar to the controller; runs once from its init. */
internal fun KeyboardController.wireViews() {
    rowHeightDp = KeyboardPalette.from(context).tokens.rowHeightDp
    recomputeReadingRow()
    addBandContent(inlineSuggestions)
    addBandContent(candidates)
    // Above the candidates, whose strip leaves a cell free for the microphone.
    addBandContent(toolbar)
    inlineSuggestions.visibility = View.GONE
    inlineSuggestions.onChanged = { syncBand() }
    copiedChipSource?.onChanged = { syncBand() }
    toolbar.onChipPaste = { chip ->
        if (chip.kind == ToolbarChipKind.UNDO_COMMIT) {
            enqueue { undoLastCommit() }
        } else {
            copiedChipSource?.used()
            if (chip.kind == ToolbarChipKind.MEDIA) {
                callbacks.commitContent(
                    chip.mediaUri.orEmpty(),
                    chip.mediaMimeType.orEmpty(),
                    toolbar.chipDisplayText(chip),
                )
            } else {
                insertText(chip.text)
            }
            syncBand()
        }
    }
    toolbar.onChipDismiss = { chip ->
        if (chip.kind == ToolbarChipKind.UNDO_COMMIT) {
            clearCommitUndo()
        } else {
            copiedChipSource?.dismiss()
            syncBand()
        }
    }
    readingRow.visibility = View.GONE
    barRow.addView(readingRow, LinearLayout.LayoutParams(-1, -2))
    barRow.addView(bandRow, LinearLayout.LayoutParams(-1, -2))
    candidates.visibility = View.GONE
    content.addView(barRow, LinearLayout.LayoutParams(-1, -2))
    content.addView(keyboard, LinearLayout.LayoutParams(-1, -2))
    content.addView(menu, LinearLayout.LayoutParams(-1, -2))
    shell.onSwapSide = {
        val other =
            if (oneHandMode ==
                KeyboardOneHandMode.LEFT
            ) {
                KeyboardOneHandMode.RIGHT
            } else {
                KeyboardOneHandMode.LEFT
            }
        scope.launch { preferences?.setOneHand(other.wire) }
    }
    shell.onRestore = { scope.launch { preferences?.setOneHand(KeyboardOneHandMode.OFF.wire) } }
    shell.onNarrowScaleChanged = { keyboard.narrowLabelScale = it }
    shell.onWidthPercentCommit = { pct -> scope.launch { preferences?.setOneHandWidthPercent(pct) } }
    shell.onWidthChanged = { syncToolbar() }
    // Global wide-screen side margins are owned by OneHandShell so the bar, keys and panels align.
    keyboard.sideMarginPerMille = 0
    shell.onSideMarginApplied = { keyboard.appliedOuterSideMarginDp = it }
    keyboard.onAction = { action ->
        candidates.dismissPopup()
        enqueueKey(action)
    }
    keyboard.typesOnPress = { action -> typesOnPress(action) }
    keyboard.onTypeOnPress = { action ->
        candidates.dismissPopup()
        enqueuePress { typeOnPress(action) }
    }
    keyboard.onTakeBack = { enqueuePress { takeBackPress() } }
    keyboard.onTouchOffset = { ch, dxPct, dyPct ->
        recordTouchOffset(ch, dxPct, dyPct)
    }
    keyboard.onGlideBegin = {
        handleGlideBegin()
    }
    keyboard.onGlideUpdate = { points, keyCenters ->
        handleGlideUpdate(points, keyCenters)
    }
    keyboard.onGlideCancel = {
        handleGlideCancel()
    }
    keyboard.onGlideFinish = { points, keyCenters ->
        candidates.dismissPopup()
        handleGlideFinish(points, keyCenters)
    }
    keyboard.onT9FirstKey = { action ->
        candidates.dismissPopup()
        enqueueKey(action, t9FirstKey = true)
    }
    // The twelve-key kana surface reports one gesture per press; the press time is read here, on
    // the UI thread, so a queued press keeps the user's own tap timing.
    keyboard.onKana12Action = { action ->
        candidates.dismissPopup()
        handleKana12(action)
    }
    // A held key repeats through the queue, so each step is checked again when it runs: one queued
    // for a hold that has since ended types nothing.
    keyboard.onRepeatAction = { action, stillHeld ->
        enqueueRepeat(stillHeld) { dispatch(action) }
    }
    keyboard.onPopupChanged = { syncBackOwnership() }
    keyboard.onBoardScaleChanged = {
        candidates.boardScale = it
        sideCandidates.boardScale = it
    }
    sideCandidates.visibility = View.GONE
    sideSwap.visibility = View.GONE
    // Above the column, below the popups: the side column sits over the key area's blank side.
    frame.addView(sideCandidates, 1, FrameLayout.LayoutParams(0, 0))
    frame.addView(sideSwap, 2, FrameLayout.LayoutParams(0, 0))
    keyboard.onSideCandidates = { rect, plan -> placeSideCandidates(rect, plan) }
    // The column and its swap button live above the whole keyboard, so they leave with the key
    // area: a panel or the menu that covers it must not have them drawn on top.
    keyboard.onShownChanged = { syncSideViews() }
    sideSwap.setOnClickListener {
        val next = keyboard.nineKeyCandidateSide.mirrored
        keyboard.nineKeyCandidateSide = next
        scope.launch { preferences?.setNineKeyCandidateSide(next.wire) }
    }
    sideCandidates.onPopupChanged = { syncBackOwnership() }
    sideCandidates.onPressFeedback = { feedback.press(sideCandidates) }
    sideCandidates.onHoldFeedback = { feedback.hold(sideCandidates) }
    wireCandidateChoices(sideCandidates)
    candidates.onPopupChanged = { syncBackOwnership() }
    candidates.onUndoCommit = { enqueue { undoLastCommit() } }
    keyboard.onDoubleShift = {
        enqueue {
            val active = session.takeIf { ready }
            if (active != null) {
                active.doubleTapShift()
            }
            render()
        }
    }
    keyboard.onCursor = { delta ->
        // Cursor mode. While a spelling is composed the drag walks the engine's caret through it,
        // so a letter can be fixed in the middle ("lu'di" to "lue'di") without retyping; the caret
        // stops at either end rather than confirming the composition. Otherwise it moves the
        // editor's caret.
        revertLiveGlide()
        clearCommitUndo()
        enqueue {
            // A caret move is never the state the kana model predicted.
            kana12Reset()
            lastGlideStrokeLengths.clear()
            val active = session.takeIf { ready }
            when {
                active == null -> callbacks.moveCursor(delta)
                active.snapshot.isComposing -> active.moveCompositionCaret(delta)
                else -> active.moveCursor(delta)
            }
            resetEnglishWord()
        }
    }
    // Swipe left on Delete selects before the caret and deletes on release. Every step goes through
    // the queue so it runs behind the press's own delete; a step is dropped when a later count has
    // replaced it, since only the latest selection matters.
    keyboard.deleteSwipeAvailable = { callbacks.swipeSelectAvailable() }
    keyboard.deleteSwipeReach = { callbacks.swipeSelectReach() }
    keyboard.onDeleteSwipeBegin = {
        swipeSelectLatest = 0
        enqueue { if (fieldStillCurrent()) callbacks.swipeSelectBegin() }
    }
    keyboard.onDeleteSwipe = { count ->
        swipeSelectLatest = count
        enqueue { if (fieldStillCurrent() && count == swipeSelectLatest) callbacks.swipeSelectTo(count) }
    }
    keyboard.onDeleteSwipeEnd = { delete ->
        enqueue {
            if (fieldStillCurrent()) {
                callbacks.swipeSelectEnd(delete)
                if (delete) resetEnglishWord()
            }
        }
    }
    keyboard.onLanguageMenu = { openKeyboardMenu() }
    keyboard.onPickInputMethod = { callbacks.inputMethods.pick() }
    keyboard.onSymbolPanel = { openSymbolPanel() }
    readingRow.onChoice = { index, label ->
        session?.engine?.bumpNativeImeGenerationHint()
        enqueue { applyRailChoice(index, label) }
    }
    candidates.onReading = { index, label ->
        session?.engine?.bumpNativeImeGenerationHint()
        enqueue { applyRailChoice(index, label) }
    }
    keyboard.onRailChoice = { position, label ->
        session?.engine?.bumpNativeImeGenerationHint()
        enqueue { applyRailChoice(position, label) }
    }
    keyboard.popupLayer = popupLayer
    keyboard.composing = { session?.snapshot?.isComposing == true }
    // Pending raw input counts as typing for the caret-drag choice only: holds and delete keep
    // their own composing contract.
    keyboard.typing = { session?.snapshot?.let { it.isComposing || it.rawInput.isNotEmpty() } == true }
    keyboard.cursorDragIdle = {
        !menuOpen &&
            panels?.isShowing != true &&
            panelSearch == null &&
            page != KeyboardPageKind.SYMBOLS &&
            !candidates.expanded &&
            !candidates.popupOpen &&
            candidates.pressed == null &&
            !selectingCandidate
    }
    keyboard.onReleaseFeedback = { feedback.release(keyboard) }
    candidates.onPressFeedback = { feedback.press(candidates) }
    candidates.onHoldFeedback = { feedback.hold(candidates) }
    readingRow.onPressFeedback = { feedback.press(readingRow) }
    toolbar.onPressFeedback = { feedback.press(toolbar) }
    keyboard.onFeedback = { action, kind ->
        val sound =
            when (action.type) {
                LayoutActionKind.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
                LayoutActionKind.BACKSPACE -> AudioManager.FX_KEYPRESS_DELETE
                LayoutActionKind.ENTER -> AudioManager.FX_KEYPRESS_RETURN
                else -> AudioManager.FX_KEYPRESS_STANDARD
            }
        when (kind) {
            FeedbackKind.PRESS -> feedback.press(keyboard, sound)
            FeedbackKind.REPEAT -> feedback.repeat(keyboard, sound)
            FeedbackKind.HOLD -> feedback.hold(keyboard)
            FeedbackKind.TICK -> feedback.tick(keyboard)
        }
    }
    toolbar.onVoiceStatusChanged = {
        syncBand()
        voiceReviewPanel?.syncWordRow()
    }
    toolbar.voiceButton =
        VoiceButton(
            toolbar,
            scope,
            voiceInput,
            holdDelay = { keyboard.longPressDelayMs() },
            feedback = { feedback.hold(toolbar) },
        )
    keyboard.voicePress = toolbar.voiceButton
    toolbar.onAction = { action ->
        when (action) {
            ToolbarView.Action.CLIPBOARD -> openClipboardPanel()
            ToolbarView.Action.INPUT_METHODS -> openKeyboardMenu()
            ToolbarView.Action.ONE_HAND -> toggleOneHand()
            ToolbarView.Action.EMOJI -> openEmojiPanel()
            ToolbarView.Action.EDIT -> openEditPanel()
            ToolbarView.Action.TOOLS -> openToolPanel()
            ToolbarView.Action.SETTINGS -> openKeyboardSettingsPanel()
            ToolbarView.Action.HIDE -> callbacks.hideKeyboard()
            ToolbarView.Action.SWITCH_INPUT_METHOD -> callbacks.inputMethods.switchToOther()
            ToolbarView.Action.VOICE_INPUT -> voiceInput.onPressed()
            ToolbarView.Action.VOICE_UNDO -> voiceInput.undo()
        }
    }
    toolbar.onNoticeItem = { item ->
        when (item) {
            ToolbarView.NoticeItem.RETRY -> callbacks.engineNoticeAction(EngineNoticeAction.RETRY)
            ToolbarView.NoticeItem.SETTINGS -> callbacks.engineNoticeAction(EngineNoticeAction.SETTINGS)
            ToolbarView.NoticeItem.SWITCH_INPUT_METHOD -> callbacks.inputMethods.switchToOther()
        }
    }
    candidates.expandedHeight = {
        val fallback = (keyAreaHeightDp * context.resources.displayMetrics.density).toInt()
        bandRow.height + (keyboard.height.takeIf { it > 0 } ?: fallback)
    }
    candidates.onBackspace = {
        BackspaceTrace.record(BackspaceTrace.Event.CANDIDATE_BAR_DELETE, composing = true)
        enqueueKey(LayoutAction(LayoutActionKind.BACKSPACE))
    }
    // The expanded grid's held Delete repeats like a held key: the view's hold check (which also
    // stops at the end of the composition it started in) runs again when each step does.
    candidates.onRepeatBackspace = { stillHeld ->
        BackspaceTrace.record(BackspaceTrace.Event.CANDIDATE_BAR_DELETE, composing = true)
        enqueueRepeat(stillHeld) { dispatch(LayoutAction(LayoutActionKind.BACKSPACE)) }
    }
    candidates.onRetype = { enqueueKey(LayoutAction(LayoutActionKind.CLEAR_INPUT)) }
    wireCandidateChoices(candidates)
    candidates.onExpanded = {
        if (!barOnly) keyboard.visibility = if (it) View.GONE else View.VISIBLE
        syncBand()
        syncBackOwnership()
    }
    menu.onSchema = { id -> enqueue { chooseSchema(id) } }
    menu.onKeyboard = { keyboard -> enqueue { chooseKeyboard(keyboard) } }
    menu.onSwitch = { name, on -> applyQuickSetting(QuickSettingChange.EngineOption(name, on)) }
    menu.onQuickContent = { openQuickContentPanel() }
    menu.onKeyboardSettings = { openKeyboardSettingsPanel() }
    menu.onEmoji = { openEmojiPanel() }
    menu.onEdit = { openEditPanel() }
    menu.onOneHand = {
        closeKeyboardMenu()
        toggleOneHand()
    }
    menu.onClose = { closeKeyboardMenu() }
    menu.onSwitchInputMethod = {
        closeKeyboardMenu()
        callbacks.inputMethods.switchToOther()
    }
    menu.onPickInputMethod = {
        closeKeyboardMenu()
        callbacks.inputMethods.pick()
    }
    menu.onVoiceInput = {
        closeKeyboardMenu()
        callbacks.inputMethods.startVoice()
    }
    menu.onExtensionPanel = { packageName ->
        closeKeyboardMenu()
        onOpenExtensionPanel(packageName)
    }
    menu.onPressFeedback = { feedback.press(menu) }
    observePreferences()
    observeKana12Preferences()
    observeLayoutCatalog()
}

internal suspend fun InputSession.findAfterRefresh(
    shown: EngineSnapshot,
    text: String,
    comment: String,
    absoluteIndex: Int,
): Int? {
    val now = snapshot
    if (!now.isComposing || now.schemaID != shown.schemaID || now.rawInput != shown.rawInput) return null
    val size = now.pageSize
    CandidateRelease.relocate(text, comment, now.candidates)?.let { return now.pageIndex * size + it.index }
    // The expanded grid reads beyond the engine's current page. A word near a page boundary
    // can cross it during rescoring. One bounded, read-only lookup leaves the highlight intact.
    if (size <= 0 || !supportsReadOnlyBrowsing) return null
    val start = (absoluteIndex - size).coerceAtLeast(0)
    val nearby = engine.readCandidates(start, size * 2 + 1)
    val match = CandidateRelease.relocate(text, comment, nearby) ?: return null
    return start + nearby.indexOf(match)
}

/**
 * What a candidate bar's touches do: load the next page, forget a word, choose a candidate or one of
 * its characters. The main bar and the 9-key side column each run their own list, so each answers
 * to its own revision and pages.
 */
internal fun KeyboardController.wireCandidateChoices(bar: CandidateBarView) {
    bar.onTouchInteraction = {
        session?.engine?.bumpNativeImeGenerationHint()
    }
    bar.onLoadMore = { revision, page ->
        val compositionRevision = session?.compositionRevision
        enqueue {
            val active = session.takeIf { ready }
            if (active == null ||
                revision != bar.revision ||
                active.compositionRevision != compositionRevision
            ) {
                bar.loadFailed(revision)
                return@enqueue
            }
            if (page == CandidatePages.FILTERED_READ_PAGE) {
                if (!readingFilterShowing(active)) {
                    bar.loadFailed(revision)
                    return@enqueue
                }
                val before = readingFilter.matches.size
                try {
                    loadMoreFilteredReadings(active, compositionRevision)
                } catch (error: CancellationException) {
                    bar.abandonLoad()
                    throw error
                }
                if (active.compositionRevision != compositionRevision || revision != bar.revision) {
                    bar.abandonLoad()
                    return@enqueue
                }
                val grew = readingFilter.matches.size > before
                val more = readingFilter.hasMore && !readingFilter.readFailed
                bar.finishFilteredLoad(revision, grew = grew, hasMore = more)
                if (grew || !more) render()
                return@enqueue
            }
            try {
                bar.appendPage(revision, page, active.readCandidatePage(page))
            } catch (error: CancellationException) {
                bar.abandonLoad()
                throw error
            } catch (error: Exception) {
                bar.loadFailed(revision)
            }
        }
    }
    bar.onDeleteWord = { request ->
        val compositionRevision = session?.compositionRevision
        enqueue {
            val active = session.takeIf { ready }
            if (active == null) return@enqueue
            // The list moved on since the long press: deleting by position would hit another word.
            if (request.revision != bar.revision || active.compositionRevision != compositionRevision) {
                return@enqueue
            }
            val gone = active.deleteCandidate(request.absoluteIndex, request.text)
            // Same code, same first page, but later pages shifted: the strip must not keep old indices.
            bar.listChanged()
            bar.flash(
                context.getString(
                    if (gone) R.string.ime_candidate_delete_word_done else R.string.ime_candidate_delete_word_kept,
                    request.text,
                ),
            )
        }
    }
    bar.onCandidate = onCandidate@{ choice ->
        if (bar.suggestionRow && liveGlideEnglishActive) return@onCandidate
        session?.engine?.bumpNativeImeGenerationHint()
        cancelTier3PauseTrigger()
        if (session?.snapshot?.isPrediction == true) clearCommitUndo()
        abandonLiveGlide()
        val revision = session?.compositionRevision
        val suggested = bar.suggestionRow
        val shown = if (choice.absoluteIndex >= 0) menuDuringRefresh() else null
        enqueue {
            // Every candidate selection ends the composition the kana model claimed a tail of.
            kana12Reset()
            lastGlideStrokeLengths.clear()
            if (suggested) {
                if (panelSearch !=
                    null
                ) {
                    selectPanelSearchResult(choice.index, choice.text)
                } else {
                    selectEnglishSuggestion(choice.text)
                }
                ImePerf.commitDone()
                return@enqueue
            }
            val active = session
            if (active == null) {
                ImePerf.commitDone()
                return@enqueue
            }
            val sameList = choice.revision == bar.revision
            val shownIsCurrent = sameList && active.compositionRevision == revision
            // A queued key the engine handled by itself (a page key, a moved highlight) leaves the
            // list as it was: a candidate of a paged list is still addressed by its absolute index,
            // whatever page the engine is on now.
            val sameListAbsolute = sameList && choice.absoluteIndex >= 0
            val snap = active.snapshot
            val target: Int? =
                when {
                    !shownIsCurrent && !snap.isComposing && !snap.isPrediction -> null
                    shown != null -> active.findAfterRefresh(shown, choice.text, choice.comment, choice.absoluteIndex)
                    sameListAbsolute -> choice.absoluteIndex
                    shownIsCurrent -> choice.index
                    // A queued key already moved the engine on: the cell can now hold another word.
                    else -> CandidateRelease.relocate(choice.text, choice.comment, snap.candidates)?.index
                }
            if (target != null && !(policy.suppressesPrediction && active.snapshot.isPrediction)) {
                settleGlideEnglishCommit()
                selectingCandidate = true
                try {
                    ImePerf.commitRunStart()
                    if (shown != null || sameListAbsolute || (shownIsCurrent && candidatesFiltered)) {
                        active.selectCandidateAbsolute(target)
                    } else {
                        active.selectCandidate(target)
                    }
                } finally {
                    selectingCandidate = false
                }
            }
            ImePerf.commitDone()
        }
    }
    bar.onCandidateCharacter = { pick ->
        // Stop a decoding glide preview now, so it cannot queue a composition update that moves the
        // revision on and drops this pick.
        abandonLiveGlide()
        val revision = session?.compositionRevision
        enqueue {
            val active = session.takeIf { ready }
            if (active != null &&
                (pick.revision != bar.revision || active.compositionRevision != revision)
            ) {
                // Newer queued input already moved the composition on: taking a character of the
                // old strip would overwrite it, so the pick is dropped.
                return@enqueue
            }
            // Taking one character of a candidate replaces the composition rather than appending
            // to it. The commit lands first, while the editor still has the marked region, so
            // commitText replaces that region; clearing the engine composition first would make
            // finishComposingText publish the half-typed spelling as real text.
            kana12Reset()
            lastGlideStrokeLengths.clear()
            settleGlideEnglishCommit()
            callbacks.commit(pick.text, false)
            active?.discardComposition()
            render()
        }
    }
}

/**
 * Lays the 9-key side column and its swap button over the blank side of the key area, where the
 * keyboard put them ([rect] in the keyboard's own pixels), or hides them.
 */
internal fun KeyboardController.placeSideCandidates(
    rect: android.graphics.RectF?,
    plan: app.songyan.ime.candidate.NineKeySideCandidatePlan?,
) {
    val shown = rect != null && plan != null
    sideCandidatesShown = shown
    syncSideViews()
    if (rect != null && plan != null) {
        val density = context.resources.displayMetrics.density
        val left = keyboard.left + rect.left
        val top = content.top + keyboard.top + rect.top
        sideCandidates.sideRowPx = rect.height() / KeyboardView.PHONE_ROWS
        sideCandidates.layoutParams =
            FrameLayout.LayoutParams(rect.width().toInt(), rect.height().toInt()).apply {
                leftMargin = left.toInt()
                topMargin = top.toInt()
            }
        val strip = (plan.stripWidth * density).toFloat()
        val swapLeft =
            if (plan.side == app.songyan.ime.candidate.NineKeyCandidateSide.LEFT) left + rect.width() else left - strip
        val target = (48 * density).toInt()
        sideSwap.layoutParams =
            FrameLayout.LayoutParams(strip.toInt(), target).apply {
                leftMargin = swapLeft.toInt()
                topMargin = (top + rect.height() / 2 - target / 2).toInt()
            }
    }
    render()
}

/** Shows the 9-key side column and its swap button while the keyboard places them and its keys show. */
internal fun KeyboardController.syncSideViews() {
    val visible = if (sideCandidatesShown && keyboard.visibility == View.VISIBLE) View.VISIBLE else View.GONE
    sideCandidates.visibility = visible
    sideSwap.visibility = visible
}
