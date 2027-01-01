package app.songyan.ime.voice

import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** Whether dictated text keeps its closing punctuation. [code] is the runtime's own value. */
enum class VoiceEnding(
    internal val code: Int,
) {
    OFF(0),

    /** Only on text longer than a short chat message. */
    LONG(1),
    ON(2),
}

/** Recognition by the installed model, as the voice source preference stores it. */
data class VoiceChoice(
    val polish: Boolean = false,
    /** Puts a space on each side of English inside Chinese text. */
    val spaced: Boolean = false,
    val ending: VoiceEnding = VoiceEnding.LONG,
) {
    val id: String
        get() =
            listOfNotNull(
                DEVICE,
                POLISH.takeIf { polish },
                SPACED.takeIf { spaced },
                ENDINGS[ending],
            ).joinToString(":")

    companion object {
        private const val DEVICE = "device"
        private const val POLISH = "polish"
        private const val SPACED = "spaced"

        // The default has no name of its own, so choices stored before it existed read the same.
        private val ENDINGS = mapOf(VoiceEnding.OFF to "ending-off", VoiceEnding.ON to "ending-on")

        fun fromId(id: String?): VoiceChoice? {
            val parts = id?.split(':') ?: return null
            if (parts.first() != DEVICE) return null
            return VoiceChoice(
                polish = POLISH in parts,
                spaced = SPACED in parts,
                ending = ENDINGS.entries.firstOrNull { it.value in parts }?.key ?: VoiceEnding.LONG,
            )
        }
    }
}

data class VoiceModel(
    val hasPolish: Boolean,
)

/** Distinct causes for a local voice model ZIP import failure. */
enum class VoiceInstallError {
    /** The ZIP archive is incomplete, corrupt, or contains unexpected/invalid entries. */
    INVALID_PACKAGE,

    /** The acoustic model or post-processing editor format is not supported by this version of Songyan. */
    UNSUPPORTED_MODEL,

    /** The selected file could not be opened or written to device storage. */
    STORAGE_OR_READ,
}

