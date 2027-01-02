package app.songyan.ime.settings.ui

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import app.songyan.ime.settings.state.ImeStatus
import app.songyan.ime.settings.state.ImeStatusSource
import org.junit.Assert.assertThrows
import org.junit.Test

/** Every migrated companion factory rejects unrelated ViewModel classes with IllegalArgumentException. */
class ViewModelFactoriesTest {
    private class UnrelatedViewModel : ViewModel()

    private fun allFactories(): List<ViewModelProvider.Factory> =
        listOf(
            AppearanceEditorViewModel.Factory,
            AppearanceViewModel.Factory,
            EngineFeaturesViewModel.Factory,
            EngineOptionsViewModel.Factory,
            ExtensionsViewModel.Factory,
            FontsViewModel.Factory,
            HotwordsViewModel.Factory,
            LayoutLibraryViewModel.Factory,
            LearningBackupViewModel.Factory,
            RimeConfigViewModel.Factory,
            ScriptsViewModel.Factory,
            ShuangpinHintViewModel.Factory,
            SongyanPinyinViewModel.Factory,
            VoiceInputViewModel.Factory,
            SettingsViewModel.factory(
                application = Application(),
                imeStatusSource = ImeStatusSource { ImeStatus(enabled = true, selected = true) },
            ),
            LayoutEditorViewModel.factory("phone9"),
            PageEditorViewModel.factory("page-1"),
            RimeFileEditorViewModel.factory(key = "default", grammarExample = false),
        )

    @Test
    fun `requesting an unrelated ViewModel fails fast with IllegalArgumentException`() {
        for (factory in allFactories()) {
            assertThrows(IllegalArgumentException::class.java) {
                factory.create(UnrelatedViewModel::class.java, CreationExtras.Empty)
            }
        }
    }

    @Test
    fun `layout and page editor factories require APPLICATION_KEY`() {
        assertThrows(IllegalStateException::class.java) {
            LayoutEditorViewModel.factory("phone9").create(LayoutEditorViewModel::class.java, CreationExtras.Empty)
        }
        assertThrows(IllegalStateException::class.java) {
            PageEditorViewModel.factory("page-1").create(PageEditorViewModel::class.java, CreationExtras.Empty)
        }
    }
}
