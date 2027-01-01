package app.songyan.ime.appearance

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import app.songyan.ime.settings.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class AppearanceRepositoryTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private class TestFilesContext(
        private val filesDirectory: File,
    ) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getFilesDir(): File = filesDirectory

        override fun getPackageName(): String = "app.songyan.ime.test"

        override fun sendBroadcast(intent: Intent?) = Unit
    }

    @Test
    fun themeModeAndDynamicColorChangesDoNotRescanAppearances() =
        runBlocking {
            val appearanceDir = temporary.newFolder("appearance")
            val filesDir = temporary.newFolder("files")
            val listCalls = AtomicInteger(0)
            val store =
                object : AppearanceStore(appearanceDir.absolutePath) {
                    override fun list(onError: ((AppearanceError) -> Unit)?): List<AppearanceDocument> {
                        listCalls.incrementAndGet()
                        return super.list(onError)
                    }
                }
            val context = TestFilesContext(filesDir)
            val repository =
                AppearanceRepository(
                    context = context,
                    preferences = AppearancePreferences(context),
                    controller = AppearanceStoreController(store),
                    io = Dispatchers.IO,
                )

            repository.setDynamicColor(false)
            repository.setThemeMode(ThemeMode.DARK)

            assertEquals(0, listCalls.get())
            assertFalse(repository.state.value.dynamicColor)
            assertEquals(ThemeMode.DARK, repository.state.value.themeMode)
        }
}
