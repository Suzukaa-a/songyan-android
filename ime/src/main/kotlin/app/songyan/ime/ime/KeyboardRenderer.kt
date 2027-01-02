package app.songyan.ime.ime

import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import app.songyan.ime.keyboard.display.ChosenReadings
import app.songyan.ime.keyboard.display.CompositionText
import app.songyan.ime.keyboard.display.ReadingInputCoverage
import app.songyan.ime.keyboard.display.SentenceSpelling
import app.songyan.ime.keyboard.engine.Candidate
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.keyboard.engine.InputLanguage
import app.songyan.ime.keyboard.engine.InputSchemeFamily
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.keyboard.session.InputMode
import app.songyan.ime.keyboard.session.InputSession
import app.songyan.ime.keyboard.session.sourceAlphabet
import app.songyan.ime.keyboard.support.CommitUndoPolicy
import app.songyan.ime.keyboard.support.ShiftState
import app.songyan.ime.layout.BuiltinLayouts
import app.songyan.ime.layout.CompactSpellingLayout
import app.songyan.ime.layout.GeneratedLayouts
import app.songyan.ime.layout.KeyboardCompositionKey
import app.songyan.ime.layout.KeyboardPageKind
import app.songyan.ime.layout.LayoutDefinition
import app.songyan.ime.layout.LayoutInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun KeyboardController.render() {
    val active = session.takeIf { ready }
    val snapshot = active?.snapshot ?: EngineSnapshot()
    if (snapshot.isComposing) {
        lastComposingRawInput = snapshot.rawInput
        pendingCommitForUndo = null
        clearCommitUndo()
    } else {
        val pending = pendingCommitForUndo
        pendingCommitForUndo = null
        lastComposingRawInput = ""
        if (pending != null && commitUndoEnabled) {
            armCommitUndo(
                CommitUndoPolicy.offer(
                    committedText = pending.first,
                    rawInput = pending.second,
                    wasComposing = true,
                    nowComposing = false,
                    isEnglish = englishInput,
                    isPrivate = policy.privateInput || privateDirectInput,
                    nowMs = SystemClock.uptimeMillis(),
                ),
            )
        }
    }
    if (active != null && englishSuggestionsActive(active) && englishProbeSource != active.selectedSchemaID) {
        probeEnglishSuggestions(active)
    }
    val suggestions = panelSearchRow(snapshot) ?: englishSuggestionRow(active, snapshot)
    candidates.suggestionRow = suggestions != null && !suggestions.fromEngine
    val visible =
        when {
            suggestions != null -> suggestions.snapshot
            policy.suppressesPrediction && snapshot.isPrediction -> snapshot.copy(candidates = emptyList())
            else -> snapshot
        }
    val marked = compositionText(active, snapshot)
    lastMarked = marked
    // The cached profile of the running scheme decides the glyph forms of the bar, the keys and
    // the composing text; it is read once here and never recomputed on the key path.
    val language = active?.inputLanguage?.language ?: InputLanguage.ZH_HANS
    candidates.language = language
    // A chosen reading narrows what the bar lists to the real candidates that read that way.
    candidatesFiltered = readingFilterShowing(active)
    // Only the engine's own menu is read further page by page; suggestions and a reading filter's
    // matches are shown as they are.
    val shownSnapshot = if (candidatesFiltered) filteredSnapshot(visible) else visible
    val filteredMore = candidatesFiltered && active != null && readingFilter.hasMore && !readingFilter.readFailed
    candidates.update(
        shownSnapshot,
        browsable = suggestions == null && !candidatesFiltered,
        filteredHasMore = filteredMore,
    )
    if (sideCandidatesShown) {
        sideCandidates.language = language
        sideCandidates.update(
            shownSnapshot,
            browsable = suggestions == null && !candidatesFiltered,
            filteredHasMore = filteredMore,
        )
    }
    // Idle, the band shows the toolbar; a composition (or a notice) takes it back for candidates,
    // unless the 9-key side column shows them.
    val idle =
        sideCandidatesShown ||
            (!visible.isComposing && visible.candidates.isEmpty() && candidates.status == null)
    bandIdle = idle
    restToolbar(idle)
    // A composition ends the suggestions of the field: the system sends new ones when they apply.
    if (!idle) inlineSuggestions.clear()
    syncBand()
    if (dispatchGeneration == generation &&
        active != null
    ) {
        callbacks.preedit(if (snapshot.isComposing) marked else "", language)
    }
    val english = englishInput
    syncGlideAvailability()
    val currentPage = if (policy.numeric) KeyboardPageKind.NUMERIC else page
    val marksAscii = asciiMarksNow
    val catalog = KeyboardLayoutCatalog.snapshot.value
    val config =
        KeyboardPages.Config(
            catalogRevision = catalog.revision,
            pairing = catalog.registry.composition(compositionKey(), layoutFamilies()),
            layout = layoutKind,
            microsoftIngHint =
                if (layoutKind == KeyboardLayoutKind.QWERTY26 &&
                    active != null &&
                    GeneratedLayouts.usesMicrosoftIng(active.selectedSchemaID, active.sourceAlphabet)
                ) {
                    microsoftIngHint
                } else {
                    null
                },
            englishDirectInput = english,
            symbolMarksAscii = marksAscii,
            languageSwitch = !policy.ascii && !privateDirectInput,
            lettersReachable = !policy.numeric,
            field = policy.fieldKind,
            showsGlobe = showsSwitchKey,
            jumpLayouts = jumpableLayouts(),
            everydayMarksPage = everydayMarksPage,
            inputLanguage = language,
        )
    val faces =
        KeyboardFaces(
            english = english,
            page = currentPage,
            symbolMarksAscii = marksAscii,
            phone = layoutKind == KeyboardLayoutKind.PHONE9,
            symbolLocked = symbolLock,
            language = language,
            // Only a language whose space key names the open composition tells the faces about it:
            // otherwise every word would relabel the whole page twice for nothing.
            composing = visible.isComposing && keyNames.spaceFollowsComposition(language),
            mainLayoutId = mainDefinition().id,
            // A composition takes the space bar back: it names what space does next.
            switchNotice = if (switchNotice && !visible.isComposing) menu.currentSchemaLabel() else null,
        )
    val shiftState = active?.shiftState
    val shiftActive = shiftState != null && shiftState != ShiftState.OFF
    val locked = shiftState == ShiftState.LOCKED
    // A number, phone or date editor types on its own dial pad: the generic ten-column symbol page
    // makes the digits the user actually needs the hardest keys to hit. Nothing is composed there,
    // so the candidate bar gives its row back.
    val dialPad = EditorDigitLayouts.pad(policy.numericKind, policy.numberFlags, policy.dateTimeFlags, phoneSymbols)
    if ((dialPad != null) != dialPadShown) {
        dialPadShown = dialPad != null
        if (!menuOpen) candidates.visibility = if (dialPadShown) View.GONE else View.VISIBLE
    }
    updateReadingSurface(active, dialPad != null)
    if (dialPad != null) {
        clearRail()
        keyboard.extraRows = 0
        keyboard.syllableHints = emptyMap()
        keyboard.updateDial(dialPad, enterLabel(), faces)
        return
    }
    // A 123 page the user authored replaces the shell's digit pad, as it does on every other layout.
    val phonePage =
        currentPage == null ||
            (currentPage == KeyboardPageKind.NUMERIC && !KeyboardPages.pairsAuthoredNumericPage(config))
    // A nine-key layout the shell cannot draw (an author broke its telephone structure) is drawn as
    // rows with the generated bottom row, like any other layout; the digit pad does not read it.
    val phoneDefinition = if (layoutKind == KeyboardLayoutKind.PHONE9) mainDefinition() else null
    // The unchanged keypad preset is the shell's digit pad on every layout and in either language.
    val keypadPage = currentPage == KeyboardPageKind.NUMERIC && KeyboardPages.pairsKeypadPreset(config)
    val phoneShell =
        keypadPage ||
            (
                phoneDefinition != null &&
                    !english &&
                    phonePage &&
                    (currentPage != null || PhoneKeypadLayout.draws(phoneDefinition))
            )
    t9FirstKeyCycles =
        phoneShell &&
        currentPage == null &&
        phoneDefinition != null &&
        PhoneKeypadLayout.cyclesFirstKey(phoneDefinition)
    if (phoneShell) {
        val names = keyNames.chinese()
        val items =
            if (currentPage == null && snapshot.isComposing) {
                railItems()
            } else {
                emptyList()
            }
        // A key that changed the typed input starts the column over at once, before the refreshed
        // readings land; that refresh, a page read or a highlight move keeps the finger's scroll.
        val input = snapshot.rawInput.takeIf { snapshot.isComposing }
        if (input != railEpochInput) {
            railEpochInput = input
            railEpoch += 1
        }
        // The shell draws no digit row of a password field, so it keeps its own height.
        keyboard.extraRows = 0
        keyboard.syllableHints = emptyMap()
        keyboard.updatePhone(
            config =
                PhoneKeypadLayout.Config(
                    width = 0f,
                    height = keyAreaHeightDp,
                    numeric = currentPage == KeyboardPageKind.NUMERIC,
                    composing = snapshot.isComposing,
                    asciiPunctuation = marksAscii,
                    savedQuickSymbols = t9QuickSymbols,
                    languageSwitch = !policy.ascii && !privateDirectInput,
                    lettersReachable = !policy.numeric,
                    definition = phoneDefinition ?: PhoneKeypadLayout.BUNDLED,
                    showsGlobe = showsSwitchKey,
                    labels =
                        PhoneKeypadLayout.Labels(
                            page = names.getString(R.string.ime_numbers),
                            language = keyNames.languageKeyDrawn(language) ?: "中/英",
                            space = faces.switchNotice ?: keyNames.space(language, visible.isComposing),
                            symbols = keyNames.symbolPageDrawn(language),
                            back = keyNames.returnToLettersDrawn(language, english),
                            zero = "0",
                            enter = enterLabel(),
                            clear = names.getString(R.string.ime_clear),
                            delete = context.getString(R.string.ime_glyph_delete),
                        ),
                ),
            shift = shiftActive,
            enterLabel = enterLabel(),
            locked = locked,
            faces = faces,
            // The whole list: the view scrolls it, so a drag never waits on the engine.
            railChoices = items.map { it.label },
            railSelected = items.count { it.selected },
            railEpoch = railEpoch,
        )
        if (phoneDefinition != null) scheduleReadingRail(active, snapshot) else clearRail()
        return
    }
    if (layoutKind.showsReadings && !english && currentPage == null) {
        scheduleReadingRail(active, snapshot)
    } else {
        clearRail()
    }
    // Only the letter page of a password field draws the digit row; 123 and symbols keep their
    // own height instead of stretching four rows into five.
    keyboard.extraRows = if (policy.fieldKind == FieldKind.PASSWORD && currentPage == null) 1 else 0
    keyboard.syllableHints =
        if (currentPage == null && active?.mode == InputMode.CHINESE) {
            KeyboardPages.syllableHints(config, shuangpinHints)
        } else {
            emptyMap()
        }
    keyboard.update(
        definition = KeyboardPages.definition(currentPage, config),
        rails = KeyboardPages.rails(currentPage, config),
        shift = shiftActive,
        enterLabel = enterLabel(),
        locked = locked,
        faces = faces,
        swipe = mergedSwipe.takeUnless { english || currentPage != null },
    )
}

