package app.songyan.ime.settings.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.unit.dp
import app.songyan.ime.settings.R
import app.songyan.ime.settings.ui.RimeConfigMessage
import app.songyan.ime.settings.ui.RimeConfigUiState
import app.songyan.ime.settings.ui.components.SettingsScaffold

/**
 * Dedicated subpage for managing custom RIME `.custom.yaml` files and Lua scripts.
 */
@Composable
fun RimeConfigScreen(
    rimeConfig: RimeConfigUiState,
    busy: Boolean = false,
    rimeConfigIntents: () -> List<Intent> = { emptyList() },
    onRimeConfigNoFilesApp: () -> Unit = {},
    onApplyRimeConfig: () -> Unit = {},
    onDismissRimeConfigMessage: () -> Unit = {},
    onOpenRimeEditor: (key: String) -> Unit = {},
    onRestoreRimeFile: (String) -> Unit = {},
    onDismissRimeOverrideNotice: () -> Unit = {},
    onCreateRimeScript: (String) -> Unit = {},
    onRimeEditorOpened: () -> Unit = {},
    onUseRimeScripts: () -> Unit = {},
    onCancelRimeScripts: () -> Unit = {},
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val configMessage =
        when (val message = rimeConfig.message) {
            RimeConfigMessage.Applied -> stringResource(R.string.rime_config_applied)
            RimeConfigMessage.NoFilesApp -> stringResource(R.string.rime_config_no_files_app)
            is RimeConfigMessage.Failure -> message.text ?: stringResource(R.string.rime_config_failed)
            null -> null
        }
    var showRimeEditPicker by rememberSaveable { mutableStateOf(false) }
    var showNewScript by rememberSaveable { mutableStateOf(false) }
    var restoringPath by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(busy, rimeConfig.applying) {
        if (busy || rimeConfig.applying) restoringPath = null
    }

    LaunchedEffect(rimeConfig.openEditor) {
        val key = rimeConfig.openEditor ?: return@LaunchedEffect
        onOpenRimeEditor(key)
        onRimeEditorOpened()
    }
    LaunchedEffect(configMessage) {
        if (configMessage != null) {
            snackbarHostState.showSnackbar(configMessage)
            onDismissRimeConfigMessage()
        }
    }

    SettingsScaffold(
        title = stringResource(R.string.rime_config_section),
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            rimeConfigRows(
                state = rimeConfig,
                busy = busy,
                onOpen = {
                    val opened =
                        rimeConfigIntents().any { intent ->
                            try {
                                context.startActivity(intent)
                                true
                            } catch (_: ActivityNotFoundException) {
                                false
                            }
                        }
                    if (!opened) onRimeConfigNoFilesApp()
                },
                onApply = onApplyRimeConfig,
                onEdit = { showRimeEditPicker = true },
                onNewScript = { showNewScript = true },
                onRestore = { path ->
                    if (!busy && !rimeConfig.applying) restoringPath = path
                },
            )
        }
    }

    if (showRimeEditPicker) {
        RimeEditPickerDialog(
            targets = rimeConfig.info?.editTargets.orEmpty(),
            onPick = {
                showRimeEditPicker = false
                onOpenRimeEditor(it.key)
            },
            onDismiss = { showRimeEditPicker = false },
        )
    }
    if (showNewScript) {
        RimeNewScriptDialog(
            onCreate = {
                showNewScript = false
                onCreateRimeScript(it)
            },
            onDismiss = { showNewScript = false },
        )
    }
    restoringPath?.let { path ->
        RimeRestoreConfirmDialog(
            path = path,
            busy = busy || rimeConfig.applying,
            onConfirm = {
                restoringPath = null
                onRestoreRimeFile(path)
            },
            onDismiss = { restoringPath = null },
        )
    }
    rimeConfig.scriptConfirmation?.let { RimeScriptConfirmDialog(it, onUseRimeScripts, onCancelRimeScripts) }
    rimeConfig.overrideNotice?.let { RimeOverrideNoticeDialog(it, onDismissRimeOverrideNotice) }
}
