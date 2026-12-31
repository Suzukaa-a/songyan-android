package app.songyan.ime.state

import android.content.Context
import app.songyan.ime.keyboard.engine.PublishedKeyboard
import app.songyan.ime.keyboard.support.KeyFeedbackSettings
import app.songyan.ime.layout.UserKeyboards
import app.songyan.ime.prefs.KeyboardPreferences
import app.songyan.ime.settings.state.SettingsPreferences
import kotlinx.coroutines.flow.Flow

/**
 * Persisted [SettingsPreferences] shared by the settings screens and the keyboard.
 *
 * Both sides read the same DataStore, so a choice made in settings reaches the keyboard
 * without a second copy of the state.
 */
class AppSettingsPreferences(
    context: Context,
) : SettingsPreferences {
    private val preferences = KeyboardPreferences(context.applicationContext)

    override val activeSchemaId: Flow<String> = preferences.activeSchemaId
    override val layoutId: Flow<String> = preferences.layoutId
    override val layoutDefinitionId: Flow<String?> = preferences.layoutDefinitionId
    override val myKeyboards: Flow<UserKeyboards.Stored> = preferences.myKeyboards

    override val keyHeight: Flow<String> = preferences.keyHeight
    override val bottomGapDp: Flow<Int?> = preferences.bottomGapDp
    override val longPressDelayMs: Flow<Int?> = preferences.longPressDelayMs
    override val showSwitchKey: Flow<Boolean> = preferences.showSwitchKey
    override val keyPreview: Flow<Boolean> = preferences.keyPreview
    override val keyFlickDirection: Flow<String> = preferences.keyFlickDirection
    override val doubleSpacePeriod: Flow<Boolean> = preferences.doubleSpacePeriod
    override val deleteSwipe: Flow<Boolean> = preferences.deleteSwipe
    override val swipeUpDeleteClearsPreedit: Flow<Boolean> = preferences.swipeUpDeleteClearsPreedit
    override val commitUndo: Flow<Boolean> = preferences.commitUndo
    override val hideIdleToolbar: Flow<Boolean> = preferences.hideIdleToolbar
    override val toolbarLayout: Flow<String> = preferences.toolbarLayout
    override val releaseHaptic: Flow<Boolean> = preferences.releaseHaptic
    override val oneHand: Flow<String> = preferences.oneHand
    override val oneHandWidthPercent: Flow<Int> = preferences.oneHandWidthPercent
    override val floating: Flow<Boolean> = preferences.floating
    override val floatingGeometry: Flow<String> = preferences.floatingGeometry
    override val cursorSwipeAnywhere: Flow<Boolean> = preferences.cursorSwipeAnywhere
    override val glideTyping: Flow<Boolean> = preferences.glideTyping
    override val keyGapScaling: Flow<Boolean> = preferences.keyGapScaling
    override val learningSnapshotDays: Flow<Int> = preferences.learningSnapshotDays

    override val widePosition: Flow<String> = preferences.widePosition
    override val widePositionCustom: Flow<Int> = preferences.widePositionCustom
    override val splitMode: Flow<String> = preferences.splitMode
    override val splitWidthDp: Flow<Int> = preferences.splitWidthDp
    override val marginWidthDp: Flow<Int> = preferences.marginWidthDp
    override val middleGapPercent: Flow<Int> = preferences.middleGapPercent
    override val nineKeyCandidateSide: Flow<String> = preferences.nineKeyCandidateSide
    override val sideMarginPerMille: Flow<Int> = preferences.sideMarginPerMille

    override val readingPlacement: Flow<String> = preferences.readingPlacement

    override val shuangpinHintDocument: Flow<String?> = preferences.shuangpinHintDocument

    override val t9QuickSymbols: Flow<String> = preferences.t9QuickSymbols

    override suspend fun setT9QuickSymbols(symbols: String?) = preferences.setT9QuickSymbols(symbols)

    override val menuHiddenSchemas: Flow<Set<String>> = preferences.menuHiddenSchemas

    override val menuHiddenLayouts: Flow<Set<String>> = preferences.menuHiddenLayouts

    override suspend fun setMenuHiddenSchemas(ids: Set<String>) = preferences.setMenuHiddenSchemas(ids)

    override suspend fun setMenuHiddenLayouts(ids: Set<String>) = preferences.setMenuHiddenLayouts(ids)

    override suspend fun setShuangpinHintDocument(text: String?) = preferences.setShuangpinHintDocument(text)

    override suspend fun setReadingPlacement(value: String) = preferences.setReadingPlacement(value)

    override suspend fun setWidePosition(value: String) = preferences.setWidePosition(value)

    override suspend fun setWidePositionCustom(percent: Int) = preferences.setWidePositionCustom(percent)

    override suspend fun setSplitMode(value: String) = preferences.setSplitMode(value)

    override suspend fun setSplitWidthDp(value: Int) = preferences.setSplitWidthDp(value)

    override suspend fun setMarginWidthDp(value: Int) = preferences.setMarginWidthDp(value)

    override suspend fun setMiddleGapPercent(value: Int) = preferences.setMiddleGapPercent(value)

    override suspend fun setNineKeyCandidateSide(value: String) = preferences.setNineKeyCandidateSide(value)

    override suspend fun setSideMarginPerMille(value: Int) = preferences.setSideMarginPerMille(value)

    override suspend fun setKeyHeight(value: String) = preferences.setKeyHeight(value)

    override suspend fun setBottomGapDp(value: Int?) = preferences.setBottomGapDp(value)

    override suspend fun setLongPressDelayMs(value: Int?) = preferences.setLongPressDelayMs(value)

    override suspend fun setShowSwitchKey(value: Boolean) = preferences.setShowSwitchKey(value)

    override suspend fun setKeyPreview(value: Boolean) = preferences.setKeyPreview(value)

    override suspend fun setKeyFlickDirection(value: String) = preferences.setKeyFlickDirection(value)

    override suspend fun setDoubleSpacePeriod(value: Boolean) = preferences.setDoubleSpacePeriod(value)

    override suspend fun setDeleteSwipe(value: Boolean) = preferences.setDeleteSwipe(value)

    override suspend fun setSwipeUpDeleteClearsPreedit(value: Boolean) =
        preferences.setSwipeUpDeleteClearsPreedit(value)

    override suspend fun setCommitUndo(value: Boolean) = preferences.setCommitUndo(value)

    override suspend fun setHideIdleToolbar(value: Boolean) = preferences.setHideIdleToolbar(value)

    override suspend fun setToolbarLayout(wire: String?) = preferences.setToolbarLayout(wire)

    override suspend fun setReleaseHaptic(value: Boolean) = preferences.setReleaseHaptic(value)

    override suspend fun setOneHand(value: String) = preferences.setOneHand(value)

    override suspend fun setOneHandWidthPercent(value: Int) = preferences.setOneHandWidthPercent(value)

    override suspend fun setFloating(value: Boolean) = preferences.setFloating(value)

    override suspend fun setFloatingGeometry(wire: String) = preferences.setFloatingGeometry(wire)

    override suspend fun setCursorSwipeAnywhere(value: Boolean) = preferences.setCursorSwipeAnywhere(value)

    override suspend fun setGlideTyping(value: Boolean) = preferences.setGlideTyping(value)

    override suspend fun setKeyGapScaling(value: Boolean) = preferences.setKeyGapScaling(value)

    override suspend fun setLearningSnapshotDays(value: Int) = preferences.setLearningSnapshotDays(value)

    override val candidateTextSize: Flow<String> = preferences.candidateTextSize
    override val showCandidateComments: Flow<Boolean> = preferences.showCandidateComments
    override val collapsedCandidateComments: Flow<Boolean> = preferences.collapsedCandidateComments
    override val keyFeedback: Flow<KeyFeedbackSettings> = preferences.keyFeedback

    override val onboardingShown: Flow<Boolean> = preferences.onboardingShown
    override val notificationRationaleShown: Flow<Boolean> = preferences.notificationRationaleShown
    override val dismissedSongyanPinyinUpdateVersion: Flow<String?> = preferences.dismissedSongyanPinyinUpdateVersion

    override suspend fun setDismissedSongyanPinyinUpdateVersion(version: String?) =
        preferences.setDismissedSongyanPinyinUpdateVersion(version)

    override val voiceInputEnabled: Flow<Boolean> = preferences.voiceInputEnabled
    override val voiceInputScriptId: Flow<String?> = preferences.voiceInputScriptId
    override val voiceInputReviewBeforeCommit: Flow<Boolean> = preferences.voiceInputReviewBeforeCommit

    override suspend fun setVoiceInputReviewBeforeCommit(value: Boolean) =
        preferences.setVoiceInputReviewBeforeCommit(value)

    override suspend fun setVoiceInputEnabled(value: Boolean) = preferences.setVoiceInputEnabled(value)

    override suspend fun setVoiceInputScriptId(id: String?) = preferences.setVoiceInputScriptId(id)

    override suspend fun setOnboardingShown() {
        preferences.setOnboardingShown()
    }

    override suspend fun setNotificationRationaleShown() {
        preferences.setNotificationRationaleShown()
    }

    override suspend fun setShowCandidateComments(value: Boolean) {
        preferences.setShowCandidateComments(value)
    }

    override suspend fun setCollapsedCandidateComments(value: Boolean) {
        preferences.setCollapsedCandidateComments(value)
    }

    override suspend fun setCandidateTextSize(value: String) {
        preferences.setCandidateTextSize(value)
    }

    override suspend fun setKeyFeedback(value: KeyFeedbackSettings) {
        preferences.setKeyFeedback(value)
    }

    override suspend fun setActiveSchemaId(value: String) {
        preferences.setActiveSchemaId(value)
    }

    override suspend fun setLayoutId(value: String) {
        preferences.setLayoutId(value)
    }

    override suspend fun setKeyboard(keyboard: PublishedKeyboard) {
        preferences.setKeyboard(keyboard)
    }

    override suspend fun setMyKeyboards(value: UserKeyboards.Stored) {
        preferences.setMyKeyboards(value)
    }
}
