package app.songyan.ime.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class VoiceModelsTest {
    @get:Rule
    val root = TemporaryFolder()

    private val base = listOf("mandarin.syad", "voice.syav", "MODEL_LICENSE", "NOTICE")

    @Test
    fun rejectedReplacementLeavesTheWorkingVoiceAvailable() {
        val models = VoiceModels(root.newFolder())
        assertEquals(VoiceModel(false), models.install(archive(base)) { _, _ -> true })
        val installed = models.current()
        for (bad in listOf(base + "../outside", base + "voice.syat", base.drop(1))) {
            assertThrows(IOException::class.java) { models.install(archive(bad)) { _, _ -> true } }
        }
        assertThrows(IOException::class.java) {
            models.install(archive(base)) { _, _ -> false }
        }
        assertEquals(installed, models.current())
        assertFalse(root.root.resolve("outside").exists())
        val polishing = models.install(archive(base + "voice.sypost")) { _, _ -> true }
        assertEquals(VoiceModel(true), polishing)
        assertEquals(polishing, models.describe(requireNotNull(models.current())))
        assertFalse(requireNotNull(installed).exists())
        models.remove()
        assertNull(models.current())
    }

    @Test
    fun licenseFollowsTheInstalledModel() {
        val models = VoiceModels(root.newFolder())
        assertNull(models.license())
        models.install(archive(base, "First model")) { _, _ -> true }
        assertEquals("First model\n\nLicense terms", models.license())
        models.install(archive(base, "New model")) { _, _ -> true }
        assertEquals("New model\n\nLicense terms", models.license())
        models.remove()
        assertNull(models.license())
    }

    @Test
    fun onlyAnExplicitDeviceSelectionEnablesTheEditor() {
        assertNull(VoiceChoice.fromId("addon:voice"))
        assertNull(VoiceChoice.fromId("script"))
        assertNull(VoiceChoice.fromId("devices"))
        for (polish in listOf(true, false)) {
            for (spaced in listOf(true, false)) {
                for (ending in VoiceEnding.entries) {
                    val choice = VoiceChoice(polish, spaced, ending)
                    assertEquals(choice, VoiceChoice.fromId(choice.id))
                }
            }
        }
        // Choices stored before the closing punctuation could be chosen.
        assertEquals(VoiceChoice(polish = true, spaced = true), VoiceChoice.fromId("device:polish:spaced"))
        assertEquals("device:polish", VoiceChoice(polish = true).id)
    }

    @Test
    fun anAlternativeKeepsOnlyItsOwnPartOfTheFormattedSentence() {
        val capitals = { text: String -> text.replace("api", "API") }
        assertEquals("API", replacementInSentence("请调用RPI接口。", 3, 6, "api", capitals))
        assertEquals("app", replacementInSentence("这个诶好。", 2, 3, "app") { it.replace("app", " app ") })
        // A format that touches the rest of the sentence would shift the choice.
        assertEquals("api", replacementInSentence("查 x 接口", 2, 3, "api") { it.replace(" ", "") })
        assertEquals("api", replacementInSentence("短", 0, 9, "api", capitals))
    }

    @Test
    fun installDirectoryAcceptsLicenseFileAndSwapsAtomically() {
        val models = VoiceModels(root.newFolder())
        val installed =
            models.installDirectory(
                populate = { dir ->
                    dir.resolve("mandarin.syad").writeBytes(byteArrayOf(1))
                    dir.resolve("voice.syav").writeBytes(byteArrayOf(2))
                    dir.resolve("voice.sypost").writeBytes(byteArrayOf(83, 89, 80, 84, 2, 0, 0, 0))
                    dir.resolve("LICENSE").writeText("AGPL-3.0-only")
                },
                validate = { _, _ -> true },
            )
        assertEquals(VoiceModel(true), installed)
        assertEquals("AGPL-3.0-only", models.license())
    }

    private fun archive(
        names: List<String>,
        notice: String = "Model credits",
    ) = ByteArrayOutputStream()
        .apply {
            ZipOutputStream(this).use { zip ->
                for (name in names) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(
                        when (name) {
                            "voice.sypost" -> byteArrayOf(83, 89, 80, 84, 2, 0, 0, 0)
                            "NOTICE" -> notice.encodeToByteArray()
                            "MODEL_LICENSE" -> "License terms".encodeToByteArray()
                            else -> byteArrayOf(1)
                        },
                    )
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        .inputStream()

    /** A pointer cut short by a crash used to resolve to the voice folder, and the next change deleted all of it. */
    @Test
    fun aDamagedPointerNeverReachesOutsideTheModelFolders() {
        val folder = root.newFolder()
        val models = VoiceModels(folder)
        val kept = folder.resolve("kept").apply { writeText("x") }
        for (damaged in listOf("", ".", "..", "model-/..", "kept")) {
            folder.resolve("selected").writeText(damaged)
            assertNull(damaged, models.current())
        }
        models.install(archive(base)) { _, _ -> true }
        folder.resolve("selected").writeText("")
        models.remove()
        assertEquals("x", kept.readText())
    }

    @Test
    fun installClassifiesInvalidPackageAndUnsupportedModelErrors() {
        val models = VoiceModels(root.newFolder())

        val incomplete =
            assertThrows(VoiceInstallException::class.java) {
                models.install(archive(base.drop(1))) { _, _ -> true }
            }
        assertEquals(VoiceInstallError.INVALID_PACKAGE, incomplete.error)

        val unexpected =
            assertThrows(VoiceInstallException::class.java) {
                models.install(archive(base + "unexpected.bin")) { _, _ -> true }
            }
        assertEquals(VoiceInstallError.INVALID_PACKAGE, unexpected.error)

        val unsupportedModel =
            assertThrows(VoiceInstallException::class.java) {
                models.install(archive(base)) { _, _ -> false }
            }
        assertEquals(VoiceInstallError.UNSUPPORTED_MODEL, unsupportedModel.error)

        val badEditor =
            ByteArrayOutputStream()
                .apply {
                    ZipOutputStream(this).use { zip ->
                        for (name in base + "voice.sypost") {
                            zip.putNextEntry(ZipEntry(name))
                            zip.write(
                                when (name) {
                                    "voice.sypost" -> byteArrayOf(83, 89, 80, 84, 1, 0, 0, 0)
                                    else -> byteArrayOf(1)
                                },
                            )
                            zip.closeEntry()
                        }
                    }
                }.toByteArray()
                .inputStream()
        val unsupportedEditor =
            assertThrows(VoiceInstallException::class.java) {
                models.install(badEditor) { _, _ -> true }
            }
        assertEquals(VoiceInstallError.UNSUPPORTED_MODEL, unsupportedEditor.error)
    }
}
