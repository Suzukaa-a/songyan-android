package app.songyan.ime.settings.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.Posture
import androidx.compose.material3.adaptive.WindowAdaptiveInfo
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffold
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.layout.PaneScaffoldDirective
import androidx.compose.material3.adaptive.layout.ThreePaneScaffoldDestinationItem
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import app.songyan.ime.keyboard.engine.LayoutFamilyContext
import app.songyan.ime.keyboard.layout.BuiltinTemplateSchemas
import app.songyan.ime.keyboard.layout.KeyboardLayoutKind
import app.songyan.ime.keyboard.support.SettingsTarget
import app.songyan.ime.layout.KeyboardCompositionKey
import app.songyan.ime.layout.LayoutInput
import app.songyan.ime.layout.compositionKey
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.settings.R
import app.songyan.ime.settings.platform.SystemAction
import app.songyan.ime.settings.platform.openInputMethodSettings
import app.songyan.ime.settings.platform.shareText
import app.songyan.ime.settings.platform.showInputMethodPicker
import app.songyan.ime.settings.state.DiagnosticsHolder
import app.songyan.ime.settings.state.EngineRecoveryNotice
import app.songyan.ime.settings.state.familiesOfSchemes
import app.songyan.ime.settings.ui.components.GrammarModelActions
import app.songyan.ime.settings.ui.components.ImportKind
import app.songyan.ime.settings.ui.components.InstallPickerUi
import app.songyan.ime.settings.ui.components.LoadingScreen
import app.songyan.ime.settings.ui.components.LocalInstallPicker
import app.songyan.ime.settings.ui.components.StateMessage
import app.songyan.ime.settings.ui.screens.AboutScreen
import app.songyan.ime.settings.ui.screens.AddSchemeScreen
import app.songyan.ime.settings.ui.screens.AppearanceEditorScreen
import app.songyan.ime.settings.ui.screens.AppearanceScreen
import app.songyan.ime.settings.ui.screens.CandidateBarScreen
import app.songyan.ime.settings.ui.screens.CompositionScreen
import app.songyan.ime.settings.ui.screens.DictionariesScreen
import app.songyan.ime.settings.ui.screens.EngineFeaturesScreen
import app.songyan.ime.settings.ui.screens.ExtensionsScreen
import app.songyan.ime.settings.ui.screens.FontsScreen
import app.songyan.ime.settings.ui.screens.GrammarModelCardInput
import app.songyan.ime.settings.ui.screens.HomeScreen
import app.songyan.ime.settings.ui.screens.InputOptionsScreen
import app.songyan.ime.settings.ui.screens.KeyboardsScreen
import app.songyan.ime.settings.ui.screens.LargeScreenOptionsScreen
import app.songyan.ime.settings.ui.screens.LayoutEditorScreen
import app.songyan.ime.settings.ui.screens.LayoutsScreen
import app.songyan.ime.settings.ui.screens.LearningBackupScreen
import app.songyan.ime.settings.ui.screens.LicenceDetailRoute
import app.songyan.ime.settings.ui.screens.LicensesScreen
import app.songyan.ime.settings.ui.screens.MethodModelsScreen
import app.songyan.ime.settings.ui.screens.OnboardingScreen
import app.songyan.ime.settings.ui.screens.PageEditorScreen
import app.songyan.ime.settings.ui.screens.PagesScreen
import app.songyan.ime.settings.ui.screens.QuickContentScreen
import app.songyan.ime.settings.ui.screens.RimeConfigScreen
import app.songyan.ime.settings.ui.screens.RimeFileEditorScreen
import app.songyan.ime.settings.ui.screens.SchemeDetailScreen
import app.songyan.ime.settings.ui.screens.SchemesScreen
import app.songyan.ime.settings.ui.screens.ScriptConfirmScreen
import app.songyan.ime.settings.ui.screens.ScriptDetailScreen
import app.songyan.ime.settings.ui.screens.ScriptsScreen
import app.songyan.ime.settings.ui.screens.ShuangpinHintScreen
import app.songyan.ime.settings.ui.screens.SongyanPinyinSettingsScreen
import app.songyan.ime.settings.ui.screens.ToolbarScreen
import app.songyan.ime.settings.ui.screens.TryOutScreen
import app.songyan.ime.settings.ui.screens.VoiceInputScreen
import kotlinx.coroutines.launch

/** The feature view model, owned by the activity so a download keeps going across pages. */
@Composable
private fun activityFeaturesModel(): EngineFeaturesViewModel {
    val owner = LocalActivity.current as? ComponentActivity
    return if (owner != null) {
        viewModel(viewModelStoreOwner = owner, factory = EngineFeaturesViewModel.Factory())
    } else {
        viewModel(factory = EngineFeaturesViewModel.Factory())
    }
}

/** The unified models page, or the scheme list when no active scheme is known yet. */
private fun inUseModelsRoute(state: SettingsUiState): String =
    if (state.sources.any { it.inUse && it.schemes.isNotEmpty() }) {
        SettingsRoutes.MODELS
    } else {
        SettingsRoutes.SCHEMES
    }

@Composable
private fun grammarModelInput(
    navController: NavHostController,
    state: SettingsUiState,
): GrammarModelCardInput {
    val model = activityFeaturesModel()
    val features by model.uiState.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { model.reload() }
    return GrammarModelCardInput(
        state = features,
        actions =
            GrammarModelActions(
                onDownload = model::importGrammarModelFromUrl,
                onPickFile = {},
                onCancel = model::cancelDownload,
                onRetry = model::retry,
                onDismissFailure = model::consumeFailure,
                onOpenFeatures = { navController.navigate(inUseModelsRoute(state)) },
                onDismiss = model::consumeGrammarModelImported,
            ),
        onImportFile = model::importGrammarModel,
    )
}

/** Routes; plain strings keep the graph readable and the back stack debuggable. */
object SettingsRoutes {
    const val HOME = "home"
    const val ONBOARDING = "onboarding"
    const val SCHEMES = "schemes"
    const val DICTIONARIES = "dictionaries"
    const val RIME_CONFIG = "rimeConfig"
    const val SCHEME_DETAIL = "schemes/{id}"
    const val SONGYAN_PINYIN = "schemes/{id}/songyanPinyin"
    const val MODELS = "models"
    const val METHOD_MODELS = "schemes/{id}/models/{schema}"
    const val ADD_SCHEME = "addScheme"
    const val KEYBOARDS = "keyboards"
    const val APPEARANCE = "appearance"
    const val APPEARANCE_EDITOR = "appearanceEditor"
    const val OPTIONS = "options"
    const val LARGE_SCREEN = "largeScreen"
    const val FEATURES = "features"
    const val CANDIDATE_BAR = "candidateBar"
    const val FONTS = "fonts"
    const val TOOLBAR = "toolbar"
    const val SHUANGPIN = "shuangpinHints"
    const val T9_SYMBOLS = "t9QuickSymbols"
    const val NINE_KEY_EDITOR = "nineKeyEditor"
    const val LAYOUTS = "layouts"
    const val LAYOUT_EDITOR = "layouts/edit/{id}"
    const val PAGES = "pages"
    const val PAGE_EDITOR = "pages/edit/{id}"
    const val COMPOSITION = "composition"
    const val USE_CONTENT = "useContent/{kind}/{id}"

