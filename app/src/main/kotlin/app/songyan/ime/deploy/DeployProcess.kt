package app.songyan.ime.deploy

import android.app.ActivityManager
import android.content.Context

/** The private process deployments run in, as the other processes see it. */
internal object DeployProcess {
    private const val SUFFIX = ":deploy"

    /** Whether the process is alive; a status file cannot tell a running deploy from a killed one. */
    fun isAlive(context: Context): Boolean {
        val name = context.packageName + SUFFIX
        return runCatching {
            context
                .getSystemService(ActivityManager::class.java)
                ?.runningAppProcesses
                ?.any { it.processName == name } == true
        }.getOrDefault(false)
    }
}