/**
 * What the field and the candidate bar show for the composition: a compact layout's key code is
 * spelled out (see [CompositionText]); a 26-key preedit is shown as the engine wrote it.
 */
internal fun KeyboardController.compositionText(
    active: InputSession?,
    snapshot: EngineSnapshot,
): String {
    if (!snapshot.isComposing) return ""
    // Native songyan_ime emits canonical syllable/CSW preedit directly for both 26-key and 9-key.
    if (active?.engine?.isNativeImeActive == true && active.mode == InputMode.CHINESE) {
        return snapshot.preedit
    }
    val compact = active?.compactSpellingLayout == true && active.mode == InputMode.CHINESE
    // Every key of a 26-key layout is one letter of the input, so the engine's preedit is exactly
    // what was typed (double pinyin included: `ni'hc`, not the reading `ni hao`). Showing anything
    // else breaks the one-press-one-change link Delete and the user's own apostrophes rely on.
    if (!compact) return snapshot.preedit
    val keyMap =
        readingKeyMaps.getOrPut(
            layoutKind,
        ) { CompactSpellingLayout.readingKeyMap(mainDefinition()) }
    val exact = exactTokenLetters()
    val shown = ChosenReadings.shown(snapshot, ambiguityPicker.chosenReadings)
    filteredSpelling(active, shown, keyMap, exact)?.let { return it }
    return CompositionText.marked(
        shown,
        compactLayout = true,
        readingKeyMap = keyMap,
        exactLetters = exact,
        readings = pageReadings,
        knownReadings = knownReadings,
    )
}

