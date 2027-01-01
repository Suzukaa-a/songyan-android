package app.songyan.ime.appearance

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class AppearanceSinglePassTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun documentValidatesOnceAndSnapshotDecodesWithoutReencoding() {
        val text =
            AppearanceSinglePassTest::class.java
                .getResource("/ios-interop/v2-image${AppearanceDocument.FILE_EXTENSION}")!!
                .readText()
        val inspectCalls = mutableListOf<Boolean>()
        BackgroundImage.inspectHookForTest = { verifyContent -> inspectCalls += verifyContent }
        try {
            val decoded = AppearanceDocument.decode(text, verifyImage = true)
            assertEquals(listOf(true), inspectCalls)

            val directory = temporary.newFolder("snapshot").toPath()
            val store = AppearanceStore(directory.toString())
            store.apply(decoded)

            inspectCalls.clear()
            val snapshot = store.readSnapshot()
            assertEquals(decoded.id, snapshot.selectedID)
            assertEquals(decoded, snapshot.document)
            assertEquals(listOf(false), inspectCalls)

            // Snapshot decoding still rejects unknown top-level fields and identity mismatches.
            val active = directory.resolve(AppearanceStore.ACTIVE_FILE_NAME)
            val validObj = Json.parseToJsonElement(Files.readString(active)).jsonObject
            val withUnknown =
                buildJsonObject {
                    for ((k, v) in validObj) put(k, v)
                    put("unexpected", JsonPrimitive("nope"))
                }
            Files.writeString(active, withUnknown.toString())
            assertEquals(
                AppearanceErrorCode.UNKNOWN_FIELD,
                assertFailsWith<AppearanceError> { store.readSnapshot() }.code,
            )

            val mismatched =
                buildJsonObject {
                    put("selectedID", JsonPrimitive("other-id"))
                    put("document", validObj["document"]!!)
                }
            Files.writeString(active, mismatched.toString())
            assertEquals(
                AppearanceErrorCode.INCONSISTENT_SNAPSHOT,
                assertFailsWith<AppearanceError> { store.readSnapshot() }.code,
            )
        } finally {
            BackgroundImage.inspectHookForTest = null
        }
    }
}
