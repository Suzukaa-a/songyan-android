package app.songyan.ime.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class VoiceManifestTest {
    private val hash = "A".repeat(64)

    private fun entry(
        name: String,
        bytes: String = "10",
        sha256: String = hash,
    ) = "\"$name\": {\"bytes\": $bytes, \"sha256\": \"$sha256\"}"

    private fun manifest(vararg entries: String) = "{\"format_version\": 1, \"files\": {${entries.joinToString()}}}"

    @Test
    fun theLargestFileIsFetchedLast() {
        val files =
            VoiceModelDownloadGatewayImpl.parseManifest(
                manifest(entry("mandarin.syad", "900"), entry("voice.syav"), entry("voice.sypost", "50")),
            )
        assertEquals(listOf("voice.syav", "voice.sypost", "mandarin.syad"), files.map { it.name })
        assertEquals(hash.lowercase(), files.first().sha256)
    }

    @Test
    fun anythingUnexpectedIsRefused() {
        val model = entry("mandarin.syad")
        val bad =
            listOf(
                "",
                "[]",
                "{}",
                manifest(model),
                manifest(model, entry("voice.syav"), entry("../outside")),
                manifest(model, entry("voice.syav", bytes = "0")),
                manifest(model, entry("voice.syav", bytes = "99999999999")),
                manifest(model, entry("voice.syav", bytes = "\"many\"")),
                manifest(model, entry("voice.syav", sha256 = "abc")),
            )
        for (json in bad) {
            assertThrows(json, IOException::class.java) { VoiceModelDownloadGatewayImpl.parseManifest(json) }
        }
    }
}
