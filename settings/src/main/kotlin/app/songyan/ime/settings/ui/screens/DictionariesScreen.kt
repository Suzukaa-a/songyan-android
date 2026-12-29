package app.songyan.ime.settings.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.ImportedDictionaryInfo
import app.songyan.ime.settings.state.StoredSourceInfo
import app.songyan.ime.settings.state.StoredSourceKind
import app.songyan.ime.settings.ui.DictionaryImportUiState
import app.songyan.ime.settings.ui.HotwordsNotice
import app.songyan.ime.settings.ui.HotwordsUiState
import app.songyan.ime.settings.ui.HotwordsViewModel
import app.songyan.ime.settings.ui.SchemeImportUiState
import app.songyan.ime.settings.ui.components.DetailRow
import app.songyan.ime.settings.ui.components.ImportKind
import app.songyan.ime.settings.ui.components.ImportStatusCard
import app.songyan.ime.settings.ui.components.RadioRow
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.components.SwitchRow
import app.songyan.ime.settings.ui.components.importCardOf
import app.songyan.ime.settings.ui.normalizeDictionaryUrl

/**
 * Standalone Material 3 Dictionaries page: Songyan Pinyin community hotwords sync at the top
 * (when Songyan Pinyin is installed) followed by custom Rime dictionary import and management.
 */
@Composable
fun DictionariesScreen(
    sources: List<StoredSourceInfo>,
    importedDictionary: ImportedDictionaryInfo?,
    stackedDictionaries: List<ImportedDictionaryInfo>,
    dictionaryImport: DictionaryImportUiState,
    schemeImport: SchemeImportUiState,
    dictionaryImportAvailable: Boolean,
    onImportDictionaryFile: (List<Uri>, String?) -> Unit,
    onImportDictionaryFromUrl: (String, String?) -> Unit,
    onRemoveImportedDictionary: (String?) -> Unit,
    onDismissDictionaryImport: () -> Unit,
    onCancelImport: (ImportKind) -> Unit,
    onRetryImport: (ImportKind) -> Unit,
    onBack: (() -> Unit)?,
    hotwordsViewModel: HotwordsViewModel = viewModel(factory = HotwordsViewModel.Factory()),
) {
    val hotwords by hotwordsViewModel.uiState.collectAsStateWithLifecycle()
    val hasSongyanPinyin =
        remember(sources) {
            sources.any { SongyanPinyinScheme.isSongyanPinyin(it.schemes.map { s -> s.id }) }
        }
    DictionariesScreenContent(
        hasSongyanPinyin = hasSongyanPinyin,
        hotwords = hotwords,
        sources = sources,
        importedDictionary = importedDictionary,
        stackedDictionaries = stackedDictionaries,
        dictionaryImport = dictionaryImport,
        schemeImport = schemeImport,
        dictionaryImportAvailable = dictionaryImportAvailable,
        onSyncHotwords = hotwordsViewModel::syncNow,
        onSetHotwordsEnabled = hotwordsViewModel::setEnabled,
        onSetHotwordsAutoSync = hotwordsViewModel::setAutoSync,
        onConsumeHotwordsNotice = hotwordsViewModel::consumeNotice,
        onImportDictionaryFile = onImportDictionaryFile,
        onImportDictionaryFromUrl = onImportDictionaryFromUrl,
        onRemoveImportedDictionary = onRemoveImportedDictionary,
        onDismissDictionaryImport = onDismissDictionaryImport,
        onCancelImport = onCancelImport,
        onRetryImport = onRetryImport,
        onBack = onBack,
    )
}

