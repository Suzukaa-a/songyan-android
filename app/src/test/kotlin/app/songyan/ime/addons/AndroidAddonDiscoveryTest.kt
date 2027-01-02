// SPDX-License-Identifier: GPL-3.0-only
package app.songyan.ime.addons

import android.content.pm.PackageManager
import app.songyan.ime.addon.AddonCallers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidAddonDiscoveryTest {
    private class FakePackageLookup(
        private val services: List<DiscoveredService>,
        private val packages: Map<String, PackageMetadata>,
        private val permissions: Map<String, PermissionMetadata>,
    ) : PackageLookup {
        val packageInfoCalls = mutableListOf<Pair<String, Int>>()
        val permissionInfoCalls = mutableListOf<String>()

        override fun queryServices(): List<DiscoveredService> = services

        override fun getPackageInfo(
            packageName: String,
            flags: Int,
        ): PackageMetadata? {
            packageInfoCalls += packageName to flags
            return packages[packageName]
        }

        override fun getPermissionInfo(name: String): PermissionMetadata? {
            permissionInfoCalls += name
            return permissions[name]
        }
    }

    @Test
    fun discoverIssuesOneCombinedGetPackageInfoCallPerPackageAndCachesPermissions() =
        runTest {
            val signerOne = byteArrayOf(1, 2, 3, 4)
            val signerTwo = byteArrayOf(5, 6, 7, 8)
            val lookup =
                FakePackageLookup(
                    services =
                        listOf(
                            DiscoveredService("app.beta", "app.beta.Service"),
                            DiscoveredService("app.alpha", "app.alpha.Service"),
                            DiscoveredService("app.alpha", "app.alpha.DuplicateService"),
                        ),
                    packages =
                        mapOf(
                            "app.beta" to
                                PackageMetadata(
                                    label = "Beta",
                                    versionName = "2.0",
                                    requestedPermissions =
                                        listOf(
                                            "android.permission.RECORD_AUDIO",
                                            "android.permission.INTERNET",
                                        ),
                                    signerBytes = signerTwo,
                                ),
                            "app.alpha" to
                                PackageMetadata(
                                    label = "Alpha",
                                    versionName = "1.0",
                                    requestedPermissions =
                                        listOf(
                                            "android.permission.RECORD_AUDIO",
                                            "android.permission.INTERNET",
                                            "android.permission.UNKNOWN",
                                        ),
                                    signerBytes = signerOne,
                                ),
                        ),
                    permissions =
                        mapOf(
                            "android.permission.RECORD_AUDIO" to
                                PermissionMetadata(
                                    isDangerous = true,
                                    label = "Microphone",
                                ),
                            "android.permission.INTERNET" to
                                PermissionMetadata(
                                    isDangerous = false,
                                    label = "Internet",
                                ),
                        ),
                )
            val discovery = AndroidAddonDiscovery(lookup, StandardTestDispatcher(testScheduler))

            val firstPass = discovery.discover()
            assertEquals(listOf("app.alpha", "app.beta"), firstPass.map { it.packageName })
            assertEquals(AddonCallers.sha256Hex(signerOne), firstPass[0].signerSha256)
            assertEquals(listOf("Microphone"), firstPass[0].permissionLabels)
            assertEquals(AddonCallers.sha256Hex(signerTwo), firstPass[1].signerSha256)
            assertEquals(listOf("Microphone"), firstPass[1].permissionLabels)

            val expectedFlags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES
            assertEquals(
                listOf("app.beta" to expectedFlags, "app.alpha" to expectedFlags),
                lookup.packageInfoCalls,
            )
            assertEquals(
                listOf(
                    "android.permission.RECORD_AUDIO",
                    "android.permission.INTERNET",
                    "android.permission.UNKNOWN",
                ),
                lookup.permissionInfoCalls,
            )

            // Repeated discovery passes reuse cached permission metadata (including non-dangerous and unknown).
            val secondPass = discovery.discover()
            assertEquals(firstPass, secondPass)
            assertEquals(4, lookup.packageInfoCalls.size)
            assertEquals(3, lookup.permissionInfoCalls.size)
        }
}
