package app.songyan.ime.audio

import java.io.File

/** Interrupted takes left by older app versions. New recordings never write to this directory. */
internal object VoiceTakeFiles {
    const val DIRECTORY = "voice"

    private const val PREFIX = "take-"
    private const val SUFFIX = ".wav"

    /** Deletes takes an earlier, killed process left behind; returns how many files went. */
    fun prune(directory: File): Int {
        val files = directory.listFiles() ?: return 0
        var removed = 0
        for (file in files) {
            if (!file.isFile) continue
            if (!file.name.startsWith(PREFIX) || !file.name.endsWith(SUFFIX)) continue
            if (file.delete()) removed += 1
        }
        return removed
    }
}
