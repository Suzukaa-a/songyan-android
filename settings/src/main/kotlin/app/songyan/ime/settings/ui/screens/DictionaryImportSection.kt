package app.songyan.ime.settings.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.ImportedDictionaryInfo
import app.songyan.ime.settings.state.StoredSourceInfo
import app.songyan.ime.settings.state.StoredSourceKind
import app.songyan.ime.settings.ui.components.RadioRow
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.normalizeDictionaryUrl

/**
 * Holds saveable dialog and target-selection state for the shared custom dictionary import section,
 * along with the document picker launcher.
 */
@Stable
internal class DictionaryImportSectionState(
    importTargetState: MutableState<String?>,
    choosingForState: MutableState<String?>,
    showUrlDialogState: MutableState<Boolean>,
    urlTextState: MutableState<String>,
    confirmRemoveState: MutableState<Boolean>,
    removeTargetState: MutableState<String?>,
    private val launchFilePicker: () -> Unit,
) {
    var importTarget by importTargetState
    var choosingFor by choosingForState
    var showUrlDialog by showUrlDialogState
    var urlText by urlTextState
    var confirmRemove by confirmRemoveState
    var removeTarget by removeTargetState
    internal var targets: List<StoredSourceInfo> by mutableStateOf(emptyList())
    internal var builtinName: String? by mutableStateOf(null)

    fun startImportFile() = startImport(DICT_IMPORT_FILE)

    fun startImportUrl() = startImport(DICT_IMPORT_URL)

    fun requestRemove(targetSourceId: String?) {
        removeTarget = targetSourceId
        confirmRemove = true
    }

    fun chooseTarget(target: String?) {
        val action = choosingFor ?: return
        choosingFor = null
        importTarget = target
        if (action == DICT_IMPORT_FILE) {
            launchFilePicker()
        } else {
            showUrlDialog = true
        }
    }

    private fun startImport(action: String) {
        if (targets.isEmpty()) {
            importTarget = null
            if (action == DICT_IMPORT_FILE) {
                launchFilePicker()
            } else {
                showUrlDialog = true
            }
        } else {
            choosingFor = action
        }
    }
}

/**
 * Remembers the saveable state and multi-document picker launcher backing [dictionaryImportSection]
 * and [DictionaryImportDialogs].
 */
@Composable
internal fun rememberDictionaryImportSectionState(
    sources: List<StoredSourceInfo>,
    onImportDictionaryFile: (List<Uri>, String?) -> Unit,
): DictionaryImportSectionState {
    // With imported scheme packages the user first says which one the dictionary is for.
    val targets = remember(sources) { sources.filter { it.kind == StoredSourceKind.SCHEME } }
    val builtinName = remember(sources) { sources.firstOrNull { it.kind == StoredSourceKind.BUILTIN }?.name }
    val importTargetState = rememberSaveable { mutableStateOf<String?>(null) }
    val choosingForState = rememberSaveable { mutableStateOf<String?>(null) }
    val showUrlDialogState = rememberSaveable { mutableStateOf(false) }
    val urlTextState = rememberSaveable { mutableStateOf("") }
    val confirmRemoveState = rememberSaveable { mutableStateOf(false) }
    val removeTargetState = rememberSaveable { mutableStateOf<String?>(null) }
    val currentOnImportFile by rememberUpdatedState(onImportDictionaryFile)
    // Several files: a dictionary may import others (import_tables), picked together with it.
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) currentOnImportFile(uris, importTargetState.value)
        }
    val state =
        remember(
            importTargetState,
            choosingForState,
            showUrlDialogState,
            urlTextState,
            confirmRemoveState,
            removeTargetState,
            picker,
        ) {
            DictionaryImportSectionState(
                importTargetState = importTargetState,
                choosingForState = choosingForState,
                showUrlDialogState = showUrlDialogState,
                urlTextState = urlTextState,
                confirmRemoveState = confirmRemoveState,
                removeTargetState = removeTargetState,
                launchFilePicker = { picker.launch(arrayOf("*/*")) },
            )
        }
    state.targets = targets
    state.builtinName = builtinName
    return state
}

/**
 * Shared custom dictionary section rendered inside a [LazyColumn]: section header, imported and
 * stacked dictionary rows, and file/URL import actions (or an unavailable notice).
 */
internal fun LazyListScope.dictionaryImportSection(
    headerTitle: String,
    importedDictionary: ImportedDictionaryInfo?,
    stackedDictionaries: List<ImportedDictionaryInfo>,
    dictionaryImportAvailable: Boolean,
    busy: Boolean,
    state: DictionaryImportSectionState,
) {
    item(key = "dictionary_section_header") { SectionHeader(headerTitle) }
    if (importedDictionary != null) {
        item(key = "imported_dictionary") {
            ImportedDictionaryRow(
                info = importedDictionary,
                enabled = !busy,
                onRemove = { state.requestRemove(null) },
            )
        }
    }
    for (stacked in stackedDictionaries) {
        item(key = "stacked_dictionary_" + stacked.targetSourceId) {
            ImportedDictionaryRow(
                info = stacked,
                enabled = !busy,
                onRemove = { state.requestRemove(stacked.targetSourceId) },
            )
        }
    }
    if (!dictionaryImportAvailable) {
        item(key = "dictionary_unavailable") {
            BodyText(stringResource(R.string.schemes_dictionary_unavailable))
        }
    } else {
        item(key = "dictionary_actions") {
            // Stacked instead of side by side so long labels and font scale 1.3 never squeeze
            // a button below its text.
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Document providers disagree on the MIME type of a .dict.yaml file, so the
                // picker cannot filter more than "anything".
                Button(
                    onClick = state::startImportFile,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.schemes_dictionary_import_file))
                }
                OutlinedButton(
                    onClick = state::startImportUrl,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.schemes_dictionary_import_url))
                }
            }
        }
        item(key = "dictionary_note") {
            BodyText(stringResource(R.string.schemes_dictionary_note))
        }
    }
}

