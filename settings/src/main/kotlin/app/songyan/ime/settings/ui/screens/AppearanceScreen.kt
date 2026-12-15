package app.songyan.ime.settings.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.songyan.ime.appearance.AppearanceDocument
import app.songyan.ime.appearance.AppearancePresets
import app.songyan.ime.appearance.BackgroundFill
import app.songyan.ime.appearance.BackgroundImage
import app.songyan.ime.appearance.KeyboardPalette
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.AppearanceFailure
import app.songyan.ime.settings.state.AppearanceImportOutcome
import app.songyan.ime.settings.state.AppearanceOption
import app.songyan.ime.settings.ui.AppearanceViewModel
import app.songyan.ime.settings.ui.components.RadioRow
import app.songyan.ime.settings.ui.components.SectionHeader
import app.songyan.ime.settings.ui.components.SettingsRow
import app.songyan.ime.settings.ui.components.SettingsScaffold
import app.songyan.ime.settings.ui.components.SwitchRow
import app.songyan.ime.settings.ui.theme.ThemeMode
import app.songyan.ime.settings.ui.theme.ThemePreferencesHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 键盘外观: light/dark and one list of keyboard colours (the wallpaper palette plus the colour schemes).
 *
 * Every choice is written through the app module, so it applies to the keyboard and to this app at
 * the same time; nothing here is a preview-only switch. Each colour scheme carries a small sample of
 * its keyboard colours, because a list of names alone gives no idea what 墨夜 or 青竹 looks like.
 */
