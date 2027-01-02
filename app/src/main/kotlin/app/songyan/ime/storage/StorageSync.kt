package app.songyan.ime.storage

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** Durability barrier hook used by [GenerationPublisher] and [PrebuiltResourceStore]. */
internal interface StorageSync {
    fun syncFile(
        file: File,
        output: FileOutputStream,
    )

    fun syncDirectory(dir: File)

    companion object {
        val DEFAULT: StorageSync =
            object : StorageSync {
                override fun syncFile(
                    file: File,
                    output: FileOutputStream,
                ) {
                    output.fd.sync()
                }

                override fun syncDirectory(dir: File) {
                    try {
                        FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
                    } catch (_: IOException) {
                        // Some file systems refuse to open a directory for sync; file contents are synced above.
                    }
                }
            }
    }
}
