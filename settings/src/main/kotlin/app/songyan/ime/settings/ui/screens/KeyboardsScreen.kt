package app.songyan.ime.settings.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.songyan.ime.keyboard.engine.KeyboardResourceSet
import app.songyan.ime.keyboard.engine.PublishedKeyboard
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.layout.LayoutDefinition
import app.songyan.ime.layout.UserKeyboards
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.KeyboardGroup
import app.songyan.ime.settings.state.KeyboardLayoutOption
import app.songyan.ime.settings.state.KeyboardList
import app.songyan.ime.settings.state.KeyboardStatus
import app.songyan.ime.settings.state.SettingsPreferences
import app.songyan.ime.settings.state.SettingsPreferencesHolder
import app.songyan.ime.settings.state.StoredSourceInfo
import app.songyan.ime.settings.state.generatedLayout
import app.songyan.ime.settings.state.layoutDisplayName
import app.songyan.ime.settings.ui.components.RadioRow
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsRow
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.text
import kotlinx.coroutines.launch

/**
 * 我的键盘: a flat list of the user's added keyboards for the active input scheme.
 * Tapping a row switches to it immediately, the trailing button removes it (never the one in use),
 * and a single "Add keyboard" entry opens a multi-select dialog grouped by input method.
 */
@Composable
fun KeyboardsScreen(
    list: KeyboardList,
    onUse: (PublishedKeyboard) -> Unit,
    onAdd: (PublishedKeyboard, LayoutDefinition?) -> Unit,
    onRemove: (PublishedKeyboard) -> Unit,
    onBack: (() -> Unit)?,
    onAddAll: (List<Pair<PublishedKeyboard, LayoutDefinition?>>) -> Unit = { items ->
        items.forEach { (keyboard, layout) -> onAdd(keyboard, layout) }
    },
    otherSources: List<StoredSourceInfo> = emptyList(),
    preferences: SettingsPreferences = SettingsPreferencesHolder.current,
    onOpenLayouts: () -> Unit = {},
    onOpenPages: () -> Unit = {},
    onOpenComposition: () -> Unit = {},
    onOpenSchemes: () -> Unit = {},
) {
    var addDialogOpen by rememberSaveable { mutableStateOf(false) }
    val hiddenSchemas by preferences.menuHiddenSchemas.collectAsStateWithLifecycle(emptySet())
    val scope = rememberCoroutineScope()
    val inUse = stringResource(R.string.keyboard_menu_in_use)
    val hasAddable = list.groups.any { it.addable.isNotEmpty() }
    val addedRows = list.groups.flatMap { group -> group.keyboards.map { group to it } }
    val multipleMethods = list.groups.size > 1

    SettingsScaffold(
        title = stringResource(R.string.row_keyboards_title),
        onBack = onBack,
        actions = {
            if (hasAddable) {
                IconButton(onClick = { addDialogOpen = true }) {
                    Icon(
                        Icons.Outlined.Add,
                        contentDescription = stringResource(R.string.keyboards_add),
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 16.dp),
        ) {
            Text(
                text =
                    stringResource(
                        if (list.groups.isEmpty()) R.string.keyboards_current_none else R.string.keyboards_body,
                    ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
            if (list.groups.isNotEmpty()) {
                val sectionTitle =
                    if (!multipleMethods) {
                        val sole = list.groups.first()
                        sole.schemeName.ifEmpty { sole.schemeId }
                    } else {
                        stringResource(R.string.keyboards_added_section)
                    }
                SectionHeader(sectionTitle)
                Column(modifier = Modifier.selectableGroup()) {
                    for ((group, row) in addedRows) {
                        val methodName = group.schemeName.ifEmpty { group.schemeId }
                        val layoutName = row.layoutName.text()
                        val displayTitle =
                            if (multipleMethods) {
                                stringResource(R.string.keyboard_title, methodName, layoutName)
                            } else {
                                layoutName
                            }
                        val missing =
                            if (row.missingCodes.isEmpty()) {
                                null
                            } else {
                                stringResource(R.string.keyboards_missing_codes, row.missingCodes.joinToString(" "))
                            }
                        val state =
                            when (row.status) {
                                KeyboardStatus.READY -> null
                                KeyboardStatus.PREPARING -> stringResource(R.string.keyboards_preparing)
                                KeyboardStatus.UNAVAILABLE -> stringResource(R.string.keyboards_unavailable)
                            }
                        RadioRow(
                            title = displayTitle,
                            enabled = row.status == KeyboardStatus.READY,
                            subtitle =
                                listOfNotNull(
                                    inUse.takeIf { row.inUse },
                                    state,
                                    missing,
                                ).joinToString("\n").ifEmpty { null },
                            selected = row.inUse,
                            onClick = { onUse(row.keyboard) },
                            trailing = {
                                // The keyboard in use stays in the menu, so it has nothing to remove.
                                if (!row.inUse) {
                                    IconButton(onClick = { onRemove(row.keyboard) }) {
                                        Icon(
                                            Icons.Outlined.Close,
                                            contentDescription =
                                                stringResource(
                                                    R.string.keyboards_remove,
                                                    stringResource(R.string.keyboard_title, methodName, layoutName),
                                                ),
                                        )
                                    }
                                }
                            },
                        )
                    }
                }
                if (hasAddable) {
                    SettingsRow(
                        title = stringResource(R.string.keyboards_add),
                        subtitle = null,
                        icon = Icons.Outlined.Add,
                        onClick = { addDialogOpen = true },
                    )
                }
            }
            for (source in otherSources) {
                OtherSourceKeyboards(
                    source = source,
                    stored = list.stored,
                    hidden = hiddenSchemas,
                    onChange = { shown, id ->
                        scope.launch {
                            if (id in list.stored.schemes) {
                                val updated =
                                    if (shown) {
                                        list.stored.copy(
                                            keyboards =
                                                PublishedKeyboard.adding(
                                                    PublishedKeyboard(id, KeyboardLayoutKind.QWERTY26),
                                                    list.stored.keyboards,
                                                ),
                                        )
                                    } else {
                                        list.stored.copy(
                                            keyboards = list.stored.keyboards.filterNot { it.schemaID == id },
                                        )
                                    }
                                preferences.setMyKeyboards(updated)
                                if (shown && id in hiddenSchemas) {
                                    preferences.setMenuHiddenSchemas(hiddenSchemas - id)
                                }
                            } else {
                                preferences.setMenuHiddenSchemas(
                                    if (shown) {
                                        hiddenSchemas - id
                                    } else {
                                        hiddenSchemas + id
                                    },
                                )
                            }
                        }
                    },
                )
            }

            SectionHeader(stringResource(R.string.keyboards_pages_section))
            SettingsRow(
                title = stringResource(R.string.composition_title),
                subtitle =
                    stringResource(
                        if (list.current ==
                            null
                        ) {
                            R.string.composition_needs_scheme
                        } else {
                            R.string.composition_entry_body
                        },
                    ),
                onClick = if (list.current == null) onOpenSchemes else onOpenComposition,
            )
            SettingsRow(
                title = stringResource(R.string.layouts_title),
                subtitle = stringResource(R.string.layouts_entry_body),
                onClick = onOpenLayouts,
            )
            SettingsRow(
                title = stringResource(R.string.pages_title),
                subtitle = stringResource(R.string.pages_entry_body),
                onClick = onOpenPages,
            )
        }
    }
    if (addDialogOpen && hasAddable) {
        AddKeyboardsMultiDialog(
            groups = list.groups.filter { it.offered.isNotEmpty() },
            onConfirm = { items ->
                onAddAll(items)
                addDialogOpen = false
            },
            onDismiss = { addDialogOpen = false },
        )
    }
}

/**
 * Unified multi-select dialog listing all input methods and their offered layouts.
 * Already-added keyboards are checked and disabled so users cannot accidentally remove here.
 */
@Composable
internal fun AddKeyboardsMultiDialog(
    groups: List<KeyboardGroup>,
    onConfirm: (List<Pair<PublishedKeyboard, LayoutDefinition?>>) -> Unit,
    onDismiss: () -> Unit,
) {
    var pending by remember { mutableStateOf<Map<String, Pair<PublishedKeyboard, LayoutDefinition?>>>(emptyMap()) }
    val showGroupHeaders = groups.size > 1
    val dialogTitle =
        if (groups.size == 1) {
            val sole = groups.first()
            stringResource(R.string.keyboards_add_title, sole.schemeName.ifEmpty { sole.schemeId })
        } else {
            stringResource(R.string.keyboards_add)
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                for (group in groups) {
                    if (showGroupHeaders) {
                        Text(
                            text = group.schemeName.ifEmpty { group.schemeId },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        )
                    }
                    for (row in group.offered) {
                        val title = row.layoutName.text()
                        val key = row.keyboard.id
                        val checked = row.added || key in pending
                        val subtitle =
                            when {
                                row.added -> stringResource(R.string.keyboards_already_added)
                                row.missingCodes.isNotEmpty() ->
                                    stringResource(R.string.keyboards_missing_codes, row.missingCodes.joinToString(" "))
                                else -> null
                            }
                        val toggle = {
                            if (!row.added) {
                                pending =
                                    if (key in pending) {
                                        pending - key
                                    } else {
                                        pending + (key to (row.keyboard to group.generatedLayout(row, title)))
                                    }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .semantics(mergeDescendants = true) {
                                        if (row.added) disabled()
                                    }.clickable(enabled = !row.added, role = Role.Checkbox, onClick = toggle)
                                    .padding(vertical = 8.dp),
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = null,
                                enabled = !row.added,
                            )
                            Column(modifier = Modifier.padding(start = 12.dp)) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color =
                                        if (row.added) {
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                )
                                if (subtitle != null) {
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(pending.values.toList()) },
                enabled = pending.isNotEmpty(),
            ) {
                Text(
                    if (pending.isEmpty()) {
                        stringResource(R.string.keyboards_add_confirm)
                    } else {
                        stringResource(R.string.keyboards_add_confirm_count, pending.size)
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.schemes_dictionary_cancel)) }
        },
    )
}

/** Single-method add dialog used from the input scheme detail page. */
@Composable
internal fun AddKeyboardDialog(
    group: KeyboardGroup,
    onAdd: (PublishedKeyboard, LayoutDefinition?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.keyboards_add_title, group.schemeName.ifEmpty { group.schemeId })) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                for (row in group.offered) {
                    val title = row.layoutName.text()
                    SettingsRow(
                        title = title,
                        subtitle =
                            when {
                                row.added -> stringResource(R.string.keyboards_already_added)
                                row.missingCodes.isNotEmpty() ->
                                    stringResource(R.string.keyboards_missing_codes, row.missingCodes.joinToString(" "))
                                else -> null
                            },
                        onClick = { onAdd(row.keyboard, group.generatedLayout(row, title)) },
                        enabled = !row.added,
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.schemes_dictionary_cancel)) }
        },
    )
}

/**
 * The input methods of another input scheme as keyboards. Their layouts are not known until that
 * scheme is in use, so each is listed on the 26-key keyboard; taking one out hides it from the
 * keyboard menu, and the ones taken out can be added back.
 */
@Composable
private fun OtherSourceKeyboards(
    source: StoredSourceInfo,
    stored: UserKeyboards.Stored,
    hidden: Set<String>,
    onChange: (shown: Boolean, schemeId: String) -> Unit,
) {
    val schemes = source.schemes.filterNot { KeyboardResourceSet.EncodingAdapter.isGeneratedID(it.id) }
    if (schemes.isEmpty()) return
    var adding by rememberSaveable(source.name) { mutableStateOf(false) }
    val layout = layoutDisplayName(null, KeyboardLayoutOption.QWERTY26).text()
    SectionHeader(source.name)
    for (scheme in schemes.filter { UserKeyboards.isOffered(it.id, stored, hidden) }) {
        SettingsRow(
            title = scheme.name,
            subtitle = layout,
            onClick = {},
            trailing = {
                IconButton(onClick = { onChange(false, scheme.id) }) {
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription =
                            stringResource(
                                R.string.keyboards_remove,
                                stringResource(R.string.keyboard_title, scheme.name, layout),
                            ),
                    )
                }
            },
        )
    }
    val removed = schemes.filterNot { UserKeyboards.isOffered(it.id, stored, hidden) }
    if (removed.isNotEmpty()) {
        SettingsRow(
            title = stringResource(R.string.keyboards_add),
            subtitle = null,
            icon = Icons.Outlined.Add,
            onClick = { adding = true },
        )
    }
    if (adding && removed.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(stringResource(R.string.keyboards_add_title, source.name)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    for (scheme in removed) {
                        SettingsRow(
                            title = scheme.name,
                            subtitle = layout,
                            onClick = {
                                onChange(true, scheme.id)
                                adding = false
                            },
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { adding = false }) { Text(stringResource(R.string.schemes_dictionary_cancel)) }
            },
        )
    }
}
