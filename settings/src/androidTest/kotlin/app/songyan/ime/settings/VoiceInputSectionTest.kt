package app.songyan.ime.settings

import android.app.Activity
import android.content.Context
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.songyan.ime.candidate.ToolbarItem
import app.songyan.ime.candidate.ToolbarLayout
import app.songyan.ime.settings.state.InMemorySettingsPreferences
import app.songyan.ime.settings.state.TransferProgress
import app.songyan.ime.settings.ui.VoiceInputUiState
import app.songyan.ime.settings.ui.VoiceInputViewModel
import app.songyan.ime.settings.ui.VoiceModelError
import app.songyan.ime.settings.ui.VoiceScriptOption
import app.songyan.ime.settings.ui.VoiceSourceOrigin
import app.songyan.ime.settings.ui.screens.VoiceInputScreen
import app.songyan.ime.settings.ui.screens.VoicePermission
import app.songyan.ime.settings.ui.screens.voiceInputSection
import app.songyan.ime.settings.ui.theme.SongyanTheme
import app.songyan.ime.voice.VoiceModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VoiceInputSectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun string(id: Int): String = context.getString(id)

    private fun format(
        id: Int,
        vararg args: Any,
    ): String = context.getString(id, *args)

    private fun show(
        state: VoiceInputUiState,
        granted: Boolean = true,
        dialogBlocked: Boolean = false,
        dark: Boolean = false,
        fontScale: Float = 1f,
    ): MutableList<String> {
        val calls = mutableListOf<String>()
        compose.setContent {
            SongyanTheme(darkTheme = dark, dynamicColor = false) {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    LazyColumn {
                        voiceInputSection(
                            state = state,
                            permission =
                                VoicePermission(
                                    granted = granted,
                                    dialogBlocked = dialogBlocked,
                                    request = { calls += "request" },
                                    openSystemSettings = { calls += "settings" },
                                ),
                            onEnabledChange = { calls += if (it) "enabled" else "disabled" },
                            onSelect = { calls += "select:$it" },
                            onDeviceEnabledChange = { calls += "device:$it" },
                            onReviewChange = { calls += "review:$it" },
                            onRetry = { calls += "retry" },
                            onImport = { calls += "import" },
                            onRemove = { calls += "remove" },
                            onDownload = { calls += "download" },
                            onCancelDownload = { calls += "cancel-download" },
                            onRetryDownload = { calls += "retry-download" },
                            onDismissError = { calls += "dismiss-error" },
                        )
                    }
                }
            }
        }
        return calls
    }

    private fun bringIntoView(label: String) {
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
    }

    private fun option(
        id: String,
        name: String,
        origin: VoiceSourceOrigin = VoiceSourceOrigin.Pasted,
        isAddon: Boolean = false,
    ) = VoiceScriptOption(id = id, name = name, isAddon = isAddon, origin = origin, enabled = true)

    @Test
    fun importIsAvailableWithoutScriptsOrMicrophonePermission() {
        val calls = show(VoiceInputUiState(), granted = false)
        compose.onNodeWithText(string(R.string.voice_import)).performScrollTo().performClick()
        assertEquals(listOf("import"), calls)
    }

    @Test
    fun cancellingTheFilePickerKeepsTheChoicesAndTheHiddenMicrophone() {
        val picker =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry =
                    object : ActivityResultRegistry() {
                        override fun <I, O> onLaunch(
                            requestCode: Int,
                            contract: ActivityResultContract<I, O>,
                            input: I,
                            options: ActivityOptionsCompat?,
                        ) {
                            dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                        }
                    }
            }
        val preferences = InMemorySettingsPreferences()
        val toolbar = ToolbarLayout.DEFAULT.withShown(ToolbarItem.VOICE_INPUT, false)
        runBlocking { preferences.setToolbarLayout(toolbar.toWire()) }
        val model = VoiceInputViewModel(FakeScriptRegistry(), preferences)
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                CompositionLocalProvider(
                    LocalActivityResultRegistryOwner provides picker,
                    LocalDensity provides Density(1f),
                ) {
                    VoiceInputScreen(onBack = {}, viewModel = model)
                }
            }
        }

        compose.runOnIdle { model.enableDevice({ VoiceModel(hasPolish = true) }, onMissing = {}) }
        compose.onNodeWithText(string(R.string.voice_polish)).performScrollTo().performClick()
        compose.onNodeWithText(string(R.string.voice_download)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.voice_replace)).performScrollTo().performClick()
        compose.waitForIdle()
        val active = model.uiState.value
        assertTrue(active.deviceEnabled)
        assertTrue(active.deviceChoice?.polish == true)
        assertEquals(toolbar, ToolbarLayout.parse(runBlocking { preferences.toolbarLayout.first() }))
    }

    @Test
    fun anInstalledModelCanBeRemovedWhileRecognitionIsOff() {
        val calls = show(VoiceInputUiState(model = VoiceModel(hasPolish = false)))
        compose.onNodeWithText(string(R.string.voice_remove)).performScrollTo().performClick()
        assertEquals(listOf("remove"), calls)
    }

    @Test
    fun oneSwitchTurnsRecognitionOn() {
        val calls = show(VoiceInputUiState())
        compose.onNodeWithText(string(R.string.voice_offline)).performClick()
        assertEquals(listOf("device:true"), calls)
    }

    @Test
    fun voiceSwitchedOnKeepsTheSectionSoItCanBeTurnedOff() {
        val calls = show(VoiceInputUiState(enabled = true))

        compose.onNodeWithText(string(R.string.voice_switch_title)).assertIsEnabled().performClick()
        assertEquals(listOf("disabled"), calls)
    }

    @Test
    fun offlineRecognitionWorksEvenWhenScriptLoadingFails() {
        val calls =
            show(
                VoiceInputUiState(
                    failed = true,
                    enabled = true,
                    selectedScriptId = "device",
                    model = VoiceModel(hasPolish = true),
                ),
            )
        compose.onNodeWithText(string(R.string.voice_polish)).performScrollTo().performClick()
        compose.onNodeWithText(string(R.string.voice_spacing)).performScrollTo().performClick()
        compose.onNodeWithText(string(R.string.voice_offline)).performScrollTo().performClick()
        assertEquals(listOf("select:device:polish", "select:device:spaced", "device:false"), calls)
    }

    @Test
    fun closingPunctuationIsOfferedOnlyWithPostProcessing() {
        val state =
            VoiceInputUiState(
                enabled = true,
                selectedScriptId = "device:polish",
                model = VoiceModel(hasPolish = true),
            )
        val calls = show(state)
        compose.onNodeWithText(string(R.string.voice_ending_long)).performScrollTo().assertIsSelected()
        compose.onNodeWithText(string(R.string.voice_ending_off)).performScrollTo().performClick()
        assertEquals(listOf("select:device:polish:ending-off"), calls)
    }

    @Test
    fun packagesWithoutAPolisherKeepRecognitionAvailable() {
        show(
            VoiceInputUiState(
                enabled = true,
                selectedScriptId = "device",
                model = VoiceModel(hasPolish = false),
            ),
        )
        compose.onNodeWithText(string(R.string.voice_offline)).assertIsEnabled()
        compose.onNodeWithText(string(R.string.voice_polish)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.voice_ending)).assertDoesNotExist()
    }

    @Test
    fun recognitionInsertsImmediatelyUntilReviewIsChosen() {
        val calls = show(VoiceInputUiState())
        bringIntoView(string(R.string.voice_commit_review))
        compose.onNodeWithText(string(R.string.voice_commit_direct)).assertIsSelected()
        compose.onNodeWithText(string(R.string.voice_commit_review)).assertIsNotSelected().performClick()
        assertEquals(listOf("review:true"), calls)
    }

    @Test
    fun aMissingPermissionIsAskedForWithTheSystemDialogFirst() {
        val calls = show(VoiceInputUiState(scripts = listOf(option("a", "听写"))), granted = false)

        compose.onNodeWithText(string(R.string.voice_permission_denied)).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.voice_permission_open_settings)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.voice_permission_request)).assertIsDisplayed().performClick()
        assertEquals(listOf("request"), calls)
    }

    @Test
    fun onceAndroidStopsShowingTheDialogTheButtonOpensTheSystemPage() {
        val calls =
            show(
                VoiceInputUiState(scripts = listOf(option("a", "听写"))),
                granted = false,
                dialogBlocked = true,
            )

        compose.onNodeWithText(string(R.string.voice_permission_request)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.voice_permission_open_settings)).assertIsDisplayed().performClick()
        assertEquals(listOf("settings"), calls)
    }

    @Test
    fun theMicrophoneIsOnlyMentionedWhenAChoiceNeedsIt() {
        val title = string(R.string.voice_permission_title)
        var granted by mutableStateOf(false)
        var state by mutableStateOf(VoiceInputUiState())
        compose.setContent {
            SongyanTheme(dynamicColor = false) {
                LazyColumn {
                    voiceInputSection(
                        state = state,
                        permission =
                            VoicePermission(
                                granted,
                                dialogBlocked = false,
                                request = {},
                                openSystemSettings = {},
                            ),
                        onEnabledChange = {},
                        onSelect = {},
                        onDeviceEnabledChange = {},
                        onReviewChange = {},
                        onRetry = {},
                        onImport = {},
                        onRemove = {},
                        onDownload = {},
                        onCancelDownload = {},
                    )
                }
            }
        }

        // Turning recognition on asks by itself.
        compose.onNodeWithText(title).assertDoesNotExist()
        compose.runOnIdle { state = VoiceInputUiState(model = VoiceModel(hasPolish = false)) }
        compose.onNodeWithText(title).assertExists()
        compose.runOnIdle { granted = true }
        compose.onNodeWithText(title).assertDoesNotExist()
    }

    @Test
    fun theChosenSourceIsTheSelectedRadioWithItsOriginAndState() {
        val state =
            VoiceInputUiState(
                enabled = true,
                selectedScriptId = "chosen",
                scripts =
                    listOf(
                        option("other", "听写甲"),
                        option("chosen", "听写乙", origin = VoiceSourceOrigin.Link),
                    ),
            )
        val calls = show(state)

        compose.onNodeWithText("听写乙").assertIsSelected()
        compose
            .onNodeWithText("听写乙")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    string(R.string.voice_script_selected),
                ),
            )
        compose.onNodeWithText("听写甲").assertIsNotSelected()
        compose
            .onNodeWithText(
                format(
                    R.string.voice_script_summary,
                    string(R.string.scripts_origin_link),
                    string(R.string.voice_script_enabled),
                ),
            ).assertIsDisplayed()

        compose.onNodeWithText("听写甲").performClick()
        assertEquals(listOf("select:other"), calls)
    }

    @Test
    fun aCatalogThatCannotBeReadOffersARetry() {
        val calls = show(VoiceInputUiState(failed = true, enabled = true))

        compose.onNodeWithText(string(R.string.voice_load_failed_title)).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.voice_retry)).assertIsDisplayed().performClick()
        assertTrue(calls.contains("retry"))
    }

    @Test
    fun theSwitchSaysItNeedsTheMicrophonePermission() {
        val calls = show(VoiceInputUiState(scripts = listOf(option("a", "听写"))), granted = false)

        compose.onNodeWithText(string(R.string.voice_switch_title)).assertIsNotEnabled()
        compose.onNodeWithText(string(R.string.voice_switch_needs_permission)).assertIsDisplayed()
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun theSwitchSaysItNeedsASource() {
        show(VoiceInputUiState(enabled = true, scripts = emptyList()), granted = true)

        compose.onNodeWithText(string(R.string.voice_switch_title)).assertIsEnabled()
        compose.onNodeWithText(string(R.string.voice_switch_needs_source)).assertIsDisplayed()
    }

    @Test
    fun theSwitchIsLiveWhenTheMicrophoneAndAScriptAreThere() {
        val calls =
            show(VoiceInputUiState(selectedScriptId = "a", scripts = listOf(option("a", "听写"))))

        compose
            .onNodeWithText(string(R.string.voice_switch_title))
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(listOf("enabled"), calls)
    }

    @Test
    fun thePermissionActionStaysClickableAtTheLargestFontInTheDarkTheme() {
        val calls =
            show(
                VoiceInputUiState(scripts = listOf(option("a", "听写"))),
                granted = false,
                dark = true,
                fontScale = 2f,
            )

        compose.onNodeWithText(string(R.string.voice_permission_request)).assertIsDisplayed().performClick()
        assertEquals(listOf("request"), calls)
    }

    @Test
    fun theSourceListKeepsItsSelectionAtTheLargestFont() {
        val state =
            VoiceInputUiState(
                enabled = true,
                selectedScriptId = "chosen",
                scripts = listOf(option("chosen", "听写乙"), option("other", "听写甲")),
            )
        show(state, dark = true, fontScale = 2f)
        bringIntoView("听写乙")

        compose
            .onNodeWithText("听写乙")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsSelected()
        bringIntoView("听写甲")
        compose.onNodeWithText("听写甲").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun theSwitchAndTheAddonRowAreLabelled() {
        val state =
            VoiceInputUiState(
                enabled = true,
                selectedScriptId = "addon:com.example.voice",
                scripts =
                    listOf(
                        option("addon:com.example.voice", "听写扩展", isAddon = true, origin = VoiceSourceOrigin.Addon),
                    ),
            )
        val calls = show(state)

        compose.onNodeWithText(format(R.string.voice_addon_option, "听写扩展")).assertIsSelected()
        compose
            .onNodeWithText(
                format(
                    R.string.voice_script_summary,
                    string(R.string.voice_addon_origin),
                    string(R.string.voice_script_enabled),
                ),
            ).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.voice_switch_title)).assertIsDisplayed()
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun aRunningDownloadCanBeStoppedAndLeavesOtherSourcesUsable() {
        val calls =
            show(
                VoiceInputUiState(
                    scripts = listOf(option("a", "听写")),
                    downloading = true,
                    transfer = TransferProgress(5_000_000, 10_000_000),
                ),
            )
        compose.onNodeWithText(string(R.string.features_downloading)).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.voice_download)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.features_stop)).performClick()
        bringIntoView("听写")
        compose.onNodeWithText("听写").performClick()
        assertEquals(listOf("cancel-download", "select:a"), calls)
    }

    @Test
    fun aFailedDownloadGivesItsOwnReason() {
        val calls = show(VoiceInputUiState(modelError = VoiceModelError.DOWNLOAD, downloadProblem = "offline"))
        compose.onNodeWithText(string(R.string.voice_download_error)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("offline").assertIsDisplayed()
        compose.onNodeWithText(string(R.string.voice_model_retry)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.action_retry)).performClick()
        compose.onNodeWithText(string(R.string.action_dismiss)).performClick()
        assertEquals(listOf("retry-download", "dismiss-error"), calls)
    }

    @Test
    fun aFailedZipImportShowsClassifiedReasonWithChooseAnotherZipAndDismiss() {
        val calls = show(VoiceInputUiState(modelError = VoiceModelError.INVALID_PACKAGE))
        compose.onNodeWithText(string(R.string.voice_model_error)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(string(R.string.voice_model_error_invalid_package)).assertIsDisplayed()
        compose.onNodeWithText(string(R.string.voice_model_choose_another_zip)).performClick()
        compose.onNodeWithText(string(R.string.action_dismiss)).performClick()
        assertEquals(listOf("import", "dismiss-error"), calls)
    }
}
