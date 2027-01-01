package app.songyan.ime.settings.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.EngineStatus
import app.songyan.ime.settings.state.VoiceModelDownloadState
import app.songyan.ime.settings.state.displayPercent
import app.songyan.ime.settings.state.hasProgress
import app.songyan.ime.settings.ui.SearchResult
import app.songyan.ime.settings.ui.SettingsRoutes
import app.songyan.ime.settings.ui.SettingsSearch
import app.songyan.ime.settings.ui.SettingsUiState
import app.songyan.ime.settings.ui.components.ImportKind
import app.songyan.ime.settings.ui.components.ImportStatusCard
import app.songyan.ime.settings.ui.components.ImportedModelsCard
import app.songyan.ime.settings.ui.components.PreparingIndicator
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsRow
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.components.StateMessage
import app.songyan.ime.settings.ui.components.StatusCard
import app.songyan.ime.settings.ui.components.StatusLine
import app.songyan.ime.settings.ui.components.VoiceModelDownloadCard
import app.songyan.ime.settings.ui.components.importCardOf
import app.songyan.ime.settings.ui.text

/**
 * Home: the two places to act (what is installed, what is on the keyboard) plus the remaining
 * entries. Only a condition that needs the user's action becomes a card; everything else stays a
 * quiet status line so the screen does not shout on every launch.
 */
