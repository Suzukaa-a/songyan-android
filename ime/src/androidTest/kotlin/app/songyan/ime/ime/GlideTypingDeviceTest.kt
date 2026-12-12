package app.songyan.ime.ime

import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.songyan.ime.keyboard.glide.GlideKeyCenter
import app.songyan.ime.keyboard.glide.GlidePoint
import app.songyan.ime.keyboard.support.ShiftState
import app.songyan.ime.layout.LayoutActionKind
import kotlinx.coroutines.CompletableDeferred
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end instrumentation tests for swipe / glide typing, guarded English learning, and
 * gesture coexistence on the real Canvas [KeyboardView], real [EditText], and real Rime engine.
 */
@RunWith(AndroidJUnit4::class)
class GlideTypingDeviceTest {
    @Test
    fun englishGlideAutoSpacesUndoesWholeWordAndConsumesOneShotShift() =
        withHost { host ->
            host.start()
            enableGlide(host)
            host.tapControl(ControlKey.LANGUAGE_TOGGLE)

            // One-shot Shift capitalizes the glided word and clears Shift for the next word.
            host.tapControl(ControlKey.SHIFT)
            glideWord(host, "hello")
            assertTrue("expected 'Hello', got '${host.text()}'", host.await { host.text() == "Hello" })
            assertFalse(
                "one-shot shift must clear after glide",
                host.main2 { host.controller.session?.shiftState == ShiftState.ONCE },
            )

            // Second glided word gets an automatic leading space and stays lowercase.
            glideWord(host, "world")
            assertTrue("expected 'Hello world', got '${host.text()}'", host.await { host.text() == "Hello world" })

            // Single Backspace tap removes the entire glided word + leading space.
            host.tapControl(ControlKey.DELETE)
            assertTrue("single backspace undoes ' world', got '${host.text()}'", host.await { host.text() == "Hello" })
        }

    @Test
    fun verticalStartGlidesWorkAlongsideDefaultUpwardKeyFlick() =
        withHost { host ->
            host.start()
            enableGlide(host)
            host.tapControl(ControlKey.LANGUAGE_TOGGLE)

            // Starts straight UP from row 2 ('l' -> 'o' -> 'v' -> 'e') with flickDirection=UP.
            glideWord(host, "love")
            assertTrue("expected 'love', got '${host.text()}'", host.await { host.text() == "love" })

            // Starts straight DOWN from row 1 ('e' -> 'd' -> 'i' -> 't') with flickDirection=UP.
            glideWord(host, "edit")
            assertTrue("expected 'love edit', got '${host.text()}'", host.await { host.text() == "love edit" })
        }

    @Test
    fun chineseFullPinyinGlideComposesContinuouslyAndDiscardsOnSingleBackspace() =
        withHost { host ->
            host.start()
            enableGlide(host)

            glideWord(host, "nihao")
            assertTrue(
                "expected Chinese composition for 'nihao', labels=${host.barLabels()}",
                host.await { host.editor.composing && host.barLabels().isNotEmpty() },
            )
            val firstLength = host.text().length

            // Gliding a second word appends into the same composition without auto-committing.
            glideWord(host, "zhongguo")
            assertTrue(
                "expected continuous composition without auto-commit, text='${host.text()}'",
                host.await { host.editor.composing && host.text().length > firstLength },
            )

            // First Backspace undoes the second glided stroke while keeping the first composing.
            host.tapControl(ControlKey.DELETE)
            assertTrue(
                "expected first Backspace to undo only the second stroke, text='${host.text()}'",
                host.await { host.editor.composing && host.text().length <= firstLength },
            )

            // Second Backspace undoes the first glided stroke and clears composition.
            host.tapControl(ControlKey.DELETE)
            assertTrue("expected composition discarded", host.await { !host.editor.composing })
        }

