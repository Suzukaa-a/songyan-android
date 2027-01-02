package app.songyan.ime.settings.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.songyan.ime.layout.LayoutAction
import app.songyan.ime.layout.LayoutActionKind
import app.songyan.ime.layout.LayoutAuxiliaryArea
import app.songyan.ime.layout.LayoutInput
import app.songyan.ime.layout.LayoutKey
import app.songyan.ime.layout.LayoutKeyTitleMode
import app.songyan.ime.layout.LayoutLanguageSwitchBehavior
import app.songyan.ime.layout.LayoutOption
import app.songyan.ime.layout.LayoutPageJump
import app.songyan.ime.layout.LayoutPageTarget
import app.songyan.ime.layout.LayoutResourceBudget
import app.songyan.ime.layout.LayoutRow
import app.songyan.ime.layout.LayoutSplitConfiguration
import app.songyan.ime.layout.PhoneKeypadRailPolicy
import app.songyan.ime.settings.R
import app.songyan.ime.settings.ui.JumpKeyEditing
import app.songyan.ime.settings.ui.KeyActionChoice
import app.songyan.ime.settings.ui.KeyGridEditing
import app.songyan.ime.settings.ui.KeySelection
import app.songyan.ime.settings.ui.RailSelection
import app.songyan.ime.settings.ui.VoiceKeyEditing
import app.songyan.ime.settings.ui.components.RadioRow
import app.songyan.ime.settings.ui.components.SectionHeader
import kotlin.math.roundToInt

/**
 * The rows of an authored page, key by key: every row on one key width and centred, character keys
 * light and control keys a shade darker, each key's corner hint in its corner. Tap a cap to edit it.
 * A main layout is previewed by the keyboard itself instead ([KeyboardPreview]).
 */
@Composable
fun KeyGrid(
    rows: List<LayoutRow>,
    selection: KeySelection?,
    onSelect: (KeySelection) -> Unit,
    modifier: Modifier = Modifier,
    /** A page with Chinese and English marks draws the branch being previewed; null draws the saved labels. */
    asciiPreview: Boolean? = null,
) {
    // One key width for every row, as on the keyboard: rows are measured in the widest row's units.
    val room = widestRowWeight(rows)
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.padding(horizontal = 12.dp).fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            rows.forEachIndexed { rowIndex, row ->
                val (scale, margin) = rowFit(row, room)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (margin > 0.01f) Spacer(Modifier.weight(margin).height(KEY_HEIGHT))
                    row.keys.forEachIndexed { keyIndex, key ->
                        val weight = key.widthWeight.toFloat().coerceAtLeast(MIN_KEY_WEIGHT) * scale
                        val at = KeySelection(rowIndex, keyIndex)
                        KeyCap(
                            key,
                            previewFace(key, asciiPreview),
                            at,
                            at == selection,
                            onSelect,
                            Modifier.weight(weight),
                        )
                    }
                    if (margin > 0.01f) Spacer(Modifier.weight(margin).height(KEY_HEIGHT))
                }
            }
        }
    }
}

/**
 * Complete visual preview for a page with side rails and/or a bottom row (such as the 123 numpad):
 * left rail, center grid, right rail, and bottom row drawn together. Tapping a grid or rail key selects it;
 * bottom-row keys are display only.
 */
@Composable
fun PageFullPreview(
    rows: List<LayoutRow>,
    leading: List<LayoutKey>,
    trailing: List<LayoutKey>,
    leadingWidth: Double,
    trailingWidth: Double,
    trailingSpansBottom: Boolean,
    bottomKeys: List<LayoutKey>,
    selection: KeySelection?,
    railSelection: RailSelection?,
    onSelect: (KeySelection) -> Unit,
    onSelectRail: (RailSelection) -> Unit,
    modifier: Modifier = Modifier,
    asciiPreview: Boolean? = null,
) {
    val gridRows = rows.size.coerceAtLeast(1)
    val gridHeight = KEY_HEIGHT * gridRows + 6.dp * (gridRows - 1)
    val hasBottom = bottomKeys.isNotEmpty()
    val fullHeight = if (hasBottom) gridHeight + 6.dp + KEY_HEIGHT else gridHeight
    val leftWeight = if (leading.isNotEmpty()) leadingWidth.toFloat().coerceIn(0.15f, 0.35f) else 0f
    val rightWeight = if (trailing.isNotEmpty()) trailingWidth.toFloat().coerceIn(0.15f, 0.35f) else 0f
    val centerWeight = (1f - leftWeight - rightWeight).coerceAtLeast(0.3f)

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.padding(horizontal = 12.dp).fillMaxWidth(),
    ) {
        // A trailing rail that spans the bottom row sits beside the grid-and-bottom column; otherwise it is
        // the grid row's last cell and the bottom row runs under all three.
        val railSpansBottom = trailingSpansBottom && trailing.isNotEmpty() && hasBottom
        Row(
            modifier = Modifier.fillMaxWidth().padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Column(
                modifier = Modifier.weight(if (railSpansBottom) leftWeight + centerWeight else 1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(gridHeight),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (leading.isNotEmpty()) {
                        RailPreviewColumn(
                            keys = leading,
                            position = LayoutAuxiliaryArea.Position.LEADING,
                            railSelection = railSelection,
                            onSelectRail = onSelectRail,
                            asciiPreview = asciiPreview,
                            modifier = Modifier.weight(leftWeight).fillMaxSize(),
                        )
                    }
                    CenterGridPreview(
                        rows = rows,
                        selection = if (railSelection == null) selection else null,
                        onSelect = onSelect,
                        asciiPreview = asciiPreview,
                        modifier = Modifier.weight(centerWeight).fillMaxSize(),
                    )
                    if (trailing.isNotEmpty() && !railSpansBottom) {
                        RailPreviewColumn(
                            keys = trailing,
                            position = LayoutAuxiliaryArea.Position.TRAILING,
                            railSelection = railSelection,
                            onSelectRail = onSelectRail,
                            asciiPreview = asciiPreview,
                            modifier = Modifier.weight(rightWeight).fillMaxSize(),
                        )
                    }
                }
                if (hasBottom) {
                    BottomRowPreview(
                        keys = bottomKeys,
                        asciiPreview = asciiPreview,
                        modifier = Modifier.fillMaxWidth().height(KEY_HEIGHT),
                    )
                }
            }
            if (railSpansBottom) {
                RailPreviewColumn(
                    keys = trailing,
                    position = LayoutAuxiliaryArea.Position.TRAILING,
                    railSelection = railSelection,
                    onSelectRail = onSelectRail,
                    asciiPreview = asciiPreview,
                    modifier = Modifier.weight(rightWeight).height(fullHeight),
                )
            }
        }
    }
}

