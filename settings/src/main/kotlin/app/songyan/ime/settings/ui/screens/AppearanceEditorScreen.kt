package app.songyan.ime.settings.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.songyan.ime.appearance.KeyboardPalette
import app.songyan.ime.appearance.SkinColor
import app.songyan.ime.appearance.SkinDefinition
import app.songyan.ime.settings.R
import app.songyan.ime.settings.ui.AppearanceEditorViewModel
import app.songyan.ime.settings.ui.EditorNavigationGuard
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsScaffold
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import android.graphics.Color as AndroidColor

private const val MAX_GRADIENT_STOPS = 4

/**
 * Native in-app editor for the active appearance's [SkinDefinition]: edits colours, background
 * fill, keycap shape, spacing and typography for both light and dark variants with a live preview,
 * saving through [AppearanceEditorViewModel.save] (built-in themes duplicate into a user copy).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceEditorScreen(
    onBack: () -> Unit,
    viewModel: AppearanceEditorViewModel = viewModel(factory = AppearanceEditorViewModel.Factory()),
) {
    val state by viewModel.sourceState.collectAsStateWithLifecycle()
    val editorState by viewModel.uiState.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val applyFailed = stringResource(R.string.appearance_apply_failed)
    val imageFailed = stringResource(R.string.appearance_editor_image_failed)
    val copySuffix = stringResource(R.string.appearance_copy_suffix)

    LaunchedEffect(Unit) { viewModel.refresh() }
    LaunchedEffect(failure) {
        if (failure != null) {
            snackbar.showSnackbar(applyFailed)
            viewModel.consumeFailure()
        }
    }
    LaunchedEffect(editorState.saved) {
        if (editorState.saved) {
            viewModel.consumeSaved()
            onBack()
        }
    }

    val localizedBaseName = state.inUse?.let { appearanceName(it) } ?: state.inUseName
    val initialName =
        remember(state.inUseId, localizedBaseName, state.inUse?.builtIn, copySuffix) {
            if (state.inUse?.builtIn == true) localizedBaseName + copySuffix else localizedBaseName
        }
    LaunchedEffect(state.inUseId, state.available, initialName, state.skin) {
        viewModel.initializeIfNeeded(
            themeId = state.inUseId,
            available = state.available,
            baselineName = initialName,
            baselineSkin = state.skin,
        )
    }

    val draftName = editorState.draftName
    val draftSkin = editorState.draftSkin
    val hasChanges = editorState.hasChanges
    val saving = editorState.saving
    val systemDark = isSystemInDarkTheme()
    var editingDark by rememberSaveable { mutableStateOf(systemDark) }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var editingColorKey by rememberSaveable { mutableStateOf<String?>(null) }
    var editingGradientStop by rememberSaveable { mutableStateOf<Int?>(null) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }

    EditorNavigationGuard(hasChanges = hasChanges, onDiscard = viewModel::discard, saving = saving)
    val requestBack: () -> Unit = {
        if (!saving) {
            if (hasChanges) confirmDiscard = true else onBack()
        }
    }
    BackHandler(enabled = hasChanges || saving, onBack = requestBack)

    val previewPalette = remember(draftSkin, editingDark) { KeyboardPalette.of(draftSkin, dark = editingDark) }
    val variant = if (editingDark) draftSkin.variants.dark else draftSkin.variants.light
    val resolvedColors = remember(draftSkin, editingDark) { draftSkin.resolvedColors(dark = editingDark) }

    fun updateVariant(transform: (SkinDefinition.Variant) -> SkinDefinition.Variant) {
        viewModel.updateVariant(editingDark, transform)
    }

    fun updateColor(
        key: String,
        hex: String,
    ) {
        viewModel.updateColor(editingDark, key, hex)
    }

    val imagePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            scope.launch {
                val dataUrl = AppearanceImageEncoder.encodeUri(context, uri)
                if (dataUrl != null) {
                    updateVariant { v ->
                        val align = v.background?.align ?: "center"
                        v.copy(background = SkinDefinition.Background(type = "image", image = dataUrl, align = align))
                    }
                } else {
                    snackbar.showSnackbar(imageFailed)
                }
            }
        }

    SettingsScaffold(
        title = stringResource(R.string.appearance_editor_title),
        onBack = requestBack,
        snackbarHost = { SnackbarHost(snackbar) },
        actions = {
            if (hasChanges) {
                TextButton(
                    onClick = { confirmReset = true },
                    enabled = !saving,
                ) {
                    Text(stringResource(R.string.appearance_editor_reset))
                }
            }
            TextButton(
                onClick = viewModel::save,
                enabled = !saving,
            ) {
                Text(stringResource(R.string.layout_editor_save))
            }
        },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding),
        ) {
            Surface(tonalElevation = 1.dp) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    AppearanceKeyboardPreviewCard(
                        palette = previewPalette,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = !editingDark,
                            onClick = { editingDark = false },
                            label = { Text(stringResource(R.string.appearance_theme_light)) },
                        )
                        FilterChip(
                            selected = editingDark,
                            onClick = { editingDark = true },
                            label = { Text(stringResource(R.string.appearance_theme_dark)) },
                        )
                    }
                    val tabTitles =
                        listOf(
                            stringResource(R.string.appearance_editor_tab_colors),
                            stringResource(R.string.appearance_editor_tab_keycap),
                            stringResource(R.string.appearance_editor_tab_type),
                        )
                    PrimaryTabRow(selectedTabIndex = selectedTab) {
                        tabTitles.forEachIndexed { index, label ->
                            Tab(
                                selected = selectedTab == index,
                                onClick = { selectedTab = index },
                                text = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
            }

            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 24.dp),
            ) {
                when (selectedTab) {
                    0 -> {
                        OutlinedTextField(
                            value = draftName,
                            onValueChange = viewModel::updateName,
                            label = { Text(stringResource(R.string.appearance_editor_name)) },
                            singleLine = true,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                        )

                        SectionHeader(stringResource(R.string.appearance_editor_section_background))
                        val currentBg = variant?.background
                        val isGradient = currentBg?.type == "linearGradient"
                        val isImage = currentBg?.type == "image"
                        val panelHex = resolvedColors["panel"]?.toHexString() ?: "#ECEFEA"
                        val accentHex = resolvedColors["accent"]?.toHexString() ?: "#2A593F"
                        FlowRow(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = !isGradient && !isImage,
                                onClick = {
                                    updateVariant { v ->
                                        v.copy(background = SkinDefinition.Background(type = "solid", color = panelHex))
                                    }
                                },
                                label = { Text(stringResource(R.string.appearance_editor_bg_solid)) },
                            )
                            FilterChip(
                                selected = isGradient,
                                onClick = {
                                    val stops = gradientStopsOf(currentBg, panelHex, accentHex)
                                    updateVariant { v ->
                                        v.copy(
                                            background =
                                                SkinDefinition.Background(
                                                    type = "linearGradient",
                                                    colors = stops,
                                                    direction = currentBg?.direction ?: "vertical",
                                                ),
                                        )
                                    }
                                },
                                label = { Text(stringResource(R.string.appearance_editor_bg_gradient)) },
                            )
                            FilterChip(
                                selected = isImage,
                                onClick = { imagePicker.launch(arrayOf("image/*")) },
                                label = { Text(stringResource(R.string.appearance_editor_bg_image)) },
                            )
                        }
                        if (isImage) {
                            val align = currentBg.align ?: "center"
                            FlowRow(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                listOf(
                                    "top" to R.string.appearance_editor_align_top,
                                    "center" to R.string.appearance_editor_align_center,
                                    "bottom" to R.string.appearance_editor_align_bottom,
                                ).forEach { (value, labelRes) ->
                                    FilterChip(
                                        selected = align == value,
                                        onClick = {
                                            updateVariant { v ->
                                                v.copy(
                                                    background =
                                                        SkinDefinition.Background(
                                                            type = "image",
                                                            image = currentBg.image,
                                                            align = value,
                                                        ),
                                                )
                                            }
                                        },
                                        label = { Text(stringResource(labelRes)) },
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = { imagePicker.launch(arrayOf("image/*")) },
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    stringResource(
                                        if (currentBg.image != null) {
                                            R.string.appearance_editor_replace_image
                                        } else {
                                            R.string.appearance_editor_pick_image
                                        },
                                    ),
                                )
                            }
                        }
                        if (isGradient) {
                            val stops = gradientStopsOf(currentBg, panelHex, accentHex)
                            val direction = currentBg.direction ?: "vertical"
                            FlowRow(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                listOf(
                                    "vertical" to R.string.appearance_editor_bg_dir_vertical,
                                    "horizontal" to R.string.appearance_editor_bg_dir_horizontal,
                                    "diagonal" to R.string.appearance_editor_bg_dir_diagonal,
                                ).forEach { (dir, labelRes) ->
                                    FilterChip(
                                        selected = direction == dir,
                                        onClick = {
                                            updateVariant { v ->
                                                v.copy(
                                                    background =
                                                        SkinDefinition.Background(
                                                            type = "linearGradient",
                                                            colors = stops,
                                                            direction = dir,
                                                        ),
                                                )
                                            }
                                        },
                                        label = { Text(stringResource(labelRes)) },
                                    )
                                }
                            }
                            stops.forEachIndexed { index, stopHex ->
                                val parsed = SkinColor.fromHex(stopHex)?.toArgb() ?: 0xFF888888.toInt()
                                ColorRoleRow(
                                    title = stringResource(R.string.appearance_editor_bg_stop, index + 1),
                                    hex = stopHex,
                                    argb = parsed,
                                    onClick = { editingGradientStop = index },
                                    onRemove =
                                        if (stops.size > 2) {
                                            {
                                                val nextStops = stops.toMutableList().apply { removeAt(index) }
                                                updateVariant { v ->
                                                    v.copy(
                                                        background =
                                                            SkinDefinition.Background(
                                                                type = "linearGradient",
                                                                colors = nextStops,
                                                                direction = direction,
                                                            ),
                                                    )
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                    removeDescription =
                                        stringResource(
                                            R.string.appearance_editor_remove_stop,
                                            index + 1,
                                        ),
                                )
                            }
                            if (stops.size < MAX_GRADIENT_STOPS) {
                                OutlinedButton(
                                    onClick = {
                                        val nextStops = stops + stops.last()
                                        updateVariant { v ->
                                            v.copy(
                                                background =
                                                    SkinDefinition.Background(
                                                        type = "linearGradient",
                                                        colors = nextStops,
                                                        direction = direction,
                                                    ),
                                            )
                                        }
                                    },
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                ) {
                                    Text(stringResource(R.string.appearance_editor_add_stop))
                                }
                            }
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        COLOR_GROUPS.forEach { (groupRes, keys) ->
                            SectionHeader(stringResource(groupRes))
                            keys.forEach { key ->
                                val color = resolvedColors[key]
                                val hex = variant?.colors?.get(key) ?: color?.toHexString() ?: "#888888"
                                ColorRoleRow(
                                    title = colorRoleLabel(key),
                                    hex = hex,
                                    argb = color?.toArgb() ?: 0xFF888888.toInt(),
                                    onClick = { editingColorKey = key },
                                )
                            }
                        }
                    }

                    1 -> {
                        SectionHeader(stringResource(R.string.appearance_editor_section_keycap))
                        EditorSliderRow(
                            title = stringResource(R.string.appearance_editor_corner_radius),
                            value =
                                draftSkin.keycap.cornerRadius
                                    .toFloat()
                                    .coerceIn(0f, 16f),
                            range = 0f..16f,
                            unit = "dp",
                            stepDecimals = 0,
                            onValueChange = { value ->
                                viewModel.updateSkin { skin ->
                                    skin.copy(
                                        keycap = skin.keycap.copy(cornerRadius = value.roundToInt().toDouble()),
                                    )
                                }
                            },
                        )
                        EditorSliderRow(
                            title = stringResource(R.string.appearance_editor_border_width),
                            value =
                                draftSkin.keycap.borderWidth
                                    .toFloat()
                                    .coerceIn(0f, 2f),
                            range = 0f..2f,
                            unit = "dp",
                            stepDecimals = 1,
                            onValueChange = { value ->
                                val rounded = (value * 2f).roundToInt() / 2.0
                                viewModel.updateSkin { skin ->
                                    skin.copy(keycap = skin.keycap.copy(borderWidth = rounded))
                                }
                            },
                        )
                        FlowRow(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                "none" to R.string.appearance_editor_shadow_none,
                                "subtle" to R.string.appearance_editor_shadow_subtle,
                            ).forEach { (shadow, labelRes) ->
                                FilterChip(
                                    selected = draftSkin.keycap.shadow == shadow,
                                    onClick = {
                                        viewModel.updateSkin { skin ->
                                            skin.copy(keycap = skin.keycap.copy(shadow = shadow))
                                        }
                                    },
                                    label = { Text(stringResource(labelRes)) },
                                )
                            }
                        }
                    }

                    else -> {
                        SectionHeader(stringResource(R.string.appearance_editor_section_spacing_type))
                        EditorSliderRow(
                            title = stringResource(R.string.appearance_editor_inset_x),
                            value =
                                draftSkin.spacing.visualInsetX
                                    .toFloat()
                                    .coerceIn(0f, 6f),
                            range = 0f..6f,
                            unit = "dp",
                            stepDecimals = 1,
                            onValueChange = { value ->
                                val rounded = (value * 2f).roundToInt() / 2.0
                                viewModel.updateSkin { skin ->
                                    skin.copy(spacing = skin.spacing.copy(visualInsetX = rounded))
                                }
                            },
                        )
                        EditorSliderRow(
                            title = stringResource(R.string.appearance_editor_inset_y),
                            value =
                                draftSkin.spacing.visualInsetY
                                    .toFloat()
                                    .coerceIn(0f, 6f),
                            range = 0f..6f,
                            unit = "dp",
                            stepDecimals = 1,
                            onValueChange = { value ->
                                val rounded = (value * 2f).roundToInt() / 2.0
                                viewModel.updateSkin { skin ->
                                    skin.copy(spacing = skin.spacing.copy(visualInsetY = rounded))
                                }
                            },
                        )
                        EditorSliderRow(
                            title = stringResource(R.string.appearance_editor_key_size),
                            value =
                                draftSkin.typography.keySize
                                    .toFloat()
                                    .coerceIn(16f, 28f),
                            range = 16f..28f,
                            unit = "sp",
                            stepDecimals = 0,
                            onValueChange = { value ->
                                viewModel.updateSkin { skin ->
                                    skin.copy(
                                        typography = skin.typography.copy(keySize = value.roundToInt().toDouble()),
                                    )
                                }
                            },
                        )
                        EditorSliderRow(
                            title = stringResource(R.string.appearance_editor_candidate_size),
                            value =
                                draftSkin.typography.candidateSize
                                    .toFloat()
                                    .coerceIn(16f, 30f),
                            range = 16f..30f,
                            unit = "sp",
                            stepDecimals = 0,
                            onValueChange = { value ->
                                viewModel.updateSkin { skin ->
                                    skin.copy(
                                        typography =
                                            skin.typography.copy(
                                                candidateSize = value.roundToInt().toDouble(),
                                            ),
                                    )
                                }
                            },
                        )
                        FlowRow(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                "regular" to R.string.appearance_editor_weight_regular,
                                "medium" to R.string.appearance_editor_weight_medium,
                                "semibold" to R.string.appearance_editor_weight_semibold,
                            ).forEach { (weight, labelRes) ->
                                FilterChip(
                                    selected = draftSkin.typography.weight == weight,
                                    onClick = {
                                        viewModel.updateSkin { skin ->
                                            skin.copy(typography = skin.typography.copy(weight = weight))
                                        }
                                    },
                                    label = { Text(stringResource(labelRes)) },
                                )
                            }
                        }
                        SectionHeader(stringResource(R.string.appearance_editor_font_family))
                        FlowRow(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                "system" to R.string.appearance_editor_family_system,
                                "rounded" to R.string.appearance_editor_family_rounded,
                                "serif" to R.string.appearance_editor_family_serif,
                                "monospaced" to R.string.appearance_editor_family_mono,
                            ).forEach { (family, labelRes) ->
                                FilterChip(
                                    selected = draftSkin.typography.family == family,
                                    onClick = {
                                        viewModel.updateSkin { skin ->
                                            skin.copy(typography = skin.typography.copy(family = family))
                                        }
                                    },
                                    label = { Text(stringResource(labelRes)) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.appearance_editor_discard_title)) },
            text = { Text(stringResource(R.string.appearance_editor_discard_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDiscard = false
                        viewModel.discard()
                        onBack()
                    },
                    enabled = !saving,
                ) {
                    Text(stringResource(R.string.appearance_editor_discard_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) {
                    Text(stringResource(R.string.appearance_editor_keep_editing))
                }
            },
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.appearance_editor_reset_title)) },
            text = { Text(stringResource(R.string.appearance_editor_reset_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmReset = false
                        viewModel.reset()
                    },
                    enabled = !saving,
                ) {
                    Text(stringResource(R.string.appearance_editor_reset_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    editingColorKey?.let { key ->
        val currentHex = variant?.colors?.get(key) ?: resolvedColors[key]?.toHexString() ?: "#FFFFFF"
        ColorPickerDialog(
            title = colorRoleLabel(key),
            initialHex = currentHex,
            onDismiss = { editingColorKey = null },
            onConfirm = { hex ->
                updateColor(key, hex)
                editingColorKey = null
            },
        )
    }

    editingGradientStop?.let { stopIndex ->
        val currentBg = variant?.background
        val stops = gradientStopsOf(currentBg, "#ECEFEA", "#2A593F")
        val initialHex = stops.getOrElse(stopIndex) { "#ECEFEA" }
        ColorPickerDialog(
            title = stringResource(R.string.appearance_editor_bg_stop, stopIndex + 1),
            initialHex = initialHex,
            onDismiss = { editingGradientStop = null },
            onConfirm = { hex ->
                val updatedStops = stops.toMutableList()
                if (stopIndex in updatedStops.indices) updatedStops[stopIndex] = hex
                updateVariant { v ->
                    v.copy(
                        background =
                            SkinDefinition.Background(
                                type = "linearGradient",
                                colors = updatedStops,
                                direction = currentBg?.direction ?: "vertical",
                            ),
                    )
                }
                editingGradientStop = null
            },
        )
    }
}

private fun gradientStopsOf(
    background: SkinDefinition.Background?,
    fallbackStart: String,
    fallbackEnd: String,
): List<String> =
    background?.colors?.takeIf { it.size >= 2 }
        ?: listOfNotNull(background?.from, background?.to).takeIf { it.size >= 2 }
        ?: listOf(fallbackStart, fallbackEnd)

@Composable
private fun ColorRoleRow(
    title: String,
    hex: String,
    argb: Int,
    onClick: () -> Unit,
    onRemove: (() -> Unit)? = null,
    removeDescription: String? = null,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(hex.uppercase()) },
        trailingContent = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .checkerboard()
                            .background(Color(argb))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                )
                if (onRemove != null) {
                    IconButton(onClick = onRemove) {
                        Icon(Icons.Default.Close, contentDescription = removeDescription)
                    }
                }
            }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun EditorSliderRow(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    unit: String,
    stepDecimals: Int,
    onValueChange: (Float) -> Unit,
) {
    var position by remember(value) { mutableFloatStateOf(value) }
    val display =
        if (stepDecimals == 0) {
            "${position.roundToInt()} $unit"
        } else {
            val rounded = (position * 2f).roundToInt() / 2f
            "$rounded $unit"
        }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = display,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = position,
            onValueChange = {
                position = it
                onValueChange(it)
            },
            valueRange = range,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorPickerDialog(
    title: String,
    initialHex: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val initialArgb = remember(initialHex) { SkinColor.fromHex(initialHex)?.toArgb() ?: 0xFF888888.toInt() }
    val initialHsv =
        remember(initialArgb) {
            FloatArray(3).also { AndroidColor.colorToHSV(initialArgb, it) }
        }
    var hue by remember(initialHex) { mutableFloatStateOf(initialHsv[0]) }
    var sat by remember(initialHex) { mutableFloatStateOf(initialHsv[1]) }
    var value by remember(initialHex) { mutableFloatStateOf(initialHsv[2]) }
    var alpha by remember(initialHex) { mutableFloatStateOf(AndroidColor.alpha(initialArgb) / 255f) }
    var text by remember(initialHex) { mutableStateOf(initialHex.uppercase()) }

    fun syncTextFromHsv() {
        val a = (alpha * 255f).roundToInt().coerceIn(0, 255)
        val rgb = AndroidColor.HSVToColor(a, floatArrayOf(hue, sat, value))
        val r = AndroidColor.red(rgb)
        val g = AndroidColor.green(rgb)
        val b = AndroidColor.blue(rgb)
        text =
            if (a == 255) {
                "#%02X%02X%02X".format(r, g, b)
            } else {
                "#%02X%02X%02X%02X".format(r, g, b, a)
            }
    }

    fun applyArgb(argb: Int) {
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV(argb, hsv)
        hue = hsv[0]
        sat = hsv[1]
        value = hsv[2]
        alpha = AndroidColor.alpha(argb) / 255f
    }

    val normalized = remember(text) { normalizeHexInput(text) }
    val parsed = remember(normalized) { normalized?.let { SkinColor.fromHex(it) } }
    val previewArgb =
        parsed?.toArgb() ?: AndroidColor.HSVToColor((alpha * 255f).roundToInt(), floatArrayOf(hue, sat, value))

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Split before/after bar: tap the left half to revert to the original color.
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .checkerboard()
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp)),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .background(Color(initialArgb))
                                .clickable {
                                    text = initialHex.uppercase()
                                    applyArgb(initialArgb)
                                },
                    )
                    Box(
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .background(Color(previewArgb)),
                    )
                }
                val satStartArgb = AndroidColor.HSVToColor(floatArrayOf(hue, 0f, value))
                val satEndArgb = AndroidColor.HSVToColor(floatArrayOf(hue, 1f, value))
                val valEndArgb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, 1f))
                val solidCurrentArgb = AndroidColor.HSVToColor(255, floatArrayOf(hue, sat, value))
                ColorChannelSlider(
                    label = stringResource(R.string.appearance_color_hue),
                    value = hue,
                    range = 0f..360f,
                    display = "${hue.roundToInt()}°",
                    barBrush = HUE_SPECTRUM_BRUSH,
                    onChange = {
                        hue = it
                        syncTextFromHsv()
                    },
                )
                ColorChannelSlider(
                    label = stringResource(R.string.appearance_color_saturation),
                    value = sat,
                    range = 0f..1f,
                    display = "${(sat * 100f).roundToInt()}%",
                    barBrush = Brush.horizontalGradient(listOf(Color(satStartArgb), Color(satEndArgb))),
                    onChange = {
                        sat = it
                        syncTextFromHsv()
                    },
                )
                ColorChannelSlider(
                    label = stringResource(R.string.appearance_color_brightness),
                    value = value,
                    range = 0f..1f,
                    display = "${(value * 100f).roundToInt()}%",
                    barBrush = Brush.horizontalGradient(listOf(Color.Black, Color(valEndArgb))),
                    onChange = {
                        value = it
                        syncTextFromHsv()
                    },
                )
                ColorChannelSlider(
                    label = stringResource(R.string.appearance_color_alpha),
                    value = alpha,
                    range = 0f..1f,
                    display = "${(alpha * 100f).roundToInt()}%",
                    barBrush = Brush.horizontalGradient(listOf(Color.Transparent, Color(solidCurrentArgb))),
                    showCheckerboard = true,
                    onChange = {
                        alpha = it
                        syncTextFromHsv()
                    },
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    COLOR_SWATCHES.forEach { swatch ->
                        val argb = SkinColor.fromHex(swatch)?.toArgb() ?: return@forEach
                        Surface(
                            shape = CircleShape,
                            color = Color(argb),
                            border =
                                BorderStroke(
                                    if (normalized.equals(swatch, ignoreCase = true)) 2.dp else 1.dp,
                                    if (normalized.equals(swatch, ignoreCase = true)) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    },
                                ),
                            modifier =
                                Modifier
                                    .size(28.dp)
                                    .clickable {
                                        text = swatch
                                        applyArgb(argb)
                                    },
                            content = {},
                        )
                    }
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { next ->
                        text = next
                        normalizeHexInput(next)?.let { SkinColor.fromHex(it)?.toArgb() }?.let(::applyArgb)
                    },
                    placeholder = { Text("#RRGGBB") },
                    singleLine = true,
                    isError = parsed == null,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = parsed != null && normalized != null,
                onClick = { normalized?.let(onConfirm) },
            ) {
                Text(stringResource(R.string.layout_editor_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        },
    )
}

@Composable
private fun ColorChannelSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: String,
    barBrush: Brush,
    showCheckerboard: Boolean = false,
    onChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = label, style = MaterialTheme.typography.labelMedium)
            Text(
                text = display,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .then(if (showCheckerboard) Modifier.checkerboard() else Modifier)
                    .background(barBrush),
        )
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

private fun Modifier.checkerboard(): Modifier =
    drawBehind {
        val cell = 6.dp.toPx()
        val light = Color(0xFFE6E6E6)
        val dark = Color(0xFFBDBDBD)
        var y = 0f
        var row = 0
        while (y < size.height) {
            var x = 0f
            var col = 0
            while (x < size.width) {
                drawRect(
                    color = if ((row + col) % 2 == 0) light else dark,
                    topLeft = Offset(x, y),
                    size = Size(cell, cell),
                )
                x += cell
                col++
            }
            y += cell
            row++
        }
    }

private val HUE_SPECTRUM_BRUSH =
    Brush.horizontalGradient(
        listOf(
            Color(0xFFFF0000),
            Color(0xFFFFFF00),
            Color(0xFF00FF00),
            Color(0xFF00FFFF),
            Color(0xFF0000FF),
            Color(0xFFFF00FF),
            Color(0xFFFF0000),
        ),
    )

@Composable
private fun colorRoleLabel(key: String): String =
    stringResource(
        when (key) {
            "panel" -> R.string.appearance_color_panel
            "key" -> R.string.appearance_color_key
            "control" -> R.string.appearance_color_control
            "accent" -> R.string.appearance_color_accent
            "text" -> R.string.appearance_color_text
            "secondaryText" -> R.string.appearance_color_secondary_text
            "accentText" -> R.string.appearance_color_accent_text
            "pressed" -> R.string.appearance_color_pressed
            "selected" -> R.string.appearance_color_selected
            "border" -> R.string.appearance_color_border
            else -> R.string.appearance_color_panel
        },
    )

/** Accepts `#RGB`, `#RRGGBB`, or `#RRGGBBAA` (with or without leading `#`) and normalizes to `#RRGGBB(AA)`. */
internal fun normalizeHexInput(raw: String): String? {
    val stripped = raw.trim().removePrefix("#").uppercase()
    val expanded =
        when (stripped.length) {
            3 -> stripped.flatMap { listOf(it, it) }.joinToString("")
            6, 8 -> stripped
            else -> return null
        }
    if (!expanded.all { it in '0'..'9' || it in 'A'..'F' }) return null
    val candidate = "#$expanded"
    return if (SkinColor.fromHex(candidate) != null) candidate else null
}

private val COLOR_GROUPS =
    listOf(
        R.string.appearance_color_group_surfaces to listOf("panel", "key", "control", "accent"),
        R.string.appearance_color_group_text to listOf("text", "secondaryText", "accentText"),
        R.string.appearance_color_group_states to listOf("pressed", "selected", "border"),
    )

private val COLOR_SWATCHES =
    listOf(
        "#FFFFFF",
        "#ECEFEA",
        "#F5F0E6",
        "#D8E6DB",
        "#121513",
        "#232724",
        "#1C2331",
        "#2A593F",
        "#145ACC",
        "#0F766E",
        "#7C3AED",
        "#C2410C",
        "#BE123C",
        "#000000",
    )
