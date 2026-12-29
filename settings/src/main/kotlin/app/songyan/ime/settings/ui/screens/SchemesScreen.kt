package app.songyan.ime.settings.ui.screens

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.InstalledScheme
import app.songyan.ime.settings.state.StoredSourceInfo
import app.songyan.ime.settings.state.StoredSourceKind
import app.songyan.ime.settings.state.StoredSourceStatus
import app.songyan.ime.settings.ui.DictionaryImportUiState
import app.songyan.ime.settings.ui.EngineFeaturesUiState
import app.songyan.ime.settings.ui.SchemeImportUiState
import app.songyan.ime.settings.ui.StoredSourceUiState
import app.songyan.ime.settings.ui.components.GrammarModelActions
import app.songyan.ime.settings.ui.components.ImportKind
import app.songyan.ime.settings.ui.components.ImportStatusCard
import app.songyan.ime.settings.ui.components.ImportedModelsCard
import app.songyan.ime.settings.ui.components.RadioRow
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsRow
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.components.StateMessage
import app.songyan.ime.settings.ui.components.importCardOf
import app.songyan.ime.settings.ui.normalizeSchemeUrl

/** The state and actions behind the grammar-model card. */
data class GrammarModelCardInput(
    val state: EngineFeaturesUiState,
    val actions: GrammarModelActions,
    val onImportFile: (Uri) -> Unit,
)

/**
 * Installed input schemes and stored scheme packages.
 *
 * The scheme in use carries a selected radio row; picking another writes the preference the
 * keyboard reads before it creates its engine session. Custom dictionaries and advanced Rime
 * configuration live on their own dedicated subpages reachable from the links below.
 */
