package app.songyan.ime.content

import android.content.Context
import app.songyan.ime.R
import app.songyan.ime.deploy.DeployContract
import app.songyan.ime.deploy.DeployMode
import app.songyan.ime.deploy.DeployRequest
import app.songyan.ime.deploy.EngineFeatures
import app.songyan.ime.deploy.RequestState
import app.songyan.ime.packages.SongyanPinyinPatch
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.packages.SongyanPinyinSettings
import app.songyan.ime.settings.state.FeatureChangeResult
import app.songyan.ime.settings.state.SongyanPinyinGateway
import app.songyan.ime.settings.state.SongyanPinyinSnapshot
import app.songyan.ime.storage.AppStorage
import app.songyan.ime.storage.EngineFeatureStore
import app.songyan.ime.storage.GenerationPublisher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Persists dedicated `songyan-pinyin` preferences into [EngineFeatureStore], checks for
 * user-owned overrides in `.custom.yaml` files without touching them, and redeploys when the
 * `songyan-pinyin` source is currently in use.
 */
internal class SongyanPinyinGatewayImpl(
    context: Context,
    private val storage: AppStorage,
    private val client: ImportDeployClient = ImportDeployClient(context.applicationContext, storage),
) : SongyanPinyinGateway {
    private val appContext = context.applicationContext
    private val store = EngineFeatureStore(storage)
    private val publisher = GenerationPublisher(storage)
    private val changes = Mutex()

    override val available: Boolean = true

    override suspend fun load(
        sourceId: String,
        schemaIds: List<String>,
    ): SongyanPinyinSnapshot? =
        withContext(Dispatchers.IO) {
            if (!SongyanPinyinScheme.isSongyanPinyin(schemaIds)) return@withContext null
            val settings = store.lock { store.read().songyanPinyin.normalized() }
            val userOwned = detectUserOwnedFeatures(sourceId, schemaIds)
            SongyanPinyinSnapshot(settings = settings, userOwned = userOwned)
        }

    override suspend fun save(
        sourceId: String,
        settings: SongyanPinyinSettings,
    ): FeatureChangeResult =
        client.detached {
            changes.withLock {
                val normalized = settings.normalized()
                val previous = withContext(Dispatchers.IO) { store.lock { store.read() } }
                val next = previous.copy(songyanPinyin = normalized)
                if (next == previous) return@withLock FeatureChangeResult.Success
                withContext(Dispatchers.IO) { store.lock { store.write(next) } }
                val activeSourceId = withContext(Dispatchers.IO) { publisher.readActive()?.sourceId }
                // Only trigger a live redeploy when this scheme package is currently active; otherwise
                // the stored settings take effect automatically the next time this package is activated.
                if (activeSourceId != sourceId) return@withLock FeatureChangeResult.Success
                val outcome =
                    client.await(DeployRequest(DeployContract.newRequestId(), DeployMode.REDEPLOY_ACTIVE))
                val succeeded = outcome is DeployWait.Finished && outcome.status.state == RequestState.SUCCEEDED
                if (!succeeded) {
                    withContext(Dispatchers.IO) {
                        store.lock {
                            if (store.read() == next) store.write(previous)
                        }
                    }
                }
                when {
                    succeeded -> FeatureChangeResult.Success
                    outcome is DeployWait.Unavailable ->
                        FeatureChangeResult.Failure(
                            appContext.getString(R.string.scheme_import_error_deploy_unavailable),
                        )
                    else -> FeatureChangeResult.Failure(appContext.getString(R.string.features_error_save))
                }
            }
        }

    private fun detectUserOwnedFeatures(
        sourceId: String,
        schemaIds: List<String>,
    ): Set<SongyanPinyinSettings.FeatureGroup> {
        val owned = LinkedHashSet<SongyanPinyinSettings.FeatureGroup>()
        val dirs =
            listOf(
                storage.userConfigDir(sourceId),
                storage.appliedConfigDir(sourceId),
                storage.sourceDir(sourceId),
            )
        for (schemaId in SongyanPinyinScheme.targetSchemaIds(schemaIds)) {
            val file = dirs.firstNotNullOfOrNull { dir -> File(dir, "$schemaId.custom.yaml").takeIf { it.isFile } }
            val bytes = runCatching { file?.readBytes() }.getOrNull() ?: continue
            owned += SongyanPinyinPatch.userOwnedFeatures(bytes, EngineFeatures.REFERENCE)
        }
        return owned
    }
}
