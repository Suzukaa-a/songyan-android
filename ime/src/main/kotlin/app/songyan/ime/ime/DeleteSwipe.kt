package app.songyan.ime.ime

import kotlin.math.abs

/**
 * Swipe left on Delete: the finger's travel decides how many characters before the caret are
 * selected. Pure arithmetic over the same step sizes as the space bar's caret drag, so the two
 * gestures feel alike and the feel is unit-tested.
 */
internal object DeleteSwipe {
    /** Base horizontal travel per selected character (dp), matching slow caret drag precision. */
    const val BASE_STEP_DP = 24f
    const val MIN_STEP_DP = 4f

    /** Whether a move of ([dxDp], [dyDp]) from the press point turns the held Delete into a swipe. */
    fun starts(
        dxDp: Float,
        dyDp: Float,
    ): Boolean = dxDp <= -KeyboardView.CURSOR_START_DP && abs(dxDp) > abs(dyDp)

    /**
     * Progressive acceleration for swipe-left delete: faster drags and longer leftward travel
     * shrink the per-character step so deleting a sentence takes one smooth swipe, while slow
     * drags and dragging back right keep [BASE_STEP_DP] for single-character precision.
     */
    fun stepDp(
        speedDpPerMs: Float,
        totalLeftTravelDp: Float,
        movingLeft: Boolean,
    ): Float {
        if (!movingLeft) return BASE_STEP_DP
        val speedStep =
            when {
                speedDpPerMs >= 1.3f -> 5.5f
                speedDpPerMs >= 0.75f -> 9f
                speedDpPerMs >= 0.35f -> 14f
                else -> BASE_STEP_DP
            }
        val distanceFactor =
            when {
                totalLeftTravelDp >= 180f -> 0.55f
                totalLeftTravelDp >= 100f -> 0.75f
                else -> 1f
            }
        return (speedStep * distanceFactor).coerceAtLeast(MIN_STEP_DP)
    }

    /**
     * [count] characters are selected; [anchorX] is the x the next step is measured from. It follows
     * the finger even when the editor cannot select more, so turning back reacts on the next step.
     */
    data class State(
        val count: Int,
        val anchorX: Float,
    )

    /** The state after the finger moved to [x]; [startX] is the press point and [startPx] the dead zone. */
    fun move(
        state: State,
        x: Float,
        startX: Float,
        startPx: Float,
        stepPx: Float,
        max: Int,
    ): State {
        // Back within the dead zone (or right of the press) selects nothing and restarts the count.
        if (x >= startX - startPx) return State(0, startX)
        val steps = CursorDrag.wholeSteps(state.anchorX - x, stepPx)
        return State((state.count + steps).coerceIn(0, max), state.anchorX - steps * stepPx)
    }
}