/**
 * The field follows the reading filter's first match, because that is what space commits: its
 * reading, trimmed to what was typed. Only a preedit whose highlight reaches the end is replaced; a
 * Chinese preview or a mid-way highlight keeps the engine's text.
 */
private fun KeyboardController.filteredSpelling(
    active: InputSession?,
    snapshot: EngineSnapshot,
    keyMap: Map<Char, Char>,
    exact: Map<Char, Char>,
): String? {
    if (!readingFilterShowing(active)) return null
    // The engine's own display value spells its highlight, which is not the candidate that space
    // commits while a reading is chosen, so it is replaced like a plain pinyin preedit.
    if (snapshot.preedit.any { it.code >= 0x80 }) return null
    if (snapshot.preeditSelEnd < snapshot.preedit.toByteArray(Charsets.UTF_8).size) return null
    val path =
        readingFilter.matches
            .firstOrNull()
            ?.readingPaths
            ?.firstOrNull(readingFilter::startsWithPrefix) ?: return null
    val joiner = if (snapshot.hidesNumericTransportCode) SentenceSpelling.SEPARATOR else " "
    return ReadingInputCoverage.of(snapshot.rawInput, keyMap, exact)?.typedText(path, joiner)
}

/** The candidate bar's view while a reading is chosen: the matches, numbered by their absolute index. */
internal fun KeyboardController.filteredSnapshot(base: EngineSnapshot): EngineSnapshot {
    val matches = readingFilter.matches
    return base.copy(
        candidates = matches.map { Candidate(it.index, it.text, it.comment, it.selectKey, it.selectLabel) },
        highlightedIndex = matches.firstOrNull()?.index ?: -1,
        pageIndex = 0,
        pageSize = 0,
        isLastPage = true,
    )
}