private data class RowFit(
    val scale: Float,
    val margin: Float,
)

/** The widest row's total key weight: every row is measured in its units so keys share one width. */
private fun widestRowWeight(rows: List<LayoutRow>): Float =
    (
        rows.maxOfOrNull { row -> row.keys.sumOf { it.widthWeight } }?.coerceAtLeast(MIN_KEY_WEIGHT.toDouble()) ?: 1.0
    ).toFloat()

/** A row too wide for [room] narrows its keys, as the keyboard does; a narrower one is centred by [RowFit.margin]. */
private fun rowFit(
    row: LayoutRow,
    room: Float,
): RowFit {
    val rowWeight = row.keys.sumOf { it.widthWeight.coerceAtLeast(MIN_KEY_WEIGHT.toDouble()) }.toFloat()
    val scale = if (rowWeight > room && rowWeight > 0f) room / rowWeight else 1f
    return RowFit(scale, ((room - rowWeight * scale) / 2f).coerceAtLeast(0f))
}

@Composable
private fun CenterGridPreview(
    rows: List<LayoutRow>,
    selection: KeySelection?,
    onSelect: (KeySelection) -> Unit,
    asciiPreview: Boolean?,
    modifier: Modifier,
) {
    val room = widestRowWeight(rows)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        rows.forEachIndexed { rowIndex, row ->
            val scale = rowFit(row, room).scale
            Row(
                modifier = Modifier.fillMaxWidth().weight(1f),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                row.keys.forEachIndexed { keyIndex, key ->
                    val weight = key.widthWeight.toFloat().coerceAtLeast(MIN_KEY_WEIGHT) * scale
                    val at = KeySelection(rowIndex, keyIndex)
                    KeyCap(
                        key = key,
                        face = previewFace(key, asciiPreview),
                        at = at,
                        selected = at == selection,
                        onSelect = onSelect,
                        modifier = Modifier.weight(weight).fillMaxSize(),
                    )
                }
            }
        }
    }
}

@Composable
private fun RailPreviewColumn(
    keys: List<LayoutKey>,
    position: LayoutAuxiliaryArea.Position,
    railSelection: RailSelection?,
    onSelectRail: (RailSelection) -> Unit,
    asciiPreview: Boolean?,
    modifier: Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        keys.forEachIndexed { index, key ->
            val selected = railSelection == RailSelection(position, index)
            val face = previewFace(key, asciiPreview)
            val control = key.action.type in CONTROL_KINDS
            Surface(
                shape = RoundedCornerShape(6.dp),
                color =
                    when {
                        selected -> MaterialTheme.colorScheme.primaryContainer
                        control -> MaterialTheme.colorScheme.surfaceContainerHighest
                        else -> MaterialTheme.colorScheme.surfaceBright
                    },
                border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                shadowElevation = if (selected) 0.dp else 1.dp,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .weight(key.widthWeight.toFloat().coerceAtLeast(MIN_KEY_WEIGHT))
                        .selectable(
                            selected = selected,
                            onClick = { onSelectRail(RailSelection(position, index)) },
                        ),
            ) {
                Text(
                    text = face,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.padding(horizontal = 2.dp).fillMaxSize().wrapContentSize(Alignment.Center),
                )
            }
        }
    }
}

@Composable
private fun BottomRowPreview(
    keys: List<LayoutKey>,
    asciiPreview: Boolean?,
    modifier: Modifier,
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (key in keys) {
            val control = key.action.type in CONTROL_KINDS
            Surface(
                shape = RoundedCornerShape(6.dp),
                color =
                    if (control) {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    } else {
                        MaterialTheme.colorScheme.surfaceBright
                    },
                shadowElevation = 1.dp,
                modifier =
                    Modifier
                        .weight(key.widthWeight.toFloat().coerceAtLeast(MIN_KEY_WEIGHT))
                        .fillMaxSize(),
            ) {
                Text(
                    text = previewFace(key, asciiPreview),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.padding(horizontal = 2.dp).fillMaxSize().wrapContentSize(Alignment.Center),
                )
            }
        }
    }
}

