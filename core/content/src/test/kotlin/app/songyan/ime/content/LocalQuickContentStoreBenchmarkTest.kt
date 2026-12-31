package app.songyan.ime.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.measureNanoTime

/**
 * JVM benchmark comparing baseline (pre-fix) vs post-fix clipboard capture I/O and wall-clock time
 * with 100 phrases and 200 clipboard entries near [LocalQuickContentStore.MAXIMUM_CLIPBOARD_FILE_BYTES].
 */
class LocalQuickContentStoreBenchmarkTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun seedStore(directory: Path): LocalQuickContentStore {
        val store = LocalQuickContentStore(directory)
        store.setClipboardEnabled(true)
        store.setClipboardLimit(LocalQuickContentStore.MAX_HISTORY_LIMIT)
        val phraseBody = "p".repeat(1800)
        for (index in 0 until LocalQuickContentStore.MAXIMUM_PHRASES) {
            store.savePhrase(CommonPhrase(text = "phrase-$index-$phraseBody", shortcut = "p$index"))
        }
        // Quotes escape to `\"` in JSON, bringing 200 entries near MAXIMUM_CLIPBOARD_FILE_BYTES (~1.6 MiB).
        val clipBody = "\"".repeat(3800)
        for (index in 0 until LocalQuickContentStore.MAX_HISTORY_LIMIT) {
            assertTrue(store.recordExplicitPaste("seed-$index-$clipBody"))
        }
        return store
    }

    @Test
    fun benchmarkClipboardCapturesReduceReadsWritesAndRuntimeByAtLeastHalf() {
        val warmupDirBaseline = temporary.newFolder("warmup-baseline").toPath()
        val warmupDirFixed = temporary.newFolder("warmup-fixed").toPath()
        val baselineDir = temporary.newFolder("baseline").toPath()
        val fixedDir = temporary.newFolder("fixed").toPath()

        val warmupBaseline = seedStore(warmupDirBaseline)
        val warmupFixed = seedStore(warmupDirFixed)
        val baselineStore = seedStore(baselineDir)
        val fixedStore = seedStore(fixedDir)

        val clipBody = "\"".repeat(3800)
        val warmupClips = (0 until 5).map { "warm-$it-$clipBody" }
        val measuredClips = (0 until 100).map { "cap-$it-$clipBody" }

        val baselineContentBytes = Files.readAllBytes(baselineStore.contentFile)
        val warmupContentBytes = Files.readAllBytes(warmupBaseline.contentFile)

        // Warm up JIT for both paths before measuring.
        for (clip in warmupClips) {
            runBaselineCapture(warmupBaseline, clip, warmupContentBytes)
            runPostFixCapture(warmupFixed, clip)
        }

        var baselineTotalReads = 0
        var baselineClipboardReads = 0
        var baselineWrites = 0
        val baselineNanos =
            try {
                BoundedFile.onRead = { path ->
                    baselineTotalReads++
                    if (path.fileName?.toString() == LocalQuickContentStore.CLIPBOARD_FILE_NAME) {
                        baselineClipboardReads++
                    }
                }
                BoundedFile.onWrite = { baselineWrites++ }
                measureNanoTime {
                    for (clip in measuredClips) {
                        runBaselineCapture(baselineStore, clip, baselineContentBytes)
                    }
                }
            } finally {
                BoundedFile.onRead = null
                BoundedFile.onWrite = null
            }

        var fixedTotalReads = 0
        var fixedClipboardReads = 0
        var fixedWrites = 0
        val fixedNanos =
            try {
                BoundedFile.onRead = { path ->
                    fixedTotalReads++
                    if (path.fileName?.toString() == LocalQuickContentStore.CLIPBOARD_FILE_NAME) {
                        fixedClipboardReads++
                    }
                }
                BoundedFile.onWrite = { fixedWrites++ }
                measureNanoTime {
                    for (clip in measuredClips) {
                        runPostFixCapture(fixedStore, clip)
                    }
                }
            } finally {
                BoundedFile.onRead = null
                BoundedFile.onWrite = null
            }

        val clipboardReadReduction = 1.0 - (fixedClipboardReads.toDouble() / baselineClipboardReads.toDouble())
        val totalReadReduction = 1.0 - (fixedTotalReads.toDouble() / baselineTotalReads.toDouble())
        val writeReduction = 1.0 - (fixedWrites.toDouble() / baselineWrites.toDouble())
        val runtimeReduction = 1.0 - (fixedNanos.toDouble() / baselineNanos.toDouble())

        println(
            "Clipboard capture benchmark (100 captures, 100 phrases, 200 entries):\n" +
                "  Baseline: ${baselineNanos / 1_000_000} ms, totalReads=$baselineTotalReads, " +
                "clipboardReads=$baselineClipboardReads, writes=$baselineWrites\n" +
                "  Post-fix: ${fixedNanos / 1_000_000} ms, totalReads=$fixedTotalReads, " +
                "clipboardReads=$fixedClipboardReads, writes=$fixedWrites\n" +
                "  Reductions: clipboardReads=${"%.1f".format(clipboardReadReduction * 100)}%, " +
                "totalReads=${"%.1f".format(totalReadReduction * 100)}%, " +
                "writes=${"%.1f".format(writeReduction * 100)}%, " +
                "runtime=${"%.1f".format(runtimeReduction * 100)}%",
        )

        assertEquals(400, baselineClipboardReads)
        assertEquals(100, fixedClipboardReads)
        assertEquals(200, baselineWrites)
        assertEquals(100, fixedWrites)
        assertTrue(
            "Expected >= 50% reduction in clipboard read passes, got ${clipboardReadReduction * 100}%",
            clipboardReadReduction >= 0.50,
        )
        assertTrue(
            "Expected >= 50% reduction in total file reads, got ${totalReadReduction * 100}%",
            totalReadReduction >= 0.50,
        )
        assertTrue(
            "Expected >= 50% reduction in atomic writes, got ${writeReduction * 100}%",
            writeReduction >= 0.50,
        )
        assertTrue(
            "Expected >= 50% reduction in wall-clock runtime, got ${runtimeReduction * 100}% " +
                "(baseline=${baselineNanos / 1_000_000}ms, fixed=${fixedNanos / 1_000_000}ms)",
            runtimeReduction >= 0.50,
        )
    }

    /**
     * Simulates the exact pre-fix capture sequence:
     * 1. `repository.refresh()` -> full `read()`
     * 2. `recordExplicitPaste` pre-lock `read()`
     * 3. locked `load()` + atomic write of `clipboard.json` + unconditional atomic write of `content.json`
     * 4. `QuickContentRepository` post-write `read()`
     */
    private fun runBaselineCapture(
        store: LocalQuickContentStore,
        text: String,
        contentBytes: ByteArray,
    ) {
        assertTrue(store.read().clipboardEnabled)
        assertTrue(store.read().clipboardEnabled)
        assertTrue(store.recordExplicitPaste(text))
        BoundedFile.writeAtomically(store.contentFile, contentBytes)
        store.read()
    }

    /** Runs the post-fix capture sequence: settings-only check + state-returning capture with dirty-only write. */
    private fun runPostFixCapture(
        store: LocalQuickContentStore,
        text: String,
    ) {
        assertTrue(store.readClipboardEnabled())
        val updated = store.recordCapturedClipboardTextReturningState(text, isSensitive = false)
        assertTrue(updated != null)
    }
}
