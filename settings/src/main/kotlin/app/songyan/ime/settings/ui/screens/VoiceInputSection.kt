package app.songyan.ime.settings.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.TransferProgress
import app.songyan.ime.settings.ui.VoiceInputUiState
import app.songyan.ime.settings.ui.VoiceInputViewModel
import app.songyan.ime.settings.ui.VoiceModelError
import app.songyan.ime.settings.ui.VoiceScriptOption
import app.songyan.ime.settings.ui.VoiceSourceOrigin
import app.songyan.ime.settings.ui.components.DetailRow
import app.songyan.ime.settings.ui.components.RadioRow
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsRow
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.components.StateMessage
import app.songyan.ime.settings.ui.components.StatusCard
import app.songyan.ime.settings.ui.components.SwitchRow
import app.songyan.ime.settings.ui.components.TransferIndicator
import app.songyan.ime.voice.DeviceSpeech
import app.songyan.ime.voice.VoiceChoice
import app.songyan.ime.voice.VoiceEnding

/** What the section needs from Android: the microphone permission and the two ways to fix it. */
internal class VoicePermission(
    val granted: Boolean,
    val dialogBlocked: Boolean,
    val request: () -> Unit,
    val openSystemSettings: () -> Unit,
)

/** Reads the microphone permission, re-reading it on every return from the system page. */
@Composable
internal fun rememberVoicePermission(): VoicePermission {
    val context = LocalContext.current
    var microphoneGranted by remember { mutableStateOf(microphoneGranted(context)) }
    // The user may grant it in the system page and come back: read it again on every return.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { microphoneGranted = microphoneGranted(context) }
    // Android stops showing the dialog after the user denies it twice; the request then returns
    // false at once with no rationale, and only the app's settings page can grant it.
    var dialogBlocked by rememberSaveable { mutableStateOf(false) }
    val request =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            microphoneGranted = granted
            if (!granted) {
                val activity = context.findActivity()
                dialogBlocked = activity == null ||
                    !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)
            }
        }
    return VoicePermission(
        granted = microphoneGranted,
        dialogBlocked = dialogBlocked,
        request = { request.launch(Manifest.permission.RECORD_AUDIO) },
        openSystemSettings = { openMicrophoneSettings(context) },
    )
}

@Composable
fun VoiceInputScreen(
    onBack: (() -> Unit)?,
    viewModel: VoiceInputViewModel = viewModel(factory = VoiceInputViewModel.Factory()),
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val permission = rememberVoicePermission()
    var removing by rememberSaveable { mutableStateOf(false) }
    // Null while no download is being offered; true when turning recognition on asked for it.
    var offering by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val app = context.applicationContext
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.install(app, uri, use = permission.granted)
        }
    val turnOn = { viewModel.enableDevice({ DeviceSpeech.installed(app) }, onMissing = { offering = true }) }
    var awaitingPermission by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(permission.granted) {
        if (permission.granted && awaitingPermission) {
            awaitingPermission = false
            turnOn()
        }
    }
    LaunchedEffect(viewModel) { viewModel.checkInstalled { DeviceSpeech.installed(app) } }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    SettingsScaffold(title = stringResource(R.string.voice_title), onBack = onBack) { padding ->
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding)) {
            voiceInputSection(
                state = state,
                permission = permission,
                onEnabledChange = viewModel::setEnabled,
                onSelect = { viewModel.selectScript(it, enable = permission.granted) },
                onDeviceEnabledChange = { value ->
                    if (!value) {
                        viewModel.setEnabled(false)
                    } else if (permission.granted) {
                        turnOn()
                    } else {
                        awaitingPermission = true
                        if (permission.dialogBlocked) permission.openSystemSettings() else permission.request()
                    }
                },
                onReviewChange = viewModel::setReviewBeforeCommit,
                onRetry = viewModel::refresh,
                onDownload = { offering = false },
                onRetryDownload = {
                    viewModel.retryDownload()
                    if (!permission.granted) {
                        if (permission.dialogBlocked) permission.openSystemSettings() else permission.request()
                    }
                },
                onDismissModelError = viewModel::dismissModelError,
                onCancelDownload = viewModel::cancelDownload,
                onImport = {
                    picker.launch(
                        arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"),
                    )
                },
                onRemove = { removing = true },
            )
        }
    }
    offering?.let { replace ->
        AlertDialog(
            onDismissRequest = { offering = null },
            title = { Text(stringResource(R.string.voice_download_confirm_title)) },
            text = { Text(stringResource(R.string.voice_download_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        offering = null
                        viewModel.download(use = true, replace = replace)
                        if (!permission.granted) {
                            if (permission.dialogBlocked) permission.openSystemSettings() else permission.request()
                        }
                    },
                ) { Text(stringResource(R.string.voice_download_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { offering = null }) { Text(stringResource(R.string.scripts_cancel)) }
            },
        )
    }
    if (removing && state.model != null) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.voice_remove_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        removing = false
                        viewModel.remove(context)
                    },
                ) { Text(stringResource(R.string.voice_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { removing = false }) { Text(stringResource(R.string.scripts_cancel)) }
            },
        )
    }
}

