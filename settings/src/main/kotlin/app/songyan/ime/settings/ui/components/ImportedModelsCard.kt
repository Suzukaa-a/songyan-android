package app.songyan.ime.settings.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.songyan.ime.settings.ui.SchemeImportUiState
import app.songyan.ime.settings.ui.screens.GrammarModelCardInput

/**
 * The grammar models a finished scheme import still needs, shown wherever the import's result is:
 * an import keeps running when the user leaves the page it started on, so the guide, the home page
 * and the 输入方案 page all offer the model. Closed, it stays closed until the next import.
 */
@Composable
fun ImportedModelsCard(
    schemeImport: SchemeImportUiState,
    grammarModel: GrammarModelCardInput?,
    modifier: Modifier = Modifier,
) {
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) grammarModel?.onImportFile?.invoke(uri)
        }
    var dismissed by rememberSaveable { mutableStateOf(false) }
    val running = schemeImport is SchemeImportUiState.Running
    // A new import brings its own card, even when the one before was closed.
    LaunchedEffect(running) { if (running) dismissed = false }
    val required = (schemeImport as? SchemeImportUiState.Succeeded)?.info?.requiredModels.orEmpty()
    if (grammarModel == null || required.isEmpty() || dismissed) return
    GrammarModelCard(
        paths = required,
        state = grammarModel.state,
        actions =
            grammarModel.actions.copy(
                onPickFile = { picker.launch(arrayOf("*/*")) },
                onDismiss = {
                    dismissed = true
                    grammarModel.actions.onDismiss()
                },
            ),
        modifier = modifier,
    )
}