/**
 * The pairing key of the running keyboard: the input method, the shape, and the layout the user's
 * keyboard names while the keyboard is on that keyboard's shape.
 */
internal fun KeyboardController.compositionKey(): KeyboardCompositionKey =
    KeyboardCompositionKey(
        schemaId,
        LayoutInput.Builtin.fromWire(layoutKind.wire) ?: LayoutInput.Builtin.QWERTY26,
        preferredLayoutDefinitionId.takeIf { layoutKind == preferredLayout },
    )

/** The main layout last resolved, with what it was resolved for; the renderer asks after every key. */
internal class MainDefinitionMemo(
    val revision: Long,
    val kind: KeyboardLayoutKind,
    val schemaId: String,
    val layoutId: String?,
    val family: InputSchemeFamily,
    val definition: LayoutDefinition,
)

/** The main layout the keyboard draws: the one its keyboard names, the pairing's choice, or the bundled preset of this shape. */
internal fun KeyboardController.mainDefinition(): LayoutDefinition {
    val snapshot = KeyboardLayoutCatalog.snapshot.value
    val families = layoutFamilies()
    val family = families.familyOf(schemaId)
    // Asked after every key: the hit compares fields and allocates nothing.
    val layoutId = if (layoutKind == preferredLayout) preferredLayoutDefinitionId else null
    mainDefinitionMemo
        ?.takeIf {
            it.revision == snapshot.revision &&
                it.kind == layoutKind &&
                it.schemaId == schemaId &&
                it.layoutId == layoutId &&
                it.family == family
        }?.let { return it.definition }
    val registry = snapshot.registry
    val resolved =
        registry.resolvedLayout(registry.composition(compositionKey(), families).mainLayoutID)
            ?: builtinDefinition(layoutKind)
    mainDefinitionMemo = MainDefinitionMemo(snapshot.revision, layoutKind, schemaId, layoutId, family, resolved)
    return resolved
}

