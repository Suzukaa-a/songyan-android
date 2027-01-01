package app.songyan.ime.appearance

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

/**
 * Regression tests for single-pass snapshot decoding, single image verification on document decode,
 * and targeted ID lookups in [AppearanceStore].
 */
class AppearanceSinglePassAndLookupTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun fixture(name: String): String =
        AppearanceSinglePassAndLookupTest::class.java
            .getResource("/ios-interop/$name${AppearanceDocument.FILE_EXTENSION}")!!
            .readText()

    @Test
    fun documentDecodeVerifiesImageOncePerImageBackedTheme() {
        val text = fixture("v2-image")
        val calls = mutableListOf<Boolean>()
        BackgroundImage.inspectHookForTest = { verifyContent -> calls += verifyContent }
        try {
            val decoded = AppearanceDocument.decode(text, verifyImage = true)
            assertEquals(2, decoded.formatVersion)
            assertEquals(listOf(true), calls)

            calls.clear()
            val decodedUnverified = AppearanceDocument.decode(text, verifyImage = false)
            assertEquals(decoded, decodedUnverified)
            assertEquals(listOf(false), calls)
        } finally {
            BackgroundImage.inspectHookForTest = null
        }
    }

    @Test
    fun decodeSnapshotRejectsUnknownFieldsMismatchedIdentitiesAndOversizedFilesWithoutReencoding() {
        val directory = temporary.newFolder("snapshot-checks").toPath()
        val store = AppearanceStore(directory.toString())
        val imageDoc = AppearanceDocument.decode(fixture("v2-image"))
        store.apply(imageDoc)

        val active = directory.resolve(AppearanceStore.ACTIVE_FILE_NAME)
        val validText = Files.readString(active)

        // Valid snapshot decodes with verifyContent = false (no base64 payload re-decode) and exactly once.
        val inspectCalls = mutableListOf<Boolean>()
        BackgroundImage.inspectHookForTest = { verifyContent -> inspectCalls += verifyContent }
        try {
            val snapshot = store.readSnapshot()
            assertEquals(imageDoc.id, snapshot.selectedID)
            assertEquals(imageDoc, snapshot.document)
            assertEquals(listOf(false), inspectCalls)
        } finally {
            BackgroundImage.inspectHookForTest = null
        }

        val validObj = Json.parseToJsonElement(validText).jsonObject

        // Unknown top-level snapshot field is rejected.
        val withUnknownTopLevel =
            buildJsonObject {
                for ((k, v) in validObj) put(k, v)
                put("unexpected", JsonPrimitive("nope"))
            }
        Files.writeString(active, withUnknownTopLevel.toString())
        val topError = assertFailsWith<AppearanceError> { store.readSnapshot() }
        assertEquals(AppearanceErrorCode.UNKNOWN_FIELD, topError.code)
        assertEquals(AppearanceSnapshotSource.SYSTEM_DEFAULT, store.read().source)

        // Unknown nested field inside embedded document is rejected.
        val docObj = validObj["document"]!!.jsonObject
        val docWithUnknown =
            buildJsonObject {
                for ((k, v) in docObj) put(k, v)
                put("extraDocField", JsonPrimitive(1))
            }
        val withUnknownDocField =
            buildJsonObject {
                put("selectedID", validObj["selectedID"]!!)
                put("document", docWithUnknown)
            }
        Files.writeString(active, withUnknownDocField.toString())
        val docError = assertFailsWith<AppearanceError> { store.readSnapshot() }
        assertEquals(AppearanceErrorCode.UNKNOWN_FIELD, docError.code)
        assertEquals(AppearanceSnapshotSource.SYSTEM_DEFAULT, store.read().source)

        // Mismatched selectedID is rejected.
        val mismatchedSelected =
            buildJsonObject {
                put("selectedID", JsonPrimitive("other-id"))
                put("document", docObj)
            }
        Files.writeString(active, mismatchedSelected.toString())
        val mismatchError = assertFailsWith<AppearanceError> { store.readSnapshot() }
        assertEquals(AppearanceErrorCode.INCONSISTENT_SNAPSHOT, mismatchError.code)

        // Mismatched skin.id inside document is rejected.
        val badSkin =
            buildJsonObject {
                for ((k, v) in docObj["skin"]!!.jsonObject) {
                    put(k, if (k == "id") JsonPrimitive("wrong-skin-id") else v)
                }
            }
        val mismatchedSkinDoc =
            buildJsonObject {
                for ((k, v) in docObj) {
                    put(k, if (k == "skin") badSkin else v)
                }
            }
        val mismatchedSkinSnapshot =
            buildJsonObject {
                put("selectedID", validObj["selectedID"]!!)
                put("document", mismatchedSkinDoc)
            }
        Files.writeString(active, mismatchedSkinSnapshot.toString())
        val skinMismatchError = assertFailsWith<AppearanceError> { store.readSnapshot() }
        assertEquals(AppearanceErrorCode.IDENTITY_MISMATCH, skinMismatchError.code)

        // Non-object JSON is rejected.
        Files.writeString(active, "[1, 2, 3]")
        val nonObjectError = assertFailsWith<AppearanceError> { store.readSnapshot() }
        assertEquals(AppearanceErrorCode.MALFORMED_JSON, nonObjectError.code)

        // Oversized snapshot is rejected.
        val padding = AppearanceStore.SNAPSHOT_MAX_BYTES - validText.encodeToByteArray().size + 1
        val oversized = validText + " ".repeat(padding)
        Files.writeString(active, oversized)
        val oversizeError = assertFailsWith<AppearanceError> { store.readSnapshot() }
        assertEquals(AppearanceErrorCode.OVERSIZE, oversizeError.code)
        assertEquals(AppearanceSnapshotSource.SYSTEM_DEFAULT, store.read().source)
    }

    @Test
    fun readByIdAndExistsHandleBuiltInsUserThemesTraversalAndUnrelatedCorruptFiles() {
        val directory = temporary.newFolder("targeted-lookup").toPath()
        val store = AppearanceStore(directory.toString())

        // Built-ins resolve without any user files on disk.
        assertTrue(store.exists(AppearanceDocument.SYSTEM_DEFAULT_ID))
        assertTrue(store.exists(AppearancePresets.SONGYAN_ID))
        assertEquals(AppearanceDocument.systemDefault, store.readById(AppearanceDocument.SYSTEM_DEFAULT_ID))
        assertEquals(AppearancePresets.androidDefault, store.readById(AppearancePresets.SONGYAN_ID))

        // Save one valid user theme and plant an unrelated corrupt file.
        val user = AppearanceDocument.create(id = "user-one", name = "User One").normalized()
        store.save(user)
        Files.writeString(directory.resolve("corrupt-other" + AppearanceDocument.FILE_EXTENSION), "{not json")

        assertTrue(store.exists("user-one"))
        assertEquals(user, store.readById("user-one"))

        // Missing and unsafe IDs return false / null safely.
        for (bad in listOf("missing", "", "../victim", "a/b", "a\\b")) {
            assertFalse(store.exists(bad), bad)
            assertNull(store.readById(bad), bad)
        }

        // Direct JsonObject decode overload rejects invalid id characters.
        val badIdJson =
            Json.parseToJsonElement(
                user.encode().replace("\"user-one\"", "\"bad/id\""),
            ) as JsonObject
        val error = assertFailsWith<AppearanceError> { AppearanceDocument.decode(badIdJson) }
        assertEquals(AppearanceErrorCode.INVALID_VALUE, error.code)
    }
}
