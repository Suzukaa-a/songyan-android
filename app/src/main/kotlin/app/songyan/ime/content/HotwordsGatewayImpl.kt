package app.songyan.ime.content

import android.content.Context
import app.songyan.ime.R
import app.songyan.ime.deploy.DeployContract
import app.songyan.ime.deploy.DeployMode
import app.songyan.ime.deploy.DeployPipeline
import app.songyan.ime.deploy.DeployRequest
import app.songyan.ime.deploy.HotwordsSyncJobService
import app.songyan.ime.deploy.RequestState
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.settings.state.HotwordsActionResult
import app.songyan.ime.settings.state.HotwordsGateway
import app.songyan.ime.settings.state.HotwordsSnapshot
import app.songyan.ime.storage.AppStorage
import app.songyan.ime.storage.GenerationPublisher
import app.songyan.ime.storage.HotwordsState
import app.songyan.ime.storage.HotwordsStore
import app.songyan.ime.storage.SourceCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import app.songyan.ime.settings.R as SettingsR

/**
 * Settings-side bridge for Songyan Pinyin community hotwords.
 *
 * All network traffic happens exclusively in `:deploy` via [DeployMode.SYNC_HOTWORDS] and
 * [HotwordsSyncJobService]; this gateway only persists preferences and awaits deploy status.
 */
internal class HotwordsGatewayImpl(
    context: Context,
    private val storage: AppStorage,
    private val client: ImportDeployClient = ImportDeployClient(context.applicationContext, storage),
) : HotwordsGateway {
    private val appContext = context.applicationContext
    private val store = HotwordsStore(storage)
    private val publisher = GenerationPublisher(storage)
    private val catalog = SourceCatalog(storage)
    private val changes = Mutex()

    override val available: Boolean = true

    override suspend fun load(): HotwordsSnapshot =
        withContext(Dispatchers.IO) {
            store.read().toSnapshot()
        }

    override suspend fun syncNow(): HotwordsActionResult =
        client.detached {
            changes.withLock {
                val outcome =
                    client.await(DeployRequest(DeployContract.newRequestId(), DeployMode.SYNC_HOTWORDS))
                when (outcome) {
                    is DeployWait.Finished -> {
                        val status = outcome.status
                        val snap = withContext(Dispatchers.IO) { store.read().toSnapshot() }
                        when {
                            status.state == RequestState.SUCCEEDED && status.problem == DeployPipeline.UP_TO_DATE ->
                                HotwordsActionResult.UpToDate(snap)

                            status.state == RequestState.SUCCEEDED ->
                                HotwordsActionResult.Updated(snap)

                            else ->
                                HotwordsActionResult.Failed(errorMessageFor(status.problem))
                        }
                    }

                    DeployWait.TimedOut ->
                        HotwordsActionResult.Failed(appContext.getString(SettingsR.string.hotwords_error_network))

                    DeployWait.Unavailable ->
                        HotwordsActionResult.Failed(
                            appContext.getString(R.string.scheme_import_error_deploy_unavailable),
                        )
                }
            }
        }

    override suspend fun setEnabled(enabled: Boolean): HotwordsActionResult =
        client.detached {
            changes.withLock {
                val previous = withContext(Dispatchers.IO) { store.read() }
                if (previous.enabled == enabled) return@withLock HotwordsActionResult.Updated(previous.toSnapshot())
                val next =
                    try {
                        withContext(Dispatchers.IO) { store.update { it.copy(enabled = enabled) } }
                    } catch (e: IOException) {
                        return@withLock HotwordsActionResult.Failed(appContext.getString(R.string.features_error_save))
                    }
                val activeManifest =
                    withContext(Dispatchers.IO) {
                        publisher.readActive()?.sourceId?.let { catalog.read(it) }
                    }
                if (activeManifest == null || !SongyanPinyinScheme.isSongyanPinyin(activeManifest.schemaIds)) {
                    syncJobSchedule(next)
                    return@withLock HotwordsActionResult.Updated(next.toSnapshot())
                }
                val outcome =
                    client.await(DeployRequest(DeployContract.newRequestId(), DeployMode.REDEPLOY_ACTIVE))
                val ok = outcome is DeployWait.Finished && outcome.status.state == RequestState.SUCCEEDED
                if (!ok) {
                    // If even the rollback cannot be written the state file keeps its last good content.
                    runCatching { withContext(Dispatchers.IO) { store.update { it.copy(enabled = previous.enabled) } } }
                    return@withLock HotwordsActionResult.Failed(appContext.getString(R.string.features_error_save))
                }
                syncJobSchedule(next)
                HotwordsActionResult.Updated(next.toSnapshot())
            }
        }

    override suspend fun setAutoSync(
        enabled: Boolean,
        wifiOnly: Boolean,
    ): HotwordsSnapshot =
        changes.withLock {
            val next =
                try {
                    withContext(Dispatchers.IO) {
                        store.update { it.copy(autoSyncEnabled = enabled, wifiOnly = wifiOnly) }
                    }
                } catch (e: IOException) {
                    // Keep showing what is stored; the toggle snaps back.
                    return@withLock withContext(Dispatchers.IO) { store.read() }.toSnapshot()
                }
            syncJobSchedule(next)
            next.toSnapshot()
        }

    private fun syncJobSchedule(state: HotwordsState) {
        if (state.enabled && state.autoSyncEnabled) {
            HotwordsSyncJobService.schedule(appContext, state.wifiOnly, replaceExisting = true)
        } else {
            HotwordsSyncJobService.cancel(appContext)
        }
    }

    private fun errorMessageFor(problem: String?): String =
        when (problem) {
            DeployPipeline.HOTWORDS_NOT_CONFIGURED ->
                appContext.getString(SettingsR.string.hotwords_error_not_configured)
            DeployPipeline.HOTWORDS_OFFLINE -> appContext.getString(SettingsR.string.hotwords_error_offline)
            DeployPipeline.HOTWORDS_VERIFY_FAILED -> appContext.getString(SettingsR.string.hotwords_error_verify)
            DeployPipeline.HOTWORDS_WRITE_FAILED -> appContext.getString(R.string.features_error_save)
            else -> appContext.getString(SettingsR.string.hotwords_error_network)
        }

    private fun HotwordsState.toSnapshot(): HotwordsSnapshot =
        HotwordsSnapshot(
            enabled = enabled,
            autoSyncEnabled = autoSyncEnabled,
            wifiOnly = wifiOnly,
            updatedAt = updatedAt,
            entryCount = entryCount,
            synced = !dictSha256.isNullOrBlank(),
        )
}
