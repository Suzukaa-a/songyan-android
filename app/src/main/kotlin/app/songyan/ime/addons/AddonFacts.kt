// SPDX-License-Identifier: GPL-3.0-only
package app.songyan.ime.addons

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import app.songyan.ime.addon.AddonCallers
import app.songyan.ime.addon.AddonProtocol
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * One installed extension APK as the package manager describes it: identity, signing certificate
 * and the dangerous permissions it declares. This is what the Extensions page shows without binding.
 */
internal data class AddonPackageFacts(
    val packageName: String,
    /** The exported service class Songyan binds; explicit, never resolved by an implicit intent. */
    val serviceClassName: String,
    val label: String,
    val versionName: String,
    val signerSha256: String?,
    val permissionLabels: List<String>,
)

/** Finds the extension APKs installed on this device. Replaceable so registry logic is JVM-testable. */
internal fun interface AddonDiscovery {
    suspend fun discover(): List<AddonPackageFacts>
}

internal data class DiscoveredService(
    val packageName: String,
    val serviceName: String,
)

internal class PackageMetadata(
    val label: String,
    val versionName: String,
    val requestedPermissions: List<String>,
    val signerBytes: ByteArray?,
)

internal data class PermissionMetadata(
    val isDangerous: Boolean,
    val label: String,
)

internal interface PackageLookup {
    fun queryServices(): List<DiscoveredService>

    fun getPackageInfo(
        packageName: String,
        flags: Int,
    ): PackageMetadata?

    fun getPermissionInfo(name: String): PermissionMetadata?
}

internal class AndroidPackageLookup(
    private val context: Context,
) : PackageLookup {
    override fun queryServices(): List<DiscoveredService> {
        val packageManager = context.packageManager
        val intent = Intent(AddonProtocol.SERVICE_ACTION)

        @Suppress("DEPRECATION")
        val services = packageManager.queryIntentServices(intent, PackageManager.GET_SERVICES)
        return services.mapNotNull { info ->
            info.serviceInfo?.let { service ->
                DiscoveredService(
                    packageName = service.packageName,
                    serviceName = service.name,
                )
            }
        }
    }

    override fun getPackageInfo(
        packageName: String,
        flags: Int,
    ): PackageMetadata? {
        val packageManager = context.packageManager

        @Suppress("DEPRECATION")
        val packageInfo =
            runCatching { packageManager.getPackageInfo(packageName, flags) }.getOrNull()
                ?: return null
        val applicationInfo = packageInfo.applicationInfo ?: return null
        val signerBytes =
            packageInfo.signingInfo
                ?.apkContentsSigners
                ?.firstOrNull()
                ?.toByteArray()
        return PackageMetadata(
            label = applicationInfo.loadLabel(packageManager).toString(),
            versionName = packageInfo.versionName.orEmpty(),
            requestedPermissions = packageInfo.requestedPermissions?.toList().orEmpty(),
            signerBytes = signerBytes,
        )
    }

    override fun getPermissionInfo(name: String): PermissionMetadata? {
        val packageManager = context.packageManager

        @Suppress("DEPRECATION")
        val info =
            runCatching { packageManager.getPermissionInfo(name, 0) }.getOrNull()
                ?: return null
        val dangerous = (info.protectionFlags and PermissionInfo.PROTECTION_DANGEROUS) != 0
        val label = if (dangerous) info.loadLabel(packageManager).toString() else ""
        return PermissionMetadata(isDangerous = dangerous, label = label)
    }
}

internal class AndroidAddonDiscovery(
    private val lookup: PackageLookup,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AddonDiscovery {
    constructor(context: Context) : this(AndroidPackageLookup(context))

    private class CachedPermission(
        val label: String?,
    )

    private val permissionCache = ConcurrentHashMap<String, CachedPermission>()

    override suspend fun discover(): List<AddonPackageFacts> =
        withContext(ioDispatcher) {
            lookup
                .queryServices()
                .distinctBy { it.packageName }
                .mapNotNull { service ->
                    facts(service.packageName, service.serviceName)
                }.sortedBy { it.label.lowercase() }
        }

    private fun facts(
        packageName: String,
        serviceName: String,
    ): AddonPackageFacts? {
        val packageInfo =
            lookup.getPackageInfo(
                packageName,
                PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES,
            ) ?: return null
        return AddonPackageFacts(
            packageName = packageName,
            serviceClassName = serviceName,
            label = packageInfo.label,
            versionName = packageInfo.versionName,
            signerSha256 = packageInfo.signerBytes?.let(AddonCallers::sha256Hex),
            permissionLabels = packageInfo.requestedPermissions.mapNotNull(::permissionLabel).distinct(),
        )
    }

    /** Only permissions that protect something from the user's point of view are worth showing. */
    private fun permissionLabel(name: String): String? =
        permissionCache
            .computeIfAbsent(name) {
                val info = lookup.getPermissionInfo(name)
                CachedPermission(if (info?.isDangerous == true) info.label else null)
            }.label
}