    @Test
    fun songyanFlypyShuangpinGlideComposesThroughRealRimeEngine() {
        val host = FeatureHost(engine.backend(), schemaID = "songyan_flypy")
        try {
            host.start()
            enableGlide(host)
            assertTrue(
                "glide must be enabled for songyan_flypy in Songyan Pinyin package",
                host.main2 { host.controller.keyboard.glideTypingEnabled },
            )
            // Xiaohe double-pinyin for "你好" is `ni` + `hc`.
            glideWord(host, "nihc")
            assertTrue(
                "expected Shuangpin composition for 'nihc', labels=${host.barLabels()}",
                host.await { host.editor.composing && host.barLabels().isNotEmpty() },
            )
        } finally {
            host.close()
            kotlinx.coroutines.runBlocking { host.backend.shutdown() }
        }
    }

    @Test
    fun nonSongyanPinyinPackageDisablesGlideTyping() {
        val host = FeatureHost(nonSongyanEngine.backend())
        try {
            host.start()
            enableGlide(host)
            assertFalse(
                "glide must stay disabled outside Songyan Pinyin package",
                host.main2 { host.controller.keyboard.glideTypingEnabled },
            )
        } finally {
            host.close()
            kotlinx.coroutines.runBlocking { host.backend.shutdown() }
        }
    }

