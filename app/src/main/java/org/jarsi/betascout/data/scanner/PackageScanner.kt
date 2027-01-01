package org.jarsi.betascout.data.scanner

import org.jarsi.betascout.domain.InstalledAppInfo

interface PackageScanner {
    suspend fun lookup(pkg: String): InstalledAppInfo?
    suspend fun scan(): List<InstalledAppInfo>
}

class DefaultPackageScanner(
    private val source: InstalledPackagesSource,
    private val ownPackageName: String,
    private val clock: () -> Long,
) : PackageScanner {

    private fun RawInstalledPackage.info(now: Long) = InstalledAppInfo(
        packageName, label, versionName, versionCode, installerPackage, isSystem, hasLauncher, now,
    )

    override suspend fun lookup(pkg: String): InstalledAppInfo? =
        if (pkg == ownPackageName) null else source.installedPackage(pkg)?.info(clock())

    override suspend fun scan(): List<InstalledAppInfo> {
        val now = clock()
        return source.installedPackages()
            .filter { it.packageName != ownPackageName }
            .map { it.info(now) }
            .sortedBy { it.label.lowercase() }
    }
}
