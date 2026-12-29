package app.songyan.ime.settings.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import app.songyan.ime.settings.R

/**
 * Screen frame: a top app bar whose container follows the content's scroll position, edge-to-edge
 * insets, and an optional snackbar host. Every settings page uses it so the bar behaves the same
 * everywhere.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScaffold(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    snackbarHost: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = { SettingsTopBar(title = title, onBack = onBack, scrollBehavior = scrollBehavior, actions = actions) },
        snackbarHost = snackbarHost,
        floatingActionButton = floatingActionButton,
        content = content,
    )
}

/** Top bar with the back arrow when [onBack] is given. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsTopBar(
    title: String,
    onBack: (() -> Unit)? = null,
    scrollBehavior: TopAppBarScrollBehavior? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                    )
                }
            }
        },
        actions = actions,
        scrollBehavior = scrollBehavior,
    )
}

/**
 * Group heading above a set of rows; announced as a heading so a screen reader can jump between
 * groups. [trailing] carries a small count such as "2 / 100" beside the heading.
 */
@Composable
fun SectionHeader(
    text: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp)
                .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One navigable settings row: a Material list item with optional supporting text and icon. */
@Composable
fun SettingsRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailing: @Composable (() -> Unit)? = null,
    /** The row whose page is open beside the list in the two-pane layout. */
    selected: Boolean = false,
    /** A disabled row is greyed out and ignores taps. */
    enabled: Boolean = true,
) {
    val dimmed = MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = icon?.let { { Icon(imageVector = it, contentDescription = null) } },
        trailingContent = trailing,
        colors =
            when {
                !enabled ->
                    ListItemDefaults.colors(
                        headlineColor = dimmed,
                        supportingColor = dimmed,
                        leadingIconColor = dimmed,
                    )
                selected -> ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                else -> ListItemDefaults.colors()
            },
        modifier = modifier.selectable(selected = selected, enabled = enabled, onClick = onClick),
    )
}

/** Material's opacity for disabled content. */
private const val DISABLED_ALPHA = 0.38f

/**
 * A row that selects one value out of a list. The row is the only tap target and owns the radio
 * selection semantics, so a screen reader announces "selected" once instead of twice.
 */
@Composable
fun RadioRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    enabled: Boolean = true,
    trailing: @Composable (() -> Unit)? = null,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = { RadioButton(selected = selected, onClick = null, enabled = enabled) },
        trailingContent = trailing,
        colors = ListItemDefaults.colors(supportingColor = subtitleColor),
        modifier =
            modifier.selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            ),
    )
}

/** A row whose whole surface flips the switch at its end. */
@Composable
fun SwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = null, enabled = enabled) },
        modifier =
            modifier.toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
    )
}

/** A row that only states a fact: not clickable, so it never looks like a dead link. */
@Composable
fun DetailRow(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(body) },
        modifier = modifier,
    )
}

