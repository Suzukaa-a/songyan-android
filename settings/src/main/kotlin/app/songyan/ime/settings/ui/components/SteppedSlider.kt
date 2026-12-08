package app.songyan.ime.settings.ui.components

import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable

/** A slider over an integer [range] that snaps to multiples of [step] from the range start. */
@Composable
fun SteppedSlider(
    value: Int,
    range: IntRange,
    step: Int,
    onChange: (Int) -> Unit,
) {
    Slider(
        value = value.toFloat(),
        onValueChange = {
            onChange((Math.round((it - range.first) / step) * step + range.first).coerceIn(range))
        },
        valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = (range.last - range.first) / step - 1,
    )
}