internal fun LazyListScope.voiceInputSection(
    state: VoiceInputUiState,
    permission: VoicePermission,
    onEnabledChange: (Boolean) -> Unit,
    onSelect: (String) -> Unit,
    onDeviceEnabledChange: (Boolean) -> Unit,
    onReviewChange: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onImport: () -> Unit,
    onRemove: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onRetryDownload: () -> Unit = onDownload,
    onDismissModelError: () -> Unit = {},
) {
    // Turning recognition on asks for the microphone itself. This is for a choice already made that
    // cannot work without it, and it goes first when that choice is in use.
    val needsMicrophone =
        !permission.granted &&
            (permission.dialogBlocked || state.enabled || state.model != null || state.scripts.isNotEmpty())
    if (needsMicrophone && state.enabled) microphoneItem(permission)
    val model = state.model
    item(key = "device-switch") {
        SwitchRow(
            title = stringResource(R.string.voice_offline),
            subtitle = null,
            checked = state.deviceEnabled,
            enabled = !state.modelBusy,
            onCheckedChange = onDeviceEnabledChange,
        )
    }
    val choice = state.deviceChoice ?: VoiceChoice()
    if (state.deviceEnabled && model?.hasPolish == true) {
        item(key = "device-polish") {
            SwitchRow(
                title = stringResource(R.string.voice_polish),
                subtitle = stringResource(R.string.voice_polish_subtitle),
                checked = choice.polish,
                enabled = !state.modelBusy,
                onCheckedChange = { onSelect(choice.copy(polish = it).id) },
            )
        }
    }
    if (state.deviceEnabled && model != null) {
        item(key = "device-spacing") {
            SwitchRow(
                title = stringResource(R.string.voice_spacing),
                subtitle =
                    stringResource(if (choice.spaced) R.string.voice_spacing_on else R.string.voice_spacing_off),
                checked = choice.spaced,
                enabled = !state.modelBusy,
                onCheckedChange = { onSelect(choice.copy(spaced = it).id) },
            )
        }
    }
    if (state.deviceEnabled && model?.hasPolish == true && choice.polish) {
        item(key = "device-ending") {
            Column {
                SectionHeader(stringResource(R.string.voice_ending))
                VoiceEnding.entries.forEach { ending ->
                    RadioRow(
                        title = stringResource(endingLabel(ending)),
                        subtitle =
                            stringResource(R.string.voice_ending_long_hint).takeIf { ending == VoiceEnding.LONG },
                        selected = choice.ending == ending,
                        enabled = !state.modelBusy,
                        onClick = { onSelect(choice.copy(ending = ending).id) },
                    )
                }
            }
        }
    }
    if (state.downloading) {
        item(key = "device-download") { VoiceDownloadProgress(state.transfer, onCancelDownload) }
    } else if (model == null) {
        item(key = "device-download") {
            SettingsRow(
                title = stringResource(R.string.voice_download),
                subtitle = stringResource(R.string.voice_download_subtitle),
                enabled = !state.busy,
                onClick = onDownload,
            )
        }
    }
    item(key = "device-import") {
        SettingsRow(
            title = stringResource(if (model != null) R.string.voice_replace else R.string.voice_import),
            subtitle = stringResource(if (state.busy) R.string.voice_busy else R.string.voice_zip),
            enabled = !state.modelBusy,
            onClick = onImport,
        )
    }
    val modelError = state.modelError
    if (modelError != null) {
        item(key = "device-error") {
            val isDownload = modelError == VoiceModelError.DOWNLOAD
            StatusCard(
                headline =
                    stringResource(
                        if (isDownload) R.string.voice_download_error else R.string.voice_model_error,
                    ),
                body =
                    if (isDownload) {
                        state.downloadProblem ?: stringResource(R.string.voice_download_retry)
                    } else {
                        stringResource(modelError.bodyRes())
                    },
                icon = Icons.Outlined.WarningAmber,
                actionLabel = stringResource(R.string.voice_retry),
                onAction = if (isDownload) onRetryDownload else onImport,
                secondaryActionLabel = stringResource(R.string.action_dismiss),
                onSecondaryAction = onDismissModelError,
                isError = true,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
    if (model != null) {
        item(key = "device-remove") {
            SettingsRow(
                title = stringResource(R.string.voice_remove),
                subtitle = null,
                enabled = !state.modelBusy,
                onClick = onRemove,
            )
        }
    }
    if (needsMicrophone && !state.enabled) microphoneItem(permission)
    val externalEnabled = state.enabled && !state.deviceEnabled
    if (state.scripts.isNotEmpty() || externalEnabled) {
        item(key = "voice-switch") {
            val selected = state.scripts.any { it.id == state.selectedScriptId }
            SwitchRow(
                title = stringResource(R.string.voice_switch_title),
                subtitle =
                    when {
                        !permission.granted -> stringResource(R.string.voice_switch_needs_permission)
                        !selected -> stringResource(R.string.voice_switch_needs_source)
                        else -> null
                    },
                checked = externalEnabled,
                onCheckedChange = onEnabledChange,
                enabled = !state.busy && (externalEnabled || (permission.granted && selected)),
            )
        }
    }
    if (state.failed) {
        item(key = "voice-failed", contentType = "voice-failed") {
            StateMessage(
                title = stringResource(R.string.voice_load_failed_title),
                body = stringResource(R.string.voice_load_failed_body),
                actionLabel = stringResource(R.string.voice_retry),
                onAction = onRetry,
            )
        }
    } else if (state.scripts.isNotEmpty()) {
        items(state.scripts, key = { "voice-source-" + it.id }, contentType = { "voice-source" }) { script ->
            VoiceSourceRow(
                script = script,
                selected = script.id == state.selectedScriptId,
                enabled = !state.busy,
                onSelect = onSelect,
            )
        }
    }
    item(key = "commit-header") { SectionHeader(stringResource(R.string.voice_result)) }
    item(key = "commit-direct") {
        RadioRow(
            title = stringResource(R.string.voice_commit_direct),
            selected = !state.reviewBeforeCommit,
            onClick = { onReviewChange(false) },
        )
    }
    item(key = "commit-review") {
        RadioRow(
            title = stringResource(R.string.voice_commit_review),
            selected = state.reviewBeforeCommit,
            onClick = { onReviewChange(true) },
        )
    }
    if (state.deviceEnabled) {
        item(key = "device-gestures") {
            DetailRow(title = stringResource(R.string.voice_gestures), body = stringResource(R.string.voice_how_to))
        }
    }
}

private fun endingLabel(ending: VoiceEnding): Int =
    when (ending) {
        VoiceEnding.OFF -> R.string.voice_ending_off
        VoiceEnding.LONG -> R.string.voice_ending_long
        VoiceEnding.ON -> R.string.voice_ending_on
    }

private fun LazyListScope.microphoneItem(permission: VoicePermission) {
    item(key = "voice-permission", contentType = "voice-permission") {
        Column {
            DetailRow(
                title = stringResource(R.string.voice_permission_title),
                body = stringResource(R.string.voice_permission_denied),
            )
            if (permission.dialogBlocked) {
                PermissionAction(R.string.voice_permission_open_settings, permission.openSystemSettings)
            } else {
                PermissionAction(R.string.voice_permission_request, permission.request)
            }
        }
    }
}

@Composable
private fun VoiceDownloadProgress(
    transfer: TransferProgress?,
    onCancel: () -> Unit,
) {
    val installing = transfer?.finished == true
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(if (installing) R.string.voice_busy else R.string.features_downloading),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        TransferIndicator(transfer, Modifier.fillMaxWidth())
        if (!installing) {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.features_stop)) }
        }
    }
}

