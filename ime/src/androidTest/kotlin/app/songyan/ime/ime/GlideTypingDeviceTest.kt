package app.songyan.ime.ime

import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.songyan.ime.keyboard.support.ShiftState
import app.songyan.ime.layout.LayoutActionKind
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
        host.main {
            val view = host.controller.keyboard
            val (sx, sy) = centers.first()
            view.onTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, sx, sy, 0))
            var t = downTime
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
            val (ex, ey) = centers.last()
            t += 12L
            view.onTouchEvent(MotionEvent.obtain(downTime, t, MotionEvent.ACTION_UP, ex, ey, 0))
        }
        host.awaitIdle()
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