@Composable
fun AppearanceScreen(
    onBack: (() -> Unit)?,
    onOpenCandidateBar: () -> Unit,
    onOpenFonts: () -> Unit,
    keyGapScaling: Boolean,
    onKeyGapScalingChanged: (Boolean) -> Unit,
    onOpenEditor: () -> Unit = {},
    viewModel: AppearanceViewModel = viewModel(factory = AppearanceViewModel.Factory()),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val themeMode by ThemePreferencesHolder.current.mode.collectAsStateWithLifecycle()
    val failure by viewModel.failure.collectAsStateWithLifecycle()
    val importOutcome by viewModel.importOutcome.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val failureText =
        when (failure) {
            AppearanceFailure.APPLY_FAILED -> stringResource(R.string.appearance_apply_failed)
            AppearanceFailure.EXPORT_FAILED -> stringResource(R.string.appearance_export_failed)
            AppearanceFailure.DELETE_FAILED -> stringResource(R.string.appearance_delete_failed)
            null -> null
        }
    val importText = importOutcome?.let { importMessage(it) }
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<AppearanceOption?>(null) }
    var pasteOpen by rememberSaveable { mutableStateOf(false) }
    var pasteJson by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val copiedMessage = stringResource(R.string.appearance_copied_json)
    val importer =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) viewModel.importFrom(uri)
        }
    val exporter =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            val id = exportId
            exportId = null
            if (uri != null && id != null) viewModel.exportTo(id, uri)
        }

    LaunchedEffect(Unit) { viewModel.refresh() }
    LaunchedEffect(failureText) {
        if (failureText != null) {
            snackbar.showSnackbar(failureText)
            viewModel.consumeFailure()
        }
    }
    LaunchedEffect(importText) {
        if (importText != null) {
            if (importOutcome is AppearanceImportOutcome.Imported) pasteJson = ""
            snackbar.showSnackbar(importText)
            viewModel.consumeImport()
        }
    }

    SettingsScaffold(
        title = stringResource(R.string.appearance_title),
        onBack = onBack,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 16.dp),
        ) {
            val dark = darkPreview(themeMode)
            val previews = remember(dark) { builtInPalettePreviews(dark) }
            val colorScheme = MaterialTheme.colorScheme
            val activePreview =
                remember(state, previews, colorScheme, dark) {
                    if (state.wallpaperSelected) {
                        dynamicPreviewPalette(colorScheme)
                    } else {
                        KeyboardPalette.of(state.skin, dark = dark)
                    }
                }
            AppearanceKeyboardPreviewCard(
                palette = activePreview,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )

            SectionHeader(stringResource(R.string.appearance_section_theme))
            Column(modifier = Modifier.selectableGroup()) {
                ThemeMode.entries.forEach { mode ->
                    RadioRow(
                        title = themeModeLabel(mode),
                        selected = mode == themeMode,
                        onClick = { ThemePreferencesHolder.current.setMode(mode) },
                    )
                }
            }

            // Wallpaper colours and the colour schemes are one choice, so they are one list: the
            // chosen entry is the only one marked, and no note has to explain how they interact.
            SectionHeader(stringResource(R.string.appearance_section_palette))
            if (!state.available) {
                Text(
                    text = stringResource(R.string.appearance_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            Column(modifier = Modifier.selectableGroup()) {
                if (state.dynamicColorAvailable) {
                    RadioRow(
                        title = stringResource(R.string.appearance_dynamic_title),
                        selected = state.wallpaperSelected,
                        onClick = { viewModel.setDynamicColor(true) },
                    )
                }
                state.appearances.forEach { option ->
                    val optionPreview =
                        remember(option.id, option.skin, dark, previews) {
                            previews[option.id] ?: option.skin?.let { KeyboardPalette.of(it, dark = dark) }
                        }
                    AppearanceRow(
                        option = option,
                        selected = state.isColourSelected(option.id),
                        preview = optionPreview,
                        onClick = { viewModel.select(option.id) },
                        onEdit = {
                            viewModel.select(option.id)
                            onOpenEditor()
                        },
                        onExport = {
                            exportId = option.id
                            exporter.launch(viewModel.exportFileName(option.id))
                        },
                        onCopyJson = {
                            viewModel.copyJson(option.id) { json ->
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clipboard?.setPrimaryClip(ClipData.newPlainText(option.name, json))
                                scope.launch { snackbar.showSnackbar(copiedMessage) }
                            }
                        },
                        onDelete = { deleting = option },
                    )
                }
            }

            SettingsRow(
                title = stringResource(R.string.appearance_edit_current_title),
                subtitle = stringResource(R.string.appearance_edit_current_body),
                onClick = onOpenEditor,
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
            SwitchRow(
                title = stringResource(R.string.appearance_key_gap_scaling_title),
                subtitle = stringResource(R.string.appearance_key_gap_scaling_body),
                checked = keyGapScaling,
                onCheckedChange = onKeyGapScalingChanged,
            )

            SectionHeader(stringResource(R.string.appearance_section_candidates))
            SettingsRow(
                title = stringResource(R.string.candidate_bar_title),
                subtitle = stringResource(R.string.candidate_bar_entry_subtitle),
                onClick = onOpenCandidateBar,
            )
            SettingsRow(
                title = stringResource(R.string.fonts_title),
                subtitle = stringResource(R.string.fonts_entry_subtitle),
                onClick = onOpenFonts,
            )

            SectionHeader(stringResource(R.string.appearance_section_files))
            SettingsRow(
                title = stringResource(R.string.appearance_import_title),
                subtitle = stringResource(R.string.appearance_import_body),
                onClick = { importer.launch(arrayOf("*/*")) },
            )
            SettingsRow(
                title = stringResource(R.string.appearance_paste_title),
                subtitle = stringResource(R.string.appearance_paste_body),
                onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clipText =
                        clipboard
                            ?.primaryClip
                            ?.getItemAt(0)
                            ?.coerceToText(context)
                            ?.toString()
                            .orEmpty()
                    val candidate = clipText.removePrefix("\uFEFF").trim()
                    if (candidate.startsWith("{") || (candidate.startsWith("```") && candidate.contains("{"))) {
                        pasteJson = clipText
                    }
                    pasteOpen = true
                },
            )
        }
    }

    if (pasteOpen) {
        AlertDialog(
            onDismissRequest = { pasteOpen = false },
            title = { Text(stringResource(R.string.appearance_paste_title)) },
            text = {
                OutlinedTextField(
                    value = pasteJson,
                    onValueChange = { pasteJson = it },
                    placeholder = { Text(stringResource(R.string.appearance_paste_placeholder)) },
                    minLines = 5,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = pasteJson.isNotBlank(),
                    onClick = {
                        val content = pasteJson
                        pasteOpen = false
                        viewModel.importText(content)
                    },
                ) { Text(stringResource(R.string.appearance_paste_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { pasteOpen = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    deleting?.let { option ->
        val name = appearanceName(option)
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.appearance_delete_title)) },
            text = { Text(stringResource(R.string.appearance_delete_body, name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.delete(option.id)
                        deleting = null
                    },
                ) { Text(stringResource(R.string.appearance_action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun importMessage(outcome: AppearanceImportOutcome): String =
    when (outcome) {
        is AppearanceImportOutcome.Imported -> stringResource(R.string.appearance_import_done, outcome.name)
        is AppearanceImportOutcome.Rejected ->
            when (outcome.reason) {
                AppearanceImportOutcome.Reason.UNREADABLE -> stringResource(R.string.appearance_import_unreadable)
                AppearanceImportOutcome.Reason.TOO_LARGE -> stringResource(R.string.appearance_import_too_large)
                AppearanceImportOutcome.Reason.NOT_AN_APPEARANCE ->
                    stringResource(R.string.appearance_import_not_appearance)
                AppearanceImportOutcome.Reason.INVALID_VALUE ->
                    outcome.path?.let { stringResource(R.string.appearance_import_invalid, it) }
                        ?: stringResource(R.string.appearance_import_invalid_plain)
                AppearanceImportOutcome.Reason.UNSUPPORTED_VERSION -> stringResource(R.string.appearance_import_version)
                AppearanceImportOutcome.Reason.STORAGE -> stringResource(R.string.appearance_import_storage)
            }
    }

/** Which light/dark variant the picked colour scheme is previewed in. */
@Composable
private fun darkPreview(themeMode: ThemeMode): Boolean =
    when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

/**
 * Resolved palettes for the built-in appearances, keyed by id. User-authored appearances are not
 * resolvable here without loading their files, so they show no sample rather than a wrong one.
 */
private fun builtInPalettePreviews(dark: Boolean): Map<String, KeyboardPalette> =
    AppearancePresets.ALL_BUILT_IN.associate { document ->
        document.id to KeyboardPalette.of(document, dark)
    }

@Composable
private fun AppearanceRow(
    option: AppearanceOption,
    selected: Boolean,
    preview: KeyboardPalette?,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onExport: () -> Unit,
    onCopyJson: () -> Unit,
    onDelete: () -> Unit,
) {
    val name = appearanceName(option)
    RadioRow(
        title = name,
        selected = selected,
        onClick = onClick,
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                preview?.let { KeyboardPaletteSample(it) }
                AppearanceMenu(
                    name,
                    builtIn = option.builtIn,
                    onEdit = onEdit,
                    onExport = onExport,
                    onCopyJson = onCopyJson,
                    onDelete = onDelete,
                )
            }
        },
    )
}

/** Export for every appearance, delete only for the user's own: a built-in comes back with the app. */
@Composable
private fun AppearanceMenu(
    name: String,
    builtIn: Boolean,
    onEdit: () -> Unit,
    onExport: () -> Unit,
    onCopyJson: () -> Unit,
    onDelete: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.appearance_more_actions, name),
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.appearance_action_edit)) },
                onClick = {
                    open = false
                    onEdit()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.appearance_action_export)) },
                onClick = {
                    open = false
                    onExport()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.appearance_action_copy_json)) },
                onClick = {
                    open = false
                    onCopyJson()
                },
            )
            if (!builtIn) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.appearance_action_delete)) },
                    onClick = {
                        open = false
                        onDelete()
                    },
                )
            }
        }
    }
}