@Composable
private fun PermissionAction(
    label: Int,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.Start,
    ) {
        Button(onClick = onClick) {
            Text(stringResource(label))
        }
    }
}

@Composable
private fun VoiceSourceRow(
    script: VoiceScriptOption,
    selected: Boolean,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    val origin =
        when (val source = script.origin) {
            VoiceSourceOrigin.Pasted -> stringResource(R.string.scripts_origin_pasted)
            is VoiceSourceOrigin.File -> stringResource(R.string.scripts_origin_file, source.displayName)
            VoiceSourceOrigin.Link -> stringResource(R.string.scripts_origin_link)
            VoiceSourceOrigin.Edited -> stringResource(R.string.scripts_origin_edited)
            VoiceSourceOrigin.Addon -> stringResource(R.string.voice_addon_origin)
        }
    val status =
        stringResource(
            if (script.enabled) R.string.voice_script_enabled else R.string.voice_script_disabled,
        )
    val selectionState =
        stringResource(
            if (selected) R.string.voice_script_selected else R.string.voice_script_not_selected,
        )
    RadioRow(
        title =
            if (script.isAddon) {
                stringResource(R.string.voice_addon_option, script.name)
            } else {
                script.name
            },
        subtitle = stringResource(R.string.voice_script_summary, origin, status),
        selected = selected,
        enabled = enabled,
        onClick = { onSelect(script.id) },
        modifier = Modifier.semantics { stateDescription = selectionState },
    )
}