    @Test
    fun guardedEnglishLearningImprovesCompletionsAndPasswordFieldDisablesGlideAndLearning() =
        withHost { host ->
            host.start()
            enableGlide(host)
            host.tapControl(ControlKey.LANGUAGE_TOGGLE)

            // Typing a mixed-case custom word in a normal field learns it with its exact casing.
            host.tapControl(ControlKey.SHIFT)
            host.tap("h")
            host.type("yper")
            host.tapControl(ControlKey.SHIFT)
            host.tap("o")
            host.tapControl(ControlKey.SHIFT)
            host.tap("s")
            host.tapControl(ControlKey.SPACE)
            host.awaitIdle()
            assertEquals("HyperOS ", host.text())
            host.type("hyp")
            assertTrue(
                "learned custom word appears in completions: ${host.barLabels()}",
                host.await { "HyperOS" in host.barLabels() },
            )

            // Switching to a password field disables glide typing and suppresses learning.
            host.start(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            enableGlide(host)
            assertFalse(
                "glide must be disabled in password fields",
                host.main2 { host.controller.keyboard.glideTypingEnabled },
            )
            host.type("SecretToken")
            host.tapControl(ControlKey.SPACE)
            host.awaitIdle()
            assertFalse(
                "password text must never be learned",
                host.main2 {
                    host.controller.englishNextWords
                        .wordMatches(
                            "sec",
                        ).any { it.equals("SecretToken", true) }
                },
            )
        }

    @Test
    fun spacebarCursorDragStillWorksWhenGlideTypingIsEnabled() =
        withHost { host ->
            host.start()
            enableGlide(host)
            host.tapControl(ControlKey.LANGUAGE_TOGGLE)
            host.setText("abcdef", 6)

            val space = host.controlBounds(ControlKey.SPACE)
            val y = space.exactCenterY()
            val startX = space.exactCenterX()
            val density = host.context.resources.displayMetrics.density
            val dragPx = 90f * density
            val downTime = SystemClock.uptimeMillis()
            host.main {
                val view = host.controller.keyboard
                view.onTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, y, 0))
                for (step in 1..6) {
                    val t = downTime + step * 25L
                    val x = startX - dragPx * (step / 6f)
                    view.onTouchEvent(MotionEvent.obtain(downTime, t, MotionEvent.ACTION_MOVE, x, y, 0))
                }
                val endT = downTime + 180L
                view.onTouchEvent(MotionEvent.obtain(downTime, endT, MotionEvent.ACTION_UP, startX - dragPx, y, 0))
            }
            host.awaitIdle()
            val cursor = host.main2 { host.field.selectionStart }
            assertTrue("spacebar cursor drag moved caret left from 6, now $cursor", cursor < 6)
        }

    /**
     * A space queued behind the first glide runs while the second glide is already under the
     * finger. Work on the engine queue must not cancel a stroke that started after it was queued.
     */
    @Test
    fun queuedSpaceDoesNotDropAGlideStartedAfterIt() =
        withHost { host ->
            host.start()
            enableGlide(host)
            host.tapControl(ControlKey.LANGUAGE_TOGGLE)

            val queue = CompletableDeferred<Unit>()
            host.main { host.controller.enqueue { queue.await() } }
            glideWord(host, "hello")
            host.tapControl(ControlKey.SPACE)
            val second = glideStart(host, "world")
            queue.complete(Unit)
            assertTrue(
                "the first glide and the space land, got '${host.text()}'",
                host.await { host.text() == "hello " },
            )
            host.awaitIdle()
            glideEnd(host, second)
            assertTrue("expected 'hello world', got '${host.text()}'", host.await { host.text() == "hello world" })
        }

    /**
     * After a glided English word the space is pending: a letter typed next gets it first (and the
     * word tracker agrees with the editor), punctuation attaches to the word.
     */
    @Test
    fun letterAfterEnglishGlideGetsThePendingSpaceAndPunctuationDoesNot() =
        withHost { host ->
            host.start()
            enableGlide(host)
            host.tapControl(ControlKey.LANGUAGE_TOGGLE)

            glideWord(host, "hello")
            assertTrue("expected 'hello', got '${host.text()}'", host.await { host.text() == "hello" })
            host.tap("w")
            assertTrue("expected 'hello w', got '${host.text()}'", host.await { host.text() == "hello w" })
            assertEquals("w", host.main2 { host.controller.englishWords.word })
            assertEquals("hello", host.main2 { host.controller.englishWords.previous })
            host.type("ith")
            host.tapControl(ControlKey.SPACE)
            assertTrue("expected 'hello with ', got '${host.text()}'", host.await { host.text() == "hello with " })

            glideWord(host, "world")
            assertTrue(
                "expected 'hello with world', got '${host.text()}'",
                host.await {
                    host.text() ==
                        "hello with world"
                },
            )
            host.tapNumbersPage()
            host.tap(",")
            assertTrue(
                "expected 'hello with world,', got '${host.text()}'",
                host.await {
                    host.text() ==
                        "hello with world,"
                },
            )
        }

    /**
     * A glided word is learned only once the next input confirms it: Backspace undo forgets it, and
     * picking an alternate learns the alternate (with its pair) instead.
     */
    @Test
    fun glidedWordIsLearnedOnlyWhenConfirmed() =
        withHost { host ->
            host.start()
            enableGlide(host)
            host.tapControl(ControlKey.LANGUAGE_TOGGLE)

            glideWord(host, "hello")
            assertTrue(host.await { host.text() == "hello" })
            assertFalse("not learned before it is confirmed", learned(host, "hello"))
            host.tapControl(ControlKey.DELETE)
            assertTrue("undo removes the word, got '${host.text()}'", host.await { host.text() == "" })
            assertFalse("an undone glide is never learned", learned(host, "hello"))

            glideWord(host, "hello")
            assertTrue(host.await { host.text() == "hello" })
            val alternate = host.barLabels().firstOrNull { !it.equals("hello", true) }
            assertTrue("expected alternates, got ${host.barLabels()}", alternate != null)
            host.tapBar(alternate!!)
            assertTrue("the alternate replaces the word, got '${host.text()}'", host.await { host.text() == alternate })
            host.tapControl(ControlKey.SPACE)
            assertTrue("the confirmed alternate is learned", host.await { learned(host, alternate) })
            assertFalse("the replaced word is not", learned(host, "hello"))

            glideWord(host, "world")
            assertTrue(host.await { host.text() == "$alternate world" })
            host.tapControl(ControlKey.SPACE)
            assertTrue("the next input confirms the word", host.await { learned(host, "world") })
            assertTrue(
                "its pair with the word before is learned",
                host.main2 { "world" in host.controller.englishNextWords.predictions(alternate, limit = 3) },
            )
        }

    /**
     * Two live previews queue behind a busy engine: only the newer one may reach the engine, so a
     * slow engine never replays stale previews.
     */
    @Test
    fun supersededLivePreviewNeverReachesTheEngine() =
        withHost { host ->
            host.start()
            enableGlide(host)
            assertTrue(host.await { host.main2 { host.controller.keyboard.glideTypingEnabled } })
            val centers = host.main2 { host.controller.keyboard.buildGlideKeyCenters() }
            val queue = CompletableDeferred<Unit>()
            host.main { host.controller.enqueue { queue.await() } }
            host.main {
                host.controller.handleGlideBegin()
                host.controller.handleGlideUpdate(pathThrough("ni", centers), centers)
            }
            assertTrue(host.await { host.main2 { host.controller.liveGlidePreviewJob?.isCompleted == true } })
            host.main { host.controller.handleGlideUpdate(pathThrough("nihao", centers), centers) }
            assertTrue(host.await { host.main2 { host.controller.liveGlidePreviewJob?.isCompleted == true } })
            val before = host.main2 { host.controller.session!!.compositionRevision }
            queue.complete(Unit)
            assertTrue(
                "the newer preview composes",
                host.await {
                    host.main2 {
                        host.controller.session
                            ?.snapshot
                            ?.rawInput == "nihao"
                    }
                },
            )
            host.awaitIdle()
            assertEquals(
                "one engine update for two previews",
                1,
                host.main2 { host.controller.session!!.compositionRevision } - before,
            )
            host.main { host.controller.handleGlideCancel() }
        }

    @Test
    fun overshootOntoReturnKeyStillComposesGlidedPinyin() =
        withHost { host ->
            host.start()
            enableGlide(host)

            glideWord(host, "hao")
            assertTrue(
                "expected hao after first glide",
                host.await {
                    host.main2 {
                        host.controller.session
                            ?.snapshot
                            ?.rawInput == "hao"
                    }
                },
            )

            // Glide `m -> a -> n` and drag past `m` onto the bottom-right corner of Return before lifting.
            val stroke = glideStart(host, "man")
            val returnCorner =
                host.main2 {
                    val view = host.controller.keyboard
                    (view.width - 4f) to (view.height - 4f)
                }
            var t = stroke.time
            host.main {
                val view = host.controller.keyboard
                val steps = 6
                for (s in 1..steps) {
                    t += 12L
                    val frac = s.toFloat() / steps
                    val x = stroke.x + (returnCorner.first - stroke.x) * frac
                    val y = stroke.y + (returnCorner.second - stroke.y) * frac
                    view.onTouchEvent(MotionEvent.obtain(stroke.downTime, t, MotionEvent.ACTION_MOVE, x, y, 0))
                }
                view.onTouchEvent(
                    MotionEvent.obtain(
                        stroke.downTime,
                        t + 10L,
                        MotionEvent.ACTION_UP,
                        returnCorner.first,
                        returnCorner.second,
                        0,
                    ),
                )
            }
            host.awaitIdle()
            assertTrue(
                "overshooting onto Return must still append `man` instead of reverting to `hao`, rawInput=${
                    host.main2 {
                        host.controller.session
                            ?.snapshot
                            ?.rawInput
                    }
                }",
                host.await {
                    host.main2 {
                        host.controller.session
                            ?.snapshot
                            ?.rawInput == "haoman"
                    }
                },
            )
            assertTrue("expected Chinese candidates for haoman", host.barLabels().isNotEmpty())
        }

    private fun enableGlide(host: FeatureHost) {
        host.main {
            host.controller.glideTypingPref = true
            host.controller.keyboard.cursorSwipeAnywhere = false
            host.controller.syncGlideAvailability()
        }
        host.awaitIdle()
    }

    /** Synthesizes a smooth multi-point touch trajectory passing through each letter key center. */
    private fun glideWord(
        host: FeatureHost,
        word: String,
    ) {
        glideEnd(host, glideStart(host, word))
        host.awaitIdle()
    }

    /** A glide in progress: the finger is still down at ([x], [y]). */
    private class Stroke(
        val downTime: Long,
        val time: Long,
        val x: Float,
        val y: Float,
    )

    /** Presses on [word]'s first letter and slides through the rest without lifting. */
    private fun glideStart(
        host: FeatureHost,
        word: String,
    ): Stroke {
        val centers =
            host.main2 {
                val view = host.controller.keyboard
                word.map { ch ->
                    val idx =
                        view.keys.indexOfFirst { key ->
                            (key.action.type == LayoutActionKind.CODE || key.action.type == LayoutActionKind.LITERAL) &&
                                key.action.value?.equals(ch.toString(), ignoreCase = true) == true
                        }
                    assertTrue("letter '$ch' not found on keyboard", idx >= 0)
                    val box = view.bounds[idx]
                    ((box.left + box.right) * 0.5f) to ((box.top + box.bottom) * 0.5f)
                }
            }
        val downTime = SystemClock.uptimeMillis()
        var t = downTime
        host.main {
            val view = host.controller.keyboard
            val (sx, sy) = centers.first()
            view.onTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, sx, sy, 0))
            for (i in 0 until centers.lastIndex) {
                val (x0, y0) = centers[i]
                val (x1, y1) = centers[i + 1]
                val steps = 5
                for (s in 1..steps) {
                    t += 12L
                    val frac = s.toFloat() / steps
                    val x = x0 + (x1 - x0) * frac
                    val y = y0 + (y1 - y0) * frac
                    view.onTouchEvent(MotionEvent.obtain(downTime, t, MotionEvent.ACTION_MOVE, x, y, 0))
                }
            }
        }
        val (ex, ey) = centers.last()
        return Stroke(downTime, t, ex, ey)
    }

    private fun glideEnd(
        host: FeatureHost,
        stroke: Stroke,
    ) {
        host.main {
            val event =
                MotionEvent.obtain(stroke.downTime, stroke.time + 12L, MotionEvent.ACTION_UP, stroke.x, stroke.y, 0)
            host.controller.keyboard.onTouchEvent(event)
        }
    }

    /** A path through [word]'s key centers, for driving the controller's glide callbacks directly. */
    private fun pathThrough(
        word: String,
        centers: List<GlideKeyCenter>,
    ): List<GlidePoint> {
        val anchors = word.map { ch -> centers.first { it.ch == ch } }
        return buildList {
            for (i in 0 until anchors.lastIndex) {
                for (s in 0 until 6) {
                    val u = s / 6f
                    add(
                        GlidePoint(
                            anchors[i].x + (anchors[i + 1].x - anchors[i].x) * u,
                            anchors[i].y + (anchors[i + 1].y - anchors[i].y) * u,
                        ),
                    )
                }
            }
            add(GlidePoint(anchors.last().x, anchors.last().y))
        }
    }

    private fun learned(
        host: FeatureHost,
        word: String,
    ): Boolean =
        host.main2 {
            host.controller.englishNextWords
                .learnedWords()
                .any { it.display.equals(word, true) }
        }

    private fun withHost(block: (FeatureHost) -> Unit) {
        val host = FeatureHost(engine.backend(), schemaID = "songyan_pinyin")
        try {
            block(host)
        } finally {
            host.close()
            kotlinx.coroutines.runBlocking { host.backend.shutdown() }
        }
    }

    companion object {
        private lateinit var engine: DeployedEngine
        private lateinit var nonSongyanEngine: DeployedEngine

        @JvmStatic
        @BeforeClass
        fun deploy() {
            engine =
                DeployedEngine("glide-songyan", english = true) { source ->
                    val quanpin = java.io.File(source, "songyan_quanpin.schema.yaml")
                    val songyanPinyin = java.io.File(source, "songyan_pinyin.schema.yaml")
                    songyanPinyin.writeText(
                        quanpin.readText().replace("schema_id: songyan_quanpin", "schema_id: songyan_pinyin"),
                    )
                    val defaultYaml = java.io.File(source, "default.yaml")
                    defaultYaml.writeText(
                        defaultYaml.readText().replace("- schema: songyan_quanpin", "- schema: songyan_pinyin"),
                    )
                }
            nonSongyanEngine = DeployedEngine("glide-other", english = true)
        }

        @JvmStatic
        @AfterClass
        fun cleanUp() {
            if (::engine.isInitialized) engine.delete()
            if (::nonSongyanEngine.isInitialized) nonSongyanEngine.delete()
        }
    }
}
