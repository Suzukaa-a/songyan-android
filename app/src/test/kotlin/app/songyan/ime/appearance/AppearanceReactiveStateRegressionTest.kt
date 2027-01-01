package app.songyan.ime.appearance

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import app.songyan.ime.candidate.CandidateBarDefinition
import app.songyan.ime.settings.ui.theme.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class AppearanceReactiveStateRegressionTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private class CountingAppearanceStore(
        directoryPath: String,
    ) : AppearanceStore(directoryPath) {
        val listCalls = AtomicInteger(0)
        val readCalls = AtomicInteger(0)
        val readByIdCalls = AtomicInteger(0)
        val existsCalls = AtomicInteger(0)

        override fun list(onError: ((AppearanceError) -> Unit)?): List<AppearanceDocument> {
            listCalls.incrementAndGet()
            return super.list(onError)
        }

        override fun read(): AppearanceReadResult {
            readCalls.incrementAndGet()
            return super.read()
        }

        override fun readById(id: String): AppearanceDocument? {
            readByIdCalls.incrementAndGet()
            return super.readById(id)
        }

        override fun exists(id: String): Boolean {
            existsCalls.incrementAndGet()
            return super.exists(id)
        }

        fun resetCounters() {
            listCalls.set(0)
            readCalls.set(0)
            readByIdCalls.set(0)
            existsCalls.set(0)
        }
    }

    private class FakeAppearancePreferenceSource(
        initialDynamicColor: Boolean = true,
        initialThemeMode: ThemeMode = ThemeMode.SYSTEM,
    ) : AppearancePreferenceSource {
        val dynamicColorFlow = MutableStateFlow(initialDynamicColor)
        val themeModeFlow = MutableStateFlow(initialThemeMode)

        override val dynamicColor: Flow<Boolean> = dynamicColorFlow
        override val themeMode: Flow<ThemeMode> = themeModeFlow

        override suspend fun setDynamicColor(value: Boolean) {
            dynamicColorFlow.value = value
        }

        override suspend fun setThemeMode(mode: ThemeMode) {
            themeModeFlow.value = mode
        }
    }

    private class FakeContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getPackageName(): String = "app.songyan.ime.test"

        override fun sendBroadcast(intent: Intent?) = Unit
    }

    private fun userTheme(
        id: String,
        name: String,
    ): AppearanceDocument =
        AppearanceDocument
            .create(
                id = id,
                name = name,
                skin = AppearancePresets.androidDefault.skin,
                candidateBar = AppearancePresets.androidDefault.candidateBar,
            ).normalized()

    @Test
    fun repositoryTogglesAndSelectPerformZeroListScansAndZeroExtraReads() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dir = temporary.newFolder("repo-zero-scans")
            val store = CountingAppearanceStore(dir.absolutePath)
            val themeA = userTheme("user-a", "Alpha")
            val themeB = userTheme("user-b", "Beta")
            store.save(themeA)
            store.save(themeB)

            val prefs = FakeAppearancePreferenceSource(initialDynamicColor = true, initialThemeMode = ThemeMode.SYSTEM)
            val controller = AppearanceStoreController(store)
            val repository =
                AppearanceRepository(
                    context = FakeContext(),
                    preferences = prefs,
                    controller = controller,
                    io = dispatcher,
                )

            repository.start()
            advanceUntilIdle()

            // Initial startup reads active snapshot once and lists once.
            assertEquals(1, store.readCalls.get())
            assertEquals(1, store.listCalls.get())
            assertEquals(
                AppearancePresets.ALL_BUILT_IN.map { it.id } + listOf("user-a", "user-b"),
                repository.appearances.value.map { it.id },
            )

            store.resetCounters()

            // Toggling dynamicColor and themeMode must do 0 list() calls and 0 read() calls,
            // even after the preference collector drains.
            repository.setDynamicColor(false)
            advanceUntilIdle()
            assertEquals(0, store.listCalls.get())
            assertEquals(0, store.readCalls.get())
            assertFalse(repository.state.value.dynamicColor)

            repository.setThemeMode(ThemeMode.DARK)
            advanceUntilIdle()
            assertEquals(0, store.listCalls.get())
            assertEquals(0, store.readCalls.get())
            assertEquals(ThemeMode.DARK, repository.state.value.themeMode)

            // Selecting a user theme must do 0 list() calls, 0 read() calls, and 1 readById() call.
            repository.select("user-b")
            advanceUntilIdle()
            assertEquals(0, store.listCalls.get())
            assertEquals(0, store.readCalls.get())
            assertEquals(1, store.readByIdCalls.get())
            assertEquals("user-b", repository.state.value.document.id)

            // Explicit refresh() reloads snapshot and list once.
            store.resetCounters()
            repository.refresh()
            advanceUntilIdle()
            assertEquals(1, store.readCalls.get())
            assertEquals(1, store.listCalls.get())
        }

    @Test
    fun repositoryMutationsUpdateAppearancesIncrementallyWithExactOrdering() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dir = temporary.newFolder("repo-incremental")
            val store = CountingAppearanceStore(dir.absolutePath)
            val prefs = FakeAppearancePreferenceSource(initialDynamicColor = true)
            val repository =
                AppearanceRepository(
                    context = FakeContext(),
                    preferences = prefs,
                    controller = AppearanceStoreController(store),
                    io = dispatcher,
                )

            repository.start()
            advanceUntilIdle()
            store.resetCounters()

            // Import two themes out of alphabetical order -> sorted by name after built-ins, 0 list() calls.
            val zTheme = repository.import(userTheme("user-z", "Zebra").encode())
            val aTheme = repository.import(userTheme("user-a", "Apple").encode())
            advanceUntilIdle()
            assertEquals(0, store.listCalls.get())
            assertEquals(
                AppearancePresets.ALL_BUILT_IN.map { it.id } + listOf(aTheme.id, zTheme.id),
                repository.appearances.value.map { it.id },
            )

            // Select Zebra and rename it to "Apricot" via editSkin -> re-sorts between Apple and built-ins, 0 list() calls.
            repository.select(zTheme.id)
            val editedSkin = zTheme.skin.copy(keycap = zTheme.skin.keycap.copy(cornerRadius = 10.0))
            repository.editSkin(editedSkin, copySuffix = " (copy)", nameOverride = "Apricot")
            advanceUntilIdle()
            assertEquals(0, store.listCalls.get())
            assertEquals(
                AppearancePresets.ALL_BUILT_IN.map { it.id } + listOf(aTheme.id, zTheme.id),
                repository.appearances.value.map { it.id },
            )
            assertEquals(
                "Apricot",
                repository.appearances.value
                    .last()
                    .name,
            )

            // Edit candidate bar on active user theme -> updates in place, 0 list() calls.
            val updatedBar =
                zTheme.candidateBar.copy(
                    expanded =
                        zTheme.candidateBar.expanded.copy(
                            mode = CandidateBarDefinition.Expanded.Mode.GRID,
                            columns = 3,
                        ),
                )
            repository.editCandidateBar(updatedBar, copySuffix = " (copy)")
            advanceUntilIdle()
            assertEquals(0, store.listCalls.get())
            assertEquals(3, repository.state.value.document.candidateBar.expanded.columns)
            assertEquals(
                3,
                repository.appearances.value
                    .first { it.id == zTheme.id }
                    .candidateBar
                    .expanded
                    .columns,
            )

            // Delete active user theme -> falls back to androidDefault and removes from appearances, 0 list() calls.
            repository.delete(zTheme.id)
            advanceUntilIdle()
            assertEquals(0, store.listCalls.get())
            assertEquals(AppearancePresets.androidDefault.id, repository.state.value.document.id)
            assertEquals(
                AppearancePresets.ALL_BUILT_IN.map { it.id } + listOf(aTheme.id),
                repository.appearances.value.map { it.id },
            )
        }

    @Test
    fun appearanceScreenSettingsCombinesRepositoryFlowsWithoutCallingList() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val dir = temporary.newFolder("screen-settings-reactive")
            val store = CountingAppearanceStore(dir.absolutePath)
            val theme = userTheme("user-1", "My Theme")
            store.save(theme)

            val prefs = FakeAppearancePreferenceSource(initialDynamicColor = true)
            val repository =
                AppearanceRepository(
                    context = FakeContext(),
                    preferences = prefs,
                    controller = AppearanceStoreController(store),
                    io = dispatcher,
                )
            val settingsScope = CoroutineScope(SupervisorJob() + dispatcher)
            val settings = AppearanceScreenSettings(repository, settingsScope, FakeContext())

            try {
                repository.start()
                advanceUntilIdle()
                assertEquals(1, store.listCalls.get())
                assertTrue(
                    settings.state.value.appearances
                        .any { it.id == "user-1" },
                )

                store.resetCounters()

                assertTrue(settings.select("user-1"))
                advanceUntilIdle()
                assertEquals(0, store.listCalls.get())
                assertEquals("user-1", settings.state.value.inUseId)
                assertFalse(settings.state.value.dynamicColor)

                assertTrue(settings.setDynamicColor(true))
                advanceUntilIdle()
                assertEquals(0, store.listCalls.get())
                assertTrue(settings.state.value.dynamicColor)

                assertTrue(settings.delete("user-1"))
                advanceUntilIdle()
                assertEquals(0, store.listCalls.get())
                assertFalse(
                    settings.state.value.appearances
                        .any { it.id == "user-1" },
                )
                assertEquals(AppearancePresets.androidDefault.id, settings.state.value.inUseId)
            } finally {
                settingsScope.cancel()
            }
        }

    @Test
    fun controllerSelectExportRemoveImportDoNotScanOrDecodeUnrelatedFiles() {
        val dir = temporary.newFolder("controller-targeted")
        val store = CountingAppearanceStore(dir.absolutePath)
        val controller = AppearanceStoreController(store)

        val target = userTheme("target-theme", "Target")
        store.save(target)
        // Plant an unrelated corrupt file; if any operation scanned the directory or decoded unrelated files,
        // it would touch this file (and increment listCalls).
        File(dir, "unrelated-corrupt" + AppearanceDocument.FILE_EXTENSION).writeText("{ broken json")

        store.resetCounters()

        val selected = controller.select("target-theme", dynamicColor = false)
        assertEquals("target-theme", selected.document.id)
        assertEquals(0, store.listCalls.get())
        assertEquals(1, store.readByIdCalls.get())

        val exported = controller.export("target-theme")
        assertEquals(target, AppearanceDocument.decode(exported))
        assertEquals(0, store.listCalls.get())
        assertEquals(2, store.readByIdCalls.get())

        val imported = controller.import(exported)
        assertTrue(imported.id != target.id)
        assertEquals(0, store.listCalls.get())
        assertTrue(store.existsCalls.get() >= 1)

        controller.remove(imported.id)
        assertEquals(0, store.listCalls.get())
        assertFalse(store.exists(imported.id))
    }
}