@Composable
fun HomeScreen(
    state: SettingsUiState,
    onOpen: (route: String) -> Unit,
    onRetryImeStatus: () -> Unit,
    onCancelImport: (ImportKind) -> Unit,
    onRetryImport: (ImportKind) -> Unit,
    onDismissDictionaryImport: () -> Unit,
    onDismissSchemeImport: () -> Unit,
    onCancelVoiceDownload: () -> Unit = {},
    onRetryVoiceDownload: () -> Unit = {},
    onDismissVoiceDownload: () -> Unit = {},
    onAnswerSchemeLearning: (Boolean) -> Unit = {},
    onUpdateSongyanPinyin: (app.songyan.ime.settings.state.StoredSourceInfo) -> Unit = {},
    onDismissSongyanPinyinUpdate: (String) -> Unit = {},
    /** Offers the grammar models a finished scheme import still needs; null shows none. */
    grammarModel: GrammarModelCardInput? = null,
    /** The section shown beside the list in the two-pane layout; null on a narrow window. */
    selectedRoute: String? = null,
    /**
     * The search text. The host passes one state to both layouts: a rotation or fold that swaps
     * between them would otherwise drop what the user typed.
     */
    queryState: MutableState<String> = rememberSaveable { mutableStateOf("") },
    /** Opens a search result (preserving its in-page anchor); defaults to opening its route. */
    onOpenSearchResult: (SearchResult) -> Unit = { onOpen(it.route) },
) {
    val importCard = importCardOf(state.dictionaryImport, state.schemeImport)
    // Taller lines need room under the last row: at a larger system font the row's second line
    // would otherwise end flush against the navigation bar, which cuts it when the list is at its end.
    val fontScale = LocalDensity.current.fontScale
    val bottomPadding = 16.dp + 16.dp * (fontScale - 1f).coerceIn(0f, 1f)
    val activeSongyanPinyinSource =
        state.sources
            .firstOrNull { it.inUse }
            ?.takeIf { SongyanPinyinScheme.isSongyanPinyin(it.schemes.map { s -> s.id }) }
    val outdatedSongyanPinyinSource =
        if (state.preferencesLoaded &&
            state.sourcesLoaded &&
            state.schemeImportAvailable &&
            importCard == null &&
            state.dismissedSongyanPinyinUpdateVersion != SongyanPinyinScheme.LATEST_PACKAGE_VERSION
        ) {
            val candidate =
                activeSongyanPinyinSource
                    ?: state.sources.firstOrNull {
                        it.usable && SongyanPinyinScheme.isSongyanPinyin(it.schemes.map { s -> s.id })
                    }
            candidate?.takeIf { SongyanPinyinScheme.isUpdateAvailable(it.packageVersion) }
        } else {
            null
        }
    val activeIsSongyanPinyin = activeSongyanPinyinSource != null
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val searchIndex = remember(context) { SettingsSearch.resolve(context) }
    val songyanSearchIndex = remember(context) { SettingsSearch.resolveSongyanPinyin(context) }
    val glideSearchTitle = stringResource(R.string.options_glide_typing_title)
    val glideSearchSection = stringResource(R.string.row_options_title)
    val glideSearchKeywords =
        stringResource(R.string.options_glide_typing_body) + " " + stringResource(R.string.search_keywords_glide)
    var query by queryState
    var searchFocused by remember { mutableStateOf(false) }
    // Pressing Back while searching exits search rather than closing the whole settings app.
    BackHandler(enabled = query.isNotBlank() || searchFocused) {
        query = ""
        focusManager.clearFocus()
    }
    val found =
        remember(
            query,
            searchIndex,
            songyanSearchIndex,
            activeSongyanPinyinSource,
            glideSearchTitle,
            glideSearchSection,
            glideSearchKeywords,
        ) {
            val effectiveIndex =
                SettingsSearch.indexForActiveScheme(
                    baseResults = searchIndex,
                    songyanPinyinRoute =
                        activeSongyanPinyinSource?.let { SettingsRoutes.songyanPinyin(it.id) },
                    songyanPinyinResults = songyanSearchIndex,
                    extraSongyanResults =
                        listOf(
                            SearchResult(
                                route = SettingsRoutes.OPTIONS,
                                title = glideSearchTitle,
                                section = glideSearchSection,
                                keywords = glideSearchKeywords,
                                anchor = "glide_typing",
                            ),
                        ),
                )
            SettingsSearch.filter(effectiveIndex, query)
        }
    SettingsScaffold(
        title = stringResource(R.string.app_name_settings),
        onBack = null,
    ) { innerPadding ->
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            contentPadding = PaddingValues(bottom = bottomPadding),
        ) {
            item(key = "search") {
                SettingsSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    onFocusChanged = { searchFocused = it },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (query.isNotBlank()) {
                if (found.isEmpty()) {
                    item(key = "search_empty") {
                        StateMessage(
                            title = stringResource(R.string.search_empty_title),
                            body = stringResource(R.string.search_empty_body),
                            icon = Icons.Outlined.Search,
                        )
                    }
                } else {
                    items(found.size, key = { "result_" + it }) { index ->
                        val result = found[index]
                        SettingsRow(
                            title = result.title,
                            subtitle = result.section,
                            onClick = { onOpenSearchResult(result) },
                        )
                    }
                }
                return@LazyColumn
            }
            if (outdatedSongyanPinyinSource != null) {
                item(key = "songyan_pinyin_update_card") {
                    val currentVersion = outdatedSongyanPinyinSource.packageVersion
                    val targetVersion = SongyanPinyinScheme.LATEST_PACKAGE_VERSION
                    StatusCard(
                        headline = stringResource(R.string.home_songyan_pinyin_update_title),
                        body =
                            if (currentVersion != null) {
                                stringResource(
                                    R.string.home_songyan_pinyin_update_body,
                                    currentVersion,
                                    targetVersion,
                                )
                            } else {
                                stringResource(
                                    R.string.home_songyan_pinyin_update_body_unknown_current,
                                    targetVersion,
                                )
                            },
                        actionLabel = stringResource(R.string.home_songyan_pinyin_update_action),
                        onAction = { onUpdateSongyanPinyin(outdatedSongyanPinyinSource) },
                        secondaryActionLabel = stringResource(R.string.home_songyan_pinyin_update_dismiss),
                        onSecondaryAction = { onDismissSongyanPinyinUpdate(targetVersion) },
                        icon = Icons.Outlined.Sync,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            if (importCard != null) {
                // An import keeps running when the user leaves its page, so its progress and its
                // failure are shown here too, where they cannot be missed.
                item(key = "import_card") {
                    ImportStatusCard(
                        card = importCard,
                        onCancel = { onCancelImport(importCard.kind) },
                        onRetry = { onRetryImport(importCard.kind) },
                        onDismiss = {
                            if (importCard.kind == ImportKind.DICTIONARY) {
                                onDismissDictionaryImport()
                            } else {
                                onDismissSchemeImport()
                            }
                        },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        onAnswerOffer = onAnswerSchemeLearning,
                    )
                }
            }
            val voiceDownload = state.voiceModelDownload
            if (voiceDownload is VoiceModelDownloadState.Running || voiceDownload is VoiceModelDownloadState.Failed) {
                // Deterministic order: dictionary/scheme import card first, voice download card next
                // with compact spacing when both are visible.
                item(key = "voice_download_card") {
                    VoiceModelDownloadCard(
                        state = voiceDownload,
                        onCancel = onCancelVoiceDownload,
                        onRetry = onRetryVoiceDownload,
                        onDismiss = onDismissVoiceDownload,
                        modifier =
                            Modifier.padding(
                                start = 16.dp,
                                end = 16.dp,
                                top = if (importCard != null) 0.dp else 8.dp,
                                bottom = 8.dp,
                            ),
                    )
                }
            }
            item(key = "grammar_model_card") {
                ImportedModelsCard(
                    state.schemeImport,
                    grammarModel,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            item {
                HomeStatus(
                    state = state,
                    onOpenOnboarding = { onOpen(SettingsRoutes.ONBOARDING) },
                    onRetryImeStatus = onRetryImeStatus,
                )
            }

            item { SectionHeader(stringResource(R.string.section_keyboard)) }
            item {
                Column {
                    SettingsRow(
                        title = stringResource(R.string.row_keyboards_title),
                        subtitle = keyboardSummary(state),
                        icon = Icons.Outlined.Keyboard,
                        onClick = { onOpen(SettingsRoutes.KEYBOARDS) },
                        selected = selectedRoute == SettingsRoutes.KEYBOARDS,
                    )
                    SettingsRow(
                        title = stringResource(R.string.row_appearance_title),
                        subtitle = stringResource(R.string.row_appearance_subtitle),
                        icon = Icons.Outlined.Palette,
                        onClick = { onOpen(SettingsRoutes.APPEARANCE) },
                        selected = selectedRoute == SettingsRoutes.APPEARANCE,
                    )
                    SettingsRow(
                        title = stringResource(R.string.row_options_title),
                        subtitle = stringResource(R.string.row_options_subtitle),
                        icon = Icons.Outlined.Settings,
                        onClick = { onOpen(SettingsRoutes.OPTIONS) },
                        selected = selectedRoute == SettingsRoutes.OPTIONS,
                    )
                    SettingsRow(
                        title = stringResource(R.string.voice_title),
                        subtitle = stringResource(R.string.voice_home_subtitle),
                        icon = Icons.Outlined.Mic,
                        onClick = { onOpen(SettingsRoutes.VOICE_INPUT) },
                        selected = selectedRoute == SettingsRoutes.VOICE_INPUT,
                    )
                    if (activeSongyanPinyinSource != null) {
                        val route = SettingsRoutes.songyanPinyin(activeSongyanPinyinSource.id)
                        SettingsRow(
                            title = stringResource(R.string.songyan_pinyin_title),
                            subtitle = stringResource(R.string.songyan_pinyin_entry_subtitle),
                            icon = Icons.Outlined.Tune,
                            onClick = { onOpen(route) },
                            selected = selectedRoute == SettingsRoutes.SONGYAN_PINYIN,
                        )
                    }
                    SettingsRow(
                        title = stringResource(R.string.row_tryout_title),
                        subtitle = stringResource(R.string.row_tryout_subtitle),
                        icon = Icons.Outlined.TextFields,
                        onClick = { onOpen(SettingsRoutes.TRY_OUT) },
                        selected = selectedRoute == SettingsRoutes.TRY_OUT,
                    )
                }
            }

            item { SectionHeader(stringResource(R.string.section_content)) }
            item {
                Column {
                    SettingsRow(
                        title = stringResource(R.string.row_schemes_title),
                        subtitle = schemesSummary(state),
                        icon = Icons.Outlined.Book,
                        onClick = { onOpen(SettingsRoutes.SCHEMES) },
                        selected = selectedRoute == SettingsRoutes.SCHEMES,
                    )
                    SettingsRow(
                        title = stringResource(R.string.row_dictionaries_title),
                        subtitle = stringResource(R.string.row_dictionaries_subtitle),
                        icon = Icons.AutoMirrored.Outlined.LibraryBooks,
                        onClick = { onOpen(SettingsRoutes.DICTIONARIES) },
                        selected = selectedRoute == SettingsRoutes.DICTIONARIES,
                    )
                    if (!activeIsSongyanPinyin) {
                        SettingsRow(
                            title = stringResource(R.string.row_models_title),
                            subtitle = stringResource(R.string.row_models_subtitle),
                            icon = Icons.Outlined.Memory,
                            onClick = { onOpen(SettingsRoutes.MODELS) },
                            selected = selectedRoute == SettingsRoutes.MODELS,
                        )
                    }
                    SettingsRow(
                        title = stringResource(R.string.row_quick_content_title),
                        subtitle = stringResource(R.string.row_quick_content_subtitle),
                        icon = Icons.Outlined.Widgets,
                        onClick = { onOpen(SettingsRoutes.quickContent()) },
                        selected = selectedRoute == SettingsRoutes.QUICK_CONTENT,
                    )
                    SettingsRow(
                        title = stringResource(R.string.row_scripts_title),
                        subtitle = stringResource(R.string.row_scripts_subtitle),
                        icon = Icons.Outlined.Code,
                        onClick = { onOpen(SettingsRoutes.SCRIPTS) },
                        selected = selectedRoute == SettingsRoutes.SCRIPTS,
                    )
                    SettingsRow(
                        title = stringResource(R.string.row_extensions_title),
                        subtitle = stringResource(R.string.row_extensions_subtitle),
                        icon = Icons.Outlined.Extension,
                        onClick = { onOpen(SettingsRoutes.EXTENSIONS) },
                        selected = selectedRoute == SettingsRoutes.EXTENSIONS,
                    )
                    SettingsRow(
                        title = stringResource(R.string.row_learning_title),
                        subtitle = stringResource(R.string.row_learning_subtitle),
                        icon = Icons.Outlined.Backup,
                        onClick = { onOpen(SettingsRoutes.LEARNING) },
                        selected = selectedRoute == SettingsRoutes.LEARNING,
                    )
                }
            }

            item { SectionHeader(stringResource(R.string.section_other)) }
            item {
                Column {
                    SettingsRow(
                        title = stringResource(R.string.row_onboarding_title),
                        subtitle = stringResource(R.string.row_onboarding_subtitle),
                        icon = Icons.Outlined.TaskAlt,
                        onClick = { onOpen(SettingsRoutes.ONBOARDING) },
                        selected = selectedRoute == SettingsRoutes.ONBOARDING,
                    )
                    SettingsRow(
                        title = stringResource(R.string.row_about_title),
                        subtitle = stringResource(R.string.row_about_subtitle),
                        icon = Icons.Outlined.Info,
                        onClick = { onOpen(SettingsRoutes.ABOUT) },
                        selected = selectedRoute == SettingsRoutes.ABOUT,
                    )
                }
            }
        }
    }
}

/** The search field on top of the settings list: a rounded field with a clear button, as in system settings. */
@Composable
private fun SettingsSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        shape = CircleShape,
        placeholder = { Text(stringResource(R.string.search_placeholder)) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.search_clear))
                }
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = modifier.fillMaxWidth().onFocusChanged { onFocusChanged(it.isFocused) },
    )
}

@Composable
private fun HomeStatus(
    state: SettingsUiState,
    onOpenOnboarding: () -> Unit,
    onRetryImeStatus: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            state.ime.readFailed ->
                StatusCard(
                    headline = stringResource(R.string.home_ime_read_failed),
                    body = stringResource(R.string.onboarding_read_failed_body),
                    actionLabel = stringResource(R.string.home_retry),
                    onAction = onRetryImeStatus,
                    icon = Icons.Outlined.ErrorOutline,
                )

            // Until the installed schemes are read, an empty list means "not read yet", not "nothing
            // installed": a cold start would otherwise flash the download card and an unready engine.
            !state.sourcesLoaded -> Unit

            !state.progress.schemeDone ->
                StatusCard(
                    headline = stringResource(R.string.onboarding_step_download_title),
                    body = stringResource(R.string.onboarding_step_download_body),
                    actionLabel = stringResource(R.string.onboarding_step_download_title),
                    onAction = onOpenOnboarding,
                    icon = Icons.Outlined.Info,
                )

            !state.ime.enabled ->
                StatusCard(
                    headline = stringResource(R.string.home_enable_title),
                    body = stringResource(R.string.home_enable_body),
                    actionLabel = stringResource(R.string.home_enable_action),
                    onAction = onOpenOnboarding,
                    icon = Icons.Outlined.WarningAmber,
                )

            !state.ime.selected ->
                StatusCard(
                    headline = stringResource(R.string.home_select_title),
                    body = stringResource(R.string.home_select_body),
                    actionLabel = stringResource(R.string.home_select_action),
                    onAction = onOpenOnboarding,
                    icon = Icons.Outlined.WarningAmber,
                )
        }

        if (!state.sourcesLoaded) return@Column
        when (val engine = state.engine) {
            // "Ready" is only said when nothing above asks the user to act; next to a card that says
            // the keyboard is not set up it would contradict it.
            EngineStatus.Ready ->
                if (readyToType(state)) {
                    StatusLine(
                        text = stringResource(R.string.home_engine_ready),
                        icon = Icons.Outlined.CheckCircle,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }

            EngineStatus.Unknown -> StatusLine(stringResource(R.string.home_engine_unknown), Icons.Outlined.Info)

            EngineStatus.Failed ->
                StatusLine(
                    text = stringResource(R.string.home_engine_failed),
                    icon = Icons.Outlined.ErrorOutline,
                    tint = MaterialTheme.colorScheme.error,
                )

            is EngineStatus.Preparing -> {
                // A percentage is only shown when one was reported; otherwise the bar is indeterminate
                // instead of sitting at a made-up 0%.
                StatusLine(
                    text =
                        if (engine.hasProgress) {
                            stringResource(R.string.home_engine_preparing, engine.displayPercent)
                        } else {
                            stringResource(R.string.home_engine_preparing_unknown)
                        },
                    icon = Icons.Outlined.Sync,
                )
                PreparingIndicator(percent = engine.displayPercent.takeIf { engine.hasProgress })
            }
        }
    }
}