    fun useContent(
        id: String,
        page: Boolean = false,
    ): String = "useContent/" + (if (page) "page" else "layout") + "/" + Uri.encode(id)

    const val QUICK_CONTENT = "quickContent?addPhrase={addPhrase}"
    const val VOICE_INPUT = "voiceInput"
    const val SCRIPTS = "scripts"
    const val EXTENSIONS = "extensions"
    const val SCRIPT_DETAIL = "scripts/{id}"
    const val SCRIPT_CONFIRM = "scripts/{id}/confirm"
    const val TRY_OUT = "tryOut"
    const val LEARNING = "learning"
    const val ABOUT = "about"
    const val RIME_FILE = "rimeFile/{key}?grammar={grammar}"
    const val LICENSES = "licenses"
    const val LICENSE_DETAIL = "licenses/{index}"

    /** The home-list entry a route belongs to: sub-pages highlight the section they came from. */
    fun topLevelOf(route: String?): String? =
        when (route) {
            null, HOME -> null
            FEATURES, CANDIDATE_BAR, TOOLBAR, SHUANGPIN, LARGE_SCREEN -> OPTIONS
            FONTS, APPEARANCE_EDITOR -> APPEARANCE
            LAYOUTS,
            LAYOUT_EDITOR,
            PAGES,
            PAGE_EDITOR,
            COMPOSITION,
            USE_CONTENT,
            T9_SYMBOLS,
            NINE_KEY_EDITOR,
            -> KEYBOARDS
            SCHEME_DETAIL, ADD_SCHEME, RIME_CONFIG -> SCHEMES
            SONGYAN_PINYIN -> SONGYAN_PINYIN
            METHOD_MODELS -> MODELS
            LICENSES, LICENSE_DETAIL -> ABOUT
            else -> route
        }

    fun quickContent(addPhrase: Boolean = false): String = "quickContent?addPhrase=$addPhrase"

    /** Ids are registry-assigned and URL-safe, but the argument travels encoded like every other. */
    fun scriptDetail(id: String): String = "scripts/" + Uri.encode(id)

    fun scriptConfirm(id: String): String = "scripts/" + Uri.encode(id) + "/confirm"

    fun licenseDetail(index: Int): String = "licenses/$index"

    fun schemeDetail(sourceId: String): String = "schemes/" + Uri.encode(sourceId)

    fun songyanPinyin(sourceId: String): String = "schemes/" + Uri.encode(sourceId) + "/songyanPinyin"

    fun methodModels(
        sourceId: String,
        schemaId: String,
    ): String = "schemes/" + Uri.encode(sourceId) + "/models/" + Uri.encode(schemaId)

    /** The in-app editor for the user's file of an input method; [grammar] adds the commented grammar example. */
    fun rimeFile(
        key: String,
        grammar: Boolean = false,
    ): String = "rimeFile/" + android.net.Uri.encode(key) + "?grammar=" + grammar

    /** Ids may hold any character (an imported layout names its own), so they travel URL-encoded. */
    fun layoutEditor(id: String): String = "layouts/edit/" + android.net.Uri.encode(id)

    fun pageEditor(id: String): String = "pages/edit/" + android.net.Uri.encode(id)

    /** The page a keyboard request lands on. */
    fun of(target: SettingsTarget): String =
        when (target) {
            SettingsTarget.HOME -> HOME
            SettingsTarget.ADD_SCHEME -> ADD_SCHEME
            SettingsTarget.QUICK_CONTENT -> quickContent()
            SettingsTarget.ADD_PHRASE -> quickContent(addPhrase = true)
            SettingsTarget.VOICE_INPUT -> VOICE_INPUT
        }
}

/**
 * Opens the add page on top of the input scheme list, so starting a download or import lands on
 * the list, whose card shows its progress, and Back from the add page goes there too.
 */
private fun NavHostController.openAddScheme() {
    navigate(SettingsRoutes.SCHEMES) { launchSingleTop = true }
    navigate(SettingsRoutes.ADD_SCHEME) { launchSingleTop = true }
}

/** After a download or import starts: back to the list beneath, or onto it when the add page was opened alone (search). */
private fun NavHostController.showSchemesAfterAdding() {
    if (popBackStack(SettingsRoutes.SCHEMES, inclusive = false)) return
    navigate(SettingsRoutes.SCHEMES) { popUpTo(SettingsRoutes.ADD_SCHEME) { inclusive = true } }
}

/**
 * Whether the settings are drawn as list and detail side by side. Both layouts present the same
 * navigation graph and back stack; only how the home destination and the back arrows look differs.
 */
private val LocalTwoPane = staticCompositionLocalOf { false }

/**
 * Where a top-level page goes back to. Top-level pages have no back arrow in the two-pane layout
 * (the list beside them is the way back); sub-pages always do.
 */
@Composable
private fun topBack(navController: NavHostController): (() -> Unit)? =
    if (LocalTwoPane.current) null else ({ navController.popBackStack() })

/**
 * The one settings graph. Home is the list on a narrow window; beside the list it is the empty
 * detail, so a back stack built in either layout means the same pages in the other.
 */
