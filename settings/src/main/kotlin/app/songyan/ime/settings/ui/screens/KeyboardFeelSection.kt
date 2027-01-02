package app.songyan.ime.settings.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.songyan.ime.candidate.KeyboardOneHandLayoutPolicy
import app.songyan.ime.layout.WideMiddleGap
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.SettingsPreferences
import app.songyan.ime.settings.ui.components.RadioRow
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsRow
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.components.SteppedSlider
import app.songyan.ime.settings.ui.components.SwitchRow
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** What the keyboard-feel rows show; read from the same preferences the keyboard reads. */

@Composable
private fun DraggableKeyboardHeightControl(
    storedValue: String,
    onKeyHeight: (String) -> Unit,
) {
    val storedPercent = SettingsPreferences.keyHeightPercent(storedValue)
    var livePercent by remember { mutableFloatStateOf(storedPercent.toFloat()) }
    LaunchedEffect(storedPercent) { livePercent = storedPercent.toFloat() }
    val currentOnKeyHeight by rememberUpdatedState(onKeyHeight)
    val currentInt =
        livePercent.roundToInt().coerceIn(
            SettingsPreferences.KEY_HEIGHT_MIN_PERCENT,
            SettingsPreferences.KEY_HEIGHT_MAX_PERCENT,
        )

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "$currentInt%",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (currentInt != SettingsPreferences.KEY_HEIGHT_DEFAULT_PERCENT) {
                TextButton(
                    onClick = {
                        livePercent = SettingsPreferences.KEY_HEIGHT_DEFAULT_PERCENT.toFloat()
                        onKeyHeight(SettingsPreferences.DEFAULT_KEY_HEIGHT)
                    },
                ) {
                    Text(stringResource(R.string.options_key_height_standard))
                }
            }
        }

        val minPct = SettingsPreferences.KEY_HEIGHT_MIN_PERCENT.toFloat()
        val maxPct = SettingsPreferences.KEY_HEIGHT_MAX_PERCENT.toFloat()
        val keyHeightTitle = stringResource(R.string.options_key_height_section)
        val keyHeightState = stringResource(R.string.options_percent, currentInt)
        Slider(
            value = livePercent,
            onValueChange = { livePercent = it },
            onValueChangeFinished = {
                onKeyHeight(SettingsPreferences.keyHeightWire(livePercent.roundToInt()))
            },
            valueRange = minPct..maxPct,
            modifier =
                Modifier.fillMaxWidth().semantics {
                    contentDescription = keyHeightTitle
                    stateDescription = keyHeightState
                },
        )
    }
}

data class KeyboardFeelState(
    val keyHeight: String = SettingsPreferences.DEFAULT_KEY_HEIGHT,
    val bottomGapDp: Int? = null,
    val longPressDelayMs: Int? = null,
    val showSwitchKey: Boolean = false,
    val keyPreview: Boolean = true,
    val keyFlickDirection: String = SettingsPreferences.DEFAULT_FLICK_DIRECTION,
    val doubleSpacePeriod: Boolean = true,
    val deleteSwipe: Boolean = false,
    val swipeUpDeleteClearsPreedit: Boolean = false,
    val commitUndo: Boolean = false,
    val hideIdleToolbar: Boolean = false,
    val releaseHaptic: Boolean = false,
    val oneHand: String = "off",
    val oneHandWidthPercent: Int = KeyboardOneHandLayoutPolicy.DEFAULT_WIDTH_PERCENT,
    val cursorSwipeAnywhere: Boolean = false,
    val glideTyping: Boolean = false,
    val keyGapScaling: Boolean = true,
    /** Days between automatic learning copies; 0 is off. */
    val learningSnapshotDays: Int = SettingsPreferences.LEARNING_SNAPSHOT_DEFAULT_DAYS,
    val widePosition: String = "center",
    val widePositionCustom: Int = SettingsPreferences.WIDE_POSITION_CENTER,
    val splitMode: String = "layout",
    val splitWidthDp: Int = SettingsPreferences.SPLIT_WIDTH_DEFAULT_DP,
    val marginWidthDp: Int = SettingsPreferences.SPLIT_WIDTH_DEFAULT_DP,
    val middleGapPercent: Int = WideMiddleGap.DEFAULT_PERCENT,
    val nineKeyCandidateSide: String = "left",
    val sideMarginPerMille: Int = SettingsPreferences.SIDE_MARGIN_DEFAULT_PER_MILLE,
    val readingPlacement: String = SettingsPreferences.DEFAULT_READING_PLACEMENT,
)

