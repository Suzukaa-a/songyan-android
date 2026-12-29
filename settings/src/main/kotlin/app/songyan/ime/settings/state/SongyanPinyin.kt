package app.songyan.ime.settings.state

import app.songyan.ime.packages.ModelRuntimeReceipt
import app.songyan.ime.packages.SongyanPinyinSettings

/**
 * Current `songyan-pinyin` settings together with which feature groups the user's own
 * `.custom.yaml` explicitly controls (so the app never overwrites hand-written rules).
 */
data class SongyanPinyinSnapshot(
    val settings: SongyanPinyinSettings = SongyanPinyinSettings.DEFAULT,
    val userOwned: Set<SongyanPinyinSettings.FeatureGroup> = emptySet(),
    /** Canonical file names of locally installed grammar models present on disk. */
    val installedGrammarFiles: Set<String> = emptySet(),
    /** Canonical file names of locally installed neural language models present on disk. */
    val installedNeuralFiles: Set<String> = emptySet(),
    /** Total bytes occupied on disk by app-managed models for `songyan-pinyin`. */
    val downloadedManagedBytes: Long = 0L,
    /** True when the active non-OFF tier is running a superseded legacy file or lacks required files. */
    val upgradePending: Boolean = false,
    /** Whether the installed `songyan-pinyin` package ships `songyan_pinyin_yue.dict.yaml`. */
    val cantoneseLexiconSupported: Boolean = true,
    /** Latest cross-process model load receipt recorded by the IME process, if any. */
    val runtimeReceipt: ModelRuntimeReceipt? = null,
)

/**
 * Bridge the settings UI uses to read and save dedicated `songyan-pinyin` preferences.
 * Non-`songyan-pinyin` schemes never enter this gateway.
 */
interface SongyanPinyinGateway {
    val available: Boolean

    suspend fun load(
        sourceId: String,
        schemaIds: List<String>,
    ): SongyanPinyinSnapshot?

    suspend fun save(
        sourceId: String,
        settings: SongyanPinyinSettings,
    ): FeatureChangeResult

    /**
     * Switches `songyan-pinyin` to [tier], downloading only missing required model files (reusing
     * already-installed files such as `songyan_gram_12m.sygr`), binding models across canonical
     * `songyan-pinyin` schemas, persisting [tier], and redeploying when [sourceId] is active.
     */
    suspend fun applyPerformanceTier(
        sourceId: String,
        tier: SongyanPinyinSettings.PerformanceTier,
        progress: (TransferProgress) -> Unit = {},
    ): FeatureChangeResult = FeatureChangeResult.Failure(null)

    /**
     * Repairs the active [tier] by optionally forcing a fresh download of all required model files
     * (replacing any corrupt or unreadable files on disk), clearing any degraded runtime receipt,
     * and redeploying when [sourceId] is active so the IME retries loading immediately.
     */
    suspend fun repairPerformanceTier(
        sourceId: String,
        tier: SongyanPinyinSettings.PerformanceTier,
        forceRedownload: Boolean = true,
        progress: (TransferProgress) -> Unit = {},
    ): FeatureChangeResult = applyPerformanceTier(sourceId, tier, progress)

    /** Toggles language-model next-word prediction exclusively for `songyan-pinyin`. */
    suspend fun setNeuralPrediction(
        sourceId: String,
        enabled: Boolean,
    ): FeatureChangeResult = FeatureChangeResult.Failure(null)

    /** Deletes downloaded app-managed models for `songyan-pinyin`, resets tier to OFF, and frees disk space. */
    suspend fun clearManagedModels(sourceId: String): FeatureChangeResult = FeatureChangeResult.Failure(null)

    /** Cancels any model download currently running for a performance tier switch. */
    fun cancelDownload() = Unit
}

class UnavailableSongyanPinyinGateway : SongyanPinyinGateway {
    override val available: Boolean = false

    override suspend fun load(
        sourceId: String,
        schemaIds: List<String>,
    ): SongyanPinyinSnapshot? = null

    override suspend fun save(
        sourceId: String,
        settings: SongyanPinyinSettings,
    ): FeatureChangeResult = FeatureChangeResult.Failure(null)
}

/** Process-wide holder; the app module installs its implementation once during Application creation. */
object SongyanPinyinHolder {
    private val fallback = UnavailableSongyanPinyinGateway()

    @Volatile
    private var installed: SongyanPinyinGateway? = null

    val current: SongyanPinyinGateway
        get() = installed ?: fallback

    fun install(gateway: SongyanPinyinGateway) {
        installed = gateway
    }
}