/**
 * Dialogs driven by [DictionaryImportSectionState]: URL import, target scheme picker, and
 * dictionary removal confirmation.
 */
@Composable
internal fun DictionaryImportDialogs(
    state: DictionaryImportSectionState,
    onImportDictionaryFromUrl: (String, String?) -> Unit,
    onRemoveImportedDictionary: (String?) -> Unit,
) {
    if (state.showUrlDialog) {
        DictionaryUrlDialog(
            url = state.urlText,
            onUrlChange = { state.urlText = it },
            onConfirm = { normalizedUrl ->
                state.showUrlDialog = false
                state.urlText = ""
                onImportDictionaryFromUrl(normalizedUrl, state.importTarget)
            },
            onDismiss = { state.showUrlDialog = false },
        )
    }

    if (state.choosingFor != null) {
        DictionaryTargetDialog(
            builtinName = state.builtinName ?: stringResource(R.string.schemes_dictionary_target_builtin),
            targets = state.targets,
            onChoose = state::chooseTarget,
            onDismiss = { state.choosingFor = null },
        )
    }

    if (state.confirmRemove) {
        AlertDialog(
            onDismissRequest = { state.confirmRemove = false },
            title = { Text(stringResource(R.string.schemes_dictionary_remove_title)) },
            text = { Text(stringResource(R.string.schemes_dictionary_remove_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        state.confirmRemove = false
                        onRemoveImportedDictionary(state.removeTarget)
                    },
                ) {
                    Text(stringResource(R.string.schemes_dictionary_remove))
                }
            },
            dismissButton = {
                TextButton(onClick = { state.confirmRemove = false }) {
                    Text(stringResource(R.string.schemes_dictionary_cancel))
                }
            },
        )
    }
}

@Composable
private fun ImportedDictionaryRow(
    info: ImportedDictionaryInfo,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(info.name) },
        supportingContent = {
            Column {
                Text(
                    stringResource(R.string.schemes_dictionary_entry_count, info.entryCount) +
                        " · " +
                        stringResource(
                            if (info.inUse) R.string.schemes_status_in_use else R.string.schemes_status_not_in_use,
                        ),
                )
                info.targetName?.let { target ->
                    Text(stringResource(R.string.schemes_dictionary_stacked_on, target))
                }
            }
        },
        trailingContent = {
            TextButton(onClick = onRemove, enabled = enabled) {
                Text(stringResource(R.string.schemes_dictionary_remove))
            }
        },
    )
}

@Composable
private fun DictionaryUrlDialog(
    url: String,
    onUrlChange: (String) -> Unit,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val normalized = normalizeDictionaryUrl(url)
    val showError = url.isNotBlank() && normalized == null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.schemes_dictionary_import_url)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = onUrlChange,
                    label = { Text(stringResource(R.string.schemes_dictionary_url_label)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    isError = showError,
                    supportingText =
                        if (showError) {
                            { Text(stringResource(R.string.schemes_dictionary_url_invalid)) }
                        } else {
                            null
                        },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.schemes_dictionary_url_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val normalizedUrl = normalized ?: return@TextButton
                    onConfirm(normalizedUrl)
                },
                enabled = normalized != null,
            ) {
                Text(stringResource(R.string.schemes_dictionary_url_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.schemes_dictionary_cancel))
            }
        },
    )
}

/** Which input scheme an imported dictionary is for: the built-in input methods or one package. */
@Composable
private fun DictionaryTargetDialog(
    builtinName: String,
    targets: List<StoredSourceInfo>,
    onChoose: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    // The source in use is the likely answer, so it starts selected.
    var selected by rememberSaveable { mutableStateOf(targets.firstOrNull { it.inUse }?.id) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.schemes_dictionary_target_title)) },
        text = {
            LazyColumn {
                item(key = "builtin") {
                    RadioRow(title = builtinName, selected = selected == null, onClick = { selected = null })
                }
                items(targets.size, key = { targets[it].id }) { index ->
                    val target = targets[index]
                    RadioRow(title = target.name, selected = selected == target.id, onClick = { selected = target.id })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onChoose(selected) }) {
                Text(stringResource(R.string.schemes_dictionary_target_continue))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.schemes_dictionary_cancel)) }
        },
    )
}

private const val DICT_IMPORT_FILE = "file"
private const val DICT_IMPORT_URL = "url"
