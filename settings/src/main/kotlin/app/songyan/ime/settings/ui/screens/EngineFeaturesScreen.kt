package app.songyan.ime.settings.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SyncProblem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.songyan.ime.packages.EngineFeatureReport.Availability
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.EngineFeaturesSnapshot
import app.songyan.ime.settings.state.LuaComponentInfo
import app.songyan.ime.settings.ui.EngineFeaturesUiState
import app.songyan.ime.settings.ui.EngineFeaturesViewModel
import app.songyan.ime.settings.ui.components.DetailRow
import app.songyan.ime.settings.ui.components.ImeDialog
import app.songyan.ime.settings.ui.components.InlineLoadingState
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.components.StateMessage
import app.songyan.ime.settings.ui.components.SwitchRow
import app.songyan.ime.settings.ui.components.TransferIndicator
import app.songyan.ime.settings.ui.normalizeDictionaryUrl

/**
 * The scheme's Lua components for the input method in use. The grammar and language models belong
 * to each input method and are set from its input scheme ([MethodModelsScreen]). Everything shown
 * is read from the keyboard's current build; a change is saved by deploying it, which the screen
 * waits for.
 */
@Composable
fun EngineFeaturesScreen(
    schemaId: String?,
    schemaName: String?,
    onBack: (() -> Unit)?,
    viewModel: EngineFeaturesViewModel = viewModel(factory = EngineFeaturesViewModel.Factory()),
) {
    LaunchedEffect(schemaId) { viewModel.show(schemaId) }
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    SettingsScaffold(
        title = stringResource(R.string.features_title),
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
            if (!schemaName.isNullOrEmpty()) {
                Text(
                    text = stringResource(R.string.features_current, schemaName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            FeatureChangeStatus(state, viewModel)
            val snapshot = state.snapshot
            when {
                state.loading -> InlineLoadingState(label = stringResource(R.string.features_loading))
                snapshot == null ->
                    StateMessage(
                        title = stringResource(R.string.features_title),
                        body = stringResource(R.string.features_unavailable),
                        icon = Icons.Outlined.SyncProblem,
                        actionLabel = stringResource(R.string.features_retry),
                        onAction = viewModel::reload,
                    )
                else ->
                    FeatureRows(
                        snapshot = snapshot,
                        enabled = !state.saving,
                        onLuaComponent = viewModel::setLuaComponent,
                    )
            }
        }
    }
}

@Composable
private fun FeatureRows(
    snapshot: EngineFeaturesSnapshot,
    enabled: Boolean,
    onLuaComponent: (String, Boolean) -> Unit,
) {
    if (snapshot.luaComponents.isEmpty()) {
        DetailRow(
            title = stringResource(R.string.features_lua_section),
            body = stringResource(R.string.features_lua_empty),
        )
        return
    }
    SectionHeader(stringResource(R.string.features_lua_section))
    if (snapshot.lua == Availability.SCHEME) {
        Text(
            text = stringResource(R.string.features_lua_scheme_managed),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
    snapshot.luaComponents.forEach { component ->
        SwitchRow(
            title = component.displayName,
            subtitle = luaKind(component),
            checked = component.enabled,
            onCheckedChange = { onLuaComponent(component.prescription, it) },
            enabled = enabled && snapshot.lua == Availability.AVAILABLE,
        )
    }
}

@Composable
private fun luaKind(component: LuaComponentInfo): String {
    val kind =
        stringResource(
            when (component.list) {
                "processors" -> R.string.features_lua_processors
                "segmentors" -> R.string.features_lua_segmentors
                "translators" -> R.string.features_lua_translators
                else -> R.string.features_lua_filters
            },
        )
    return if (component.list == "processors") stringResource(R.string.features_lua_affects_input, kind) else kind
}

/** Asks for an https link; the keyboard and settings only go online after this dialog's "Import". */
@Composable
internal fun FeatureLinkDialog(
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var url by rememberSaveable { mutableStateOf("") }
    val valid = normalizeDictionaryUrl(url) != null
    ImeDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.features_link_import),
        confirmButton = {
            TextButton(onClick = { onConfirm(url.trim()) }, enabled = valid) {
                Text(stringResource(R.string.features_link_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.features_cancel)) } },
    ) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        OutlinedTextField(
            value = url,
            onValueChange = { url = it },
            label = { Text(stringResource(R.string.features_link_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            isError = url.isNotBlank() && !valid,
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
        Text(
            text = stringResource(R.string.features_link_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The change in flight (with the download's progress) or the last change's failure. */
@Composable
internal fun FeatureChangeStatus(
    state: EngineFeaturesUiState,
    viewModel: EngineFeaturesViewModel,
) {
    if (state.saving) {
        // Once the file has arrived the rest is the install, which cannot be stopped halfway.
        val downloading = state.cancellable && state.transfer?.finished != true
        TransferIndicator(state.transfer, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        Text(
            text =
                stringResource(
                    if (downloading) R.string.features_downloading else R.string.features_saving,
                ),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (downloading) {
            TextButton(onClick = viewModel::cancelDownload, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(stringResource(R.string.features_stop))
            }
        }
    }
    if (state.failed) {
        // The reason stays until the user closes it; a download that can work on a second try offers one.
        Text(
            text = state.failure ?: stringResource(R.string.features_error_generic),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Row(modifier = Modifier.padding(horizontal = 8.dp)) {
            if (state.retryable) {
                TextButton(onClick = viewModel::retry) { Text(stringResource(R.string.features_retry)) }
            }
            TextButton(onClick = viewModel::consumeFailure) { Text(stringResource(R.string.features_dismiss)) }
        }
    }
}
