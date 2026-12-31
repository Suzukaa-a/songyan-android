package app.songyan.ime.settings

import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.songyan.ime.settings.state.LearningBackupGateway
import app.songyan.ime.settings.state.LearningBackupResult
import app.songyan.ime.settings.state.LearningBackupSummary
import app.songyan.ime.settings.state.LearningImportCheck
import app.songyan.ime.settings.state.LearningPrepared
import app.songyan.ime.settings.state.LearningSnapshotSummary
import app.songyan.ime.settings.ui.LearningBackupViewModel
import app.songyan.ime.settings.ui.screens.LearningBackupScreen
import app.songyan.ime.settings.ui.theme.SongyanTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Rule
import org.junit.Test

/** Disabled semantics for backup, safety backup, and snapshot rows on the learning backup screen. */
class LearningBackupScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private class FakeGateway(
        override val available: Boolean = true,
        private val sourceName: String? = "雾凇拼音",
        private val safety: LearningBackupSummary? = LearningBackupSummary("雾凇拼音", 1_700_000_000_000L),
        private val snapshotList: List<LearningSnapshotSummary> =
            listOf(LearningSnapshotSummary("snap-1", LearningBackupSummary("雾凇拼音", 1_700_000_000_000L))),
        private val holdExport: CompletableDeferred<Unit>? = null,
    ) : LearningBackupGateway {
        override suspend fun currentSourceName(): String? = sourceName

        override suspend fun safetyBackup(): LearningBackupSummary? = safety

        override suspend fun snapshots(): List<LearningSnapshotSummary> = snapshotList

        override suspend fun prepareBackup(): LearningPrepared {
            holdExport?.await()
            return LearningPrepared.Failure("")
        }

        override suspend fun prepareSafetyBackup(): LearningPrepared = LearningPrepared.Failure("")

        override suspend fun writePrepared(uri: Uri): LearningBackupResult = LearningBackupResult.Failure("")

        override fun discardPrepared() = Unit

        override suspend fun inspect(uri: Uri): LearningImportCheck = LearningImportCheck.Failure("")

        override suspend fun mergeInspected(): LearningBackupResult = LearningBackupResult.Failure("")

        override fun discardInspected() = Unit
    }

    private fun show(gateway: LearningBackupGateway) {
        val model = LearningBackupViewModel(gateway)
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                LearningBackupScreen(
                    onBack = null,
                    snapshotDays = 7,
                    onSnapshotDaysChanged = {},
                    viewModel = model,
                )
            }
        }
    }

    @Test
    fun backupAndSnapshotRowsAreDisabledWithoutActiveSourceWhileSafetyBackupStaysEnabled() {
        show(FakeGateway(available = true, sourceName = null))
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(str(R.string.learning_no_source))).fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithText(str(R.string.learning_export_title)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(str(R.string.learning_import_title)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(str(R.string.learning_import_folder_title)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(str(R.string.learning_safety_title)).performScrollTo().assertIsEnabled()
        compose.onNodeWithText(str(R.string.learning_snapshot_title)).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun allBackupRowsAreDisabledWhenUnavailable() {
        show(FakeGateway(available = false, sourceName = "雾凇拼音"))
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(str(R.string.learning_current, "雾凇拼音"))).fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithText(str(R.string.learning_export_title)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(str(R.string.learning_import_title)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(str(R.string.learning_import_folder_title)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(str(R.string.learning_safety_title)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(str(R.string.learning_snapshot_title)).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun allBackupRowsAreDisabledWhileBusy() {
        val gate = CompletableDeferred<Unit>()
        show(FakeGateway(available = true, sourceName = "雾凇拼音", holdExport = gate))
        try {
            compose.waitUntil(5_000) {
                compose
                    .onAllNodes(hasText(str(R.string.learning_current, "雾凇拼音")))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            compose
                .onNodeWithText(str(R.string.learning_export_title))
                .performScrollTo()
                .assertIsEnabled()
                .performClick()

            val disabled = SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled)
            compose.waitUntil(5_000) {
                compose
                    .onAllNodes(hasText(str(R.string.learning_export_title)) and disabled)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }

            compose.onNodeWithText(str(R.string.learning_export_title)).performScrollTo().assertIsNotEnabled()
            compose.onNodeWithText(str(R.string.learning_import_title)).performScrollTo().assertIsNotEnabled()
            compose.onNodeWithText(str(R.string.learning_import_folder_title)).performScrollTo().assertIsNotEnabled()
            compose.onNodeWithText(str(R.string.learning_safety_title)).performScrollTo().assertIsNotEnabled()
            compose.onNodeWithText(str(R.string.learning_snapshot_title)).performScrollTo().assertIsNotEnabled()
        } finally {
            gate.complete(Unit)
        }
    }
}
