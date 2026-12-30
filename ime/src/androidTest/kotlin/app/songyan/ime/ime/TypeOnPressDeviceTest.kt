package app.songyan.ime.ime

import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A letter typed into an open composition appears while its key is still down, and leaves no trace
 * when the press turns into another gesture. Real engine, real touches, every letter layout.
 */
@RunWith(AndroidJUnit4::class)
class TypeOnPressDeviceTest : RealEngineEditorTestBase() {
    private fun Host.raw(): String = backend.currentSnapshot().rawInput

    /** One finger that stays down between calls, as in a real hold. */
    private inner class Finger(
        private val host: Host,
        private val origin: Pair<Float, Float>,
    ) {
        private val downTime = SystemClock.uptimeMillis()
        private var at = origin

        init {
            host.main { host.touch(downTime, MotionEvent.ACTION_DOWN, origin) }
            host.awaitIdle()
        }

        fun moveBy(
            dxDp: Float,
            dyDp: Float,
        ) {
            at = origin.first + dxDp * host.density to origin.second + dyDp * host.density
            send(MotionEvent.ACTION_MOVE)
        }

        fun up() = send(MotionEvent.ACTION_UP)

        fun cancel() = send(MotionEvent.ACTION_CANCEL)

        /** A second finger taps [key] while this one stays, then this one lifts. */
        fun rollTo(key: Pair<Float, Float>) {
            val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            host.main {
                val now = SystemClock.uptimeMillis()
                host.touch(now, MotionEvent.ACTION_POINTER_DOWN or second, at, key, downTime = downTime)
                host.touch(now + 20, MotionEvent.ACTION_POINTER_UP or second, at, key, downTime = downTime)
                host.touch(now + 40, MotionEvent.ACTION_UP, at, downTime = downTime)
            }
            host.awaitIdle()
        }

        private fun send(action: Int) {
            host.main { host.touch(SystemClock.uptimeMillis(), action, at, downTime = downTime) }
            host.awaitIdle()
        }
    }

    private class Board(
        val layout: String,
        /** The keys to type, by the label a tap finds them with. */
        val first: String,
        val second: String,
        val third: String,
    )

    private val boards =
        listOf(
            Board("qwerty26", "n", "i", "h"),
            Board("phone9", "MNO 6", "GHI 4", "ABC 2"),
            Board("merged14", "bn", "ui", "gh"),
            Board("merged18", "bn", "io", "h"),
        )

    /** Runs [gesture] on the second key of every layout, with one letter already composed. */
    private fun onEveryBoard(gesture: (Host, Board, before: String) -> Unit) {
        for (board in boards) {
            withHost(layout = board.layout) { host ->
                host.start()
                host.tap(board.first)
                host.awaitComposing()
                val before = host.raw()
                assertEquals(board.layout, 1, before.length)
                gesture(host, board, before)
            }
        }
    }

    @Test
    fun aLetterShowsWhileItsKeyIsStillDownAndTheReleaseAddsNothing() =
        onEveryBoard { host, board, _ ->
            val finger = Finger(host, host.keyCenter(board.second))
            val typed = host.raw()
            assertEquals(board.layout, 2, typed.length)
            finger.up()
            assertEquals(board.layout, typed, host.raw())
        }

    @Test
    fun theFirstLetterWaitsForTheRelease() {
        for (board in boards) {
            withHost(layout = board.layout) { host ->
                host.start()
                val finger = Finger(host, host.keyCenter(board.first))
                assertEquals(board.layout, "", host.raw())
                assertEquals(board.layout, "", host.text())
                finger.up()
                assertEquals(board.layout, 1, host.raw().length)
            }
        }
    }

    @Test
    fun aCancelledPressLeavesTheCompositionAsItWas() =
        onEveryBoard { host, board, before ->
            val shown = host.text()
            Finger(host, host.keyCenter(board.second)).cancel()
            assertEquals(board.layout, before, host.raw())
            assertEquals(board.layout, shown, host.text())
        }

    @Test
    fun aFlickOrSlideAwayLeavesNoLetterBehind() =
        onEveryBoard { host, board, before ->
            // Down has nothing to type while the flick goes up, so the press types nothing at all.
            val finger = Finger(host, host.keyCenter(board.second))
            finger.moveBy(0f, 30f)
            finger.up()
            assertEquals(board.layout, before, host.raw())
        }

    @Test
    fun aHoldThatOpensAlternatesReplacesTheLetter() =
        onEveryBoard { host, board, before ->
            val finger = Finger(host, host.keyCenter(board.second))
            SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + HOLD_MARGIN_MS)
            finger.up()
            // The first alternate is a mark or a digit: it follows the composition without the letter.
            assertEquals(board.layout, "", host.raw())
            val wordLength = host.text().length
            assertEquals("${board.layout} $before -> ${host.text()}", 2, wordLength)
        }

    @Test
    fun overlappingTapsKeepTheirOrder() =
        onEveryBoard { host, board, _ ->
            val third = host.keyCenter(board.third)
            Finger(host, host.keyCenter(board.second)).rollTo(third)
            val rolled = host.raw()
            host.discard()
            for (key in listOf(board.first, board.second, board.third)) host.tap(key)
            assertEquals(board.layout, host.raw(), rolled)
        }

    @Test
    fun aFlickHeldWhileAnotherFingerTypesTakesOnlyItsOwnLetterBack() =
        onEveryBoard { host, board, _ ->
            val third = host.keyCenter(board.third)
            val finger = Finger(host, host.keyCenter(board.second))
            finger.moveBy(0f, 30f)
            finger.rollTo(third)
            val rolled = host.raw()
            host.discard()
            for (key in listOf(board.first, board.third)) host.tap(key)
            assertEquals(board.layout, host.raw(), rolled)
        }

    private companion object {
        const val HOLD_MARGIN_MS = 150L
    }
}
