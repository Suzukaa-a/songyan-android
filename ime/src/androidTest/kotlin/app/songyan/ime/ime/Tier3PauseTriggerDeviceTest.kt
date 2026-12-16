package app.songyan.ime.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.songyan.ime.keyboard.engine.EngineBackend
import app.songyan.ime.keyboard.engine.EngineSnapshot
import app.songyan.ime.layout.LayoutAction
import app.songyan.ime.layout.LayoutActionKind
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Verifies the 100 ms typing-pause trigger for on-demand Tier-3 neural refinement in `:ime`:
 * fires once after a settled composing pause, cancels on backspace / commit / view hide, and
 * stays completely suppressed in password and no-personalized-learning editors.
 */
@RunWith(AndroidJUnit4::class)
class Tier3PauseTriggerDeviceTest {
    private class ObservingTier3Backend(
        private val delegate: EngineBackend,
        override val supportsOnDemandTier3: Boolean = true,
        override val isNativeImeActive: Boolean = false,
    ) : EngineBackend by delegate {
        val properties = CopyOnWriteArrayList<Pair<String, String>>()

        override suspend fun setProperty(
            name: String,
            value: String,
        ): EngineSnapshot? {
            properties += name to value
            return delegate.setProperty(name, value)
        }
    }

    private fun withHost(
        supportsOnDemandTier3: Boolean = true,
        isNativeImeActive: Boolean = false,
        block: (FeatureHost, ObservingTier3Backend) -> Unit,
    ) {
        val backend =
            ObservingTier3Backend(
                delegate = engine.backend(),
                supportsOnDemandTier3 = supportsOnDemandTier3,
                isNativeImeActive = isNativeImeActive,
            )
        val host = FeatureHost(backend)
        try {
            block(host, backend)
        } finally {
            host.close()
            kotlinx.coroutines.runBlocking { backend.shutdown() }
        }
    }

    @Test
    fun firesOnceAfterTypingPauseWhileComposing() =
        withHost { host, backend ->
            host.start()
            host.main {
                host.controller.tier3PauseDelayMs = 150L
                for (ch in "nihao") {
                    host.controller.enqueueKey(LayoutAction(LayoutActionKind.CODE, ch.toString()))
                }
            }
            assertTrue(host.await { backend.properties.isNotEmpty() })
            Thread.sleep(250L)
            host.awaitIdle()

            assertEquals(1, backend.properties.size)
            assertEquals(TIER3_TRIGGER_PROPERTY, backend.properties[0].first)
            assertEquals("1", backend.properties[0].second)
        }

    @Test
    fun backspaceWhileComposingReschedulesAndEmptyOrWindowHideCancelsPauseTrigger() =
        withHost { host, backend ->
            host.start()
            host.main {
                host.controller.tier3PauseDelayMs = 250L
                for (ch in "ni") {
                    host.controller.enqueueKey(LayoutAction(LayoutActionKind.CODE, ch.toString()))
                }
            }
            host.awaitIdle()
            backend.properties.clear()
            host.tapControl(ControlKey.DELETE)
            // Still composing "n": backspace must keep LM Tier-3 active after the pause.
            assertTrue(
                "backspace while composing must reschedule Tier-3 trigger",
                host.await { backend.properties.isNotEmpty() },
            )
            backend.properties.clear()

            // Deleting the last composing character leaves no composition: no Tier-3 trigger fires.
            host.tapControl(ControlKey.DELETE)
            Thread.sleep(350L)
            host.awaitIdle()
            assertTrue("emptying composition via backspace must not fire Tier-3 trigger", backend.properties.isEmpty())

            host.main {
                host.controller.tier3PauseDelayMs = 400L
                for (ch in "hao") {
                    host.controller.enqueueKey(LayoutAction(LayoutActionKind.CODE, ch.toString()))
                }
            }
            host.awaitIdle()
            host.main { host.controller.onWindowHidden() }
            Thread.sleep(500L)
            host.awaitIdle()
            assertTrue("onWindowHidden must cancel pending pause trigger", backend.properties.isEmpty())
        }

    @Test
    fun neverFiresInPasswordOrNoPersonalizedLearningEditors() =
        withHost { host, backend ->
            host.start(
                inputType = InputType.TYPE_CLASS_TEXT,
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
            )
            host.main { host.controller.tier3PauseDelayMs = 60L }
            host.type("nihao")
            Thread.sleep(200L)
            host.awaitIdle()
            assertTrue("no-personalized-learning must suppress Tier-3 trigger", backend.properties.isEmpty())

            host.start(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            host.main { host.controller.tier3PauseDelayMs = 60L }
            host.type("nihao")
            Thread.sleep(200L)
            host.awaitIdle()
            assertTrue("password field must suppress Tier-3 trigger", backend.properties.isEmpty())
        }

    @Test
    fun backspaceNeverFiresTier3WhenNativeImeIsActive() =
        withHost(supportsOnDemandTier3 = false, isNativeImeActive = true) { host, backend ->
            host.start()
            host.main {
                host.controller.tier3PauseDelayMs = 60L
                for (ch in "nihao") {
                    host.controller.enqueueKey(LayoutAction(LayoutActionKind.CODE, ch.toString()))
                }
            }
            host.awaitIdle()
            host.tapControl(ControlKey.DELETE)
            Thread.sleep(220L)
            host.awaitIdle()
            assertTrue(
                "Backspace must never schedule librime Tier-3 trigger while native songyan_ime is active",
                backend.properties.isEmpty(),
            )
        }

    private companion object {
        private lateinit var engine: DeployedEngine

        @BeforeClass
        @JvmStatic
        fun deploy() {
            engine = DeployedEngine("tier3-pause", english = false)
        }

        @AfterClass
        @JvmStatic
        fun cleanUp() {
            engine.delete()
        }
    }
}
