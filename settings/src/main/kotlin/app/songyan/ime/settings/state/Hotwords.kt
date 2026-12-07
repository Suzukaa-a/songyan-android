package app.songyan.ime.settings.state

/** Snapshot of Songyan Pinyin's community hotwords status and preferences. */
data class HotwordsSnapshot(
    val enabled: Boolean = true,
    val autoSyncEnabled: Boolean = false,
    val wifiOnly: Boolean = true,
    val updatedAt: String? = null,
    val entryCount: Int = 0,
    val synced: Boolean = false,
)

/** Outcome of a manual sync or preference toggle on the hotwords gateway. */
sealed interface HotwordsActionResult {
    data class Updated(
        val snapshot: HotwordsSnapshot,
    ) : HotwordsActionResult

    data class UpToDate(
        val snapshot: HotwordsSnapshot,
    ) : HotwordsActionResult

    data class Failed(
        val message: String?,
    ) : HotwordsActionResult
}

/** Bridge the settings UI uses to inspect, sync, and toggle Songyan Pinyin hotwords. */
interface HotwordsGateway {
    val available: Boolean

    suspend fun load(): HotwordsSnapshot

    suspend fun syncNow(): HotwordsActionResult

    suspend fun setEnabled(enabled: Boolean): HotwordsActionResult

    suspend fun setAutoSync(
        enabled: Boolean,
        wifiOnly: Boolean,
    ): HotwordsSnapshot
}

class UnavailableHotwordsGateway : HotwordsGateway {
    override val available: Boolean = false

    override suspend fun load(): HotwordsSnapshot = HotwordsSnapshot()

    override suspend fun syncNow(): HotwordsActionResult = HotwordsActionResult.Failed(null)

    override suspend fun setEnabled(enabled: Boolean): HotwordsActionResult = HotwordsActionResult.Failed(null)

    override suspend fun setAutoSync(
        enabled: Boolean,
        wifiOnly: Boolean,
    ): HotwordsSnapshot = HotwordsSnapshot()
}

/** Process-wide holder; installed once during Application creation. */
object HotwordsHolder {
    private val fallback = UnavailableHotwordsGateway()

    @Volatile
    private var installed: HotwordsGateway? = null

    val current: HotwordsGateway
        get() = installed ?: fallback

    fun install(gateway: HotwordsGateway) {
        installed = gateway
    }
}
