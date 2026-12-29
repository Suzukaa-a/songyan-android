package app.songyan.ime.settings.ui.screens

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.ImportedDictionaryInfo
import app.songyan.ime.settings.state.StoredSourceInfo
import app.songyan.ime.settings.ui.DictionaryImportUiState
import app.songyan.ime.settings.ui.HotwordsNotice
import app.songyan.ime.settings.ui.HotwordsUiState
import app.songyan.ime.settings.ui.HotwordsViewModel
import app.songyan.ime.settings.ui.SchemeImportUiState
import app.songyan.ime.settings.ui.components.DetailRow
import app.songyan.ime.settings.ui.components.ImportKind
import app.songyan.ime.settings.ui.components.ImportStatusCard
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.components.SwitchRow
import app.songyan.ime.settings.ui.components.importCardOf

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
    val dictionaryImportState =
        rememberDictionaryImportSectionState(
            sources = sources,
            onImportDictionaryFile = onImportDictionaryFile,
        )
    var confirmAutoSync by rememberSaveable { mutableStateOf(false) }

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
    val customDictHeader = stringResource(R.string.dictionaries_custom_section)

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

            dictionaryImportSection(
                headerTitle = customDictHeader,
                importedDictionary = importedDictionary,
                stackedDictionaries = stackedDictionaries,
                dictionaryImportAvailable = dictionaryImportAvailable,
                busy = running || schemeRunning,
                state = dictionaryImportState,
            )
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

    DictionaryImportDialogs(
        state = dictionaryImportState,
        onImportDictionaryFromUrl = onImportDictionaryFromUrl,
        onRemoveImportedDictionary = onRemoveImportedDictionary,
    )
}