/** Live miniature keyboard showing the currently picked theme mode and colour scheme. */
@Composable
internal fun AppearanceKeyboardPreviewCard(
    palette: KeyboardPalette,
    modifier: Modifier = Modifier,
) {
    val radius = palette.keyRadiusDp.coerceIn(0.0, 12.0).dp
    val borderWidth = palette.keyBorderWidthDp.coerceIn(0.0, 2.0).dp
    val borderColor = Color(palette.keyBorder)
    val drawsShadow = palette.drawsKeyShadow
    val keyGapX = (3.0 + palette.visualInsetXDp * 0.6).coerceIn(2.0, 7.0).dp
    val keyGapY = (3.0 + palette.visualInsetYDp * 0.6).coerceIn(2.0, 7.0).dp
    val keyFontSize = (palette.keyTextSizeSp * 0.5).coerceIn(9.0, 14.0).sp
    val candFontSize = (palette.candidateTextSizeSp * 0.65).coerceIn(10.0, 16.0).sp
    val labelWeight =
        when (palette.fontWeight) {
            "semibold" -> FontWeight.SemiBold
            "medium" -> FontWeight.Medium
            else -> FontWeight.Normal
        }
    val labelFamily =
        when (palette.fontFamily) {
            "serif" -> FontFamily.Serif
            "monospaced" -> FontFamily.Monospace
            else -> FontFamily.SansSerif
        }
    val imageFill = palette.backgroundFill as? BackgroundFill.Image
    var previewImage by remember(imageFill?.dataUrl) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(imageFill?.dataUrl) {
        previewImage =
            imageFill?.let { fill ->
                withContext(Dispatchers.Default) {
                    BackgroundImage.bytesOf(fill.dataUrl)?.let { bytes ->
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                    }
                }
            }
    }
    val bg = Color(palette.background)
    val keyBg = Color(palette.keySurface)
    val ctrlBg = Color(palette.controlKey)
    val textColor = Color(palette.text)
    val mutedColor = Color(palette.mutedText)
    val accentBg = Color(palette.accent)
    val accentText = Color(palette.accentText)
    val candBg = Color(palette.candidateBarBackground)
    val candSelBg = Color(palette.candidateSelectedBackground)
    val candSelText = Color(palette.candidateSelectedText)

    val appName = stringResource(R.string.app_name_settings)
    Box(
        modifier =
            modifier
                // Decorative mock: its fixed labels would only confuse a screen reader.
                .clearAndSetSemantics {}
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(bg)
                .then(gradientOf(palette.backgroundFill)),
    ) {
        val img = previewImage
        if (img != null && imageFill != null) {
            Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment =
                    when (imageFill.align) {
                        BackgroundFill.Align.TOP -> Alignment.TopCenter
                        BackgroundFill.Align.CENTER -> Alignment.Center
                        BackgroundFill.Align.BOTTOM -> Alignment.BottomCenter
                    },
                modifier = Modifier.matchParentSize(),
            )
        }
        Column(modifier = Modifier.fillMaxWidth()) {
            // Candidate strip
            val stripBg = if (palette.backgroundFill != null) Color.Transparent else candBg
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .background(stripBg)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(candSelBg)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        appName,
                        color = candSelText,
                        fontSize = candFontSize,
                        fontWeight = FontWeight.Medium,
                        fontFamily = labelFamily,
                    )
                }
                Text(
                    "Aa",
                    color = textColor,
                    fontSize = candFontSize,
                    fontWeight = labelWeight,
                    fontFamily = labelFamily,
                )
                Text(
                    "123",
                    color = mutedColor,
                    fontSize = candFontSize,
                    fontWeight = labelWeight,
                    fontFamily = labelFamily,
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(keyGapY),
            ) {
                PreviewKeyRow(
                    listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"),
                    keyBg,
                    textColor,
                    radius,
                    gap = keyGapX,
                    fontSize = keyFontSize,
                    fontWeight = labelWeight,
                    fontFamily = labelFamily,
                    borderWidth = borderWidth,
                    borderColor = borderColor,
                    drawsShadow = drawsShadow,
                )
                PreviewKeyRow(
                    listOf("A", "S", "D", "F", "G", "H", "J", "K", "L"),
                    keyBg,
                    textColor,
                    radius,
                    horizontalPadding = 12.dp,
                    gap = keyGapX,
                    fontSize = keyFontSize,
                    fontWeight = labelWeight,
                    fontFamily = labelFamily,
                    borderWidth = borderWidth,
                    borderColor = borderColor,
                    drawsShadow = drawsShadow,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(keyGapX),
                ) {
                    PreviewCap(
                        "123",
                        ctrlBg,
                        textColor,
                        radius,
                        Modifier.weight(1.4f),
                        keyFontSize,
                        labelWeight,
                        labelFamily,
                        borderWidth,
                        borderColor,
                        drawsShadow,
                    )
                    PreviewCap(
                        "A/a",
                        ctrlBg,
                        textColor,
                        radius,
                        Modifier.weight(1.4f),
                        keyFontSize,
                        labelWeight,
                        labelFamily,
                        borderWidth,
                        borderColor,
                        drawsShadow,
                    )
                    PreviewCap(
                        appName,
                        keyBg,
                        mutedColor,
                        radius,
                        Modifier.weight(4.2f),
                        keyFontSize,
                        labelWeight,
                        labelFamily,
                        borderWidth,
                        borderColor,
                        drawsShadow,
                    )
                    PreviewCap(
                        ".",
                        keyBg,
                        textColor,
                        radius,
                        Modifier.weight(1.0f),
                        keyFontSize,
                        labelWeight,
                        labelFamily,
                        borderWidth,
                        borderColor,
                        drawsShadow,
                    )
                    PreviewCap(
                        "↵",
                        accentBg,
                        accentText,
                        radius,
                        Modifier.weight(2.0f),
                        keyFontSize,
                        labelWeight,
                        labelFamily,
                        0.dp,
                        Color.Transparent,
                        drawsShadow,
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewKeyRow(
    labels: List<String>,
    fill: Color,
    textColor: Color,
    radius: androidx.compose.ui.unit.Dp,
    horizontalPadding: androidx.compose.ui.unit.Dp = 0.dp,
    gap: androidx.compose.ui.unit.Dp = 4.dp,
    fontSize: androidx.compose.ui.unit.TextUnit = 11.sp,
    fontWeight: FontWeight = FontWeight.Normal,
    fontFamily: FontFamily = FontFamily.SansSerif,
    borderWidth: androidx.compose.ui.unit.Dp = 0.dp,
    borderColor: Color = Color.Transparent,
    drawsShadow: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = horizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        labels.forEach { label ->
            PreviewCap(
                label,
                fill,
                textColor,
                radius,
                Modifier.weight(1f),
                fontSize,
                fontWeight,
                fontFamily,
                borderWidth,
                borderColor,
                drawsShadow,
            )
        }
    }
}

@Composable
private fun PreviewCap(
    label: String,
    fill: Color,
    textColor: Color,
    radius: androidx.compose.ui.unit.Dp,
    modifier: Modifier,
    fontSize: androidx.compose.ui.unit.TextUnit = 11.sp,
    fontWeight: FontWeight = FontWeight.Normal,
    fontFamily: FontFamily = FontFamily.SansSerif,
    borderWidth: androidx.compose.ui.unit.Dp = 0.dp,
    borderColor: Color = Color.Transparent,
    drawsShadow: Boolean = false,
) {
    val shape = RoundedCornerShape(radius)
    val shadowMod = if (drawsShadow) Modifier.shadow(1.dp, shape, clip = false) else Modifier
    val borderMod =
        if (borderWidth > 0.dp && borderColor.alpha > 0f) {
            Modifier.border(borderWidth, borderColor, shape)
        } else {
            Modifier
        }
    Box(
        modifier =
            modifier
                .height(26.dp)
                .then(shadowMod)
                .clip(shape)
                .background(fill)
                .then(borderMod),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = fontSize,
            fontWeight = fontWeight,
            fontFamily = fontFamily,
            maxLines = 1,
        )
    }
}

/** Builds a preview palette reflecting the active Material dynamic colour scheme. */
private fun dynamicPreviewPalette(scheme: androidx.compose.material3.ColorScheme): KeyboardPalette =
    KeyboardPalette.of(AppearancePresets.androidDefault, dark = false).copy(
        background = scheme.surfaceContainerLow.toArgb(),
        keySurface = scheme.surfaceContainerLowest.toArgb(),
        controlKey = scheme.surfaceContainerHigh.toArgb(),
        text = scheme.onSurface.toArgb(),
        mutedText = scheme.onSurfaceVariant.toArgb(),
        accent = scheme.primary.toArgb(),
        accentText = scheme.onPrimary.toArgb(),
        candidateBarBackground = scheme.surfaceContainer.toArgb(),
        candidateSelectedBackground = scheme.secondaryContainer.toArgb(),
        candidateSelectedText = scheme.onSecondaryContainer.toArgb(),
        backgroundFill = null,
    )

/** Three keycaps and the keyboard surface at a glance; decorative, the row text names the scheme. */
@Composable
private fun KeyboardPaletteSample(palette: KeyboardPalette) {
    Row(
        modifier =
            Modifier
                .size(width = 52.dp, height = 34.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(palette.background))
                .then(gradientOf(palette.backgroundFill))
                .padding(5.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        listOf(palette.keySurface, palette.keySurface, palette.accent).forEach { fill ->
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color(fill)),
            )
        }
    }
}

