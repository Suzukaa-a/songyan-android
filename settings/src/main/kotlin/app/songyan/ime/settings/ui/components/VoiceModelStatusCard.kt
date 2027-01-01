package app.songyan.ime.settings.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.songyan.ime.settings.R
import app.songyan.ime.settings.state.VoiceModelDownloadState

/**
 * Material 3 error-container recovery card for voice model download and local ZIP import failures,
 * offering explicit recovery (Retry or Choose another ZIP) and Dismiss controls.
 */
@Composable
fun VoiceModelRecoveryCard(
    headline: String,
    body: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    Card(
        modifier = modifier.fillMaxWidth(),
        colors =
            CardDefaults.cardColors(
                containerColor = colors.errorContainer,
                contentColor = colors.onErrorContainer,
            ),
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 12.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(text = headline, style = MaterialTheme.typography.titleMedium)
                    Text(text = body, style = MaterialTheme.typography.bodyMedium)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDismiss,
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.onErrorContainer),
                ) {
                    Text(stringResource(R.string.action_dismiss))
                }
                if (primaryActionLabel != null && onPrimaryAction != null) {
                    TextButton(
                        onClick = onPrimaryAction,
                        shape = MaterialTheme.shapes.small,
                        colors =
                            ButtonDefaults.textButtonColors(
                                containerColor = colors.surfaceContainerLowest.copy(alpha = 0.4f),
                                contentColor = colors.onErrorContainer,
                            ),
                    ) {
                        Text(primaryActionLabel)
                    }
                }
            }
        }
    }
}

/**
 * Home-screen status card for an active or failed background voice model download, matching
 * [ImportStatusCard]'s container styling and action controls.
 */
@Composable
fun VoiceModelDownloadCard(
    state: VoiceModelDownloadState,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    when (state) {
        is VoiceModelDownloadState.Running -> {
            val installing = state.transfer?.finished == true
            Card(
                modifier = modifier.fillMaxWidth(),
                colors =
                    CardDefaults.cardColors(
                        containerColor = colors.secondaryContainer,
                        contentColor = colors.onSecondaryContainer,
                    ),
            ) {
                Column(modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 8.dp, bottom = 8.dp)) {
                    Text(
                        text =
                            stringResource(
                                if (installing) R.string.voice_busy else R.string.voice_download_running,
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(end = 8.dp),
                    )
                    TransferIndicator(
                        state.transfer,
                        Modifier.fillMaxWidth().padding(top = 12.dp, end = 8.dp, bottom = 4.dp),
                    )
                    if (!installing) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                        }
                    }
                }
            }
        }

        is VoiceModelDownloadState.Failed ->
            VoiceModelRecoveryCard(
                headline = stringResource(R.string.voice_download_error),
                body = state.reason ?: stringResource(R.string.voice_download_retry),
                primaryActionLabel = stringResource(R.string.action_retry).takeIf { state.retryable },
                onPrimaryAction = onRetry.takeIf { state.retryable },
                onDismiss = onDismiss,
                modifier = modifier,
            )

        VoiceModelDownloadState.Idle,
        is VoiceModelDownloadState.Succeeded,
        -> Unit
    }
}