private fun VoiceModelError.bodyRes(): Int =
    when (this) {
        VoiceModelError.UNREADABLE_PACKAGE -> R.string.voice_model_error_unreadable
        VoiceModelError.UNEXPECTED_FILE -> R.string.voice_model_error_unexpected_file
        VoiceModelError.DUPLICATE_FILE -> R.string.voice_model_error_duplicate_file
        VoiceModelError.EMPTY_FILE -> R.string.voice_model_error_empty_file
        VoiceModelError.MODEL_TOO_LARGE -> R.string.voice_model_error_too_large
        VoiceModelError.INCOMPLETE_PACKAGE -> R.string.voice_model_error_incomplete
        VoiceModelError.UNSUPPORTED_EDITOR -> R.string.voice_model_error_unsupported_editor
        VoiceModelError.UNSUPPORTED_MODEL -> R.string.voice_model_error_unsupported_model
        VoiceModelError.UNAVAILABLE, VoiceModelError.DOWNLOAD -> R.string.voice_model_retry
    }

/** RECORD_AUDIO as the page shows it; the keyboard itself asks through its transparent activity. */
private fun microphoneGranted(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

/** App details, where the microphone permission lives; there is no per-permission system page. */
private fun openMicrophoneSettings(context: Context) {
    val intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}
