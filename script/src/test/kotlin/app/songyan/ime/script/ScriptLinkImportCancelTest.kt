package app.songyan.ime.script

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

/** Verifies [LinkImportCoordinator] token cancellation and active connection disconnect. */
class ScriptLinkImportCancelTest {
    private class StubConnection : HttpURLConnection(URL("https://example.com/slow.js")) {
        var disconnected = false

        override fun connect() = Unit

        override fun disconnect() {
            disconnected = true
        }

        override fun usingProxy(): Boolean = false
    }

    @Test
    fun cancellingActiveTokenDisconnectsAndMarksCancelled() {
        val coordinator = LinkImportCoordinator()
        val connection = StubConnection()

        coordinator.begin("req-1")
        coordinator.setConnection(connection)
        assertFalse(coordinator.isCancelled("req-1"))

        coordinator.cancel("req-1")

        assertTrue(connection.disconnected)
        assertTrue(coordinator.isCancelled("req-1"))

        coordinator.finish("req-1")
        assertFalse(coordinator.isCancelled("req-1"))
    }

    @Test
    fun cancellingBeforeBeginMarksTokenCancelledUntilFinish() {
        val coordinator = LinkImportCoordinator()

        coordinator.cancel("req-early")
        coordinator.begin("req-early")

        assertTrue(coordinator.isCancelled("req-early"))
        coordinator.finish("req-early")
        assertFalse(coordinator.isCancelled("req-early"))
    }

    @Test
    fun cancellingAnotherTokenLeavesActiveConnectionAlone() {
        val coordinator = LinkImportCoordinator()
        val connection = StubConnection()

        coordinator.begin("req-1")
        coordinator.setConnection(connection)
        coordinator.cancel("req-other")

        assertFalse(connection.disconnected)
        assertFalse(coordinator.isCancelled("req-1"))
    }

    @Test
    fun cancelAllDisconnectsActiveConnection() {
        val coordinator = LinkImportCoordinator()
        val connection = StubConnection()

        coordinator.begin("req-1")
        coordinator.setConnection(connection)
        coordinator.cancelAll()

        assertTrue(connection.disconnected)
        assertTrue(coordinator.isCancelled("req-1"))
    }
}
