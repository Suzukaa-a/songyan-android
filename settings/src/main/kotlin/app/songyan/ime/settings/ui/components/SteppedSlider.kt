package app.songyan.ime.settings.ui.components

import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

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
) {
    Slider(
        value = value.toFloat(),
        onValueChange = {
            onChange((Math.round((it - range.first) / step) * step + range.first).coerceIn(range))
        },
        modifier =
            modifier.semantics {
                this.contentDescription = contentDescription
                this.stateDescription = stateDescription
            },
        valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = ((range.last - range.first) / step - 1).coerceAtLeast(0),
    )
}