internal fun KeyboardController.builtinDefinition(kind: KeyboardLayoutKind) =
    when (kind) {
        KeyboardLayoutKind.QWERTY26 -> BuiltinLayouts.qwerty26
        KeyboardLayoutKind.MERGED14 -> BuiltinLayouts.merged14
        KeyboardLayoutKind.MERGED18 -> BuiltinLayouts.merged18
        KeyboardLayoutKind.PHONE9 -> BuiltinLayouts.phone9
    }

/** The editor's own action label wins: it is the string the editor will act on. */
internal fun KeyboardController.enterLabel(): String {
    val language = session?.inputLanguage?.language ?: InputLanguage.ZH_HANS
    policy.customActionLabel?.let { return it }
    // While a composition is open some languages name the confirmation instead of the action.
    if (session?.snapshot?.isComposing == true) {
        keyNames.enterComposing(language)?.let { return it }
    }
    return keyNames.enterAction(language, enterKeyLabelRes(policy.action))
}

/**
 * The localized face of the Enter key for an [EditorInfo.IME_MASK_ACTION] action.
 *
 * An editor that labeled the key itself ([EditorPolicy.customActionLabel]) has no resource here: the
 * controller paints the editor's own string instead. Everything that is not a platform action code,
 * including [EditorPolicy.ACTION_CUSTOM_LABEL] and [EditorInfo.IME_ACTION_UNSPECIFIED], keeps the
 * Return face, which is what the key does in those cases.
 */
internal fun enterKeyLabelRes(action: Int): Int =
    when (action) {
        EditorInfo.IME_ACTION_GO -> R.string.ime_go
        EditorInfo.IME_ACTION_SEARCH -> R.string.ime_search
        EditorInfo.IME_ACTION_SEND -> R.string.ime_send
        EditorInfo.IME_ACTION_NEXT -> R.string.ime_next
        EditorInfo.IME_ACTION_DONE -> R.string.ime_done
        EditorInfo.IME_ACTION_PREVIOUS -> R.string.ime_previous
        else -> R.string.ime_enter
    }

/**
 * Chooses what the top band shows (see [BandContent]) and applies it. Also called when the chip or the
 * inline suggestions come or go, without a full render.
 */
internal fun KeyboardController.syncBand() {
    val undoChip = if (!barOnly) activeCommitUndoChip() else null
    val rested = bandIdle && toolbarRested
    val chip = if (rested && !barOnly) undoChip ?: copiedChipSource?.current() else null
    val withMic =
        !bandIdle &&
            !barOnly &&
            candidates.compactPredictions &&
            !candidates.snapshot.isComposing &&
            toolbar.notice == null &&
            toolbar.offlineMicrophone
    // A dictation key shows its recording even without a microphone on the toolbar.
    val fromKey =
        !barOnly &&
            !candidates.snapshot.isComposing &&
            toolbar.notice == null &&
            toolbar.voiceButton?.fromKey == true
    val listening =
        (bandIdle || withMic || fromKey) && (toolbar.voiceButton?.active == true || toolbar.voiceStatus != null)
    val wanted =
        when {
            listening -> BandContent.TOOLBAR
            // An engine notice and the system's suggestions are news, not the resting row.
            bandIdle && !rested && toolbar.notice == null && !inlineSuggestions.hasSuggestions ->
                BandContent.CANDIDATES
            else -> BandContent.of(bandIdle, inlineSuggestions.hasSuggestions, chip != null)
        }
    // The bar stands alone: idle it is the empty candidate bar, not the toolbar (no menu to open).
    val content = if (barOnly && wanted == BandContent.TOOLBAR) BandContent.CANDIDATES else wanted
    toolbar.chip = if (content == BandContent.CHIP) chip else null
    candidates.commitUndoText = if (content == BandContent.CANDIDATES && !sideCandidatesShown) undoChip?.text else null
    // The microphone takes the cell before the expand control, so the words and the control stay
    // where they are without it. The strip leaves that cell free, so neither view covers the other.
    val split = withMic && content == BandContent.CANDIDATES
    candidates.reservesToolCell = split
    // While a sentence is reviewed the panel holds the toolbar and shows it.
    if (toolbar.parent === bandRow) {
        toolbar.microphoneOnly = split
        val cell = if (split) candidates.controlWidthPx.toInt() else FrameLayout.LayoutParams.MATCH_PARENT
        val params = toolbar.layoutParams as FrameLayout.LayoutParams
        if (params.width != cell) {
            params.width = cell
            params.gravity = Gravity.TOP or Gravity.RIGHT
            params.rightMargin = if (split) cell else 0
            toolbar.layoutParams = params
        }
        toolbar.visibility =
            if (split || content == BandContent.TOOLBAR || content == BandContent.CHIP) View.VISIBLE else View.GONE
    }
    inlineSuggestions.visibility = if (content == BandContent.INLINE_SUGGESTIONS) View.VISIBLE else View.GONE
    candidates.visibility = if (content == BandContent.CANDIDATES) View.VISIBLE else View.GONE
}