/** Typed [IOException] carrying the classified [error] for voice model installation failures. */
class VoiceInstallException(
    val error: VoiceInstallError,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/** The files that make up the voice model, shared by the download and the package import. */
object VoicePackage {
    const val MAX_FILE_BYTES = 768L * 1024 * 1024
    val requiredModelFiles = setOf("mandarin.syad", "voice.syav")
    val modelLimits =
        mapOf(
            "mandarin.syad" to MAX_FILE_BYTES,
            "voice.syav" to 4L * 1024 * 1024,
            "voice.sypost" to 32L * 1024 * 1024,
        )
}

internal class VoiceModels(
    private val root: File,
) {
    // Only this pointer changes during activation. An interrupted import leaves the old folder intact.
    private val pointer = root.resolve("selected")

    /** Install and remove delete the old folder, so a damaged pointer must never resolve to [root] itself. */
    fun current(): File? {
        if (!pointer.isFile) return null
        val name = pointer.readText()
        if (!name.startsWith(PREFIX) || '/' in name) return null
        return root.resolve(name).takeIf { it.isDirectory }
    }

    fun describe(dir: File): VoiceModel = VoiceModel(hasPolish = dir.resolve("voice.sypost").isFile)

    fun license(): String? {
        val dir = current() ?: return null
        val parts =
            listOf("NOTICE", "MODEL_LICENSE", "LICENSE")
                .mapNotNull { name ->
                    dir
                        .resolve(name)
                        .takeIf { it.isFile }
                        ?.readText()
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                }.distinct()
        return parts.joinToString("\n\n").ifEmpty { null }
    }

    fun install(
        source: InputStream,
        validate: (File, VoiceModel) -> Boolean,
    ): VoiceModel = installDirectory(populate = { dir -> unpack(source, dir) }, validate = validate)

    fun installDirectory(
        populate: (File) -> Unit,
        validate: (File, VoiceModel) -> Boolean,
    ): VoiceModel {
        root.mkdirs()
        val old = current()
        root.listFiles()?.filter { it != old && it.name.startsWith(PREFIX) }?.forEach { it.deleteRecursively() }
        val next = Files.createTempDirectory(root.toPath(), PREFIX).toFile()
        try {
            populate(next)
            verifyDirectory(next)
            val model = describe(next)
            if (!validate(next, model)) {
                throw VoiceInstallException(VoiceInstallError.UNSUPPORTED_MODEL, "Unsupported speech model")
            }
            val temporary = root.resolve("selected.new")
            temporary.writeText(next.name)
            Files.move(temporary.toPath(), pointer.toPath(), ATOMIC_MOVE)
        } catch (error: Throwable) {
            next.deleteRecursively()
            throw error
        }
        old?.deleteRecursively()
        return describe(next)
    }

    fun remove() {
        val old = current()
        Files.deleteIfExists(pointer.toPath())
        old?.deleteRecursively()
    }

    internal fun verifyDirectory(dir: File) {
        val seen =
            dir
                .listFiles()
                ?.filter { it.isFile }
                ?.map { it.name }
                ?.toSet()
                .orEmpty()
        for (name in seen) {
            val limit =
                limits[name]
                    ?: throw VoiceInstallException(
                        VoiceInstallError.INVALID_PACKAGE,
                        "Unexpected file in voice package",
                    )
            val length = dir.resolve(name).length()
            if (length <= 0L) {
                throw VoiceInstallException(VoiceInstallError.INVALID_PACKAGE, "Empty file in voice package")
            }
            if (length > limit) {
                throw VoiceInstallException(VoiceInstallError.INVALID_PACKAGE, "Voice model too large")
            }
        }
        val hasBase = seen.containsAll(VoicePackage.requiredModelFiles)
        val hasLicense = seen.containsAll(requiredLicenseFiles) || "LICENSE" in seen
        if (!hasBase || !hasLicense) {
            throw VoiceInstallException(VoiceInstallError.INVALID_PACKAGE, "Incomplete voice package")
        }
        if ("voice.sypost" in seen) {
            // The standalone editor has its own alphabet. Version one needs a separate text model.
            val header = ByteArray(8)
            try {
                DataInputStream(dir.resolve("voice.sypost").inputStream()).use { it.readFully(header) }
            } catch (error: EOFException) {
                throw VoiceInstallException(VoiceInstallError.INVALID_PACKAGE, "Incomplete voice package", error)
            }
            if (!header.contentEquals(byteArrayOf(83, 89, 80, 84, 2, 0, 0, 0))) {
                throw VoiceInstallException(VoiceInstallError.UNSUPPORTED_MODEL, "Unsupported editor")
            }
        }
    }

    private fun unpack(
        source: InputStream,
        dir: File,
    ) {
        val seen = mutableSetOf<String>()
        val buffer = ByteArray(128 * 1024)
        try {
            ZipInputStream(source.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name
                    val limit =
                        limits[name]
                            ?: throw VoiceInstallException(
                                VoiceInstallError.INVALID_PACKAGE,
                                "Unexpected file in voice package",
                            )
                    if (!seen.add(name)) {
                        throw VoiceInstallException(
                            VoiceInstallError.INVALID_PACKAGE,
                            "Duplicate file in voice package",
                        )
                    }
                    dir.resolve(name).outputStream().use { stream ->
                        var bytes = 0L
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            bytes += count
                            if (bytes > limit) {
                                throw VoiceInstallException(
                                    VoiceInstallError.INVALID_PACKAGE,
                                    "Voice model too large",
                                )
                            }
                            stream.write(buffer, 0, count)
                        }
                        if (bytes == 0L) {
                            throw VoiceInstallException(
                                VoiceInstallError.INVALID_PACKAGE,
                                "Empty file in voice package",
                            )
                        }
                    }
                    zip.closeEntry()
                }
            }
        } catch (error: ZipException) {
            throw VoiceInstallException(VoiceInstallError.INVALID_PACKAGE, "Invalid voice package archive", error)
        }
    }

    internal companion object {
        private const val PREFIX = "model-"
        val requiredLicenseFiles = setOf("MODEL_LICENSE", "NOTICE")
        val limits =
            VoicePackage.modelLimits +
                mapOf(
                    "NOTICE" to 65536L,
                    "MODEL_LICENSE" to 65536L,
                    "LICENSE" to 65536L,
                    "profile.json" to 65536L,
                )
    }
}