@Composable
fun SchemesScreen(
    schemes: List<InstalledScheme>,
    inUseSchemeId: String?,
    schemeImport: SchemeImportUiState,
    onDismissSchemeImport: () -> Unit,
    onAnswerSchemeLearning: (Boolean) -> Unit = {},
    onCancelImport: (ImportKind) -> Unit,
    onRetryImport: (ImportKind) -> Unit,
    onUseScheme: (String) -> Unit,
    onBack: (() -> Unit)?,
    sources: List<StoredSourceInfo> = emptyList(),
    sourceAction: StoredSourceUiState = StoredSourceUiState.Idle,
    onOpenSource: (String) -> Unit = {},
    onDismissSourceAction: () -> Unit = {},
    onAddScheme: () -> Unit = {},
    onRestoreSource: (String) -> Unit = {},
    /** A package another app handed over; nothing is imported until the user agrees. */
    incomingPackage: Uri? = null,
    onConfirmIncomingPackage: () -> Unit = {},
    onDismissIncomingPackage: () -> Unit = {},
    onOpenDictionaries: () -> Unit = {},
    rimeConfigAvailable: Boolean = false,
    onOpenRimeConfig: () -> Unit = {},
    /** The grammar-model download and import the card after a package import drives; the card is left out without it. */
    grammarModel: GrammarModelCardInput? = null,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val importCard = importCardOf(DictionaryImportUiState.Idle, schemeImport)

    val sourceMessage =
        (sourceAction as? StoredSourceUiState.Failed)?.let {
            it.message
                ?: stringResource(R.string.schemes_source_failed)
        }
    LaunchedEffect(sourceMessage) {
        if (sourceMessage != null) {
            snackbarHostState.showSnackbar(sourceMessage)
            onDismissSourceAction()
        }
    }
    val deletedMessage =
        (sourceAction as? StoredSourceUiState.Deleted)?.let {
            stringResource(R.string.schemes_source_deleted, it.name)
        }
    val undoLabel = stringResource(R.string.schemes_source_undo)
    LaunchedEffect(sourceAction) {
        val deleted = sourceAction as? StoredSourceUiState.Deleted ?: return@LaunchedEffect
        val result =
            snackbarHostState.showSnackbar(
                message = deletedMessage.orEmpty(),
                actionLabel = undoLabel,
                withDismissAction = true,
            )
        // Dismiss first: the restore request replaces the state it was offered from.
        onDismissSourceAction()
        if (result == SnackbarResult.ActionPerformed) onRestoreSource(deleted.sourceId)
    }

    val noSchemesInstalled = sources.isEmpty() && schemes.isEmpty()
    SettingsScaffold(
        title = stringResource(R.string.row_schemes_title),
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // Hide the FAB when the page already shows a prominent empty-state CTA or an active import card
        // so it never overlaps buttons at the bottom of the screen.
        floatingActionButton = {
            if (!noSchemesInstalled && importCard == null) {
                // The content overload: the icon-and-text one animates its label in a way that keeps
                // it out of the button's merged semantics, so TalkBack read only "button".
                ExtendedFloatingActionButton(onClick = onAddScheme) {
                    Icon(Icons.Outlined.Add, contentDescription = null)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.schemes_add_title))
                }
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            contentPadding = PaddingValues(bottom = if (noSchemesInstalled) 24.dp else 88.dp),
        ) {
            if (importCard != null) {
                item(key = "import_card") {
                    ImportStatusCard(
                        card = importCard,
                        onCancel = { onCancelImport(importCard.kind) },
                        onRetry = { onRetryImport(importCard.kind) },
                        onDismiss = onDismissSchemeImport,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        onAnswerOffer = onAnswerSchemeLearning,
                    )
                }
            }
            if (sources.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.schemes_sources_section)) }
                items(sources.size, key = { "source_" + sources[it].id }) { index ->
                    val source = sources[index]
                    StoredSourceRow(
                        source = source,
                        working = (sourceAction as? StoredSourceUiState.Running)?.sourceId == source.id,
                        onOpen = { onOpenSource(source.id) },
                    )
                }
            }
            item { SectionHeader(stringResource(R.string.schemes_methods_section)) }
            if (schemes.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        StateMessage(
                            title = stringResource(R.string.schemes_empty_title),
                            body = stringResource(R.string.schemes_empty_body),
                            icon = Icons.Outlined.Book,
                        )
                        if (noSchemesInstalled) {
                            Button(
                                onClick = onAddScheme,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Outlined.Add, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.schemes_add_title))
                            }
                        }
                    }
                }
            } else {
                items(schemes.size) { index ->
                    val scheme = schemes[index]
                    // The selected radio is the state; repeating 正在使用/未使用 under every name
                    // would only add noise.
                    RadioRow(
                        title = scheme.name,
                        selected = scheme.id == inUseSchemeId,
                        onClick = { onUseScheme(scheme.id) },
                    )
                }
            }
            item(key = "grammar_model_card") {
                ImportedModelsCard(
                    schemeImport,
                    grammarModel,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (!noSchemesInstalled) {
                item(key = "dictionaries_link") {
                    SettingsRow(
                        title = stringResource(R.string.row_dictionaries_title),
                        subtitle = stringResource(R.string.row_dictionaries_subtitle),
                        onClick = onOpenDictionaries,
                    )
                }
                if (rimeConfigAvailable) {
                    item(key = "advanced_rime_config_link") {
                        SettingsRow(
                            title = stringResource(R.string.rime_config_entry_title),
                            subtitle = stringResource(R.string.rime_config_entry_subtitle),
                            onClick = onOpenRimeConfig,
                        )
                    }
                }
            }
        }
    }

    if (incomingPackage != null) {
        AlertDialog(
            onDismissRequest = onDismissIncomingPackage,
            title = { Text(stringResource(R.string.schemes_incoming_title)) },
            text = { Text(stringResource(R.string.schemes_incoming_body)) },
            confirmButton = {
                TextButton(onClick = onConfirmIncomingPackage) {
                    Text(stringResource(R.string.schemes_incoming_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissIncomingPackage) {
                    Text(stringResource(R.string.schemes_dictionary_cancel))
                }
            },
        )
    }
}

@Composable
internal fun BodyText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

/** The status line of a stored package: a package whose files the one in use reads is used, not idle. */
@Composable
internal fun sourceStatusText(
    source: StoredSourceInfo,
    working: Boolean,
): String =
    when {
        working -> stringResource(R.string.schemes_source_working)
        source.status == StoredSourceStatus.DAMAGED -> stringResource(R.string.schemes_status_damaged)
        source.status == StoredSourceStatus.UPDATE_AVAILABLE ->
            stringResource(R.string.schemes_status_update_available)
        source.inUse -> stringResource(R.string.schemes_status_in_use)
        source.usedBy != null -> stringResource(R.string.schemes_status_used_by, source.usedBy)
        else -> stringResource(R.string.schemes_status_not_in_use)
    }

/** One stored input scheme: its name, kind and status; tapping it opens the page with its actions. */
@Composable
private fun StoredSourceRow(
    source: StoredSourceInfo,
    working: Boolean,
    onOpen: () -> Unit,
) {
    val kind =
        stringResource(
            when (source.kind) {
                StoredSourceKind.BUILTIN -> R.string.schemes_source_kind_builtin
                StoredSourceKind.DICTIONARY -> R.string.schemes_source_kind_dictionary
                StoredSourceKind.SCHEME -> R.string.schemes_source_kind_scheme
                StoredSourceKind.DATA -> R.string.schemes_source_kind_data
            },
        )
    val status = sourceStatusText(source, working)
    ListItem(
        headlineContent = { Text(source.name) },
        supportingContent = { Text(if (source.status == StoredSourceStatus.DAMAGED) status else "$kind · $status") },
        modifier = Modifier.clickable(role = Role.Button, onClick = onOpen),
    )
}

@Composable
internal fun SchemeLinkDialog(
    url: String,
    onUrlChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val valid = normalizeSchemeUrl(url) != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.schemes_scheme_import_link)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = onUrlChange,
                    label = { Text(stringResource(R.string.schemes_scheme_link_label)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    isError = url.isNotBlank() && !valid,
                    supportingText = {
                        if (url.isNotBlank() && !valid) Text(stringResource(R.string.schemes_scheme_link_invalid))
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.schemes_scheme_link_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = valid) {
                Text(stringResource(R.string.schemes_scheme_link_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.schemes_dictionary_cancel)) }
        },
    )
}

/** A scheme package is a ZIP archive; some document providers expose it as generic binary only. */
internal val SCHEME_ARCHIVE_MIME_TYPES = arrayOf("application/zip", "application/octet-stream")
