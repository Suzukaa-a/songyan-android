package app.songyan.ime.settings.ui.components

import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

/**
 * A Material 3 slider that requires TalkBack [contentDescription] and [stateDescription] strings at
 * compile time so settings controls never ship unlabeled or announce raw percentages for domain values.
 */
@Composable
fun SettingsSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    contentDescription: String,
    stateDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    colors: SliderColors = SliderDefaults.colors(),
) {
    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier =
            modifier.semantics {
                this.contentDescription = contentDescription
                this.stateDescription = stateDescription
            },
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors,
    )
}

/** A slider over an integer [range] that snaps to multiples of [step] from the range start. */
@Composable
fun SteppedSlider(
    value: Int,
    range: IntRange,
    step: Int,
    contentDescription: String,
    stateDescription: String,
    onChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    SettingsSlider(
        value = value.toFloat(),
        onValueChange = {
            onChange((Math.round((it - range.first) / step) * step + range.first).coerceIn(range))
        },
        contentDescription = contentDescription,
        stateDescription = stateDescription,
        modifier = modifier,
        enabled = enabled,
        valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = ((range.last - range.first) / step - 1).coerceAtLeast(0),
    )
}