/** The skin's gradient over the panel colour; a picture is left out of a swatch this small. */
private fun gradientOf(fill: BackgroundFill?): Modifier {
    if (fill !is BackgroundFill.Gradient) return Modifier
    val colors = fill.colors.map { Color(it) }
    val brush =
        when (fill.direction) {
            BackgroundFill.Direction.VERTICAL -> Brush.verticalGradient(colors)
            BackgroundFill.Direction.HORIZONTAL -> Brush.horizontalGradient(colors)
            BackgroundFill.Direction.DIAGONAL -> Brush.linearGradient(colors)
        }
    return Modifier.background(brush)
}

/** A user-authored appearance carries its own name; built-ins resolve from resources. */
@Composable
internal fun appearanceName(option: AppearanceOption): String {
    option.name?.let { return it }
    return when (option.id) {
        AppearancePresets.SONGYAN_ID -> stringResource(R.string.appearance_name_songyan)
        "builtin-ink" -> stringResource(R.string.appearance_name_ink)
        "builtin-bamboo" -> stringResource(R.string.appearance_name_bamboo)
        "builtin-paper" -> stringResource(R.string.appearance_name_paper)
        "builtin-galaxy" -> stringResource(R.string.appearance_name_galaxy)
        "builtin-twilight" -> stringResource(R.string.appearance_name_dusk)
        AppearanceDocument.SYSTEM_DEFAULT_ID -> stringResource(R.string.appearance_name_system)
        // An id with no localized name is shown as-is rather than given a made-up label.
        else -> option.id
    }
}

@Composable
private fun themeModeLabel(mode: ThemeMode): String =
    stringResource(
        when (mode) {
            ThemeMode.SYSTEM -> R.string.appearance_theme_system
            ThemeMode.LIGHT -> R.string.appearance_theme_light
            ThemeMode.DARK -> R.string.appearance_theme_dark
        },
    )