/** One editable cap: the keyboard's light key, or a darker control key; its corner hint top right. */
@Composable
private fun KeyCap(
    key: LayoutKey,
    face: String,
    at: KeySelection,
    selected: Boolean,
    onSelect: (KeySelection) -> Unit,
    modifier: Modifier,
) {
    val description = stringResource(R.string.layout_editor_key_description, at.row + 1, at.key + 1, face)
    val control = key.action.type in CONTROL_KINDS
    Surface(
        shape = RoundedCornerShape(6.dp),
        color =
            when {
                selected -> MaterialTheme.colorScheme.primaryContainer
                control -> MaterialTheme.colorScheme.surfaceContainerHighest
                else -> MaterialTheme.colorScheme.surfaceBright
            },
        border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        shadowElevation = if (selected) 0.dp else 1.dp,
        modifier =
            modifier
                .height(KEY_HEIGHT)
                .semantics { contentDescription = description }
                .selectable(selected = selected, onClick = { onSelect(at) }),
    ) {
        Box {
            Text(
                text = face,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                modifier =
                    Modifier
                        .padding(horizontal = 2.dp)
                        .fillMaxSize()
                        .wrapContentSize(Alignment.Center),
            )
            val hint = key.secondaryLabel
            if (!hint.isNullOrEmpty()) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 4.dp),
                )
            }
        }
    }
}

/** What a page key shows in the branch being previewed; a key without two variants keeps its label. */
private fun previewFace(
    key: LayoutKey,
    asciiPreview: Boolean?,
): String = if (asciiPreview == null) key.label else key.face(asciiPreview)

private val CONTROL_KINDS =
    setOf(
        LayoutActionKind.SHIFT,
        LayoutActionKind.BACKSPACE,
        LayoutActionKind.ENTER,
        LayoutActionKind.GLOBE,
        LayoutActionKind.MODE_SWITCH,
        LayoutActionKind.PAGE_SWITCH,
        LayoutActionKind.LANGUAGE_SWITCH,
        LayoutActionKind.LAYOUT_PAGE_SWITCH,
        LayoutActionKind.SYMBOL_LOCK,
        LayoutActionKind.CLEAR_INPUT,
        LayoutActionKind.VOICE,
    )

/** A title typed by hand wins over the automatic one, or the field would not change what the key shows. */
internal fun keyWithTypedLabel(
    key: LayoutKey,
    label: String,
): LayoutKey = if (key.titleMode == LayoutKeyTitleMode.AUTOMATIC) key.withLabel(label) else key.copy(label = label)

/** A key with two variants shows the one it types in the current branch, until its title is typed by hand. */
internal fun keyWithAsciiText(
    key: LayoutKey,
    text: String,
): LayoutKey {
    val ascii = text.ifEmpty { null }
    val title = if (ascii != null && key.titleMode == null) LayoutKeyTitleMode.AUTOMATIC else key.titleMode
    return key.copy(action = key.action.withAsciiValue(ascii), titleMode = title)
}

private val KEY_HEIGHT = 44.dp
private const val MIN_KEY_WEIGHT = 0.3f

/** What the grid toolbar can do for the selected key; a disabled action is greyed out. */
data class GridActions(
    val canMoveLeft: Boolean,
    val canMoveRight: Boolean,
    val canMoveRowUp: Boolean,
    val canMoveRowDown: Boolean,
    val canAddKey: Boolean,
    val canAddRow: Boolean,
    val canRemoveKey: Boolean,
) {
    companion object {
        /**
         * In the split arrangement the rows are those of the layout, so rows cannot be added or moved
         * there, and a key stays removable only while each half of its row keeps a key.
         */
        fun ofSplit(
            rows: List<LayoutRow>,
            cuts: List<Int>,
            at: KeySelection?,
        ): GridActions {
            val whole = of(rows, at)
            val row = at?.let { rows.getOrNull(it.row) }
            val cut = at?.let { cuts.getOrNull(it.row) } ?: 0
            val removable =
                at != null &&
                    row != null &&
                    row.keys.size > 2 &&
                    (if (at.key < cut) cut > 1 else row.keys.size - cut > 1)
            return whole.copy(
                canMoveRowUp = false,
                canMoveRowDown = false,
                canAddRow = false,
                canRemoveKey = removable,
            )
        }

        fun of(
            rows: List<LayoutRow>,
            at: KeySelection?,
        ): GridActions {
            val template = LayoutKey("x", action = LayoutAction.literal("x"))
            return GridActions(
                canMoveLeft = at != null && KeyGridEditing.moveKey(rows, at, -1) != null,
                canMoveRight = at != null && KeyGridEditing.moveKey(rows, at, +1) != null,
                canMoveRowUp = at != null && KeyGridEditing.moveRow(rows, at, -1) != null,
                canMoveRowDown = at != null && KeyGridEditing.moveRow(rows, at, +1) != null,
                canAddKey = at != null && KeyGridEditing.addKeyAfter(rows, at, template) != null,
                canAddRow = KeyGridEditing.addRow(rows, template) != null,
                canRemoveKey = at != null && KeyGridEditing.removeKey(rows, at) != null,
            )
        }
    }
}

/** The row of buttons under the grid: move the selected key or row, add a key or a row, remove the key. */
@Composable
fun GridToolbar(
    actions: GridActions,
    onMoveKey: (Int) -> Unit,
    onMoveRow: (Int) -> Unit,
    onAddKey: () -> Unit,
    onRemoveKey: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        ToolbarButton(Icons.AutoMirrored.Filled.ArrowBack, R.string.layout_editor_move_left, actions.canMoveLeft) {
            onMoveKey(-1)
        }
        ToolbarButton(Icons.AutoMirrored.Filled.ArrowForward, R.string.layout_editor_move_right, actions.canMoveRight) {
            onMoveKey(+1)
        }
        ToolbarButton(
            Icons.Filled.ArrowUpward,
            R.string.layout_editor_move_row_up,
            actions.canMoveRowUp,
        ) { onMoveRow(-1) }
        ToolbarButton(Icons.Filled.ArrowDownward, R.string.layout_editor_move_row_down, actions.canMoveRowDown) {
            onMoveRow(+1)
        }
        ToolbarButton(Icons.Filled.Add, R.string.layout_editor_add_key, actions.canAddKey, onAddKey)
        ToolbarButton(Icons.Filled.Delete, R.string.layout_editor_remove_key, actions.canRemoveKey, onRemoveKey)
    }
}