/** Key height, bottom gap, one-handed mode, flick, and key feel on phone-first screens. */
@Composable
fun KeyboardFeelSection(
    state: KeyboardFeelState,
    onKeyHeight: (String) -> Unit,
    onBottomGap: (Int?) -> Unit = {},
    onLongPressDelay: (Int?) -> Unit = {},
    onOneHand: (String) -> Unit,
    onOneHandWidth: (Int) -> Unit = {},
    onOpenLargeScreen: () -> Unit = {},
    onCursorSwipeAnywhere: (Boolean) -> Unit = {},
    showGlideTyping: Boolean = false,
    onGlideTyping: (Boolean) -> Unit = {},
    onKeyPreview: (Boolean) -> Unit,
    onKeyFlickDirection: (String) -> Unit = {},
    onDoubleSpacePeriod: (Boolean) -> Unit = {},
    onDeleteSwipe: (Boolean) -> Unit = {},
    onSwipeUpDeleteClearsPreedit: (Boolean) -> Unit = {},
    onCommitUndo: (Boolean) -> Unit = {},
    highlightKey: String? = null,
    onHighlightConsumed: () -> Unit = {},
) {
    var oneHandWidthOpen by rememberSaveable { mutableStateOf(false) }
    if (oneHandWidthOpen) {
        ValueSliderDialog(
            title = stringResource(R.string.options_one_hand_width_title),
            range =
                KeyboardOneHandLayoutPolicy.MINIMUM_WIDTH_PERCENT..KeyboardOneHandLayoutPolicy.MAXIMUM_WIDTH_PERCENT,
            step = 1,
            initial = state.oneHandWidthPercent,
            label = { stringResource(R.string.options_one_hand_width_value, it) },
            onConfirm = onOneHandWidth,
            onDismiss = { oneHandWidthOpen = false },
            resetLabel =
                stringResource(R.string.options_reset_default).takeIf {
                    state.oneHandWidthPercent != KeyboardOneHandLayoutPolicy.DEFAULT_WIDTH_PERCENT
                },
            onReset = { onOneHandWidth(KeyboardOneHandLayoutPolicy.DEFAULT_WIDTH_PERCENT) },
        )
    }
    var bottomGapOpen by rememberSaveable { mutableStateOf(false) }
    var longPressOpen by rememberSaveable { mutableStateOf(false) }
    if (bottomGapOpen) {
        BottomGapDialog(
            stored = state.bottomGapDp,
            onConfirm = onBottomGap,
            onDismiss = { bottomGapOpen = false },
        )
    }
    if (longPressOpen) {
        ValueSliderDialog(
            title = stringResource(R.string.options_long_press_title),
            range = SettingsPreferences.LONG_PRESS_MIN_MS..SettingsPreferences.LONG_PRESS_MAX_MS,
            step = SettingsPreferences.LONG_PRESS_STEP_MS,
            initial = state.longPressDelayMs ?: DEFAULT_LONG_PRESS_START_MS,
            label = { stringResource(R.string.options_long_press_value, it) },
            onConfirm = { onLongPressDelay(it) },
            onDismiss = { longPressOpen = false },
            resetLabel = stringResource(R.string.options_follow_system).takeIf { state.longPressDelayMs != null },
            onReset = { onLongPressDelay(null) },
        )
    }
    Column {
        HighlightableSection("key_height", highlightKey, onHighlightConsumed) {
            Column {
                SectionHeader(stringResource(R.string.options_key_height_section))
                DraggableKeyboardHeightControl(
                    storedValue = state.keyHeight,
                    onKeyHeight = onKeyHeight,
                )
            }
        }

        HighlightableSection("bottom_gap", highlightKey, onHighlightConsumed) {
            SettingsRow(
                title = stringResource(R.string.options_bottom_gap_title),
                subtitle =
                    when (val gap = state.bottomGapDp) {
                        null -> stringResource(R.string.options_bottom_gap_auto)
                        0 -> stringResource(R.string.options_bottom_gap_none)
                        else -> stringResource(R.string.options_bottom_gap_value, gap)
                    },
                onClick = { bottomGapOpen = true },
            )
        }

        HighlightableSection("one_hand", highlightKey, onHighlightConsumed) {
            Column {
                SectionHeader(stringResource(R.string.options_one_hand_section))
                for (mode in SettingsPreferences.ONE_HAND_MODES) {
                    RadioRow(
                        title =
                            stringResource(
                                when (mode) {
                                    "left" -> R.string.options_one_hand_left
                                    "right" -> R.string.options_one_hand_right
                                    else -> R.string.options_one_hand_off
                                },
                            ),
                        selected = state.oneHand == mode,
                        onClick = { onOneHand(mode) },
                    )
                }
                if (state.oneHand != "off") {
                    SettingsRow(
                        title = stringResource(R.string.options_one_hand_width_title),
                        subtitle = stringResource(R.string.options_one_hand_width_value, state.oneHandWidthPercent),
                        onClick = { oneHandWidthOpen = true },
                    )
                }
            }
        }

        SettingsRow(
            title = stringResource(R.string.options_large_screen_title),
            subtitle = stringResource(R.string.options_large_screen_subtitle),
            onClick = onOpenLargeScreen,
        )

        HighlightableSection("key_flick", highlightKey, onHighlightConsumed) {
            Column {
                SectionHeader(stringResource(R.string.options_key_flick_title))
                Text(
                    text = stringResource(R.string.options_key_flick_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                for (direction in SettingsPreferences.FLICK_DIRECTIONS) {
                    RadioRow(
                        title =
                            stringResource(
                                when (direction) {
                                    "up" -> R.string.options_key_flick_up
                                    "down" -> R.string.options_key_flick_down
                                    else -> R.string.options_key_flick_off
                                },
                            ),
                        selected = state.keyFlickDirection == direction,
                        onClick = { onKeyFlickDirection(direction) },
                    )
                }
            }
        }

        SectionHeader(stringResource(R.string.options_key_feel_section))
        HighlightableSection("long_press", highlightKey, onHighlightConsumed) {
            SettingsRow(
                title = stringResource(R.string.options_long_press_title),
                subtitle =
                    state.longPressDelayMs?.let { stringResource(R.string.options_long_press_value, it) }
                        ?: stringResource(R.string.options_follow_system),
                onClick = { longPressOpen = true },
            )
        }
        HighlightableSection("double_space", highlightKey, onHighlightConsumed) {
            SwitchRow(
                title = stringResource(R.string.options_double_space_title),
                subtitle = stringResource(R.string.options_double_space_body),
                checked = state.doubleSpacePeriod,
                onCheckedChange = onDoubleSpacePeriod,
            )
        }
        HighlightableSection("delete_swipe", highlightKey, onHighlightConsumed) {
            SwitchRow(
                title = stringResource(R.string.options_delete_swipe_title),
                subtitle = stringResource(R.string.options_delete_swipe_body),
                checked = state.deleteSwipe,
                onCheckedChange = onDeleteSwipe,
            )
        }
        HighlightableSection("swipe_up_delete_clear", highlightKey, onHighlightConsumed) {
            SwitchRow(
                title = stringResource(R.string.options_swipe_up_delete_clear_title),
                subtitle = stringResource(R.string.options_swipe_up_delete_clear_body),
                checked = state.swipeUpDeleteClearsPreedit,
                onCheckedChange = onSwipeUpDeleteClearsPreedit,
            )
        }
        HighlightableSection("commit_undo", highlightKey, onHighlightConsumed) {
            SwitchRow(
                title = stringResource(R.string.options_commit_undo_title),
                subtitle = stringResource(R.string.options_commit_undo_body),
                checked = state.commitUndo,
                onCheckedChange = onCommitUndo,
            )
        }
        if (showGlideTyping) {
            HighlightableSection("glide_typing", highlightKey, onHighlightConsumed) {
                SwitchRow(
                    title = stringResource(R.string.options_glide_typing_title),
                    subtitle = stringResource(R.string.options_glide_typing_body),
                    checked = state.glideTyping,
                    onCheckedChange = onGlideTyping,
                )
            }
        }
        HighlightableSection("cursor_swipe", highlightKey, onHighlightConsumed) {
            SwitchRow(
                title = stringResource(R.string.options_cursor_swipe_title),
                subtitle = stringResource(R.string.options_cursor_swipe_body),
                checked = state.cursorSwipeAnywhere,
                onCheckedChange = onCursorSwipeAnywhere,
            )
        }
        HighlightableSection("key_preview", highlightKey, onHighlightConsumed) {
            SwitchRow(
                title = stringResource(R.string.options_key_preview_title),
                subtitle = stringResource(R.string.options_key_preview_body),
                checked = state.keyPreview,
                onCheckedChange = onKeyPreview,
            )
        }
    }
}

/** Dedicated sub-page for tablet / foldable keyboard positioning, splitting, and side margins. */
@Composable
fun LargeScreenOptionsScreen(
    state: KeyboardFeelState,
    onWidePosition: (String) -> Unit = {},
    onWidePositionCustom: (Int) -> Unit = {},
    onSplitMode: (String) -> Unit = {},
    onSplitWidth: (Int) -> Unit = {},
    onMarginWidth: (Int) -> Unit = {},
    onMiddleGap: (Int) -> Unit = {},
    onNineKeyCandidateSide: (String) -> Unit = {},
    onSideMargin: (Int) -> Unit = {},
    onBack: (() -> Unit)?,
) {
    var splitWidthOpen by rememberSaveable { mutableStateOf(false) }
    var marginWidthOpen by rememberSaveable { mutableStateOf(false) }
    var middleGapOpen by rememberSaveable { mutableStateOf(false) }
    var sideMarginOpen by rememberSaveable { mutableStateOf(false) }
    if (splitWidthOpen) {
        ValueSliderDialog(
            title = stringResource(R.string.options_split_width_title),
            range = SettingsPreferences.SPLIT_WIDTH_MIN_DP..SettingsPreferences.SPLIT_WIDTH_MAX_DP,
            step = SettingsPreferences.SPLIT_WIDTH_STEP_DP,
            initial = state.splitWidthDp,
            label = { stringResource(R.string.options_split_width_value, it) },
            onConfirm = onSplitWidth,
            onDismiss = { splitWidthOpen = false },
            resetLabel =
                stringResource(R.string.options_reset_default)
                    .takeIf { state.splitWidthDp != SettingsPreferences.SPLIT_WIDTH_DEFAULT_DP },
            onReset = { onSplitWidth(SettingsPreferences.SPLIT_WIDTH_DEFAULT_DP) },
        )
    }
    if (marginWidthOpen) {
        ValueSliderDialog(
            title = stringResource(R.string.options_margin_width_title),
            range = SettingsPreferences.SPLIT_WIDTH_MIN_DP..SettingsPreferences.SPLIT_WIDTH_MAX_DP,
            step = SettingsPreferences.SPLIT_WIDTH_STEP_DP,
            initial = state.marginWidthDp,
            label = { stringResource(R.string.options_split_width_value, it) },
            onConfirm = onMarginWidth,
            onDismiss = { marginWidthOpen = false },
            resetLabel =
                stringResource(R.string.options_reset_default)
                    .takeIf { state.marginWidthDp != SettingsPreferences.SPLIT_WIDTH_DEFAULT_DP },
            onReset = { onMarginWidth(SettingsPreferences.SPLIT_WIDTH_DEFAULT_DP) },
        )
    }
    if (middleGapOpen) {
        ValueSliderDialog(
            title = stringResource(R.string.options_middle_gap_title),
            range = WideMiddleGap.MIN_PERCENT..WideMiddleGap.MAX_PERCENT,
            step = WideMiddleGap.STEP_PERCENT,
            initial = state.middleGapPercent,
            label = { stringResource(R.string.options_middle_gap_value, it * 10) },
            onConfirm = onMiddleGap,
            onDismiss = { middleGapOpen = false },
            resetLabel =
                stringResource(R.string.options_reset_default)
                    .takeIf { state.middleGapPercent != WideMiddleGap.DEFAULT_PERCENT },
            onReset = { onMiddleGap(WideMiddleGap.DEFAULT_PERCENT) },
        )
    }
    if (sideMarginOpen) {
        ValueSliderDialog(
            title = stringResource(R.string.options_side_margin_title),
            range = 0..SettingsPreferences.SIDE_MARGIN_MAX_PER_MILLE,
            step = SettingsPreferences.SIDE_MARGIN_STEP_PER_MILLE,
            initial = state.sideMarginPerMille,
            label = { stringResource(R.string.options_side_margin_value, percentText(it)) },
            onConfirm = onSideMargin,
            onDismiss = { sideMarginOpen = false },
            resetLabel =
                stringResource(R.string.options_reset_default).takeIf {
                    state.sideMarginPerMille != SettingsPreferences.SIDE_MARGIN_DEFAULT_PER_MILLE
                },
            onReset = { onSideMargin(SettingsPreferences.SIDE_MARGIN_DEFAULT_PER_MILLE) },
        )
    }
    SettingsScaffold(
        title = stringResource(R.string.options_large_screen_title),
        onBack = onBack,
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 16.dp),
        ) {
            SectionHeader(stringResource(R.string.options_wide_position_section))
            Text(
                text = stringResource(R.string.options_wide_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            for (position in SettingsPreferences.WIDE_POSITIONS) {
                RadioRow(
                    title =
                        stringResource(
                            when (position) {
                                "left" -> R.string.options_wide_position_left
                                "right" -> R.string.options_wide_position_right
                                "custom" -> R.string.options_wide_position_custom
                                else -> R.string.options_wide_position_center
                            },
                        ),
                    subtitle =
                        if (position == "custom") {
                            stringResource(R.string.options_wide_position_value, state.widePositionCustom)
                        } else {
                            null
                        },
                    selected = state.widePosition == position,
                    onClick = { onWidePosition(position) },
                )
            }
            if (state.widePosition == "custom") {
                WidePositionCustomControls(percent = state.widePositionCustom, onChange = onWidePositionCustom)
            }

            SectionHeader(stringResource(R.string.options_nine_key_side_section))
            Text(
                text = stringResource(R.string.options_nine_key_side_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            for (side in listOf("left", "right", "off")) {
                RadioRow(
                    title =
                        stringResource(
                            when (side) {
                                "left" -> R.string.options_nine_key_side_left
                                "right" -> R.string.options_nine_key_side_right
                                else -> R.string.options_nine_key_side_off
                            },
                        ),
                    selected = state.nineKeyCandidateSide == side,
                    onClick = { onNineKeyCandidateSide(side) },
                )
            }

            SectionHeader(stringResource(R.string.options_split_section))
            for (mode in SettingsPreferences.SPLIT_MODES) {
                RadioRow(
                    title =
                        stringResource(
                            when (mode) {
                                "on" -> R.string.options_split_on
                                "off" -> R.string.options_split_off
                                else -> R.string.options_split_layout
                            },
                        ),
                    subtitle =
                        when (mode) {
                            "on" -> stringResource(R.string.options_split_on_body)
                            "layout" -> stringResource(R.string.options_split_layout_body)
                            else -> null
                        },
                    selected = state.splitMode == mode,
                    onClick = { onSplitMode(mode) },
                )
            }
            SettingsRow(
                title = stringResource(R.string.options_split_width_title),
                subtitle = stringResource(R.string.options_split_width_subtitle, state.splitWidthDp),
                onClick = { splitWidthOpen = true },
            )
            SettingsRow(
                title = stringResource(R.string.options_margin_width_title),
                subtitle = stringResource(R.string.options_margin_width_subtitle, state.marginWidthDp),
                onClick = { marginWidthOpen = true },
            )
            SettingsRow(
                title = stringResource(R.string.options_middle_gap_title),
                subtitle = stringResource(R.string.options_middle_gap_subtitle, state.middleGapPercent * 10),
                onClick = { middleGapOpen = true },
            )
            SettingsRow(
                title = stringResource(R.string.options_side_margin_title),
                subtitle =
                    if (state.sideMarginPerMille == 0) {
                        stringResource(R.string.options_side_margin_none)
                    } else {
                        stringResource(R.string.options_side_margin_value, percentText(state.sideMarginPerMille))
                    },
                onClick = { sideMarginOpen = true },
            )
        }
    }
}

/**
 * Dialog for choosing automatic bottom-gap adaptation vs. a manual stepped dp value.
 * Opening when set to Auto keeps Auto selected so confirming never silently overwrites it.
 */
@Composable
private fun BottomGapDialog(
    stored: Int?,
    onConfirm: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    val range = 0..SettingsPreferences.BOTTOM_GAP_MAX_DP
    val step = SettingsPreferences.BOTTOM_GAP_STEP_DP
    var autoMode by rememberSaveable(stored) { mutableStateOf(stored == null) }
    var manualValue by rememberSaveable(stored) {
        mutableIntStateOf((stored ?: DEFAULT_BOTTOM_GAP_START_DP).coerceIn(range))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.options_bottom_gap_title)) },
        text = {
            Column {
                SwitchRow(
                    title = stringResource(R.string.options_bottom_gap_auto),
                    subtitle = stringResource(R.string.options_bottom_gap_auto_body),
                    checked = autoMode,
                    onCheckedChange = { autoMode = it },
                )
                if (!autoMode) {
                    val valueLabel =
                        if (manualValue == 0) {
                            stringResource(R.string.options_bottom_gap_none)
                        } else {
                            stringResource(R.string.options_bottom_gap_value, manualValue)
                        }
                    Text(
                        text = valueLabel,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    SteppedSlider(
                        value = manualValue,
                        range = range,
                        step = step,
                        contentDescription = stringResource(R.string.options_bottom_gap_title),
                        stateDescription = valueLabel,
                        onChange = { manualValue = it },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(if (autoMode) null else manualValue)
                onDismiss()
            }) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Scrolls this section into view and pulses a brief highlight when [highlightKey] matches [anchor]. */
@Composable
internal fun HighlightableSection(
    anchor: String,
    highlightKey: String?,
    onConsumed: () -> Unit,
    content: @Composable () -> Unit,
) {
    val requester = remember { BringIntoViewRequester() }
    var pulsing by remember { mutableStateOf(false) }
    LaunchedEffect(highlightKey) {
        if (highlightKey == anchor) {
            try {
                requester.bringIntoView()
                pulsing = true
                delay(1100)
            } finally {
                // Also when leaving mid-pulse, so the next visit does not replay it.
                pulsing = false
                onConsumed()
            }
        }
    }
    val tint by animateColorAsState(
        targetValue =
            if (pulsing) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f) else Color.Transparent,
        animationSpec = tween(durationMillis = 350),
        label = "searchHighlight",
    )
    Box(
        modifier =
            Modifier
                .bringIntoViewRequester(requester)
                .background(tint),
    ) {
        content()
    }
}

/** Where the long-press slider starts while the delay still follows the system; near the usual system value. */
private const val DEFAULT_LONG_PRESS_START_MS = 400

/** Where the bottom-gap slider starts while set to automatic; a comfortable chin height on gesture-only phones. */
private const val DEFAULT_BOTTOM_GAP_START_DP = 24

/**
 * A slider in a dialog for one stepped number. The value is applied on confirm, so a half-dragged
 * choice never reaches the keyboard; [resetLabel] adds a button that returns to the system value.
 */
@Composable
private fun ValueSliderDialog(
    title: String,
    range: IntRange,
    step: Int,
    initial: Int,
    label: @Composable (Int) -> String,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
    resetLabel: String?,
    onReset: () -> Unit,
) {
    var value by rememberSaveable { mutableIntStateOf(initial.coerceIn(range)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                val valueLabel = label(value)
                Text(valueLabel, style = MaterialTheme.typography.titleMedium)
                SteppedSlider(
                    value = value,
                    range = range,
                    step = step,
                    contentDescription = title,
                    stateDescription = valueLabel,
                    onChange = { value = it },
                )
                if (resetLabel != null) {
                    TextButton(onClick = {
                        onReset()
                        onDismiss()
                    }) { Text(resetLabel) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(value)
                onDismiss()
            }) { Text(stringResource(R.string.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/**
 * The custom large-screen position under the "custom" choice: a slider with a live readout and a
 * number field. The keyboard follows when a drag ends or a valid number is typed, so a half-dragged
 * value is never stored. The number stays stored while left / center / right is in use.
 */
@Composable
internal fun WidePositionCustomControls(
    percent: Int,
    onChange: (Int) -> Unit,
) {
    var dragging by remember { mutableStateOf<Int?>(null) }
    val shown = dragging ?: percent
    var text by remember(percent) { mutableStateOf(percent.toString()) }
    val parsed = parseWidePosition(text)
    val customLabel = stringResource(R.string.options_wide_position_custom)
    val valueLabel = stringResource(R.string.options_wide_position_value, shown)
    Column(modifier = Modifier.padding(start = 56.dp, end = 16.dp)) {
        Text(
            text = valueLabel,
            style = MaterialTheme.typography.titleMedium,
        )
        Slider(
            value = shown.toFloat(),
            onValueChange = { dragging = Math.round(it) },
            onValueChangeFinished = {
                dragging?.let(onChange)
                dragging = null
            },
            valueRange =
                SettingsPreferences.WIDE_POSITION_MIN.toFloat()..SettingsPreferences.WIDE_POSITION_MAX.toFloat(),
            modifier =
                Modifier.semantics {
                    contentDescription = customLabel
                    stateDescription = valueLabel
                },
        )
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it.take(3)
                parseWidePosition(text)?.let(onChange)
            },
            label = { Text(stringResource(R.string.options_wide_position_field)) },
            suffix = { Text("%") },
            isError = parsed == null,
            supportingText = {
                if (parsed == null) Text(stringResource(R.string.options_wide_position_invalid))
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
}

/** Per mille as a percent, with a decimal only when needed: 25 reads 2.5, 30 reads 3. */
internal fun percentText(perMille: Int): String =
    if (perMille % 10 == 0) "${perMille / 10}" else "${perMille / 10}.${perMille % 10}"

/** The number typed into the position field, or null when it is not a whole number from 0 to 100. */
internal fun parseWidePosition(text: String): Int? =
    text
        .trim()
        .toIntOrNull()
        ?.takeIf { it in SettingsPreferences.WIDE_POSITION_MIN..SettingsPreferences.WIDE_POSITION_MAX }
