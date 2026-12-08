package app.songyan.ime.deploy

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import app.songyan.ime.SongyanApplication
import app.songyan.ime.packages.SongyanPinyinScheme
import app.songyan.ime.storage.HotwordsStore
import app.songyan.ime.storage.SourceCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Opt-in daily background sync for Songyan Pinyin's community hotwords dictionary.
 *
 * Runs strictly inside `android:process=":deploy"` — never inside the input method process — and
 * only schedules when the user explicitly opted into background sync in Settings.
 */
class HotwordsSyncJobService : JobService() {
    private val listener = AtomicReference<DeployWorker.IdleListener?>()
    private val activeJob = AtomicReference<Job?>()
    private val activeRequestId = AtomicReference<String?>()

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as SongyanApplication
        val job =
            scope.launch {
                val state = HotwordsStore(app.storage).read()
                if (!state.enabled || !state.autoSyncEnabled) {
                    cancel(app)
                    jobFinished(params, false)
                    return@launch
                }
                val hasSongyanPinyin =
                    SourceCatalog(app.storage).list().any { SongyanPinyinScheme.isSongyanPinyin(it.schemaIds) }
                if (!hasSongyanPinyin || !isActive) {
                    jobFinished(params, false)
                    return@launch
                }
                val worker = DeployWorker.of(app)
                val requestId = DeployContract.newRequestId()
                val requests = DeployRequestStore(app.storage)
                // The worker may go idle after some other request that was already running; only this
                // job's own request reaching a final state means the sync is done.
                val done =
                    DeployWorker.IdleListener {
                        if (requests.read(requestId)?.state?.isTerminal == true) finished(params)
                    }
                listener.set(done)
                activeRequestId.set(requestId)
                worker.addIdleListener(done)
                if (!isActive) {
                    listener.getAndSet(null)?.let(worker::removeIdleListener)
                    activeRequestId.set(null)
                    return@launch
                }
                Log.i(TAG, "running opt-in periodic hotwords sync")
                worker.submit(DeployRequest(requestId, DeployMode.SYNC_HOTWORDS))
            }
        activeJob.getAndSet(job)?.cancel()
        return true
    }

    private fun finished(params: JobParameters) {
        activeRequestId.set(null)
        val done = listener.getAndSet(null) ?: return
        DeployWorker.of(application as SongyanApplication).removeIdleListener(done)
        jobFinished(params, false)
    }

    override fun onStopJob(params: JobParameters): Boolean {
        activeJob.getAndSet(null)?.cancel()
        val worker = DeployWorker.of(application as SongyanApplication)
        activeRequestId.getAndSet(null)?.let(worker::cancel)
        listener.getAndSet(null)?.let(worker::removeIdleListener)
        return false
    }

    companion object {
        private const val TAG = "HotwordsSyncJob"
        private const val JOB_ID = 0x50ea
        private val PERIOD_MS = TimeUnit.HOURS.toMillis(24)
        private val FLEX_MS = TimeUnit.HOURS.toMillis(6)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun schedule(
            context: Context,
            wifiOnly: Boolean,
            replaceExisting: Boolean = false,
        ): Boolean {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return false
            if (!replaceExisting && scheduler.getPendingJob(JOB_ID) != null) return true
            val network =
                if (wifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
            val info =
                JobInfo
                    .Builder(JOB_ID, ComponentName(context, HotwordsSyncJobService::class.java))
                    .setRequiredNetworkType(network)
                    .setRequiresBatteryNotLow(true)
                    .setPeriodic(PERIOD_MS, FLEX_MS)
                    .build()
            return scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS
        }

        fun cancel(context: Context) {
            runCatching { context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID) }
        }
    }
}