@Composable
private fun schemesSummary(state: SettingsUiState): String? {
    if (!state.sourcesLoaded) return null
    val count = state.schemes.size
    if (count == 0) return stringResource(R.string.home_summary_schemes_none)
    val inUse = state.inUseScheme?.name
    return if (inUse.isNullOrEmpty()) {
        stringResource(R.string.home_summary_schemes, count)
    } else {
        stringResource(R.string.home_summary_schemes_in_use, count, inUse)
    }
}

/**
 * The current combination built from what the keyboard will actually read: the scheme the engine
 * selects and the layout preference. The app-supplied [AppKeyboardInfo] is not used here because
 * its input-method label cannot follow a scheme switch.
 */
@Composable
private fun keyboardSummary(state: SettingsUiState): String? {
    if (!state.sourcesLoaded) return null
    val layoutName = state.mainLayout?.displayName?.text() ?: stringResource(state.currentLayout.nameRes)
    val schemeName = state.inUseScheme?.name.orEmpty()
    val combination = listOfNotNull(schemeName.takeIf { it.isNotEmpty() }, layoutName).joinToString(" · ")
    return stringResource(R.string.home_summary_keyboard, combination)
}

/** There is something to type with, and the keyboard is enabled, current and prepared. */
internal fun readyToType(state: SettingsUiState): Boolean =
    state.progress.schemeDone &&
        !state.ime.readFailed &&
        state.ime.enabled &&
        state.ime.selected &&
        state.engine == EngineStatus.Ready