@Composable
internal fun ToolbarButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(imageVector = icon, contentDescription = stringResource(label))
    }
}

/** The fields of the selected key: titles, width, what a tap does, and the long-press choices. */
@Composable
fun KeyFields(
    key: LayoutKey,
    allowCode: Boolean,
    onChange: (LayoutKey) -> Unit,
    /** The key sits in a side column: its width is a relative height there. */
    span: Boolean = false,
    /** The key only types text (a category key); the function actions are not offered. */
    literalOnly: Boolean = false,
    /** The key may jump to another layout's page (a page's key, not a main layout's). */
    allowJump: Boolean = false,
    editPrimaryAction: Boolean = true,
    /** On a merged layout, the codes the key covers; null hides the field. */
    codes: KeyCodesField? = null,
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = key.label,
            // A title typed by hand wins over the automatic one, or the field would not change what the key shows.
            onValueChange = { onChange(keyWithTypedLabel(key, it)) },
            label = { Text(stringResource(R.string.layout_editor_key_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = key.secondaryLabel.orEmpty(),
            onValueChange = { onChange(key.copy(secondaryLabel = it.ifEmpty { null })) },
            label = { Text(stringResource(R.string.layout_editor_key_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        WidthField(key.width, span) { onChange(key.copy(width = it)) }
        if (editPrimaryAction) ActionFields(key, allowCode, literalOnly, allowJump, onChange, codes)
        // A held Delete repeats and a held dictation key records, so neither opens an option.
        if (key.action.type != LayoutActionKind.BACKSPACE && key.action.type != LayoutActionKind.VOICE) {
            LongPressFields(key, allowCode, literalOnly, allowJump, onChange)
        }
    }
}

/** The relative width, a positive number or empty for the standard width; a bad entry is flagged, not applied. */
@Composable
private fun WidthField(
    width: Double?,
    span: Boolean,
    onChange: (Double?) -> Unit,
) {
    var text by remember(width) { mutableStateOf(width?.let(::formatWidth).orEmpty()) }
    val parsed = if (text.isBlank()) null else text.toDoubleOrNull()
    val valid = text.isBlank() || (parsed != null && parsed > 0.0 && parsed.isFinite())
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            val value = if (it.isBlank()) null else it.toDoubleOrNull()
            if (it.isBlank() || (value != null && value > 0.0 && value.isFinite())) onChange(value)
        },
        label = {
            Text(
                stringResource(if (span) R.string.layout_editor_key_span else R.string.layout_editor_key_width),
            )
        },
        supportingText = {
            Text(
                stringResource(
                    when {
                        !valid -> R.string.layout_editor_key_width_invalid
                        span -> R.string.layout_editor_key_span_hint
                        else -> R.string.layout_editor_key_width_hint
                    },
                ),
            )
        },
        isError = !valid,
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun formatWidth(value: Double): String =
    if (value ==
        value.toLong().toDouble()
    ) {
        value.toLong().toString()
    } else {
        value.toString()
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionFields(
    key: LayoutKey,
    allowCode: Boolean,
    literalOnly: Boolean,
    allowJump: Boolean,
    onChange: (LayoutKey) -> Unit,
    codes: KeyCodesField?,
    /** The fields of a long-press option instead of the tap. */
    longPress: Boolean = false,
) {
    val choices =
        if (literalOnly) {
            listOf(KeyActionChoice.LITERAL)
        } else {
            KeyActionChoice.allowed(allowCode, allowJump, longPress)
        }
    val current = KeyActionChoice.of(key.action)
    val pageLabels = jumpPageLabels()
    Dropdown(
        label =
            stringResource(
                if (longPress) R.string.layout_editor_long_press_action else R.string.layout_editor_key_action,
            ),
        selectedText = current?.let { stringResource(actionLabel(it)) } ?: key.action.type.name,
        options = choices.map { stringResource(actionLabel(it)) },
        onSelect = { index ->
            val choice = choices[index]
            onChange(
                if (choice == KeyActionChoice.JUMP && current != KeyActionChoice.JUMP) {
                    // A new jump key is named after the page it opens, like the page's own switch.
                    val target = choice.actionFor(key).layoutPageJump ?: LayoutPageJump.all.first()
                    JumpKeyEditing.withTarget(key.copy(label = ""), target, pageLabels)
                } else if (choice == KeyActionChoice.VOICE) {
                    VoiceKeyEditing.keyFor(key)
                } else {
                    key.copy(action = choice.actionFor(key))
                },
            )
        },
    )
    when (current) {
        // A merged key types the codes it covers; what it sends follows from them.
        KeyActionChoice.CODE if codes != null ->
            OutlinedTextField(
                value = codes.value,
                onValueChange = codes.onChange,
                label = { Text(stringResource(R.string.layout_editor_key_codes)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        KeyActionChoice.CODE ->
            OutlinedTextField(
                value = key.action.value.orEmpty(),
                onValueChange = { onChange(key.copy(action = LayoutAction.code(it))) },
                label = { Text(stringResource(R.string.layout_editor_action_code)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        KeyActionChoice.LITERAL -> {
            OutlinedTextField(
                value = key.action.value.orEmpty(),
                onValueChange = { onChange(key.copy(action = key.action.copy(value = it))) },
                label = { Text(stringResource(R.string.layout_editor_action_text)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = key.action.asciiValue.orEmpty(),
                onValueChange = { onChange(keyWithAsciiText(key, it)) },
                label = { Text(stringResource(R.string.layout_editor_action_ascii)) },
                supportingText = { Text(stringResource(R.string.layout_editor_action_ascii_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        KeyActionChoice.PAGE_SWITCH -> {
            val targets = LayoutPageTarget.entries
            Dropdown(
                label = stringResource(R.string.layout_editor_action_page),
                selectedText = stringResource(pageTargetLabel(key.action.pageSwitchTarget ?: LayoutPageTarget.NUMERIC)),
                options = targets.map { stringResource(pageTargetLabel(it)) },
                onSelect = { onChange(key.copy(action = LayoutAction.pageSwitch(targets[it]))) },
            )
        }
        KeyActionChoice.JUMP -> {
            val targets = LayoutPageJump.all
            val names = targets.map { jumpTargetName(it) }
            val selected = key.action.layoutPageJump
            Dropdown(
                label = stringResource(R.string.layout_editor_action_jump),
                selectedText = selected?.let { jumpTargetName(it) }.orEmpty(),
                options = names,
                onSelect = { onChange(JumpKeyEditing.withTarget(key, targets[it], pageLabels)) },
            )
            Text(
                stringResource(R.string.layout_editor_action_jump_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        KeyActionChoice.LANGUAGE_SWITCH -> {
            val behaviors = listOf<LayoutLanguageSwitchBehavior?>(null) + LayoutLanguageSwitchBehavior.entries
            Dropdown(
                label = stringResource(R.string.layout_editor_action_language),
                selectedText = stringResource(languageBehaviorLabel(key.action.languageSwitchBehavior)),
                options = behaviors.map { stringResource(languageBehaviorLabel(it)) },
                onSelect = { onChange(key.copy(action = LayoutAction.languageSwitch(behaviors[it]))) },
            )
        }
        KeyActionChoice.GLOBE ->
            // iOS decides a globe key's visibility itself, so the stored layout carries no flag for it.
            Text(
                stringResource(R.string.layout_action_globe_hint, stringResource(R.string.layouts_switch_key_title)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        else -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Dropdown(
    label: String,
    selectedText: String,
    options: List<String>,
    onSelect: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selectedText,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable).fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        expanded = false
                        onSelect(index)
                    },
                )
            }
        }
    }
}

private fun actionLabel(choice: KeyActionChoice): Int =
    when (choice) {
        KeyActionChoice.CODE -> R.string.layout_action_code
        KeyActionChoice.LITERAL -> R.string.layout_action_literal
        KeyActionChoice.SPACE -> R.string.layout_action_space
        KeyActionChoice.BACKSPACE -> R.string.layout_action_backspace
        KeyActionChoice.ENTER -> R.string.layout_action_enter
        KeyActionChoice.SHIFT -> R.string.layout_action_shift
        KeyActionChoice.LANGUAGE_SWITCH -> R.string.layout_action_language
        KeyActionChoice.PAGE_SWITCH -> R.string.layout_action_page
        KeyActionChoice.JUMP -> R.string.layout_action_jump
        KeyActionChoice.SYMBOL_LOCK -> R.string.layout_action_symbol_lock
        KeyActionChoice.CLEAR_INPUT -> R.string.layout_action_clear
        KeyActionChoice.VOICE -> R.string.layout_action_voice
        KeyActionChoice.MODE_SWITCH -> R.string.layout_action_next_layout
        KeyActionChoice.GLOBE -> R.string.layout_action_globe
        KeyActionChoice.MOVE_CURSOR -> R.string.layout_action_move_cursor
    }

private fun pageTargetLabel(target: LayoutPageTarget): Int =
    when (target) {
        LayoutPageTarget.LETTERS -> R.string.layout_page_letters
        LayoutPageTarget.NUMERIC -> R.string.layout_page_numeric
        LayoutPageTarget.SYMBOLS -> R.string.layout_page_symbols
    }

/** The label a jump key gets for each page it can open: the page's own switch label. */
@Composable
private fun jumpPageLabels(): (LayoutPageTarget) -> String {
    val numeric = stringResource(R.string.layout_page_numeric)
    val symbols = stringResource(R.string.layout_page_symbols)
    val letters = stringResource(R.string.layout_page_letters)
    return { page ->
        when (page) {
            LayoutPageTarget.NUMERIC -> numeric
            LayoutPageTarget.SYMBOLS -> symbols
            LayoutPageTarget.LETTERS -> letters
        }
    }
}

/** "9 键 · 123": the layout by its user-visible name, then the page. */
@Composable
private fun jumpTargetName(target: LayoutPageJump): String =
    stringResource(
        R.string.layout_jump_target,
        stringResource(layoutNameRes(target.layout)),
        stringResource(pageTargetLabel(target.page)),
    )

private fun layoutNameRes(layout: LayoutInput.Builtin): Int =
    when (layout) {
        LayoutInput.Builtin.QWERTY26 -> R.string.layout_name_26
        LayoutInput.Builtin.MERGED14 -> R.string.layout_name_14
        LayoutInput.Builtin.MERGED18 -> R.string.layout_name_18
        LayoutInput.Builtin.PHONE9 -> R.string.layout_name_9
    }

private fun languageBehaviorLabel(behavior: LayoutLanguageSwitchBehavior?): Int =
    when (behavior) {
        null -> R.string.layout_language_follow
        LayoutLanguageSwitchBehavior.SYMBOLS -> R.string.layout_language_symbols
        LayoutLanguageSwitchBehavior.LETTERS -> R.string.layout_language_letters
    }

/** What holding the key offers: each option does one of the things a tap can do, or moves the cursor. */
@Composable
private fun LongPressFields(
    key: LayoutKey,
    allowCode: Boolean,
    literalOnly: Boolean,
    allowJump: Boolean,
    onChange: (LayoutKey) -> Unit,
) {
    val options = key.holdOptions

    fun store(change: MutableList<LayoutOption>.() -> Unit) =
        onChange(key.withHoldOptions(options.toMutableList().apply(change)))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.layout_editor_long_press),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
        )
        options.forEachIndexed { index, option ->
            LongPressOption(
                option = option,
                allowCode = allowCode,
                literalOnly = literalOnly,
                allowJump = allowJump,
                onChange = { changed -> store { set(index, changed) } },
                onUp = { store { add(index - 1, removeAt(index)) } }.takeIf { index > 0 },
                onDown = { store { add(index + 1, removeAt(index)) } }.takeIf { index < options.lastIndex },
                // What a space bar does by itself can be changed or added to, not left out.
                onRemove = { store { removeAt(index) } }.takeIf { !key.longPress.isNullOrEmpty() },
            )
            HorizontalDivider()
        }
        longPressNote(key)?.let {
            Text(
                stringResource(it),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(
            onClick = { store { add(LayoutOption.of(LayoutAction.literal("。"))) } },
            enabled = options.size < MAX_LONG_PRESS,
        ) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(R.string.layout_editor_long_press_add), modifier = Modifier.padding(start = 4.dp))
        }
    }
}

/** How the options work together, where the list alone does not say it. */
private fun longPressNote(key: LayoutKey): Int? {
    val options = key.holdOptions
    val cursor = options.any { it.action.type == LayoutActionKind.MOVE_CURSOR }
    return when {
        cursor && options.size > 1 -> R.string.layout_editor_long_press_cursor
        options.isEmpty() -> null
        key.action.type == LayoutActionKind.LANGUAGE_SWITCH -> R.string.layout_editor_long_press_language
        key.action.type == LayoutActionKind.GLOBE -> R.string.layout_editor_long_press_globe
        else -> null
    }
}

@Composable
private fun LongPressOption(
    option: LayoutOption,
    allowCode: Boolean,
    literalOnly: Boolean,
    allowJump: Boolean,
    onChange: (LayoutOption) -> Unit,
    onUp: (() -> Unit)?,
    onDown: (() -> Unit)?,
    onRemove: (() -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // The very fields of the tap: only the action they give is taken, the option keeps its own name.
        ActionFields(
            key = LayoutKey(option.label, action = option.action),
            allowCode = allowCode,
            literalOnly = literalOnly,
            allowJump = allowJump,
            onChange = { onChange(option.withAction(it.action)) },
            codes = null,
            longPress = true,
        )
        // The cursor is a slide along the key, so it has no name to show in the popup.
        if (option.action.type != LayoutActionKind.MOVE_CURSOR) {
            OutlinedTextField(
                value = option.label,
                onValueChange = { onChange(option.copy(label = it)) },
                label = { Text(stringResource(R.string.layout_editor_key_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Row(modifier = Modifier.align(Alignment.End)) {
            IconButton(onClick = { onUp?.invoke() }, enabled = onUp != null) {
                Icon(Icons.Filled.ArrowUpward, contentDescription = stringResource(R.string.toolbar_move_up))
            }
            IconButton(onClick = { onDown?.invoke() }, enabled = onDown != null) {
                Icon(Icons.Filled.ArrowDownward, contentDescription = stringResource(R.string.toolbar_move_down))
            }
            IconButton(onClick = { onRemove?.invoke() }, enabled = onRemove != null) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.layout_editor_long_press_remove),
                )
            }
        }
    }
}

private const val MAX_LONG_PRESS = 16

/**
 * When the layout or page splits on a wide surface and, for a page, how wide the gutter is and after
 * which key each row is cut. A main layout edits the gutter and the cuts in its split view instead
 * ([activationOnly], see [SplitViewControls]). [rows] are the rows being edited, so the cuts line up
 * with what the grid shows.
 */
@Composable
fun SplitEditor(
    rows: List<LayoutRow>,
    split: LayoutSplitConfiguration?,
    onChange: (LayoutSplitConfiguration?) -> Unit,
    activationOnly: Boolean = false,
) {
    val activation = split?.activation ?: LayoutSplitConfiguration.Activation.OFF
    Column {
        SectionHeader(stringResource(R.string.layout_editor_split_section))
        listOf(
            LayoutSplitConfiguration.Activation.OFF to R.string.layout_editor_split_off,
            LayoutSplitConfiguration.Activation.AUTOMATIC to R.string.layout_editor_split_automatic,
            LayoutSplitConfiguration.Activation.ALWAYS to R.string.layout_editor_split_always,
        ).forEach { (value, label) ->
            RadioRow(
                title = stringResource(label),
                selected = activation == value,
                onClick = {
                    // Off keeps an existing split (its cuts and spacing) as an explicit off; a layout
                    // that never had one stays without.
                    val next =
                        when {
                            value == LayoutSplitConfiguration.Activation.OFF && split == null -> null
                            else -> (split ?: LayoutSplitConfiguration()).copy(activation = value)
                        }
                    onChange(next)
                },
            )
        }
        if (!activationOnly && split != null && activation != LayoutSplitConfiguration.Activation.OFF) {
            SplitGapControls(split, onChange)
            rows.forEachIndexed { index, row ->
                if (row.keys.size < 2) return@forEachIndexed
                val cut = split.breakIndex(index, row.keys.size)
                CutRow(
                    row = index,
                    cut = cut,
                    size = row.keys.size,
                    onFewer = { onChange(withCut(split, rows, index, cut - 1)) },
                    onMore = { onChange(withCut(split, rows, index, cut + 1)) },
                )
            }
        }
    }
}

/** The gap between the halves: automatic by default, or a size the user sets. */
@Composable
private fun SplitGapControls(
    split: LayoutSplitConfiguration,
    onChange: (LayoutSplitConfiguration?) -> Unit,
    /** Reports the size while the slider moves, so a preview follows it; null once it is released. */
    onLive: (Float?) -> Unit = {},
) {
    ListItem(
        headlineContent = { Text(stringResource(R.string.layout_editor_split_gap_automatic)) },
        trailingContent = {
            Switch(
                checked = split.automaticGap,
                onCheckedChange = {
                    onLive(null)
                    onChange(split.copy(automaticGap = it))
                },
            )
        },
        modifier =
            Modifier.clickable {
                onLive(null)
                onChange(split.copy(automaticGap = !split.automaticGap))
            },
    )
    if (!split.automaticGap) {
        var gap by remember(split.gapFraction) { mutableStateOf(split.gapFraction.toFloat()) }
        val gapPercent = (gap * 100).roundToInt()
        val gapTitle = stringResource(R.string.layout_editor_split_gap_section)
        val gapState = stringResource(R.string.options_percent, gapPercent)
        ListItem(
            headlineContent = { Text(stringResource(R.string.layout_editor_split_gap, gapPercent)) },
            supportingContent = {
                Slider(
                    value = gap,
                    onValueChange = {
                        gap = it
                        onLive(it)
                    },
                    onValueChangeFinished = {
                        onChange(split.copy(gapFraction = gap.toDouble()))
                        onLive(null)
                    },
                    valueRange = 0f..MAX_GAP,
                    modifier =
                        Modifier.semantics {
                            contentDescription = gapTitle
                            stateDescription = gapState
                        },
                )
            },
        )
    }
}

@Composable
private fun CutRow(
    row: Int,
    cut: Int,
    size: Int,
    onFewer: () -> Unit,
    onMore: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(stringResource(R.string.layout_editor_split_row, row + 1, cut)) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onFewer, enabled = cut > 1) {
                    Icon(Icons.Filled.Remove, contentDescription = stringResource(R.string.layout_editor_split_fewer))
                }
                IconButton(onClick = onMore, enabled = cut < size - 1) {
                    Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.layout_editor_split_more))
                }
            }
        },
    )
}

/**
 * What the split view of a main layout adds under the grid: the gap (automatic unless the user sets
 * one; [onLive] feeds the grid's preview while the slider moves), where each row is cut, and the way
 * back to a split that follows the rows. The grid above is the arrangement itself, so keys are added,
 * removed, moved and changed with the ordinary tools.
 */
@Composable
fun SplitViewControls(
    split: LayoutSplitConfiguration?,
    cuts: List<Int>,
    sizes: List<Int>,
    explicit: Boolean,
    onSplit: (LayoutSplitConfiguration?) -> Unit,
    onCut: (row: Int, delta: Int) -> Unit,
    onRestore: () -> Unit,
    onLive: (Float?) -> Unit,
) {
    Column {
        SectionHeader(stringResource(R.string.layout_editor_split_gap_section))
        SplitGapControls(split ?: LayoutSplitConfiguration(), { onSplit(it) }, onLive)
        SectionHeader(stringResource(R.string.layout_editor_split_point_section))
        cuts.forEachIndexed { index, cut ->
            val size = sizes[index]
            if (size < 2) return@forEachIndexed
            CutRow(index, cut, size, onFewer = { onCut(index, -1) }, onMore = { onCut(index, +1) })
        }
        if (explicit) {
            TextButton(onClick = onRestore, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(stringResource(R.string.layout_editor_split_restore))
            }
        }
    }
}

private const val MAX_GAP = 0.85f

private fun withCut(
    split: LayoutSplitConfiguration,
    rows: List<LayoutRow>,
    row: Int,
    cut: Int,
): LayoutSplitConfiguration {
    // Every row keeps its own cut: store the middle one where none was set, then move this row's.
    val breaks = rows.indices.map { split.breakIndex(it, rows[it].keys.size) }.toMutableList()
    breaks[row] = cut
    return split.copy(rowBreaks = breaks)
}

/**
 * The side columns of a nine-key layout. While the layout still declares the preset's columns the
 * keyboard draws its own and this says so; declaring them makes every key editable here.
 */
@Composable
fun RailSections(
    usesBundledRails: Boolean,
    leading: List<LayoutKey>,
    trailing: List<LayoutKey>,
    selected: RailSelection?,
    onSelect: (RailSelection) -> Unit,
    onDeclare: () -> Unit,
    onUseBundled: () -> Unit,
    onAdd: (LayoutAuxiliaryArea.Position) -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
) {
    SectionHeader(stringResource(R.string.layout_editor_rails_section))
    if (usesBundledRails) {
        Text(
            text = stringResource(R.string.layout_editor_rails_bundled_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        TextButton(onClick = onDeclare, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(stringResource(R.string.layout_editor_rails_customize))
        }
        return
    }
    RailKeyEditor(
        leading = leading,
        trailing = trailing,
        selected = selected,
        maxKeys = PhoneKeypadRailPolicy.MAX_RAIL_KEYS,
        onSelect = onSelect,
        onAdd = onAdd,
        onMove = onMove,
        onRemove = onRemove,
    )
    TextButton(onClick = onUseBundled, modifier = Modifier.padding(horizontal = 8.dp)) {
        Text(stringResource(R.string.layout_editor_rails_use_bundled))
    }
}

/**
 * The side columns of an authored page: the keys of both columns, the width of each and whether the
 * right column also covers the bottom row.
 */
@Composable
fun PageRailSections(
    leading: List<LayoutKey>,
    trailing: List<LayoutKey>,
    leadingWidth: Double?,
    trailingWidth: Double?,
    trailingSpansBottom: Boolean,
    selected: RailSelection?,
    onSelect: (RailSelection) -> Unit,
    onAdd: (LayoutAuxiliaryArea.Position) -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
    onWidth: (LayoutAuxiliaryArea.Position, Double?) -> Unit,
    onSpansBottom: (Boolean) -> Unit,
) {
    SectionHeader(stringResource(R.string.layout_editor_rails_section))
    RailKeyEditor(
        leading = leading,
        trailing = trailing,
        selected = selected,
        maxKeys = LayoutResourceBudget.KEYS_PER_REGION,
        onSelect = onSelect,
        onAdd = onAdd,
        onMove = onMove,
        onRemove = onRemove,
    )
    Column(modifier = Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (leading.isNotEmpty()) {
            RailWidthField(R.string.page_editor_rail_width_leading, leadingWidth) {
                onWidth(LayoutAuxiliaryArea.Position.LEADING, it)
            }
        }
        if (trailing.isNotEmpty()) {
            RailWidthField(R.string.page_editor_rail_width_trailing, trailingWidth) {
                onWidth(LayoutAuxiliaryArea.Position.TRAILING, it)
            }
            val label = stringResource(R.string.page_editor_rail_spans_bottom)
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .toggleable(value = trailingSpansBottom, role = Role.Switch, onValueChange = onSpansBottom),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(checked = trailingSpansBottom, onCheckedChange = null)
            }
        }
    }
}

/** A column width in dp, a positive number or empty to follow the keyboard; a bad entry is flagged, not applied. */
@Composable
private fun RailWidthField(
    label: Int,
    width: Double?,
    onChange: (Double?) -> Unit,
) {
    var text by remember(width) { mutableStateOf(width?.let(::formatWidth).orEmpty()) }
    val parsed = if (text.isBlank()) null else text.toDoubleOrNull()
    val valid = text.isBlank() || (parsed != null && parsed > 0.0 && parsed.isFinite())
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            val value = if (it.isBlank()) null else it.toDoubleOrNull()
            if (it.isBlank() || (value != null && value > 0.0 && value.isFinite())) onChange(value)
        },
        label = { Text(stringResource(label)) },
        supportingText = {
            Text(
                stringResource(
                    if (valid) R.string.page_editor_rail_width_hint else R.string.layout_editor_key_width_invalid,
                ),
            )
        },
        isError = !valid,
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Both columns' keys with the move and remove buttons of the selected one. */
@Composable
private fun RailKeyEditor(
    leading: List<LayoutKey>,
    trailing: List<LayoutKey>,
    selected: RailSelection?,
    maxKeys: Int,
    onSelect: (RailSelection) -> Unit,
    onAdd: (LayoutAuxiliaryArea.Position) -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
) {
    RailRow(LayoutAuxiliaryArea.Position.LEADING, leading, selected, maxKeys, onSelect, onAdd)
    RailRow(LayoutAuxiliaryArea.Position.TRAILING, trailing, selected, maxKeys, onSelect, onAdd)
    if (selected != null) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            val count = (if (selected.position == LayoutAuxiliaryArea.Position.LEADING) leading else trailing).size
            ToolbarButton(Icons.Filled.ArrowUpward, R.string.layout_editor_rail_move_up, selected.index > 0) {
                onMove(-1)
            }
            ToolbarButton(
                Icons.Filled.ArrowDownward,
                R.string.layout_editor_rail_move_down,
                selected.index < count - 1,
            ) { onMove(+1) }
            ToolbarButton(Icons.Filled.Delete, R.string.layout_editor_rail_remove, true, onRemove)
        }
    }
}

@Composable
private fun RailRow(
    position: LayoutAuxiliaryArea.Position,
    keys: List<LayoutKey>,
    selected: RailSelection?,
    maxKeys: Int,
    onSelect: (RailSelection) -> Unit,
    onAdd: (LayoutAuxiliaryArea.Position) -> Unit,
) {
    val leading = position == LayoutAuxiliaryArea.Position.LEADING
    val name =
        stringResource(if (leading) R.string.layout_editor_rail_leading else R.string.layout_editor_rail_trailing)
    Text(
        text = name,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
    val emptyNote =
        if (leading) R.string.layout_editor_rail_empty_leading else R.string.layout_editor_rail_empty_trailing
    val addLabel = if (leading) R.string.layout_editor_rail_add_leading else R.string.layout_editor_rail_add_trailing
    if (keys.isEmpty()) {
        Text(
            text = stringResource(emptyNote),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        keys.forEachIndexed { index, key ->
            val at = RailSelection(position, index)
            val isSelected = at == selected
            val description = stringResource(R.string.layout_editor_rail_key_description, name, index + 1, key.label)
            Surface(
                shape = RoundedCornerShape(6.dp),
                color =
                    if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                border = if (isSelected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                modifier =
                    Modifier
                        .weight(1f)
                        .height(KEY_HEIGHT)
                        .semantics { contentDescription = description }
                        .selectable(selected = isSelected, onClick = { onSelect(at) }),
            ) {
                Text(
                    text = key.label,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                    modifier =
                        Modifier
                            .padding(horizontal = 2.dp)
                            .fillMaxSize()
                            .wrapContentSize(Alignment.Center),
                )
            }
        }
        IconButton(
            onClick = { onAdd(position) },
            enabled = keys.size < maxKeys,
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = stringResource(addLabel),
            )
        }
    }
}

/** The codes a merged key covers, as the key editor shows and changes them. */
class KeyCodesField(
    val value: String,
    val onChange: (String) -> Unit,
)