private fun NavGraphBuilder.settingsGraph(
    viewModel: SettingsViewModel,
    state: State<SettingsUiState>,
    versionName: String?,
    navController: NavHostController,
    homeQuery: MutableState<String>,
    pendingHighlight: MutableState<String?>,
    scriptsViewModel: ScriptsViewModel,
) {
    composable(SettingsRoutes.HOME) {
        if (LocalTwoPane.current) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                StateMessage(
                    title = stringResource(R.string.detail_empty_title),
                    icon = Icons.Outlined.Settings,
                )
            }
        } else {
            HomeScreen(
                state = state.value,
                onOpen = { route -> navController.navigate(route) },
                onOpenSearchResult = { result ->
                    pendingHighlight.value = result.anchor
                    navController.navigate(result.route)
                },
                onRetryImeStatus = viewModel::refresh,
                onCancelImport = { kind -> cancelImport(viewModel, kind) },
                onRetryImport = { kind -> retryImport(viewModel, kind) },
                onDismissDictionaryImport = viewModel::dismissDictionaryImport,
                onDismissSchemeImport = viewModel::dismissSchemeImport,
                onCancelVoiceDownload = viewModel::cancelVoiceModelDownload,
                onRetryVoiceDownload = viewModel::retryVoiceModelDownload,
                onDismissVoiceDownload = viewModel::dismissVoiceModelDownload,
                onAnswerSchemeLearning = { accept ->
                    if (accept) viewModel.mergePackageLearning() else viewModel.declinePackageLearning()
                },
                onUpdateSongyanPinyin = viewModel::updateSongyanPinyin,
                onDismissSongyanPinyinUpdate = viewModel::dismissSongyanPinyinUpdate,
                grammarModel = grammarModelInput(navController, state.value),
                queryState = homeQuery,
            )
        }
    }
    composable(SettingsRoutes.ONBOARDING) {
        val context = LocalContext.current
        val openFailed = stringResource(R.string.settings_open_failed)
        OnboardingScreen(
            progress = state.value.progress,
            loaded = state.value.sourcesLoaded,
            onOpenInputMethodSettings = {
                if (openInputMethodSettings(context) == SystemAction.FAILED) {
                    Toast.makeText(context, openFailed, Toast.LENGTH_SHORT).show()
                }
            },
            onShowPicker = {
                if (showInputMethodPicker(context) == SystemAction.FAILED) {
                    Toast.makeText(context, openFailed, Toast.LENGTH_SHORT).show()
                }
            },
            onRetry = viewModel::refresh,
            onTyped = viewModel::onTypedInTryOut,
            onBack = topBack(navController),
            schemeImport = state.value.schemeImport,
            downloadAvailable = state.value.schemeImportAvailable,
            onDownload = viewModel::importRecommendedScheme,
            onOtherSchemes = { navController.openAddScheme() },
            onCancelDownload = viewModel::cancelSchemeImport,
            onRetryDownload = viewModel::retrySchemeImport,
            onDismissDownload = viewModel::dismissSchemeImport,
            onAnswerSchemeLearning = { accept ->
                if (accept) viewModel.mergePackageLearning() else viewModel.declinePackageLearning()
            },
            grammarModel = grammarModelInput(navController, state.value),
        )
    }

    composable(SettingsRoutes.SCHEMES) {
        // Owned by the activity: applying keeps going, and its outcome still shows, after the user
        // leaves the screen. The folder is edited in another app, so it is read again on every return.
        val owner = LocalActivity.current as? ComponentActivity
        val rimeConfigModel: RimeConfigViewModel =
            if (owner != null) {
                viewModel(viewModelStoreOwner = owner, factory = RimeConfigViewModel.Factory())
            } else {
                viewModel(factory = RimeConfigViewModel.Factory())
            }
        val rimeConfig = rimeConfigModel.uiState.collectAsStateWithLifecycle()
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { rimeConfigModel.refresh() }
        // The same activity-owned model the 纠错与联想 page uses, so a model downloaded from the card
        // there is the one that page lists, and a download keeps going while the user looks elsewhere.
        val featuresModel = activityFeaturesModel()
        val features = featuresModel.uiState.collectAsStateWithLifecycle()
        SchemesScreen(
            schemes = state.value.schemes,
            inUseSchemeId = state.value.inUseSchemeId,
            schemeImport = state.value.schemeImport,
            onDismissSchemeImport = viewModel::dismissSchemeImport,
            onAnswerSchemeLearning = { accept ->
                if (accept) viewModel.mergePackageLearning() else viewModel.declinePackageLearning()
            },
            onCancelImport = { kind -> cancelImport(viewModel, kind) },
            onRetryImport = { kind -> retryImport(viewModel, kind) },
            onUseScheme = viewModel::useScheme,
            onBack = topBack(navController),
            sources = state.value.sources,
            sourceAction = state.value.sourceAction,
            onOpenSource = { id -> navController.navigate(SettingsRoutes.schemeDetail(id)) },
            onDismissSourceAction = viewModel::dismissSourceAction,
            onAddScheme = { navController.navigate(SettingsRoutes.ADD_SCHEME) },
            onRestoreSource = viewModel::restoreSource,
            incomingPackage = state.value.incomingPackage,
            onConfirmIncomingPackage = viewModel::importIncomingPackage,
            onDismissIncomingPackage = viewModel::dismissIncomingPackage,
            onOpenDictionaries = { navController.navigate(SettingsRoutes.DICTIONARIES) },
            rimeConfigAvailable = rimeConfig.value.available,
            onOpenRimeConfig = { navController.navigate(SettingsRoutes.RIME_CONFIG) },
            grammarModel =
                GrammarModelCardInput(
                    state = features.value,
                    actions =
                        GrammarModelActions(
                            onDownload = featuresModel::importGrammarModelFromUrl,
                            onPickFile = {},
                            onCancel = featuresModel::cancelDownload,
                            onRetry = featuresModel::retry,
                            onDismissFailure = featuresModel::consumeFailure,
                            onOpenFeatures = { navController.navigate(inUseModelsRoute(state.value)) },
                            onDismiss = featuresModel::consumeGrammarModelImported,
                        ),
                    onImportFile = featuresModel::importGrammarModel,
                ),
        )
    }

    composable(SettingsRoutes.RIME_CONFIG) {
        val owner = LocalActivity.current as? ComponentActivity
        val rimeConfigModel: RimeConfigViewModel =
            if (owner != null) {
                viewModel(viewModelStoreOwner = owner, factory = RimeConfigViewModel.Factory())
            } else {
                viewModel(factory = RimeConfigViewModel.Factory())
            }
        val rimeConfig = rimeConfigModel.uiState.collectAsStateWithLifecycle()
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { rimeConfigModel.refresh() }
        val busy =
            state.value.dictionaryImport is DictionaryImportUiState.Running ||
                state.value.schemeImport is SchemeImportUiState.Running ||
                state.value.sourceAction is StoredSourceUiState.Running
        RimeConfigScreen(
            rimeConfig = rimeConfig.value,
            busy = busy,
            rimeConfigIntents = rimeConfigModel::openFolderIntents,
            onRimeConfigNoFilesApp = rimeConfigModel::noFilesApp,
            onApplyRimeConfig = rimeConfigModel::apply,
            onDismissRimeConfigMessage = rimeConfigModel::dismissMessage,
            onOpenRimeEditor = { key -> navController.navigate(SettingsRoutes.rimeFile(key)) },
            onRestoreRimeFile = rimeConfigModel::restore,
            onDismissRimeOverrideNotice = rimeConfigModel::dismissOverrideNotice,
            onCreateRimeScript = rimeConfigModel::createScript,
            onRimeEditorOpened = rimeConfigModel::editorOpened,
            onUseRimeScripts = rimeConfigModel::confirmScripts,
            onCancelRimeScripts = rimeConfigModel::cancelScripts,
            onBack = { navController.popBackStack() },
        )
    }

    composable(SettingsRoutes.ADD_SCHEME) {
        AddSchemeScreen(
            importAvailable = state.value.schemeImportAvailable,
            busy =
                state.value.schemeImport is SchemeImportUiState.Running ||
                    state.value.dictionaryImport is DictionaryImportUiState.Running,
            onImportScheme = viewModel::importScheme,
            onImportSchemeFolder = viewModel::importSchemeFolder,
            onImportSchemeFromLink = viewModel::importSchemeFromLink,
            onImportRecommendedScheme = viewModel::importRecommendedScheme,
            onStarted = { navController.showSchemesAfterAdding() },
            onBack = { navController.popBackStack() },
        )
    }

    composable(
        route = SettingsRoutes.SCHEME_DETAIL,
        arguments = listOf(navArgument("id") { type = NavType.StringType }),
    ) { entry ->
        val sourceId = entry.arguments?.getString("id").orEmpty()
        val featuresModel = activityFeaturesModel()
        val methodIds =
            state.value.sources
                .firstOrNull { it.id == sourceId && it.inUse }
                ?.schemes
                ?.map { it.id }
                .orEmpty()
        LaunchedEffect(methodIds) { featuresModel.showMethods(methodIds) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { featuresModel.showMethods(methodIds) }
        val methodModels by featuresModel.methods.collectAsStateWithLifecycle()
        SchemeDetailScreen(
            sourceId = sourceId,
            methodModels = methodModels,
            onOpenModels = { schema -> navController.navigate(SettingsRoutes.methodModels(sourceId, schema)) },
            onOpenSongyanPinyin = { navController.navigate(SettingsRoutes.songyanPinyin(sourceId)) },
            sources = state.value.sources,
            sourceAction = state.value.sourceAction,
            schemeImport = state.value.schemeImport,
            dictionaryImport = state.value.dictionaryImport,
            onUse = viewModel::useSource,
            onSelectMethod = viewModel::useScheme,
            onImportScheme = viewModel::importScheme,
            grammarModel = grammarModelInput(navController, state.value),
            keyboardList = state.value.keyboardList,
            onAddKeyboard = viewModel::addKeyboard,
            onRemoveKeyboard = viewModel::removeKeyboard,
            onUpdate = viewModel::updateScheme,
            onDelete = viewModel::deleteSource,
            onDismissSourceAction = viewModel::dismissSourceAction,
            onCancelImport = { kind -> cancelImport(viewModel, kind) },
            onRetryImport = { kind -> retryImport(viewModel, kind) },
            onDismissSchemeImport = viewModel::dismissSchemeImport,
            onAnswerSchemeLearning = { accept ->
                if (accept) viewModel.mergePackageLearning() else viewModel.declinePackageLearning()
            },
            onBack = { navController.popBackStack() },
        )
    }

    composable(SettingsRoutes.DICTIONARIES) {
        DictionariesScreen(
            sources = state.value.sources,
            importedDictionary = state.value.importedDictionary,
            stackedDictionaries = state.value.stackedDictionaries,
            dictionaryImport = state.value.dictionaryImport,
            schemeImport = state.value.schemeImport,
            dictionaryImportAvailable = state.value.dictionaryImportAvailable,
            onImportDictionaryFile = viewModel::importDictionary,
            onImportDictionaryFromUrl = viewModel::importDictionaryFromUrl,
            onRemoveImportedDictionary = viewModel::removeImportedDictionary,
            onDismissDictionaryImport = viewModel::dismissDictionaryImport,
            onCancelImport = { kind -> cancelImport(viewModel, kind) },
            onRetryImport = { kind -> retryImport(viewModel, kind) },
            onBack = topBack(navController),
        )
    }

    composable(
        route = SettingsRoutes.SONGYAN_PINYIN,
        arguments = listOf(navArgument("id") { type = NavType.StringType }),
    ) { entry ->
        val sourceId = entry.arguments?.getString("id").orEmpty()
        val source = state.value.sources.firstOrNull { it.id == sourceId }
        val primarySchemaId =
            state.value.inUseSchemeId?.takeIf { id -> source?.schemes?.any { it.id == id } == true }
                ?: source?.schemes?.firstOrNull()?.id
                ?: SongyanPinyinScheme.PRIMARY_SCHEMA_ID
        SongyanPinyinSettingsScreen(
            sourceId = sourceId,
            schemaIds = source?.schemes?.map { it.id }.orEmpty(),
            sourceInUse = source?.inUse == true,
            onOpenDictionaries = { navController.navigate(SettingsRoutes.DICTIONARIES) },
            onOpenModels = { navController.navigate(SettingsRoutes.methodModels(sourceId, primarySchemaId)) },
            onBack = { navController.popBackStack() },
        )
    }

    composable(SettingsRoutes.MODELS) {
        val activeSource = state.value.sources.firstOrNull { it.inUse }
        val activeSchemaId =
            state.value.inUseSchemeId?.takeIf { id -> activeSource?.schemes?.any { it.id == id } == true }
                ?: activeSource
                    ?.schemes
                    ?.firstOrNull()
                    ?.id
                    .orEmpty()
        MethodModelsScreen(
            schemaId = activeSchemaId,
            methodName = activeSource?.schemes?.firstOrNull { it.id == activeSchemaId }?.name,
            onBack = topBack(navController),
            viewModel = activityFeaturesModel(),
            schemeName = activeSource?.name,
            schemeMethods = activeSource?.schemes.orEmpty(),
        )
    }

    composable(
        route = SettingsRoutes.METHOD_MODELS,
        arguments =
            listOf(
                navArgument("id") { type = NavType.StringType },
                navArgument("schema") { type = NavType.StringType },
            ),
    ) { entry ->
        val sourceId = entry.arguments?.getString("id").orEmpty()
        val schemaId = entry.arguments?.getString("schema").orEmpty()
        val source = state.value.sources.firstOrNull { it.id == sourceId }
        MethodModelsScreen(
            schemaId = schemaId,
            methodName = source?.schemes?.firstOrNull { it.id == schemaId }?.name,
            onBack = { navController.popBackStack() },
            viewModel = activityFeaturesModel(),
            schemeName = source?.name,
            schemeMethods = source?.schemes.orEmpty(),
        )
    }

    composable(SettingsRoutes.KEYBOARDS) {
        val list = state.value.keyboardList
        if (!state.value.preferencesLoaded || list == null) {
            LoadingScreen(stringResource(R.string.row_keyboards_title), topBack(navController))
        } else {
            KeyboardsScreen(
                list = list,
                onUse = viewModel::useKeyboard,
                onAdd = viewModel::addKeyboard,
                onAddAll = viewModel::addKeyboards,
                onRemove = viewModel::removeKeyboard,
                otherSources = state.value.otherSources,
                onOpenLayouts = { navController.navigate(SettingsRoutes.LAYOUTS) },
                onOpenPages = { navController.navigate(SettingsRoutes.PAGES) },
                onOpenComposition = { navController.navigate(SettingsRoutes.COMPOSITION) },
                onOpenSchemes = { navController.openAddScheme() },
                onBack = topBack(navController),
            )
        }
    }

    composable(SettingsRoutes.LAYOUTS) {
        LayoutsScreen(
            onBack = { navController.popBackStack() },
            onEdit = { id -> navController.navigate(SettingsRoutes.layoutEditor(id)) },
            onUse = { id -> navController.navigate(SettingsRoutes.useContent(id)) },
            onOpenPages = { navController.navigate(SettingsRoutes.PAGES) },
            showSwitchKey = state.value.keyboardFeel.showSwitchKey,
            onShowSwitchKeyChange = viewModel::setShowSwitchKey,
            switchKeyEnabled = state.value.preferencesLoaded,
        )
    }

    composable(
        route = SettingsRoutes.LAYOUT_EDITOR,
        arguments = listOf(navArgument("id") { type = NavType.StringType }),
    ) { entry ->
        LayoutEditorScreen(
            layoutId = entry.arguments?.getString("id").orEmpty(),
            onUse = { id -> navController.navigate(SettingsRoutes.useContent(id)) },
            onClose = { navController.popBackStack() },
        )
    }

    composable(
        route = SettingsRoutes.RIME_FILE,
        arguments =
            listOf(
                navArgument("key") { type = NavType.StringType },
                navArgument("grammar") {
                    type = NavType.BoolType
                    defaultValue = false
                },
            ),
    ) { entry ->
        // The apply runs in the activity-owned model, so it carries on after this page closes.
        val owner = LocalActivity.current as? ComponentActivity
        val rimeConfigModel: RimeConfigViewModel =
            if (owner != null) {
                viewModel(viewModelStoreOwner = owner, factory = RimeConfigViewModel.Factory())
            } else {
                viewModel(factory = RimeConfigViewModel.Factory())
            }
        RimeFileEditorScreen(
            key = entry.arguments?.getString("key").orEmpty(),
            grammarExample = entry.arguments?.getBoolean("grammar") ?: false,
            onClose = { navController.popBackStack() },
            onApply = rimeConfigModel::apply,
        )
    }

    composable(SettingsRoutes.PAGES) {
        PagesScreen(
            onBack = { navController.popBackStack() },
            onEdit = { id -> navController.navigate(SettingsRoutes.pageEditor(id)) },
            onUse = { id -> navController.navigate(SettingsRoutes.useContent(id, page = true)) },
            inputMethodNames =
                BuiltinTemplateSchemas.NAMES +
                    state.value.sources
                        .flatMap { it.schemes }
                        .associate { it.id to it.name } +
                    state.value.schemes.associate { it.id to it.name },
            families = familiesOfSchemes(state.value.schemes),
        )
    }

    composable(
        route = SettingsRoutes.PAGE_EDITOR,
        arguments = listOf(navArgument("id") { type = NavType.StringType }),
    ) { entry ->
        PageEditorScreen(
            pageId = entry.arguments?.getString("id").orEmpty(),
            onUse = { id -> navController.navigate(SettingsRoutes.useContent(id, page = true)) },
            onClose = { navController.popBackStack() },
        )
    }

    composable(
        SettingsRoutes.USE_CONTENT,
        arguments =
            listOf(
                navArgument("kind") { type = NavType.StringType },
                navArgument("id") {
                    type =
                        NavType.StringType
                },
            ),
    ) { entry ->
        app.songyan.ime.settings.ui.screens.UseContentScreen(
            contentId = entry.arguments?.getString("id").orEmpty(),
            isPage = entry.arguments?.getString("kind") == "page",
            schemes = state.value.schemes,
            keyboards =
                state.value.keyboardList
                    ?.keyboards
                    ?.map { it.keyboard }
                    .orEmpty(),
            sourcesLoaded = state.value.sourcesLoaded && state.value.keyboardList != null,
            onActivate = viewModel::activateKeyboard,
            onTryOut = { navController.navigate(SettingsRoutes.TRY_OUT) },
            onOpenSchemes = { navController.openAddScheme() },
            onChooseScheme = { navController.navigate(SettingsRoutes.SCHEMES) { launchSingleTop = true } },
            engine = state.value.engine,
            onBack = { navController.popBackStack() },
        )
    }

    composable(SettingsRoutes.COMPOSITION) {
        val key =
            state.value.keyboardList
                ?.current
                ?.compositionKey()
        if (!state.value.sourcesLoaded && key == null) {
            LoadingScreen(stringResource(R.string.composition_title), topBack(navController))
        } else if (key == null) {
            app.songyan.ime.settings.ui.screens.CompositionEmptyScreen(
                engine = state.value.engine,
                hasSchemes = state.value.schemes.isNotEmpty(),
                onBack = topBack(navController),
                onAddScheme = { navController.openAddScheme() },
                onChooseScheme = { navController.navigate(SettingsRoutes.SCHEMES) { launchSingleTop = true } },
            )
        } else {
            CompositionScreen(
                key = key,
                families =
                    state.value.inUseScheme?.let { LayoutFamilyContext.of(it.id to it.family) }
                        ?: LayoutFamilyContext.UNKNOWN,
                keyboardName =
                    stringResource(
                        R.string.keyboard_title,
                        state.value.inUseScheme?.name ?: key.inputMethodId,
                        state.value.mainLayout
                            ?.displayName
                            ?.text()
                            ?: stringResource(state.value.currentLayout.nameRes),
                    ),
                onBack = { navController.popBackStack() },
            )
        }
    }

    composable(SettingsRoutes.APPEARANCE) {
        AppearanceScreen(
            onBack = topBack(navController),
            onOpenCandidateBar = { navController.navigate(SettingsRoutes.CANDIDATE_BAR) },
            onOpenFonts = { navController.navigate(SettingsRoutes.FONTS) },
            keyGapScaling = state.value.keyboardFeel.keyGapScaling,
            onKeyGapScalingChanged = viewModel::setKeyGapScaling,
            onOpenEditor = { navController.navigate(SettingsRoutes.APPEARANCE_EDITOR) },
        )
    }

    composable(SettingsRoutes.APPEARANCE_EDITOR) {
        AppearanceEditorScreen(onBack = { navController.popBackStack() })
    }

    composable(SettingsRoutes.OPTIONS) {
        if (!state.value.preferencesLoaded) {
            LoadingScreen(stringResource(R.string.row_options_title), topBack(navController))
        } else {
            val engineOptionsModel: EngineOptionsViewModel = viewModel(factory = EngineOptionsViewModel.Factory())
            val engineOptions by engineOptionsModel.uiState.collectAsStateWithLifecycle()
            val shuangpinModel: ShuangpinHintViewModel = viewModel(factory = ShuangpinHintViewModel.Factory())
            val shuangpinState by shuangpinModel.uiState.collectAsStateWithLifecycle()
            val optionsSchema = state.value.inUseSchemeId
            LaunchedEffect(optionsSchema) { engineOptionsModel.show(optionsSchema) }
            // Back from the features page or another app: the stored choices may have moved on.
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { engineOptionsModel.reload() }
            val shuangpinSummary =
                if (!shuangpinState.loaded) {
                    null
                } else if (!shuangpinState.snapshot.enabled) {
                    stringResource(R.string.shuangpin_status_off)
                } else {
                    val presetName =
                        shuangpinState.snapshot.preset(shuangpinState.snapshot.selectedPresetId)?.name
                            ?: stringResource(R.string.shuangpin_title)
                    stringResource(R.string.shuangpin_status_on, presetName)
                }
            val isSongyanPinyinActive =
                state.value.sources
                    .firstOrNull { it.inUse }
                    ?.let { SongyanPinyinScheme.isSongyanPinyin(it.schemes.map { s -> s.id }) } == true
            InputOptionsScreen(
                isSongyanPinyinActive = isSongyanPinyinActive,
                engineOptions = engineOptions,
                onEngineOptionChanged = engineOptionsModel::set,
                keyFeedback = state.value.keyFeedback,
                onKeyFeedbackChanged = viewModel::setKeyFeedback,
                keyboardFeel = state.value.keyboardFeel,
                onKeyHeightChanged = viewModel::setKeyHeight,
                onBottomGapChanged = viewModel::setBottomGapDp,
                onLongPressDelayChanged = viewModel::setLongPressDelayMs,
                onOneHandChanged = viewModel::setOneHand,
                onOneHandWidthChanged = viewModel::setOneHandWidthPercent,
                onOpenLargeScreen = { navController.navigate(SettingsRoutes.LARGE_SCREEN) },
                onCursorSwipeAnywhereChanged = viewModel::setCursorSwipeAnywhere,
                onGlideTypingChanged = viewModel::setGlideTyping,
                onKeyPreviewChanged = viewModel::setKeyPreview,
                onKeyFlickDirection = viewModel::setKeyFlickDirection,
                onDoubleSpacePeriodChanged = viewModel::setDoubleSpacePeriod,
                onDeleteSwipeChanged = viewModel::setDeleteSwipe,
                onSwipeUpDeleteClearsPreeditChanged = viewModel::setSwipeUpDeleteClearsPreedit,
                onCommitUndoChanged = viewModel::setCommitUndo,
                onReleaseHapticChanged = viewModel::setReleaseHaptic,
                onReadingPlacementChanged = viewModel::setReadingPlacement,
                onBack = topBack(navController),
                onOpenToolbar = { navController.navigate(SettingsRoutes.TOOLBAR) },
                onOpenShuangpinHints = { navController.navigate(SettingsRoutes.SHUANGPIN) },
                shuangpinHintSubtitle = shuangpinSummary,
                highlightKey = pendingHighlight.value,
                onHighlightConsumed = { pendingHighlight.value = null },
            )
        }
    }

    composable(SettingsRoutes.LARGE_SCREEN) {
        if (!state.value.preferencesLoaded) {
            LoadingScreen(stringResource(R.string.options_large_screen_title), { navController.popBackStack() })
        } else {
            LargeScreenOptionsScreen(
                state = state.value.keyboardFeel,
                onWidePosition = viewModel::setWidePosition,
                onWidePositionCustom = viewModel::setWidePositionCustom,
                onSplitMode = viewModel::setSplitMode,
                onSplitWidth = viewModel::setSplitWidthDp,
                onMarginWidth = viewModel::setMarginWidthDp,
                onMiddleGap = viewModel::setMiddleGapPercent,
                onNineKeyCandidateSide = viewModel::setNineKeyCandidateSide,
                onSideMargin = viewModel::setSideMarginPerMille,
                onBack = { navController.popBackStack() },
            )
        }
    }

    composable(
        route = SettingsRoutes.QUICK_CONTENT,
        arguments =
            listOf(
                navArgument("addPhrase") {
                    type = NavType.BoolType
                    defaultValue = false
                },
            ),
    ) { entry ->
        QuickContentScreen(
            onBack = topBack(navController),
            startWithAddPhrase = entry.arguments?.getBoolean("addPhrase") == true,
        )
    }

    composable(SettingsRoutes.VOICE_INPUT) {
        VoiceInputScreen(onBack = topBack(navController))
    }

    composable(SettingsRoutes.SCRIPTS) {
        ScriptsScreen(
            onBack = topBack(navController),
            onOpen = { id -> navController.navigate(SettingsRoutes.scriptDetail(id)) },
            onOpenConfirmation = { id -> navController.navigate(SettingsRoutes.scriptConfirm(id)) },
            viewModel = scriptsViewModel,
        )
    }

    composable(
        route = SettingsRoutes.SCRIPT_DETAIL,
        arguments = listOf(navArgument("id") { type = NavType.StringType }),
    ) { entry ->
        ScriptDetailScreen(
            scriptId = entry.arguments?.getString("id").orEmpty(),
            onBack = { navController.popBackStack() },
            onOpenConfirmation = { id -> navController.navigate(SettingsRoutes.scriptConfirm(id)) },
            viewModel = scriptsViewModel,
        )
    }

    composable(
        route = SettingsRoutes.SCRIPT_CONFIRM,
        arguments = listOf(navArgument("id") { type = NavType.StringType }),
    ) { entry ->
        ScriptConfirmScreen(
            scriptId = entry.arguments?.getString("id").orEmpty(),
            onDone = { navController.popBackStack() },
            viewModel = scriptsViewModel,
        )
    }

    composable(SettingsRoutes.EXTENSIONS) {
        ExtensionsScreen(onBack = topBack(navController))
    }

    composable(SettingsRoutes.CANDIDATE_BAR) {
        CandidateBarScreen(
            hideIdleToolbar = state.value.keyboardFeel.hideIdleToolbar,
            onHideIdleToolbarChanged = viewModel::setHideIdleToolbar,
            candidateTextSize = state.value.candidateTextSize.takeIf { state.value.preferencesLoaded },
            onCandidateTextSizeChanged = viewModel::setCandidateTextSize,
            showComments = state.value.showCandidateComments.takeIf { state.value.preferencesLoaded },
            onShowCommentsChanged = viewModel::setShowCandidateComments,
            collapsedComments = state.value.collapsedCandidateComments.takeIf { state.value.preferencesLoaded },
            onCollapsedCommentsChanged = viewModel::setCollapsedCandidateComments,
            onBack = { navController.popBackStack() },
        )
    }

    composable(SettingsRoutes.FONTS) {
        FontsScreen(onBack = { navController.popBackStack() })
    }

    composable(SettingsRoutes.TOOLBAR) {
        ToolbarScreen(onBack = { navController.popBackStack() })
    }

    composable(SettingsRoutes.T9_SYMBOLS) {
        LaunchedEffect(Unit) {
            navController.navigate(SettingsRoutes.NINE_KEY_EDITOR) {
                popUpTo(SettingsRoutes.T9_SYMBOLS) {
                    inclusive =
                        true
                }
            }
        }
    }
    composable(SettingsRoutes.NINE_KEY_EDITOR) {
        val library: LayoutLibraryViewModel = viewModel(factory = LayoutLibraryViewModel.Factory())
        val registry by library.registry.collectAsStateWithLifecycle()
        LaunchedEffect(Unit) { library.refresh() }
        LaunchedEffect(registry, state.value.inUseSchemeId, state.value.sourcesLoaded) {
            if (!state.value.sourcesLoaded && state.value.inUseSchemeId == null) return@LaunchedEffect
            val catalog = registry ?: return@LaunchedEffect
            // The 9-key keyboard in use, else the input method's 9-key shape.
            val key =
                state.value.keyboardList
                    ?.current
                    ?.takeIf { it.layout == KeyboardLayoutKind.PHONE9 }
                    ?.compositionKey()
                    ?: state.value.inUseSchemeId
                        ?.takeIf { it.isNotBlank() }
                        ?.let { KeyboardCompositionKey(it, LayoutInput.Builtin.PHONE9) }
            val families =
                state.value.inUseScheme?.let { LayoutFamilyContext.of(it.id to it.family) }
                    ?: LayoutFamilyContext.UNKNOWN
            val paired = key?.let { catalog.resolvedLayout(catalog.composition(it, families).mainLayoutID) }
            val id =
                paired
                    ?.takeIf {
                        app.songyan.ime.layout.PhoneKeypadStructure
                            .matches(it)
                    }?.id ?: "phone9"
            navController.navigate(SettingsRoutes.layoutEditor(id)) {
                popUpTo(SettingsRoutes.NINE_KEY_EDITOR) {
                    inclusive =
                        true
                }
            }
        }
        LoadingScreen(stringResource(R.string.layout_editor_title), { navController.popBackStack() })
    }

    composable(SettingsRoutes.SHUANGPIN) {
        ShuangpinHintScreen(onBack = { navController.popBackStack() })
    }

    composable(SettingsRoutes.FEATURES) {
        // Owned by the activity, not this page: a download keeps showing its progress and its
        // outcome after the user leaves the page and comes back.
        EngineFeaturesScreen(
            schemaId = state.value.inUseSchemeId,
            schemaName = state.value.inUseScheme?.name,
            onBack = { navController.popBackStack() },
            viewModel = activityFeaturesModel(),
        )
    }

    composable(SettingsRoutes.LEARNING) {
        LearningBackupScreen(
            onBack = topBack(navController),
            snapshotDays = state.value.keyboardFeel.learningSnapshotDays,
            onSnapshotDaysChanged = viewModel::setLearningSnapshotDays,
        )
    }

    composable(SettingsRoutes.TRY_OUT) {
        val context = LocalContext.current
        val openFailed = stringResource(R.string.settings_open_failed)
        TryOutScreen(
            ime = state.value.ime,
            onTyped = viewModel::onTypedInTryOut,
            onEnableIme = {
                if (openInputMethodSettings(context) == SystemAction.FAILED) {
                    Toast.makeText(context, openFailed, Toast.LENGTH_SHORT).show()
                }
            },
            onBack = topBack(navController),
        )
    }

    composable(SettingsRoutes.ABOUT) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val failed = stringResource(R.string.about_diagnostics_failed)
        val subject = stringResource(R.string.about_diagnostics_subject)
        val chooser = stringResource(R.string.about_diagnostics_chooser)
        val recovery by produceState<EngineRecoveryNotice?>(null) { value = DiagnosticsHolder.current.engineRecovery() }
        AboutScreen(
            versionName = versionName,
            engineRecovery = recovery,
            onOpenLearning = { navController.navigate(SettingsRoutes.LEARNING) },
            onOpenLicenses = { navController.navigate(SettingsRoutes.LICENSES) },
            onBack = topBack(navController),
            onShareDiagnostics =
                if (DiagnosticsHolder.current.available) {
                    {
                        scope.launch {
                            val report = DiagnosticsHolder.current.report()
                            if (report == null || shareText(context, subject, report, chooser) == SystemAction.FAILED) {
                                Toast.makeText(context, failed, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                } else {
                    null
                },
        )
    }

    composable(SettingsRoutes.LICENSES) {
        LicensesScreen(
            onOpen = { index -> navController.navigate(SettingsRoutes.licenseDetail(index)) },
            onBack = { navController.popBackStack() },
        )
    }

    composable(
        route = SettingsRoutes.LICENSE_DETAIL,
        arguments = listOf(navArgument("index") { type = NavType.IntType }),
    ) { entry ->
        LicenceDetailRoute(
            index = entry.arguments?.getInt("index") ?: 0,
            onBack = { navController.popBackStack() },
        )
    }
}

/** Reads the keyboard selection again when the user comes back from system settings, and opens the first-run guide. */
@Composable
private fun SettingsEffects(
    viewModel: SettingsViewModel,
    state: SettingsUiState,
    navController: NavHostController,
    target: SettingsTarget?,
    onTargetHandled: () -> Unit,
) {
    // Read the system keyboard selection again whenever the user comes back from system
    // settings, so the home banner never keeps an outdated "not the default keyboard" state.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }

    val editorNavigation = LocalEditorNavigationGuard.current
    LaunchedEffect(target) {
        if (target != null) {
            val navigate = {
                navController.popBackStack(SettingsRoutes.HOME, inclusive = false)
                when (target) {
                    SettingsTarget.HOME -> Unit
                    SettingsTarget.ADD_SCHEME -> navController.openAddScheme()
                    else -> navController.navigate(SettingsRoutes.of(target))
                }
                Unit
            }
            if (editorNavigation != null) editorNavigation.request(navigate) else navigate()
            onTargetHandled()
        }
    }

    // A package another app handed over: show it on the page that asks before importing.
    LaunchedEffect(state.incomingPackage) {
        if (state.incomingPackage != null) {
            val navigate = {
                navController.popBackStack(SettingsRoutes.HOME, inclusive = false)
                navController.navigate(SettingsRoutes.SCHEMES)
            }
            if (editorNavigation != null) editorNavigation.request(navigate) else navigate()
        }
    }

    // First launch: the guide opens by itself once, unless the keyboard is already set up or the
    // user came here from the keyboard for something specific.
    LaunchedEffect(state.preferencesLoaded, state.onboardingShown, target) {
        if (state.preferencesLoaded && !state.onboardingShown) {
            viewModel.markOnboardingShown()
            if (target == null && !(state.ime.enabled && state.ime.selected)) {
                navController.navigate(SettingsRoutes.ONBOARDING)
            }
        }
    }
}

/** The settings on a narrow window: one page at a time, the home list first. */
@Composable
fun SettingsNavHost(
    viewModel: SettingsViewModel,
    versionName: String?,
    target: SettingsTarget? = null,
    onTargetHandled: () -> Unit = {},
    navController: NavHostController = rememberNavController(),
    scriptsViewModel: ScriptsViewModel? = null,
) = SettingsHost(
    viewModel = viewModel,
    versionName = versionName,
    target = target,
    onTargetHandled = onTargetHandled,
    adaptiveInfo =
        WindowAdaptiveInfo(
            WindowSizeClass.BREAKPOINTS_V1.computeWindowSizeClass(COMPACT_WIDTH_DP, COMPACT_HEIGHT_DP),
            Posture(),
        ),
    navController = navController,
    scriptsViewModel = scriptsViewModel,
)

/** A phone-sized window for [SettingsNavHost]: only the width class matters to the layout. */
private const val COMPACT_WIDTH_DP = 400
private const val COMPACT_HEIGHT_DP = 800

/**
 * The settings in a Material list-detail scaffold. With room for two panes the home list stays on
 * the left and the page on top of the back stack fills the right; with room for one, only the
 * detail pane shows and its home destination is the list itself. The back stack and the page
 * content always live in the same navigation host at the same place in the composition, so a
 * rotation, fold or resize across the switch keeps the page, its saved state and its focus.
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
private fun SettingsPanes(
    viewModel: SettingsViewModel,
    state: State<SettingsUiState>,
    versionName: String?,
    adaptiveInfo: WindowAdaptiveInfo,
    navController: NavHostController,
    injectedScriptsViewModel: ScriptsViewModel? = null,
) {
    // One scripts view model for the list, the detail page and the confirmation page: the list
    // loads the catalog once, and the pages opened from it read the same state. A view model of
    // their own would start empty and could not tell "still loading" from "the script is gone".
    val scriptsViewModel = injectedScriptsViewModel ?: viewModel(factory = ScriptsViewModel.Factory())
    // A medium window shows one pane of a list-detail scaffold at a time, so the pane count, not
    // the width class, decides whether the list stands beside the page. The scaffold would also
    // focus the first focusable in its current pane whenever it is composed, and on home that is
    // the search field: every launch, rotation or fold would raise the keyboard by itself.
    val directive =
        calculatePaneScaffoldDirective(adaptiveInfo).let {
            PaneScaffoldDirective(
                maxHorizontalPartitions = it.maxHorizontalPartitions,
                horizontalPartitionSpacerSize = it.horizontalPartitionSpacerSize,
                maxVerticalPartitions = it.maxVerticalPartitions,
                verticalPartitionSpacerSize = it.verticalPartitionSpacerSize,
                defaultPanePreferredWidth = it.defaultPanePreferredWidth,
                defaultPanePreferredHeight = it.defaultPanePreferredHeight,
                excludedBounds = it.excludedBounds,
                shouldAutoFocusCurrentDestination = false,
            )
        }
    val twoPane = directive.maxHorizontalPartitions >= 2
    val editorNavigation = LocalEditorNavigationGuard.current
    // Home is drawn in a different place in each layout, so its search text lives here, above both.
    val homeQuery = rememberSaveable { mutableStateOf("") }
    val pendingHighlight = rememberSaveable { mutableStateOf<String?>(null) }
    val entry by navController.currentBackStackEntryAsState()
    val selected = SettingsRoutes.topLevelOf(entry?.destination?.route)
    // The scripts pages share one view model, and an import asks for the confirmation page by
    // storing the entry as pending. The request is answered here, above the NavHost: the list can
    // leave composition while the import settles (a dialog closing, the IME hiding), and a
    // navigate issued from a screen that is leaving can be lost on a real device. The request
    // ends when the confirmation destination is on top, so a navigation that is still starting is
    // never consumed before it arrived.
    val scriptsState by scriptsViewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(scriptsState.pendingConfirmation, entry?.destination?.route) {
        val pending = scriptsState.pendingConfirmation ?: return@LaunchedEffect
        if (entry?.destination?.route == SettingsRoutes.SCRIPT_CONFIRM) {
            scriptsViewModel.consumePendingConfirmation()
        } else {
            navController.navigate(SettingsRoutes.scriptConfirm(pending.id)) { launchSingleTop = true }
        }
    }
    val slidePx = with(LocalDensity.current) { SettingsMotion.SLIDE_DP.dp.roundToPx() }
    // The detail pane is always the destination: on one pane it is the only one shown.
    val navigator =
        rememberListDetailPaneScaffoldNavigator<Nothing>(
            scaffoldDirective = directive,
            initialDestinationHistory = listOf(ThreePaneScaffoldDestinationItem(ListDetailPaneScaffoldRole.Detail)),
        )
    CompositionLocalProvider(LocalTwoPane provides twoPane) {
        ListDetailPaneScaffold(
            directive = navigator.scaffoldDirective,
            value = navigator.scaffoldValue,
            // The gap between the panes is the scaffold's own and would show the window behind it.
            modifier = Modifier.background(MaterialTheme.colorScheme.background),
            listPane = {
                AnimatedPane {
                    if (twoPane) {
                        HomeScreen(
                            state = state.value,
                            onOpen = { route ->
                                val navigate = {
                                    navController.navigate(route) {
                                        popUpTo(SettingsRoutes.HOME)
                                        launchSingleTop = true
                                    }
                                }
                                if (editorNavigation != null) editorNavigation.request(navigate) else navigate()
                            },
                            onOpenSearchResult = { result ->
                                pendingHighlight.value = result.anchor
                                val navigate = {
                                    navController.navigate(result.route) {
                                        popUpTo(SettingsRoutes.HOME)
                                        launchSingleTop = true
                                    }
                                }
                                if (editorNavigation != null) editorNavigation.request(navigate) else navigate()
                            },
                            onRetryImeStatus = viewModel::refresh,
                            onCancelImport = { kind -> cancelImport(viewModel, kind) },
                            onRetryImport = { kind -> retryImport(viewModel, kind) },
                            onDismissDictionaryImport = viewModel::dismissDictionaryImport,
                            onDismissSchemeImport = viewModel::dismissSchemeImport,
                            onCancelVoiceDownload = viewModel::cancelVoiceModelDownload,
                            onRetryVoiceDownload = viewModel::retryVoiceModelDownload,
                            onDismissVoiceDownload = viewModel::dismissVoiceModelDownload,
                            onAnswerSchemeLearning = { accept ->
                                if (accept) viewModel.mergePackageLearning() else viewModel.declinePackageLearning()
                            },
                            onUpdateSongyanPinyin = viewModel::updateSongyanPinyin,
                            onDismissSongyanPinyinUpdate = viewModel::dismissSongyanPinyinUpdate,
                            selectedRoute = selected,
                            grammarModel = grammarModelInput(navController, state.value),
                            queryState = homeQuery,
                        )
                    }
                }
            },
            detailPane = {
                AnimatedPane {
                    NavHost(
                        navController = navController,
                        startDestination = SettingsRoutes.HOME,
                        // Beside the list a page cross-fades; on its own it slides along the shared axis.
                        enterTransition = {
                            if (twoPane) {
                                fadeIn(tween(SettingsMotion.DURATION_MS))
                            } else {
                                SettingsMotion.enter(slidePx, forward = true)
                            }
                        },
                        exitTransition = {
                            if (twoPane) {
                                fadeOut(tween(SettingsMotion.FADE_OUT_MS))
                            } else {
                                SettingsMotion.exit(slidePx, forward = true)
                            }
                        },
                        popEnterTransition = {
                            if (twoPane) {
                                fadeIn(tween(SettingsMotion.DURATION_MS))
                            } else {
                                SettingsMotion.enter(slidePx, forward = false)
                            }
                        },
                        popExitTransition = {
                            if (twoPane) {
                                fadeOut(tween(SettingsMotion.FADE_OUT_MS))
                            } else {
                                SettingsMotion.exit(slidePx, forward = false)
                            }
                        },
                        // A back swipe would otherwise get the library's shrinking page; it scrubs the same motion instead.
                        predictivePopEnterTransition = { _ ->
                            if (twoPane) {
                                fadeIn(tween(SettingsMotion.DURATION_MS))
                            } else {
                                SettingsMotion.enter(slidePx, forward = false)
                            }
                        },
                        predictivePopExitTransition = { _ ->
                            if (twoPane) {
                                fadeOut(tween(SettingsMotion.FADE_OUT_MS))
                            } else {
                                SettingsMotion.exit(slidePx, forward = false)
                            }
                        },
                    ) {
                        settingsGraph(
                            viewModel,
                            state,
                            versionName,
                            navController,
                            homeQuery,
                            pendingHighlight,
                            scriptsViewModel,
                        )
                    }
                }
            },
        )
    }
}

/**
 * Picks the layout for the window: list and detail side by side when the Material scaffold has room
 * for two panes (the expanded width class), one page at a time otherwise. [target] is a page the
 * keyboard asked for; it replaces whatever was open, so the user lands where they asked to, not on
 * the page they happened to leave last. It is consumed through [onTargetHandled] once navigated.
 */
@Composable
fun SettingsHost(
    viewModel: SettingsViewModel,
    versionName: String?,
    target: SettingsTarget? = null,
    onTargetHandled: () -> Unit = {},
    adaptiveInfo: WindowAdaptiveInfo = currentWindowAdaptiveInfo(),
    navController: NavHostController = rememberNavController(),
    scriptsViewModel: ScriptsViewModel? = null,
) {
    val state = viewModel.uiState.collectAsStateWithLifecycle()
    val editorNavigation = remember { EditorNavigationController() }
    val picker =
        remember(state.value.installPicker) {
            InstallPickerUi(
                state.value.installPicker,
                viewModel::togglePickedKeyboard,
                viewModel::confirmInstalledKeyboards,
            )
        }
    CompositionLocalProvider(LocalEditorNavigationGuard provides editorNavigation, LocalInstallPicker provides picker) {
        SettingsEffects(viewModel, state.value, navController, target, onTargetHandled)
        SettingsPanes(viewModel, state, versionName, adaptiveInfo, navController, scriptsViewModel)
        EditorNavigationConfirmation(editorNavigation)
    }
}

private fun cancelImport(
    viewModel: SettingsViewModel,
    kind: ImportKind,
) = if (kind == ImportKind.DICTIONARY) viewModel.cancelDictionaryImport() else viewModel.cancelSchemeImport()

private fun retryImport(
    viewModel: SettingsViewModel,
    kind: ImportKind,
) = if (kind == ImportKind.DICTIONARY) viewModel.retryDictionaryImport() else viewModel.retrySchemeImport()