/** Compact status line: an icon and one line of text, used for the engine state. */
@Composable
fun StatusLine(
    text: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = tint,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Card at the top of the home screen describing one condition and its action. */
@Composable
fun StatusCard(
    headline: String,
    body: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    isError: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = modifier.fillMaxWidth(),
        colors =
            CardDefaults.cardColors(
                containerColor = if (isError) colors.errorContainer else colors.secondaryContainer,
                contentColor = if (isError) colors.onErrorContainer else colors.onSecondaryContainer,
            ),
    ) {
        if (isError) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (icon != null) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = colors.error,
                            modifier = Modifier.padding(top = 2.dp).size(24.dp),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(text = headline, style = MaterialTheme.typography.titleMedium)
                        Text(text = body, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                val hasPrimary = actionLabel != null && onAction != null
                val hasSecondary = secondaryActionLabel != null && onSecondaryAction != null
                if (hasPrimary || hasSecondary) {
                    Row(
                        modifier = Modifier.padding(start = if (icon != null) 36.dp else 0.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (actionLabel != null && onAction != null) {
                            Button(
                                onClick = onAction,
                                colors =
                                    ButtonDefaults.buttonColors(
                                        containerColor = colors.error,
                                        contentColor = colors.onError,
                                    ),
                            ) {
                                Text(actionLabel)
                            }
                        }
                        if (secondaryActionLabel != null && onSecondaryAction != null) {
                            TextButton(
                                onClick = onSecondaryAction,
                                colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer),
                            ) {
                                Text(secondaryActionLabel)
                            }
                        }
                    }
                }
            }
        } else {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (icon != null) {
                        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(20.dp))
                    }
                    Text(text = headline, style = MaterialTheme.typography.titleMedium)
                }
                Text(text = body, style = MaterialTheme.typography.bodyMedium)
                val hasPrimary = actionLabel != null && onAction != null
                val hasSecondary = secondaryActionLabel != null && onSecondaryAction != null
                if (hasPrimary || hasSecondary) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (actionLabel != null && onAction != null) {
                            TextButton(onClick = onAction) { Text(actionLabel) }
                        }
                        if (secondaryActionLabel != null && onSecondaryAction != null) {
                            TextButton(onClick = onSecondaryAction) { Text(secondaryActionLabel) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Centered message for a list that is empty, loading or failed. It explains the state instead of
 * leaving a blank surface; an optional action gives the user a way forward.
 */
@Composable
fun StateMessage(
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    icon: ImageVector? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) {
            Surface(
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.padding(16.dp).size(24.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (body != null) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

/**
 * Progress while the first deployment runs: determinate, easing between reported values, when a
 * [percent] is known; indeterminate otherwise.
 */
@Composable
fun PreparingIndicator(
    percent: Int?,
    modifier: Modifier = Modifier,
) {
    if (percent == null) {
        LinearProgressIndicator(modifier = modifier.fillMaxWidth())
        return
    }
    val progress by animateFloatAsState(
        targetValue = percent.coerceIn(0, 100) / 100f,
        animationSpec = tween(durationMillis = 300, easing = LinearOutSlowInEasing),
        label = "preparingProgress",
    )
    LinearProgressIndicator(
        progress = { progress },
        modifier = modifier.fillMaxWidth(),
    )
}

/** A page whose controls wait for stored preferences: the frame and a spinner, no writable control. */
@Composable
fun LoadingScreen(
    title: String,
    onBack: (() -> Unit)?,
) {
    SettingsScaffold(title = title, onBack = onBack) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
    }
}

/**
 * Takes the soft keyboard down as a page appears. A page opened right after a dialog or a text
 * field can still have the IME up; its window then sits over the page and can swallow the first
 * tap on a button near the bottom. On a page with no keyboard showing this does nothing.
 */
@Composable
fun HideKeyboardOnEnter() {
    val view = LocalView.current
    LaunchedEffect(view) {
        val activity = view.context.findActivity() ?: return@LaunchedEffect
        WindowCompat.getInsetsController(activity.window, view).hide(WindowInsetsCompat.Type.ime())
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

/**
 * A dialog that holds a text field. It sits above the on-screen keyboard instead of behind it:
 * the window ignores the system insets and the card applies the keyboard inset itself, so a field
 * near the bottom of a short screen is never covered.
 */
@Composable
fun ImeDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 560.dp),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 6.dp,
            ) {
                Column(modifier = Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(text = title, style = MaterialTheme.typography.headlineSmall)
                    Column(
                        modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        content = content,
                    )
                    Row(modifier = Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        dismissButton()
                        confirmButton()
                    }
                }
            }
        }
    }
}

/** A miniature of a keyboard layout: one bar per key, as wide as the key is. Decorative. */
@Composable
fun LayoutThumbnail(
    rows: List<List<Double>>,
    modifier: Modifier = Modifier,
) {
    val keyColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    Column(
        modifier = modifier.size(width = 64.dp, height = 36.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        rows.forEach { widths ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                widths.forEach { width ->
                    Box(
                        modifier =
                            Modifier
                                .weight(width.toFloat().coerceAtLeast(0.1f))
                                .height(5.dp)
                                .background(keyColor, RoundedCornerShape(1.5.dp)),
                    )
                }
            }
        }
    }
}