/**
 * Between two words the band is empty only until the next key. The toolbar comes back once input has
 * rested, so quick typing does not flash it after every word.
 */
private fun KeyboardController.restToolbar(idle: Boolean) {
    if (!idle) {
        toolbarRest?.cancel()
        toolbarRest = null
        toolbarRested = false
    } else if (!toolbarRested && toolbarRest == null) {
        toolbarRest =
            scope.launch {
                delay(TOOLBAR_REST_MS)
                toolbarRest = null
                toolbarRested = true
                syncBand()
            }
    }
}

private const val TOOLBAR_REST_MS = 300L

/**
 * Puts the engine notice and the input method entries where they live: the toolbar row (the notice
 * takes it whole, otherwise the switcher joins the shortcuts when the system asked for one) and the
 * keyboard menu. Idempotent, so it is called after every change of what it depends on.
 */
internal fun KeyboardController.syncToolbar() {
    val options = inputMethodOptions
    keyboard.notice =
        engineNotice?.takeIf { !it.keysType }?.let {
            context.getString(
                when (it.kind) {
                    EngineNoticeKind.NEEDS_SCHEME -> R.string.ime_engine_needs_scheme_hint
                    EngineNoticeKind.FAILED -> R.string.ime_engine_failed_hint
                    EngineNoticeKind.PREPARING -> R.string.ime_engine_preparing_hint
                },
            )
        }
    toolbar.notice =
        engineNotice?.let { notice ->
            ToolbarView.Notice(
                text =
                    context.getString(
                        when (notice.kind) {
                            EngineNoticeKind.NEEDS_SCHEME -> R.string.ime_engine_needs_scheme
                            EngineNoticeKind.FAILED ->
                                if (notice.keysType) R.string.ime_engine_failed_english else R.string.ime_engine_failed
                            EngineNoticeKind.PREPARING ->
                                if (notice.keysType) {
                                    R.string.ime_engine_preparing_english
                                } else {
                                    R.string.ime_engine_preparing
                                }
                        },
                    ),
                items =
                    buildList {
                        for (action in notice.actions) {
                            add(
                                if (action ==
                                    EngineNoticeAction.RETRY
                                ) {
                                    ToolbarView.NoticeItem.RETRY
                                } else {
                                    ToolbarView.NoticeItem.SETTINGS
                                },
                            )
                        }
                        if (options.canSwitch) add(ToolbarView.NoticeItem.SWITCH_INPUT_METHOD)
                    },
            )
        }
    // One-handed mode only exists on a phone-width portrait window; elsewhere the button would do nothing.
    val oneHandAvailable = shell.isAvailable()
    toolbar.actions =
        ToolbarActions.assemble(
            layout = toolbarLayout,
            hidden = hideIdleToolbar,
            switcher = customSwitcherRequested && options.canSwitch,
            oneHandAvailable = oneHandAvailable,
            toolsAvailable = toolPanel?.isAvailable() == true,
            voiceAvailable = voiceInput.available(),
            voiceUndoAvailable = voiceInput.undoAvailable(),
            passwordField = policy.fieldKind == FieldKind.PASSWORD,
        )
    menu.setInputMethodOptions(options)
    menu.setToolbarShortcuts(shown = hideIdleToolbar, oneHandAvailable = oneHandAvailable, oneHand = oneHandMode)
}
