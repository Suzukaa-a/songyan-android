package app.songyan.ime.settings.ui.screens

import androidx.compose.runtime.mutableStateOf
import app.songyan.ime.settings.state.StoredSourceInfo
import app.songyan.ime.settings.state.StoredSourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DictionaryImportSectionStateTest {
    private val schemeTarget =
        StoredSourceInfo("scheme-1", "雾凇拼音", StoredSourceKind.SCHEME, inUse = true)

    private fun newState(onLaunchFilePicker: () -> Unit = {}): DictionaryImportSectionState =
        DictionaryImportSectionState(
            importTargetState = mutableStateOf(null),
            choosingForState = mutableStateOf(null),
            showUrlDialogState = mutableStateOf(false),
            urlTextState = mutableStateOf(""),
            confirmRemoveState = mutableStateOf(false),
            removeTargetState = mutableStateOf(null),
            launchFilePicker = onLaunchFilePicker,
        )

    @Test
    fun startImportFileLaunchesPickerDirectlyWithNullTargetWhenNoSchemesExist() {
        var launches = 0
        val state = newState { launches++ }
        state.importTarget = "stale-target"

        state.startImportFile()

        assertEquals(1, launches)
        assertNull(state.importTarget)
        assertNull(state.choosingFor)
        assertFalse(state.showUrlDialog)
    }

    @Test
    fun startImportUrlOpensUrlDialogDirectlyWithNullTargetWhenNoSchemesExist() {
        val state = newState()
        state.importTarget = "stale-target"

        state.startImportUrl()

        assertTrue(state.showUrlDialog)
        assertNull(state.importTarget)
        assertNull(state.choosingFor)
    }

    @Test
    fun startImportPromptsTargetSelectionWhenSchemesExistAndProceedsOnChoice() {
        var launches = 0
        val state = newState { launches++ }
        state.targets = listOf(schemeTarget)

        state.startImportFile()
        assertEquals(0, launches)
        assertEquals("file", state.choosingFor)

        state.chooseTarget("scheme-1")
        assertEquals(1, launches)
        assertEquals("scheme-1", state.importTarget)
        assertNull(state.choosingFor)
        assertFalse(state.showUrlDialog)

        state.startImportUrl()
        assertEquals("url", state.choosingFor)
        assertFalse(state.showUrlDialog)

        state.chooseTarget(null)
        assertNull(state.importTarget)
        assertNull(state.choosingFor)
        assertTrue(state.showUrlDialog)
    }

    @Test
    fun requestRemoveRecordsTargetAndOpensConfirmation() {
        val state = newState()

        state.requestRemove("scheme-1")
        assertTrue(state.confirmRemove)
        assertEquals("scheme-1", state.removeTarget)

        state.requestRemove(null)
        assertTrue(state.confirmRemove)
        assertNull(state.removeTarget)
    }
}