@Composable
internal fun DictionariesScreenContent(
    hasSongyanPinyin: Boolean,
    hotwords: HotwordsUiState,
    sources: List<StoredSourceInfo>,
    importedDictionary: ImportedDictionaryInfo?,
    stackedDictionaries: List<ImportedDictionaryInfo>,
    dictionaryImport: DictionaryImportUiState,
    schemeImport: SchemeImportUiState,
    dictionaryImportAvailable: Boolean,
    onSyncHotwords: () -> Unit,
    onSetHotwordsEnabled: (Boolean) -> Unit,
    onSetHotwordsAutoSync: (Boolean, Boolean) -> Unit,
    onConsumeHotwordsNotice: () -> Unit,
    onImportDictionaryFile: (List<Uri>, String?) -> Unit,
    onImportDictionaryFromUrl: (String, String?) -> Unit,
    onRemoveImportedDictionary: (String?) -> Unit,
    onDismissDictionaryImport: () -> Unit,
    onCancelImport: (ImportKind) -> Unit,
    onRetryImport: (ImportKind) -> Unit,
    onBack: (() -> Unit)?,
) {
    val running = dictionaryImport is DictionaryImportUiState.Running
    val schemeRunning = schemeImport is SchemeImportUiState.Running
    val targets = sources.filter { it.kind == StoredSourceKind.SCHEME }
    val builtinName = sources.firstOrNull { it.kind == StoredSourceKind.BUILTIN }?.name
    var importTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var choosingFor by rememberSaveable { mutableStateOf<String?>(null) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) onImportDictionaryFile(uris, importTarget)
        }
    var showUrlDialog by rememberSaveable { mutableStateOf(false) }
    var urlText by rememberSaveable { mutableStateOf("") }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var removeTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmAutoSync by rememberSaveable { mutableStateOf(false) }
    val startImport: (String) -> Unit = { action ->
        if (targets.isEmpty()) {
            importTarget = null
            if (action == DICT_IMPORT_FILE) picker.launch(arrayOf("*/*")) else showUrlDialog = true
        } else {
            choosingFor = action
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }
    val noticeText =
        when (val n = hotwords.notice) {
            is HotwordsNotice.Updated -> stringResource(R.string.hotwords_updated_notice, n.entryCount)
            HotwordsNotice.UpToDate -> stringResource(R.string.hotwords_up_to_date_notice)
            is HotwordsNotice.Failed -> n.message ?: stringResource(R.string.hotwords_error_network)
            null -> null
        }
    LaunchedEffect(noticeText) {
        if (noticeText != null) {
            snackbarHostState.showSnackbar(noticeText)
            onConsumeHotwordsNotice()
        }
    }
    val importCard = importCardOf(dictionaryImport, SchemeImportUiState.Idle)

    SettingsScaffold(
        title = stringResource(R.string.dictionaries_title),
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            if (hasSongyanPinyin && hotwords.available) {
                item(key = "hotwords_header") {
                    SectionHeader(stringResource(R.string.hotwords_section))
                }
                item(key = "hotwords_status") {
                    val snap = hotwords.snapshot
                    val statusText =
                        when {
                            !snap.enabled -> stringResource(R.string.hotwords_status_disabled)
                            snap.synced && !snap.updatedAt.isNullOrBlank() ->
                                stringResource(
                                    R.string.hotwords_status_synced,
                                    snap.updatedAt.take(10),
                                    snap.entryCount,
                                )

                            else -> stringResource(R.string.hotwords_status_bundled)
                        }
                    DetailRow(
                        title = stringResource(R.string.hotwords_status_title),
                        body = statusText,
                    )
                }
                if (hotwords.syncing) {
                    item(key = "hotwords_progress") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = stringResource(R.string.hotwords_syncing),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                item(key = "hotwords_sync_button") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Button(
                            onClick = onSyncHotwords,
                            enabled = !hotwords.syncing && !running && !schemeRunning && hotwords.snapshot.enabled,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.hotwords_sync_now))
                        }
                    }
                }
                item(key = "hotwords_auto_sync") {
                    SwitchRow(
                        title = stringResource(R.string.hotwords_auto_sync_title),
                        subtitle = null,
                        checked = hotwords.snapshot.autoSyncEnabled,
                        onCheckedChange = { want ->
                            if (want) {
                                confirmAutoSync = true
                            } else {
                                onSetHotwordsAutoSync(false, hotwords.snapshot.wifiOnly)
                            }
                        },
                        enabled = !hotwords.syncing && hotwords.snapshot.enabled,
                    )
                }
                if (hotwords.snapshot.autoSyncEnabled) {
                    item(key = "hotwords_wifi_only") {
                        SwitchRow(
                            title = stringResource(R.string.hotwords_wifi_only_title),
                            subtitle = null,
                            checked = hotwords.snapshot.wifiOnly,
                            onCheckedChange = { wifi -> onSetHotwordsAutoSync(true, wifi) },
                            enabled = !hotwords.syncing && hotwords.snapshot.enabled,
                        )
                    }
                }
                item(key = "hotwords_enabled") {
                    SwitchRow(
                        title = stringResource(R.string.hotwords_enabled_title),
                        subtitle = null,
                        checked = hotwords.snapshot.enabled,
                        onCheckedChange = onSetHotwordsEnabled,
                        enabled = !hotwords.syncing && !running && !schemeRunning,
                    )
                }
            }

            if (importCard != null) {
                item(key = "dict_import_card") {
                    ImportStatusCard(
                        card = importCard,
                        onCancel = { onCancelImport(importCard.kind) },
                        onRetry = { onRetryImport(importCard.kind) },
                        onDismiss = onDismissDictionaryImport,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            item(key = "custom_dict_header") {
                SectionHeader(stringResource(R.string.dictionaries_custom_section))
            }
            if (importedDictionary != null) {
                item(key = "imported_dictionary") {
                    DictionaryEntryRow(
                        info = importedDictionary,
                        enabled = !running && !schemeRunning,
                        onRemove = {
                            removeTarget = null
                            confirmRemove = true
                        },
                    )
                }
            }
            for (stacked in stackedDictionaries) {
                item(key = "stacked_dictionary_" + stacked.targetSourceId) {
                    DictionaryEntryRow(
                        info = stacked,
                        enabled = !running && !schemeRunning,
                        onRemove = {
                            removeTarget = stacked.targetSourceId
                            confirmRemove = true
                        },
                    )
                }
            }
            if (!dictionaryImportAvailable) {
                item(key = "dict_unavailable") {
                    Text(
                        text = stringResource(R.string.schemes_dictionary_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            } else {
                item(key = "dict_actions") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { startImport(DICT_IMPORT_FILE) },
                            enabled = !running && !schemeRunning,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.schemes_dictionary_import_file))
                        }
                        OutlinedButton(
                            onClick = { startImport(DICT_IMPORT_URL) },
                            enabled = !running && !schemeRunning,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.schemes_dictionary_import_url))
                        }
                    }
                }
                item(key = "dict_note") {
                    Text(
                        text = stringResource(R.string.schemes_dictionary_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }

    if (confirmAutoSync) {
        AlertDialog(
            onDismissRequest = { confirmAutoSync = false },
            title = { Text(stringResource(R.string.hotwords_auto_sync_dialog_title)) },
            text = { Text(stringResource(R.string.hotwords_auto_sync_dialog_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmAutoSync = false
                        onSetHotwordsAutoSync(true, hotwords.snapshot.wifiOnly)
                    },
                ) {
                    Text(stringResource(R.string.hotwords_auto_sync_dialog_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmAutoSync = false }) {
                    Text(stringResource(R.string.hotwords_auto_sync_dialog_cancel))
                }
            },
        )
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.schemes_dictionary_remove_title)) },
            text = { Text(stringResource(R.string.schemes_dictionary_remove_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmRemove = false
                        onRemoveImportedDictionary(removeTarget)
                    },
                ) {
                    Text(stringResource(R.string.schemes_dictionary_remove))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) {
                    Text(stringResource(R.string.schemes_dictionary_cancel))
                }
            },
        )
    }

    if (showUrlDialog) {
        val normalized = normalizeDictionaryUrl(urlText)
        val showError = urlText.isNotBlank() && normalized == null
        AlertDialog(
            onDismissRequest = { showUrlDialog = false },
            title = { Text(stringResource(R.string.schemes_dictionary_import_url)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = urlText,
                        onValueChange = { urlText = it },
                        label = { Text(stringResource(R.string.schemes_dictionary_url_label)) },
                        singleLine = true,
                        isError = showError,
                        supportingText =
                            if (showError) {
                                { Text(stringResource(R.string.schemes_dictionary_url_invalid)) }
                            } else {
                                null
                            },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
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
                    enabled = normalized != null,
                    onClick = {
                        val url = normalized ?: return@TextButton
                        showUrlDialog = false
                        urlText = ""
                        onImportDictionaryFromUrl(url, importTarget)
                    },
                ) {
                    Text(stringResource(R.string.schemes_dictionary_url_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showUrlDialog = false }) {
                    Text(stringResource(R.string.schemes_dictionary_cancel))
                }
            },
        )
    }

    choosingFor?.let { action ->
        DictionaryTargetDialog(
            builtinName = builtinName,
            targets = targets,
            onChoose = { target ->
                choosingFor = null
                importTarget = target
                if (action == DICT_IMPORT_FILE) {
                    picker.launch(arrayOf("*/*"))
                } else {
                    showUrlDialog = true
                }
            },
            onDismiss = { choosingFor = null },
        )
    }
}

/** The package in use is the likely answer; null stands for the built-in scheme. */
internal fun defaultDictionaryTarget(
    targets: List<StoredSourceInfo>,
    hasBuiltin: Boolean,
): String? = targets.firstOrNull { it.inUse }?.id ?: if (hasBuiltin) null else targets.firstOrNull()?.id

/** Which input scheme an imported dictionary is for: the built-in one, when listed, or one package. */
@Composable
private fun DictionaryTargetDialog(
    builtinName: String?,
    targets: List<StoredSourceInfo>,
    onChoose: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf(defaultDictionaryTarget(targets, builtinName != null)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.schemes_dictionary_target_title)) },
        text = {
            LazyColumn {
                if (builtinName != null) {
                    item(key = "builtin") {
                        RadioRow(title = builtinName, selected = selected == null, onClick = { selected = null })
                    }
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

@Composable
private fun DictionaryEntryRow(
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

private const val DICT_IMPORT_FILE = "file"
private const val DICT_IMPORT_URL = "url"
